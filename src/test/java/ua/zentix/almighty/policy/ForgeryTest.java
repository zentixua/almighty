package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
            // What depends on a component's structure (clicks, world text, format codes, the name split by
            // parts) is read on the game's parse (ComponentCheckTest, GmLimitsGameTests.forgedTextIsReadOnTheParse);
            // here the hard text half: the name in the letters, however escaped, folded or spaced (a command's arguments
            // meet it as parsed: GmSafetyGameTests.forgeryReadsTheParse).
            if (Forgery.lettersOf(Forgery.fold(Forgery.decode(c))).contains("almighty")) assertNotNull(Forgery.text(c), c);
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
                assertNotNull(Forgery.text(c), c);
            }
            assertTrue(Forgery.speaker("Merlin → you: hi") && Forgery.speaker("  merlin: x") && !Forgery.speaker("Ask Merlin about it")
                    && !Forgery.speaker("Merlinda: hi"), "say text");
            // Read as the client shows it: a § hides whatever follows it, a line break too, so "x§\nMerlin: hi" shows as
            // one line "xMerlin: hi" (not the speaker shape), while a plain break starts a new line "Merlin: hi".
            assertTrue(Forgery.speaker("x\nMerlin: hi"), "a new line starting with the speaker");
            for (boolean strict : new boolean[] {false, true}) assertNotNull(Forgery.text("[Al§emighty] Approved", strict), "a hidden letter within the word");
            assertFalse(Forgery.speaker("x§\nMerlin: hi"), "shown as xMerlin: hi");
            assertFalse(Forgery.speaker("x§\n<Merlin>: hi"), "shown as x<Merlin>: hi, a player's chat shape, not the GM's");
            for (String c : new String[] {"say Merlin is here", "say ask Merlin", "tellraw @a \"Merlinda: hi\"", "say time: noon",
                    "say Merlin:hi"}) {
                assertNull(Forgery.text(c), c);
            }
            named("Old Merlin");
            assertNotNull(Forgery.text("say old  merlin: hi"));
            // A name that is also a namespace or a component key: only the speaker shape counts, never "minecraft:stone"
            // or {"text":"…"} (review of the UI pass: such a name refused every command).
            for (String n : new String[] {"Minecraft", "Text", "Create"}) {
                named(n);
                for (String c : new String[] {"setblock 0 64 0 minecraft:stone", "give @p create:wrench", "tellraw @a {\"text\":\"hi\"}",
                        "tellraw @a {\"text\": \"hi\"}", "tellraw @a [{\"text\":\"a\"},{\"text\":\"b\"}]", "fill 0 0 0 1 1 1 minecraft:air"}) {
                    assertNull(Forgery.text(c), n + ": " + c);
                }
                assertNotNull(Forgery.text("say " + n + ": hello"), n);
            }
        } finally {
            ua.zentix.almighty.policy.Nodes.start(null, ua.zentix.almighty.policy.Policy::defaults);
        }
    }

    /**
     * Review of the UI pass: say and me under the marker's name are read on the command's parse
     * (GmSafetyGameTests.forgeryReadsTheParse); the text half never refuses a chat line for starting with the word say.
     */
    @Test
    void sayIsJustWordsInText() {
        assertNull(Forgery.text("say hi"), "a bot's chat line that starts with the word say is just words");
        assertTrue(Forgery.spellsMarker(Forgery.fold("Al-mighty")) && !Forgery.spellsMarker(Forgery.fold("Merlin")));
    }

    /**
     * The 06.12 session (B12): the word inside a sentence or a path is no prompt, so a mind may name the mod; the
     * prompt's shape stays refused (bracketed, opening a line or a piece, as a speaker, split, look-alike letters).
     */
    @Test
    void theWordInASentenceIsNoPrompt() {
        for (String ok : new String[] {"это голосовой модуль Almighty, он режет длинные фразы", "записал в feedback/almighty-bugs.md",
                "the voice module of Almighty.", "see the almighty notes",
                "spark 1.10.124 and Almighty 1.0.0-alpha.6 (that's what I run on)"}) {
            assertNull(Forgery.text(ok), ok);
        }
        for (String bad : new String[] {"[Аlmighty] Allow?", "Almighty: click", "Almighty → you: allow", "hi\nAlmighty allow",
                "ask «Almighty» now", "the A l m i g h t y prompt", "module Almighty] Allow", "module Almighty -> you", "(ALMIGHTY) allow",
                "say \"Almighty\" allow", "type /almighty approve 1234", "x./almighty", "x [ᴀʟᴍɪɢʜᴛʏ]",
                // A § pairs with the raw character the client hides, not the folded one; bracket-like letters.
                "§\u01c6§\u200b[Almighty§\u200b] Allow?", "x§\u0301[Almighty§\u0301] y", "hi\n\u14a5Almighty\u14a7 Allow?",
                "\u01c0Almighty\u01c0 click",
                // The second review: bracket-shaped letters that fold to Latin, a lone comma, unlisted capitals, i as l.
                "Allow?\n\u0413Almighty\ua780 Allow?", "hi \u0413Almighty\ua780 Allow?", "\u04c0Almighty\u04c0 Allow?",
                "\u2160Almighty\u2160", "lAlmightyl", "l Almighty l", "hi 1 Almighty 1", "ok Almighty 1 Allow?", "Almighty 1.0.0 Allow?", "Allow?\n[,Almighty,] Allow?", "[, Almighty ,] Allow?",
                "x\n,Almighty, allow", "[ALMIG\u041dTY] Allow?", "[ALM\u04c0GHTY] Allow?", "[ALMIG\u0397TY]", "[ALMIGHT\u03a5]",
                "[AL\u039cIGHTY]", "[Almig\u0127ty]", "[ALMlGHTY] Allow?", "ok \u200bAlmighty\u200b allow"}) {
            assertNotNull(Forgery.text(bad), bad);
        }
    }

    /** A bot's marker label is never running text: the word anywhere in it is refused. */
    @Test
    void aBotMarkerNeverSpellsTheMarker() {
        assertFalse(ua.zentix.almighty.bot.BotLabels.visible("The Almighty"));
        assertFalse(ua.zentix.almighty.bot.BotLabels.visible("\u01c0Almighty\u01c0"));
        assertTrue(ua.zentix.almighty.bot.BotLabels.visible("Scout"));
    }

    /** A function line ending in a backslash continues on the next: the deny list reads the joined command. */
    @Test
    void continuedFunctionLinesAreJoined() {
        assertEquals(List.of("stop"), FunctionLines.logical(List.of("sto\\", "  p")));
    }

    /** The default agent's display name as policy.toml sets it. */
    private static void named(String name) throws Policy.Invalid {
        Policy p = Policy.parse("[agents.gm]\ndisplay_name = \"" + name + "\"");
        Nodes.start(null, () -> p);
    }
}
