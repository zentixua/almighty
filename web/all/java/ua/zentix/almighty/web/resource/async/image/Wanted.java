package ua.zentix.almighty.web.resource.async.image;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.task.AbstractAsyncHandler.AsyncState;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BiConsumer;

/** The pictures a page asked for and does not have yet, an {@code <img>}'s and a style's alike. Written for Almighty: a page that waits for one is not empty, and what a player does not see is told. Render thread. */
public final class Wanted {
    private static final Map<Document, Map<String, ImageHandle>> OF = new WeakHashMap<>();

    private Wanted() {}

    static void by(Element element, ImageHandle picture) {
        if (element == null || element.document == null || picture.state() == AsyncState.READY) return;
        OF.computeIfAbsent(element.document, d -> new HashMap<>()).put(picture.path(), picture);
    }

    /** Whether some are still on their way. {@code failed}: the address and the reason of each that failed since this was last asked. */
    public static boolean look(Document page, BiConsumer<String, String> failed) {
        Map<String, ImageHandle> all = OF.get(page);
        if (all == null) return false;
        all.values().removeIf(picture -> {
            AsyncState state = picture.state();
            Throwable why = picture.error();
            if (state == AsyncState.FAILED && why != null) failed.accept(picture.path(), String.valueOf(why.getMessage()));
            return state == AsyncState.READY || state == AsyncState.FAILED || state == AsyncState.STALE;
        });
        return !all.isEmpty();
    }
}
