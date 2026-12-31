package ua.zentix.almighty.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Call parameters: validated reads; errors use {@link RpcException#badRequest} with the parameter name. A missing or unknown one is
 * refused in the same words everywhere ({@link #missing(String, Collection, Collection, Collection)}, {@link #unknown}): what was given and what is taken.
 */
public final class Args {
    /** What every call may carry, whatever the method: whom it serves, its words about itself, its place in the ownership tree. */
    public static final Set<String> EVERY = Set.of("for", "summary", "scope");

    private final JsonObject json;
    private final Caller caller;
    /** The method and the parameters it takes; null where nobody declared them (an object inside a call). */
    private final String method;
    private final Collection<String> takes;
    /** The parameters asked for so far ({@link #nothingElse}). */
    private final java.util.Set<String> asked = new java.util.HashSet<>();

    public Args(JsonObject json) {
        this(json, Caller.INTERNAL);
    }

    public Args(JsonObject json, Caller caller) {
        this(json, caller, null, null);
    }

    /** The parameters of a call to {@code method}, which takes {@code takes}. */
    public Args(JsonObject json, Caller caller, String method, Collection<String> takes) {
        this.json = json == null ? new JsonObject() : json;
        this.caller = caller == null ? Caller.INTERNAL : caller;
        this.method = method;
        this.takes = takes;
    }

    /**
     * Refuses a parameter {@code method} does not take: it would do nothing, and the caller would not know. The server's own notes in a
     * call (a name that starts with {@code _} or a control character) are no one's parameters.
     */
    public static void check(String method, JsonObject given, Collection<String> takes) throws RpcException {
        List<String> extra = given.keySet().stream().filter(k -> !takes.contains(k) && !EVERY.contains(k) && !own(k) && !given.get(k).isJsonNull()).sorted().toList();
        if (!extra.isEmpty()) throw RpcException.badRequest(unknown(method, extra, takes));
    }

    private static boolean own(String key) {
        return !key.isEmpty() && (key.charAt(0) == '_' || key.charAt(0) < ' ');
    }

    /** The words for parameters {@code what} does not take. */
    public static String unknown(String what, Collection<String> extra, Collection<String> takes) {
        return what + ": does not take " + String.join(", ", extra) + "; it takes " + (takes.isEmpty() ? "nothing" : String.join(", ", takes));
    }

    /** The words for parameters {@code what} needs; {@code takes}: null where unknown. */
    public static String missing(String what, Collection<String> missing, Collection<String> given, Collection<String> takes) {
        List<String> got = given.stream().filter(k -> !EVERY.contains(k) && !own(k)).toList();
        return (what == null ? "" : what + ": ") + "missing parameter " + String.join(", ", missing) + "; given: " + (got.isEmpty() ? "nothing" : String.join(", ", got))
                + (takes == null ? "" : "; it takes " + String.join(", ", takes));
    }

    private RpcException missing(String name) {
        return RpcException.badRequest(missing(method, List.of(name), json.keySet(), takes));
    }

    /** Who made the call (set by the transport, never by parameters). */
    public Caller caller() {
        return caller;
    }

    /**
     * Refuses a parameter given that no read above asked for: called once an object inside a call (an op, a step, a
     * delivery) is read whole, so what it does not take is the sender's error and never silently left out.
     * {@code where}: what stands before the refusal; {@code hint}: what to do about it, or empty.
     */
    public void nothingElse(String where, String hint) throws RpcException {
        List<String> extra = json.keySet().stream().filter(k -> !asked.contains(k) && !json.get(k).isJsonNull()).sorted().toList();
        if (!extra.isEmpty()) throw RpcException.badRequest(where + "does not take " + String.join(", ", extra) + (hint.isEmpty() ? "" : ": " + hint));
    }

    public boolean has(String name) {
        asked.add(name);
        JsonElement e = json.get(name);
        return e != null && !e.isJsonNull();
    }

    public String string(String name) throws RpcException {
        if (!has(name)) throw missing(name);
        return primitive(name, "a string").getAsString();
    }

    public String string(String name, String fallback) throws RpcException {
        return has(name) ? string(name) : fallback;
    }

    public int integer(String name, int min, int max) throws RpcException {
        if (!has(name)) throw missing(name);
        return range(name, numeric(name), min, max);
    }

    public int integer(String name, int fallback, int min, int max) throws RpcException {
        return has(name) ? integer(name, min, max) : fallback;
    }

    public long longValue(String name, long fallback, long min, long max) throws RpcException {
        if (!has(name)) return fallback;
        JsonPrimitive p = numeric(name);
        double d = p.getAsDouble();
        if (d != Math.rint(d)) throw RpcException.badRequest(name + ": expected an integer");
        long v = p.getAsLong();
        if (v < min || v > max) throw RpcException.badRequest(name + ": must be from " + min + " to " + max);
        return v;
    }

    public double number(String name, double fallback, double min, double max) throws RpcException {
        if (!has(name)) return fallback;
        double v = numeric(name).getAsDouble();
        if (!(v >= min && v <= max)) throw RpcException.badRequest(name + ": must be from " + min + " to " + max);
        return v;
    }

    public boolean bool(String name, boolean fallback) throws RpcException {
        if (!has(name)) return fallback;
        JsonPrimitive p = primitive(name, "true or false");
        if (!p.isBoolean()) throw RpcException.badRequest(name + ": expected true or false");
        return p.getAsBoolean();
    }

    /** Array of {@code count} integers ({@code [x, y, z]}, {@code [x, z]}). */
    public int[] ints(String name, int count) throws RpcException {
        if (!has(name)) throw missing(name);
        return ints(name, json.get(name), count);
    }

    public static int[] ints(String name, JsonElement e, int count) throws RpcException {
        if (!e.isJsonArray() || e.getAsJsonArray().size() != count) {
            throw RpcException.badRequest(name + ": expected an array of " + count + " integers");
        }
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            JsonElement v = e.getAsJsonArray().get(i);
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) {
                throw RpcException.badRequest(name + ": expected an array of " + count + " integers");
            }
            double d = v.getAsDouble();
            if (d != Math.rint(d) || Math.abs(d) > 1e9) throw RpcException.badRequest(name + ": coordinates must be integers");
            out[i] = (int) d;
        }
        return out;
    }

    public JsonArray array(String name) throws RpcException {
        if (!has(name)) throw missing(name);
        if (!json.get(name).isJsonArray()) throw RpcException.badRequest(name + ": expected an array");
        return json.getAsJsonArray(name);
    }

    public JsonObject object(String name) throws RpcException {
        if (!has(name)) throw missing(name);
        if (!json.get(name).isJsonObject()) throw RpcException.badRequest(name + ": expected an object");
        return json.getAsJsonObject(name);
    }

    /** List of strings; a single string becomes a one-element list. */
    public List<String> strings(String name) throws RpcException {
        if (!has(name)) throw missing(name);
        JsonElement e = json.get(name);
        List<String> out = new ArrayList<>();
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            out.add(e.getAsString());
            return out;
        }
        if (!e.isJsonArray()) throw RpcException.badRequest(name + ": expected a string or an array of strings");
        for (JsonElement v : e.getAsJsonArray()) {
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isString()) {
                throw RpcException.badRequest(name + ": expected an array of strings");
            }
            out.add(v.getAsString());
        }
        return out;
    }

    public JsonObject raw() {
        return json;
    }

    private JsonPrimitive primitive(String name, String expected) throws RpcException {
        JsonElement e = json.get(name);
        if (!e.isJsonPrimitive()) throw RpcException.badRequest(name + ": expected " + expected);
        return e.getAsJsonPrimitive();
    }

    /**
     * A number, or a string holding one ({@code "88"}): models often quote numbers, and a schema-valid call refused for
     * it costs a turn (game 08.12, {@code build undo_change}). Read with {@link java.math.BigDecimal}, Java's own
     * number grammar, never a pattern; anything else is refused.
     */
    private JsonPrimitive numeric(String name) throws RpcException {
        JsonPrimitive p = primitive(name, "a number");
        if (p.isNumber()) return p;
        if (p.isString()) {
            try {
                return new JsonPrimitive(new java.math.BigDecimal(p.getAsString().strip()));
            } catch (NumberFormatException e) {
                // falls through to the refusal
            }
        }
        throw RpcException.badRequest(name + ": expected a number");
    }

    private static int range(String name, JsonPrimitive p, int min, int max) throws RpcException {
        double d = p.getAsDouble();
        if (d != Math.rint(d)) throw RpcException.badRequest(name + ": expected an integer");
        if (d < min || d > max) throw RpcException.badRequest(name + ": must be from " + min + " to " + max);
        return (int) d;
    }
}
