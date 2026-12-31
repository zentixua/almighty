package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Calls that change what the whole server shares (the time, the weather, a game rule, the border, objectives, teams, boss
 * bars) go into the {@link GlobalLane}, so two requests that set the same thing each learn what holds in the end: the call answers after a settle
 * ({@link #settle}), and a player already answered is told ({@link #answered}). Server thread unless a method says otherwise.
 */
public final class GlobalChanges {
    private final GmServer gm;
    private final GlobalLane lane = new GlobalLane(System::currentTimeMillis, () -> GmConfig.GLOBAL_WINDOW_SECONDS.get() * 1000L);

    public GlobalChanges(GmServer gm) {
        this.gm = gm;
    }

    public GlobalLane lane() {
        return lane;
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
    public JsonArray run(Caller caller, JsonObject params, List<CommandZones.Shape> shapes, List<String> lines, LineRunner run) throws RpcException {
        JsonArray out = new JsonArray();
        for (int i = 0; i < lines.size(); i++) {
            JsonArray r = run.run(i);
            CommandZones.Shape shape = i < shapes.size() ? shapes.get(i) : null;
            if (shape != null && r.size() > 0 && r.get(0) instanceof JsonObject first) global(caller, params, shape, lines.get(i), first);
            out.addAll(r);
        }
        return out;
    }

    /** Whether a command's result says it ran (not failed, not an {@code execute} whose condition ran no branch). */
    private static boolean changed(JsonObject r) {
        return r.get("ok") instanceof JsonPrimitive ok && ok.getAsBoolean()
                && !(r.get("ran") instanceof JsonPrimitive ran && !ran.getAsBoolean());
    }

    /**
     * After one command ran (server thread): if it changed a global setting, it goes into the lane and its result gets
     * {@code global}: the setting, its lane number and the state after. Earlier requests it overrides that were already
     * answered ({@link #answered}) are told now. A command that failed, or an {@code execute} whose condition ran no
     * branch ({@code ran: false}), changed nothing.
     */
    private void global(Caller caller, JsonObject params, CommandZones.Shape s, String line, JsonObject r) {
        if (s.global() == null || !changed(r)) return;
        // The lane is between people: each is told when another's request changed what theirs set, whichever mind did it.
        String key = Holds.owner(null, caller.requester(), caller.name());
        String player = Consistency.player(gm.server(), caller.requester());
        String command = CommandWalk.unslash(line.strip());
        List<GlobalLane.Entry> tell = new ArrayList<>();
        String ticket = caller.requester() != null && params.get("for") instanceof JsonPrimitive t ? t.getAsString() : null;
        // Same setting, same value, as the parse reads it (#591); a command that ran parses, its text is the fallback.
        // Parsed with the server's source: a mod command that requires a player source falls back to its text, which never
        // equals a signature, so the lane reports an override rather than "same" (it errs towards telling; accepted).
        var dispatcher = CommandTree.of(gm.server());
        String same = CommandWalk.signature(dispatcher, dispatcher.parse(command, gm.server().createCommandSourceStack()));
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
        for (GlobalLane.Entry before : lane.overriddenBy(e)) {
            JsonObject o = new JsonObject();
            o.addProperty("lane", before.seq);
            if (before.player != null) o.addProperty("player", before.player);
            o.addProperty("agent", before.agent);
            o.addProperty("command", before.command);
            over.add(o);
        }
        if (!over.isEmpty()) event.add("overrides", over);
        gm.streams().append("system", Streams.Source.SERVER,
                Words.unknown(GmServer.typed("global", event), "command", "overrides"));
        for (GlobalLane.Entry before : tell) notice(before);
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
        settling.add(new Settle(gm.server().getTickCount() + ticks, read));
        return later;
    }

    private record Settle(int due, Runnable read) {}

    /** Settles waiting for their tick: added from any thread, run at tick end on the server thread ({@link #tick}). */
    private final ConcurrentLinkedQueue<Settle> settling = new ConcurrentLinkedQueue<>();

    /**
     * GameTest: settles wait past their tick, so two requests overlap within one however long a worker thread takes to make
     * the second (#565).
     */
    public volatile boolean testUnsettled;

    /** Whether a call waits for its settle. */
    public boolean settling() {
        return !settling.isEmpty();
    }

    /** Tick end (server thread): settles whose tick has come answer. */
    public void tick() {
        int now = gm.server().getTickCount();
        for (var it = settling.iterator(); it.hasNext(); ) {
            Settle s = it.next();
            if (s.due() > now || testUnsettled) continue;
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
        ServerPlayer p = Logins.player(gm.server(), e.requester);
        if (p == null) return;
        String lang = GmMessages.language(p);
        String after = String.format(Locale.ROOT, "%.1f", Math.max(0, by.time - e.time) / 1000.0);
        p.sendSystemMessage(by.player != null
                ? Prompts.line("almighty.global.overridden", lang, by.player, by.command, after)
                : Prompts.line("almighty.global.overridden_agent", lang, by.agent, by.command, after));
    }

    /** The state of a global setting now, read on the server thread. */
    public JsonElement state(String kind) {
        MinecraftServer server = gm.server();
        ServerLevel level = server.overworld();
        JsonObject s = new JsonObject();
        switch (kind) {
            case "time" -> {
                long t = Mc.dayTime(level);
                s.addProperty("day_time", t % 24000);
                long d = t % 24000;
                s.addProperty("phase", d < 12000 ? "day" : d < 13000 ? "sunset" : d < 23000 ? "night" : "sunrise");
            }
            case "weather" -> s.addProperty("weather", Mc.weather(level));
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
}
