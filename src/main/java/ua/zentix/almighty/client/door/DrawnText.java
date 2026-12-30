package ua.zentix.almighty.client.door;

import net.minecraft.ChatFormatting;
import net.minecraft.util.FormattedCharSequence;

import java.util.ArrayList;
import java.util.List;

/**
 * The text a screen draws, for the programs that must read a screen no widget tells about: mods that draw their own.
 * Taken once per question, over one whole drawing of the screen ({@code ScreenMixin}, {@code FontMixin}); at all other
 * times this costs one read of a field. On the client thread only.
 */
public final class DrawnText {
    private DrawnText() {}

    private static boolean wanted;
    private static List<Object> drawing;
    private static List<Object> drawn;

    static void ask() {
        wanted = true;
        drawn = null;
    }

    /** [text, x, y, width] of the last screen drawn since {@link #ask}, or null while there was none. */
    static List<Object> taken() {
        return drawn;
    }

    /** The screen starts to draw. */
    public static void begin() {
        if (wanted) drawing = new ArrayList<>();
    }

    public static void end() {
        if (drawing == null) return;
        drawn = drawing;
        drawing = null;
        wanted = false;
    }

    public static boolean taking() {
        return drawing != null;
    }

    public static void add(FormattedCharSequence text, float x, float y, int width) {
        StringBuilder s = new StringBuilder();
        text.accept((at, style, code) -> {
            s.appendCodePoint(code);
            return true;
        });
        add(s.toString(), x, y, width);
    }

    public static void add(String text, float x, float y, int width) {
        String plain = ChatFormatting.stripFormatting(text);
        if (plain != null && !plain.isBlank()) drawing.add(List.of(plain.strip(), Math.round(x), Math.round(y), width));
    }
}
