package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.act.Begun;
import ua.zentix.almighty.act.CommandRunner;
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

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@code command} and {@code function} methods of {@link Api}: decided by effect, recorded line by line in the
 * lane, marked with what undo covers.
 */
final class ApiCommands {
    private ApiCommands() {}

    /** {@code command} and {@code function}: decided by effect for an agent, run in-process at level 4 otherwise. */
    static void register(GmServer gm, Map<String, Method> m) {
        MinecraftServer server = gm.server();
        m.put("command", a -> {
            Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            List<String> lines = a.strings("commands");
            // What its lines search for or put together is done off the tick; the call answers once it is.
            var searches = gm.searches().call(gm);
            Begun begun = Begun.here(server);
            return ProfileNames.known(gm, begun, lines, () -> {
                // Stop alone runs through the restart wrapper; the deny list lets it through only as a call of its own.
                // Decided on the fixed line, never on the agent's text (kind server.restart, the owner's by default).
                if (lines.size() == 1 && DenyList.plainStop(lines.get(0))) {
                    if (r != null) gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), List.of("stop"), true);
                    return gm.stopServer();
                }
                // An agent's call is decided by effect in this task, then run. In-process (the console, the server,
                // GameTest) nothing is decided or charged: level 4.
                EffectDecisions.ByEffect decided = r == null ? null : gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), lines, true);
                CommandRunner.As as = decided == null ? CommandRunner.As.GM : decided.as();
                if (decided != null) {
                    gm.effectDecisions().places().call(a, decided);
                    searches.admit(decided.effects());
                    Landings.loaded(gm, begun, decided.effects());
                }
                // Box holds and the global lane: refused where another request's work is held, before anything is charged.
                var shapes = gm.consistency().commands(a.caller(), a.raw(), lines,
                        decided == null ? gm.effects().parse(CommandRunner.sourceFor(server, a, as), lines) : decided.lines(), r == null || r.owner());
                if (decided == null) return Recorded.run(gm, a, as, shapes, lines, searches, Set.of(), null);
                charge(gm, a, decided);
                return Recorded.run(gm, a, as, shapes, lines, searches, r.kept() ? r.dropped() : Set.of(), decided.effects());
            }).thenCompose(searches::answer);
        });
        m.put("function", a -> {
            if (a.has("args") && !a.raw().get("args").isJsonObject()) {
                throw RpcException.badRequest("args: an object of macro values");
            }
            Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            List<String> lines = Confirmations.commands("function", a.raw());
            Begun begun = Begun.here(server);
            return ProfileNames.known(gm, begun, lines, () -> FunctionRun.run(gm, begun, a, r, commands(lines))).thenCompose(out -> out);
        });
    }

    /** Takes what a decided call or line takes from the quotas and keeps what it was decided on, just before it runs. */
    static void charge(GmServer gm, Args a, EffectDecisions.ByEffect decided) throws RpcException {
        gm.charges().charge(a.caller().name(), a.caller().requester(), decided.takes());
        gm.effectDecisions().record(decided);
    }

    /**
     * A command call's lines run one at a time with the same source, each global setting recorded in the lane as soon
     * as its line ran: a later line refused at run time does not lose it. Those after a line that puts a structure down run once it
     * stands ({@link Searches.Call#then}). {@code dropped}: what the calling mind is kept from, read
     * again at each line's turn, for whom it meets depends on the lines before it. {@code effects}: what the call was decided on, null in-process.
     */
    private record Recorded(GmServer gm, Args a, CommandRunner.As as, List<CommandZones.Shape> shapes, List<String> lines, Searches.Call searches,
                            Set<String> dropped, List<Effect> effects, CommandRunner runner) {
        static JsonElement run(GmServer gm, Args a, CommandRunner.As as, List<CommandZones.Shape> shapes, List<String> lines, Searches.Call searches,
                               Set<String> dropped, List<Effect> effects) throws RpcException {
            if (lines.isEmpty() || lines.size() > CommandRunner.MAX_COMMANDS) {
                throw RpcException.badRequest("commands: 1 to " + CommandRunner.MAX_COMMANDS + " commands");
            }
            JsonArray out = new Recorded(gm, a, as, shapes, lines, searches, dropped, effects, CommandRunner.call(gm.server(), a, as, searches)).first();
            searches.submit();
            return out;
        }

        /** The lines in the call's own tick, decided as a whole before the first: all of them, or those up to one that puts a structure down. */
        private JsonArray first() throws RpcException {
            JsonArray out = new JsonArray();
            for (int i = 0; i < lines.size(); i++) {
                int at = i;
                out.addAll(gm.globalChanges().run(a.caller(), a.raw(), i < shapes.size() ? shapes.subList(i, i + 1) : List.of(), List.of(lines.get(i)),
                        only -> one(line(at))));
                if (rests(i + 1)) break;
            }
            return effects == null ? out : (JsonArray) undoable(effects, out);
        }

        private JsonObject line(int i) {
            String line = lines.get(i);
            if (i > 0 && !dropped.isEmpty()) {
                try {
                    EffectDecisions.undropped(dropped, gm.effects().read(CommandRunner.sourceFor(gm.server(), a, as), List.of(line), a.caller().requester()));
                } catch (RpcException e) {
                    return refused(line, e.getMessage());
                }
            }
            return runner.run(line);
        }

        /** Whether the lines from {@code next} on wait now for the one before them. */
        private boolean rests(int next) {
            if (next == lines.size() || !searches.waits()) return false;
            searches.then(lines.subList(next, lines.size()), () -> late(next));
            return true;
        }

        /** The lines from {@code first} on, once the structure before them stands; what stops one is its own result. */
        private void late(int first) {
            for (int i = first; i < lines.size(); i++) {
                JsonArray one;
                try {
                    one = late(lines.get(i));
                } catch (RpcException | RuntimeException | LinkageError | StackOverflowError e) {
                    one = one(refused(lines.get(i), String.valueOf(e.getMessage())));
                }
                for (JsonElement r : one) searches.told(r.getAsJsonObject());
                if (rests(i + 1)) return;
            }
        }

        /**
         * One such line: people moved and rights changed meanwhile, so it is decided at its turn, as a function's is ({@link FunctionRun}), from where
         * whoever it runs as is now. What it takes from the quotas the call took before its first line.
         */
        private JsonArray late(String line) throws RpcException {
            if (effects == null) return gm.globalChanges().run(a.caller(), a.raw(), List.of(), List.of(line), only -> one(runner.run(line)));
            Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
            EffectDecisions.ByEffect decided = gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), List.of(line), false);
            gm.effectDecisions().places().call(FunctionRun.oneLine(a, line), decided);
            var shape = gm.consistency().commands(a.caller(), a.raw(), List.of(line), decided.lines(), r.owner());
            CommandRunner now = CommandRunner.call(gm.server(), a, decided.as(), searches);
            return (JsonArray) undoable(decided.effects(), gm.globalChanges().run(a.caller(), a.raw(), shape, List.of(line), only -> one(now.run(line))));
        }

        private static JsonObject refused(String line, String why) {
            JsonObject out = new JsonObject();
            out.addProperty("command", line);
            out.addProperty("ok", false);
            out.addProperty("error", why);
            return out;
        }
    }

    static JsonArray one(JsonObject result) {
        JsonArray out = new JsonArray();
        out.add(result);
        return out;
    }

    /**
     * Each command's result says what an undo of its change can bring back, its effect's table value
     * ({@code journal|partial|none}).
     */
    static JsonElement undoable(List<Effect> effects, JsonElement out) {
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
        }
        return out;
    }

    /**
     * A call that ran an effect undo does not fully bring back (its table entry's {@code undoable} is none or partial)
     * marks its change partial, so the receipt and the result say "not fully undoable" beside [Undo]. Reads and chat are
     * not counted: nothing of theirs needs bringing back.
     */
    private static void markUnrestorable(List<Effect> effects, JsonElement out) {
        Journal.Change c = Journal.current();
        if (c == null || Decisions.failed(out) && !(out instanceof JsonArray)) return;
        java.util.Set<String> ran = new java.util.HashSet<>();
        if (out instanceof JsonArray list) {
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && o.has("command") && (o.has("partly") || o.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean())) {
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

    static String bare(String command) {
        String t = command.strip();
        return CommandWalk.unslash(t);
    }

    /** The lines of a function that run a command, without the rest (comments, blank lines). */
    private static List<String> commands(List<String> lines) {
        return lines.stream().map(FunctionLines::command).filter(java.util.Objects::nonNull).toList();
    }
}
