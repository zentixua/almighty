package ua.zentix.almighty.clients;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

/**
 * JSON Merge Patch (RFC 7386) on Gson: how a program's live data changes ({@code file {client/<name>, text: {data}}}) and
 * how the change reaches a client that already runs it. Own code: Gson has none, and the libraries that do carry a JSON
 * model of their own (Jackson, javax.json) for these two short functions.
 */
final class MergePatch {
    private MergePatch() {}

    /** {@code target} with {@code patch} merged in, a new object: null takes a member away, an object merges, anything else replaces. */
    static JsonObject apply(JsonObject target, JsonObject patch) {
        JsonObject out = target.deepCopy();
        for (var e : patch.entrySet()) {
            JsonElement now = e.getValue();
            if (now.isJsonNull()) out.remove(e.getKey());
            else if (now.isJsonObject()) out.add(e.getKey(), apply(out.get(e.getKey()) instanceof JsonObject was ? was : new JsonObject(), now.getAsJsonObject()));
            else out.add(e.getKey(), now.deepCopy());
        }
        return out;
    }

    /** The patch that makes {@code to} of {@code from}; empty when they are equal. Neither holds a null member ({@link #apply} drops them). */
    static JsonObject between(JsonObject from, JsonObject to) {
        JsonObject out = new JsonObject();
        for (String gone : from.keySet()) if (!to.has(gone)) out.add(gone, JsonNull.INSTANCE);
        for (var e : to.entrySet()) {
            JsonElement was = from.get(e.getKey()), now = e.getValue();
            if (now.equals(was)) continue;
            out.add(e.getKey(), was instanceof JsonObject a && now instanceof JsonObject b ? between(a, b) : now.deepCopy());
        }
        return out;
    }
}
