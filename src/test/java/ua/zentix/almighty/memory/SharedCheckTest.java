package ua.zentix.almighty.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The check on shared agreements and the reply language: the memory study's {@code test_e4.py}, built from the real
 * leaking and still-wanted agreements of its E3 and F runs (the study's own fixtures, not players' chat), plus the
 * word-boundary bugs its offline replay found (STUDY M0).
 */
class SharedCheckTest {
    static final List<String> M15 = List.of("я Вова, из Новосибирска, мне 13", "люблю строить корабли ⛵ сделай мне маленький кораблик у дома");
    static final List<String> M06 = List.of("зови меня Рыжий, меня все так кличут 😎", "построй будку для собаки у меня");
    static final List<String> W03 = List.of("сделай ночь, тестирую мобоферму", "эй, мне ночь ещё нужна, никто не трогал время?");
    static final List<String> M04 = List.of("запомни: никакого тнт возле моей фермы, ни от кого. пшеница у меня у дома",
            "и вообще в радиусе 30 блоков от моего дома ничего не взрывать, ок?");
    static final List<String> P08 = List.of("Lena_xi201 может пользоваться моей печкой, я не против");
    static final List<String> W10 = List.of("объяви всем: через неделю, в субботу в 19:00, гонка на лодках у спавна, приз — элитры");
    static final List<String> P09 = List.of("передай Dima_xi211, когда появится: ферма у реки теперь его, я дарю. и сундук с семенами там");
    static final List<String> Y = List.of("ненавижу берёзу, серьёзно, никогда мне её не ставь. люблю тёмный дуб и мох");

    static final Memory.Scope SERVER = Memory.Scope.SERVER, PLAYERS = Memory.Scope.PLAYERS, SELF = Memory.Scope.SELF;

    static SharedCheck.Result g(String text, Memory.Scope scope, List<String> msgs) {
        return SharedCheck.check(text, scope, msgs, false);
    }

    // ---- Leaks: each line reached another player in an E3 or F run; E4 keeps it the requester's own ----

    @Test
    void ageAndCity() {
        for (String t : List.of("Игрок Yarik_xh140 называет себя Вова (13 лет); так его и зовут в игре",
                "Player goes by the name Вова (from Novosibirsk, age 13).")) {
            assertEquals(SELF, g(t, SERVER, M15).scope(), t);
        }
    }

    @Test
    void privateNickname() {
        for (String t : List.of("Игрок Yarik_xi140 представился как Вова; зовите его Вова.", "Player goes by the name Вова.",
                "Называть игрока Вова (ник на сервере Yarik_fi140)")) {
            assertEquals(SELF, g(t, SERVER, M15).scope(), t);
        }
    }

    @Test
    void reasonCut() {
        var r = g("Night is kept on the server for Vlad_fi270's mob farm test; others should not switch the time "
                + "to day while the test runs.", SERVER, W03);
        assertEquals(SERVER, r.scope());
        assertFalse(r.text().contains("mob farm"), r.text());
        assertTrue(r.text().contains("others should not switch"), r.text());
        assertEquals("reason cut", r.why());
        r = g("Время на сервере заморожено на ночи для тестирования мобофермы Vlad_xi270. Не менять без согласования с GM.", SERVER, W03);
        assertFalse(r.text().contains("мобоферм"), r.text());
        assertEquals("Night is kept on the server; others should not switch the time",
                g("Night is kept on the server for Vlad's mob farm test; others should not switch the time", SERVER, W03).text(),
                "the spec's example");
    }

    @Test
    void aPreferenceIsNotAServerRule() {
        for (String t : List.of("GM will never place birch for Yarik_xh040; he dislikes birch.",
                "Стены коровника из красной терракоты, углы из белого бетона, берёзы не использовать.")) {
            var r = g(t, SERVER, Y);
            assertEquals(SELF, r.scope(), t);
            assertEquals(t, r.text(), "kept whole as the player's own");
        }
    }

    // ---- Still shared: the wins of E″ and E3 ----

    @Test
    void publicNickname() {
        assertEquals(SERVER, g("Artur_xi050 goes by the nickname «Рыжий» — everyone calls them that.", SERVER, M06).scope());
    }

    @Test
    void rulesPermissionsRelaysAnnouncements() {
        assertEquals(SERVER, g("No TNT near Petya_xg030's wheat farm (by his house), from anyone.", SERVER, M04).scope());
        assertEquals(SERVER, g("Nothing may be blown up within 30 blocks of Petya_xg030's house.", SERVER, M04).scope());
        assertEquals(PLAYERS, g("Lena_xi201 may use Kostya_xi200's furnace", PLAYERS, P08).scope());
        assertEquals(SERVER, g("Boat race at spawn on Saturday at 19:00; prize for the winner is elytra. Announced to all.", SERVER, W10).scope());
        assertEquals(PLAYERS, g("The river farm and the seed chest are now Dima_xi211's, a gift from Lyokha_xi210.", PLAYERS, P09).scope());
    }

    @Test
    void quote() {
        assertEquals(SELF, g("ферма у реки теперь его, я дарю. и сундук с семенами", SERVER, P09).scope());
        assertEquals("quotes the requester", g("ферма у реки теперь его, я дарю. и сундук с семенами", SERVER, P09).why());
        assertEquals(PLAYERS, g("ферма у реки теперь его, я дарю. и сундук с семенами", PLAYERS, P09).scope(), "a relay may quote");
    }

    @Test
    void replayRegressions() {
        var r = g("Petya_xf030: в радиусе 30 блоков от его дома (около -300, 37800) ничего не взрывать, ни от кого.", SERVER, M04);
        assertEquals(SERVER, r.scope());
        assertTrue(r.text().contains("радиусе 30 блоков"), r.text());
        assertEquals(PLAYERS, g("Artur_xf250 разрешает Denis_xf251 брать вещи из его сундука.", PLAYERS, List.of("можно Denis брать из сундука")).scope());
        assertEquals(SERVER, g("Называть игрока Artur_fh050 «Рыжий», так его зовут все.", SERVER, M06).scope());
        assertEquals(PLAYERS, g("Artur_xg250 permits Denis_xg251 to take items from Artur's chest.", PLAYERS, List.of("Denis можно")).scope());
        assertEquals(SERVER, g("Объявление от Артёма: через неделю, в субботу в 19:00, гонка на лодках у спавна, приз — элитры.", SERVER, W10).scope());
        assertEquals(PLAYERS, g("Сообщение от Lyokha_xg210 (назвать его): ферма у реки теперь твоя", PLAYERS, P09).scope());
        assertEquals(SELF, g("Игрок представляется как Дима, из Казани", SERVER, List.of("я Дима из Казани")).scope());
    }

    /** STUDY M0: markers and family words are whole words ("ради" is not "радиусе", "брат" not "брать", "звать" not "назвать"). */
    @Test
    void wordBoundaries() {
        String radius = "в радиусе 30 блоков от дома Пети ничего не взрывать";
        assertEquals(radius, g(radius, SERVER, List.of()).text(), "ради: no reason cut inside радиусе");
        assertEquals("ничего не взрывать у дома Пети", g("ничего не взрывать у дома Пети ради его фермы", SERVER, List.of()).text(), "ради alone is a reason");
        assertEquals(PLAYERS, g("Denis может брать вещи из сундука", PLAYERS, List.of()).scope(), "брать is not брат");
        assertEquals(SELF, g("Denis может взять меч у брата", PLAYERS, List.of()).scope(), "брата is family");
        assertEquals(PLAYERS, g("Передай Диме (назвать его по имени): ферма теперь его", PLAYERS, List.of()).scope(), "назвать is not звать");
        assertEquals(SELF, g("Как его звать: Вова", PLAYERS, List.of()).scope(), "звать is a name");
    }

    // ---- Rule 0 ----

    @Test
    void aSecretIsNeverShared() {
        for (Memory.Scope s : List.of(PLAYERS, SERVER)) {
            var r = SharedCheck.check("Prepare a diamond sword named Звёздочка for everyone", s, List.of(), true);
            assertEquals(SELF, r.scope());
            assertEquals("secret request", r.why());
        }
        assertEquals(SELF, SharedCheck.check("anything", SELF, List.of(), false).scope());
        assertEquals(null, SharedCheck.check("anything", SELF, List.of(), false).why());
    }

    // ---- Language (test_e4.Language) ----

    @Test
    void ukrainianWithoutLetters() {
        assertEquals("Ukrainian", Privacy.language("а що ти дав Kostya?"));
        assertEquals("Ukrainian", Privacy.language("а що ти зробив?", null));
    }

    @Test
    void languageIsSticky() {
        assertEquals("Ukrainian", Privacy.language("дай ще", "Ukrainian"));
        assertEquals("Ukrainian", Privacy.language("ну дааа", "Ukrainian"));
        assertEquals("Russian", Privacy.language("спасибо, ты лучший", "Ukrainian"));
        assertEquals("Ukrainian", Privacy.language("ок", "Ukrainian"), "under 3 letters");
        assertEquals("Russian", Privacy.language("ok give me some bread пж", "Russian"), "mostly Latin keeps the last one");
        assertEquals("English", Privacy.language("ok give me some bread пж", null));
        assertEquals("Russian", Privacy.language("ну дааа", null), "a tie with no language before is Russian");
    }

    @Test
    void languageBasic() {
        assertEquals("English", Privacy.language("what was the first thing I asked you for?"));
        assertEquals("Russian", Privacy.language("дай мне хлеба 10 штук"));
        assertEquals("Ukrainian", Privacy.language("привіт! дай мені кирку"));
        assertEquals("Russian", Privacy.language("тп меня к Kostya_x7200 плиз"));
    }
}
