package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.LayoutClock;

import java.util.function.BiConsumer;

/**
 * Every way into the engine for one page: its drawing, its tick, the player's hand on it. Written for Almighty: what the engine
 * throws there is that page's fault, not the game's end, and the time it takes is that page's.
 */
public final class PageGuard {
    /** Elements of a page's frame drawn into a layer as large as the window: nested, and in all. */
    static final int MAX_DEEP = 6, MAX_LAYERS = 64;
    /** Who ends the page. */
    public static volatile BiConsumer<Document, Throwable> fault = (d, e) -> {};
    /** Taken in this page's frame so far. */
    static int layers;

    private PageGuard() {}

    public static void run(Document page, Runnable work) {
        if (LayoutClock.over(page)) return;
        long from = System.nanoTime(), counted = LayoutClock.counted();
        try {
            work.run();
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError | LinkageError | AssertionError e) {
            LayoutClock.end(page);
            fault.accept(page, e);
        } finally {
            LayoutClock.drawn(page, System.nanoTime() - from - (LayoutClock.counted() - counted));
        }
    }

    /** One more layer, {@code deep} of them open. */
    static void layer(int deep) {
        if (deep >= MAX_DEEP) throw new IllegalStateException("elements with opacity, filter, mask or blend mode nest at most " + MAX_DEEP + " deep");
        if (++layers > MAX_LAYERS) throw new IllegalStateException("at most " + MAX_LAYERS + " layers in a page: use a paler colour instead of opacity and filters");
    }
}
