package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.act.Begun;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.act.Landings;
import ua.zentix.almighty.act.ProfileNames;
import ua.zentix.almighty.act.Searches;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.policy.FunctionLines;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectDecisions;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The {@code command} and {@code function} methods of {@link Api}: decided by effect, recorded line by line in the
 * lane (VISION V22), marked with what undo covers.
 */
final class ApiCommands {
    private ApiCommands() {}

    /** {@code command} and {@code function}: decided by effect for an agent, run in-process at level 4 otherwise. */
    static void register(GmServer gm, Map<String, Method> m) {
        MinecraftServer server = gm.server();
        m.put("command", a -> {
            Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            List<String> lines = a.strings("commands");
            // What its lines search for is found off the tick; the call answers once it is.
            var searches = gm.searches().call(gm);
            Begun begun = Begun.here(server);
            return settled(gm, a, ProfileNames.known(gm, begun, lines, () -> {
                // E6.1: stop alone runs through the restart wrapper; the deny list lets it through only as a call of its own.
                // Decided on the fixed line, never on the agent's text (kind server.restart, the owner's by default).
                if (lines.size() == 1 && DenyList.plainStop(lines.get(0))) {
                    if (r != null) gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), List.of("stop"), true);
                    return gm.stopServer();
                }
                // F5: an agent's call is decided by effect in this task, then run. In-process (the console, the server,
                // GameTest) nothing is decided or charged: level 4.
                EffectDecisions.ByEffect decided = r == null ? null : gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), lines, true);
                CommandRunner.As as = decided == null ? CommandRunner.As.GM : decided.as();
                gm.effectDecisions().commandZone(a, as, false);
                if (decided != null) {
                    searches.admit(decided.effects());
                    Landings.loaded(gm, begun, decided.effects());
                }
                // Box holds and the global lane (VISION V22): refused where another request's work is held, before anything is charged.
                var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, as), lines, r == null || r.owner());
                if (decided == null) return commandsRecorded(gm, a, as, shapes, lines, searches);
                charge(gm, a, decided);
                return undoable(decided.effects(), commandsRecorded(gm, a, as, shapes, lines, searches));
            }).thenCompose(searches::answer));
        });
        m.put("function", a -> {
            if (a.caller().agent() != null && a.has("args") && !a.raw().get("args").isJsonObject()) {
                throw RpcException.badRequest("args: an object of macro values");
            }
            Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            List<String> lines = Confirmations.commands("function", a.raw());
            return settled(gm, a, ProfileNames.known(gm, Begun.here(server), lines, () -> r == null || r.owner() ? functionWhole(gm, a, r, lines) : functionByLine(gm, a, r, lines)));
        });
    }

    /**
     * {@code out} once its global settings settled. That waits on the server thread's ticks: only a call from another thread
     * (the bridge) may wait for it; one on the server thread (GameTest, in-process) answers at once, or a join there would deadlock.
     */
    private static CompletableFuture<JsonElement> settled(GmServer gm, Args a, CompletableFuture<JsonElement> out) {
        return gm.server().isSameThread() ? out : out.thenCompose(done -> gm.consistency().settle(a.caller(), done));
    }

    /** Takes what a decided call or line takes from the quotas and keeps what it was decided on, just before it runs. */
    private static void charge(GmServer gm, Args a, EffectDecisions.ByEffect decided) throws RpcException {
        gm.gate().charge(a.caller().name(), a.caller().requester(), decided.takes(), decided.explosions(), decided.size());
        gm.effectDecisions().record(decided);
    }

    /**
     * A command call's lines run one at a time with the same source, each global setting recorded in the lane as soon
     * as its line ran (VISION V22): a later line refused at run time does not lose it.
     */
    private static JsonElement commandsRecorded(GmServer gm, Args a, CommandRunner.As as, List<CommandZones.Shape> shapes, List<String> lines,
                                                Searches.Call searches) throws RpcException {
        if (lines.isEmpty() || lines.size() > CommandRunner.MAX_COMMANDS) {
            throw RpcException.badRequest("commands: 1 to " + CommandRunner.MAX_COMMANDS + " commands");
        }
        CommandRunner runner = CommandRunner.call(gm.server(), a, as, searches);
        JsonArray out = gm.consistency().runRecorded(a.caller(), a.raw(), shapes, lines, i -> one(runner.run(lines.get(i))));
        searches.submit();
        return out;
    }

    private static JsonArray one(JsonObject result) {
        JsonArray out = new JsonArray();
        out.add(result);
        return out;
    }

    /** The call's parameters with {@code commands} set to one line (a function's line-by-line run): the rest is shared, not copied. */
    private static Args oneLine(Args a, String line) {
        JsonObject call = new JsonObject();
        for (var e : a.raw().entrySet()) if (!e.getKey().equals("lines") && !e.getKey().equals("args")) call.add(e.getKey(), e.getValue());
        JsonArray commands = new JsonArray();
        commands.add(line);
        call.add("commands", commands);
        return new Args(call, a.caller());
    }

    /**
     * E3.8 (ADR-2): each command's result says what an undo of its change can bring back, its effect's table value
     * ({@code journal|partial|none}); a result that is not one per command (the owner's function) gets the weakest.
     */
    private static JsonElement undoable(List<Effect> effects, JsonElement out) {
        markUnrestorable(effects, out);
        if (out instanceof JsonArray list) {
            Map<String, String> by = new java.util.HashMap<>();
            for (var e : effects) if (e.undoable() != null) by.putIfAbsent(bare(e.command()), e.undoable());
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && JsonFields.string(o, "command") instanceof String command) {
                    String u = by.get(bare(command));
                    if (u != null) o.addProperty("undoable", u);
                }
            }
        } else if (out instanceof JsonObject o) {
            EffectTable.Undoable weakest = null;
            for (var e : effects) {
                if (e.undoable() == null) continue;
                weakest = EffectTable.Undoable.min(weakest,
                        EffectTable.Undoable.valueOf(e.undoable().toUpperCase(java.util.Locale.ROOT)));
            }
            if (weakest != null) o.addProperty("undoable", weakest.id());
        }
        return out;
    }

    /**
     * G59: a call that ran an effect undo does not fully bring back (its table entry's {@code undoable} is none or partial)
     * marks its change partial, so the receipt and the result say "not fully undoable" beside [Undo]. Reads and chat are
     * not counted: nothing of theirs needs bringing back.
     */
    private static void markUnrestorable(List<Effect> effects, JsonElement out) {
        Journal.Change c = Journal.current();
        if (c == null || Decisions.failed(out) && !(out instanceof JsonArray)) return;
        java.util.Set<String> ran = new java.util.HashSet<>();
        if (out instanceof JsonArray list) {
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && o.has("command") && o.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean()) {
                    ran.add(bare(o.get("command").getAsString()));
                }
            }
        }
        for (var e : effects) {
            String u = e.undoable(), kind = e.kind();
            if (u == null || u.equals("journal") || kind == null || kind.equals("read") || kind.startsWith("chat.")) continue;
            if (out instanceof JsonArray && !ran.contains(bare(e.command()))) continue;
            c.unrestorable();
            return;
        }
    }

    private static String bare(String command) {
        String t = command.strip();
        return CommandWalk.unslash(t);
    }

    /**
     * The owner's function, and one called in-process ({@code r} null: nothing decided), in one go at level 4: vanilla runs
     * its lines. The journal records it around the whole run, its lines' boxes, spawn places and item targets read before it
     * ({@code CommandRecord.around}), and the global settings they change go into its change (E3.2).
     */
    private static JsonElement functionWhole(GmServer gm, Args a, Gate.Rights r, List<String> lines) throws RpcException {
        EffectDecisions.ByEffect decided = r == null ? null : gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), commands(lines), true);
        CommandRunner.As as = decided == null ? CommandRunner.As.GM : decided.as();
        gm.effectDecisions().commandZone(a, as, true);
        // Box holds (VISION V22), of the lines whose edit box is known before they run (no macro, no moving execute). The
        // owner's own work holds its boxes too; it is not refused by others'.
        var source = CommandRunner.sourceFor(gm.server(), a, as);
        var shapes = gm.consistency().commands(a.caller(), a.raw(), source, lines, true);
        if (decided != null) gm.effectDecisions().record(decided);
        JsonElement out = gm.consistency().recordAround(shapes, () -> gm.commandRecord().around(source, lines, () -> CommandRunner.function(gm.server(), a, as)));
        return decided == null ? out : undoable(decided.effects(), out);
    }

    /** The lines of a function that run a command, without the rest (comments, blank lines). */
    private static List<String> commands(List<String> lines) {
        return lines.stream().map(FunctionLines::command).filter(java.util.Objects::nonNull).toList();
    }

    /**
     * F5 (design 2.4): a function below the owner. Its lines (macros filled in, continuations joined) run as a sequence of
     * commands, each decided by effect at its turn in this one task, since a line's targets depend on the lines before
     * it. A refusal of the first line is the call's (403); a later refused line stops the rest, and the call answers with
     * what ran ({@code ok: false}, {@code stopped}: the line, its refusal and {@code ran_lines}), so the requester's
     * receipt and [Undo] cover the lines that ran and a retry under the same key does not run them again. A map reset
     * asks before any line runs: one after earlier lines is refused (a yes would run them twice). Lost: {@code return
     * run} across lines.
     */
    private static JsonElement functionByLine(GmServer gm, Args a, Gate.Rights r, List<String> all) throws RpcException {
        MinecraftServer server = gm.server();
        List<String> lines = commands(all);
        if (lines.size() > CommandRunner.MAX_LINES) throw RpcException.badRequest("lines: at most " + CommandRunner.MAX_LINES + " lines");
        JsonArray results = new JsonArray();
        boolean ok = true;
        int ran = 0;
        long volume = 0;
        for (String line : lines) {
            EffectDecisions.ByEffect decided;
            Args lineArgs = oneLine(a, line);
            List<CommandZones.Shape> shapes;
            try {
                decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), List.of(line), ran == 0);
                // The call's volume bound over its lines so far (E2.10): a line that would pass it stops here.
                volume += CommandVolume.of(decided.effects());
                CommandVolume.check(volume);
                // Box holds (VISION V22): a line meeting another request's held box stops here as a refusal would.
                shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, lineArgs, decided.as()),
                        List.of(line), false);
            } catch (RpcException e) {
                e.detail("ran_lines", new com.google.gson.JsonPrimitive(ran));
                e.detail("line", new com.google.gson.JsonPrimitive(line));
                if (ran == 0) throw e;
                JsonObject stopped = e.details().deepCopy();
                stopped.addProperty("status", e.status());
                stopped.addProperty("error", e.getMessage());
                JsonObject out = new JsonObject();
                out.addProperty("function", lines.size() + " lines");
                out.addProperty("ok", false);
                out.add("results", results);
                out.add("stopped", stopped);
                return out;
            }
            gm.effectDecisions().commandZone(lineArgs, decided.as(), false);
            // The global lane (VISION V22): this line's setting is recorded once it ran.
            charge(gm, a, decided);
            CommandRunner runner = CommandRunner.call(server, lineArgs, decided.as(), null);
            // The lane and the journal (E3.2): the line's global setting is numbered and recorded once it ran.
            for (JsonElement res : undoable(decided.effects(), gm.consistency().runRecorded(a.caller(), a.raw(), shapes, List.of(line),
                    i -> one(runner.run(line)))).getAsJsonArray()) {
                results.add(res);
                if (res.isJsonObject() && !res.getAsJsonObject().get("ok").getAsBoolean()) ok = false;
            }
            ran++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("function", lines.size() + " lines");
        out.addProperty("ok", ok);
        out.add("results", results);
        return out;
    }
}
