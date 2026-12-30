package ua.zentix.almighty.web.resource.async.image;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.task.AbstractAsyncHandler.AsyncState;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** The pictures a page asked for and does not have yet, an {@code <img>}'s and a style's alike. Written for Almighty: a page that waits for one is not empty. Render thread. */
public final class Wanted {
    private static final Map<Document, Map<String, ImageHandle>> OF = new WeakHashMap<>();

    private Wanted() {}

    static void by(Element element, ImageHandle picture) {
        if (element == null || element.document == null || picture.state() == AsyncState.READY) return;
        OF.computeIfAbsent(element.document, d -> new HashMap<>()).put(picture.path(), picture);
    }

    /** Whether some are still on their way. */
    public static boolean any(Document page) {
        Map<String, ImageHandle> all = OF.get(page);
        if (all == null) return false;
        all.values().removeIf(p -> p.state() == AsyncState.READY || p.state() == AsyncState.FAILED || p.state() == AsyncState.STALE);
        return !all.isEmpty();
    }
}
