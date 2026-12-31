package ua.zentix.almighty.web.resource;

import ua.zentix.almighty.web.layout.LayoutClock;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Java's own fonts, woken beside the game. Written for Almighty: the first use of one looks through all fonts of the computer, 0.1 s here and
 * over a second from a cold disk, which ended the page that happened to ask first.
 */
public final class SystemFonts {
    private static final CompletableFuture<Void> AWAKE = new CompletableFuture<>();

    static {
        Thread.ofPlatform().daemon().name("Almighty fonts").start(() -> {
            try {
                Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
                font.getFamily();
                // One that is not there: only now it goes through every file.
                new Font("Sans Serif Collection", Font.PLAIN, 12).getFamily(Locale.ROOT);
                new TextLayout("a", font, new FontRenderContext(null, true, true)).getBounds();
                Graphics2D g = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).createGraphics();
                g.setFont(font);
                g.drawString("a", 2, 12);
                g.dispose();
            } finally {
                // Whoever asks meets the same error, if there was one.
                AWAKE.complete(null);
            }
        });
    }

    private SystemFonts() {}

    public static void wake() {
        // The class is here now, and with it the thread.
    }

    /** Before one is used. The wait is the computer's, not the page's. */
    static void ready() {
        if (AWAKE.isDone()) return;
        long from = System.nanoTime();
        AWAKE.join();
        LayoutClock.outside(System.nanoTime() - from);
    }
}
