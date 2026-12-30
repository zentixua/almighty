package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.act.ProfileNames;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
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
            ua.zentix.almighty.policy.Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            // The settle waits on the server thread's queue: only a call from another thread (the bridge) may wait for it;
            // one on the server thread (GameTest, in-process) answers at once, or a join there would deadlock.
            boolean settles = !server.isSameThread();
            // What its lines search for is found off the tick; the call answers once it is.
            var searches = gm.searches().call(gm);
            return ProfileNames.known(gm, a.strings("commands"), () -> {
                java.util.List<String> cmds = ua.zentix.almighty.policy.Confirmations.commands("command", a.raw());
                // E6.1: stop alone runs through the restart wrapper, decided as any command (kind server.restart, the
                // owner's by default); the deny list lets it through only as a call of its own.
                List<String> typed = a.strings("commands");
                if (typed.size() == 1 && ua.zentix.almighty.policy.DenyList.plainStop(typed.get(0))) {
                    // Decided on the fixed line, never on the agent's text (kind server.restart, review of E6.1).
                    if (r != null) gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), List.of("stop"), true);
                    return gm.stopServer();
                }
                // An agent's call is decided by effect here (one path, E1.6); a chat button's own tp too, as the clicker's
                // own request (kind self.move, E0.7).
                if (r != null) {
                    // F5: decided by effect in this task, then run; no question but a map reset's.
                    var decided = gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), cmds, true);
                    gm.effectDecisions().commandZone(a, decided.as(), false);
                    // Box holds and the global lane (VISION V22), as on the path below: claimed before anything is charged.
                    List<String> lines = a.strings("commands");
                    var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, decided.as()), lines,
                            r.owner());
                    gm.gate().charge(a.caller().name(), a.caller().requester(), decided.takes(), decided.explosions(), decided.size());
                    gm.effectDecisions().record(decided);
                    return undoable(decided.effects(), commandsRecorded(gm, a, decided.as(), shapes, lines, searches));
                }
                // In-process (the console, the server, GameTest): level 4, nothing decided or charged.
                CommandRunner.As as = gm.effectDecisions().commandAs(null);
                gm.effectDecisions().commandZone(a, as, false);
                // Box holds and the global lane (VISION V22): refuse block edits where another request's work is held,
                // record global settings in the order they ran.
                List<String> lines = a.strings("commands");
                var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, as), lines, true);
                return commandsRecorded(gm, a, as, shapes, lines, searches);
            }).thenCompose(searches::answer)
                    .thenCompose(out -> settles ? gm.globalChanges().settle(a.caller(), out) : CompletableFuture.completedFuture(out));
        });
        m.put("function", a -> {
            if (a.caller().agent() != null && a.has("args") && !a.raw().get("args").isJsonObject()) {
                throw RpcException.badRequest("args: an object of macro values");
            }
            ua.zentix.almighty.policy.Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            boolean settles = !server.isSameThread();
            List<String> commands = ua.zentix.almighty.policy.Confirmations.commands("function", a.raw());
            if (r != null) {
                // Line by line, so each line's global setting reaches the lane (VISION V22) and the result settles.
                return ProfileNames.known(gm, commands, () -> functionByEffect(gm, a, r))
                        .thenCompose(out -> settles ? gm.globalChanges().settle(a.caller(), out) : CompletableFuture.completedFuture(out));
            }
            return ProfileNames.known(gm, commands, () -> {
                // In-process: level 4, the whole function at once.
                CommandRunner.As as = gm.effectDecisions().commandAs(null);
                gm.effectDecisions().commandZone(a, as, true);
                // Box holds (VISION V22): lines whose edit box is known before they run (no macro, no moving execute).
                var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, as), a.strings("lines"), true);
                // E3.2: the global settings its lines change go into its change.
                return gm.globalChanges().recordAround(shapes, () -> functionRecorded(gm, a, as));
            });
        });
    }

    /**
     * A command call's lines run one at a time with the same source, each global setting recorded in the lane as soon
     * as its line ran (VISION V22): a later line refused at run time does not lose it.
     */
    private static JsonElement commandsRecorded(GmServer gm, Args a, CommandRunner.As as, List<ua.zentix.almighty.policy.CommandZones.Shape> shapes,
                                                List<String> lines, ua.zentix.almighty.act.Searches.Call searches) throws RpcException {
        if (lines.isEmpty() || lines.size() > CommandRunner.MAX_COMMANDS) {
            throw RpcException.badRequest("commands: 1 to " + CommandRunner.MAX_COMMANDS + " commands");
        }
        searches.admit(CommandRunner.sourceFor(gm.server(), a, as), lines);
        JsonArray out = gm.globalChanges().runRecorded(a.caller(), a.raw(), shapes, lines,
                i -> CommandRunner.commands(gm.server(), oneLine(a, lines.get(i)), as, searches).getAsJsonArray());
        searches.submit();
        return out;
    }

    /**
     * A function the owner runs in one go (vanilla runs its lines): the journal records it around the whole run, its
     * lines' boxes, spawn places and item targets read before it ({@code CommandRecord.around}).
     */
    private static JsonElement functionRecorded(GmServer gm, Args a, CommandRunner.As as) throws RpcException {
        var source = CommandRunner.sourceFor(gm.server(), a, as);
        var lines = ua.zentix.almighty.policy.Confirmations.commands("function", a.raw());
        return gm.commandRecord().around(source, lines, () -> CommandRunner.function(gm.server(), a, as));
    }

    /** The call's parameters with {@code commands} set to one line (functions' line-by-line runs). */
    private static Args oneLine(Args a, String line) {
        JsonObject one = a.raw().deepCopy();
        one.remove("lines");
        one.remove("args");
        JsonArray c = new JsonArray();
        c.add(line);
        one.add("commands", c);
        return new Args(one, a.caller());
    }

    /**
     * E3.8 (ADR-2): each command's result says what an undo of its change can bring back, its effect's table value
     * ({@code journal|partial|none}); a result that is not one per command (the owner's function) gets the weakest.
     */
    private static JsonElement undoable(List<ua.zentix.almighty.policy.effect.Effect> effects, JsonElement out) {
        markUnrestorable(effects, out);
        if (out instanceof JsonArray list) {
            Map<String, String> by = new java.util.HashMap<>();
            for (var e : effects) if (e.undoable() != null) by.putIfAbsent(bare(e.command()), e.undoable());
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && ua.zentix.almighty.platform.JsonFields.string(o, "command") instanceof String command) {
                    String u = by.get(bare(command));
                    if (u != null) o.addProperty("undoable", u);
                }
            }
        } else if (out instanceof JsonObject o) {
            ua.zentix.almighty.policy.effect.EffectTable.Undoable weakest = null;
            for (var e : effects) {
                if (e.undoable() == null) continue;
                weakest = ua.zentix.almighty.policy.effect.EffectTable.Undoable.min(weakest,
                        ua.zentix.almighty.policy.effect.EffectTable.Undoable.valueOf(e.undoable().toUpperCase(java.util.Locale.ROOT)));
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
    private static void markUnrestorable(List<ua.zentix.almighty.policy.effect.Effect> effects, JsonElement out) {
        ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
        if (c == null || ua.zentix.almighty.policy.Decisions.failed(out) && !(out instanceof JsonArray)) return;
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
        return ua.zentix.almighty.policy.CommandWalk.unslash(t);
    }

    /**
     * F5 (design 2.4): a function by effect. The owner's runs as a real function at level 4. Below the owner its lines
     * (macros filled in, continuations joined) run as a sequence of commands, each decided by effect at its turn in
     * this one task, since a line's targets depend on the lines before it. A refusal of the first line is the call's
     * (403); a later refused line stops the rest, and the call answers with what ran ({@code ok: false},
     * {@code stopped}: the line, its refusal and {@code ran_lines}), so the requester's receipt and [Undo] cover the
     * lines that ran and a retry under the same key does not run them again. A map reset asks before any line runs:
     * one after earlier lines is refused (a yes would run them twice). Lost below the owner: {@code return run} across
     * lines.
     */
    private static JsonElement functionByEffect(GmServer gm, Args a, ua.zentix.almighty.policy.Gate.Rights r) throws RpcException {
        MinecraftServer server = gm.server();
        java.util.List<String> lines = new ArrayList<>();
        for (String l : ua.zentix.almighty.policy.Confirmations.commands("function", a.raw())) {
            String t = ua.zentix.almighty.policy.FunctionLines.command(l);
            if (t != null) lines.add(t);
        }
        if (lines.size() > CommandRunner.MAX_LINES) throw RpcException.badRequest("lines: at most " + CommandRunner.MAX_LINES + " lines");
        if (r.owner()) {
            var decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), lines, true);
            gm.effectDecisions().commandZone(a, decided.as(), true);
            // Box holds (VISION V22): the owner's own work holds its boxes too (it is not refused by them).
            var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, decided.as()), lines, true);
            gm.effectDecisions().record(decided);
            // E3.2: the global settings its lines change go into its change (one go: vanilla runs the function).
            return undoable(decided.effects(), gm.globalChanges().recordAround(shapes, () -> functionRecorded(gm, a, decided.as())));
        }
        JsonArray results = new JsonArray();
        boolean ok = true;
        int ran = 0;
        long volume = 0;
        for (String line : lines) {
            ua.zentix.almighty.policy.effect.EffectDecisions.ByEffect decided;
            Args lineArgs = oneLine(a, line);
            List<ua.zentix.almighty.policy.CommandZones.Shape> shapes;
            try {
                decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), java.util.List.of(line), ran == 0);
                // The call's volume bound over its lines so far (E2.10): a line that would pass it stops here.
                volume += CommandVolume.of(decided.effects());
                CommandVolume.check(volume);
                // Box holds (VISION V22): a line meeting another request's held box stops here as a refusal would.
                shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, lineArgs, decided.as()),
                        java.util.List.of(line), false);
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
            gm.gate().charge(a.caller().name(), a.caller().requester(), decided.takes(), decided.explosions(), decided.size());
            gm.effectDecisions().record(decided);
            final ua.zentix.almighty.policy.effect.EffectDecisions.ByEffect lineDecided = decided;
            // The lane and the journal (E3.2): the line's global setting is numbered and recorded once it ran.
            for (JsonElement res : undoable(lineDecided.effects(), gm.globalChanges().runRecorded(a.caller(), a.raw(), shapes, java.util.List.of(line),
                    i -> CommandRunner.commands(server, lineArgs, lineDecided.as()).getAsJsonArray())).getAsJsonArray()) {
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
