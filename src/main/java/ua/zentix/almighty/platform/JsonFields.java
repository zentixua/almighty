package ua.zentix.almighty.platform;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * Lenient reads of JSON fields: what is there in the expected shape, else null or a fallback, never an exception. For
 * stored files, reports, OAuth documents and parameters already validated; a call's own parameters are read strictly
 * through {@code bridge.Args} (a 400 naming the parameter). Gson has no lenient field getters of its own.
 */
public final class JsonFields {
    private JsonFields() {}

    /** A field present and not JSON null. */
    public static boolean has(JsonObject o, String key) {
        JsonElement e = o == null ? null : o.get(key);
        return e != null && !e.isJsonNull();
    }

    /** A primitive's text (a string, number or boolean as written), else null. */
    public static String string(JsonElement e) {
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }

    /** A primitive field's text, else null. */
    public static String string(JsonObject o, String key) {
        return o == null ? null : string(o.get(key));
    }

    /** A primitive field's text, else {@code fallback}. */
    public static String string(JsonObject o, String key, String fallback) {
        String s = string(o, key);
        return s != null ? s : fallback;
    }

    /** One primitive or an array of them, as text (other array items skipped); empty for anything else. */
    public static List<String> strings(JsonElement e) {
        List<String> out = new ArrayList<>();
        if (e == null || e.isJsonNull()) return out;
        if (e.isJsonPrimitive()) out.add(e.getAsString());
        else if (e.isJsonArray()) for (JsonElement x : e.getAsJsonArray()) if (x.isJsonPrimitive()) out.add(x.getAsString());
        return out;
    }

    /** A numeric field as a long, else {@code fallback}. */
    public static long number(JsonObject o, String key, long fallback) {
        JsonElement e = o == null ? null : o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsLong() : fallback;
    }

    /** An object field, else null. */
    public static JsonObject object(JsonObject o, String key) {
        return o != null && o.get(key) instanceof JsonObject x ? x : null;
    }

    /** An array field, else null. */
    public static JsonArray array(JsonObject o, String key) {
        return o != null && o.get(key) instanceof JsonArray x ? x : null;
    }
}
