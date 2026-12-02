package ua.zentix.almighty.memory;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The request flags and the game language (ADR-11, E7.7): no words are read, the client's locale names the language. */
class PrivacyTest {
    @Test
    void languageFromTheClientsLocale() {
        assertEquals("Russian", Privacy.language("ru_ru"));
        assertEquals("Ukrainian", Privacy.language("uk_ua"));
        assertEquals("English", Privacy.language("en_us"));
        assertEquals("German", Privacy.language("de_DE"));
        assertNull(Privacy.language(null));
        assertNull(Privacy.language(""));
        assertNull(Privacy.language("!!"));
    }

    @Test
    void flagsOnlyRise() {
        var secret = new Privacy.Flags(true, false);
        assertTrue(secret.or(Privacy.Flags.NONE).secret());
        assertTrue(Privacy.Flags.NONE.or(new Privacy.Flags(false, true)).prank());
        assertEquals("secret", secret.or(new Privacy.Flags(false, true)).word());
        assertFalse(Privacy.Flags.NONE.any());
        assertNull(Privacy.Flags.NONE.word());
    }
}
