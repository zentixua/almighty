package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The MCP tools: definitions (names, descriptions, input schemas, annotations) in
 * {@code assets/almighty/mcp/tools.json}, the one source for every harness; and
 * how each tool call becomes one bridge method call, with the argument checks the Python adapter made (the bridge
 * would name {@code from}/{@code to} instead of {@code start}/{@code end} and silently ignore extra parameters).
 * The 15 tools of the surface: nine world tools and the six mechanisms. Methods no tool reaches stay
 * on {@code /rpc} for the owner's CLI ({@code changes}, {@code undo {change}}, {@code audit}, {@code players},
 * {@code pending}); a few levers live under {@code file} paths ({@link #fileLever}).
 */
public final class Tools {
    static final String RESOURCE = "/assets/almighty/mcp/tools.json";
    /** The compact profile for small-context local models: the rest through files (the manual, skills). */
    public static final List<String> COMPACT = List.of("status", "events", "view", "act", "file");

    /**
     * The tools whose results may pass the 50,000 characters over which Claude Code saves a result to a file and shows
     * its first 2 KB (an agent without file tools cannot read that): the longest they are, in characters. {@code view} by
     * its largest budget, {@code file} by the longest file sent whole ({@link ResultBudget#WHOLE_FILE}), each with its
     * summary line and note.
     */
    static final Map<String, Integer> LONG_RESULTS = Map.of("view", ResultBudget.budget("blocks") + ResultBudget.SPARE,
            "file", ResultBudget.WHOLE_FILE + ResultBudget.SPARE);
    /** Where a tool declares it (Claude Code's MCP docs, "Raise the limit for a specific tool"; at most 500,000). */
    static final String RESULT_SIZE = "anthropic/maxResultSizeChars";

    /** After the constants that loading reads; the tables of actions further down are read by calls only. */
    private static final Map<String, JsonObject> FULL = load();

    private Tools() {}

    /** A tool call that the checks refused: shown to the model as a tool error, not a protocol error. */
    public static final class ToolError extends Exception {
        public ToolError(String message) {
            super(message);
        }
    }

    /** One bridge call: method and parameters (nulls dropped). */
    public record Call(String method, JsonObject params) {}

    private static Map<String, JsonObject> load() {
        try (InputStream in = Tools.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("missing " + RESOURCE);
            JsonObject root = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            Map<String, JsonObject> out = new LinkedHashMap<>();
            for (JsonElement e : root.getAsJsonArray("tools")) {
                JsonObject tool = e.getAsJsonObject();
                if (!readOnlyTool(tool)) withFor(tool);
                withScope(tool);
                withResultSize(tool);
                out.put(tool.get("name").getAsString(), tool);
            }
            return out;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Every tool with effects takes {@code for} (one optional parameter, no tools of its own): the person the call is
     * made for. The server knows who spoke to a mind and takes nobody else; another agent passes the ticket of the
     * person's line. The call then has that person's rights (capped by the agent's ceiling), asks them first only for what
     * the owner listed in confirm_first, and sends them a receipt. Short, since a conversation carries it once per tool:
     * the whole rule stands once, in the description of {@code status}.
     */
    public static final String FOR = "The person whose request this call serves, by name, when several spoke to you: it acts with their "
            + "rights (without it, only what every one of them may). An agent that is not a mind: the ticket of their line.";

    /** They also take {@code summary}: the agent's short words for the call, shown to the player beside the server's facts. */
    public static final String SUMMARY = "With for: what this call does, in a short plain phrase in the player's words and language (up to "
            + ua.zentix.almighty.policy.Summary.MAX + " characters), e.g. \"snow over your base\". They see it as your words, beside "
            + "the server's own; one that imitates the server's words is not shown.";

    /**
     * As S6: {@code for} and {@code summary} are advertised on the tools with effects only (a read acts with the
     * caller's rights; the route still passes a {@code for} given to one through).
     */
    static boolean readOnlyTool(JsonObject tool) {
        JsonObject a = tool.getAsJsonObject("annotations");
        return a != null && a.has("readOnlyHint") && a.get("readOnlyHint").getAsBoolean();
    }

    /**
     * Every tool takes {@code scope} (game 07.12): where the call acts. A mind's host sets it on each call of a subagent,
     * so concurrent workers of one mind each act in a scope of their own; a model leaves it unset.
     */
    public static final String SCOPE = "Set by a subagent's host; leave it unset.";

    private static void withScope(JsonObject tool) {
        JsonObject props = tool.getAsJsonObject("inputSchema").getAsJsonObject("properties");
        if (props.has("scope")) throw new IllegalStateException(tool.get("name").getAsString() + ": scope is every tool's own parameter");
        JsonObject s = new JsonObject();
        s.addProperty("type", "string");
        s.addProperty("description", SCOPE);
        props.add("scope", s);
    }

    private static void withResultSize(JsonObject tool) {
        Integer chars = LONG_RESULTS.get(tool.get("name").getAsString());
        if (chars == null) return;
        JsonObject meta = new JsonObject();
        meta.addProperty(RESULT_SIZE, chars);
        tool.add("_meta", meta);
    }

    private static void withFor(JsonObject tool) {
        JsonObject props = tool.getAsJsonObject("inputSchema").getAsJsonObject("properties");
        JsonObject f = new JsonObject();
        f.addProperty("type", "string");
        f.addProperty("description", FOR);
        props.add("for", f);
        JsonObject s = new JsonObject();
        s.addProperty("type", "string");
        s.addProperty("description", SUMMARY);
        props.add(ua.zentix.almighty.policy.Summary.PARAM, s);
    }

    /** Tool definitions for {@code tools/list}, in a fixed order. */
    public static JsonArray list(Profile profile) {
        JsonArray out = new JsonArray();
        if (profile == Profile.FULL) {
            FULL.values().forEach(t -> out.add(t.deepCopy()));
            return out;
        }
        for (String name : COMPACT) {
            JsonObject t = name.equals("act") ? act() : compact(FULL.get(name));
            if (name.equals("act")) {
                withFor(t);
                withScope(t);
            }
            out.add(t);
        }
        return out;
    }

    public static boolean exists(Profile profile, String name) {
        return profile == Profile.FULL ? FULL.containsKey(name) : COMPACT.contains(name);
    }

    public static Set<String> names() {
        return FULL.keySet();
    }

    /** A name no tool has, with the tools' names (game 07.12b A: {@code rule.list} points at {@code rule}). */
    public static String noTool(String name) {
        return "No tool " + name + "; tools: " + String.join(", ", new java.util.TreeSet<>(FULL.keySet()));
    }

    /** A compact definition: the first sentence of the description only. */
    private static JsonObject compact(JsonObject tool) {
        JsonObject t = tool.deepCopy();
        String d = t.get("description").getAsString();
        int dot = d.indexOf(". ");
        t.addProperty("description", (dot > 0 ? d.substring(0, dot + 1) : d) + " Details: the manual, file {action: \"list\", path: \"notes/almighty/\"}.");
        return t;
    }

    /** {@code act} (compact profile only): command, build or say in one tool. */
    private static JsonObject act() {
        return JsonParser.parseString("""
                {"name": "act", "title": "Act in the world",
                 "description": "Change the world or speak: kind command runs commands (a list, without the slash); kind build runs ops (fill/set/layers/save/template) or undo_change (a change id) for anything beyond a few blocks; kind say sends text to players (to: names), the only way anyone hears you. Details: file {action: \\"read\\", path: \\"notes/almighty/game_master.md\\"}.",
                 "annotations": {"readOnlyHint": false, "destructiveHint": true, "openWorldHint": false},
                 "inputSchema": {"type": "object", "properties": {
                   "kind": {"type": "string", "enum": ["command", "build", "say"]},
                   "commands": {"type": "array", "items": {"type": "string"}},
                   "ops": {"type": "array", "items": {"type": "object"}}, "undo_change": {"type": ["integer", "string"]},
                   "text": {"type": "string"}, "to": {"type": "array", "items": {"type": "string"}},
                   "dimension": {"type": "string"}}, "required": ["kind"]}}""").getAsJsonObject();
    }

    /**
     * The bridge call for a tool call; {@link ToolError} for arguments the tool does not take. {@code for},
     * {@code summary} and {@code scope} go through to the bridge call as is.
     */
    public static Call route(String name, JsonObject args) throws ToolError {
        JsonObject rest = args == null ? new JsonObject() : args.deepCopy();
        JsonElement ticket = rest.remove("for");
        if (ticket != null && !ticket.isJsonNull() && !(ticket.isJsonPrimitive() && ticket.getAsJsonPrimitive().isString())) {
            throw new ToolError(name + ": for is the name of the person you act for");
        }
        JsonElement summary = rest.remove(ua.zentix.almighty.policy.Summary.PARAM);
        if (summary != null && !summary.isJsonNull() && !(summary.isJsonPrimitive() && summary.getAsJsonPrimitive().isString())) {
            throw new ToolError(name + ": summary is a short phrase");
        }
        JsonElement scope = rest.remove("scope");
        if (scope != null && !scope.isJsonNull() && !(scope.isJsonPrimitive() && scope.getAsJsonPrimitive().isString())) {
            throw new ToolError(name + ": scope is the path of a scope, set by your host");
        }
        Call c = routeTool(name, rest);
        if (scope != null && !scope.isJsonNull()) c.params().add("scope", scope);
        // An explicit null too: no narrowing (the bridge drops it).
        if (ticket != null && !c.params().has("for")) c.params().add("for", ticket);
        if (summary != null && !summary.isJsonNull() && !c.params().has(ua.zentix.almighty.policy.Summary.PARAM)) {
            c.params().add(ua.zentix.almighty.policy.Summary.PARAM, summary);
        }
        return c;
    }

    private static Call routeTool(String name, JsonObject args) throws ToolError {
        A a = new A(name, args);
        return switch (name) {
            case "status" -> {
                a.allow("player", "detail");
                if (a.has("player")) {
                    a.only("status with player", "detail");
                    yield call("player", "name", a.get("player"));
                }
                yield call("status", "detail", a.get("detail"));
            }
            case "entities" -> {
                a.allow("center", "radius", "start", "end", "type", "where", "fields", "limit", "dimension");
                a.points(3, "center", "start", "end");
                yield call("entities", "center", a.get("center"), "radius", a.get("radius"), "from", a.get("start"),
                        "to", a.get("end"), "type", a.get("type"), "where", a.get("where"), "fields", a.get("fields"), "limit", a.get("limit"), "dimension", a.get("dimension"));
            }
            case "command" -> {
                a.allow("commands", "lines", "args", "pos", "dimension", "override");
                if (a.has("commands") == a.has("lines")) throw new ToolError("command: exactly one of commands (commands) or lines (function lines)");
                a.points(3, "pos");
                if (a.has("commands")) {
                    if (a.has("args")) throw new ToolError("command: args only goes with lines (function macros)");
                    yield call("command", "commands", a.get("commands"), "pos", a.get("pos"), "dimension", a.get("dimension"),
                            "override", a.get("override"));
                }
                yield call("function", "lines", a.get("lines"), "args", a.get("args"), "pos", a.get("pos"), "dimension", a.get("dimension"),
                        "override", a.get("override"));
            }
            case "say" -> {
                a.allow("deliveries");
                a.need("deliveries");
                yield call("say", "deliveries", a.get("deliveries"));
            }
            case "script" -> {
                a.allow("on", "code", "path", "version", "name", "args", "wait", "timeout_s", "sync_ms");
                if (a.has("on")) {
                    a.only("script on", "path", "version", "name", "args", "timeout_s", "sync_ms");
                    a.need("code");
                    yield call("client.run", "player", a.get("on"), "code", a.get("code"));
                }
                if (java.util.stream.Stream.of("code", "path", "name").filter(a::has).count() != 1) {
                    throw new ToolError("script: exactly one of code (Groovy), path (a file with it) or name (a script the owner approved)");
                }
                if (a.has("path") != a.has("version")) throw new ToolError("script: path goes with version, the one file write or file read answered");
                yield call("script", "code", a.get("code"), "path", a.get("path"), "version", a.get("version"), "name", a.get("name"), "args", a.get("args"), "wait", a.get("wait"),
                        "timeout_s", a.get("timeout_s"), "sync_ms", a.get("sync_ms"));
            }
            case "rule" -> rule(a);
            case "events" -> {
                a.allow("streams", "after", "wait", "limit");
                yield call("events", "streams", a.get("streams"), "after", a.get("after"), "wait", a.get("wait"), "limit", a.get("limit"));
            }
            case "view" -> view(a);
            case "build" -> {
                a.allow("ops", "picture", "undo_change", "undo_history", "override", "dimension", "wait");
                int given = (a.has("ops") ? 1 : 0) + (a.has("picture") ? 1 : 0) + (a.has("undo_change") ? 1 : 0) + (a.has("undo_history") ? 1 : 0);
                if (given != 1) {
                    throw new ToolError("build: exactly one of ops (build), picture (hang one), undo_change (change id to revert)"
                            + " or undo_history (what the server's logging mod recorded)");
                }
                if (a.has("undo_change")) {
                    a.only("build undo_change", "dimension", "override");
                    yield call("undo", "change", a.get("undo_change"), "wait", a.get("wait"));
                }
                if (a.has("undo_history")) {
                    if (!(a.get("undo_history") instanceof JsonObject h)) throw new ToolError("build undo_history: {start, end, since, until, by}, as view history reads them");
                    for (String k : h.keySet()) {
                        if (!List.of("start", "end", "since", "until", "by").contains(k)) {
                            throw new ToolError("build undo_history: takes start, end, since, until and by, not " + k);
                        }
                    }
                    for (String k : List.of("start", "end", "since")) if (!h.has(k)) throw new ToolError("build undo_history: needs start, end and since");
                    JsonObject rows = new JsonObject();
                    rows.add("from", h.get("start"));
                    rows.add("to", h.get("end"));
                    for (String k : List.of("since", "until", "by")) if (h.has(k)) rows.add(k, h.get(k));
                    if (a.has("dimension")) rows.add("dimension", a.get("dimension"));
                    yield call("undo", "history", rows, "wait", a.get("wait"), "override", a.get("override"));
                }
                if (a.has("picture")) {
                    a.only("build picture", "override", "wait");
                    if (!(a.get("picture") instanceof JsonObject h)) throw new ToolError("build picture: {file, at, facing, wide}");
                    for (String k : h.keySet()) if (!PICTURE.contains(k)) throw new ToolError("build picture: takes file, at, facing and wide, not " + k);
                    for (String k : List.of("file", "at", "facing")) if (!h.has(k)) throw new ToolError("build picture: needs file, at and facing");
                    yield call("picture", "picture", h.get("file"), "at", h.get("at"), "facing", h.get("facing"), "wide", h.get("wide"),
                            "dimension", a.get("dimension"));
                }
                yield call("build", "ops", a.get("ops"), "dimension", a.get("dimension"), "wait", a.get("wait"), "override", a.get("override"));
            }
            case "area" -> area(a);
            case "job" -> {
                a.allow("id", "wait", "cancel", "detail");
                boolean cancel = a.bool("cancel");
                boolean wait = a.has("wait") && !zero(a.get("wait"));
                if (!a.has("id")) {
                    if (cancel || wait) throw new ToolError("job: cancel and wait need a job id");
                    yield call("jobs", "detail", a.get("detail"));
                }
                if (cancel) {
                    if (wait) throw new ToolError("job: cancel does not wait; leave out wait");
                    a.only("job cancel", "detail");
                    yield call("cancel", "id", a.get("id"));
                }
                yield call("job", "id", a.get("id"), "wait", a.get("wait"), "detail", a.get("detail"));
            }
            case "bot" -> bot(a);
            case "scope" -> scope(a);
            case "mind" -> mind(a);
            case "file" -> {
                // One tool over the file tree; each action takes only its own arguments.
                String action = a.action(FILE);
                if (!action.equals("list") && !action.equals("search")) a.need("path");
                if (action.equals("write") || action.equals("append")) a.need("text");
                if (action.equals("search")) a.need("query");
                Call lever = fileLever(action, a);
                if (lever != null) yield lever;
                JsonObject p = new JsonObject();
                p.addProperty("action", action);
                a.copy(p, FILE.get(action));
                yield new Call("file", p);
            }
            case "act" -> {
                a.allow("kind", "commands", "ops", "undo_change", "text", "to", "dimension");
                a.need("kind");
                String kind = a.get("kind").getAsString();
                yield switch (kind) {
                    case "command" -> {
                        a.only("act command", "ops", "undo_change", "text", "to");
                        a.need("commands");
                        yield call("command", "commands", a.get("commands"), "dimension", a.get("dimension"));
                    }
                    case "build" -> {
                        a.only("act build", "commands", "text", "to");
                        yield route("build", strip(args, "kind", "commands", "text", "to"));
                    }
                    case "say" -> {
                        a.only("act say", "commands", "ops", "undo_change", "dimension");
                        // One delivery per player named, else one to everyone online.
                        JsonArray deliveries = new JsonArray();
                        JsonElement to = a.get("to");
                        java.util.List<String> names = new java.util.ArrayList<>();
                        if (to instanceof JsonArray list) for (JsonElement n : list) names.add(n.getAsString());
                        else if (to != null && to.isJsonPrimitive()) names.add(to.getAsString());
                        for (String n : names.isEmpty() ? java.util.List.of("@all") : names) {
                            JsonObject d = new JsonObject();
                            d.addProperty("to", "to/" + n);
                            d.add("text", a.get("text"));
                            deliveries.add(d);
                        }
                        yield call("say", "deliveries", deliveries);
                    }
                    default -> throw new ToolError("act: kind is command, build or say, not " + kind);
                };
            }
            default -> throw new ToolError(noTool(name));
        };
    }

    /** The tools of several actions: each action, in the order a refusal names them, with the arguments it alone takes. */
    private static final Map<String, List<String>>
            FILE = actions("read path offset", "write path text base readers writers subject", "append path text base readers writers subject",
                    "edit path set old text base readers writers subject",
                    "list path offset", "search path query offset", "history path", "undo path", "purge path"),
            RULE = actions("add on when then files script claim priority every limit missed budget_ms persist ttl_hours name", "remove name",
                    "list query detail", "types query"),
            AREA = actions("prepare start end dimension ttl_seconds wait", "release id", "list"),
            VIEW = actions("map center size start end below image dimension wait", "look start end direction image dimension wait",
                    "blocks start end properties find dimension wait", "eye who eye yaw pitch image width height fov distance radius dimension wait",
                    "history start end since until by page dimension"),
            BOT = actions("spawn name pos dimension yaw pitch gamemode skin marker auto_respawn", "remove name", "list", "state name after", "act name actions replace wait"),
            SCOPES = actions("open name budget_usd", "use name", "list name", "pause name", "resume name", "stop name", "undo name select"),
            MIND = actions("open name brief model effort drop budget_usd ttl_hours delivery batch_s",
                    "set name brief model effort drop budget_usd ttl_hours delivery batch_s", "close name", "list");

    private static Map<String, List<String>> actions(String... each) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String one : each) {
            List<String> words = List.of(one.split(" "));
            out.put(words.getFirst(), words.subList(1, words.size()));
        }
        return out;
    }

    private static Call rule(A a) throws ToolError {
        String action = a.action(RULE);
        return switch (action) {
            case "add" -> {
                a.need("on");
                yield a.pass("rule.add", RULE.get("add"));
            }
            case "remove" -> {
                a.need("name");
                yield call("rule.remove", "name", a.get("name"));
            }
            case "list" -> call("rules", "query", a.get("query"), "detail", a.get("detail"));
            default -> call("event.types", "query", a.get("query"));
        };
    }

    private static Call view(A a) throws ToolError {
        a.need("kind");
        String asked = a.string("kind", null);
        if (a.unusual("image") && (asked.equals("blocks") || asked.equals("history"))) throw new ToolError("view " + asked + ": text only; image goes with map, look and eye");
        String kind = a.choice("kind", null, VIEW);
        if (kind.equals("eye")) {
            if (a.has("who") == a.has("eye")) throw new ToolError("view eye: exactly one of who (name or UUID) or eye [x, y, z]");
            JsonObject p = new JsonObject();
            if (a.has("who")) {
                if (a.has("yaw") || a.has("pitch") || a.has("dimension")) {
                    throw new ToolError("view eye: yaw, pitch and dimension only go with the free camera eye");
                }
                String who = a.get("who").getAsString();
                p.addProperty(who.length() == 36 && who.chars().filter(c -> c == '-').count() == 4 ? "uuid" : "name", who);
            } else {
                a.points(3, "eye");
                p.add("at", a.get("eye"));
            }
            a.copy(p, List.of("yaw", "pitch", "dimension", "image", "width", "height", "fov", "distance", "radius", "wait"));
            return new Call("see", p);
        }
        switch (kind) {
            case "map" -> {
                boolean byCenter = a.has("center") && !a.has("start") && !a.has("end");
                boolean byCorners = !a.has("center") && a.has("start") && a.has("end");
                if (!(byCenter || byCorners)) throw new ToolError("view map: center [x, z] or both corners start and end [x, z]");
                if (byCorners && a.unusual("size")) throw new ToolError("view map: size goes with center; the corners give the box themselves");
                a.points(2, "center", "start", "end");
                return call("map", "center", a.get("center"), "size", byCenter ? a.get("size") : null, "from", a.get("start"),
                        "to", a.get("end"), "below", a.get("below"), "dimension", a.get("dimension"), "wait", a.get("wait"),
                        "image", a.get("image"));
            }
            case "look" -> {
                a.need("start", "end", "direction");
                a.points(3, "start", "end");
                return call("look", "from", a.get("start"), "to", a.get("end"), "look", a.get("direction"), "dimension", a.get("dimension"),
                        "wait", a.get("wait"), "image", a.get("image"));
            }
            case "blocks" -> {
                a.need("start", "end");
                a.points(3, "start", "end");
                return call("blocks", "from", a.get("start"), "to", a.get("end"), "properties", a.get("properties"), "find", a.get("find"),
                        "dimension", a.get("dimension"), "wait", a.get("wait"));
            }
            case "history" -> {
                a.need("start", "end");
                a.points(3, "start", "end");
                if (a.has("since") == a.has("page")) throw new ToolError("view history: since (seconds back), or page (the next of the answer before)");
                if (a.has("page")) a.only("view history page", "until");
                return call("history", "from", a.get("start"), "to", a.get("end"), "since", a.get("since"), "until", a.get("until"),
                        "by", a.get("by"), "page", a.get("page"), "dimension", a.get("dimension"));
            }
            default -> throw new IllegalStateException(kind);
        }
    }

    private static Call area(A a) throws ToolError {
        String action = a.action(AREA);
        return switch (action) {
            case "prepare" -> {
                a.need("start", "end");
                a.points(2, "start", "end");
                yield call("area.prepare", "from", a.get("start"), "to", a.get("end"), "ttl_seconds", a.get("ttl_seconds"),
                        "wait", a.get("wait"), "dimension", a.get("dimension"));
            }
            case "release" -> {
                a.need("id");
                yield call("area.release", "id", a.get("id"));
            }
            default -> call("areas");
        };
    }

    private static Call bot(A a) throws ToolError {
        String action = a.action(BOT);
        if (action.equals("list")) return call("bots");
        a.need("name");
        return switch (action) {
            case "spawn" -> {
                a.points(3, "pos");
                yield a.pass("bot.spawn", BOT.get("spawn"));
            }
            case "remove" -> call("bot.remove", "name", a.get("name"));
            case "state" -> call("bot", "name", a.get("name"), "after", a.get("after"));
            default -> {
                a.need("actions");
                yield call("bot.act", "name", a.get("name"), "actions", a.get("actions"), "replace", a.get("replace"), "wait", a.get("wait"));
            }
        };
    }

    /** One tool for the ownership tree: each action is a {@code scope.*} method, {@code list} is {@code scopes}. */
    private static Call scope(A a) throws ToolError {
        String action = a.action(SCOPES);
        if (action.equals("list")) return call("scopes", "name", a.get("name"));
        a.need("name");
        return call("scope." + action, "name", a.get("name"), "select", a.get("select"), "budget_usd", a.get("budget_usd"));
    }

    /** {@code mind}: open, set, close or list minds; each action takes only its own arguments. */
    private static Call mind(A a) throws ToolError {
        String action = a.action(MIND);
        if (action.equals("list")) return call("minds");
        a.need("name");
        if (action.equals("open")) a.need("brief");
        return a.pass("mind." + action, MIND.get(action));
    }

    private static final List<String> PICTURE = List.of("file", "at", "facing", "wide");

    /** The {@code file} paths that are levers of their own method, not files of the tree. */
    static final String PACKS = "packs/", ROLES = "rights/roles/", LIFTS = "rights/lifts/", ASKED = "rights/asked/", REFUSED = "rights/refused/", CLIENT = "client/";

    /**
     * A {@code file} call on a lever's path, as that lever's own method (so the gate checks that method's rights and
     * friction, as when it was called by name), or null for an ordinary file:
     * <ul>
     * <li>{@code packs/<name>}: a resource pack sent to players ({@code pack}); write the text
     * {@code {"files": {path: text or {"url" | "file" | "base64": ..}} | "zip_base64": .., "keep"? (add to the pack, null takes a
     * file out), "players"?: "all" or names, "required"?, "prompt"?}}, an empty text removes it; read shows its files, list the packs.</li>
     * <li>{@code rights/roles/<player>}: a player's role ({@code role}); write {@code {"role", "duration"? | "until"?}},
     * an empty text clears it; read: every right they have, list: the roles given ({@code rights}). As asked by an admin or the owner it applies; otherwise the owner is asked.</li>
     * <li>{@code rights/lifts/<kind>}: a time-bound lift of an effect kind or method node for a role and up
     * ({@code grant}); write {@code {"role", "until" | "duration" | "always"}}, an empty text ends it sooner; read and list: what is lifted.</li>
     * <li>{@code rights/asked/<id>}: a question that waits for a person's yes ({@code asked}); an empty text takes one's own back
     * ({@code withdraw}). {@code rights/refused/}: what the server refused ({@code refused}).</li>
     * </ul>
     * Write, read and list are levers here: their undo is the change's ({@code build {undo_change}}).
     * Own code: these methods have their own rights and friction (the owner's approval of a role or a lift, the pack's
     * content checks), so a path here is routed to them rather than becoming a stored file the gate would read as one.
     */
    private static Call fileLever(String action, A a) throws ToolError {
        String path = a.has("path") ? a.get("path").getAsString().strip() : "";
        if (path.startsWith(CLIENT) || path.equals("client")) return client(action, a, path);
        String media = ua.zentix.almighty.documents.Media.DIR;
        if (a.has("text") && !a.get("text").isJsonPrimitive() && !path.startsWith(media)) throw new ToolError("file: text is a text (an object only under " + CLIENT + " and " + media + ")");
        String lever = path.startsWith(PACKS) || path.equals("packs") ? PACKS : path.startsWith(ROLES) ? ROLES : path.startsWith(LIFTS) ? LIFTS : null;
        if ((path + "/").startsWith(ASKED) || (path + "/").startsWith(REFUSED)) return asked(action, a, path);
        if (lever == null) return null;
        String name = path.length() > lever.length() ? path.substring(lever.length()) : "";
        if (lever.equals(PACKS) && action.equals("read") && !name.isEmpty()) {
            return call("pack", "action", new com.google.gson.JsonPrimitive("read"), "name", new com.google.gson.JsonPrimitive(name));
        }
        if (lever.equals(PACKS) && (action.equals("list") || action.equals("read"))) return call("pack", "action", new com.google.gson.JsonPrimitive("list"));
        if (!lever.equals(PACKS) && (action.equals("list") || action.equals("read"))) {
            if (action.equals("read") && name.isEmpty()) throw new ToolError("file: " + lever + "<name>, one name; list shows them all");
            var given = new com.google.gson.JsonPrimitive(lever.equals(ROLES) ? "roles" : "lifts");
            if (name.isEmpty()) return call("rights", "given", given);
            var of = new com.google.gson.JsonPrimitive(name);
            return lever.equals(ROLES) ? call("rights", "player", of) : call("rights", "given", given, "kind", of);
        }
        if (!action.equals("write")) {
            throw new ToolError("file: " + lever + " takes write, read and list ("
                    + "undo a write with build {undo_change} from its receipt)");
        }
        if (name.isEmpty() || name.contains("/")) throw new ToolError("file: " + lever + "<name>, one name");
        a.only("file write " + lever, "base", "readers", "writers", "subject");
        String text = a.get("text").getAsString();
        JsonObject body;
        if (text.isBlank()) body = null;
        else {
            JsonElement parsed;
            try {
                parsed = JsonParser.parseString(text);
            } catch (com.google.gson.JsonParseException e) {
                throw new ToolError("file: " + path + ": the text is a JSON object (" + e.getMessage() + ")");
            }
            if (!parsed.isJsonObject()) throw new ToolError("file: " + path + ": the text is a JSON object");
            body = parsed.getAsJsonObject();
        }
        JsonObject p = new JsonObject();
        switch (lever) {
            case PACKS -> {
                p.addProperty("name", name);
                if (body == null) {
                    p.addProperty("action", "remove");
                    return new Call("pack", p);
                }
                p.addProperty("action", "add");
                takeOnly(path, body, p, "files", "zip_base64", "keep", "players", "required", "prompt");
                return new Call("pack", p);
            }
            case ROLES -> {
                p.addProperty("player", name);
                if (body == null) p.addProperty("role", "clear");
                else takeOnly(path, body, p, "role", "duration", "until");
                return new Call("role", p);
            }
            default -> {
                p.addProperty("kind", name);
                if (body == null) p.addProperty("role", "clear");
                else takeOnly(path, body, p, "role", "until", "duration", "always");
                return new Call("grant", p);
            }
        }
    }

    /** {@code rights/asked/<id>} and {@code rights/refused/}: what waits for a yes, taken back with an empty text, and what was refused. */
    private static Call asked(String action, A a, String path) throws ToolError {
        a.only("file " + path, "base", "readers", "writers", "subject", "offset");
        boolean look = action.equals("read") || action.equals("list");
        if ((path + "/").startsWith(REFUSED)) {
            if (!look || path.length() > REFUSED.length()) throw new ToolError("file: " + REFUSED + " takes list: what was refused, and why");
            return call("refused");
        }
        String id = path.length() > ASKED.length() ? path.substring(ASKED.length()) : "";
        if (look) return id.isEmpty() ? call("asked") : call("asked", "id", new com.google.gson.JsonPrimitive(id));
        if (id.isEmpty() || !action.equals("write") || !a.string("text", "").isBlank()) {
            throw new ToolError("file: " + ASKED + "<id> takes read, list, and write with an empty text, which takes your own question back; the yes is the person's click");
        }
        return call("withdraw", "id", new com.google.gson.JsonPrimitive(id));
    }

    /** {@code client/<name>}: a program on players' clients, by the same actions as a file; its text an object or that as JSON text. */
    private static Call client(String action, A a, String path) throws ToolError {
        String name = path.length() > CLIENT.length() ? path.substring(CLIENT.length()) : "";
        if (List.of("append", "edit", "search").contains(action)) throw new ToolError("file: a program is written with write (data alone is merged into its live data), not " + action);
        a.only("file " + CLIENT, "base", "readers", "writers", "subject", "offset");
        JsonObject p = new JsonObject();
        if (name.isEmpty()) {
            if (!action.equals("list")) throw new ToolError("file: " + CLIENT + "<name>, one name");
            p.addProperty("action", "list");
            return new Call("client", p);
        }
        p.addProperty("action", action.equals("list") ? "read" : action);
        p.addProperty("name", name);
        if (!action.equals("write")) return new Call("client", p);
        JsonElement text = a.get("text");
        if (text.isJsonPrimitive()) {
            if (text.getAsString().isBlank()) {
                p.addProperty("action", "remove");
                return new Call("client", p);
            }
            try {
                text = JsonParser.parseString(text.getAsString());
            } catch (com.google.gson.JsonParseException e) {
                throw new ToolError("file: " + path + ": the text is a JSON object (" + e.getMessage() + ")");
            }
        }
        if (!(text instanceof JsonObject body)) throw new ToolError("file: " + path + ": the text is a JSON object {players, code, data}");
        takeOnly(path, body, p, "players", "code", "data");
        return new Call("client", p);
    }

    private static void takeOnly(String path, JsonObject body, JsonObject into, String... keys) throws ToolError {
        Set<String> ok = Set.of(keys);
        for (String k : body.keySet()) {
            if (!ok.contains(k)) throw new ToolError("file: " + path + ": the text takes " + String.join(", ", keys) + ", not " + k);
            into.add(k, body.get(k).deepCopy());
        }
    }

    private static JsonObject strip(JsonObject args, String... keys) {
        JsonObject out = args.deepCopy();
        for (String k : keys) out.remove(k);
        return out;
    }

    private static Call call(String method, Object... kv) {
        JsonObject p = new JsonObject();
        for (int i = 0; i < kv.length; i += 2) {
            JsonElement v = (JsonElement) kv[i + 1];
            if (v != null && !v.isJsonNull()) p.add((String) kv[i], v.deepCopy());
        }
        return new Call(method, p);
    }

    /** Arguments with the adapter's checks: unknown arguments, missing ones, points of the wrong length. */
    private record A(String tool, JsonObject json) {
        boolean has(String k) {
            JsonElement e = json.get(k);
            return e != null && !e.isJsonNull();
        }

        JsonElement get(String k) {
            return has(k) ? json.get(k) : null;
        }

        String string(String k, String fallback) throws ToolError {
            if (!has(k)) return fallback;
            JsonElement e = json.get(k);
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new ToolError(tool + ": " + k + " must be a string");
            return e.getAsString();
        }

        boolean bool(String k) throws ToolError {
            if (!has(k)) return false;
            JsonElement e = json.get(k);
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) throw new ToolError(tool + ": " + k + " must be true or false");
            return e.getAsBoolean();
        }

        /** The action asked for, {@code list} by default ({@link #choice}). */
        String action(Map<String, List<String>> takes) throws ToolError {
            return choice("action", "list", takes);
        }

        /** What {@code key} asks for, one of {@code takes}, given only the arguments that one takes. */
        String choice(String key, String fallback, Map<String, List<String>> takes) throws ToolError {
            Set<String> all = new LinkedHashSet<>();
            takes.values().forEach(all::addAll);
            all.add(key);
            allow(all.toArray(String[]::new));
            String chosen = string(key, fallback);
            if (!takes.containsKey(chosen)) {
                List<String> names = List.copyOf(takes.keySet());
                throw new ToolError(tool + ": " + key + " is " + String.join(", ", names.subList(0, names.size() - 1)) + " or " + names.getLast() + ", not '" + chosen + "'");
            }
            all.removeAll(takes.get(chosen));
            all.remove(key);
            only(tool + " " + chosen, all.toArray(String[]::new));
            return chosen;
        }

        /** Whether an argument is given and is not its schema's default, which some clients fill in by themselves and which asks for nothing. */
        boolean unusual(String k) {
            if (!has(k)) return false;
            JsonObject t = FULL.get(tool);
            JsonObject p = t == null ? null : t.getAsJsonObject("inputSchema").getAsJsonObject("properties").getAsJsonObject(k);
            return p == null || !json.get(k).equals(p.get("default"));
        }

        /** These arguments, as given, for the method of the same words. */
        Call pass(String method, List<String> keys) {
            JsonObject p = new JsonObject();
            copy(p, keys);
            return new Call(method, p);
        }

        void copy(JsonObject into, List<String> keys) {
            for (String k : keys) if (has(k)) into.add(k, json.get(k));
        }

        void allow(String... keys) throws ToolError {
            Set<String> ok = Set.of(keys);
            List<String> extra = json.keySet().stream().filter(k -> !ok.contains(k) && has(k)).sorted().toList();
            if (!extra.isEmpty()) throw new ToolError(tool + ": does not take " + String.join(", ", extra));
        }

        /** Refuses those given here that {@code where} does not take ({@link #unusual}). */
        void only(String where, String... notTaken) throws ToolError {
            List<String> extra = new ArrayList<>();
            for (String k : notTaken) if (unusual(k)) extra.add(k);
            if (!extra.isEmpty()) throw new ToolError(where + ": does not take " + String.join(", ", extra));
        }

        void need(String... keys) throws ToolError {
            List<String> missing = new ArrayList<>();
            for (String k : keys) if (!has(k)) missing.add(k);
            if (!missing.isEmpty()) throw new ToolError(tool + ": missing parameter " + String.join(", ", missing));
        }

        void points(int n, String... keys) throws ToolError {
            for (String k : keys) {
                if (!has(k)) continue;
                JsonElement e = json.get(k);
                if (!e.isJsonArray() || e.getAsJsonArray().size() != n) {
                    throw new ToolError(tool + ": " + k + " must be " + (n == 2 ? "[x, z]" : "[x, y, z]"));
                }
            }
        }
    }

    /** Whether a {@code wait} is zero, read as the method reads it (a number given as text too); not a number: refused. */
    private static boolean zero(com.google.gson.JsonElement e) throws ToolError {
        try {
            if (e.isJsonPrimitive() && !e.getAsJsonPrimitive().isBoolean()) return new java.math.BigDecimal(e.getAsString().strip()).signum() == 0;
        } catch (NumberFormatException x) {
            // refused below
        }
        throw new ToolError("job: wait is seconds, a number");
    }
}
