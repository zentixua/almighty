package ua.zentix.almighty.client;

import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import java.util.HashMap;
import java.util.Map;

/**
 * One line of the client part's status above the hotbar, above the action bar: any source (voice now, the game
 * master's status later) shows a line with a priority and a lifetime; the highest priority line still alive is
 * drawn. Client thread only.
 */
public final class StatusLine {
    private record Line(Component text, int priority, long until, long since) {}

    private static final Map<String, Line> LINES = new HashMap<>();

    private StatusLine() {}

    /** Show {@code text} for {@code source} for {@code ttlMs} (replacing that source's line). */
    public static void show(String source, Component text, int priority, long ttlMs) {
        Line old = LINES.get(source);
        long now = System.currentTimeMillis();
        LINES.put(source, new Line(text, priority, now + ttlMs, old != null ? old.since : now));
    }

    public static void clear(String source) {
        LINES.remove(source);
    }

    /** The line to draw now, or null. */
    static Component current() {
        long now = System.currentTimeMillis();
        LINES.values().removeIf(l -> l.until <= now);
        Line best = null;
        for (Line l : LINES.values()) {
            if (best == null || l.priority > best.priority || l.priority == best.priority && l.since > best.since) best = l;
        }
        return best == null ? null : best.text;
    }

    /** The widest line drawn for a screen this wide. */
    public static int maxWidth(int screenWidth) {
        return Math.min(screenWidth - 20, 360);
    }

    /** The end of {@code text} that fits {@code width} (live words: the newest matter most), with "…" when cut. */
    public static String tail(Font font, String text, int width) {
        if (font.width(text) <= width) return text;
        return "…" + font.plainSubstrByWidth(text, width - font.width("…"), true);
    }

    /** Draw the line centered above the action bar (the loader's HUD layer calls it). */
    //? if >=26.1 {
    /*public static void render(GuiGraphicsExtractor g, Font font) {
    *///?} else
    public static void render(GuiGraphics g, Font font) {
        Component text = current();
        if (text == null) return;
        int width = g.guiWidth();
        int max = maxWidth(width);
        net.minecraft.util.FormattedCharSequence shown = font.width(text) > max
                ? net.minecraft.locale.Language.getInstance().getVisualOrder(font.substrByWidth(text, max))
                : text.getVisualOrderText();
        int w = font.width(shown);
        int x = (width - w) / 2;
        int y = g.guiHeight() - 84;
        g.fill(x - 3, y - 2, x + w + 3, y + 10, 0x90000000);
        //? if >=26.1 {
        /*g.text(font, shown, x, y, 0xFFFFFFFF);
        *///?} else
        g.drawString(font, shown, x, y, 0xFFFFFFFF);
    }
}
