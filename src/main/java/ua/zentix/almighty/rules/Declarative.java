package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.flow.Flow;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.query.Fields;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Declarative rules: conditions on an event's fields ({@code when}) and a program of actions
 * ({@code then}). A loader event's fields are those of {@code Json.fields(event)}; a stream event's are the event itself
 * (with the bindings of its {@code on} pattern); a path is dotted ({@code entity.name}, {@code pos.1}).
 * <ul>
 * <li>{@code when}: a {@link Condition} on those fields.</li>
 * <li>{@code then}: a {@link Flow} ({@code if}, {@code repeat}, {@code wait}) of {@code {"call": {"tool": t, "args": {...}}, "as"?: name}} (any
 * tool, as the rule's creator; {@code as} keeps its answer as a field), {@code "cancel"} and
 * {@code {"alter": {"property": value | {"remove": condition}}}} (a loader event only), {@code {"command": text}}, {@code {"script": groovy}},
 * {@code {"say": [deliveries as in say]}}, {@code {"deliver": "mind/<m>", "note"?: text}},
 * {@code {"file": {"path": p, "text"|"append": text | "edit": {field: value}}}}. {@code {path}} in shown text (say text, a note, a file's
 * text) is the field's text; in addresses ({@code to}, a mind, a file's path) and commands only values of letters,
 * digits and {@code _ : . -} are filled in (no command injection through chat text or names).</li>
 * </ul>
 * Pure: no world access, unit-tested.
 */
public final class Declarative {
    private Declarative() {}

    static final int MAX_FILES = 8;
    /** Levels of a file's JSON a rule sees, as many as any value a call is given ({@code Json#exact}). */
    static final int MAX_DEPTH = 64;
    static final int MAX_TEXT = 256;
    /** A note, a file's text and a say's text may be longer than a command. */
    static final int MAX_NOTE = 4000;
    /** What acts on the event itself, and only while it happens. */
    static final Set<String> WITHIN = Set.of("cancel", "alter");
    /** Properties of an event one step changes. */
    static final int MAX_ALTERED = 16;
    /** No names for an answer: the rule's files, and what says whom an event is about and whose words it holds ({@code stream/Words}). */
    private static final Set<String> OWN = Set.of("files", ua.zentix.almighty.stream.Words.UNTRUSTED, "player", "uuid", "stream", "source", "type");
    /** A call's arguments as text. */
    static final int MAX_ARGS = 16_000;
    /** The paths of programs on clients ({@code clients/Clients}). */
    public static final String CLIENT = "client/";
    private static final Pattern FIELD = Pattern.compile("\\{([A-Za-z0-9_.]{1,64})}");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_:.\\-]{1,64}");
    private static final String THEN = "then: {\"call\": {\"tool\": name, \"args\": {...}}, \"as\": name}, \"cancel\", {\"command\": text}, {\"script\": groovy}, {\"say\": [deliveries]},"
            + " {\"alter\": {\"property\": value or {\"remove\": when}}}, {\"deliver\": \"mind/<name>\", \"note\": text}, {\"file\": {\"path\": p, \"text\" or \"append\": text, or \"edit\": {field: value}}}, {\"if\": when, \"then\": [...], \"else\": [...]},"
            + " {\"repeat\": [...], \"until\": when, \"times\": n}, {\"wait\": ticks, \"until\": when}";

    /**
     * Who a rule acts for: an agent unasked ({@code player} null), a player's request, or the owner ({@code agent} null);
     * and the scope it joined ({@code scope/Scopes}; null: none, the console's), which a stop or pause of that scope
     * reaches. The scope never changes who the rule acts for. {@code via}: the other agents the request came through, each of which bounds it.
     */
    public record Creator(String agent, UUID player, String name, String scope, java.util.Set<String> via) {
        public static final Creator OWNER = new Creator(null, null, null, null);

        public Creator {
            via = via == null ? java.util.Set.of() : java.util.Set.copyOf(via);
        }

        public Creator(String agent, UUID player, String name, String scope) {
            this(agent, player, name, scope, java.util.Set.of());
        }

        public Creator(String agent, UUID player, String name) {
            this(agent, player, name, null);
        }

        public Creator in(String scope) {
            return new Creator(agent, player, name, scope, via);
        }

        /** The same, bounded by {@code agents} too. */
        public Creator through(java.util.Set<String> agents) {
            java.util.Set<String> all = new java.util.HashSet<>(via);
            all.addAll(agents);
            return new Creator(agent, player, name, scope, all);
        }

        /** Whose rights it has ({@code Gate.rights}); only for one with an agent: the owner's ({@code agent} null) is asked nothing. */
        public ua.zentix.almighty.policy.Doer doer() {
            return new ua.zentix.almighty.policy.Doer(agent, player, mind(), via);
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
            if (!via.isEmpty()) {
                JsonArray agents = new JsonArray();
                via.stream().sorted().forEach(agents::add);
                o.add("via", agents);
            }
            return o;
        }

        public static Creator from(JsonElement e) {
            if (e == null || !e.isJsonObject()) return OWNER;
            JsonObject o = e.getAsJsonObject();
            return new Creator(o.has("agent") ? o.get("agent").getAsString() : null,
                    o.has("player") ? UUID.fromString(o.get("player").getAsString()) : null,
                    o.has("name") ? o.get("name").getAsString() : null,
                    o.has("scope") ? o.get("scope").getAsString() : null,
                    java.util.Set.copyOf(ua.zentix.almighty.platform.JsonFields.strings(o.get("via"))));
        }

        public String describe() {
            if (agent == null) return "the owner";
            String who = player == null ? "agent " + agent + " (unasked)" : name + " (through agent " + agent + ")";
            if (mind() != null) who = who.replace("agent " + agent, "mind " + mind());
            return via.isEmpty() ? who : who + ", within what agent " + String.join(", ", via.stream().sorted().toList()) + " may";
        }
    }

    /**
     * One action. {@code text}: a command, a script's code, a note, a file's text; {@code target}: a deliver's
     * {@code mind/<m>}, a file's path; {@code mode}: a file's {@code text}, {@code append} or {@code edit} (then {@code args} are its fields); {@code deliveries}: a say's
     * list as given; {@code args}: a call's arguments (its {@code target}: the tool); {@code script}: the compiled script (set by {@code Rules} on the bridge thread).
     */
    public record Action(String kind, String text, String target, String mode, JsonArray deliveries, JsonObject args, ua.zentix.almighty.script.Scripts.Compiled script) {
        Action(String kind, String text) {
            this(kind, text, null, null, null, null, null);
        }

        public Action compiled(ua.zentix.almighty.script.Scripts.Compiled s) {
            return new Action(kind, text, target, mode, deliveries, args, s);
        }
    }

    /**
     * {@code files}: what a fire reads, the name it goes by ({@code {files.<name>}}) and its path. Told once, for every fire:
     * {@code whenEvent}, {@code whenFiles} and {@code whenBoth}, the conditions on the event, on what its files hold, and on
     * the two together ({@code any} of a field and a file); {@code actions}, those of its program in the order they are written;
     * {@code late}, those of them that come after a wait or a call, when the event is over; {@code kinds}, their kinds; {@code kept}, the names
     * answers are kept under; {@code asked}, the event's properties its conditions name.
     */
    public record Decl(Condition when, Flow<Action> then, java.util.Map<String, String> files, Condition whenEvent, Condition whenFiles, Condition whenBoth,
                       List<Action> actions, Set<Action> late, Set<String> kinds, Set<String> kept, Set<String> asked) {
        Decl(Condition when, Flow<Action> then, java.util.Map<String, String> files) {
            // Without files of its own a rule's files.<name> is a field of the event as any other, and mostly absent.
            this(when, then, files, files.isEmpty() ? when : when.part(p -> p.stream().noneMatch(Declarative::ofFile)),
                    files.isEmpty() ? Condition.ALWAYS : when.part(p -> p.stream().allMatch(Declarative::ofFile)),
                    files.isEmpty() ? Condition.ALWAYS : when.part(p -> p.stream().anyMatch(Declarative::ofFile) && !p.stream().allMatch(Declarative::ofFile)),
                    then.leaves(), Declarative.late(then), then.leaves().stream().map(Action::kind).collect(java.util.stream.Collectors.toUnmodifiableSet()), then.kept(),
                    when.paths().stream().filter(p -> files.isEmpty() || !ofFile(p)).map(p -> p.split("\\.", 2)[0]).collect(java.util.stream.Collectors.toUnmodifiableSet()));
        }

        Decl with(Flow<Action> actions) {
            return new Decl(when, actions, files);
        }

        /** Whether its conditions ask for this property of an event ({@code untrusted} is told of all of them). */
        boolean asks(String property) {
            return asked.contains(property) || asked.contains(ua.zentix.almighty.stream.Words.UNTRUSTED);
        }

        /** Whether it stops or changes what it is about, within the event. */
        public boolean cancels() {
            return kinds.stream().anyMatch(WITHIN::contains);
        }

        /** Whether it does nothing but that: a guard, which stays on ({@code Rule#overBudget}). */
        public boolean guards() {
            return WITHIN.containsAll(kinds);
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

        /** Whether it gives an event's property a value, more than taking elements out of its lists. */
        public boolean sets() {
            return actions("alter").stream().flatMap(a -> a.args.entrySet().stream()).anyMatch(e -> !ua.zentix.almighty.script.Alter.removes(e.getValue()));
        }

        /** Whether what it gives an event is filled from the event's fields. */
        private boolean alters() {
            return actions("alter").stream().anyMatch(a -> hasFields(a.args.toString()));
        }

        public List<Action> actions(String kind) {
            return actions.stream().filter(a -> a.kind.equals(kind)).toList();
        }

        public boolean commands() {
            return kinds.contains("command") || asks();
        }

        /** Whether an {@code if} of it asks the world ({@link Asks}). */
        public boolean asks() {
            return !then.questions().isEmpty();
        }

        /**
         * An action that hands its creator where a player is or what they hold: a say, a file's text or a command
         * filled from fields beyond who it is (a name, UUID, id or type: what every player sees in the tab list), or a
         * deliver (it hands the mind the whole event). A say sent to the event's own player (a {@code to} that is a
         * field) tells that player only about themself.
         */
        public boolean fillsFields() {
            for (Action a : actions) {
                boolean fills = switch (a.kind) {
                    case "deliver" -> true;
                    case "command", "file" -> observes(a.text) || observes(a.target) || a.args != null && observes(a.args.toString());
                    // An answer it keeps was its creator's to ask for; the event's own fields are what the right is about.
                    case "call" -> observes(a.args.toString());
                    case "say" -> a.deliveries.asList().stream().map(JsonElement::getAsJsonObject).anyMatch(d ->
                            observes(ua.zentix.almighty.platform.JsonFields.string(d, "text")) && !hasFields(d.get("to").getAsString()));
                    default -> false;
                };
                if (fills) return true;
            }
            return false;
        }

        private boolean observes(String template) {
            return Declarative.observes(template, path -> !files.isEmpty() && ofFile(path) || kept.contains(path.split("\\.", 2)[0]));
        }

        /** Whether a script runs as one of the actions. */
        public boolean scripts() {
            return kinds.contains("script");
        }

        /** Whether the rule is the owner's code alone, which reads the event itself. */
        boolean codeAlone() {
            return when.isEmpty() && files.isEmpty() && kinds.equals(Set.of("script")) && !fills();
        }

        /** Whether it may go on after its event: a step takes time. */
        boolean goesOn() {
            return !late.isEmpty() || kinds.contains("call");
        }

        /** Whether something a fire does is filled from the event's fields: a file's path, a condition among its steps, what comes after the event, or any action but a cancel and a script. */
        boolean fills() {
            return !files.isEmpty() || !Set.of("cancel", "alter", "script").containsAll(kinds) || alters() || !late.isEmpty() || !then.conditions().isEmpty() || asks();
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
        return named(text).anyMatch(path -> path.equals(FILES) || ofFile(path));
    }

    /** The fields {@code template} fills in. */
    static java.util.stream.Stream<String> named(String template) {
        return template == null ? java.util.stream.Stream.empty() : FIELD.matcher(template).results().map(m -> m.group(1));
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
                if (ua.zentix.almighty.documents.FileTree.table(clean) || ua.zentix.almighty.documents.FileTree.live(clean)) {
                    throw RpcException.badRequest("files: " + clean + ": a rule reads the game masters' files, not the owner's tables, the catalog or the logs");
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
        Condition w = Condition.parse(when, "when");
        if (then == null) throw RpcException.badRequest("then: the steps of what the rule does, such as [{\"say\": [...]}] or [{\"script\": code}]");
        Asks.plain(when, "when");
        Flow<Action> actions = Flow.parse(then, "then", new Flow.Leaves<>() {
            @Override
            public Action parse(JsonElement step, String at) throws RpcException {
                return action(step);
            }

            @Override
            public Action question(JsonElement condition, String at) throws RpcException {
                String text = Asks.text(condition, at);
                return text == null ? null : new Action(Asks.KIND, text);
            }
        });
        check(actions);
        java.util.Map<String, String> files = files(read);
        if (!files.isEmpty()) {
            for (Action a : actions.leaves()) {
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
        return new Decl(w, actions, java.util.Collections.unmodifiableMap(files));
    }

    /** What the steps of a rule must keep to beyond a program's own form. */
    private static void check(Flow<Action> then) throws RpcException {
        for (Action a : late(then)) {
            if (a.kind.equals(Asks.KIND)) {
                throw RpcException.badRequest("then: an if on a command is asked while the event happens: put it before the first wait, call or repeat; after them, a call and an if on its answer say it");
            }
            if (WITHIN.contains(a.kind)) {
                throw RpcException.badRequest("then: " + a.kind + " is decided while the event happens: put it before the first wait, call or repeat (an if around it is fine)");
            }
        }
        List<Flow.Do<Action>> kept = new ArrayList<>();
        then.each(s -> {
            if (s instanceof Flow.Do<Action> d && d.as() != null) kept.add(d);
        });
        for (Flow.Do<Action> d : kept) {
            if (!d.leaf().kind.equals("call")) throw RpcException.badRequest("then: as keeps the answer of a call, not of " + d.leaf().kind);
            if (OWN.contains(d.as())) throw RpcException.badRequest("then: as: " + d.as() + " is a name of the event's or the rule's own; choose another");
        }
    }

    /** The actions that come after the event is over: behind a wait or a call, or in a loop, whose rounds take ticks. By identity. */
    private static Set<Action> late(Flow<Action> then) {
        Set<Action> out = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        late(then.steps(), false, out);
        return java.util.Collections.unmodifiableSet(out);
    }

    /** Whether what follows {@code steps} is late, {@code late} being whether they are. */
    private static boolean late(List<Flow.Step<Action>> steps, boolean late, Set<Action> out) {
        for (Flow.Step<Action> s : steps) {
            switch (s) {
                case Flow.Do<Action> d -> {
                    if (late) out.add(d.leaf());
                    late |= d.leaf().kind.equals("call");
                }
                case Flow.If<Action> i -> {
                    if (late && i.question() != null) out.add(i.question());
                    late = late(i.then(), late, out) | late(i.otherwise(), late, out);
                }
                case Flow.Repeat<Action> r -> late = late(r.steps(), true, out);
                case Flow.Wait<Action> w -> late = true;
            }
        }
        return late;
    }

    /** {@code {"call": {"tool": name, "args": {...}}}}: one whose arguments hold no field is routed now, so a wrong one is said as it is given. */
    private static Action call(JsonObject o) throws RpcException {
        only(o, "call");
        if (!(o.get("call") instanceof JsonObject c)) throw RpcException.badRequest("then: {\"call\": {\"tool\": name, \"args\": {...}}}");
        only(c, "tool", "args");
        String tool = string(c, "tool", 64);
        JsonObject args = c.get("args") instanceof JsonObject a ? a : new JsonObject();
        if (c.has("args") && !c.get("args").isJsonObject()) throw RpcException.badRequest("call.args: an object, the arguments you would give " + tool);
        for (String k : new String[] {"for", "scope"}) if (args.has(k)) throw RpcException.badRequest("call.args: no " + k + ": a rule acts for whom it was made for, in the scope it was made in");
        if (!ua.zentix.almighty.mcp.Tools.names().contains(tool)) throw RpcException.badRequest("call: " + ua.zentix.almighty.mcp.Tools.noTool(tool));
        if (args.toString().length() > MAX_ARGS) throw RpcException.badRequest("call.args: at most " + MAX_ARGS + " characters; keep long texts in a file");
        if (!hasFields(args.toString())) RuleCalls.route(tool, args);
        return new Action("call", null, tool, null, null, args.deepCopy(), null);
    }

    /** {@code {"alter": {"property": value, "list": {"remove": condition}}}}. */
    private static Action alter(JsonObject o) throws RpcException {
        only(o, "alter");
        if (!(o.get("alter") instanceof JsonObject c) || c.isEmpty() || c.size() > MAX_ALTERED) {
            throw RpcException.badRequest("then: {\"alter\": {\"property\": value, or for a list {\"remove\": a condition on its elements}}}");
        }
        for (var e : c.entrySet()) {
            if (!e.getKey().matches("[A-Za-z0-9_]{1,64}")) throw RpcException.badRequest("alter: " + e.getKey() + " is no property of an event");
            if (ua.zentix.almighty.script.Alter.removes(e.getValue())) {
                if (Condition.parse(e.getValue().getAsJsonObject().get("remove"), "alter." + e.getKey() + ".remove").isEmpty()) {
                    throw RpcException.badRequest("alter." + e.getKey() + ".remove: a condition on an element, such as {\"1\": {\"gte\": 60}} of a list of places");
                }
            } else if (e.getValue().isJsonObject() || e.getValue().isJsonNull()) {
                throw RpcException.badRequest("alter." + e.getKey() + ": a value, or {\"remove\": a condition on the list's elements}");
            }
        }
        return new Action("alter", null, null, null, null, c.deepCopy(), null);
    }

    /** What an alter does, its values filled from {@code fields}; a condition on elements is of the elements' own fields. */
    static List<ua.zentix.almighty.script.Alter.Change> changes(Action a, JsonObject fields) throws RpcException, Unsafe {
        List<ua.zentix.almighty.script.Alter.Change> out = new ArrayList<>();
        for (var e : a.args.entrySet()) {
            boolean removes = ua.zentix.almighty.script.Alter.removes(e.getValue());
            JsonElement v = fillArgs(e.getValue(), fields);
            out.add(new ua.zentix.almighty.script.Alter.Change(e.getKey(), removes ? null : v,
                    removes ? Condition.parse(v.getAsJsonObject().get("remove"), "alter." + e.getKey() + ".remove") : null));
        }
        return out;
    }

    private static Action action(JsonElement a) throws RpcException {
        if (a.isJsonPrimitive() && a.getAsString().equals("cancel")) return new Action("cancel", null);
        if (!a.isJsonObject() || a.getAsJsonObject().size() < 1) throw RpcException.badRequest(THEN);
        JsonObject o = a.getAsJsonObject();
        if (o.has("call")) return call(o);
        if (o.has("alter")) return alter(o);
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
            return new Action("say", null, null, null, d.deepCopy(), null, null);
        }
        if (o.has("deliver")) {
            only(o, "deliver", "note");
            String to = string(o, "deliver", MAX_TEXT);
            if (!to.startsWith("mind/") || to.length() < 6) throw RpcException.badRequest("deliver: \"mind/<name>\" (the mind that gets the event)");
            return new Action("deliver", o.has("note") ? string(o, "note", MAX_NOTE) : null, to, null, null, null, null);
        }
        if (o.has("file")) {
            only(o, "file");
            if (!(o.get("file") instanceof JsonObject f)) throw RpcException.badRequest("then: {\"file\": {\"path\": p, \"text\" or \"append\": text, or \"edit\": {field: value}}}");
            if (f.has("set")) throw RpcException.badRequest("file: text is the whole text (and what a client program takes); edit changes fields, {\"teams.red\": 5}");
            only(f, "path", "text", "append", "edit");
            if ((f.has("text") ? 1 : 0) + (f.has("append") ? 1 : 0) + (f.has("edit") ? 1 : 0) != 1) throw RpcException.badRequest("file: exactly one of text, append or edit");
            String mode = f.has("text") ? "text" : f.has("append") ? "append" : "edit";
            if (mode.equals("edit")) {
                String path = string(f, "path", MAX_TEXT);
                if (path.startsWith(CLIENT)) throw RpcException.badRequest("file: " + CLIENT + "<name> takes text: {\"data\": {...}}, which changes only the fields given");
                if (grants(path)) throw new RpcException(403, "policy", "A rule never writes people's consent (" + ua.zentix.almighty.policy.Grants.DIR + "): only their own click does");
                if (!(f.get("edit") instanceof JsonObject e) || e.isEmpty()) throw RpcException.badRequest("file.edit: {\"<field>\": value}, a dotted path such as teams.red.score, - at its end adds to a list, null takes a field away");
                if (e.toString().length() > MAX_NOTE) throw RpcException.badRequest("file.edit: at most " + MAX_NOTE + " characters");
                return new Action("file", null, path, mode, null, e.deepCopy(), null);
            }
            // A program on clients is JSON: as an object or as its text.
            String text = f.get(mode) instanceof JsonObject o2 && ua.zentix.almighty.platform.JsonFields.string(f, "path", "").startsWith(CLIENT)
                    ? o2.toString() : ua.zentix.almighty.platform.JsonFields.string(f, mode);
            if (text == null || text.length() > MAX_NOTE) throw RpcException.badRequest("file." + mode + ": text of at most " + MAX_NOTE + " characters");
            String path = string(f, "path", MAX_TEXT);
            if (grants(path)) throw new RpcException(403, "policy", "A rule never writes people's consent (" + ua.zentix.almighty.policy.Grants.DIR + "): only their own click does");
            return new Action("file", text, path, mode, null, null, null);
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

    /** {@code template} with {@code value} for every field. */
    static String filledWith(String template, String value) {
        return FIELD.matcher(template).replaceAll(Matcher.quoteReplacement(value));
    }

    /**
     * Fill {@code {path}} with field values. {@code safe}: only short values of letters, digits and {@code _ : . -}
     * (names, ids, numbers), else {@link Unsafe}; otherwise any value as plain text.
     */
    public static String fill(String template, JsonObject fields, boolean safe) throws Unsafe {
        return fill(template, fields, safe, s -> s);
    }

    private static String fill(String template, JsonObject fields, boolean safe, java.util.function.UnaryOperator<String> written) throws Unsafe {
        Matcher m = FIELD.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String s = text(Fields.at(fields, m.group(1)));
            if (safe && !SAFE.matcher(s).matches()) throw new Unsafe(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(written.apply(s)));
        }
        return m.appendTail(out).toString();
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

    /** An edit's fields: each name filled with plain names and numbers only, a value that is a single {@code {path}} is the field as it is. */
    static JsonObject fillEdit(JsonObject edit, JsonObject fields) throws Unsafe {
        JsonObject out = new JsonObject();
        for (var e : edit.entrySet()) out.add(fill(e.getKey(), fields, true), editValue(e.getValue(), fields));
        return out;
    }

    /** A field that is not there is an error, not a null: that takes the file's field away. */
    private static JsonElement editValue(JsonElement e, JsonObject fields) throws Unsafe {
        if (e instanceof JsonObject o) {
            JsonObject out = new JsonObject();
            for (var x : o.entrySet()) out.add(x.getKey(), editValue(x.getValue(), fields));
            return out;
        }
        if (e instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement x : a) out.add(editValue(x, fields));
            return out;
        }
        if (!(e instanceof com.google.gson.JsonPrimitive p) || !p.isString()) return e;
        Matcher whole = FIELD.matcher(p.getAsString());
        if (!whole.matches()) return new com.google.gson.JsonPrimitive(fill(p.getAsString(), fields, false));
        JsonElement v = Fields.at(fields, whole.group(1));
        if (v == null) throw new Unsafe(whole.group(1));
        return v.deepCopy();
    }

    /** The code of every script among the steps {@code then}, those inside others too. */
    public static List<String> scripts(JsonElement then) {
        List<String> out = new ArrayList<>();
        scripts(then, out);
        return out;
    }

    private static void scripts(JsonElement e, List<String> out) {
        if (e instanceof JsonArray a) for (JsonElement x : a) scripts(x, out);
        if (!(e instanceof JsonObject o)) return;
        if (o.get("script") instanceof com.google.gson.JsonPrimitive code) out.add(code.getAsString());
        for (String inside : List.of("then", "else", "repeat")) scripts(o.get(inside), out);
    }

    /** {@code params} of a rule written before today's form: a {@code script} beside {@code then} is its last step, and a file step's {@code set} its {@code text}. */
    static JsonObject today(JsonObject params) {
        JsonObject out = params.deepCopy();
        if (out.has("script") && !out.get("script").isJsonNull()) {
            JsonArray list = new JsonArray();
            if (out.get("then") instanceof JsonArray a) list.addAll(a);
            else if (out.has("then") && !out.get("then").isJsonNull()) list.add(out.get("then"));
            JsonObject s = new JsonObject();
            s.add("script", out.get("script"));
            list.add(s);
            out.add("then", list);
        }
        out.remove("script");
        texts(out.get("then"));
        return out;
    }

    private static void texts(JsonElement e) {
        if (e instanceof JsonArray a) for (JsonElement x : a) texts(x);
        if (!(e instanceof JsonObject o)) return;
        if (o.get("file") instanceof JsonObject f && f.has("set") && !f.has("text")) f.add("text", f.remove("set"));
        for (String inside : List.of("then", "else", "repeat")) texts(o.get(inside));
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
            JsonElement v = Fields.at(fields, whole.group(1));
            return v == null ? com.google.gson.JsonNull.INSTANCE : v.deepCopy();
        }
        return new com.google.gson.JsonPrimitive(fill(p.getAsString(), fields, false));
    }

    /**
     * Fill a call's arguments: a text that is a single {@code {path}} becomes the field as it is (a number, a list), any other is filled
     * as text. No argument ever takes more than plain names, ids and numbers from a field, those within a list or an object too: a
     * tool may read any of its texts as a command, an address or a path. {@code code} is code: its braces are its own.
     */
    static JsonObject fillArgs(JsonObject args, JsonObject fields) throws Unsafe {
        return fillArgs((JsonElement) args, fields).getAsJsonObject();
    }

    private static JsonElement fillArgs(JsonElement e, JsonObject fields) throws Unsafe {
        if (e instanceof JsonObject o) {
            JsonObject out = new JsonObject();
            for (var x : o.entrySet()) out.add(x.getKey(), x.getKey().equals("code") ? x.getValue() : fillArgs(x.getValue(), fields));
            return out;
        }
        if (e instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement x : a) out.add(fillArgs(x, fields));
            return out;
        }
        if (!(e instanceof com.google.gson.JsonPrimitive p) || !p.isString()) return e;
        Matcher whole = FIELD.matcher(p.getAsString());
        if (!whole.matches()) return new com.google.gson.JsonPrimitive(fill(p.getAsString(), fields, true));
        JsonElement v = Fields.at(fields, whole.group(1));
        if (v == null || !plain(v)) throw new Unsafe(whole.group(1));
        return v.deepCopy();
    }

    /** Whether every text in {@code v}, the names of its fields too, is a plain name, id or number. */
    private static boolean plain(JsonElement v) {
        if (v instanceof JsonObject o) return o.entrySet().stream().allMatch(x -> SAFE.matcher(x.getKey()).matches() && plain(x.getValue()));
        if (v instanceof JsonArray a) return a.asList().stream().allMatch(Declarative::plain);
        return v.isJsonNull() || !v.getAsJsonPrimitive().isString() || SAFE.matcher(v.getAsString()).matches();
    }

    /**
     * Fill a say text: the template is the creator's (its markup renders, Markup.line), each field value is escaped so a
     * player's words can add no markup ({@code \<} before each {@code <}, {@code \\} for each backslash).
     */
    public static String fillText(String template, JsonObject fields) throws Unsafe {
        return fill(template, fields, false, s -> s.replace("\\", "\\\\").replace("<", "\\<"));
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
        return named(template).findAny().isPresent();
    }

    /** Field names that say who, not where or with what. */
    private static final java.util.Set<String> WHO = java.util.Set.of("name", "uuid", "id", "type", "player", "entity", "from", "p");

    /**
     * Whether a template fills in a field of the event beyond who it is (a place, a dimension, an inventory, health, …).
     * {@code own}: which paths are the rule's own (what its files hold, an answer it kept), no event's.
     */
    static boolean observes(String template, java.util.function.Predicate<String> own) {
        return named(template).anyMatch(path -> !own.test(path) && !WHO.contains(path.substring(path.lastIndexOf('.') + 1)));
    }

    /** A field value that cannot go into a command or a player name. */
    public static final class Unsafe extends Exception {
        public Unsafe(String field) {
            super("field " + field + " is not a plain name, id or number: not filled into a command");
        }
    }
}
