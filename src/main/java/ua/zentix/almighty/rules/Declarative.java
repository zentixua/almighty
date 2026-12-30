package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Declarative rules: conditions on an event's fields ({@code when}) and actions in order
 * ({@code then}). A loader event's fields are those of {@code Json.fields(event)}; a stream event's are the event itself
 * (with the bindings of its {@code on} pattern); a path is dotted ({@code entity.name}, {@code pos.1}).
 * <ul>
 * <li>{@code when}: {@code {"path": value}} (equal), or {@code {"path": {"ne"|"lt"|"gt"|"in"|"contains"|"exists": x}}};
 * all must hold.</li>
 * <li>{@code then}: {@code "cancel"} (a loader event only), {@code {"command": text}}, {@code {"script": groovy}},
 * {@code {"say": [deliveries as in say]}}, {@code {"deliver": "mind/<m>", "note"?: text}},
 * {@code {"file": {"path": p, "set"|"append": text}}}. {@code {path}} in shown text (say text, a note, a file's
 * text) is the field's text; in addresses ({@code to}, a mind, a file's path) and commands only values of letters,
 * digits and {@code _ : . -} are filled in (no command injection through chat text or names).</li>
 * </ul>
 * Pure: no world access, unit-tested.
 */
public final class Declarative {
    private Declarative() {}

    static final int MAX_ACTIONS = 8;
    static final int MAX_CONDITIONS = 16;
    static final int MAX_FILES = 8;
    /** Levels of a file's JSON a rule sees, as many as any value a call is given ({@code Json#exact}). */
    static final int MAX_DEPTH = 64;
    static final int MAX_TEXT = 256;
    /** A note, a file's text and a say's text may be longer than a command. */
    static final int MAX_NOTE = 4000;
    /** The paths of programs on clients ({@code clients/Clients}). */
    public static final String CLIENT = "client/";
    private static final Pattern FIELD = Pattern.compile("\\{([A-Za-z0-9_.]{1,64})}");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_:.\\-]{1,64}");
    private static final Pattern INDEX = Pattern.compile("\\d{1,3}");
    private static final Set<String> OPS = Set.of("ne", "lt", "gt", "in", "contains", "exists");
    private static final String THEN = "then: \"cancel\", {\"command\": text}, {\"script\": groovy}, {\"say\": [deliveries]},"
            + " {\"deliver\": \"mind/<name>\", \"note\": text}, {\"file\": {\"path\": p, \"set\" or \"append\": text}}";

    /**
     * Who a rule acts for: an agent unasked ({@code player} null), a player's request, or the owner ({@code agent} null);
     * and the scope it joined ({@code scope/Scopes}; null: none, the console's), which a stop or pause of that scope
     * reaches. The scope never changes who the rule acts for.
     */
    public record Creator(String agent, UUID player, String name, String scope) {
        public static final Creator OWNER = new Creator(null, null, null, null);

        public Creator(String agent, UUID player, String name) {
            this(agent, player, name, null);
        }

        public Creator in(String scope) {
            return new Creator(agent, player, name, scope);
        }

        /** The mind that made it (its scope's root is {@code mind:<m>}), or null. */
        public String mind() {
            return ua.zentix.almighty.scope.ScopePaths.mind(scope);
        }

        public JsonObject json() {
            JsonObject o = new JsonObject();
            if (agent != null) o.addProperty("agent", agent);
            if (player != null) o.addProperty("player", player.toString());
            if (name != null) o.addProperty("name", name);
            if (scope != null) o.addProperty("scope", scope);
            return o;
        }

        public static Creator from(JsonElement e) {
            if (e == null || !e.isJsonObject()) return OWNER;
            JsonObject o = e.getAsJsonObject();
            return new Creator(o.has("agent") ? o.get("agent").getAsString() : null,
                    o.has("player") ? UUID.fromString(o.get("player").getAsString()) : null,
                    o.has("name") ? o.get("name").getAsString() : null,
                    o.has("scope") ? o.get("scope").getAsString() : null);
        }

        public String describe() {
            if (agent == null) return "the owner";
            String who = player == null ? "agent " + agent + " (unasked)" : name + " (through agent " + agent + ")";
            return mind() != null ? who.replace("agent " + agent, "mind " + mind()) : who;
        }
    }

    /**
     * One action. {@code text}: a command, a script's code, a note, a file's text; {@code target}: a deliver's
     * {@code mind/<m>}, a file's path; {@code mode}: a file's {@code set} or {@code append}; {@code deliveries}: a say's
     * list as given; {@code script}: the compiled script (set by {@code Rules} on the bridge thread).
     */
    public record Action(String kind, String text, String target, String mode, JsonArray deliveries, ua.zentix.almighty.script.Scripts.Compiled script) {
        Action(String kind, String text) {
            this(kind, text, null, null, null, null);
        }

        public Action compiled(ua.zentix.almighty.script.Scripts.Compiled s) {
            return new Action(kind, text, target, mode, deliveries, s);
        }
    }

    /**
     * {@code files}: what a fire reads, the name it goes by ({@code {files.<name>}}) and its path. Told once, for every fire:
     * {@code whenEvent} and {@code whenFiles}, the conditions on the event and on what its files hold; {@code kinds}, the
     * kinds of its actions; {@code asked}, the event's properties its conditions name.
     */
    public record Decl(JsonObject when, List<Action> then, java.util.Map<String, String> files, JsonObject whenEvent, JsonObject whenFiles,
                       Set<String> kinds, Set<String> asked) {
        Decl(JsonObject when, List<Action> then, java.util.Map<String, String> files) {
            this(when, then, files, part(when, false), part(when, true), then.stream().map(Action::kind).collect(java.util.stream.Collectors.toUnmodifiableSet()),
                    part(when, false).keySet().stream().map(p -> p.split("\\.", 2)[0]).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        }

        Decl with(List<Action> actions) {
            return new Decl(when, actions, files, whenEvent, whenFiles, kinds, asked);
        }

        private static JsonObject part(JsonObject when, boolean ofFiles) {
            JsonObject out = new JsonObject();
            for (var e : when.entrySet()) if (ofFile(e.getKey()) == ofFiles) out.add(e.getKey(), e.getValue());
            return out;
        }

        /** Whether its conditions ask for this property of an event ({@code untrusted} is told of all of them). */
        boolean asks(String property) {
            return asked.contains(property) || asked.contains(ua.zentix.almighty.stream.Words.UNTRUSTED);
        }

        public boolean cancels() {
            return kinds.contains("cancel");
        }

        /** Whether it does nothing but stop what it is about: a guard, which stays on ({@code Rule#overBudget}). */
        public boolean guards() {
            return kinds.equals(Set.of("cancel"));
        }

        /** Whether a say hands on what a file holds. */
        boolean saysFile() {
            return actions("say").stream().flatMap(a -> a.deliveries.asList().stream())
                    .anyMatch(d -> quotesFile(ua.zentix.almighty.platform.JsonFields.string(d.getAsJsonObject(), "text")));
        }

        /** Whether any say speaks to anyone but the creator themself (see {@link #speaksToAll}). */
        public boolean saysToAll(Creator c) {
            for (Action a : actions("say")) {
                for (JsonElement d : a.deliveries) {
                    JsonObject o = d.getAsJsonObject();
                    String style = o.get("style") instanceof com.google.gson.JsonPrimitive s ? s.getAsString().toLowerCase(Locale.ROOT) : "chat";
                    if (speaksToAll(o.get("to").getAsString(), style, c)) return true;
                }
            }
            return false;
        }

        public List<Action> actions(String kind) {
            return then.stream().filter(a -> a.kind.equals(kind)).toList();
        }

        public boolean commands() {
            return kinds.contains("command");
        }

        /**
         * An action that hands its creator where a player is or what they hold: a say, a file's text or a command
         * filled from fields beyond who it is (a name, UUID, id or type: what every player sees in the tab list), or a
         * deliver (it hands the mind the whole event). A say sent to the event's own player (a {@code to} that is a
         * field) tells that player only about themself.
         */
        public boolean fillsFields() {
            for (Action a : then) {
                boolean fills = switch (a.kind) {
                    case "deliver" -> true;
                    case "command" -> observes(a.text, !files.isEmpty());
                    case "file" -> observes(a.text, !files.isEmpty()) || observes(a.target, !files.isEmpty());
                    case "say" -> {
                        boolean any = false;
                        for (JsonElement d : a.deliveries) {
                            JsonObject o = d.getAsJsonObject();
                            String text = o.get("text") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
                            any |= observes(text, !files.isEmpty()) && !hasFields(o.get("to").getAsString());
                        }
                        yield any;
                    }
                    default -> false;
                };
                if (fills) return true;
            }
            return false;
        }

        /** Whether a script runs as one of the actions. */
        public boolean scripts() {
            return kinds.contains("script");
        }

        /** Whether the rule is the owner's code alone, which reads the event itself. */
        boolean codeAlone() {
            return when.isEmpty() && files.isEmpty() && kinds.equals(Set.of("script"));
        }

        /** Whether something a fire does is filled from the event's fields: a file's path, or any action but a cancel and a script. */
        boolean fills() {
            return !files.isEmpty() || !Set.of("cancel", "script").containsAll(kinds);
        }
    }

    /**
     * Whether a delivery speaks to everyone: anything but a chat line to the creator player themself, or a note to a
     * mind (a note to a mind is {@code speak.reply}'s, as in {@code say}). Deliberately not
     * {@code MethodNodes.replyToRequester}, which also counts an actionbar line to the requester as a private reply:
     * that reads one call's parameters, this a rule's stored action that speaks at every matching event, and a creator's
     * rule saying to their own actionbar has needed {@code speak.all} since rules were bound to their creator (#58).
     */
    public static boolean speaksToAll(String to, String style, Creator c) {
        if (to != null && to.startsWith("mind/")) return false;
        String person = ua.zentix.almighty.act.Deliveries.personName(to);
        return person == null || !style.equals("chat") || c.name() == null || !ua.zentix.almighty.policy.Nodes.isSelf(c.player(), c.name(), person);
    }

    /** Whether events of this type have a place in the world (a block's, or an entity's): cancels can be zone-limited. */
    public static boolean placed(Class<?> type) {
        return ua.zentix.almighty.platform.Platform.get().events().placed(type);
    }

    /** The field a rule's files are under. */
    static final String FILES = "files";

    static boolean ofFile(String field) {
        return field.startsWith(FILES + ".");
    }

    static final String FILE_TO_MIND = "a note to a mind carries no file's text: name the file, and the mind reads it and sees who wrote it";

    /** Whether {@code text} would hand a file's words to a mind as the rule's own. */
    static boolean fileToMind(String to, String text) {
        return to != null && to.startsWith("mind/") && quotesFile(text);
    }

    /** Whether {@code text} is filled from what a file holds. */
    static boolean quotesFile(String text) {
        if (text == null) return false;
        Matcher m = FIELD.matcher(text);
        while (m.find()) if (m.group(1).equals(FILES) || ofFile(m.group(1))) return true;
        return false;
    }

    /** What a rule sees of a file: a {@code .json} by its fields, any other as its text; nothing (null) when there is none. */
    static JsonElement content(String path, String text) {
        if (text == null) return com.google.gson.JsonNull.INSTANCE;
        if (!path.toLowerCase(Locale.ROOT).endsWith(".json")) return new com.google.gson.JsonPrimitive(text);
        JsonElement read;
        try {
            read = com.google.gson.JsonParser.parseString(text);
        } catch (com.google.gson.JsonParseException e) {
            throw new IllegalStateException(path + " is not JSON: " + e.getMessage());
        }
        if (deeper(read, MAX_DEPTH)) throw new IllegalStateException(path + ": nested deeper than " + MAX_DEPTH + " levels");
        return read;
    }

    /** Whether {@code e} nests past {@code levels}: writing it as text or copying it would overflow the server thread's stack. */
    private static boolean deeper(JsonElement e, int levels) {
        if (e.isJsonPrimitive() || e.isJsonNull()) return false;
        if (levels == 0) return true;
        for (JsonElement x : e.isJsonArray() ? e.getAsJsonArray().asList() : e.getAsJsonObject().asMap().values()) if (deeper(x, levels - 1)) return true;
        return false;
    }

    /** {@code files} as given: {@code {name: path}}. */
    private static java.util.Map<String, String> files(JsonElement given) throws RpcException {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        if (given == null || given.isJsonNull()) return out;
        String form = "files: {\"<name>\": \"<path>\"}, at most " + MAX_FILES + " files the rule reads, each then the field {files.<name>} (more data: one .json with a field for each)";
        if (!(given instanceof JsonObject o) || o.size() > MAX_FILES) throw RpcException.badRequest(form);
        for (var e : o.entrySet()) {
            if (!e.getKey().matches("[A-Za-z0-9_]{1,32}")) throw RpcException.badRequest(form + "; a name is letters, digits and _");
            String path = string(o, e.getKey(), MAX_TEXT);
            // A path filled from the event is checked as it is read.
            if (!hasFields(path)) {
                String clean = ua.zentix.almighty.documents.FileTree.clean(path, false);
                if (ua.zentix.almighty.documents.FileTree.table(clean) || clean.startsWith(ua.zentix.almighty.documents.FileTree.CATALOG)) {
                    throw RpcException.badRequest("files: " + clean + ": a rule reads the game masters' files, not the owner's tables or the catalog");
                }
            }
            out.put(e.getKey(), path);
        }
        return out;
    }

    /** {@code when} and {@code then} without files. */
    public static Decl parse(JsonElement when, JsonElement then) throws RpcException {
        return parse(when, then, null);
    }

    /** {@code when}, {@code then} and {@code files} as given; no {@code then} is a 400 (a rule does something). */
    public static Decl parse(JsonElement when, JsonElement then, JsonElement read) throws RpcException {
        JsonObject w = new JsonObject();
        if (when != null) {
            if (!when.isJsonObject()) throw RpcException.badRequest("when: an object of field conditions, such as {\"entity.name\": \"Steve\"}");
            w = when.getAsJsonObject();
            if (w.size() > MAX_CONDITIONS) throw RpcException.badRequest("when: at most " + MAX_CONDITIONS + " conditions");
            for (var e : w.entrySet()) {
                if (!e.getKey().matches("[A-Za-z0-9_.]{1,64}")) throw RpcException.badRequest("when: field path " + e.getKey());
                if (e.getValue().isJsonObject()) {
                    JsonObject c = e.getValue().getAsJsonObject();
                    if (c.size() != 1 || !OPS.contains(c.keySet().iterator().next())) {
                        throw RpcException.badRequest("when." + e.getKey() + ": a value, or one of " + String.join(", ", new java.util.TreeSet<>(OPS)));
                    }
                }
            }
        }
        if (then == null) throw RpcException.badRequest("then: what the rule does (or script: code)");
        JsonArray list;
        if (then.isJsonArray()) {
            list = then.getAsJsonArray();
        } else {
            list = new JsonArray();
            list.add(then);
        }
        if (list.isEmpty() || list.size() > MAX_ACTIONS) throw RpcException.badRequest("then: 1 to " + MAX_ACTIONS + " actions");
        List<Action> actions = new ArrayList<>();
        for (JsonElement a : list) actions.add(action(a));
        java.util.Map<String, String> files = files(read);
        if (!files.isEmpty()) {
            for (Action a : actions) {
                boolean mind = fileToMind(a.target, a.text);
                if (a.deliveries != null) {
                    for (JsonElement d : a.deliveries) {
                        JsonObject o = d.getAsJsonObject();
                        mind |= fileToMind(o.get("to").getAsString(), ua.zentix.almighty.platform.JsonFields.string(o, "text"));
                    }
                }
                if (mind) throw RpcException.badRequest("then: " + FILE_TO_MIND);
            }
        }
        return new Decl(w, List.copyOf(actions), java.util.Collections.unmodifiableMap(files));
    }

    private static Action action(JsonElement a) throws RpcException {
        if (a.isJsonPrimitive() && a.getAsString().equals("cancel")) return new Action("cancel", null);
        if (!a.isJsonObject() || a.getAsJsonObject().size() < 1) throw RpcException.badRequest(THEN);
        JsonObject o = a.getAsJsonObject();
        if (o.has("command")) {
            only(o, "command");
            return new Action("command", string(o, "command", MAX_TEXT));
        }
        if (o.has("script")) {
            only(o, "script");
            String code = ua.zentix.almighty.platform.JsonFields.string(o, "script");
            if (code == null || code.isBlank()) throw RpcException.badRequest("then: {\"script\": groovy code}");
            return new Action("script", code);
        }
        if (o.has("say")) {
            only(o, "say");
            if (!(o.get("say") instanceof JsonArray d) || d.isEmpty() || d.size() > 8) {
                throw RpcException.badRequest("then: {\"say\": [deliveries as in say: {to, text, style?, as?}]}, 1 to 8");
            }
            for (int i = 0; i < d.size(); i++) {
                if (!(d.get(i) instanceof JsonObject x) || !(x.get("to") instanceof com.google.gson.JsonPrimitive to) || !to.isString()) {
                    throw RpcException.badRequest("say[" + i + "]: {to, text, style?, as?}");
                }
                if (x.get("text") instanceof com.google.gson.JsonPrimitive t && t.getAsString().length() > MAX_NOTE) {
                    throw RpcException.badRequest("say[" + i + "].text: at most " + MAX_NOTE + " characters");
                }
            }
            return new Action("say", null, null, null, d.deepCopy(), null);
        }
        if (o.has("deliver")) {
            only(o, "deliver", "note");
            String to = string(o, "deliver", MAX_TEXT);
            if (!to.startsWith("mind/") || to.length() < 6) throw RpcException.badRequest("deliver: \"mind/<name>\" (the mind that gets the event)");
            return new Action("deliver", o.has("note") ? string(o, "note", MAX_NOTE) : null, to, null, null, null);
        }
        if (o.has("file")) {
            only(o, "file");
            if (!(o.get("file") instanceof JsonObject f)) throw RpcException.badRequest("then: {\"file\": {\"path\": p, \"set\" or \"append\": text}}");
            only(f, "path", "set", "append");
            if (f.has("set") == f.has("append")) throw RpcException.badRequest("file: exactly one of set or append");
            String mode = f.has("set") ? "set" : "append";
            // A program on clients is JSON: as an object or as its text.
            String text = f.get(mode) instanceof JsonObject o2 && ua.zentix.almighty.platform.JsonFields.string(f, "path", "").startsWith(CLIENT)
                    ? o2.toString() : ua.zentix.almighty.platform.JsonFields.string(f, mode);
            if (text == null || text.length() > MAX_NOTE) throw RpcException.badRequest("file." + mode + ": text of at most " + MAX_NOTE + " characters");
            String path = string(f, "path", MAX_TEXT);
            if (grants(path)) throw new RpcException(403, "policy", "A rule never writes people's consent (" + ua.zentix.almighty.policy.Grants.DIR + "): only their own click does");
            return new Action("file", text, path, mode, null, null);
        }
        throw RpcException.badRequest(THEN);
    }

    /**
     * Whether a rule's file path lands under people's grants: a rule writing as the server could forge consent.
     * Checked on the path as given (add) and as filled (each fire, {@code RuleActions#file}).
     */
    public static boolean grants(String path) {
        if (path == null) return false;
        String p = path.strip().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (p.startsWith("/") || p.startsWith("./")) p = p.substring(p.startsWith("/") ? 1 : 2);
        String dir = ua.zentix.almighty.policy.Grants.DIR;
        return p.startsWith(dir) || p.equals(dir.substring(0, dir.length() - 1)) || p.startsWith("rights/{") || p.equals("rights");
    }

    private static void only(JsonObject o, String... keys) throws RpcException {
        Set<String> allowed = Set.of(keys);
        for (String k : o.keySet()) if (!allowed.contains(k)) throw RpcException.badRequest("then: " + k + " does not go with " + keys[0]);
    }

    private static String string(JsonObject o, String key, int max) throws RpcException {
        String s = ua.zentix.almighty.platform.JsonFields.string(o, key);
        if (s == null || s.isBlank() || s.length() > max) throw RpcException.badRequest(key + ": text of 1 to " + max + " characters");
        return s;
    }

    /** The field at a dotted path (array elements by index); null if absent. */
    static JsonElement path(JsonObject fields, String path) {
        JsonElement at = fields;
        for (String part : path.split("\\.")) {
            if (at == null) return null;
            if (at.isJsonObject()) at = at.getAsJsonObject().get(part);
            else if (at.isJsonArray() && INDEX.matcher(part).matches() && Integer.parseInt(part) < at.getAsJsonArray().size()) {
                at = at.getAsJsonArray().get(Integer.parseInt(part));
            } else return null;
        }
        return at == null || at.isJsonNull() ? null : at;
    }

    public static boolean matches(JsonObject when, JsonObject fields) {
        for (var e : when.entrySet()) {
            JsonElement v = path(fields, e.getKey()), want = e.getValue();
            if (!want.isJsonObject()) {
                if (!same(v, want)) return false;
                continue;
            }
            var c = want.getAsJsonObject().entrySet().iterator().next();
            JsonElement x = c.getValue();
            boolean ok = switch (c.getKey()) {
                case "ne" -> !same(v, x);
                case "lt" -> number(v) != null && number(x) != null && number(v) < number(x);
                case "gt" -> number(v) != null && number(x) != null && number(v) > number(x);
                case "in" -> x.isJsonArray() && x.getAsJsonArray().asList().stream().anyMatch(y -> same(v, y));
                case "contains" -> v != null && (v.isJsonArray() ? v.getAsJsonArray().asList().stream().anyMatch(y -> same(y, x))
                        : v.isJsonPrimitive() && x.isJsonPrimitive() && v.getAsString().contains(x.getAsString()));
                case "exists" -> (v != null) == (x.isJsonPrimitive() && x.getAsJsonPrimitive().isBoolean() && x.getAsBoolean());
                default -> false;
            };
            if (!ok) return false;
        }
        return true;
    }

    private static Double number(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : null;
    }

    private static boolean same(JsonElement a, JsonElement b) {
        if (a == null) return b == null || b.isJsonNull();
        if (number(a) != null && number(b) != null) return number(a).doubleValue() == number(b).doubleValue();
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) return a.getAsString().equals(b.getAsString());
        return a.equals(b);
    }

    /**
     * Fill {@code {path}} with field values. {@code safe}: only short values of letters, digits and {@code _ : . -}
     * (names, ids, numbers), else {@link Unsafe}; otherwise any value as plain text.
     */
    public static String fill(String template, JsonObject fields, boolean safe) throws Unsafe {
        Matcher m = FIELD.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            JsonElement v = path(fields, m.group(1));
            String s = text(v);
            if (safe && !SAFE.matcher(s).matches()) throw new Unsafe(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(s));
        }
        m.appendTail(out);
        return out.toString();
    }

    /**
     * Fill the texts of a JSON template: one that is a single {@code {path}} becomes the field as it is (a number stays
     * one, an object too), a longer one is filled as text. A value never becomes part of the JSON around it.
     */
    public static String fillJson(String template, JsonObject fields) throws RpcException, Unsafe {
        if (template.isBlank()) return "";
        JsonElement read;
        try {
            read = com.google.gson.JsonParser.parseString(template);
        } catch (com.google.gson.JsonParseException e) {
            throw RpcException.badRequest("file: " + CLIENT + "<name> takes a JSON object {players?, code?, data?}");
        }
        return filled(read, fields).toString();
    }

    private static JsonElement filled(JsonElement e, JsonObject fields) throws Unsafe {
        if (e instanceof JsonObject o) {
            JsonObject out = new JsonObject();
            // Code is code: its braces are its own.
            for (var x : o.entrySet()) out.add(x.getKey(), x.getKey().equals("code") ? x.getValue() : filled(x.getValue(), fields));
            return out;
        }
        if (e instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement x : a) out.add(filled(x, fields));
            return out;
        }
        if (!(e instanceof com.google.gson.JsonPrimitive p) || !p.isString()) return e;
        Matcher whole = FIELD.matcher(p.getAsString());
        if (whole.matches()) {
            JsonElement v = path(fields, whole.group(1));
            return v == null ? com.google.gson.JsonNull.INSTANCE : v.deepCopy();
        }
        return new com.google.gson.JsonPrimitive(fill(p.getAsString(), fields, false));
    }

    /**
     * Fill a say text: the template is the creator's (its markup renders, Markup.line), each field value is escaped so a
     * player's words can add no markup ({@code \<} before each {@code <}, {@code \\} for each backslash).
     */
    public static String fillText(String template, JsonObject fields) throws Unsafe {
        Matcher m = FIELD.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            JsonElement v = path(fields, m.group(1));
            String s = text(v);
            m.appendReplacement(out, Matcher.quoteReplacement(s.replace("\\", "\\\\").replace("<", "\\<")));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** A field's value as a command and a person read it: Java writes a decimal from ten million on as 1.2E7, which is no coordinate. Only what can be one is written out: a number's exponent may be anyone's. */
    private static String text(JsonElement v) {
        if (v == null) return "";
        if (!(v instanceof com.google.gson.JsonPrimitive p)) return v.toString();
        String s = p.getAsString();
        if (!p.isNumber() || s.indexOf('E') < 0) return s;
        double d = p.getAsDouble();
        return Math.abs(d) >= 1 && Math.abs(d) < 1e9 ? java.math.BigDecimal.valueOf(d).toPlainString() : s;
    }

    /** Whether {@code template} has a {@code {path}} field that a fire fills in (not JSON or SNBT braces). */
    public static boolean hasFields(String template) {
        return template != null && FIELD.matcher(template).find();
    }

    /** Field names that say who, not where or with what. */
    private static final java.util.Set<String> WHO = java.util.Set.of("name", "uuid", "id", "type", "player", "entity", "from", "p");

    /**
     * Whether a template fills in a field of the event beyond who it is (a place, a dimension, an inventory, health, …).
     * {@code files}: the rule reads files, and what they hold is no event's.
     */
    static boolean observes(String template, boolean files) {
        if (template == null) return false;
        Matcher m = FIELD.matcher(template);
        while (m.find()) {
            String path = m.group(1);
            if (files && ofFile(path)) continue;
            String last = path.substring(path.lastIndexOf('.') + 1);
            if (!WHO.contains(last)) return true;
        }
        return false;
    }

    /** A field value that cannot go into a command or a player name. */
    public static final class Unsafe extends Exception {
        public Unsafe(String field) {
            super("field " + field + " is not a plain name, id or number: not filled into a command");
        }
    }
}
