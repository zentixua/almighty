package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.platform.JsonFields;

import java.util.Set;

/** What a client says its player has of a program's page ({@code page} in {@code program.state}): its word, read for its known fields alone. */
final class PageSeen {
    private static final Set<String> STATES = Set.of("seen", "empty", "closed", "hidden"), PLACES = Set.of("window", "hud", "world", "hidden");
    /** A page's longest side is 4096, a window's its screen's. */
    private static final int MOST = 1 << 15;

    private PageSeen() {}

    /** What of it counts, or null. */
    static JsonObject read(JsonObject said) {
        if (said == null) return null;
        String state = JsonFields.string(said, "state"), place = JsonFields.string(said, "place");
        if (state == null || place == null || !STATES.contains(state) || !PLACES.contains(place)) return null;
        JsonObject o = new JsonObject();
        o.addProperty("state", state);
        o.addProperty("place", place);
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
        String state = page == null ? "" : page.get("state").getAsString();
        String what = state.equals("closed") ? "the window showed nothing and was closed" : state.equals("empty") ? "nothing of its page can be seen (" + page.get("place").getAsString() + ")" : null;
        return what == null ? null : what + ": body " + size(page, "body") + " in a page of " + size(page, "size");
    }

    /** Whether the page waits, by design perhaps, for its program to show it: at a key, say. */
    static boolean hidden(JsonObject page) {
        return page != null && page.get("state").getAsString().equals("hidden");
    }

    private static String size(JsonObject page, String name) {
        return page.get(name) instanceof JsonArray a ? a.get(0) + "x" + a.get(1) : "?";
    }
}
