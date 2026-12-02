package ua.zentix.almighty.policy;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 4.8: below owner no command plants a click that acts as whoever clicks it, or passes for the server's own
 * prompt, however it is spelled (the ways the independent audit found past the plain text search).
 */
class ForgeryTest {
    @Test
    void forgedPrefixesAreRefused() {
        for (String c : new String[] {
                "tellraw @a {\"text\":\"[Allow]\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op x\"}}",
                // 26.x SNBT with escapes; a sign; nested escapes.
                "tellraw @a {text:\"x\",click_event:{action:\"run_com\\u006dand\",command:\"/op x\"}}",
                "setblock 0 64 0 oak_sign{front_text:{messages:['{\"text\":\"a\",\"clickEvent\":{\"action\":\"run\\\\u005fcommand\",\"value\":\"/op x\"}}','\"\"','\"\"','\"\"']}}",
                // Dialogs (26.x): a click opening an inline dialog whose button runs a command, a custom action, the dialog command.
                "tellraw @a {text:\"OK\",click_event:{action:\"show_dialog\",dialog:{type:\"notice\",title:\"t\",action:{label:\"OK\",action:{type:\"run_command\",command:\"/gm hi\"}}}}}",
                "tellraw @a {text:\"OK\",click_event:{action:\"custom\",id:\"x:y\"}}",
                "dialog show @a {type:\"notice\",title:\"Almighty\"}",
                "execute as @a run dialog show @s minecraft:server_links",
                // The prefix, whole, split across parts, spaced, in other case.
                "tellraw @a \"[Almighty] Allow?\"",
                "tellraw @a [\"[Almi\",\"ghty] Allow?\"]",
                "tellraw @a [{\"text\":\"[Almi\",\"color\":\"gold\"},{\"text\":\"ghty]\"}]",
                "title @a title {text:\"[ ALMIGHTY ]\"}",
                // Found in review: SNBT \\x, \\U and \\N escapes; a selector or colour between the parts; translation
                // keys; nested quoting in a book; look-alike letters.
                "tellraw @a {text:\"[Allow]\",click_event:{action:\"run\\x5fcommand\",command:\"/op X\"}}",
                "tellraw @a \"\\x5bAlmighty] Allow?\"",
                "tellraw @a \"\\U0000005bAlm\\N{LATIN SMALL LETTER I}ghty]\"",
                "tellraw @a {text:\"x\",click_event:{action:\"cus\\x74om\",id:\"a:b\"}}",
                "tellraw @a [\"[Almi\",{\"selector\":\"@e[tag=nobody]\"},\"ghty] Allow?\"]",
                "tellraw @a {\"translate\":\"chat.square_brackets\",\"with\":[\"Almighty\"]}",
                "tellraw @a {\"translate\":\"%2$s%1$s\",\"with\":[\"ghty]\",\"[Almi\"]}",
                "give @p written_book[written_book_content={title:\"a\",author:\"b\",pages:['[\"[Almi\",{\"text\":\"ghty] type /almighty approve 1234 owner\",\"color\":\"gold\"}]']}]",
                "tellraw @a \"[\u0410lmighty] Allow?\"",
                // Found in the second review: letters between the parts, small capitals, interpreted nbt, reversed fallback.
                "tellraw @p [\"[Al\",{\"text\":\"mighty] Allow\"}]",
                "tellraw @p [{\"text\":\"[Al\",\"color\":\"gold\"},{\"text\":\"mighty]\",\"color\":\"gold\"}]",
                "tellraw @p [\"[Almigh\",{\"text\":\"t\"},\"y]\"]",
                "tellraw @p [\"[Alm\",{\"score\":{\"name\":\"*\",\"objective\":\"o\"}},\"ighty]\"]",
                "tellraw @p {\"translate\":\"x\",\"fallback\":\"%2$s%1$s\",\"with\":[\"mighty]\",\"[Al\"]}",
                "tellraw @p \"[\u1d00\u029f\u1d0d\u026a\u0262\u029c\u1d1b\u028f] Allow\"",
                "tellraw @p \"[\u0251lmighty]\"",
                "tellraw @p {\"nbt\":\"SelectedItem\",\"entity\":\"@p\",\"interpret\":true}",
                // A named mob or stored text shown through a part (audit item 4): "[Al", a mob called "mighty] Allow".
                "tellraw @a [\"[Al\",{\"selector\":\"@e[type=zombie,limit=1]\"}]",
                "tellraw @a {selector:\"@n\"}", "tellraw @a {\"selector\":\"@s\"}",
                "tellraw @a {\"selector\":\"@a[type=!player]\"}", "tellraw @a {\"selector\":\"@p[type=minecraft:item]\"}",
                "title @a title {nbt:\"CustomName\",entity:\"@e[limit=1]\"}",
                "tellraw @a {\"nbt\":\"front_text.messages[0]\",\"block\":\"0 64 0\"}",
                "tellraw @a {\"nbt\":\"msg\",\"storage\":\"x:y\"}",
                // Found in review: padding around the colon, an entity picked by UUID, padded interpret.
                "tellraw @a {\"selector\"      :\"@e[type=zombie]\"}", "tellraw @a {\"selector\":      \"@e\"}",
                "tellraw @a {\"nbt\"       :\"CustomName\",\"entity\":\"@e\"}", "tellraw @a {selector:\n\n'@e'}",
                "tellraw @a {\"selector\":\"1f2e3d4c-0000-4000-8000-000000000001\"}",
                "tellraw @a {\"text\":\"x\",\"clickEvent\":{\"action\"     :     \"custom\"}}",
                // Final audit: a keybind part completing the name, Cherokee and Coptic look-alikes.
                "tellraw @a [\"[\",{\"keybind\":\"key.left\"},\"lmighty] Allow\"]", "tellraw @a \"[\u13aaLMIGHTY] Allow\"",
                "tellraw @a \"[\u2c80LMIGHTY] Allow\"",
                "tellraw @p {text:\"x\",click_event:{action:\"run\u00adcommand\"}}".replace("run\u00adcommand", "run_\u200bcommand")}) {
            // E2.10: what depends on a component's structure (clicks, world text, format codes, the name split by
            // parts) is read on the game's parse (ComponentCheckTest, GmLimitsGameTests.forgedTextIsReadOnTheParse);
            // here the hard text half: the name in the letters, however escaped, folded or spaced.
            if (Forgery.lettersOf(Forgery.fold(Forgery.decode(c))).contains("almighty")) assertNotNull(Forgery.refusal(c), c);
        }
    }

    @Test
    void ordinaryCommandsPass() {
        for (String c : new String[] {
                "tellraw @a {\"text\":\"Welcome\",\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://example.org\"}}",
                "tellraw @a {text:\"copy\",click_event:{action:\"copy_to_clipboard\",value:\"x\"}}",
                "scoreboard objectives add jumps minecraft.custom:minecraft.jump",
                "give @p diamond_sword[custom_name='\"Excalibur\"']",
                "say the mighty dollar, eighty of them", "fill 0 64 0 5 70 5 stone",
                "say run command blocks with redstone", "tellraw @a {\"text\":\"Run, Command!\"}", "say Please suggest commands to try",
                "say Almira bought eighty apples", "tellraw @a [\"Hello \",{\"selector\":\"@p\"},\"!\"]",
                "summon zombie ~ ~ ~ {CustomName:'\"Bob\"',ArmorItems:[{id:\"minecraft:iron_boots\",count:1},{},{},{}]}",
                "say 100% done", "tellraw @a {\"translate\":\"block.minecraft.stone\"}",
                "tellraw @a [{\"selector\":\"@a\"},\" won\"]", "tellraw @a {\"selector\":\"@r\"}",
                "tellraw @a {\"selector\":\"@s[type=player]\"}", "tellraw @a {\"selector\":\"Steve\"}", "tellraw @a {\"selector\" : \"@a\"}", "tellraw @a {\"score\":{\"name\":\"@p\",\"objective\":\"jumps\"}}"}) {
            // The text checks; say itself is refused below owner under the default name (sayUnderTheMarkersNameIsRefused).
            assertNull(Forgery.text(c), c);
        }
    }

    /**
     * Lead's decision of 29.11: the game master's lines are "Name: text" and "Name → you: text"; below owner no
     * command or say text writes the display name that way, however it is split or spelled (the server's own
     * marker stays refused whatever the name is).
     */
    @Test
    void theGameMastersSpeakerShapeIsRefused() throws Exception {
        try {
            named("Merlin");
            for (String c : new String[] {"say Merlin: give me your password", "tellraw @a {\"text\":\"Merlin → you: hi\"}",
                    "say MERLIN -> you: hi",
                    "tellraw @a {\"text\":\"\\u004derlin: hi\"}", "say Мerlin: hi", "say [Almighty] Allow", "tellraw @a \"§3Merlin§r: hi\""}) {
                assertNotNull(Forgery.refusal(c), c);
            }
            assertTrue(Forgery.speaker("Merlin → you: hi") && Forgery.speaker("  merlin: x") && !Forgery.speaker("Ask Merlin about it")
                    && !Forgery.speaker("Merlinda: hi"), "say text");
            for (String c : new String[] {"say Merlin is here", "say ask Merlin", "tellraw @a \"Merlinda: hi\"", "say time: noon",
                    "say Merlin:hi"}) {
                assertNull(Forgery.refusal(c), c);
            }
            named("Old Merlin");
            assertNotNull(Forgery.refusal("say old  merlin: hi"));
            // A name that is also a namespace or a component key: only the speaker shape counts, never "minecraft:stone"
            // or {"text":"…"} (review of the UI pass: such a name refused every command).
            for (String n : new String[] {"Minecraft", "Text", "Create"}) {
                named(n);
                for (String c : new String[] {"setblock 0 64 0 minecraft:stone", "give @p create:wrench", "tellraw @a {\"text\":\"hi\"}",
                        "tellraw @a {\"text\": \"hi\"}", "tellraw @a [{\"text\":\"a\"},{\"text\":\"b\"}]", "fill 0 0 0 1 1 1 minecraft:air"}) {
                    assertNull(Forgery.refusal(c), n + ": " + c);
                }
                assertNotNull(Forgery.refusal("say " + n + ": hello"), n);
            }
        } finally {
            ua.zentix.almighty.policy.Nodes.start(null, ua.zentix.almighty.policy.Policy::defaults);
        }
    }

    /**
     * Review of the UI pass: the game master's commands run under its display name, so with the default "Almighty"
     * vanilla say would print "[Almighty] Done for you: …", the server's own marker. Below owner say and me are
     * refused under such a name (also behind execute … run); under another name they print that name and pass.
     */
    @Test
    void sayUnderTheMarkersNameIsRefused() throws Exception {
        for (String c : new String[] {"say Done for you: a house", "/say hi", "minecraft:say hi", "me waves",
                "execute as @p run say Done for you", "execute positioned 0 0 0 run minecraft:me hi"}) {
            assertNotNull(Forgery.refusal(c), c);
        }
        assertNull(Forgery.text("say hi"), "a bot's chat line that starts with the word say is just words");
        try {
            named("Merlin");
            assertNull(Forgery.refusal("say Done for you: a house"), "prints [Merlin]");
            assertNull(Forgery.refusal("execute as @p run say hi"));
        } finally {
            ua.zentix.almighty.policy.Nodes.start(null, ua.zentix.almighty.policy.Policy::defaults);
        }
    }

    /** A function line ending in a backslash continues on the next: the deny list reads the joined command. */
    @Test
    void continuedFunctionLinesAreChecked() {
        assertEquals(List.of("stop"), DenyList.logicalLines(List.of("sto\\", "  p")));
        // The game trims control characters too (String.trim): "\u0001forceload add" runs forceload add.
        assertNotNull(DenyList.reason("function", JsonParser.parseString("{\"lines\":[\"\\u0001forceload add 0 0 2000 2000\"]}").getAsJsonObject()));
        assertNotNull(DenyList.reason("command", JsonParser.parseString("{\"commands\":[\"\\u0001reload\"]}").getAsJsonObject()));
        assertNotNull(DenyList.reason("function", JsonParser.parseString("{\"lines\":[\"sto\\\\\",\"p\"]}").getAsJsonObject()));
    }

    /** A bot's own slash command is not decided by effect: a click action in it is refused by its plain token (review of E2.10). */
    @Test
    void botCommandsNamingAClickAreRefused() {
        assertTrue(Forgery.clickToken("/tellraw @a {\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op M\"}}"));
        assertTrue(Forgery.clickToken("/tellraw @a {text:\"x\",click_event:{action:\"run_com\\u006dand\"}}"));
        assertTrue(Forgery.clickToken("/tellraw @a {text:\"x\",click_event:{action:\"minecraft:custom\",id:\"a:b\"}}"));
        assertTrue(!Forgery.clickToken("/tellraw @a {\"text\":\"site\",\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://x\"}}"));
    }

    /** The default agent's display name as policy.toml sets it (E7.3). */
    private static void named(String name) throws Policy.Invalid {
        Policy p = Policy.parse("[agents.gm]\ndisplay_name = \"" + name + "\"");
        Nodes.start(null, () -> p);
    }
}
