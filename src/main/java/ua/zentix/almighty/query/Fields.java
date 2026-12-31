package ua.zentix.almighty.query;

import com.google.gson.JsonElement;

/** A field of data by its dotted path ({@code entity.name}, {@code pos.1}: an array's element by its index). Pure. */
public final class Fields {
    private Fields() {}

    /** The field of {@code of} at {@code path}; null when it is absent or JSON null. */
    public static JsonElement at(JsonElement of, String path) {
        return at(of, split(path));
    }

    static String[] split(String path) {
        return path.split("\\.");
    }

    static JsonElement at(JsonElement of, String[] parts) {
        JsonElement at = of;
        for (String part : parts) {
            if (at == null) return null;
            if (at.isJsonObject()) {
                at = at.getAsJsonObject().get(part);
            } else if (at.isJsonArray()) {
                int i = index(part);
                at = i >= 0 && i < at.getAsJsonArray().size() ? at.getAsJsonArray().get(i) : null;
            } else {
                return null;
            }
        }
        return at == null || at.isJsonNull() ? null : at;
    }

    /** An index of up to three digits, or -1. */
    private static int index(String part) {
        if (part.isEmpty() || part.length() > 3) return -1;
        for (int i = 0; i < part.length(); i++) if (part.charAt(i) < '0' || part.charAt(i) > '9') return -1;
        return Integer.parseInt(part);
    }
}
