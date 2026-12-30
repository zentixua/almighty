package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.ColumnPosArgument;
import net.minecraft.server.level.ColumnPos;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * The GM's {@code forceload add}, the safe way. Vanilla's
 * command calls {@code ServerLevel.setChunkForced}, which loads (and generates) every chunk that becomes newly forced
 * with {@code Level.getChunk} on the server thread (checked in the bytecode of 1.21.1, 26.1.2 and 26.3); a chunk that
 * is already full returns at once. So a {@code forceload add} sent as its own line of a command call (an agent's
 * {@code command}, a script's {@code gm.command}, a rule's command) runs here: the box is read from vanilla's parse,
 * leased through {@link Areas} (background loading, the chunk budget, the ring of neighbours), and once every chunk is
 * full one server-thread step forces them through the same vanilla call, which then loads nothing. Mod code never
 * loads a chunk synchronously (AGENTS.md); if a chunk is not full the step waits, it never falls back to vanilla's way.
 * Inside a function, behind {@code execute}, in a pack function or a bot's chat the deny list keeps refusing it and
 * names this way ({@code DenyList}).
 *
 * <p>Undo: vanilla's forced set is not reference-counted, so the change records only the chunks this call newly forced
 * (each a journal global, {@code forceload <dim> <x> <z>}: "forced" after, {@code forceload remove} to restore) and an
 * undo removes only those, while each is still forced. Scope: each chunk the GM forced joins the scope of the call
 * that forced it ({@code Scopes.here()}), so stopping that scope unforces it; after a restart vanilla still keeps them
 * forced (they are saved with the level), the scope link is gone (as for every joined artifact but minds) and undo
 * still removes them. Prior art: vanilla's own forceload (owners know it, {@code forceload query} shows it, it
 * survives restarts); NeoForge's {@code TicketController.forceChunk} loads synchronously as well and has no Fabric
 * twin. Server thread only.
 */
public final class ForcedChunks {
    private static final Logger LOG = LogUtils.getLogger();
    /** Vanilla's own limit per command ({@code ForceLoadCommand}: {@code ERROR_TOO_MANY_CHUNKS} above 256). */
    public static final int MAX_PER_COMMAND = 256;
    /** Vanilla's world edge for a column ({@code Level.MAX_LEVEL_SIZE}): beyond it the command is out of the world. */
    private static final int WORLD_EDGE = 30_000_000;

    /** A box of chunks in one level, as {@code forceload add <from> [<to>]} names it. */
    public record Box(ServerLevel level, int minX, int minZ, int maxX, int maxZ, int[] blocks) {
        /** In long, as vanilla counts: a box 65 536 chunks wide would wrap an int to 0. */
        public long chunks() {
            return (long) (maxX - minX + 1) * (maxZ - minZ + 1);
        }

        String dim() {
            return Dims.id(level);
        }
    }

    /** Chunks the GM forced, per dimension id: chunk key to the scope it joined (null: none). */
    private final Map<String, Long2ObjectOpenHashMap<String>> forced = new HashMap<>();

    /**
     * The box a parsed command asks to force when it is {@code forceload add <from> [<to>]} itself (never behind
     * {@code execute}), read with the source it was parsed for; null for any other command.
     */
    public static Box asked(ParseResults<CommandSourceStack> parsed) {
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return null;
        CommandContextBuilder<CommandSourceStack> c = parsed.getContext();
        if (c.getChild() != null || c.getCommand() == null) return null;
        List<String> literals = new ArrayList<>();
        for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
            if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) literals.add(l.getLiteral());
        }
        if (!literals.equals(List.of("forceload", "add")) || !c.getArguments().containsKey("from")) return null;
        var context = c.build(parsed.getReader().getString());
        ColumnPos from = ColumnPosArgument.getColumnPos(context, "from");
        ColumnPos to = c.getArguments().containsKey("to") ? ColumnPosArgument.getColumnPos(context, "to") : from;
        int x1 = Math.min(from.x(), to.x()), z1 = Math.min(from.z(), to.z()), x2 = Math.max(from.x(), to.x()), z2 = Math.max(from.z(), to.z());
        return new Box(c.getSource().getLevel(), x1 >> 4, z1 >> 4, x2 >> 4, z2 >> 4, new int[]{x1, z1, x2, z2});
    }

    /**
     * Run {@code forceload add} for {@code box} the safe way: at once when every chunk is already full, else as a job
     * that loads them in the background first. The result line of a command call, a refusal too (too many chunks, out of
     * the world, no room among the chunks held), as vanilla's own: the lines after it run. {@link IllegalArgumentException}:
     * an unsafe region, as the deny list says.
     */
    public JsonObject add(ua.zentix.almighty.GmServer gm, Box box, String command) {
        String text = CommandWalk.unslash(command);
        if (box.chunks() > MAX_PER_COMMAND) {
            return refused(text, "forceload add takes at most " + MAX_PER_COMMAND + " chunks per command (vanilla's limit); this box has "
                    + box.chunks() + ": split it into several forceload add lines");
        }
        int[] b = box.blocks();
        for (int v : b) {
            if (Math.abs(v) >= WORLD_EDGE) return refused(text, "forceload add: " + v + " is outside the world");
        }
        for (int v : b) {
            UnsafeRegions.Region r = UnsafeRegions.at(v);
            if (r != null) throw new IllegalArgumentException("denied: " + r.command());
        }
        JsonObject out = new JsonObject();
        out.addProperty("command", text);
        int fresh = 0;
        boolean full = true;
        var forcedNow = Mc.forcedChunks(box.level());
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                if (!forcedNow.contains(Mc.chunkKey(x, z))) fresh++;
                if (box.level().getChunkSource().getChunkNow(x, z) == null) full = false;
            }
        }
        JsonArray lines = new JsonArray();
        if (fresh == 0) {
            out.addProperty("ok", false);
            lines.add("Every chunk of this box is already forced.");
            out.add("output", lines);
            return out;
        }
        if (full) {
            LOG.info("GM: /{}", text);
            int n = force(box, gm.scopes().here());
            out.addProperty("ok", true);
            out.addProperty("forced", n);
            lines.add("Forced " + n + " chunks (they were loaded already).");
            out.add("output", lines);
            return out;
        }
        Areas.Lease lease;
        ForceloadJob job;
        try {
            gm.jobs().admit();
            lease = gm.areas().acquire(box.level(), "forceload", b[0], b[1], b[2], b[3], 0);
            lease.owner("forceload");
            job = gm.jobs().submit(new ForceloadJob(this, box, lease, text));
        } catch (RpcException e) {
            return refused(text, e.getMessage());
        }
        LOG.info("GM: /{} (loading its chunks first, job #{})", text, job.id());
        out.addProperty("ok", true);
        out.addProperty("job", job.id());
        out.addProperty("loading", lease.chunks());
        lines.add("Loading " + lease.chunks() + " chunks (the box and its ring of neighbours) in the background first; job #" + job.id()
                + " forces them once they are loaded.");
        out.add("output", lines);
        return out;
    }

    private static JsonObject refused(String command, String why) {
        JsonObject out = new JsonObject();
        out.addProperty("command", command);
        out.addProperty("ok", false);
        out.addProperty("result", 0);
        JsonArray errors = new JsonArray();
        errors.add(why);
        out.add("errors", errors);
        return out;
    }

    /**
     * Force every chunk of {@code box} that is not forced yet (each already full, so vanilla loads nothing) and record
     * each newly forced one into the current change; the number newly forced.
     */
    int force(Box box, String scope) {
        ServerLevel level = box.level();
        String dim = box.dim();
        var change = ua.zentix.almighty.audit.Journal.current();
        prune(level);
        int n = 0;
        for (int x = box.minX(); x <= box.maxX(); x++) {
            for (int z = box.minZ(); z <= box.maxZ(); z++) {
                long key = Mc.chunkKey(x, z);
                if (Mc.forcedChunks(level).contains(key)) continue;
                level.setChunkForced(x, z, true);
                n++;
                forced.computeIfAbsent(dim, d -> new Long2ObjectOpenHashMap<>()).put(key, scope);
                if (change != null) change.global(kind(dim, x, z), "forced", List.of(String.format(java.util.Locale.ROOT,
                        "execute in %s run forceload remove %d %d", dim, x << 4, z << 4)));
            }
        }
        return n;
    }

    /**
     * Drop the entries of chunks no longer forced (someone ran {@code forceload remove}): they are no longer the GM's, so
     * a later force of the same chunk by someone else is never unforced by a scope stop. Run at every force, list and
     * stop; what stays open is an unforce and a re-force by someone else between two of those, which then reads as the
     * GM's. Cost: one set lookup per entry.
     */
    private void prune(ServerLevel level) {
        var m = forced.get(Dims.id(level));
        if (m == null) return;
        var now = Mc.forcedChunks(level);
        m.long2ObjectEntrySet().removeIf(e -> !now.contains(e.getLongKey()));
    }

    /** The journal's kind of one forced chunk ({@code Globals}). */
    public static String kind(String dim, int x, int z) {
        return "forceload " + dim + " " + x + " " + z;
    }

    /** Whether the chunk a {@link #kind} names is forced now ({@code Globals.fingerprint}). */
    public static String fingerprint(net.minecraft.server.MinecraftServer server, String kind) {
        String[] p = kind.split(" ");
        if (p.length != 4) return "";
        for (ServerLevel l : server.getAllLevels()) {
            if (Dims.id(l).equals(p[1])) {
                return Mc.forcedChunks(l).contains(Mc.chunkKey(Integer.parseInt(p[2]), Integer.parseInt(p[3]))) ? "forced" : "free";
            }
        }
        return "";
    }

    /** An undo removed the chunk a {@link #kind} names: it no longer belongs to a scope. */
    public void forget(String kind) {
        String[] p = kind.split(" ");
        if (p.length != 4) return;
        var m = forced.get(p[1]);
        if (m != null) m.remove(Mc.chunkKey(Integer.parseInt(p[2]), Integer.parseInt(p[3])));
    }

    /** Chunks the GM forced and still forces, by id ({@code <dim> <x> <z>}), with the scope each joined (a scope's list). */
    public Map<String, String> scoped(net.minecraft.server.MinecraftServer server) {
        Map<String, String> out = new LinkedHashMap<>();
        for (ServerLevel l : server.getAllLevels()) {
            prune(l);
            var m = forced.get(Dims.id(l));
            if (m == null) continue;
            for (var e : m.long2ObjectEntrySet()) {
                if (e.getValue() == null) continue;
                out.put(Dims.id(l) + " " + Mc.keyX(e.getLongKey()) + " " + Mc.keyZ(e.getLongKey()), e.getValue());
            }
        }
        return out;
    }

    /** A scope's stop: unforce the chunks the GM forced in scopes {@code in} accepts (those still forced); their ids. */
    public List<String> releaseIn(net.minecraft.server.MinecraftServer server, Predicate<String> in) {
        List<String> ids = new ArrayList<>();
        for (ServerLevel l : server.getAllLevels()) {
            prune(l);
            var m = forced.get(Dims.id(l));
            if (m == null) continue;
            for (var it = m.long2ObjectEntrySet().fastIterator(); it.hasNext(); ) {
                var e = it.next();
                if (e.getValue() == null || !in.test(e.getValue())) continue;
                long key = e.getLongKey();
                it.remove();
                // Unforcing only drops the ticket: vanilla loads nothing for it.
                l.setChunkForced(Mc.keyX(key), Mc.keyZ(key), false);
                ids.add(Dims.id(l) + " " + Mc.keyX(key) + " " + Mc.keyZ(key));
            }
        }
        return ids;
    }

    /**
     * Waits for a forceload box to load in the background, then forces it in one step ({@link #force}). No {@code needs()}
     * re-check: the right is a kind decided by effect when the call ran (world.rules), not a node a job can re-ask; the
     * wait is bounded ({@link ChunkWait}), a pause freezes it ({@code effects}) and a scope stop cancels it.
     */
    static final class ForceloadJob extends Job {
        private final ForcedChunks owner;
        private final Box box;
        private final Areas.Lease lease;
        private final String command;
        private final ChunkWait wait = new ChunkWait();
        private int newly = -1;

        ForceloadJob(ForcedChunks owner, Box box, Areas.Lease lease, String command) {
            super("forceload");
            this.owner = owner;
            this.box = box;
            this.lease = lease;
            this.command = command;
        }

        @Override
        public boolean effects() {
            return true;
        }

        @Override
        protected boolean working() {
            return lease.isReady();
        }

        @Override
        protected void step(Budget budget) {
            if (lease.released()) {
                fail("The chunks were released before they loaded");
                return;
            }
            String refused = lease.refusal();
            if (refused != null) {
                fail(refused);
                return;
            }
            if (!lease.isReady()) {
                if (wait.over()) fail("The chunks did not load within " + ChunkWait.TICKS + " ticks; nothing was forced");
                return;
            }
            running();
            newly = owner.force(box, scope());
            LOG.info("GM: /{} forced {} chunks", command, newly);
            lease.release();
            finish();
        }

        @Override
        protected void release() {
            if (!lease.released()) lease.release();
        }

        @Override
        protected void details(JsonObject out) {
            out.addProperty("command", command);
            out.addProperty("dimension", box.dim());
            out.addProperty("chunks", box.chunks());
            if (newly >= 0) out.addProperty("forced", newly);
            else out.addProperty("ready", lease.ready() + "/" + lease.chunks());
        }
    }
}
