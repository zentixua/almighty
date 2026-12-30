package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.PlainText;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** What a client says its player has of a program's page ({@code page} in {@code program.state}): its word, read for its known fields alone. */
final class PageSeen {
    private static final Set<String> STATES = Set.of("seen", "empty", "closed", "hidden"), PLACES = Set.of("window", "hud", "world", "hidden");
    /** A page's longest side is 4096, a window's its screen's. */
    private static final int MOST = 1 << 15;

    /** Pictures kept of one page and named in one answer, and the letters of an address and of a reason: what our client sends fits. */
    static final int MAX_PICTURES = 16, NAMED = 5, MAX_ADDRESS = 150, MAX_REASON = 400;

    private PageSeen() {}

    /** What of it counts, or null. */
    static JsonObject read(JsonObject said) {
        if (said == null) return null;
        String state = JsonFields.string(said, "state"), place = JsonFields.string(said, "place");
        JsonObject o = new JsonObject();
        JsonArray pictures = new JsonArray();
        if (said.get("pictures") instanceof JsonArray a) for (JsonElement e : a) {
            if (pictures.size() >= MAX_PICTURES || !(e instanceof JsonObject one) || JsonFields.string(one, "picture") == null || JsonFields.string(one, "reason") == null) continue;
            JsonObject p = new JsonObject();
            p.addProperty("picture", PlainText.clip(JsonFields.string(one, "picture"), MAX_ADDRESS));
            p.addProperty("reason", PlainText.clip(JsonFields.string(one, "reason"), MAX_REASON));
            pictures.add(p);
        }
        if (!pictures.isEmpty()) o.add("pictures", pictures);
        if (state == null || place == null || !STATES.contains(state) || !PLACES.contains(place)) return pictures.isEmpty() ? null : o;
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

    /** What is known of it once this is said too. */
    static JsonObject with(JsonObject before, JsonObject now) {
        if (before == null) return now;
        JsonObject o = before.deepCopy();
        JsonArray all = o.get("pictures") instanceof JsonArray a ? a : new JsonArray();
        for (var e : now.entrySet()) if (!e.getKey().equals("pictures")) o.add(e.getKey(), e.getValue());
        if (now.get("pictures") instanceof JsonArray more) for (JsonElement e : more) if (all.size() < MAX_PICTURES) all.add(e);
        if (!all.isEmpty()) o.add("pictures", all);
        return o;
    }

    /** What the player lacks of it, or null: all is well, or the client said nothing. */
    static String wrong(JsonObject page) {
        if (page == null) return null;
        String state = String.valueOf(JsonFields.string(page, "state"));
        List<String> all = new ArrayList<>();
        String what = state.equals("closed") ? "the window showed nothing and was closed" : state.equals("empty") ? "nothing of its page can be seen (" + page.get("place").getAsString() + ")" : null;
        if (what != null) all.add(what + ": body " + size(page, "body") + " in a page of " + size(page, "size"));
        if (page.get("pictures") instanceof JsonArray pictures) {
            for (int i = 0; i < Math.min(NAMED, pictures.size()); i++) {
                JsonObject p = pictures.get(i).getAsJsonObject();
                all.add("no picture " + JsonFields.string(p, "picture") + ": " + JsonFields.string(p, "reason"));
            }
            if (pictures.size() > NAMED) all.add((pictures.size() - NAMED) + " more pictures (the program's stream names them)");
        }
        return all.isEmpty() ? null : String.join("; ", all);
    }

    /** Whether the page waits, by design perhaps, for its program to show it: at a key, say. */
    static boolean hidden(JsonObject page) {
        return page != null && "hidden".equals(JsonFields.string(page, "state"));
    }

    private static String size(JsonObject page, String name) {
        return page.get(name) instanceof JsonArray a ? a.get(0) + "x" + a.get(1) : "?";
    }
}
