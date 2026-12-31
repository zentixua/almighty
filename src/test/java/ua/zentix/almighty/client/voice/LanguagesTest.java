package ua.zentix.almighty.client.voice;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What is known of a player's languages weighs on a doubtful short line and never shuts a language out. */
class LanguagesTest {
    static Hearing heard(String text, String language, double logprob) {
        Hearing h = new Hearing();
        h.committed(text);
        h.details(text, language, logprob * text.split(" ").length, text.split(" ").length);
        return h;
    }

    @Test
    void namesOfOneLanguageAreOneCode() {
        assertEquals("ru", Languages.code("ru_ru"));
        assertEquals("ru", Languages.code("rus"));
        assertEquals("uk", Languages.code("uk"));
        assertEquals("yue", Languages.code("yue"), "a language of three letters only");
        assertEquals("he", Languages.code("heb"));
        assertEquals("id", Languages.code("ind"));
        assertEquals(null, Languages.code(""));
        assertEquals(Set.of("he"), new Languages("").known("he_il", "enws", "lol_us", ""), "the game's joke languages are none");
    }

    @Test
    void aLanguageIsKnownFromTheSettingsAtOnceAndFromLinesAfterTwo() {
        Languages l = new Languages("");
        assertEquals(Set.of("en"), l.known("en_us", "en"));
        l.learn(List.of("ja"));
        assertEquals(Set.of("en"), l.known("en_us"), "one line may be a misheard one");
        l.learn(List.of("ru"));
        l.learn(List.of("ru"));
        assertEquals(List.of("ru", "en"), List.copyOf(l.known("en_us")), "what was heard leads");
        assertEquals(l.known("en_us"), new Languages(l.heard()).known("en_us"), "kept over a restart");
        for (int i = 0; i < Languages.REMEMBERED; i++) l.learn(List.of("de"));
        assertEquals(Set.of("de"), l.known(), "old lines are forgotten");
    }

    @Test
    void onlyAShortLineInAnUnexpectedLanguageIsDoubtful() {
        Set<String> known = Set.of("ru", "en");
        assertTrue(Languages.doubtful(heard("こんにちは", "ja", -3), 2, known));
        assertTrue(Languages.doubtful(heard("Привіт", "ukr", -3), 2, known), "the same letters, another language");
        assertFalse(Languages.doubtful(heard("Привет", "rus", -3), 2, known));
        assertFalse(Languages.doubtful(heard("こんにちは", "ja", -3), Languages.SHORT_SECONDS + 1, known), "speech enough");
        assertFalse(Languages.doubtful(heard("こんにちは", "ja", -3), 2, Set.of()), "nothing to weigh it by");
    }

    /** The provider tells no language for a word or two: then the letters speak. */
    @Test
    void aLineOfUntoldLanguageIsJudgedByItsLetters() {
        Set<String> known = Set.of("ru", "en");
        assertTrue(Languages.doubtful(heard("مرحبا", null, -3), 1, known));
        assertFalse(Languages.doubtful(heard("Стоп!", null, -3), 1, known));
        assertFalse(Languages.doubtful(heard("Stop 5", null, -3), 1, known));
        assertFalse(Languages.doubtful(heard("はい、止めて", null, -3), 1, Set.of("ja")), "a language of several scripts");
        assertFalse(Languages.doubtful(heard("مرحبا", null, Double.NaN), 1, known), "a second reading could not win");
    }

    @Test
    void theSurerReadingWins() {
        Hearing free = heard("こんにちは", "ja", -6);
        Hearing known = heard("Привет", "ru", -2);
        assertSame(known, Languages.better(free, known));
        Hearing nonsense = heard("Кони чего", "ru", -14);
        assertSame(free, Languages.better(free, nonsense), "somebody who really speaks it is heard");
        assertEquals("Привет ведущий построй дом", Languages.better(heard("こ", "ja", -3), heard("Привет ведущий построй дом", "ru", -2)).text(), "by the word: a longer reading is not less sure");
        assertSame(free, Languages.better(free, new Hearing()), "nothing heard the second time");
        assertSame(free, Languages.better(free, heard("Привет", "ru", Double.NaN)), "probability not told");
    }
}
