package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a rule does with an event's fields: asks them its conditions ({@link #matches}) and fills its texts from them
 * ({@link #fill}). A field is named by its dotted path. Pure.
 */
public final class Fields {
    private static final Pattern FIELD = Pattern.compile("\\{([A-Za-z0-9_.]{1,64})}");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_:.\\-]{1,64}");
    private static final Pattern INDEX = Pattern.compile("\\d{1,3}");

    private Fields() {}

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

    /** The fields {@code template} fills in. */
    static java.util.stream.Stream<String> named(String template) {
        return template == null ? java.util.stream.Stream.empty() : FIELD.matcher(template).results().map(m -> m.group(1));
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
            String s = text(path(fields, m.group(1)));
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
            throw RpcException.badRequest("file: " + Declarative.CLIENT + "<name> takes a JSON object {players?, code?, data?}");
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
     * {@code files}: the rule reads files, and what they hold is no event's.
     */
    static boolean observes(String template, boolean files) {
        return named(template).anyMatch(path -> !(files && Declarative.ofFile(path)) && !WHO.contains(path.substring(path.lastIndexOf('.') + 1)));
    }

    /** A field value that cannot go into a command or a player name. */
    public static final class Unsafe extends Exception {
        public Unsafe(String field) {
            super("field " + field + " is not a plain name, id or number: not filled into a command");
        }
    }
}
