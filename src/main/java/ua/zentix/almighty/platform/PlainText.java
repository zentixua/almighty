package ua.zentix.almighty.platform;

/**
 * Plain text for one line a person reads (chat, logs, a result's summary): clipped by code points, so an emoji or
 * another character outside the Basic Multilingual Plane is never cut in half, and without formatting codes or
 * control characters. Vanilla's {@code ChatFormatting.stripFormatting} removes only the codes it knows ({@code §c}),
 * while the client hides a {@code §} with any character after it ({@code StringDecomposer}): {@link #noFormatting}
 * removes what the client hides. {@code StringUtil.filterText} drops control characters, where a line must keep its
 * words apart ({@link #noControls}).
 */
public final class PlainText {
    private PlainText() {}

    /** The ellipsis that ends a clipped text. */
    public static final String ELLIPSIS = "…";

    /**
     * {@code text} if it has at most {@code max} code points, else its start (trailing blanks dropped) and "…", together
     * {@code max} code points at most.
     */
    public static String clip(String text, int max) {
        if (text.codePointCount(0, text.length()) <= max) return text;
        if (max <= 1) return ELLIPSIS;
        return text.substring(0, text.offsetByCodePoints(0, max - 1)).stripTrailing() + ELLIPSIS;
    }

    /** Without formatting codes, as the client shows it: a {@code §} and the character after it (if any) go. */
    public static String noFormatting(String text) {
        if (text.indexOf('§') < 0) return text;
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '§') {
                if (i < text.length()) i += Character.charCount(text.codePointAt(i));
                continue;
            }
            out.appendCodePoint(cp);
        }
        return out.toString();
    }

    /** Every control character (line breaks, tabs, C0, DEL and C1) as a space: one line, words kept apart. */
    public static String noControls(String text) {
        StringBuilder out = new StringBuilder(text.length());
        text.codePoints().forEach(c -> out.appendCodePoint(Character.isISOControl(c) ? ' ' : c));
        return out.toString();
    }
}
