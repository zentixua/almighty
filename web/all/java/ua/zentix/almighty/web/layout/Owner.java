package ua.zentix.almighty.web.layout;

import ua.zentix.almighty.web.init.Document;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/** On whose account a page is: the pages of one program share what a page may cost and hold. Written for Almighty. */
public final class Owner {
    private static final Map<Document, WeakReference<Document>> FIRST = Collections.synchronizedMap(new WeakHashMap<>());

    private Owner() {}

    public static void join(Document page, Document first) {
        if (page != first) FIRST.put(page, new WeakReference<>(first));
    }

    public static boolean same(Document a, Document b) {
        return of(a) == of(b);
    }

    public static Document of(Document page) {
        WeakReference<Document> r = page == null ? null : FIRST.get(page);
        Document first = r == null ? null : r.get();
        return first == null ? page : first;
    }
}
