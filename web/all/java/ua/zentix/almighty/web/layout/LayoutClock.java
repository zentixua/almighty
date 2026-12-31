package ua.zentix.almighty.web.layout;

import ua.zentix.almighty.web.init.Document;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * How long a page may hold the game with its layout and its changes. Written for Almighty: layout runs on the render thread without a limit of its
 * own, and a page of sixty nested flex boxes held it for minutes. Past the limit every size of that page is nothing, so the
 * layout unwinds at once, and {@link #late} hears of it. Of its drawing only what makes a frame long counts: at 200 frames a
 * second an honest page draws for more than its share.
 */
public final class LayoutClock {
    /** This much at once, and a {@value #SHARE}th of the time lasting. */
    static final long HOLD_NS = 1_000_000_000L;
    static final int SHARE = 4;
    /** Drawing of one page in a frame that counts for nothing. */
    static final long FRAME_NS = 50_000_000L;

    /** Who ends a page that took too long. Called on the render thread, in the middle of its layout. */
    public static volatile Consumer<Document> late = d -> {};

    private static final Map<Document, long[]> SPENT = new WeakHashMap<>();
    private static int depth;
    private static long from;
    private static long[] spent;
    /** All that was counted this session: what a drawing holds of it is not counted twice. */
    private static long counted;

    private LayoutClock() {}

    public static boolean enter(Document page) {
        if (page == null) return true;
        long now = System.nanoTime();
        if (depth == 0) {
            // {time held, when it was reckoned, whether it is over}
            spent = SPENT.computeIfAbsent(Owner.of(page), p -> new long[]{0, now, 0});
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
            counted += spent[1] - from;
        }
    }

    /** Of the time now running this much was not the page's doing. */
    public static void outside(long ns) {
        if (depth > 0) from += ns;
        // PageGuard takes what is counted off the whole.
        counted += ns;
    }

    public static long counted() {
        return counted;
    }

    /** The page was drawn, or heard the player's hand, for this long beside its layout. */
    public static void drawn(Document page, long ns) {
        if (page == null || ns <= FRAME_NS) return;
        long now = System.nanoTime();
        long[] s = SPENT.computeIfAbsent(Owner.of(page), p -> new long[]{0, now, 0});
        s[0] = Math.max(0, s[0] - (now - s[1]) / SHARE) + ns - FRAME_NS;
        s[1] = now;
        counted += ns - FRAME_NS;
        if (s[2] == 0 && s[0] > HOLD_NS) {
            s[2] = 1;
            late.accept(page);
        }
    }

    /** Nothing more is done for this page. */
    public static void end(Document page) {
        if (page != null) SPENT.computeIfAbsent(Owner.of(page), p -> new long[]{0, System.nanoTime(), 0})[2] = 1;
    }

    public static boolean over(Document page) {
        long[] s = page == null ? null : SPENT.get(Owner.of(page));
        return s != null && s[2] != 0;
    }
}
