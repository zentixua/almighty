package ua.zentix.almighty.client.voice;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The list of languages a player likely speaks, from tags as each system and the game write them. */
class SpokenLanguagesTest {
    private static String list(String... tags) {
        return SpokenLanguages.list(List.of(tags), "en_us");
    }

    /** One language however it is written, the first the main one. */
    @Test
    void eachOnceInItsShortestCode() {
        assertEquals("ru,en,uk", list("ru-RU", "eng", "rus", "uk", "en_us"));
        assertEquals("sr", list("sr-Latn-RS", "srp"));
        assertEquals("he,id,fil", list("iw_IL", "in", "fil-PH"), "old codes are today's, and a language without two letters keeps three");
    }

    /** A system that tells no layouts leaves the computer's language and the game's. */
    @Test
    void withoutLayouts() {
        assertEquals("ru,en", list("ru-RU", "en_us"));
        assertEquals("en,de", list("en-US", "de_de"));
    }

    /** What every untouched computer and game say shuts nobody's language out. */
    @Test
    void theDefaultAloneSaysNothing() {
        assertEquals("auto", list("en-US", "en-GB", "eng", "en_us"));
        assertEquals("auto", list("en", "en_us"));
        assertEquals("auto", list());
    }

    /** The game's joke languages and what is no language at all are left out. */
    @Test
    void onlyLanguagesComputersAreSetIn() {
        assertEquals("de", list("de-DE", "lol_us", "tlh_aa", "qya_aa", "enws", "und", "", "&x=1"));
        assertEquals("auto", list("en-US", "en_ud"));
    }

    /** What the player wrote goes before the computer's. */
    @Test
    void theirOwnSettingWins() {
        assertTrue(VoiceController.named("ru, en"));
        assertFalse(VoiceController.named(""));
        assertFalse(VoiceController.named(" AUTO "));
    }
}
