package ua.zentix.almighty.web.layout;

import ua.zentix.almighty.web.init.Document;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * How long a page may hold the game with its layout and its changes. Written for Almighty: layout runs on the render thread without a limit of its
 * own, and a page of sixty nested flex boxes held it for minutes. Past the limit every size of that page is nothing, so the
 * layout unwinds at once, and {@link #late} hears of it.
 */
public final class LayoutClock {
    /** This much at once, and a {@value #SHARE}th of the time lasting. */
    static final long HOLD_NS = 1_000_000_000L;
    static final int SHARE = 4;

    /** Who ends a page that took too long. Called on the render thread, in the middle of its layout. */
    public static volatile Consumer<Document> late = d -> {};

    private static final Map<Document, long[]> SPENT = new WeakHashMap<>();
    private static int depth;
    private static long from;
    private static long[] spent;

    private LayoutClock() {}

    public static boolean enter(Document page) {
        if (page == null) return true;
        long now = System.nanoTime();
        if (depth == 0) {
            // {time held, when it was reckoned, whether it is over}
            spent = SPENT.computeIfAbsent(page, p -> new long[]{0, now, 0});
            spent[0] = Math.max(0, spent[0] - (now - spent[1]) / SHARE);
            spent[1] = from = now;
        }
        if (spent[2] == 0 && spent[0] + now - from > HOLD_NS) {
            spent[2] = 1;
            late.accept(page);
        }
        if (spent[2] != 0) return false;
        depth++;
        return true;
    }

    public static void leave() {
        if (depth > 0 && --depth == 0) {
            spent[1] = System.nanoTime();
            spent[0] += spent[1] - from;
        }
    }
}
