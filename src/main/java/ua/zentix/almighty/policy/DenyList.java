package ua.zentix.almighty.policy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.UnsafeRegions;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in deny list: calls and commands known to crash, freeze or stop the server, refused for every agent and every
 * harness (formerly the Claude-only {@code mcp/gm/crash_guard.py}). An accident guard, not security: a determined
 * script can always reach the JVM, which is why the engine is owner-only (plan 4.12). Checked once per bridge call
 * ({@link #check(String, JsonObject)}) and again for every GM command at run time ({@link #command}), so commands that
 * scripts and rules issue are covered too.
 */
public final class DenyList {
    public static final double TICK_RATE_MAX = 100;

    private record Rule(Pattern pattern, String why) {}

    private static final List<Rule> COMMANDS = List.of(
            new Rule(Pattern.compile("^save-off\\b|^save-all\\s+flush\\b", Pattern.CASE_INSENSITIVE),
                    "stops or breaks the server; the owner can run it in the console"),
            // E6.1: stop runs through the restart wrapper (countdown, vanilla stop, exit code), only as a command call of
            // its own: never in a function, under execute, from a script, a rule or a bot, where vanilla would halt at once.
            new Rule(Pattern.compile("^stop\\b", Pattern.CASE_INSENSITIVE),
                    "stop runs only as a command call of its own (commands: [\"stop\"]), through the restart wrapper"),
            new Rule(Pattern.compile("^forceload\\s+add\\b", Pattern.CASE_INSENSITIVE),
                    "forceload add loads chunks synchronously and for good: for a distant place use area.prepare"),
            new Rule(Pattern.compile("^gm\\b", Pattern.CASE_INSENSITIVE),
                    "/gm is a player's own message to the game master; the GM never speaks in a player's name"),
            new Rule(Pattern.compile("^almighty\\b", Pattern.CASE_INSENSITIVE),
                    "agents, tokens and the policy are the owner's: the owner runs /almighty in the console or in game"));
    /**
     * Numbers past which a setting freezes or crashes the server (G98), for every caller: the tick rate, random ticks
     * per section, and how far one function or fork may run (the watchdog stops a tick that never ends). Names as
     * 1.21.1 and 26.x spell them (randomTickSpeed and random_tick_speed, maxCommandChainLength and max_command_sequence_length, maxCommandForkCount and max_command_forks); the value persists, so a crash would repeat at
     * every start.
     */
    private record Cap(Pattern pattern, double max, String what) {}

    private static final String GAMERULE = "^gamerule\\s+(?:minecraft:)?";
    private static final String VALUE = "\\s+(\\d+(?:\\.\\d+)?)";
    private static final List<Cap> CAPS = List.of(
            new Cap(Pattern.compile("^tick\\s+rate" + VALUE, Pattern.CASE_INSENSITIVE), TICK_RATE_MAX, "/tick rate"),
            new Cap(Pattern.compile(GAMERULE + "random_?tick_?speed" + VALUE, Pattern.CASE_INSENSITIVE), 100, "randomTickSpeed"),
            new Cap(Pattern.compile(GAMERULE + "max_?command_?(?:chain|sequence)_?length" + VALUE, Pattern.CASE_INSENSITIVE), 1_048_576, "maxCommandChainLength"),
            new Cap(Pattern.compile(GAMERULE + "max_?command_?forks?(?:_?count)?" + VALUE, Pattern.CASE_INSENSITIVE), 1_048_576, "maxCommandForkCount"));
    private static final Pattern FAR_COMMAND = Pattern.compile("^(tp|teleport|spreadplayers|fill|clone|setblock|place|forceload)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("(?<![\\w.~^])-?\\d+(?:\\.\\d+)?");
    private static final Pattern RUN = Pattern.compile("\\brun\\s+");
    /** Commands that run another command after {@code run}: {@code execute … run}, {@code return run}. */
    private static final Pattern EXECUTE = Pattern.compile("^(execute|return)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern MACRO = Pattern.compile("\\$\\((\\w+)\\)");

    private DenyList() {}

    /** Refuse a bridge call before it runs: 403 {@code denied} with the reason. */
    public static void check(String method, JsonObject params) throws RpcException {
        String why = reason(method, params == null ? new JsonObject() : params);
        if (why != null) throw new RpcException(403, "denied", why);
    }

    /** The reason a call is refused, or null. */
    public static String reason(String method, JsonObject p) {
        switch (method) {
            case "command" -> {
                List<String> cs = strings(p.get("commands"));
                // The one stop that passes: a command call whose only line is stop (E6.1, the restart wrapper).
                if (cs.size() == 1 && plainStop(cs.get(0))) return null;
                for (String c : cs) {
                    // E6.2: a plain reload or datapack enable|disable line runs off the tick (act/Reloads).
                    if (plainReload(c)) continue;
                    String why = command(c);
                    if (why != null) return why;
                }
            }
            case "function" -> {
                JsonObject args = p.get("args") instanceof JsonObject o ? o : new JsonObject();
                for (String line : logicalLines(strings(p.get("lines")))) {
                    String expanded = expand(line, args);
                    if (RELOAD.matcher(strip(expanded)).find()) return "\"" + clip(strip(expanded)) + "\": " + RELOAD_WHY;
                    String why = command(expanded);
                    if (why != null) return why;
                }
            }
            case "script" -> {
                return script(string(p.get("code")));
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
            case "bot.act" -> {
                if (p.get("actions") != null && p.get("actions").isJsonArray()) {
                    for (JsonElement a : p.getAsJsonArray("actions")) {
                        if (a instanceof JsonObject o && o.get("chat") != null && o.get("chat").isJsonPrimitive()) {
                            String chat = o.get("chat").getAsString();
                            // A bot's own /gm is its own message (rehearsals), not a player's: allowed.
                            if (chat.startsWith("/") && !chat.matches("(?i)^/gm\\b.*")) {
                                // A bot's command runs vanilla's way (its own player): a reload would hold the tick (E6.2).
                                if (RELOAD.matcher(strip(chat)).find()) return "\"" + clip(strip(chat)) + "\": " + RELOAD_WHY;
                                String why = command(chat);
                                if (why != null) return why;
                            }
                        }
                    }
                }
            }
            default -> {
            }
        }
        return null;
    }

    /**
     * E6.2: vanilla's reload and datapack enable|disable hold the server thread for the whole reload. On their own as a
     * command line the server runs them off the tick ({@code act/Reloads}); inside a function or behind {@code execute
     * … run} they would run vanilla's way, so there they are refused.
     */
    private static final Pattern RELOAD = Pattern.compile("^(reload|datapack\\s+(enable|disable))\\b", Pattern.CASE_INSENSITIVE);
    private static final String RELOAD_WHY = "reload and datapack enable|disable hold the server for the whole reload this way; send each as"
            + " its own line of a command call: the server runs it off the tick";

    /** The reason a command (with or without {@code /}, {@code execute … run} chains included) is refused, or null. */
    public static String command(String command) {
        List<String> segs = segments(command);
        for (String seg : segs) if (RELOAD.matcher(seg).find()) return "\"" + clip(seg) + "\": " + RELOAD_WHY;
        for (String seg : segs) {
            for (Rule r : COMMANDS) {
                if (r.pattern.matcher(seg).find()) return "\"" + clip(seg) + "\": " + r.why;
            }
            for (Cap c : CAPS) {
                Matcher m = c.pattern.matcher(seg);
                if (m.find() && Double.parseDouble(m.group(1)) > c.max) {
                    return c.what + " above " + (long) c.max + " freezes or crashes the server";
                }
            }
            UnsafeRegions.Region r = FAR_COMMAND.matcher(seg).find() ? unsafe(seg) : null;
            if (r != null) return r.command();
        }
        return null;
    }

    /**
     * Whether a command line is a plain {@code reload} or {@code datapack enable|disable …} (E6.2): written as the game
     * reads it, with no control or format characters and nothing before it, so the reload wrapper's parse sees exactly
     * what vanilla would run; any other shape stays refused (vanilla would run it the blocking way).
     */
    static boolean plainReload(String command) {
        if (command == null || command.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) return false;
        String c = command.startsWith("/") ? command.substring(1) : command;
        return !c.isEmpty() && !Character.isWhitespace(c.charAt(0)) && RELOAD.matcher(c).find();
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

    /** The command and, for {@code execute … run} chains, each command after a {@code run} (chat text is not split). */
    public static List<String> segments(String command) {
        String c = strip(command);
        List<String> out = new ArrayList<>();
        out.add(c);
        if (!EXECUTE.matcher(c).find()) return out;
        String[] parts = RUN.split(c, -1);
        for (int i = 1; i < parts.length; i++) out.add(strip(parts[i]));
        return out;
    }

    private static String strip(String s) {
        // As the game trims (control characters too: "\u0001stop" runs stop).
        s = Forgery.trim(s);
        while (s.startsWith("/") || s.startsWith("$")) s = Forgery.trim(s.substring(1));
        return s;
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

    /** The unsafe region a number in {@code text} lies in, or null. */
    private static UnsafeRegions.Region unsafe(String text) {
        Matcher m = NUMBER.matcher(text);
        while (m.find()) {
            UnsafeRegions.Region r = UnsafeRegions.at(Double.parseDouble(m.group()));
            if (r != null) return r;
        }
        return null;
    }

    private static UnsafeRegions.Region unsafe(JsonElement e) {
        if (e == null || e.isJsonNull()) return null;
        if (e.isJsonPrimitive()) {
            if (e.getAsJsonPrimitive().isBoolean()) return null;
            if (e.getAsJsonPrimitive().isNumber()) return UnsafeRegions.at(e.getAsDouble());
            return unsafe(e.getAsString());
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

    /**
     * Function lines as the game reads them: a line ending in a backslash continues on the next (leading spaces of
     * both are dropped, as {@code CommandFunction.fromLines} trims), so {@code "sto\\"}, {@code "p"} is one command, {@code stop}. Every check reads these.
     */
    public static List<String> logicalLines(List<String> lines) {
        List<String> out = new ArrayList<>();
        StringBuilder pending = null;
        for (String raw : lines) {
            String line = Forgery.trim(raw);
            if (pending != null) line = pending + line;
            if (line.endsWith("\\")) {
                pending = new StringBuilder(line.substring(0, line.length() - 1));
                continue;
            }
            pending = null;
            out.add(line);
        }
        if (pending != null) out.add(pending.toString());
        return out;
    }

    private static List<String> strings(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e == null || e.isJsonNull()) return out;
        if (e.isJsonPrimitive()) out.add(e.getAsString());
        else if (e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) if (x.isJsonPrimitive()) out.add(x.getAsString());
        return out;
    }

    private static String string(JsonElement e) {
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80);
    }
}
