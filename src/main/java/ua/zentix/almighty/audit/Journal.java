package ua.zentix.almighty.audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.Mc;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The change journal (plan 4.9, step 8): every block write made while a GM call or GM job runs — builds, commands,
 * functions, scripts alike — is recorded with its state before and after (and the block entity data before), in
 * {@code <world>/almighty/changes/<id>.bin}, appended as it happens, so a crash mid-build leaves an undoable change.
 * Undo is conflict-aware: a position goes back only if it still holds what the change put there. Besides blocks, a
 * change records what its call did to players ({@link PlayerSnapshot}: inventory slots, effects, experience, game mode,
 * place) and the entities it summoned (tagged {@code almighty.c<change>}, {@link #summonTag}), so undo discards them
 * (in loaded chunks) and puts players back (feedback F6). Container contents edited without a block write, entities
 * the call killed or moved, and item drops are not recorded.
 *
 * <p>Recording is switched on per thread ({@link #current}) by the code that runs GM work, and read by the one hook
 * on {@code LevelChunk.setBlockState}; with nothing recording, the hook costs one volatile read. Server thread only,
 * except {@link #read} and the index, which are synchronized.
 */
public final class Journal {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** Positions kept over all changes; the oldest changes are dropped beyond it (like build snapshots). */
    public static final long MAX_POSITIONS = 4_000_000;

    /** Any change open on any thread: the hook's fast path. */
    private static final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    private static final ThreadLocal<Change> CURRENT = new ThreadLocal<>();

    public static boolean recording() {
        return open.get() > 0;
    }

    public static Change current() {
        return CURRENT.get();
    }

    /** Run with {@code change} recording on this thread (null: nothing recorded), restoring the previous one. */
    public static <T, E extends Exception> T with(Change change, ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        Change previous = CURRENT.get();
        if (change == null && previous == null) return work.get();
        CURRENT.set(change);
        try {
            return work.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    /** One change: the writes of one GM call and the jobs it started. */
    public final class Change {
        public final long id;
        public final String agent;
        public final String method;
        public final UUID requester;
        public final long time;
        private final Path file;
        private DataOutputStream out;
        private final Map<BlockState, Integer> palette = new IdentityHashMap<>();
        private final List<String> dims = new ArrayList<>();
        private long count;
        /** Block writes alone (the index's {@code positions}); {@link #count} also counts player deltas and entities. */
        private long blocks;
        private int entities;
        /** Chunks written, per dimension index (the index's {@code area}: who a change touched, F7); bounded. */
        private final Map<Integer, java.util.Set<Long>> chunks = new java.util.HashMap<>();
        private final Map<Integer, int[]> boxes = new java.util.HashMap<>();
        /** Players whose state this change altered (the index's {@code players}, newest first in {@code changes}). */
        private final java.util.LinkedHashSet<UUID> players = new java.util.LinkedHashSet<>();
        /** Players nearest to where its entities were summoned (the index's {@code near}, F7); bounded. */
        private final java.util.LinkedHashSet<UUID> near = new java.util.LinkedHashSet<>();
        private int refs = 1;
        private boolean closed;
        /** A write to disk failed: nothing more is recorded, but the change still closes normally. */
        private boolean failed;
        /**
         * Block entity data saved just before its contents were cleared for a write at that position ({@link #cleared}):
         * the write's record takes it instead of the emptied entity, so an undo brings the chest back full.
         */
        private final Map<Long, CompoundTag> clearedTags = new java.util.HashMap<>();
        private final Map<Long, String> clearedDims = new java.util.HashMap<>();
        Change(long id, String agent, String method, UUID requester) {
            this.id = id;
            this.agent = agent;
            this.method = method;
            this.requester = requester;
            this.time = System.currentTimeMillis();
            this.file = dir.resolve(id + ".bin");
        }

        public long count() {
            return count;
        }

        /** A job continues this change: it ends when the call and every job of it have ended. */
        public Change retain() {
            refs++;
            return this;
        }

        public void release() {
            if (--refs > 0 || closed) return;
            closed = true;
            open.decrementAndGet();
            try {
                if (out != null) out.close();
            } catch (IOException e) {
                LOG.warn("Almighty journal: closing change {}: {}", id, e.toString());
            }
            out = null;
            ended(this);
        }

        /**
         * A container at {@code pos} is about to be emptied before a write there ({@code Clearable.tryClear} in
         * {@code /fill}, {@code /setblock}, {@code /clone} on 1.21.1; a build's own clear): keep its full data for that
         * write's record. Bounded: one entry per position, consumed by the write.
         */
        public void cleared(String dim, BlockPos pos, CompoundTag tag) {
            if (closed || failed || tag == null) return;
            long key = pos.asLong();
            if (clearedTags.containsKey(key) && dim.equals(clearedDims.get(key))) return;
            if (clearedTags.size() >= 65_536) return;
            clearedTags.put(key, tag);
            clearedDims.put(key, dim);
        }

        /** The data to record for a write at {@code pos}: what {@link #cleared} kept, else the entity as it is. */
        public CompoundTag before(String dim, BlockPos pos, CompoundTag now) {
            if (clearedTags.isEmpty()) return now;
            long key = pos.asLong();
            if (!dim.equals(clearedDims.get(key))) return now;
            clearedDims.remove(key);
            CompoundTag kept = clearedTags.remove(key);
            return kept != null ? kept : now;
        }

        private void open() throws IOException {
            if (out != null) return;
            Files.createDirectories(dir);
            out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file.toFile(), true), 1 << 16));
            // Who and what, first in the file: after a crash the change is known even if the index never saw it end.
            JsonObject head = new JsonObject();
            head.addProperty("id", id);
            head.addProperty("agent", agent);
            head.addProperty("method", method);
            if (requester != null) head.addProperty("requester", requester.toString());
            head.addProperty("time", time);
            out.writeByte(4);
            out.writeUTF(head.toString());
        }

        private int dim(String dim) throws IOException {
            int d = dims.indexOf(dim);
            if (d < 0) {
                dims.add(dim);
                d = dims.size() - 1;
                out.writeByte(1);
                out.writeUTF(dim);
            }
            return d;
        }

        private void failed(IOException e) {
            LOG.error("Almighty journal: change {} cannot be written ({}); it will not be fully undoable", id, e.toString());
            failed = true;
        }

        /** The hook: one block write of this change. */
        public void record(String dim, BlockPos pos, BlockState before, BlockState after, CompoundTag tagBefore) {
            if (closed || failed) return;
            try {
                open();
                int d = dim(dim);
                int b = state(before), a = state(after);
                out.writeByte(tagBefore == null ? 2 : 3);
                out.writeByte(d);
                out.writeLong(pos.asLong());
                out.writeInt(b);
                out.writeInt(a);
                if (tagBefore != null) NbtIo.write(tagBefore, out);
                touched(d, pos.getX() >> 4, pos.getZ() >> 4);
                count++;
                blocks++;
                total++;
            } catch (IOException e) {
                failed(e);
            }
        }

        /** A chunk this change wrote in: kept as a set up to {@link #AREA_CHUNKS} chunks per dimension, then as a box. */
        private void touched(int d, int cx, int cz) {
            int[] box = boxes.get(d);
            if (box == null) boxes.put(d, new int[] {cx, cz, cx, cz});
            else {
                box[0] = Math.min(box[0], cx);
                box[1] = Math.min(box[1], cz);
                box[2] = Math.max(box[2], cx);
                box[3] = Math.max(box[3], cz);
            }
            java.util.Set<Long> set = chunks.computeIfAbsent(d, k -> new java.util.HashSet<>());
            if (set.size() <= AREA_CHUNKS) set.add(Mc.chunkKey(cx, cz));
        }

        /** What this change's call did to one player ({@link PlayerSnapshot}), encoded. Server thread. */
        public void player(PlayerSnapshot.Delta delta, CompoundTag encoded) {
            if (closed || failed) return;
            try {
                open();
                out.writeByte(5);
                NbtIo.write(encoded, out);
                players.add(delta.player());
                count++;
                total++;
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * The hook on a fresh entity (a summon, a script's spawn): tagged {@link #summonTag} (a vanilla scoreboard tag,
         * saved with the entity) and recorded, so an undo can discard it. Server thread.
         */
        public void summoned(String dim, net.minecraft.world.entity.Entity entity) {
            if (closed || failed) return;
            try {
                open();
                entity.addTag(summonTag(id));
                int d = dim(dim);
                // The player it was summoned at (nearest within Part.NEAR, not a bot): theirs to restore (F7).
                UUID at = nearest(entity);
                out.writeByte(7);
                out.writeByte(d);
                UUID u = entity.getUUID();
                out.writeLong(u.getMostSignificantBits());
                out.writeLong(u.getLeastSignificantBits());
                out.writeInt(held(entity));
                out.writeLong(at == null ? 0 : at.getMostSignificantBits());
                out.writeLong(at == null ? 0 : at.getLeastSignificantBits());
                if (at != null && near.size() < 64) near.add(at);
                count++;
                entities++;
                total++;
            } catch (IOException e) {
                failed(e);
            }
        }

        private int state(BlockState s) throws IOException {
            Integer i = palette.get(s);
            if (i != null) return i;
            int n = palette.size();
            palette.put(s, n);
            out.writeByte(0);
            NbtIo.write(NbtUtils.writeBlockState(s), out);
            return n;
        }

        /** Push buffered records to the file (tick end), so a crash loses at most one tick. */
        void flush() {
            try {
                if (out != null) out.flush();
            } catch (IOException e) {
                LOG.warn("Almighty journal: flushing change {}: {}", id, e.toString());
            }
        }
    }

    /** Whether a chunk ({@code dim}, chunk key) is claimed against strangers now (server thread); null: no claims. */
    private volatile java.util.function.BiPredicate<String, Long> claimedNow;

    public void claims(java.util.function.BiPredicate<String, Long> claimed) {
        this.claimedNow = claimed;
    }

    /** Chunks per dimension a change's index entry lists one by one; more are listed as their box. */
    static final int AREA_CHUNKS = 64;

    /**
     * Where a change wrote blocks, from its index entry: per dimension, either its chunks or (more than
     * {@link #AREA_CHUNKS}) their bounding box in chunk coordinates.
     */
    public record Area(String dim, long[] chunks, int[] box, java.util.Set<Long> claimed) {
        /** Whether chunk ({@code cx}, {@code cz}) of {@code dim} is in it. */
        public boolean contains(String d, int cx, int cz) {
            if (!dim.equals(d)) return false;
            if (chunks != null) {
                long k = Mc.chunkKey(cx, cz);
                for (long c : chunks) if (c == k) return true;
                return false;
            }
            return cx >= box[0] && cz >= box[1] && cx <= box[2] && cz <= box[3];
        }

        /** Each chunk of it (a box visits every chunk inside: callers bound it). */
        public void forEach(java.util.function.BiConsumer<Integer, Integer> chunk) {
            if (chunks != null) {
                for (long c : chunks) {
                    var p = Mc.chunkPos(c);
                    chunk.accept(Mc.chunkX(p), Mc.chunkZ(p));
                }
                return;
            }
            for (int x = box[0]; x <= box[2]; x++) for (int z = box[1]; z <= box[3]; z++) chunk.accept(x, z);
        }

        /** Chunks in it. */
        public long size() {
            return chunks != null ? chunks.length : ((long) box[2] - box[0] + 1) * ((long) box[3] - box[1] + 1);
        }

        /** The areas an index entry lists. */
        public static List<Area> of(JsonObject meta) {
            List<Area> out = new ArrayList<>();
            if (meta == null || !meta.has("area")) return out;
            for (var el : meta.getAsJsonArray("area")) {
                JsonObject a = el.getAsJsonObject();
                if (a.has("chunks")) {
                    JsonArray cs = a.getAsJsonArray("chunks");
                    long[] ks = new long[cs.size()];
                    for (int i = 0; i < ks.length; i++) ks[i] = cs.get(i).getAsLong();
                    java.util.Set<Long> claimed = new java.util.HashSet<>();
                    if (a.has("claimed")) for (var k : a.getAsJsonArray("claimed")) claimed.add(k.getAsLong());
                    out.add(new Area(a.get("dim").getAsString(), ks, null, claimed));
                } else {
                    JsonArray b = a.getAsJsonArray("box");
                    out.add(new Area(a.get("dim").getAsString(), null, new int[] {b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt(), b.get(3).getAsInt()},
                            java.util.Set.of()));
                }
            }
            return out;
        }
    }

    /**
     * One player's part of a change (a victim's restore, F7): their player delta; block writes in {@code claim}
     * (dimension → chunk keys of a claim they belong to, claimed when written, where the requester may not build);
     * block positions where the change overwrote exactly what their own earlier changes {@code own} left
     * ({@code built}, found when the files are read); and the entities summoned at them ({@link Summoned#at}).
     */
    public record Part(UUID player, Map<String, java.util.Set<Long>> claim, List<Long> own, Map<String, java.util.Set<Long>> built) {
        /** How far from a player a summon counts as "at" them. */
        public static final double NEAR = 32;

        public Part(UUID player, Map<String, java.util.Set<Long>> claim, List<Long> own) {
            this(player, claim, own, new java.util.HashMap<>());
        }

        public boolean block(String d, long pos) {
            java.util.Set<Long> in = claim.get(d);
            if (in != null && in.contains(Mc.chunkKey(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4))) return true;
            java.util.Set<Long> b = built.get(d);
            return b != null && b.contains(pos);
        }
    }

    /** The scoreboard tag of entities summoned by change {@code id}. */
    public static String summonTag(long id) {
        return "almighty.c" + id;
    }

    /**
     * An entity a change summoned: its dimension, UUID, what it held then ({@link #held}) and the player it was
     * summoned at ({@link #nearest}; null if none).
     */
    public record Summoned(String dim, UUID id, int held, UUID at) {}

    /** The online player (not a bot) nearest to {@code e}, within {@link Part#NEAR} blocks; null if none. */
    static UUID nearest(net.minecraft.world.entity.Entity e) {
        UUID best = null;
        double d = Part.NEAR * Part.NEAR;
        for (net.minecraft.world.entity.player.Player p : e.level().players()) {
            if (p instanceof ua.zentix.almighty.bot.BotPlayer || p.isSpectator()) continue;
            double dd = p.distanceToSqr(e);
            if (dd <= d) {
                d = dd;
                best = p.getUUID();
            }
        }
        return best;
    }

    /** Every slot {@code /item} can reach on an entity (vanilla's own slot names), but a player's ender chest and cursor. */
    private static volatile int[] entitySlots;

    private static int[] entitySlots() {
        int[] s = entitySlots;
        if (s != null) return s;
        java.util.TreeSet<Integer> all = new java.util.TreeSet<>();
        net.minecraft.world.inventory.SlotRanges.singleSlotNames().filter(n -> !n.startsWith("enderchest.") && !n.startsWith("player."))
                .forEach(n -> all.addAll(net.minecraft.world.inventory.SlotRanges.nameToIds(n).slots()));
        s = all.stream().mapToInt(Integer::intValue).toArray();
        entitySlots = s;
        return s;
    }

    /**
     * A fingerprint of the items an entity holds (equipment, a frame's item, a horse's saddle and chest, a villager's
     * inventory, a minecart's contents), through vanilla's slot access ({@code Entity.getSlot}, as {@code /item}).
     * An undo leaves a summoned entity whose fingerprint changed since: a player dressed the armour stand or loaded
     * the donkey, and discarding it would destroy their items.
     */
    public static int held(net.minecraft.world.entity.Entity e) {
        int h = 1;
        for (int slot : entitySlots()) {
            net.minecraft.world.entity.SlotAccess a = e.getSlot(slot);
            net.minecraft.world.item.ItemStack st = a == null ? net.minecraft.world.item.ItemStack.EMPTY : a.get();
            h = 31 * h + (st.isEmpty() ? 0 : net.minecraft.world.item.ItemStack.hashItemAndComponents(st) * 31 + st.getCount());
        }
        return h;
    }

    /**
     * A change read back for undo: positions with their states, in write order ({@code size} of them); the player
     * deltas ({@link PlayerSnapshot.Delta}, still encoded) and summoned entities, in record order.
     */
    public record Records(List<String> dims, int[] dim, long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tag, int size,
                          List<CompoundTag> players, List<Summoned> entities) {
        /** Whether anything in it can be undone. */
        public boolean empty() {
            return size == 0 && players.isEmpty() && entities.isEmpty();
        }
    }

    private final Path dir;
    private final Map<Long, JsonObject> index = new LinkedHashMap<>();
    private final List<Change> active = new ArrayList<>();
    private long next = 1;
    private long total;

    public Journal(Path dir) {
        this.dir = dir;
        load();
    }

    /** Open a change for a call with effects (server or bridge thread). */
    public synchronized Change begin(String agent, String method, UUID requester) {
        Change c = new Change(next++, agent, method, requester);
        JsonObject e = new JsonObject();
        e.addProperty("id", c.id);
        e.addProperty("agent", agent);
        e.addProperty("method", method);
        if (requester != null) e.addProperty("requester", requester.toString());
        e.addProperty("time", c.time);
        e.addProperty("open", true);
        index.put(c.id, e);
        active.add(c);
        open.incrementAndGet();
        return c;
    }

    synchronized void ended(Change c) {
        active.remove(c);
        JsonObject e = index.get(c.id);
        if (e == null) return;
        if (c.count == 0) {
            // Nothing written: nothing on disk either (the index never saved it as open with records).
            index.remove(c.id);
            return;
        }
        e.remove("open");
        e.addProperty("positions", c.blocks);
        if (c.entities > 0) e.addProperty("entities", c.entities);
        if (!c.near.isEmpty()) {
            JsonArray ns = new JsonArray();
            for (UUID u : c.near) ns.add(u.toString());
            e.add("near", ns);
        }
        if (!c.boxes.isEmpty()) {
            JsonArray area = new JsonArray();
            for (var b : c.boxes.entrySet()) {
                JsonObject a = new JsonObject();
                a.addProperty("dim", c.dims.get(b.getKey()));
                java.util.Set<Long> set = c.chunks.get(b.getKey());
                if (set != null && set.size() <= AREA_CHUNKS) {
                    JsonArray cs = new JsonArray(), claimed = new JsonArray();
                    String dim = c.dims.get(b.getKey());
                    set.stream().sorted().forEach(k -> {
                        cs.add(k);
                        if (claimedNow != null && claimedNow.test(dim, k)) claimed.add(k);
                    });
                    a.add("chunks", cs);
                    // Chunks some claim kept strangers out of when the change ended: only those can be a victim's claim.
                    if (!claimed.isEmpty()) a.add("claimed", claimed);
                } else {
                    JsonArray box = new JsonArray();
                    for (int v : b.getValue()) box.add(v);
                    a.add("box", box);
                }
                area.add(a);
            }
            e.add("area", area);
        }
        if (!c.players.isEmpty()) {
            JsonArray ps = new JsonArray();
            for (UUID u : c.players) ps.add(u.toString());
            e.add("players", ps);
        }
        trim();
        dirty = true;
    }

    /** Changes kept at most (besides the position budget): one setblock per call must not grow the index without bound. */
    static final int MAX_CHANGES = 1000;
    private boolean dirty;
    private long savedAt;

    /** Tick end: flush what was recorded this tick; save the index at most every 5 seconds. */
    public synchronized void flush() {
        for (Change c : active) c.flush();
        long now = System.currentTimeMillis();
        if (dirty && now - savedAt >= 5_000) {
            savedAt = now;
            dirty = false;
            save();
        }
    }

    /** Server stop: close open changes (their files stay undoable). */
    public synchronized void stop() {
        for (Change c : new ArrayList<>(active)) {
            c.refs = 1;
            c.release();
        }
        save();
    }

    public synchronized JsonObject describe(long id) {
        JsonObject e = index.get(id);
        return e == null ? null : e.deepCopy();
    }

    /** The newest changes, newest first. */
    public synchronized JsonArray list(int limit) {
        return list(limit, e -> true);
    }

    /** The newest changes that {@code which} keeps, newest first. */
    public synchronized JsonArray list(int limit, java.util.function.Predicate<JsonObject> which) {
        List<JsonObject> all = new ArrayList<>(index.values());
        JsonArray out = new JsonArray();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            if (!which.test(all.get(i))) continue;
            JsonObject e = all.get(i).deepCopy();
            // Where it wrote is for the server's own lookups (F7), not for agents' listings.
            e.remove("area");
            out.add(e);
        }
        return out;
    }

    /** Every change's index entry, newest first, with its area (server lookups; copies). */
    public synchronized List<JsonObject> entries() {
        List<JsonObject> out = new ArrayList<>(index.size());
        for (JsonObject e : index.values()) out.addFirst(e.deepCopy());
        return out;
    }

    /**
     * The summon tags of the changes made for {@code requester}'s requests, or, with none, the agent's own unasked
     * ones (F9's live caps), without copying the index.
     */
    public synchronized java.util.Set<String> summonTags(UUID requester, String agent) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (JsonObject c : index.values()) {
            boolean ours = requester != null ? madeFor(c, requester)
                    : !c.has("requester") && c.has("agent") && c.get("agent").getAsString().equals(agent);
            if (ours) out.add(summonTag(c.get("id").getAsLong()));
        }
        return out;
    }

    /** Whether a change was made for {@code player}'s request. */
    public static boolean madeFor(JsonObject change, UUID player) {
        return change.has("requester") && change.get("requester").getAsString().equals(player.toString());
    }

    /**
     * A player's latest change ({@code /gm undo}, {@code undo {change: "latest"}}): the newest made for their request
     * that is not itself an undo and not undone; a rule's change still collecting its writes is passed over (the one
     * before it is their latest). Null if none. A returned change may still be {@code open} (running).
     */
    public synchronized JsonObject latestFor(UUID player) {
        List<JsonObject> all = new ArrayList<>(index.values());
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject c = all.get(i);
            if (!madeFor(c, player) || c.get("method").getAsString().equals("undo") || c.has("undone_by")) continue;
            if (c.has("open") && c.get("method").getAsString().startsWith("rule ")) continue;
            return c.deepCopy();
        }
        return null;
    }

    /** Mark a change undone (its undo is a change of its own). */
    public synchronized void undone(long id, long by) {
        JsonObject e = index.get(id);
        if (e != null) {
            e.addProperty("undone_by", by);
            save();
        }
    }

    /**
     * Whether change {@code id}'s summoned entities were already discarded ({@code player} null), or that player's
     * part was already put back ({@link #markRestored}): a revert that runs again never takes a count back twice.
     */
    public synchronized boolean restored(long id, UUID player) {
        JsonObject e = index.get(id);
        if (e == null) return false;
        if (player == null) return e.has("entities_undone");
        if (!e.has("restored")) return false;
        for (var u : e.getAsJsonArray("restored")) if (u.getAsString().equals(player.toString())) return true;
        return false;
    }

    /**
     * Slots ({@code "<player>:<slot>"}) a victim's restore of change {@code id} already took back from other players
     * (the items the change gave them): a later undo leaves them, or it would take the items twice.
     */
    public synchronized java.util.Set<String> takenSlots(long id) {
        JsonObject e = index.get(id);
        java.util.Set<String> out = new java.util.HashSet<>();
        if (e != null && e.has("taken")) for (var t : e.getAsJsonArray("taken")) out.add(t.getAsString());
        return out;
    }

    public synchronized void markTaken(long id, java.util.Collection<String> slots) {
        JsonObject e = index.get(id);
        if (e == null || slots.isEmpty()) return;
        if (!e.has("taken")) e.add("taken", new JsonArray());
        for (String t : slots) e.getAsJsonArray("taken").add(t);
        dirty = true;
    }

    /** Mark change {@code id}'s summoned entities discarded ({@code player} null) or one player's part put back. */
    public synchronized void markRestored(long id, UUID player) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (player == null) e.addProperty("entities_undone", true);
        else {
            if (!e.has("restored")) e.add("restored", new JsonArray());
            e.getAsJsonArray("restored").add(player.toString());
        }
        dirty = true;
    }

    /** Read a change's records ({@code states}: block state from its saved form). */
    public Records read(long id, Function<CompoundTag, BlockState> states) throws IOException {
        Path f = dir.resolve(id + ".bin");
        List<String> dims = new ArrayList<>();
        List<BlockState> palette = new ArrayList<>();
        int cap = 1024, n = 0;
        int[] dim = new int[cap];
        long[] pos = new long[cap];
        BlockState[] before = new BlockState[cap], after = new BlockState[cap];
        CompoundTag[] tag = new CompoundTag[cap];
        List<CompoundTag> players = new ArrayList<>();
        List<Summoned> entities = new ArrayList<>();
        try (InputStream raw = Files.newInputStream(f); DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw))) {
            while (true) {
                int type;
                try {
                    type = in.readUnsignedByte();
                } catch (EOFException end) {
                    break;
                }
                try {
                    switch (type) {
                        case 0 -> {
                            CompoundTag t = NbtIo.read(in, NbtAccounter.unlimitedHeap());
                            String name = Mc.blockStateName(t);
                            BlockState st = states.apply(t);
                            // A block whose mod is gone reads back as air: refuse rather than write air over the world.
                            if (st.isAir() && !name.endsWith("air")) {
                                throw new IOException("change " + id + " has a block that no longer exists: " + name);
                            }
                            palette.add(st);
                        }
                        case 1 -> dims.add(in.readUTF());
                        case 4 -> in.readUTF();
                        case 5 -> players.add(NbtIo.read(in, NbtAccounter.unlimitedHeap()));
                        case 6, 7 -> {
                            int d = in.readUnsignedByte();
                            long most = in.readLong(), least = in.readLong();
                            int held = in.readInt();
                            UUID at = null;
                            if (type == 7) {
                                long am = in.readLong(), al = in.readLong();
                                if (am != 0 || al != 0) at = new UUID(am, al);
                            }
                            if (d >= dims.size()) throw new IOException("change " + id + " is corrupt");
                            entities.add(new Summoned(dims.get(d), new UUID(most, least), held, at));
                        }
                        case 2, 3 -> {
                            if (n == cap) {
                                cap *= 2;
                                dim = java.util.Arrays.copyOf(dim, cap);
                                pos = java.util.Arrays.copyOf(pos, cap);
                                before = java.util.Arrays.copyOf(before, cap);
                                after = java.util.Arrays.copyOf(after, cap);
                                tag = java.util.Arrays.copyOf(tag, cap);
                            }
                            dim[n] = in.readUnsignedByte();
                            pos[n] = in.readLong();
                            int bi = in.readInt(), ai = in.readInt();
                            if (bi < 0 || bi >= palette.size() || ai < 0 || ai >= palette.size()) throw new IOException("change " + id + " is corrupt");
                            before[n] = palette.get(bi);
                            after[n] = palette.get(ai);
                            tag[n] = type == 3 ? NbtIo.read(in, NbtAccounter.unlimitedHeap()) : null;
                            n++;
                        }
                        default -> throw new IOException("unknown record " + type);
                    }
                } catch (EOFException torn) {
                    // A crash mid-write: everything before the torn record is undoable.
                    break;
                }
            }
        }
        return new Records(dims, dim, pos, before, after, tag, n, players, entities);
    }

    private void trim() {
        long kept = 0;
        List<Long> ids = new ArrayList<>(index.keySet());
        for (int i = ids.size() - 1; i >= 0; i--) {
            JsonObject e = index.get(ids.get(i));
            kept += e.has("positions") ? e.get("positions").getAsLong() : 0;
            kept += e.has("entities") ? e.get("entities").getAsLong() : 0;
            kept += e.has("players") ? e.getAsJsonArray("players").size() : 0;
            if ((kept > MAX_POSITIONS || ids.size() - i > MAX_CHANGES) && !e.has("open")) {
                index.remove(ids.get(i));
                try {
                    Files.deleteIfExists(dir.resolve(ids.get(i) + ".bin"));
                } catch (IOException ignored) {
                    // Gone already.
                }
            }
        }
        total = Math.min(kept, MAX_POSITIONS);
    }

    private void load() {
        Path f = dir.resolve("index.json");
        // No index yet (a crash before any change ended and the index was first saved): change files still count.
        if (!Files.isRegularFile(f)) {
            recover();
            return;
        }
        try {
            JsonArray a = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray();
            for (var el : a) {
                JsonObject e = el.getAsJsonObject();
                long id = e.get("id").getAsLong();
                if (e.has("open")) {
                    // Open at the last stop or crash: what reached the file is undoable.
                    e.remove("open");
                    e.addProperty("interrupted", true);
                }
                index.put(id, e);
                next = Math.max(next, id + 1);
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Almighty journal: cannot read {}; earlier changes cannot be undone: {}", f, e.toString());
        }
        recover();
    }

    /** Change files the index does not list (a crash before the change ended): listed again from their header. */
    private void recover() {
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.newDirectoryStream(dir, "*.bin")) {
            for (Path f : files) {
                long id;
                try {
                    id = Long.parseLong(f.getFileName().toString().replace(".bin", ""));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (index.containsKey(id)) continue;
                try (DataInputStream in = new DataInputStream(Files.newInputStream(f))) {
                    if (in.readUnsignedByte() != 4) continue;
                    JsonObject head = JsonParser.parseString(in.readUTF()).getAsJsonObject();
                    head.addProperty("interrupted", true);
                    index.put(id, head);
                    next = Math.max(next, id + 1);
                } catch (IOException | RuntimeException e) {
                    LOG.warn("Almighty journal: {} has no readable header: {}", f, e.toString());
                }
            }
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot list {}: {}", dir, e.toString());
        }
    }

    private void save() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("index.json.tmp");
            JsonArray a = new JsonArray();
            for (JsonObject e : index.values()) a.add(e);
            Files.writeString(tmp, GSON.toJson(a), StandardCharsets.UTF_8);
            Files.move(tmp, dir.resolve("index.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.toString());
        }
    }
}
