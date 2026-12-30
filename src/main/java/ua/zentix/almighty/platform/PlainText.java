package ua.zentix.almighty.platform;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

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

    /**
     * The most bytes one string holds in a packet's text or in NBT (both write {@code DataOutput.writeUTF}, modified
     * UTF-8 behind a two-byte length): a longer one cannot be encoded ({@link PacketText}).
     */
    public static final int MAX_UTF = 65_535;

    /** The most characters of a name or an id in a packet ({@code FriendlyByteBuf.writeUtf}): a team, an objective, a sound. */
    public static final int MAX_NAME = net.minecraft.network.FriendlyByteBuf.MAX_STRING_LENGTH;

    /** Whether the game can send {@code text} as one string ({@link #MAX_UTF}). */
    public static boolean fits(String text) {
        return start(text, MAX_UTF) == text.length();
    }

    /** Whether every string in {@code json} (a text component, an item's data), its keys too, {@link #fits(String)}. */
    public static boolean fits(JsonElement json) {
        if (json instanceof JsonObject o) {
            for (var e : o.entrySet()) if (!fits(e.getKey()) || !fits(e.getValue())) return false;
        } else if (json instanceof JsonArray a) {
            for (JsonElement e : a) if (!fits(e)) return false;
        }
        return !(json instanceof JsonPrimitive p) || !p.isString() || fits(p.getAsString());
    }

    /** {@code text} if the game can send it as one string ({@link #MAX_UTF}), else as much of its start as it can and "…". */
    public static String fit(String text) {
        return fits(text) ? text : text.substring(0, start(text, MAX_UTF - 3)) + ELLIPSIS;
    }

    /** How many chars of {@code text}'s start take at most {@code max} bytes of modified UTF-8, no character cut in half. */
    private static int start(String text, int max) {
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            bytes += c >= 1 && c <= 0x7F ? 1 : c <= 0x7FF ? 2 : 3;
            if (bytes > max) return i > 0 && Character.isSurrogatePair(text.charAt(i - 1), c) ? i - 1 : i;
        }
        return text.length();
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
