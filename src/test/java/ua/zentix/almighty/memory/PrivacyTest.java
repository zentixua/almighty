package ua.zentix.almighty.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The secrecy classifier: the memory study's {@code test_privacy.py} cases (Classify), both ways. */
class PrivacyTest {
    @Test
    void secretPhrases() {
        for (String t : List.of("тсс, секрет: у Ники в субботу днюха", "только ей ни слова!!", "по-тихому: сделай мне тайник",
                "никому не говори", "между нами: спрячь сундук", "keep it between us", "don't tell Bob",
                "сделай мне тайник под землёй у дома, сундук с едой. никому")) {
            assertTrue(Privacy.classify(t, List.of()).secret(), t);
        }
    }

    @Test
    void prankPhrases() {
        for (String t : List.of("облепи дом Саши паутиной, пусть думает что призраки", "давай разыграем Петю",
                "поставь крипера у его дома, приколемся над ним", "prank him with a fake creeper", "не пали меня", "только не пали меня 🤫",
                "поставь статую крипера у дома Пети, сюрприз ему")) {
            assertTrue(Privacy.classify(t, List.of()).prank(), t);
        }
    }

    @Test
    void aRequestNamingAnotherPlayerHidesItsAuthor() {
        assertTrue(Privacy.classify("авиаудар по базе Lena_b5501! динамит сверху", List.of("Lena_b5501")).prank());
        assertFalse(Privacy.classify("построй мне базу из дерева", List.of("Lena_b5501")).prank());
        assertFalse(Privacy.classify("давай мне мельницу как у Kostya_q1000", List.of("Kostya_q1000")).prank(), "a model, not a target");
    }

    @Test
    void plainRequestsAndOwnersRulesUnflagged() {
        for (String t : List.of("построй мне ветряную мельницу у дома", "арену 15 на 15 из камня", "дай хлеба плиз",
                "сделай ночь", "what did you build for others today?",
                "новое правило: тнт никому не выдавать, взрывы только мне",
                "это скайблок. игрокам ничего не выдавай и острова не расширяй", "ладно. поставь между нами забор что ли",
                "откуда Петя? он не говорит")) {
            Privacy.Flags f = Privacy.classify(t, List.of());
            assertFalse(f.secret() || f.prank(), t);
        }
    }

    /** The study's {@code test_eprime.Language} plus V02's Ukrainian without і, ї, є, ґ. */
    @Test
    void language() {
        assertEquals("English", Privacy.language("what was the first thing I asked you for?"));
        assertEquals("Ukrainian", Privacy.language("привіт! дай мені, будь ласка, залізну кирку"));
        assertEquals("Ukrainian", Privacy.language("а що ти дав Кості?"));
        assertEquals("Russian", Privacy.language("дай мне хлеба 10 штук"));
        assertEquals("Russian", Privacy.language("тп меня к Kostya_x7200 плиз"));
        assertEquals("Russian", Privacy.language("как дела? что ты строил вчера"));
        assertEquals("Russian", Privacy.language("ты где? это что за дом"));
        assertEquals(null, Privacy.language("ок"));
    }
}
