package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;

import java.util.function.BiConsumer;

/** Written for Almighty: what the engine throws while it draws a page is that page's fault, not the game's end. */
public final class PageGuard {
    /** Who ends the page. */
    public static volatile BiConsumer<Document, Throwable> fault = (d, e) -> {};

    private PageGuard() {}

    public static void run(Document page, Runnable draw) {
        try {
            draw.run();
        } catch (RuntimeException | StackOverflowError | LinkageError | AssertionError e) {
            fault.accept(page, e);
        }
    }
}
