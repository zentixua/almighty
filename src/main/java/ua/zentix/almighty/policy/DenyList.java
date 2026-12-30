package ua.zentix.almighty.policy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.UnsafeRegions;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.StringRange;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static ua.zentix.almighty.platform.JsonFields.string;
import static ua.zentix.almighty.platform.JsonFields.strings;

/**
 * Built-in deny list: calls and commands known to crash, freeze or stop the server, refused for every agent and every
 * harness (formerly the Claude-only {@code mcp/gm/crash_guard.py}). An accident guard, not security: a determined
 * script can always reach the JVM, which is why the engine is owner-only (plan 4.12). Commands are read on vanilla's
 * parse ({@link CommandWalk#read}): the command that finally runs ({@code execute … run} and {@code return run}
 * followed, aliases named by their target), its numbers and coordinates as parsed, so no spelling, case or alias passes
 * and no text that only mentions a command is refused. Checked for every bridge call before anyone is asked
 * ({@link #check} on the bridge thread, {@link #commands} on the server thread) and again for every GM command at run
 * time ({@link #command}), so commands that scripts and rules issue are covered too.
 */
public final class DenyList {
    /** The methods whose commands are read on the parse ({@link #commands}, server thread). */
    public static final java.util.Set<String> COMMAND_METHODS = java.util.Set.of("command", "function", "bot.act");

    /**
     * E6.2: vanilla's reload and datapack enable|disable hold the server thread for the whole reload. On their own as a
     * command line the server runs them off the tick ({@code act/Reloads}); inside a function or behind {@code execute
     * … run} they would run vanilla's way, so there they are refused.
     */
    private static final String RELOAD_WHY = "reload and datapack enable|disable hold the server for the whole reload this way; send each as"
            + " its own line of a command call: the server runs it off the tick";
    /** Vanilla's forceload add loads each newly forced chunk on the server thread; as its own command line it does not. */
    private static final String FORCELOAD_WHY = "forceload add here would load each newly forced chunk on the server thread: send it as its own"
            + " line of a command call (commands, gm.command, a rule's command); the server loads the chunks in the background, then forces them";
    /** Vanilla searches for seconds inside one tick; as a line of a command call the search runs off it ({@code act/Searches}). */
    private static final String SEARCH_WHY = "this search could hold the server for seconds here: send it as a line of a command call (execute"
            + " in|at|positioned|as|if ... run works, store does not; in a script gm.command outside gm.sync); the server searches off the tick"
            + " and the reply has the place. A function or a rule cannot wait for it: search first, then write the place into it";
    /**
     * #806: the game cannot send such a string, nor save it but for a name. Its readers stay connected ({@code platform/PacketText}) but
     * would not see it, so the caller hears it here, with the way that works.
     */
    private static final String TEXT_WHY = "a string of more than " + ua.zentix.almighty.platform.PlainText.MAX_UTF + " bytes of UTF-8 (a name or"
            + " id: " + ua.zentix.almighty.platform.PlainText.MAX_NAME + " characters) cannot be sent to players, nor such a text saved with the world: split it"
            + " into several strings, the parts of one text component or several lines, or use a shorter name";
    private static final String GM_WHY = "/gm is a player's own message to the game master; the GM never speaks in a player's name";

    /**
     * Commands refused by the literals they start with (the command that finally runs, aliases resolved). Java, not
     * data: the deny list holds for every caller, the owner included, so nothing a datapack or the owner's effect tables
     * load may lift it, and each reason names the mod's own way around (the restart wrapper, the forceload safe path, Reloads, Searches).
     */
    private static final Map<List<String>, String> DENIED = new java.util.HashMap<>(Map.of(
            // E6.1: stop runs through the restart wrapper (countdown, vanilla stop, exit code) as a line of its own: a command
            // call of its own, a script's gm.command('stop'), a rule's command; in a function, under execute or from a bot
            // vanilla would halt at once, without the countdown.
            List.of("stop"), "stop here would halt the server at once, without the countdown: send it as its own line (commands: [\"stop\"],"
                    + " gm.command('stop'), a rule's command); the server runs it through the restart wrapper",
            List.of("forceload", "add"), FORCELOAD_WHY,
            List.of("gm"), GM_WHY,
            List.of("almighty"), "agents, tokens and the policy are the owner's: the owner runs /almighty in the console or in game",
            List.of("reload"), RELOAD_WHY,
            List.of("datapack", "enable"), RELOAD_WHY,
            List.of("datapack", "disable"), RELOAD_WHY));

    static {
        for (List<String> search : ua.zentix.almighty.act.Searches.COMMANDS) DENIED.put(search, SEARCH_WHY);
    }

    /**
     * Game rules saved in the world whose value past a point would make a tick never end at every start (G98; hard-limits
     * rule 3: a number stands only at the failure or saturation point, below it the value is the owner's {@code
     * world.rules}). Keyed by the game rule's name folded ({@link #rule}), so 1.21.1's randomTickSpeed and 26.x's
     * minecraft:random_tick_speed are one entry. Java, not data: limits of the game's own code, for every caller.
     *
     * <ul>
     *   <li>randomTickSpeed 4096: about one random tick per block per tick. Each tick every randomly ticking 16×16×16
     *       section gets that many random block ticks ({@code ServerLevel.tickChunk}), so a tick costs about ticking
     *       sections × the value; past one per block, ticks only get longer, and the value is saved with the world. The
     *       GameTest world's tick at 4096 is measured ({@code GmSafetyGameTests.randomTickSpeedAtTheCap}); a populated
     *       server's cost scales with its loaded sections, which undo of the rule restores.</li>
     *   <li>maxCommandChainLength and maxCommandForkCount 1 048 576 (16× vanilla's 65 536): past it a recursive
     *       function runs one tick for ever and the watchdog stops the server, at every start; a function that needs
     *       more splits into several or uses {@code schedule}.</li>
     * </ul>
     */
    private record Cap(double max, String what, String why) {}

    private static final String RANDOM_WHY = "the value is saved with the world, and past about one random tick per block per tick"
            + " each tick only gets longer, at every start; values up to the cap are the world.rules kind";
    private static final String CHAIN_WHY = "the value is saved with the world, and past it a recursive function could hold one tick until"
            + " the watchdog stops the server at every start: split the function or use schedule";
    private static final Map<String, Cap> RULE_CAPS = Map.of(
            "randomtickspeed", new Cap(4096, "randomTickSpeed", RANDOM_WHY),
            "maxcommandchainlength", new Cap(1_048_576, "maxCommandChainLength", CHAIN_WHY),
            "maxcommandsequencelength", new Cap(1_048_576, "maxCommandChainLength", CHAIN_WHY),
            "maxcommandforkcount", new Cap(1_048_576, "maxCommandForkCount", CHAIN_WHY),
            "maxcommandforks", new Cap(1_048_576, "maxCommandForkCount", CHAIN_WHY));
    /**
     * Commands whose coordinates place, load or move something there: refused in a mod's unsafe region (E2.9). Java, not
     * data: a crash guard for every caller as the lists above, and the coordinates it reads are these commands' own.
     */
    private static final java.util.Set<String> FAR = java.util.Set.of("teleport", "spreadplayers", "fill", "clone", "setblock",
            "place", "forceload");
    /** A number in a JSON string a build or area call carries ("20000000 64 0"): a plain token. */
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.~^])-?\\d+(?:\\.\\d+)?");
    private static final Pattern MACRO = Pattern.compile("\\$\\((\\w+)\\)");

    private DenyList() {}

    /** Refuse a bridge call before it runs: 403 {@code denied} with the reason (bridge thread; commands: {@link #commands}). */
    public static void check(String method, JsonObject params) throws RpcException {
        // The parse below runs on the server thread: the call's size is bounded here first, on the bridge thread.
        if (params != null && method.equals("command") && strings(params.get("commands")).size() > ua.zentix.almighty.act.CommandRunner.MAX_COMMANDS) {
            throw RpcException.badRequest("commands: 1 to " + ua.zentix.almighty.act.CommandRunner.MAX_COMMANDS + " commands");
        }
        if (params != null && method.equals("function") && Confirmations.commands("function", params).size() > ua.zentix.almighty.act.CommandRunner.MAX_LINES) {
            throw RpcException.badRequest("lines: at most " + ua.zentix.almighty.act.CommandRunner.MAX_LINES + " lines");
        }
        String why = reason(method, params == null ? new JsonObject() : params);
        if (why != null) throw new RpcException(403, "denied", why);
    }

    /** The reason a call is refused by what needs no server (scripts, regions in plain numbers), or null. */
    public static String reason(String method, JsonObject p) {
        switch (method) {
            case "script" -> {
                // A script call's code runs on its own thread: game objects only inside gm.sync (P2, 06.12 review).
                return ua.zentix.almighty.script.ScriptGuard.check(string(p.get("code")), true);
            }
            case "rule.add" -> {
                return script(string(p.get("script")));
            }
            case "build", "area.prepare" -> {
                // A compat module's unsafe region (E2.9: Sable's plots); none without such a mod.
                UnsafeRegions.Region r = unsafe(p.get("ops"));
                if (r == null) r = unsafe(p.get("from"));
                if (r == null) r = unsafe(p.get("to"));
                if (r != null) return r.build();
            }
            case "bot.spawn" -> {
                UnsafeRegions.Region r = unsafe(p.get("pos"));
                if (r != null) return r.bot();
            }
            default -> {
            }
        }
        return null;
    }

    /**
     * Refuse a call's commands read on the parse (server thread): 403 {@code denied}. A command call's lines, a
     * function's (continued lines joined, macros filled), a bot's typed {@code /command}s; parsed with {@code source}
     * at full level, so whoever runs them later is covered.
     */
    public static void commands(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String method, JsonObject p)
            throws RpcException {
        String why = commandsReason(dispatcher, source, method, p == null ? new JsonObject() : p);
        if (why != null) throw new RpcException(403, "denied", why);
    }

    /** The reason a call's commands are refused ({@link #commands}), or null. */
    public static String commandsReason(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String method, JsonObject p) {
        switch (method) {
            case "command" -> {
                List<String> cs = strings(p.get("commands"));
                // The one stop that passes: a command call whose only line is stop (E6.1, the restart wrapper).
                if (cs.size() == 1 && plainStop(cs.get(0))) return null;
                for (String c : cs) {
                    ParseResults<CommandSourceStack> parsed = dispatcher.parse(CommandWalk.unslash(c), CommandWalk.full(source));
                    // E6.2: a reload or datapack enable|disable line runs off the tick (act/Reloads); any other shape is
                    // checked here and runs as vanilla would.
                    if (ua.zentix.almighty.act.Reloads.asked(parsed) != null) continue;
                    // A forceload add line loads its box in the background first (world/ForcedChunks).
                    if (ua.zentix.almighty.world.ForcedChunks.asked(parsed) != null) continue;
                    // A search line leaves the tick (act/Searches).
                    if (ua.zentix.almighty.act.Searches.asked(dispatcher, parsed)) continue;
                    String why = command(dispatcher, c, parsed);
                    if (why != null) return why;
                }
            }
            case "function" -> {
                for (String line : Confirmations.commands("function", p)) {
                    String why = command(dispatcher, source, line, false);
                    if (why != null) return why;
                }
            }
            case "bot.act" -> {
                if (p.get("actions") instanceof com.google.gson.JsonArray actions) {
                    for (JsonElement a : actions) {
                        if (a instanceof JsonObject o && o.get("chat") instanceof com.google.gson.JsonPrimitive chat && chat.getAsString().startsWith("/")) {
                            // A bot's command runs vanilla's way (its own player): a reload would hold the tick (E6.2). A
                            // bot's own /gm is its own message (rehearsals), not a player's: allowed.
                            String why = command(dispatcher, source, chat.getAsString(), true);
                            if (why != null) return why;
                        }
                    }
                }
            }
            default -> {
            }
        }
        return null;
    }

    /** The reason a GM command (with or without {@code /}, {@code execute … run} chains included) is refused, or null (server thread). */
    public static String command(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        return command(dispatcher, source, command, false);
    }

    /** As {@link #command} for a bot's own typed command: its {@code /gm} is its own message (rehearsals), allowed. */
    public static String botCommand(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        return command(dispatcher, source, command, true);
    }

    /** The same for a command line parsed already ({@code parsed}, of {@link CommandWalk#unslash}). */
    public static String command(CommandDispatcher<CommandSourceStack> dispatcher, String command, ParseResults<CommandSourceStack> parsed) {
        // With blanks around it a line has more readings than the parsed one.
        if (!Forgery.trim(command).equals(command)) return command(dispatcher, parsed.getContext().getSource(), command, false);
        String stop = spelledStop(command);
        return stop != null ? stop : parsed(dispatcher, parsed, false);
    }

    private static String command(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command, boolean botGm) {
        if (command == null) return null;
        // As vanilla reads it: a command line loses one slash, a function line is trimmed (String.trim: control
        // characters too, so "\u0001stop" runs stop). Every reading is checked.
        java.util.Set<String> readings = new java.util.LinkedHashSet<>();
        for (String r : new String[]{command, Forgery.trim(command)}) {
            readings.add(r);
            if (r.startsWith("/")) readings.add(r.substring(1));
        }
        String stop = spelledStop(command);
        if (stop != null) return stop;
        for (String text : readings) {
            String why = parsed(dispatcher, dispatcher.parse(text, CommandWalk.full(source)), botGm);
            if (why != null) return why;
        }
        return null;
    }

    /**
     * E6.1: the restart wrapper takes only the exact line (plainStop); any other spelling of the bare word, which an agent
     * may mean as stop, is refused rather than left to fail as an unknown command (a plain token).
     */
    private static String spelledStop(String command) {
        String bare = Forgery.trim(command).replaceFirst("^/+", "");
        return bare.equalsIgnoreCase("stop") ? "\"" + clip(command) + "\": " + DENIED.get(List.of("stop")) : null;
    }

    /** The reason a block a build writes ({@code text}, parsed) is refused, or null. */
    public static String block(net.minecraft.core.RegistryAccess registries, String text, net.minecraft.commands.arguments.blocks.BlockInput block) {
        return ContentLimits.sendable(registries, text, block) ? null : "block \"" + clip(text) + "\": " + TEXT_WHY;
    }

    /** One reading on the parse; a text vanilla does not parse as a whole command never runs, so it is not refused. */
    private static String parsed(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed, boolean botGm) {
        if (!CommandWalk.complete(parsed)) return null;
        String text = parsed.getReader().getString();
        Reading r = new Reading(parsed.getContext().getSource(), text);
        CommandWalk.read(dispatcher, parsed, r);
        String shown = "\"" + clip(text) + "\": ";
        if (r.tooLong) return shown + TEXT_WHY;
        for (int n = 1; n <= Math.min(2, r.path.size()); n++) {
            String why = DENIED.get(r.path.subList(0, n));
            if (why != null && !(botGm && why == GM_WHY)) return shown + why;
        }
        String root = r.path.isEmpty() ? "" : r.path.get(0);
        if (root.equals("gamerule") && r.path.size() > 1) {
            Cap c = RULE_CAPS.get(rule(r.path.get(1)));
            if (c != null && r.number("value") > c.max) return c.what + " above " + (long) c.max + ": " + c.why;
        }
        if (FAR.contains(root)) {
            for (net.minecraft.world.phys.Vec3 at : r.places) {
                UnsafeRegions.Region region = UnsafeRegions.at(at.x);
                if (region == null) region = UnsafeRegions.at(at.z);
                if (region != null) return region.command();
            }
        }
        return null;
    }

    /** A game rule's literal folded: 1.21.1's randomTickSpeed and 26.x's minecraft:random_tick_speed read alike. */
    private static String rule(String literal) {
        String r = literal.toLowerCase(java.util.Locale.ROOT);
        if (r.startsWith("minecraft:")) r = r.substring("minecraft:".length());
        return r.replace("_", "").replace("-", "");
    }

    /**
     * What a parse names, as the deny list reads it: the literals and numbers of the command that finally runs, and the
     * places its coordinates resolve to from where {@code execute positioned} moved it (entities are never resolved).
     */
    private static final class Reading implements CommandWalk.Reader {
        final List<String> path = new ArrayList<>();
        final Map<String, Double> numbers = new java.util.HashMap<>();
        final List<net.minecraft.world.phys.Vec3> places = new ArrayList<>();
        final String text;
        CommandSourceStack at;
        boolean tooLong;

        Reading(CommandSourceStack source, String text) {
            this.at = source;
            this.text = text;
        }

        @Override
        public void literal(String literal, boolean inExecute, boolean restarts) {
            path.add(literal);
            if (restarts) {
                path.clear();
                numbers.clear();
                places.clear();
            }
        }

        @Override
        public void argument(String name, Object value, StringRange range, boolean inExecute) {
            tooLong |= !ContentLimits.sendable(at.getServer().registryAccess(), range.get(text), value);
            // Places only: a rotation is Coordinates too (yaw, pitch: tp's rotation, execute rotated's rot), never a place.
            if (value instanceof Coordinates co && !name.equals("rotation") && !name.equals("rot")) {
                net.minecraft.world.phys.Vec3 v = co.getPosition(at);
                if (inExecute && !path.isEmpty() && path.get(path.size() - 1).equals("positioned")) at = at.withPosition(v);
                else places.add(v);
            } else if (value instanceof Number n) {
                numbers.put(name, n.doubleValue());
            }
        }

        double number(String name) {
            Double v = numbers.get(name);
            return v == null ? Double.NEGATIVE_INFINITY : v;
        }
    }

    /**
     * Whether a command line is exactly vanilla's {@code stop} (or {@code /stop}): the restart wrapper's line (E6.1).
     * Strict on purpose: the call is decided by the effect read from this very text, and a spelling vanilla's parser
     * does not read as {@code stop} ("STOP", " stop") would be decided as an unparsed line (review of E6.1).
     */
    public static boolean plainStop(String command) {
        return command != null && (command.equals("stop") || command.equals("/stop"));
    }

    /** The reason script source is refused by the accident guard, or null: read from its Groovy parse (E2.9). */
    public static String script(String code) {
        return ua.zentix.almighty.script.ScriptGuard.check(code);
    }

    /** A function line with its {@code $(name)} macro arguments filled in. */
    public static String expand(String line, JsonObject args) {
        Matcher m = MACRO.matcher(line);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            JsonElement v = args.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(v == null ? m.group(0) : v.isJsonPrimitive() ? v.getAsString() : v.toString()));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static UnsafeRegions.Region unsafe(JsonElement e) {
        if (e == null || e.isJsonNull()) return null;
        if (e.isJsonPrimitive()) {
            if (e.getAsJsonPrimitive().isBoolean()) return null;
            Matcher m = NUMBER.matcher(e.getAsString());
            while (m.find()) {
                UnsafeRegions.Region r = UnsafeRegions.at(Double.parseDouble(m.group()));
                if (r != null) return r;
            }
            return null;
        }
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) {
                UnsafeRegions.Region r = unsafe(x);
                if (r != null) return r;
            }
            return null;
        }
        for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) {
            UnsafeRegions.Region r = unsafe(x.getValue());
            if (r != null) return r;
        }
        return null;
    }

    private static String clip(String s) {
        return ua.zentix.almighty.platform.PlainText.clip(s, 80);
    }
}
