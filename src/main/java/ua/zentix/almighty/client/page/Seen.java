package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.page.Sheet.Place;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.PageGuard;
import ua.zentix.almighty.web.render.Visible;
import ua.zentix.almighty.web.resource.async.image.Wanted;

import java.util.Locale;

/**
 * What the player really has of a page, told to the server whenever it changes: a program that runs may still show nothing.
 * And the one rule that holds whatever a page does: a window that shows nothing holds the player's mouse and keys for
 * nothing, so it is closed. Client thread.
 */
final class Seen {
    /** A page is looked at this long after it changed its place, and once it was drawn a few times; then this often. */
    private static final long SETTLED_NS = 200_000_000L, OFTEN_NS = 250_000_000L;
    private static final int FRAMES = 3;
    /** The program's start is told after this, whatever the page still does. */
    private static final long LATEST_NS = 3_000_000_000L;
    /**
     * How long a page may show nothing while its program waits and no picture is on its way; how long whatever they do; and how
     * long once its window was closed for it. Only time in which it was drawn counts, of one look no more than {@link #STEP_NS}: a frozen game shows nothing either.
     */
    private static final long EMPTY_NS = 2_000_000_000L, BUSY_NS = 10_000_000_000L, AGAIN_NS = 250_000_000L, STEP_NS = 500_000_000L;

    /** Pictures told of at once, the letters of an address, and how often that may change. */
    private static final int MAX_NAMED = 16, MAX_ADDRESS = 100;
    private static final long PICTURES_NS = 1_000_000_000L;

    private final Sheet page;
    private final long born = System.nanoTime();
    private Place place = Place.HIDDEN;
    private long since = born, looked = born;
    private int frames, framesLooked;
    /** Whether a picture it asked for is on its way: from a pack, or from the server. */
    private boolean loading;
    /** For how long nothing was seen of it, in all since something was: in peace, and at all. */
    private long empty, busy;
    /** The player's own presses of its keys, when its window was last opened. */
    private long presses;
    /** What was last told: "seen", "empty", "closed" or "hidden". */
    private @Nullable String told;
    private @Nullable JsonObject news;
    /** The pictures it lacks, as last told, and when. */
    private JsonArray lacks = new JsonArray();
    private long lacksTold = born - PICTURES_NS;

    Seen(Sheet page) {
        this.page = page;
    }

    /** It was drawn on the player's screen or in the world. */
    void drawn() {
        frames++;
    }

    /** Whether there is something to say of it, or no more waiting for it. */
    boolean settled() {
        return told != null || System.nanoTime() - born > LATEST_NS;
    }

    /** What the server does not know yet, once. */
    @Nullable JsonObject news() {
        JsonObject n = news;
        news = null;
        return n;
    }

    /** Between frames, every tick. {@code waits}: its program computes nothing now. */
    void tick(Document document, boolean waits) {
        long now = System.nanoTime();
        pictures(document, now);
        if (page.place != place) {
            // One that goes before it was looked at counts as well, or a page could come and go for ever.
            if (place == Place.WINDOW && frames > framesLooked) PageGuard.run(document, () -> count(document, Math.min(now - looked, STEP_NS), waits));
            place = page.place;
            // The player's own hand asked for this window: it has its whole time again.
            if (place == Place.WINDOW && presses != (presses = Programs.presses(page.box))) empty = busy = 0;
            since = looked = now;
            frames = framesLooked = 0;
        }
        // Hidden from the start is worth a word; a window is watched as long as it is open.
        if (place == Place.HIDDEN ? told != null || !waits : place != Place.WINDOW && "seen".equals(told)) return;
        if (!(place == Place.WINDOW && over()) && (now - since < SETTLED_NS || now - looked < OFTEN_NS && told != null || place != Place.HIDDEN && (frames < FRAMES || frames == framesLooked))) return;
        long step = Math.min(now - looked, STEP_NS);
        looked = now;
        framesLooked = frames;
        PageGuard.run(document, () -> look(document, step, waits));
    }

    /** Whether something of it is seen; if not, how long that has been so. */
    private boolean count(Document document, long step, boolean waits) {
        if (Visible.any(document)) {
            empty = busy = 0;
            return true;
        }
        busy += step;
        if (waits && !loading) empty += step;
        return false;
    }

    private boolean over() {
        return empty >= EMPTY_NS || busy >= BUSY_NS;
    }

    private void look(Document document, long step, boolean waits) {
        if (place == Place.HIDDEN) {
            say(document, "hidden");
        } else if (count(document, step, waits)) {
            // Its pictures belong to the first word of it.
            if (loading && !settled()) return;
            say(document, "seen");
        } else {
            if (!over()) return;
            if (place != Place.WINDOW) {
                say(document, "empty");
                return;
            }
            say(document, "closed");
            empty = EMPTY_NS - AGAIN_NS;
            busy = BUSY_NS - EMPTY_NS;
            page.shut();
        }
    }

    private void say(Document document, String what) {
        if (what.equals(told)) return;
        told = what;
        JsonObject o = new JsonObject();
        o.addProperty("state", what);
        o.addProperty("place", place.name().toLowerCase(Locale.ROOT));
        o.add("size", pair(document.getViewportSize()));
        o.add("visible", pair(Visible.size(document)));
        var body = document.body.getBoundingClientRect();
        o.add("body", pair(new Size(body.width, body.height)));
        tell(o);
    }

    /** The pictures the player does not see now, with the reasons: told whenever they are others, none at all as well. */
    private void pictures(Document document, long now) {
        JsonArray all = new JsonArray();
        loading = Wanted.look(document, page.place != Place.HIDDEN, (address, why) -> {
            if (all.size() >= MAX_NAMED) return;
            JsonObject one = new JsonObject();
            one.addProperty("picture", address.length() <= MAX_ADDRESS ? address : address.substring(0, MAX_ADDRESS) + "... (" + address.length() + " letters)");
            one.addProperty("reason", why);
            all.add(one);
        });
        // Before the first word of the page every one counts: the answer waits for that word alone.
        if (all.equals(lacks) || told != null && now - lacksTold < PICTURES_NS) return;
        lacks = all;
        lacksTold = now;
        JsonObject o = new JsonObject();
        o.add("pictures", all);
        tell(o);
    }

    /** Beside what waits to be told; a newer word takes the place of an older one. */
    private void tell(JsonObject more) {
        if (news == null) news = more;
        else for (var e : more.entrySet()) news.add(e.getKey(), e.getValue());
    }

    private static JsonArray pair(Size s) {
        JsonArray a = new JsonArray();
        a.add(Math.round(s.width()));
        a.add(Math.round(s.height()));
        return a;
    }
}
