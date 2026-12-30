package ua.zentix.almighty.web.resource.async.image;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.task.AbstractAsyncHandler.AsyncState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/** The pictures a page asks for and does not have, an {@code <img>}'s and a style's alike. Written for Almighty: a page that waits for one is not empty, and what a player does not see is told. Render thread. */
public final class Wanted {
    /** One a drawn page has not asked for since is not wanted any more: its element is gone, or shows another. */
    private static final long GONE_NS = 3_000_000_000L;
    private static final Map<Document, Map<String, Wanted>> OF = new WeakHashMap<>();

    private ImageHandle picture;
    private long asked;
    /** Why it failed the last time; it stays while it is tried again. */
    private String why;

    private Wanted() {}

    static void by(Element element, ImageHandle picture) {
        if (element == null || element.document == null || picture.state() == AsyncState.READY) return;
        Wanted w = OF.computeIfAbsent(element.document, d -> new LinkedHashMap<>()).computeIfAbsent(picture.path(), p -> new Wanted());
        w.picture = picture;
        w.asked = System.nanoTime();
    }

    /** Whether some are on their way for the first time. {@code missing}: the address of each that is not to be had now, and why. {@code drawn}: the page is, so it asks for all it wants. */
    public static boolean look(Document page, boolean drawn, BiConsumer<String, String> missing) {
        Map<String, Wanted> all = OF.get(page);
        if (all == null) return false;
        long now = System.nanoTime();
        boolean[] coming = {false};
        all.values().removeIf(w -> {
            AsyncState state = w.picture.state();
            if (state == AsyncState.READY || state == AsyncState.STALE || drawn && now - w.asked > GONE_NS) return true;
            if (state == AsyncState.FAILED && w.picture.error() instanceof Throwable e) w.why = String.valueOf(e.getMessage());
            if (w.why == null) coming[0] = true;
            else missing.accept(w.picture.path(), w.why);
            return false;
        });
        return coming[0];
    }
}
