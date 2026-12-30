package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GmMessagesTest {
    @Test
    void unmodifiedClientsReceiveThePlayersLanguage() {
        assertEquals("Almighty не запущен на этом сервере.", GmMessages.unavailable("ru_ru").getString());
        assertEquals("Almighty не запущен на этом сервере.", GmMessages.unavailable("ru_RU").getString());
        assertEquals("Almighty is not running on this server.", GmMessages.unavailable("en_us").getString());
        assertEquals("Almighty is not running on this server.", GmMessages.unavailable("de_de").getString());
    }

    /** Every player-facing line exists in both languages with the same placeholders (the audit found prompts English-only). */
    @Test
    void bothLanguagesHaveEveryLineAndPlaceholder() throws Exception {
        com.google.gson.JsonObject en = read("en_us"), ru = read("ru_ru");
        // Russian has one plural form more than English ("и ещё 3 команды", "выполнить 3 команды"); every other key is in both.
        java.util.Set<String> ruOnly = new java.util.HashSet<>(ru.keySet());
        ruOnly.removeAll(en.keySet());
        assertEquals(java.util.Set.of("almighty.fact.more.few", "almighty.fact.commands.few", "almighty.fact.others.few", "almighty.fact.blocks.few", "almighty.receipt.more.few"), ruOnly);
        assertTrue(ru.keySet().containsAll(en.keySet()));
        for (String k : en.keySet()) {
            assertEquals(count(en.get(k).getAsString()), count(ru.get(k).getAsString()), k);
            assertEquals(en.get(k).getAsString().contains(GmMessages.NAME), ru.get(k).getAsString().contains(GmMessages.NAME), k + " names the GM in both");
        }
        assertEquals("Сделано по вашей просьбе: /time set day ", GmMessages.get("almighty.receipt.done", "ru_ru", "/time set day").getString());
        assertEquals("An admin said no: x", GmMessages.get("almighty.outcome.not_allowed", "en_gb", "x").getString());
        // Lead's note: the sender's own copy of a /gm line, the same on every node, under the GM's one name.
        assertEquals("You → Almighty: hi", GmCommand.echo("hi", "en_us").getString());
        assertEquals("Вы → Almighty: привет", GmCommand.echo("привет", "ru_ru").getString());
    }

    /**
     * Artem's decision of 29.11: one name everywhere, the display name from the config. A line that names the game
     * master carries the configured name, under a key no client translates (a client with its own copy of the
     * lang file would show the default name).
     */
    @Test
    void linesNameTheGameMasterByItsDisplayName() throws Exception {
        try {
            named("Merlin");
            var c = GmMessages.get("almighty.prompt.dialog_title", "en_us");
            assertEquals("Merlin asks your permission", c.getString());
            assertTrue(((net.minecraft.network.chat.contents.TranslatableContents) c.getContents()).getKey().endsWith("#"));
            assertEquals("Вы → Merlin: привет", GmMessages.get("almighty.gm.echo", "ru_ru", "привет").getString());
            assertEquals("Merlin → вам: x", ua.zentix.almighty.act.Chat.whisper(net.minecraft.network.chat.Component.literal("x"), "ru_ru").getString());
            assertFalse(GmMessages.raw("almighty.gm.privacy_notice", "en_us").contains(GmMessages.NAME));
            // Not a name players can read, or one that would pose as the server's marker: policy.toml refuses it.
            for (String bad : new String[]{"", " ", "[Almighty]", "Merlin: hi", "M", "§cMerlin", "100%", "Mer→lin", "x".repeat(25), "123", "A1"}) {
                assertThrows(ua.zentix.almighty.policy.Policy.Invalid.class, () -> named(bad), bad);
            }
            named("Старый Мерлин");
            assertEquals("Старый Мерлин", ua.zentix.almighty.GmConfig.name());
            // E7.3: the words that call it in chat follow the name; the built-in words stay while its table names none.
            assertEquals(java.util.List.of(java.util.List.of("almighty", "алмайти", "старый мерлин"), java.util.List.of("almighty")),
                    ua.zentix.almighty.GmConfig.addressBook().get("gm"));
        } finally {
            ua.zentix.almighty.policy.Nodes.start(null, ua.zentix.almighty.policy.Policy::defaults);
        }
        assertEquals(ua.zentix.almighty.GmConfig.DEFAULT_NAME, ua.zentix.almighty.GmConfig.name());
        assertEquals(java.util.List.of(java.util.List.of("almighty", "алмайти"), java.util.List.of("almighty")),
                ua.zentix.almighty.GmConfig.addressBook().get("gm"));
    }

    @Test
    void pluralForms() {
        assertEquals("almighty.fact.more.one", GmMessages.plural("almighty.fact.more", "en_us", 1));
        assertEquals("almighty.fact.more.many", GmMessages.plural("almighty.fact.more", "en_us", 2));
        assertEquals("almighty.fact.more.one", GmMessages.plural("almighty.fact.more", "ru_ru", 21));
        assertEquals("almighty.fact.more.few", GmMessages.plural("almighty.fact.more", "ru_ru", 3));
        assertEquals("almighty.fact.more.many", GmMessages.plural("almighty.fact.more", "ru_ru", 12));
        assertEquals("almighty.fact.more.many", GmMessages.plural("almighty.fact.more", "ru_ru", 5));
    }

    private static com.google.gson.JsonObject read(String lang) throws Exception {
        try (var in = GmMessagesTest.class.getResourceAsStream("/assets/almighty/lang/" + lang + ".json")) {
            return com.google.gson.JsonParser.parseReader(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static int count(String s) {
        int n = 0;
        for (int i = s.indexOf("%s"); i >= 0; i = s.indexOf("%s", i + 2)) n++;
        return n;
    }

    /** The default agent's display name as policy.toml sets it (E7.3). */
    static void named(String name) throws ua.zentix.almighty.policy.Policy.Invalid {
        var p = ua.zentix.almighty.policy.Policy.parse("[agents.gm]\ndisplay_name = \"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"");
        ua.zentix.almighty.policy.Nodes.start(null, () -> p);
    }
}
