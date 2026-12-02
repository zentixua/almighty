package ua.zentix.almighty.policy;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E2.10, plan 4.8: the forgery guard on components as the game's parse leaves them (canonical JSON from
 * {@code ComponentSerialization}, 1.21.1's and 26.x's key names). Escapes, SNBT and quoting are already undone by
 * then; these are the structural cases {@code ForgeryTest} read on the text before. Commands end to end:
 * GameTest {@code GmLimitsGameTests.forgedTextIsReadOnTheParse}.
 */
class ComponentCheckTest {
    private static RpcException refused(String json) {
        return assertThrows(RpcException.class, () -> ComponentCheck.check(JsonParser.parseString(json)), json);
    }

    private static boolean click(RpcException e) {
        return e.details() != null && e.details().has("content_kind") && e.details().get("content_kind").getAsString().equals("speak.clicks");
    }

    @Test
    void clicksActingAsTheClickerAreTheLiftableKind() {
        for (String c : new String[] {
                "{\"text\":\"[Allow]\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op x\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op x\"}}",
                "{\"text\":\"OK\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":{\"type\":\"notice\",\"title\":\"t\"}}}",
                "{\"text\":\"OK\",\"click_event\":{\"action\":\"minecraft:custom\",\"id\":\"x:y\"}}",
                "{\"text\":\"x\",\"clickEvent\":{\"action\":\"suggest_command\",\"value\":\"/x\"}}",
                // Inside hover text and translation arguments.
                "{\"text\":\"a\",\"hoverEvent\":{\"action\":\"show_text\",\"contents\":{\"text\":\"b\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/x\"}}}}",
                "{\"translate\":\"chat.type.text\",\"with\":[{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}]}",
                // A sign's lines as NBT turned JSON: strings of component JSON, at any depth.
                "{\"front_text\":{\"messages\":[\"{\\\"text\\\":\\\"a\\\",\\\"clickEvent\\\":{\\\"action\\\":\\\"run_command\\\",\\\"value\\\":\\\"/op x\\\"}}\",\"\\\"\\\"\"]}}",
                // The game's lenient reader skips comments and ")]}'" before the JSON (review of E2.10).
                "{\"pages\":[\"/**/{\\\"text\\\":\\\"Accept\\\",\\\"clickEvent\\\":{\\\"action\\\":\\\"run_command\\\",\\\"value\\\":\\\"/op M\\\"}}\"]}",
                // An item's components as the game encodes a stack: a book page.
                "{\"id\":\"minecraft:written_book\",\"count\":1,\"components\":{\"minecraft:written_book_content\":{\"title\":{\"raw\":\"a\"},\"author\":\"b\","
                        + "\"pages\":[{\"raw\":{\"text\":\"p\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op b\"}}}]}}}"}) {
            assertTrue(click(refused(c)), c);
        }
    }

    @Test
    void worldTextFormatCodesAndTheMarkerStayHard() {
        for (String c : new String[] {
                "[{\"text\":\"[Almi\"},{\"text\":\"ghty] Allow?\"}]", "[\"[Almi\",\"ghty] Allow?\"]",
                "[{\"text\":\"[Almi\",\"color\":\"gold\"},{\"text\":\"ghty]\"}]",
                "{\"translate\":\"chat.square_brackets\",\"with\":[\"Almighty\"]}",
                "{\"translate\":\"%2$s%1$s\",\"with\":[\"ghty]\",\"[Almi\"]}",
                "{\"translate\":\"x\",\"fallback\":\"%2$s%1$s\",\"with\":[\"mighty]\",\"[Al\"]}",
                "[\"[Alm\",{\"score\":{\"name\":\"*\",\"objective\":\"o\"}},\"ighty]\"]",
                "[\"[Al\",{\"selector\":\"@e[type=zombie,limit=1]\"}]", "{\"selector\":\"@n\"}", "{\"selector\":\"@s\"}",
                "{\"selector\":\"@a[type=!player]\"}", "{\"selector\":\"@p[type=minecraft:item]\"}",
                "{\"selector\":\"1f2e3d4c-0000-4000-8000-000000000001\"}",
                "{\"nbt\":\"CustomName\",\"entity\":\"@e[limit=1]\"}", "{\"nbt\":\"SelectedItem\",\"entity\":\"@p\",\"interpret\":true}",
                "[\"[\",{\"keybind\":\"key.left\"},\"lmighty] Allow\"]",
                "{\"text\":\"Almighty: hello\"}"}) {
            assertFalse(click(refused(c)), "hard, not liftable: " + c);
        }
    }

    @Test
    void ordinaryTextPasses() {
        for (String c : new String[] {
                "{\"text\":\"Welcome\",\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://example.org\"}}",
                "{\"text\":\"copy\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"x\"}}",
                "[\"Hello \",{\"selector\":\"@p\"},\"!\"]", "{\"selector\":\"@a\"}", "{\"selector\":\"@r\"}",
                "{\"selector\":\"@s[type=player]\"}", "{\"selector\":\"Steve\"}",
                "{\"score\":{\"name\":\"@p\",\"objective\":\"jumps\"}}", "{\"translate\":\"block.minecraft.stone\"}",
                "{\"text\":\"Run, Command!\"}", "\"the mighty dollar, eighty of them\"", "\"Bob\"",
                "{\"id\":\"minecraft:diamond_sword\",\"count\":1,\"components\":{\"minecraft:custom_name\":\"Excalibur\"}}"}) {
            assertDoesNotThrow(() -> ComponentCheck.check(JsonParser.parseString(c)), c);
        }
    }

    @Test
    void playersOnlyReadsTheSelectorsVariableAndType() {
        assertTrue(ComponentCheck.playersOnly("@a[distance=..10]"));
        assertTrue(ComponentCheck.playersOnly("Alex_99"));
        assertFalse(ComponentCheck.playersOnly("@e"));
        assertFalse(ComponentCheck.playersOnly("@a[type=zombie]"));
        assertEquals(true, ComponentCheck.playersOnly("@s[type=minecraft:player]"));
    }
}
