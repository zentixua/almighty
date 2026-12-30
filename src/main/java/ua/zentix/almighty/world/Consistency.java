package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.CommandZones;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The world stays consistent when many workers act at once (VISION V22): {@link Holds} for block work in a box and
 * the {@link GlobalLane} for settings the whole server shares, wired to the calls that make them ({@code build},
 * {@code command}, {@code function}) and to the change journal. Server thread unless a method says otherwise.
 */
public final class Consistency {
    private final GmServer gm;
    private final Holds holds;
    private final GlobalLane lane;
    /**
     * GameTest only: the owners ({@link Holds#owner}) whose work holds and meets holds; null in production (all). Tests
     * share one agent and nearby places, so each test names its own owners ({@link #testHolds}); every
     * other test's work neither holds nor is refused.
     */
    private final java.util.Set<String> testOwners;

    public Consistency(GmServer gm) {
        this.gm = gm;
        this.testOwners = gm.server() instanceof net.minecraft.gametest.framework.GameTestServer
                ? java.util.concurrent.ConcurrentHashMap.newKeySet() : null;
        this.testQuiet = testOwners == null ? null : java.util.concurrent.ConcurrentHashMap.newKeySet();
        this.testSettling = testOwners == null ? null : java.util.concurrent.ConcurrentHashMap.newKeySet();
        this.holds = new Holds(System::currentTimeMillis, () -> GmConfig.HOLD_SECONDS.get() * 1000L,
                id -> gm.journal().describe(id) instanceof JsonObject m && m.has("open"));
        this.lane = new GlobalLane(System::currentTimeMillis, () -> GmConfig.GLOBAL_WINDOW_SECONDS.get() * 1000L);
        gm.journal().onEnd(this::ended);
    }

    /** GameTest: the work of these owners ({@link Holds#owner}) holds and meets holds ({@code on}), or no longer. */
    public void testHolds(boolean on, String... owners) {
        if (testOwners == null) return;
        for (String o : owners) {
            if (on) testOwners.add(o);
            else testOwners.remove(o);
        }
    }

    /**
     * GameTest only: owners whose global changes stay out of the lane while a test names them (a test of something
     * else that sets globals, such as undo, must not appear as a later change in the lane tests). The journal still
     * records them. Null in production.
     */
    private final java.util.Set<String> testQuiet;

    /**
     * GameTest only: requesters whose settles wait past their tick while a test names them, so two requests can be made
     * to overlap within the settle however long a worker thread waits between them (a call's parameters are checked on
     * the server thread first, so a loaded runner can spend the 20 ticks before the second call runs, #565). Other
     * requesters' settles answer as ever. Null in production.
     */
    private final java.util.Set<java.util.UUID> testSettling;

    /** GameTest: the settles of these requesters wait ({@code on}) until the test lets them answer. */
    public void testHoldSettles(boolean on, java.util.UUID... requesters) {
        if (testSettling == null) return;
        for (java.util.UUID r : requesters) {
            if (on) testSettling.add(r);
            else testSettling.remove(r);
        }
    }

    /** GameTest: nobody named any more, as at the start. */
    public void testReset() {
        if (testOwners == null) return;
        testOwners.clear();
        testQuiet.clear();
        testSettling.clear();
    }

    /** GameTest: this owner's global changes stay out of the lane ({@code on}), or enter it again. */
    public void testLaneQuiet(boolean on, String owner) {
        if (testQuiet == null) return;
        if (on) testQuiet.add(owner);
        else testQuiet.remove(owner);
    }

    /**
     * G13: whose hold meets one position for work of {@code owner} that declares no box first (a script's or rule's
     * write, a bot's break or placement), as a refusal line naming the holder (never their summary), or null.
     */
    public String heldAgainst(String owner, String dim, net.minecraft.core.BlockPos pos) {
        if (!holding(owner)) return null;
        int[] at = {pos.getX(), pos.getY(), pos.getZ()};
        Holds.Hold h = holds.conflict(owner, dim, at, at);
        if (h == null) return null;
        return String.format(Locale.ROOT, "Busy: %s (%s) holds %s %d %d %d .. %d %d %d; nothing was written there", h.who(), h.what, h.dim,
                h.lo[0], h.lo[1], h.lo[2], h.hi[0], h.hi[1], h.hi[2]);
    }

    /**
     * G13: whose hold a script's or rule's command meets, from its parse (the box it writes or names, as a command
     * call's claim reads it), or null. A command whose box is unknown before it runs (a moving {@code execute}) passes
     * here; its writes are held after its change ends, as any undeclared write. Server thread.
     */
    public String heldAgainst(String owner, CommandSourceStack source, String command) {
        if (!holding(owner) || holds.empty()) return null;
        CommandZones.Shape s;
        try {
            s = CommandZones.shape(ua.zentix.almighty.platform.CommandTree.of(gm.server()), source, command, gm.effects().table());
        } catch (RuntimeException e) {
            return null;
        }
        if (s == null || !s.boxKnown()) return null;
        Holds.Hold h = holds.conflict(owner, s.dim(), s.holdLo(), s.holdHi());
        if (h == null) return null;
        return String.format(Locale.ROOT, "Busy: %s (%s) holds %s %d %d %d .. %d %d %d; /%s did not run", h.who(), h.what, h.dim,
                h.lo[0], h.lo[1], h.lo[2], h.hi[0], h.hi[1], h.hi[2], command);
    }

    /**
     * G51: whether a script's or rule's command changes what only {@link #runRecorded} records: a global-lane setting
     * (its shape's {@code global}), an objective, team or boss bar it adds, or the score, team and boss bar edits nothing
     * records. Read from the same parse as the lane's ({@link CommandZones#shape}). Server thread.
     */
    public boolean unrecordedGlobal(CommandSourceStack source, String command) {
        CommandZones.Shape s;
        try {
            s = CommandZones.shape(ua.zentix.almighty.platform.CommandTree.of(gm.server()), source, command, gm.effects().table());
        } catch (RuntimeException e) {
            return false;
        }
        return s != null && (s.global() != null || adds(s) || unrecorded(s));
    }

    private boolean holding(String owner) {
        return testOwners == null || testOwners.contains(owner);
    }

    public Holds holds() {
        return holds;
    }

    public GlobalLane lane() {
        return lane;
    }

    /**
     * The name of the person work is for, or null when there is none or the server does not know it: from their id, not from
     * a ticket ({@code for} is a mind's to leave out or give as a name). From the snapshots and the profile cache alone,
     * since every call's claim asks. Any thread.
     */
    private String player(java.util.UUID requester) {
        if (requester == null) return null;
        String seen = ua.zentix.almighty.policy.Nodes.nameOf(requester);
        return seen != null ? seen : ua.zentix.almighty.platform.Mc.cachedName(gm.server(), requester);
    }

    /** Whose work a call's box is ({@link Holds#owner}). */
    private static String owner(Caller c) {
        return Holds.owner(c.mind(), c.requester(), c.name());
    }

    /** Whose work a change's writes are: the mind whose scope tree it acts in, as {@link #owner(Caller)} of its calls. */
    public static String owner(Journal.Change c) {
        return Holds.owner(ua.zentix.almighty.scope.ScopePaths.mind(c.scope), c.requester, c.agent);
    }

    /** A box block work is about to write in. */
    public record Box(String what, String dim, int[] lo, int[] hi) {}

    /**
     * Before block work for {@code caller}: refuse with 409 {@code busy} if another owner's work holds any of the
     * boxes, else hold them all for this call's journal change. In-process calls (GameTest, the server) neither wait
     * nor hold. {@code override: true} lets the owner's work through (anyone else's: 403). Returns the hold (null:
     * none taken), so a job may be named on it.
     */
    public Holds.Hold claim(Caller caller, JsonObject params, boolean owner, List<Box> boxes) throws RpcException {
        if (caller.agent() == null || boxes.isEmpty()) return null;
        boolean override = params.get("override") instanceof com.google.gson.JsonPrimitive o && o.isBoolean() && o.getAsBoolean();
        if (override && !owner) {
            throw new RpcException(403, "policy", "override: only the owner's work may write over a box another request holds");
        }
        String key = owner(caller);
        if (!holding(key)) return null;
        if (!override) {
            for (Box b : boxes) {
                Holds.Hold h = holds.conflict(key, b.dim(), b.lo(), b.hi());
                if (h != null) throw busy(h, b);
            }
        }
        Journal.Change change = Journal.current();
        String player = player(caller.requester());
        Holds.Hold last = null;
        for (Box b : boxes) {
            last = holds.take(change == null ? 0 : change.id, caller.requester(), player, caller.name(), caller.mind(), b.what(), b.dim(), b.lo(), b.hi());
        }
        if (change == null) holds.endNow(last);
        return last;
    }

    private RpcException busy(Holds.Hold h, Box b) {
        long now = System.currentTimeMillis();
        String when = h.ended == 0 ? "it is still running" : "it ended " + (now - h.ended) / 1000 + " s ago and the place is held "
                + Math.max(1, (h.ended + holds.holdMs() - now + 999) / 1000) + " s more";
        RpcException e = new RpcException(409, "busy", String.format(Locale.ROOT,
                "Busy: %s (%s) holds %s %d %d %d .. %d %d %d, which this %s meets; %s. Nothing was written. Tell your player whose"
                        + " work is there and choose: another place, or ask again after it is free.",
                h.who(), h.what, h.dim, h.lo[0], h.lo[1], h.lo[2], h.hi[0], h.hi[1], h.hi[2], b.what(), when));
        return e.detail("holder", h.describe(now, holds.holdMs()));
    }

    /**
     * The commands of a {@code command} or {@code function} call, parsed with the source they will run with:
     * their shapes (null for a line that does not parse or a macro line), boxes claimed for those whose edit box is
     * known before they run (no {@code execute} that moves them).
     */
    public List<CommandZones.Shape> commands(Caller caller, JsonObject params, CommandSourceStack source, List<String> lines,
                                             boolean owner) throws RpcException {
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(gm.server());
        var table = gm.effects().table();
        List<CommandZones.Shape> shapes = new ArrayList<>();
        List<Box> boxes = new ArrayList<>();
        for (String line : lines) {
            String t = line.strip();
            if (ua.zentix.almighty.policy.FunctionLines.command(t) == null || CommandZones.unchecked(t) != null) {
                shapes.add(null);
                continue;
            }
            CommandZones.Shape s;
            try {
                s = CommandZones.shape(dispatcher, source, t, table);
            } catch (RuntimeException e) {
                s = null;
            }
            shapes.add(s);
            if (s != null && s.boxKnown()) boxes.add(new Box("command " + root(s), s.dim(), s.holdLo(), s.holdHi()));
        }
        claim(caller, params, owner, boxes);
        return shapes;
    }

    private static String root(CommandZones.Shape s) {
        int run = s.literals().lastIndexOf("run");
        return run >= 0 && run + 1 < s.literals().size() ? s.literals().get(run + 1) : s.literals().isEmpty() ? "?" : s.literals().get(0);
    }

    /** Runs line {@code i} of a call and returns its results (one per command). */
    @FunctionalInterface
    public interface LineRunner {
        JsonArray run(int i) throws RpcException;
    }

    /**
     * Run a call's lines one at a time (server thread), each global setting a line changed going into the lane as soon
     * as it ran ({@link #global}): a later line that throws (refused at run time) cannot lose an earlier line's change.
     */
    public JsonArray runRecorded(Caller caller, JsonObject params, List<CommandZones.Shape> shapes, List<String> lines, LineRunner run)
            throws RpcException {
        JsonArray out = new JsonArray();
        MinecraftServer server = gm.server();
        for (int i = 0; i < lines.size(); i++) {
            CommandZones.Shape shape = i < shapes.size() ? shapes.get(i) : null;
            // E3.2: what the line's global setting was before it, so its change can put it back on undo.
            Journal.Change change = Journal.current();
            Globals.Recorded before = change != null && shape != null && shape.global() != null
                    ? Globals.before(server, Globals.kind(shape.global(), shape.dim())) : null;
            java.util.Map<String, java.util.Set<String>> objectives = change != null && shape != null && adds(shape) ? Globals.added(server) : null;
            JsonArray r = run.run(i);
            if (r.size() > 0 && r.get(0) instanceof JsonObject first) {
                if (shape != null) global(caller, params, shape, lines.get(i), first);
                if (change != null && changed(first)) record(server, change, shape, before, objectives);
            }
            out.addAll(r);
        }
        return out;
    }

    /**
     * E3.2 for a whole function the owner runs in one go (vanilla's function execution, not line by line): the settings
     * its parsed lines name are read before and after it, and what changed goes into its change.
     */
    public JsonElement recordAround(List<CommandZones.Shape> shapes, Dispatch.ThrowingSupplier<JsonElement, RpcException> work) throws RpcException {
        Journal.Change change = Journal.current();
        if (change == null) return work.get();
        MinecraftServer server = gm.server();
        java.util.Map<String, Globals.Recorded> before = new java.util.LinkedHashMap<>();
        boolean objectives = false, unrecorded = false;
        for (CommandZones.Shape s : shapes) {
            if (s == null) continue;
            if (s.global() != null) before.computeIfAbsent(Globals.kind(s.global(), s.dim()), k -> Globals.before(server, k));
            objectives |= adds(s);
            unrecorded |= unrecorded(s);
        }
        java.util.Map<String, java.util.Set<String>> names = objectives ? Globals.added(server) : null;
        JsonElement out = work.get();
        for (Globals.Recorded b : before.values()) record(server, change, null, b, null);
        record(server, change, null, null, names);
        if (unrecorded) change.unrecorded();
        return out;
    }

    /** Whether a command's result says it ran (not failed, not an {@code execute} whose condition ran no branch). */
    private static boolean changed(JsonObject r) {
        return r.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean()
                && !(r.get("ran") instanceof com.google.gson.JsonPrimitive ran && !ran.getAsBoolean());
    }

    /**
     * E3.2: a global setting a line changed goes into its change (record type 9) with what restores the value before; an
     * objective, team or boss bar it added, as its removal (G17; a team or boss bar only while it is as the line left it);
     * other objective, team and boss bar edits, which nothing records, make the change's undo partial (scores:
     * {@code audit/CommandRecord}).
     */
    private static void record(MinecraftServer server, Journal.Change change, CommandZones.Shape shape, Globals.Recorded before,
                               java.util.Map<String, java.util.Set<String>> objectives) {
        if (before != null) {
            String after = Globals.fingerprint(server, before.kind());
            if (!after.equals(before.after())) change.global(before.kind(), after, before.restore());
        }
        if (objectives != null) {
            var now = Globals.added(server);
            for (String name : now.get("objective")) {
                if (!objectives.get("objective").contains(name)) change.global("objective " + name, "exists", List.of("scoreboard objectives remove " + name));
            }
            for (String name : now.get("team")) {
                if (!objectives.get("team").contains(name)) change.global("team " + name, Globals.fingerprint(server, "team " + name), List.of("team remove " + name));
            }
            for (String id : now.get("bossbar")) {
                if (!objectives.get("bossbar").contains(id)) change.global("bossbar " + id, Globals.fingerprint(server, "bossbar " + id), List.of("bossbar remove " + id));
            }
        }
        if (shape != null && unrecorded(shape)) change.unrecorded();
    }

    /** The literal after the command's root (what {@code execute … run} runs), or null. */
    private static String second(CommandZones.Shape s) {
        int run = s.literals().lastIndexOf("run");
        int at = run >= 0 ? run + 2 : 1;
        return at < s.literals().size() ? s.literals().get(at) : null;
    }

    /** Whether a command adds an objective, a team or a boss bar (G17: each undone by removing it). */
    private static boolean adds(CommandZones.Shape s) {
        if (objectiveAdd(s)) return true;
        int run = s.literals().lastIndexOf("run");
        int at = run >= 0 ? run + 1 : 0;
        return s.literals().size() > at + 1 && (s.literals().get(at).equals("team") || s.literals().get(at).equals("bossbar"))
                && s.literals().get(at + 1).equals("add");
    }

    private static boolean objectiveAdd(CommandZones.Shape s) {
        int run = s.literals().lastIndexOf("run");
        int at = run >= 0 ? run + 1 : 0;
        return s.literals().size() > at + 2 && s.literals().get(at).equals("scoreboard") && s.literals().get(at + 1).equals("objectives")
                && s.literals().get(at + 2).equals("add");
    }

    /** Objective edits other than add, a score's display and trigger lock, team and boss bar edits other than add: undo does not put them back. */
    private static boolean unrecorded(CommandZones.Shape s) {
        String root = root(s), next = second(s);
        if (next == null) return false;
        return switch (root) {
            case "scoreboard" -> !objectiveAdd(s) && !(next.equals("objectives") && s.literals().contains("list"))
                    && !(next.equals("players") && !s.literals().contains("display") && !s.literals().contains("enable"));
            case "team" -> !next.equals("list") && !next.equals("add");
            case "bossbar" -> !next.equals("list") && !next.equals("get") && !next.equals("add");
            default -> false;
        };
    }

    /**
     * After one command ran (server thread): if it changed a global setting, it goes into the lane and its result gets
     * {@code global}: the setting, its lane number and the state after. Earlier requests it overrides that were already
     * answered ({@link #answered}) are told now. A command that failed, or an {@code execute} whose condition ran no
     * branch ({@code ran: false}), changed nothing.
     */
    public void global(Caller caller, JsonObject params, CommandZones.Shape s, String line, JsonObject r) {
        if (s == null || s.global() == null) return;
        if (!(r.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean())) return;
        if (r.get("ran") instanceof com.google.gson.JsonPrimitive ran && !ran.getAsBoolean()) return;
        // The lane is between people: each is told when another's request changed what theirs set, whichever mind did it.
        String key = Holds.owner(null, caller.requester(), caller.name());
        if (testQuiet != null && testQuiet.contains(key)) return;
        String player = player(caller.requester());
        String command = line.strip();
        command = ua.zentix.almighty.policy.CommandWalk.unslash(command);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        String ticket = caller.requester() != null && params.get("for") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
        // Same setting, same value, as the parse reads it (#591); a command that ran parses, its text is the fallback.
        // Parsed with the server's source: a mod command that requires a player source falls back to its text, which never
        // equals a signature, so the lane reports an override rather than "same" (it errs towards telling; accepted).
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(gm.server());
        String same = ua.zentix.almighty.policy.CommandWalk.signature(dispatcher, dispatcher.parse(command, gm.server().createCommandSourceStack()));
        GlobalLane.Entry e = lane.changed(s.global(), command, same != null ? same : command, key, caller.requester(), ticket, player, caller.name(), tell);
        JsonObject g = new JsonObject();
        g.addProperty("kind", e.kind);
        g.addProperty("lane", e.seq);
        g.add("state", state(e.kind));
        r.add("global", g);
        JsonObject event = new JsonObject();
        event.addProperty("kind", e.kind);
        event.addProperty("command", command);
        event.addProperty("lane", e.seq);
        if (player != null) event.addProperty("player", player);
        event.addProperty("agent", caller.name());
        JsonArray over = new JsonArray();
        for (GlobalLane.Entry before : earlierOverridden(e)) {
            JsonObject o = new JsonObject();
            o.addProperty("lane", before.seq);
            if (before.player != null) o.addProperty("player", before.player);
            o.addProperty("agent", before.agent);
            o.addProperty("command", before.command);
            over.add(o);
        }
        if (!over.isEmpty()) event.add("overrides", over);
        gm.streams().append("system", ua.zentix.almighty.stream.Streams.Source.SERVER,
                ua.zentix.almighty.stream.Words.unknown(ua.zentix.almighty.GmServer.typed("global", event), "command", "overrides"));
        for (GlobalLane.Entry before : tell) notice(before);
    }

    private List<GlobalLane.Entry> earlierOverridden(GlobalLane.Entry by) {
        List<GlobalLane.Entry> out = new ArrayList<>();
        for (long seq = by.seq - 1; seq > 0 && seq > by.seq - GlobalLane.KEPT; seq--) {
            GlobalLane.Entry e = lane.get(seq);
            if (e == null) break;
            if (e.overriddenBy == by) out.add(e);
        }
        return out;
    }

    /**
     * The settle: a result with a global change answers {@code global_settle_ms} later, counted in server ticks (50 ms
     * each, so 20 ticks at 20 TPS), with the state then and, under {@code then}, a later change of the same setting by
     * another request: the agent tells its player what holds, not what it asked for. Counted in ticks, not wall time:
     * a call queued before the settle ends always runs before it (in GameTest too, however fast ticks go), and no pool
     * thread or timer is involved; the read runs at tick end on the server thread, in the caller's scope.
     */
    public CompletableFuture<JsonElement> settle(Caller caller, JsonElement results) {
        JsonArray out = commandResults(results);
        if (out == null || !hasGlobal(out)) return CompletableFuture.completedFuture(results);
        int ticks = Math.max(1, (GmConfig.GLOBAL_SETTLE_MS.get() + 49) / 50);
        CompletableFuture<JsonElement> later = new CompletableFuture<>();
        Runnable read = () -> {
            try {
                Dispatch.as(caller, () -> {
                    for (JsonElement el : out) {
                        if (!(el instanceof JsonObject r) || !(r.get("global") instanceof JsonObject g)) continue;
                        GlobalLane.Entry e = lane.get(g.get("lane").getAsLong());
                        if (e == null) continue;
                        g.add("state", state(e.kind));
                        if (e.overriddenBy != null) {
                            g.add("then", e.describeLater());
                            g.addProperty("note", "Another request changed this setting after yours: tell your player what holds now (state), not what they asked for.");
                        }
                    }
                    return null;
                });
                later.complete(results);
            } catch (RuntimeException x) {
                later.completeExceptionally(x);
            }
        };
        settling.add(new Settle(gm.server().getTickCount() + ticks, caller.requester(), read));
        return later;
    }

    private record Settle(int due, java.util.UUID requester, Runnable read) {}

    /** Settles waiting for their tick: added from any thread, run at tick end on the server thread ({@link #tick}). */
    private final java.util.concurrent.ConcurrentLinkedQueue<Settle> settling = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Whether a call waits for its settle. */
    public boolean settling() {
        return !settling.isEmpty();
    }

    /** Tick end (server thread): settles whose tick has come answer. */
    public void tick() {
        int now = gm.server().getTickCount();
        for (var it = settling.iterator(); it.hasNext(); ) {
            Settle s = it.next();
            if (s.due() > now || testSettling != null && s.requester() != null && testSettling.contains(s.requester())) continue;
            it.remove();
            s.read().run();
        }
    }

    /** Server stop: waiting settles answer with what they have (nothing reads the world any more). */
    public void stop() {
        for (Settle s; (s = settling.poll()) != null; ) s.read().run();
    }

    /** A command call's per-command results: the array itself, or a by-effect function's {@code results}. */
    public static JsonArray commandResults(JsonElement results) {
        if (results instanceof JsonArray a) return a;
        if (results instanceof JsonObject o && o.get("results") instanceof JsonArray a) return a;
        return null;
    }

    private static boolean hasGlobal(JsonArray out) {
        for (JsonElement el : out) if (el instanceof JsonObject r && r.has("global")) return true;
        return false;
    }

    /**
     * The request with {@code ticket} has been answered (its receipt went, the agent's closing reply went, or a call
     * of it returned with no receipt waiting): its global changes are told from now on, and one another request has
     * already overridden is told at once, after that answer.
     */
    public void answered(String ticket) {
        for (GlobalLane.Entry e : lane.answered(ticket)) notice(e);
    }

    /** Tell the earlier requester what holds now: whose request ran what, how long after theirs. */
    private void notice(GlobalLane.Entry e) {
        GlobalLane.Entry by = e.overriddenBy;
        if (by == null || e.requester == null) return;
        ServerPlayer p = ua.zentix.almighty.policy.Logins.player(gm.server(), e.requester);
        if (p == null) return;
        String lang = ua.zentix.almighty.feed.GmMessages.language(p);
        String after = String.format(Locale.ROOT, "%.1f", Math.max(0, by.time - e.time) / 1000.0);
        p.sendSystemMessage(by.player != null
                ? ua.zentix.almighty.policy.Prompts.line("almighty.global.overridden", lang, by.player, by.command, after)
                : ua.zentix.almighty.policy.Prompts.line("almighty.global.overridden_agent", lang, by.agent, by.command, after));
    }

    /** The state of a global setting now, read on the server thread. */
    public JsonElement state(String kind) {
        MinecraftServer server = gm.server();
        ServerLevel level = server.overworld();
        JsonObject s = new JsonObject();
        switch (kind) {
            case "time" -> {
                long t = ua.zentix.almighty.platform.Mc.dayTime(level);
                s.addProperty("day_time", t % 24000);
                long d = t % 24000;
                s.addProperty("phase", d < 12000 ? "day" : d < 13000 ? "sunset" : d < 23000 ? "night" : "sunrise");
            }
            case "weather" -> s.addProperty("weather", ua.zentix.almighty.platform.Mc.weather(level));
            case "difficulty" -> s.addProperty("difficulty", server.getWorldData().getDifficulty().getSerializedName());
            case "worldborder" -> {
                s.addProperty("size", level.getWorldBorder().getSize());
                s.addProperty("center_x", level.getWorldBorder().getCenterX());
                s.addProperty("center_z", level.getWorldBorder().getCenterZ());
            }
            default -> {
                // Another lane setting (a mod's, a datapack's, the spawn point): the lane knows only the command that set it.
                if (!kind.startsWith("gamerule ")) break;
                // A game rule: vanilla's own query answers, whatever the version's rule API looks like.
                JsonArray r = CommandRunner.runInternal(server, level, Vec3.ZERO, List.of(kind));
                if (r.size() > 0 && r.get(0) instanceof JsonObject o && o.get("output") instanceof JsonArray lines && !lines.isEmpty()) {
                    s.addProperty("text", lines.get(0).getAsString());
                }
            }
        }
        return s;
    }

    /**
     * A journal change has ended (server thread or not): its declared hold starts to run out, or, if it declared
     * none, the box it wrote is held from now. Rules' and in-process changes hold nothing.
     */
    private void ended(Journal.Change c, Map<String, int[][]> bounds) {
        Runnable r = () -> {
            if (c.agent.equals(Caller.INTERNAL.name()) || c.method.startsWith("rule ") || !holding(owner(c))) {
                return;
            }
            holds.ended(c.id, c.requester, player(c.requester), c.agent, ua.zentix.almighty.scope.ScopePaths.mind(c.scope), c.method, bounds);
        };
        if (gm.server().isSameThread()) r.run();
        else gm.server().execute(r);
    }

}
