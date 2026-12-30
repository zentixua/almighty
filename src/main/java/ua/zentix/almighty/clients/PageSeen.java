package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Set;

/** What a client says its player has of a program's page ({@code page} in {@code program.state}): its word, read for its known fields alone. */
final class PageSeen {
    private static final Set<String> PLACES = Set.of("window", "hud", "world", "hidden", "closed");
    /** A page's longest side is 4096, a window's its screen's. */
    private static final int MOST = 1 << 15;

    private PageSeen() {}

    /** What of it counts, or null. */
    static JsonObject read(JsonObject said) {
        if (said == null || !(said.get("place") instanceof JsonElement place) || !place.isJsonPrimitive() || !PLACES.contains(place.getAsString())) return null;
        JsonObject o = new JsonObject();
        o.addProperty("place", place.getAsString());
        for (String name : new String[]{"size", "visible", "body"}) {
            JsonArray pair = new JsonArray();
            if (said.get(name) instanceof JsonArray a && a.size() == 2) for (JsonElement n : a) {
                if (n.isJsonPrimitive() && n.getAsJsonPrimitive().isNumber()) pair.add((int) Math.clamp(n.getAsDouble(), 0, MOST));
            }
            if (pair.size() == 2) o.add(name, pair);
        }
        return o;
    }

    /** What the player lacks of it, or null: all is well, or the client said nothing. */
    static String wrong(JsonObject page) {
        if (page == null) return null;
        String place = page.get("place").getAsString();
        if (place.equals("hidden")) return "its page is hidden: it called none of page.window(), page.hud() and page.world(...) yet";
        if (place.equals("closed")) return "the window showed nothing and was closed: body " + size(page, "body") + " in a page of " + size(page, "size");
        return page.get("visible") instanceof JsonArray v && v.get(0).getAsInt() > 0 ? null
                : "nothing of its page can be seen (" + place + "): body " + size(page, "body") + " in a page of " + size(page, "size");
    }

    private static String size(JsonObject page, String name) {
        return page.get(name) instanceof JsonArray a ? a.get(0) + "x" + a.get(1) : "?";
    }
}
