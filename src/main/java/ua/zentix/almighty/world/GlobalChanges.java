package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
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
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Calls that change what the whole server shares (the time, the weather, a game rule, the border, objectives, teams, boss
 * bars): what a line changed goes into the journal's change, so an undo puts it back ({@link Globals}), and into the
 * {@link GlobalLane}, so two requests that set the same thing each learn what holds in the end: the later call's answer names
 * what it overrides, the earlier one's mind gets a note ({@link #tick}), and its player is told ({@link #answered}).
 * Server thread unless a method says otherwise.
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

    /**
     * Whether a script's or rule's command changes what only {@link #runRecorded} records: a global-lane setting
     * (its shape's {@code global}), an objective, team or boss bar it adds, or the score, team and boss bar edits nothing
     * records. Read from the same parse as the lane's ({@link CommandZones#shape}). Server thread.
     */
    public boolean unrecordedGlobal(ParseResults<CommandSourceStack> command) {
        CommandZones.Shape s = Consistency.shape(gm, command);
        return s != null && (s.global() != null || adds(s) || unrecorded(s));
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
            // What the line's global setting was before it, so its change can put it back on undo.
            Journal.Change change = Journal.current();
            Globals.Recorded before = change != null && shape != null && shape.global() != null
                    ? Globals.before(server, Globals.kind(shape.global(), shape.dim())) : null;
            Map<String, Set<String>> objectives = change != null && shape != null && adds(shape) ? Globals.added(server) : null;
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
     * The same for a whole function the owner runs in one go (vanilla's function execution, not line by line): the settings
     * its parsed lines name are read before and after it, and what changed goes into its change.
     */
    public JsonElement recordAround(List<CommandZones.Shape> shapes, Dispatch.ThrowingSupplier<JsonElement, RpcException> work) throws RpcException {
        Journal.Change change = Journal.current();
        if (change == null) return work.get();
        MinecraftServer server = gm.server();
        Map<String, Globals.Recorded> before = new LinkedHashMap<>();
        boolean objectives = false, unrecorded = false;
        for (CommandZones.Shape s : shapes) {
            if (s == null) continue;
            if (s.global() != null) before.computeIfAbsent(Globals.kind(s.global(), s.dim()), k -> Globals.before(server, k));
            objectives |= adds(s);
            unrecorded |= unrecorded(s);
        }
        Map<String, Set<String>> names = objectives ? Globals.added(server) : null;
        JsonElement out = work.get();
        for (Globals.Recorded b : before.values()) record(server, change, null, b, null);
        record(server, change, null, null, names);
        if (unrecorded) change.unrecorded();
        return out;
    }

    /** Whether a command's result says it ran (not failed, not an {@code execute} whose condition ran no branch). */
    private static boolean changed(JsonObject r) {
        return r.get("ok") instanceof JsonPrimitive ok && ok.getAsBoolean()
                && !(r.get("ran") instanceof JsonPrimitive ran && !ran.getAsBoolean());
    }

    /** What takes away an objective, team or boss bar, before its name. */
    private static final Map<String, String> REMOVE = Map.of("objective", "scoreboard objectives remove ", "team", "team remove ", "bossbar", "bossbar remove ");

    /**
     * A global setting a line changed goes into its change with what restores the value before; an
     * objective, team or boss bar it added, as its removal (a team or boss bar only while it is as the line left it);
     * other objective, team and boss bar edits, which nothing records, make the change's undo partial (scores:
     * {@code audit/CommandRecord}).
     */
    private static void record(MinecraftServer server, Journal.Change change, CommandZones.Shape shape, Globals.Recorded before,
                               Map<String, Set<String>> objectives) {
        if (before != null) {
            String after = Globals.fingerprint(server, before.kind());
            if (!after.equals(before.after())) change.global(before.kind(), after, before.restore());
        }
        if (objectives != null) {
            Map<String, Set<String>> now = Globals.added(server);
            for (String type : List.of("objective", "team", "bossbar")) {
                for (String name : now.get(type)) {
                    String kind = type + " " + name;
                    if (!objectives.get(type).contains(name)) change.global(kind, Globals.fingerprint(server, kind), List.of(REMOVE.get(type) + name));
                }
            }
        }
        if (shape != null && unrecorded(shape)) change.unrecorded();
    }

    /** Whether a command adds an objective, a team or a boss bar (each undone by removing it). */
    private static boolean adds(CommandZones.Shape s) {
        List<String> words = s.path();
        return objectiveAdd(words) || words.size() > 1 && (words.get(0).equals("team") || words.get(0).equals("bossbar")) && words.get(1).equals("add");
    }

    private static boolean objectiveAdd(List<String> words) {
        return words.size() > 2 && words.subList(0, 3).equals(List.of("scoreboard", "objectives", "add"));
    }

    /** Objective edits other than add, a score's display and trigger lock, team and boss bar edits other than add: undo does not put them back. */
    private static boolean unrecorded(CommandZones.Shape s) {
        List<String> words = s.path();
        if (words.size() < 2) return false;
        String next = words.get(1);
        return switch (words.get(0)) {
            case "scoreboard" -> !objectiveAdd(words) && !(next.equals("objectives") && words.contains("list"))
                    && !(next.equals("players") && !words.contains("display") && !words.contains("enable"));
            case "team" -> !next.equals("list") && !next.equals("add");
            case "bossbar" -> !next.equals("list") && !next.equals("get") && !next.equals("add");
            default -> false;
        };
    }

    /**
     * After one command ran (server thread): if it changed a global setting, it goes into the lane and its result gets
     * {@code global}: the setting, its lane number, the state after and what it {@code overrides}. Earlier requests it overrides that were already
     * answered ({@link #answered}) are told now. A command that failed, or an {@code execute} whose condition ran no
     * branch ({@code ran: false}), changed nothing.
     */
    private void global(Caller caller, JsonObject params, CommandZones.Shape s, String line, JsonObject r) {
        if (s.global() == null || !changed(r)) return;
        // The lane is between people: each is told when another's request changed what theirs set, whichever mind did it.
        // Work nobody asked for is its mind's.
        String key = caller.requester() == null ? caller.principal() : Holds.owner(null, caller.requester(), caller.name());
        String player = Consistency.player(gm.server(), caller.requester());
        String command = CommandWalk.unslash(line.strip());
        List<GlobalLane.Entry> tell = new ArrayList<>();
        String ticket = caller.requester() != null && params.get("for") instanceof JsonPrimitive t ? t.getAsString() : null;
        // Same setting, same value, as the parse reads it (#591); a command that ran parses, its text is the fallback.
        // Parsed with the server's source: a mod command that requires a player source falls back to its text, which never
        // equals a signature, so the lane reports an override rather than "same" (it errs towards telling; accepted).
        String same = CommandWalk.signature(CommandTree.of(gm.server()).parse(command, gm.server().createCommandSourceStack()));
        GlobalLane.Entry e = lane.changed(s.global(), command, same != null ? same : command, key, caller.requester(), ticket, player, caller.name(), tell);
        e.mind = caller.mind();
        e.by = gm.lines().actors(caller);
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
        if (!over.isEmpty()) {
            event.add("overrides", over);
            g.add("overrides", over.deepCopy());
        }
        gm.streams().append("system", Streams.Source.SERVER,
                Words.unknown(GmServer.typed("global", event), "command", "overrides"));
        for (GlobalLane.Entry before : tell) notice(before);
        toNote.addAll(lane.toNote(e));
    }

    /** Overridden changes whose minds hear of it at the end of this tick. */
    private final List<GlobalLane.Entry> toNote = new ArrayList<>();

    /**
     * Tick end: the minds whose changes were overridden learn it by one note each, however many settings a call changed, as
     * their own calls answered long ago. The mind that made the later change read it in its answer ({@code overrides}). An
     * agent without a mind has no inbox: it reads the {@code global} event.
     */
    public void tick() {
        if (toNote.isEmpty()) return;
        Map<String, List<GlobalLane.Entry>> minds = new LinkedHashMap<>();
        for (GlobalLane.Entry e : toNote) if (e.overriddenBy != null) minds.computeIfAbsent(e.mind, m -> new ArrayList<>()).add(e);
        toNote.clear();
        minds.forEach((mind, entries) -> {
            if (gm.minds().isLive(mind)) note(mind, entries);
        });
    }

    private void note(String mind, List<GlobalLane.Entry> entries) {
        List<String> said = new ArrayList<>();
        JsonArray global = new JsonArray();
        Set<Gate.Actor> by = new LinkedHashSet<>();
        for (GlobalLane.Entry e : entries) {
            GlobalLane.Entry later = e.overriddenBy;
            said.add(String.format(Locale.ROOT, "%s: after your /%s %s ran /%s", e.kind, e.command,
                    later.player != null ? later.player + "'s request" : later.agent, later.command));
            JsonObject o = new JsonObject();
            o.addProperty("kind", e.kind);
            o.addProperty("lane", e.seq);
            o.add("state", state(e.kind));
            o.add("then", e.describeLater());
            global.add(o);
            // It carries on the earlier call and quotes the later one: it acts for no more than the writers of both may.
            by.addAll(e.by);
            by.addAll(later.by);
        }
        JsonObject note = new JsonObject();
        note.addProperty("type", "note");
        note.addProperty("origin", "note");
        note.addProperty("text", "Another request changed what you had set (" + String.join("; ", said)
                + "). Look at what holds before you tell your player; do not set it back unasked.");
        note.add("global", global);
        gm.minds().note(mind, Streams.Source.SERVER, note, List.copyOf(by));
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
