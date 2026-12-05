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
 * Declarative rules (plan 4.12): conditions on event fields ({@code when}) and actions ({@code then}) instead of
 * Groovy, for holders of {@code almighty.rules}. Event fields are those of {@code Json.fields(event)} (what a rule
 * without a script writes to the feed); a path is dotted ({@code entity.name}, {@code pos.1}).
 * <ul>
 * <li>{@code when}: {@code {"path": value}} (equal), or {@code {"path": {"ne"|"lt"|"gt"|"in"|"contains"|"exists": x}}};
 * all must hold.</li>
 * <li>{@code then}: a list of {@code "cancel"}, {@code "emit"}, {@code {"wake": note}} (E5.3), {@code "script"} (the rule's script, E5.1: one rule lever,
 * {@code rule.add {script}} alone is {@code then: ["script"]}), {@code {"say": text, "to"?: name, "style"?}},
 * {@code {"command": text}}. {@code {path}} in say text is the field's text; in {@code to} and commands only values
 * of letters, digits and {@code _ : . -} are filled in (no command injection through chat text or names).</li>
 * </ul>
 * Pure: no world access, unit-tested.
 */
public final class Declarative {
    private Declarative() {}

    static final int MAX_ACTIONS = 8;
    static final int MAX_CONDITIONS = 16;
    static final int MAX_TEXT = 256;
    private static final Pattern FIELD = Pattern.compile("\\{([A-Za-z0-9_.]{1,64})}");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_:.\\-]{1,64}");
    private static final Set<String> OPS = Set.of("ne", "lt", "gt", "in", "contains", "exists");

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

        /** The mind that made it (gm-sessions WP3: its scope's root is {@code mind:<m>}), or null. */
        public String mind() {
            if (scope == null) return null;
            String root = ua.zentix.almighty.scope.ScopePaths.root(scope);
            return root.startsWith("mind:") ? root.substring(5) : null;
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
            return player == null ? "agent " + agent + " (unasked)" : name + " (through agent " + agent + ")";
        }
    }

    public record Action(String kind, String text, String to, String style) {}

    public record Decl(JsonObject when, List<Action> then) {
        public boolean cancels() {
            return then.stream().anyMatch(a -> a.kind.equals("cancel"));
        }

        /** Whether any say action speaks to everyone for this creator (see {@link #speaksToAll}). */
        public boolean saysToAll(Creator c) {
            return then.stream().anyMatch(a -> a.kind.equals("say") && speaksToAll(a.to, a.style, c));
        }

        public List<Action> actions(String kind) {
            return then.stream().filter(a -> a.kind.equals(kind)).toList();
        }

        public boolean commands() {
            return then.stream().anyMatch(a -> a.kind.equals("command"));
        }

        public boolean emits() {
            return then.stream().anyMatch(a -> a.kind.equals("emit"));
        }

        /**
         * G78: a say or command filled from the event's fields beyond who it is (a name, UUID, id or type: what every
         * player sees in the tab list) hands its creator where a player is or what they hold, as emit does. A say sent
         * to the event's own player (a {@code to} that is a field) tells that player only about themself.
         */
        public boolean fillsFields() {
            return then.stream().anyMatch(a -> a.kind.equals("command") && observes(a.text)
                    || a.kind.equals("say") && observes(a.text) && (a.to == null || !hasFields(a.to)));
        }

        /** Whether the rule's script runs as one of the actions (E5.1). */
        public boolean scripts() {
            return then.stream().anyMatch(a -> a.kind.equals("script"));
        }

        /** Whether a fire needs the event's fields: conditions, or an action that reads them (not a script alone). */
        public boolean needsFields() {
            return !when.isEmpty() || then.stream().anyMatch(a -> !a.kind.equals("script"));
        }
    }

    /**
     * Whether a say speaks to everyone: anything but a chat line to the creator player themself (G133: by who it reaches).
     * Deliberately not {@code MethodNodes.replyToRequester}, which also counts an actionbar line to the requester as a
     * private reply: that reads one call's parameters, this a rule's stored action that speaks at every matching event,
     * and a creator's rule saying to their own actionbar has needed {@code speak.all} since rules were bound to their
     * creator (#58). Folding them would change which rules a member may add.
     */
    public static boolean speaksToAll(String to, String style, Creator c) {
        return to == null || !style.equals("chat") || c.name() == null || !ua.zentix.almighty.policy.Nodes.isSelf(c.player(), c.name(), to);
    }

    /** Whether events of this type have a place in the world (a block's, or an entity's): cancels can be zone-limited. */
    public static boolean placed(Class<?> type) {
        return ua.zentix.almighty.platform.Platform.get().events().placed(type);
    }

    /** Null when neither is given (a rule that writes event fields to the feed, as before). */
    public static Decl parse(JsonElement when, JsonElement then) throws RpcException {
        if (when == null && then == null) return null;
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
        List<Action> actions = new ArrayList<>();
        JsonArray list;
        if (then == null) {
            list = new JsonArray();
            list.add("emit");
        } else if (then.isJsonArray()) {
            list = then.getAsJsonArray();
        } else {
            list = new JsonArray();
            list.add(then);
        }
        if (list.isEmpty() || list.size() > MAX_ACTIONS) throw RpcException.badRequest("then: 1 to " + MAX_ACTIONS + " actions");
        for (JsonElement a : list) {
            if (a.isJsonPrimitive() && Set.of("cancel", "emit", "script").contains(a.getAsString())) {
                actions.add(new Action(a.getAsString(), null, null, null));
                continue;
            }
            if (!a.isJsonObject()) throw RpcException.badRequest("then: \"cancel\", \"emit\", \"script\", {\"say\": text}, {\"command\": text}");
            JsonObject o = a.getAsJsonObject();
            if (o.has("say")) {
                String text = string(o, "say");
                String style = o.has("style") ? string(o, "style").toLowerCase(Locale.ROOT) : "chat";
                if (!Set.of("chat", "title", "subtitle", "actionbar").contains(style)) throw RpcException.badRequest("say style: chat, title, subtitle or actionbar");
                actions.add(new Action("say", text, o.has("to") ? string(o, "to") : null, style));
            } else if (o.has("command")) {
                actions.add(new Action("command", string(o, "command"), null, null));
            } else if (o.has("wake")) {
                // Wake the creator's agent to think (E5.3): a system request keyed by the rule, the creator's rights.
                actions.add(new Action("wake", string(o, "wake"), null, null));
            } else {
                throw RpcException.badRequest("then: \"cancel\", \"emit\", \"script\", {\"say\": text}, {\"command\": text}");
            }
        }
        return new Decl(w, List.copyOf(actions));
    }

    private static String string(JsonObject o, String key) throws RpcException {
        String s = ua.zentix.almighty.platform.JsonFields.string(o, key);
        if (s == null || s.isBlank() || s.length() > MAX_TEXT) throw RpcException.badRequest(key + ": text of 1 to " + MAX_TEXT + " characters");
        return s;
    }

    /**
     * Who and where an event is about, as one compact line for a wake (E5.3): each player or entity field's name and
     * UUID, then the place (its {@code pos} and {@code dimension}, or the event's own); never free text.
     */
    public static String key(JsonObject fields) {
        List<String> who = new ArrayList<>();
        String pos = null, dim = null;
        if (fields != null) {
            for (var e : fields.entrySet()) {
                if (!e.getValue().isJsonObject()) continue;
                JsonObject o = e.getValue().getAsJsonObject();
                if (!o.has("uuid")) continue;
                String name = o.has("name") ? o.get("name").getAsString() : null;
                who.add(e.getKey() + " " + (name != null ? name + " " : "") + o.get("uuid").getAsString());
                if (pos == null && o.has("pos")) pos = o.get("pos").toString();
                if (dim == null && o.has("dimension")) dim = o.get("dimension").getAsString();
            }
            if (fields.has("pos")) pos = fields.get("pos").toString();
            if (fields.has("dimension") && fields.get("dimension").isJsonPrimitive()) dim = fields.get("dimension").getAsString();
            else if (fields.has("level") && fields.get("level").isJsonPrimitive()) dim = fields.get("level").getAsString();
        }
        String line = who.isEmpty() ? "an event" : String.join(", ", who);
        if (pos != null) line += " at " + pos;
        if (dim != null) line += " in " + dim;
        return ua.zentix.almighty.platform.PlainText.clip(line, 200);
    }

    /** The field at a dotted path (array elements by index); null if absent. */
    static JsonElement path(JsonObject fields, String path) {
        JsonElement at = fields;
        for (String part : path.split("\\.")) {
            if (at == null) return null;
            if (at.isJsonObject()) at = at.getAsJsonObject().get(part);
            else if (at.isJsonArray() && part.matches("\\d{1,3}") && Integer.parseInt(part) < at.getAsJsonArray().size()) {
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
            String s = v == null ? "" : v.isJsonPrimitive() ? v.getAsString() : v.toString();
            if (safe && !SAFE.matcher(s).matches()) throw new Unsafe(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(s));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Whether {@code template} has a {@code {path}} field that a fire fills in (not JSON or SNBT braces). */
    public static boolean hasFields(String template) {
        return FIELD.matcher(template).find();
    }

    /** Field names that say who, not where or with what (G78). */
    private static final java.util.Set<String> WHO = java.util.Set.of("name", "uuid", "id", "type", "player", "entity");

    /** Whether a template fills in a field beyond who it is (a place, a dimension, an inventory, health, …). */
    static boolean observes(String template) {
        if (template == null) return false;
        Matcher m = FIELD.matcher(template);
        while (m.find()) {
            String path = m.group(1);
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
