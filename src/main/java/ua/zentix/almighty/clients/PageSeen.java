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

    /** Pages of one program. */
    static final int MAX_PAGES = 64;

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
        // Which page of the program's it is, but the first.
        long number = JsonFields.number(said, "page", 0);
        if (number > 0 && number < MAX_PAGES) o.addProperty("page", number);
        // None at all is a word too: what was missing has come.
        if (said.get("pictures") instanceof JsonArray) o.add("pictures", pictures);
        if (state == null || place == null || !STATES.contains(state) || !PLACES.contains(place)) return o.has("pictures") ? o : null;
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

    /** What is known of it once this is said too: each field as it was said last. */
    static JsonObject with(JsonObject before, JsonObject now) {
        JsonObject o = before == null ? new JsonObject() : before.deepCopy();
        if (now.has("page")) {
            JsonObject others = o.has("others") ? o.getAsJsonObject("others") : new JsonObject(), one = now.deepCopy();
            String number = one.remove("page").getAsString();
            others.add(number, with(others.getAsJsonObject(number), one));
            o.add("others", others);
            return o;
        }
        for (var e : now.entrySet()) o.add(e.getKey(), e.getValue());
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
        int more = 0;
        for (var e : others(page).entrySet()) if (wrong(e.getValue().getAsJsonObject()) instanceof String of && ++more <= NAMED) all.add("page " + e.getKey() + ": " + of);
        if (more > NAMED) all.add((more - NAMED) + " more pages (the program's stream names them)");
        return all.isEmpty() ? null : String.join("; ", all);
    }

    /** Whether the page waits, by design perhaps, for its program to show it: at a key, say. */
    static boolean hidden(JsonObject page) {
        if (page == null) return false;
        boolean some = page.has("state");
        if (some && !"hidden".equals(JsonFields.string(page, "state"))) return false;
        for (var e : others(page).entrySet()) {
            if (e.getValue().getAsJsonObject().has("state") && !hidden(e.getValue().getAsJsonObject())) return false;
            some = true;
        }
        return some;
    }

    private static JsonObject others(JsonObject page) {
        return page.get("others") instanceof JsonObject o ? o : new JsonObject();
    }

    private static String size(JsonObject page, String name) {
        return page.get(name) instanceof JsonArray a ? a.get(0) + "x" + a.get(1) : "?";
    }
}
