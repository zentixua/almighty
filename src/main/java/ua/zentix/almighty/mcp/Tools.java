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
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The MCP tools: definitions (names, descriptions, input schemas, annotations) in
 * {@code assets/almighty/mcp/tools.json}, the one source for every harness; and
 * how each tool call becomes one bridge method call, with the argument checks the Python adapter made (the bridge
 * would name {@code from}/{@code to} instead of {@code start}/{@code end} and silently ignore extra parameters).
 * The 15 tools of the gm-sessions surface (S6): nine world tools and the six mechanisms. Methods no tool reaches stay
 * on {@code /rpc} for the owner's CLI ({@code changes}, {@code undo {change}}, {@code audit}, {@code players},
 * {@code ships}, {@code pending}); a few levers live under {@code file} paths ({@link #fileLever}).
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

    /** Last of the constants: loading reads those above. */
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
     * Every tool takes {@code for} (plan 4.13: one optional parameter everywhere, no new tools): the person the call is
     * made for. A mind passes it when several people spoke to it (P1: the server knows who did, and takes nobody
     * else). Another agent passes the ticket of the person's line. The server then acts with that person's rights
     * (capped by the agent's ceiling), asks them first only for what the owner listed in confirm_first, and sends them a
     * receipt.
     */
    public static final String FOR = "A mind: the name of the person whose request this call serves, when several people spoke to "
            + "you in this work; it then acts with that person's rights. Without it a call acts for whoever spoke to you (only what every "
            + "one of them may), or for whoever wrote the note that woke you; notes that come later change nothing. Only somebody whose own "
            + "request reached you in this work can be named; the result, or the refusal, says as whom (as). An agent that "
            + "is not a mind passes the ticket of the person's line instead, and without it runs with its own rights (status shows them).";

    /** Every tool also takes {@code summary}: the agent's short words for the call, shown to the player beside the server's facts. */
    public static final String SUMMARY = "With for: a short plain phrase (up to " + ua.zentix.almighty.policy.Summary.MAX
            + " characters) of what this call does, in the player's words and language, e.g. \"snow over your base\". The "
            + "player sees it in quotes, as your words, beside the server's own description of what runs in their confirmation "
            + "and receipt; formatting is dropped, and a summary that imitates the server's own words (its name, \"what runs\", "
            + "\"asked by\", \"cannot be undone\", in English or Russian) is not shown.";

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
    public static final String SCOPE = "Set by your host when you are a subagent: the scope this call acts in. Leave it unset.";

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
                a.allow("center", "radius", "start", "end", "type", "limit", "dimension");
                a.points(3, "center", "start", "end");
                yield call("entities", "center", a.get("center"), "radius", a.get("radius"), "from", a.get("start"),
                        "to", a.get("end"), "type", a.get("type"), "limit", a.get("limit"), "dimension", a.get("dimension"));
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
                    a.only("script on", "path", "version", "name", "args", "wait", "timeout_s", "sync_ms");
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
                a.allow("ops", "undo_change", "undo_history", "override", "dimension", "wait");
                int given = (a.has("ops") ? 1 : 0) + (a.has("undo_change") ? 1 : 0) + (a.has("undo_history") ? 1 : 0);
                if (given != 1) {
                    throw new ToolError("build: exactly one of ops (build), undo_change (change id to revert)"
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
                    yield call("cancel", "id", a.get("id"));
                }
                yield call("job", "id", a.get("id"), "wait", a.get("wait"), "detail", a.get("detail"));
            }
            case "bot" -> bot(a);
            case "scope" -> scope(a);
            case "mind" -> mind(a);
            case "file" -> {
                // WP5: one tool over the file tree; each action takes only its own arguments.
                a.allow("action", "path", "text", "base", "readers", "writers", "subject", "query", "offset");
                String action = a.string("action", "list");
                Map<String, List<String>> takes = Map.of("read", List.of("path", "offset"), "write", List.of("path", "text", "base", "readers", "writers", "subject"),
                        "append", List.of("path", "text", "base", "readers", "writers", "subject"),
                        "list", List.of("path", "offset"), "search", List.of("path", "query", "offset"), "history", List.of("path"), "undo", List.of("path"),
                        "purge", List.of("path"));
                if (!takes.containsKey(action)) throw new ToolError("file: action is read, write, append, list, search, history, undo or purge, not '" + action + "'");
                List<String> not = new ArrayList<>(List.of("path", "text", "base", "readers", "writers", "subject", "query", "offset"));
                not.removeAll(takes.get(action));
                a.only("file " + action, not.toArray(String[]::new));
                if (!action.equals("list") && !action.equals("search")) a.need("path");
                if (action.equals("write") || action.equals("append")) a.need("text");
                if (action.equals("search")) a.need("query");
                Call lever = fileLever(action, a);
                if (lever != null) yield lever;
                JsonObject p = new JsonObject();
                p.addProperty("action", action);
                for (String k : takes.get(action)) if (a.has(k)) p.add(k, a.get(k));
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
                        for (String n : names.isEmpty() ? java.util.List.of("all") : names) {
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

    private static Call rule(A a) throws ToolError {
        List<String> adds = List.of("on", "when", "then", "files", "script", "claim", "priority", "every", "limit", "missed", "budget_ms", "persist",
                "ttl_hours", "name");
        List<String> all = new ArrayList<>(adds);
        all.add("query");
        all.add("detail");
        List<String> known = new ArrayList<>(all);
        known.add("action");
        a.allow(known.toArray(String[]::new));
        String action = a.string("action", "list");
        Map<String, List<String>> takes = Map.of("add", adds, "remove", List.of("name"), "list", List.of("query", "detail"), "types", List.of("query"));
        if (!takes.containsKey(action)) throw new ToolError("rule: action is add, remove, list or types, not '" + action + "'");
        List<String> not = new ArrayList<>(all);
        not.removeAll(takes.get(action));
        a.only("rule " + action, not.toArray(String[]::new));
        return switch (action) {
            case "add" -> {
                a.need("on");
                JsonObject p = new JsonObject();
                for (String k : adds) if (a.has(k)) p.add(k, a.get(k));
                yield new Call("rule.add", p);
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
        a.allow("kind", "center", "size", "start", "end", "below", "marks", "direction", "properties", "dimension", "wait",
                "who", "eye", "yaw", "pitch", "image", "width", "height", "fov", "distance", "radius", "since", "until", "by", "page", "find");
        a.need("kind");
        String kind = a.get("kind").getAsString();
        String[] historyOnly = {"since", "until", "by", "page"};
        if (!kind.equals("history")) a.only("view " + kind, historyOnly);
        if (!kind.equals("blocks")) a.only("view " + kind, "find");
        String[] eyeOnly = {"who", "eye", "yaw", "pitch", "width", "height", "fov", "distance", "radius"};
        if (a.has("image") && (kind.equals("blocks") || kind.equals("history"))) throw new ToolError("view " + kind + ": text only; image goes with map, look and eye");
        if (kind.equals("eye")) {
            a.only("view eye", "center", "start", "end", "below", "marks", "direction");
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
            for (String k : List.of("yaw", "pitch", "dimension", "image", "width", "height", "fov", "distance", "radius", "wait")) {
                if (a.has(k)) p.add(k, a.get(k));
            }
            return new Call("see", p);
        }
        a.only("view " + kind, eyeOnly);
        switch (kind) {
            case "map" -> {
                a.only("view map", "direction");
                boolean byCenter = a.has("center") && !a.has("start") && !a.has("end");
                boolean byCorners = !a.has("center") && a.has("start") && a.has("end");
                if (!(byCenter || byCorners)) throw new ToolError("view map: center [x, z] or both corners start and end [x, z]");
                a.points(2, "center", "start", "end");
                return call("map", "center", a.get("center"), "size", byCenter ? a.get("size") : null, "from", a.get("start"),
                        "to", a.get("end"), "below", a.get("below"), "marks", a.get("marks"), "dimension", a.get("dimension"), "wait", a.get("wait"),
                        "image", a.get("image"));
            }
            case "look" -> {
                a.only("view look", "center", "below", "marks");
                a.need("start", "end", "direction");
                a.points(3, "start", "end");
                return call("look", "from", a.get("start"), "to", a.get("end"), "look", a.get("direction"), "dimension", a.get("dimension"),
                        "wait", a.get("wait"), "image", a.get("image"));
            }
            case "blocks" -> {
                a.only("view blocks", "center", "below", "marks", "direction");
                a.need("start", "end");
                a.points(3, "start", "end");
                return call("blocks", "from", a.get("start"), "to", a.get("end"), "properties", a.get("properties"), "find", a.get("find"),
                        "dimension", a.get("dimension"), "wait", a.get("wait"));
            }
            case "history" -> {
                a.only("view history", "center", "size", "below", "marks", "direction", "properties", "wait");
                a.need("start", "end");
                a.points(3, "start", "end");
                if (a.has("since") == a.has("page")) throw new ToolError("view history: since (seconds back), or page (the next of the answer before)");
                if (a.has("page")) a.only("view history page", "until");
                return call("history", "from", a.get("start"), "to", a.get("end"), "since", a.get("since"), "until", a.get("until"),
                        "by", a.get("by"), "page", a.get("page"), "dimension", a.get("dimension"));
            }
            default -> throw new ToolError("view: kind is map, look, blocks, eye or history, not '" + kind + "'");
        }
    }

    private static Call area(A a) throws ToolError {
        a.allow("action", "start", "end", "ttl_seconds", "wait", "id", "dimension");
        String action = a.string("action", "list");
        return switch (action) {
            case "prepare" -> {
                a.only("area prepare", "id");
                a.need("start", "end");
                a.points(2, "start", "end");
                yield call("area.prepare", "from", a.get("start"), "to", a.get("end"), "ttl_seconds", a.get("ttl_seconds"),
                        "wait", a.get("wait"), "dimension", a.get("dimension"));
            }
            case "release" -> {
                a.only("area release", "start", "end", "dimension");
                a.need("id");
                yield call("area.release", "id", a.get("id"));
            }
            case "list" -> {
                a.only("area list", "start", "end", "id", "dimension");
                yield call("areas");
            }
            default -> throw new ToolError("area: action is prepare, release or list, not '" + action + "'");
        };
    }

    private static Call bot(A a) throws ToolError {
        a.allow("action", "name", "actions", "replace", "wait", "pos", "dimension", "yaw", "pitch", "gamemode", "skin", "marker",
                "auto_respawn", "after");
        String action = a.string("action", "list");
        List<String> all = List.of("name", "actions", "pos", "dimension", "yaw", "pitch", "gamemode", "skin", "marker", "auto_respawn", "after");
        Map<String, List<String>> takes = Map.of(
                "spawn", List.of("name", "pos", "dimension", "yaw", "pitch", "gamemode", "skin", "marker", "auto_respawn"),
                "remove", List.of("name"), "list", List.of(), "state", List.of("name", "after"), "act", List.of("name", "actions"));
        if (!takes.containsKey(action)) throw new ToolError("bot: action is spawn, remove, list, state or act, not '" + action + "'");
        List<String> not = new ArrayList<>(all);
        not.removeAll(takes.get(action));
        a.only("bot " + action, not.toArray(String[]::new));
        if (action.equals("list")) return call("bots");
        a.need("name");
        return switch (action) {
            case "spawn" -> {
                a.points(3, "pos");
                JsonObject p = new JsonObject();
                for (String k : takes.get("spawn")) if (a.has(k)) p.add(k, a.get(k));
                yield new Call("bot.spawn", p);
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
        a.allow("action", "name", "select", "budget_usd");
        String action = a.string("action", "list");
        if (!List.of("open", "use", "list", "pause", "resume", "stop", "undo").contains(action)) {
            throw new ToolError("scope: action is open, use, list, pause, resume, stop or undo, not '" + action + "'");
        }
        if (!action.equals("undo")) a.only("scope " + action, "select");
        if (!action.equals("open")) a.only("scope " + action, "budget_usd");
        if (action.equals("list")) return call("scopes", "name", a.get("name"));
        a.need("name");
        return call("scope." + action, "name", a.get("name"), "select", a.get("select"), "budget_usd", a.get("budget_usd"));
    }

    /** {@code mind}: open, set, close or list minds (gm-sessions WP3); each action takes only its own arguments. */
    private static Call mind(A a) throws ToolError {
        List<String> all = List.of("name", "brief", "model", "effort", "drop", "budget_usd", "ttl_hours", "delivery", "batch_s");
        a.allow("action", "name", "brief", "model", "effort", "drop", "budget_usd", "ttl_hours", "delivery", "batch_s");
        String action = a.string("action", "list");
        Map<String, List<String>> takes = Map.of("open", all, "set", all, "close", List.of("name"), "list", List.of());
        if (!takes.containsKey(action)) throw new ToolError("mind: action is open, set, close or list, not '" + action + "'");
        List<String> not = new ArrayList<>(all);
        not.removeAll(takes.get(action));
        a.only("mind " + action, not.toArray(String[]::new));
        if (action.equals("list")) return call("minds");
        a.need("name");
        if (action.equals("open")) a.need("brief");
        JsonObject p = new JsonObject();
        for (String k : takes.get(action)) if (a.has(k)) p.add(k, a.get(k).deepCopy());
        return new Call("mind." + action, p);
    }

    /** The {@code file} paths that are levers of their own method, not files of the tree (gm-sessions WP7). */
    static final String PACKS = "packs/", ROLES = "rights/roles/", LIFTS = "rights/lifts/", CLIENT = "client/";

    /**
     * A {@code file} call on a lever's path, as that lever's own method (so the gate checks that method's rights and
     * friction, as when it was called by name), or null for an ordinary file:
     * <ul>
     * <li>{@code packs/<name>}: a resource pack sent to players ({@code pack}); write the text
     * {@code {"files": {path: text or {"base64": ..}} | "zip_base64": .., "keep"? (add to the pack, null takes a
     * file out), "players"?: "all" or names, "required"?, "prompt"?}}, an empty text removes it; read shows its files, list the packs.</li>
     * <li>{@code rights/roles/<player>}: a player's role ({@code role}); write {@code {"role", "duration"? | "until"?}},
     * an empty text clears it. As asked by an admin or the owner it applies; otherwise the owner is asked.</li>
     * <li>{@code rights/lifts/<kind>}: a time-bound lift of an effect kind or method node for a role and up
     * ({@code grant}); write {@code {"role", "until" | "duration" | "always"}}.</li>
     * </ul>
     * Only write (and for packs read and list) is a lever here: their undo is the change's ({@code build {undo_change}}).
     * Own code: these methods have their own rights and friction (the owner's approval of a role or a lift, the pack's
     * content checks), so a path here is routed to them rather than becoming a stored file the gate would read as one.
     */
    private static Call fileLever(String action, A a) throws ToolError {
        String path = a.has("path") ? a.get("path").getAsString().strip() : "";
        if (path.startsWith(CLIENT) || path.equals("client")) return client(action, a, path);
        if (a.has("text") && !a.get("text").isJsonPrimitive()) throw new ToolError("file: text is a text (an object only under " + CLIENT + ")");
        String lever = path.startsWith(PACKS) || path.equals("packs") ? PACKS : path.startsWith(ROLES) ? ROLES : path.startsWith(LIFTS) ? LIFTS : null;
        if (lever == null) return null;
        String name = path.length() > lever.length() ? path.substring(lever.length()) : "";
        if (lever.equals(PACKS) && action.equals("read") && !name.isEmpty()) {
            return call("pack", "action", new com.google.gson.JsonPrimitive("read"), "name", new com.google.gson.JsonPrimitive(name));
        }
        if (lever.equals(PACKS) && (action.equals("list") || action.equals("read"))) return call("pack", "action", new com.google.gson.JsonPrimitive("list"));
        if (!action.equals("write")) {
            throw new ToolError("file: " + lever + " is written only (" + (lever.equals(PACKS) ? "read and list show the packs; " : "")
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
                if (body == null) throw new ToolError("file: " + path + ": a lift ends at its time (the owner clears it sooner); write {\"role\", \"until\"}");
                p.addProperty("kind", name);
                takeOnly(path, body, p, "role", "until", "duration", "always");
                return new Call("grant", p);
            }
        }
    }

    /** {@code client/<name>}: a program on players' clients, by the same actions as a file; its text an object or that as JSON text. */
    private static Call client(String action, A a, String path) throws ToolError {
        String name = path.length() > CLIENT.length() ? path.substring(CLIENT.length()) : "";
        if (action.equals("append") || action.equals("search")) throw new ToolError("file: a program is written with write (data alone is merged into its live data), not " + action);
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

        void allow(String... keys) throws ToolError {
            Set<String> ok = Set.of(keys);
            List<String> extra = json.keySet().stream().filter(k -> !ok.contains(k) && has(k)).sorted().toList();
            if (!extra.isEmpty()) throw new ToolError(tool + ": does not take " + String.join(", ", extra));
        }

        void only(String where, String... notTaken) throws ToolError {
            List<String> extra = new ArrayList<>();
            for (String k : notTaken) if (has(k)) extra.add(k);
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
