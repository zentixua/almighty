package ua.zentix.almighty.platform;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link PlainText}: clips never cut a character in half, and text loses what the client hides or breaks lines with. */
class PlainTextTest {
    @Test
    void clipsByCodePoints() {
        assertSame("short", PlainText.clip("short", 5));
        assertEquals("shor…", PlainText.clip("shorter", 5));
        // Each emoji is two chars: a char-based cut would leave half of one (an unpaired surrogate).
        String emoji = "😀😀😀😀";
        assertSame(emoji, PlainText.clip(emoji, 4));
        assertEquals("😀😀…", PlainText.clip(emoji, 3));
        assertEquals("a…", PlainText.clip("a b c d", 3), "no blank before the ellipsis");
        assertEquals("…", PlainText.clip("abc", 1));
    }

    /** {@link PlainText#MAX_UTF} is what {@code DataOutput.writeUTF} takes, whatever the characters' width. */
    @Test
    void fitsWhatThePacketCarries() throws Exception {
        for (String c : new String[] {"a", "я", "€", "😀", "\0"}) {
            var one = new java.io.ByteArrayOutputStream();
            new java.io.DataOutputStream(one).writeUTF(c);
            int most = PlainText.MAX_UTF / (one.size() - 2);
            String longest = c.repeat(most);
            assertSame(longest, PlainText.fit(longest));
            new java.io.DataOutputStream(new java.io.ByteArrayOutputStream()).writeUTF(longest);
            assertFalse(PlainText.fits(longest + c), c);
            String cut = PlainText.fit(longest + c);
            assertTrue(cut.endsWith("…") && !Character.isHighSurrogate(cut.charAt(cut.length() - 2)), c);
            new java.io.DataOutputStream(new java.io.ByteArrayOutputStream()).writeUTF(cut);
        }
    }

    @Test
    void formattingGoesAsTheClientHidesIt() {
        assertEquals("Red text", PlainText.noFormatting("§cRed §ltext"));
        assertEquals("Almighty", PlainText.noFormatting("Al§zmighty"), "an unknown code hides too");
        assertEquals("end", PlainText.noFormatting("end§"));
        assertEquals("x<GM>: hi", PlainText.noFormatting("x§\n<GM>: hi"), "a § hides a line break too, as the client shows it");
        assertEquals("a😀", PlainText.noFormatting("a§😀😀"), "the code is one character, even outside the BMP");
    }

    @Test
    void controlsBecomeSpaces() {
        assertEquals("one  line\tend".replace('\t', ' '), PlainText.noControls("one\r\nline\tend"));
        assertEquals("a b", PlainText.noControls("a\u0085b"), "C1 controls too");
    }
}
