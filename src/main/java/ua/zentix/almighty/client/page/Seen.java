package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.page.Page.Place;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.PageGuard;
import ua.zentix.almighty.web.render.Visible;

/**
 * What the player really has of a page: looked at once it has settled and told to the server, for a program that runs may
 * still show nothing. And the one rule that holds whatever a page does: a window that shows nothing holds the player's
 * mouse and keys for nothing, so it is closed. Client thread.
 */
final class Seen {
    /** A page is looked at this long after it changed its place, and once it was drawn a few times. */
    private static final long SETTLED_NS = 200_000_000L;
    private static final int FRAMES = 3;
    /** The program's start is told after this, whatever the page still does. */
    private static final long LATEST_NS = 3_000_000_000L;
    /** How long a page may show nothing before that is said and its window closed: the first time, and once one was closed for it. */
    private static final long EMPTY_NS = 2_000_000_000L, AGAIN_NS = 250_000_000L;
    /** An open window is looked at this often. */
    private static final long OFTEN_NS = 250_000_000L;

    private final Page page;
    private final long born = System.nanoTime();
    private Place place = Place.HIDDEN;
    /** Since when it is in this place, when it was last looked at, since when it shows nothing (0: it shows something). */
    private long since = born, looked, empty;
    private int frames;
    /** Whether all that can be said now is said; whether anything was; whether something of it was seen; whether its window was closed. */
    private boolean settled, told, seen, closed;
    private @Nullable JsonObject news;

    Seen(Page page) {
        this.page = page;
    }

    /** It was drawn on the player's screen or in the world. */
    void drawn() {
        frames++;
    }

    /** Whether there is something to say of it, or no more waiting for it. */
    boolean settled() {
        return settled || System.nanoTime() - born > LATEST_NS;
    }

    /** What the server does not know yet, once. */
    @Nullable JsonObject news() {
        JsonObject n = news;
        news = null;
        told = true;
        return n;
    }

    /** Between frames, every tick. */
    void tick(Document document) {
        long now = System.nanoTime();
        if (page.place != place) {
            place = page.place;
            since = now;
            frames = 0;
            empty = 0;
            // Until something of it was seen, a new place is news.
            settled &= seen || place == Place.HIDDEN;
        }
        if (settled && place != Place.WINDOW || now - since < SETTLED_NS || place != Place.HIDDEN && frames < FRAMES || now - looked < OFTEN_NS) return;
        looked = now;
        PageGuard.run(document, () -> look(document, now));
    }

    private void look(Document document, long now) {
        if (place != Place.HIDDEN) {
            boolean any = Visible.any(document);
            if (any) empty = 0;
            else if (empty == 0) empty = now;
            if (!any && now - empty < (closed ? AGAIN_NS : EMPTY_NS)) return;
            if (!any && place == Place.WINDOW) {
                if (!closed || seen) news = said(document, "closed");
                settled = closed = true;
                seen = false;
                page.shut();
                return;
            }
            seen |= any;
        }
        if (settled) return;
        settled = true;
        // Hidden from the start is worth a word with the program's start alone.
        if (place != Place.HIDDEN || !told) news = said(document, place.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static JsonObject said(Document document, String place) {
        JsonObject o = new JsonObject();
        o.addProperty("place", place);
        o.add("size", pair(document.getViewportSize()));
        o.add("visible", pair(Visible.size(document)));
        var body = document.body.getBoundingClientRect();
        o.add("body", pair(new Size(body.width, body.height)));
        return o;
    }

    private static JsonArray pair(Size s) {
        JsonArray a = new JsonArray();
        a.add(Math.round(s.width()));
        a.add(Math.round(s.height()));
        return a;
    }
}
