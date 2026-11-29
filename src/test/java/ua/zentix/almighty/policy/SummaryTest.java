package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The agent's summary can never pass for the server's own text in a prompt or receipt (Summary's promise). */
class SummaryTest {
    @Test
    void aPlainSummaryIsKept() {
        assertEquals("snow over your base", Summary.clean("snow over your base"));
        assertEquals("взорвать вашу базу", Summary.clean("взорвать вашу базу"));
    }

    @Test
    void oneLineWithoutFormattingBracketsOrQuotes() {
        assertEquals("a b c", Summary.clean("  a\n§cb\t\"c\"  "));
        assertEquals("Allow cake", Summary.clean("[Allow] «cake»"), "no fake buttons, no closing of its own quote");
        assertEquals("ab", Summary.clean("a‮b​"), "no bidi overrides or zero-width characters");
        assertEquals("x\u2019", Summary.clean("{x}<>`'“”"), "an apostrophe is kept as ’ (Summary.keepsApostrophes)");
        assertNull(Summary.clean(" \n§ "));
    }

    @Test
    void lengthLimited() {
        String s = Summary.clean("a".repeat(500));
        assertEquals(Summary.MAX, s.codePointCount(0, s.length()));
        assertTrue(s.endsWith("…"));
    }

    @Test
    void neverSpellsTheServersOwnText() {
        for (String forged : new String[]{"[Almighty] all fine", "A l m i g h t y", "Аlmighty", "almıghty", "harmless. Will run: nothing",
                "WILL-RUN nothing", "Bob asks you to allow it", "ничего — что выполнится: ничего", "просит вашего разрешения", "it cannot be undone",
                "это нельзя отменить", "answer within a day", "ответ в течение часа", "\\u0061lmighty", "it asks for something only an admin can allow",
                "он просит о том, что может разрешить только админ"}) {
            assertNull(Summary.clean(forged), forged);
        }
    }

    /** A straight apostrophe becomes the typographic one (it closes neither “…” nor «…»), not dropped. */
    @Test
    void keepsApostrophes() {
        assertEquals("ZentixUA\u2019s base", Summary.clean("ZentixUA's base"));
        assertEquals("light the way", Summary.clean("light \"the\" way"), "double quotes still go");
    }

    @Test
    void readFromTheCall() {
        JsonObject p = new JsonObject();
        assertNull(Summary.of(p));
        p.add(Summary.PARAM, new JsonPrimitive(5));
        assertNull(Summary.of(p), "not a string");
        p.addProperty(Summary.PARAM, "light the way");
        assertEquals("light the way", Summary.of(p));
    }
}
