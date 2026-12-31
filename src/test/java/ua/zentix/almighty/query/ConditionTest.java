package ua.zentix.almighty.query;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The conditions as the class and the rule tool's {@code when} tell them. */
class ConditionTest {
    private static final JsonObject STEVE = json("{\"player\":{\"name\":\"Steve\",\"pos\":[10,64,-3]},\"state\":\"minecraft:diamond_ore\",\"tags\":[\"a\",\"b\"],\"gone\":null}");

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static boolean holds(String condition) throws RpcException {
        return Condition.parse(json(condition), "when").holds(STEVE);
    }

    @Test
    void aFieldIsCompared() throws Exception {
        assertTrue(holds("{\"player.name\":\"Steve\",\"player.pos.1\":64}"));
        assertFalse(holds("{\"player.name\":\"Alex\"}"));
        assertFalse(holds("{\"player.name\":\"Steve\",\"player.pos.1\":65}"), "every entry must hold");
        assertTrue(holds("{\"player.pos.0\":{\"gt\":5},\"player.pos.2\":{\"lt\":0}}"));
        assertTrue(holds("{\"state\":{\"in\":[\"minecraft:diamond_ore\",\"minecraft:gold_ore\"]}}"));
        assertTrue(holds("{\"state\":{\"contains\":\"diamond\"},\"tags\":{\"contains\":\"b\"}}"));
        assertTrue(holds("{\"player.pos.9\":{\"exists\":false},\"player.pos.0\":{\"exists\":true}}"));
        assertTrue(holds("{}"));
    }

    @Test
    void anAbsentFieldIsNeitherLessNorMoreAndNothingsEqual() throws Exception {
        for (String never : new String[] {"5", "{\"lt\":5}", "{\"gte\":5}", "{\"in\":[5]}", "{\"contains\":\"\"}"}) {
            assertFalse(holds("{\"missing\":" + never + "}"), never);
        }
        assertTrue(holds("{\"missing\":{\"exists\":false,\"ne\":5}}"));
        assertTrue(holds("{\"gone\":{\"exists\":false},\"missing\":null}"), "null is absent");
        assertFalse(holds("{\"player.name\":{\"lt\":5}}"), "a text is no number");
    }

    @Test
    void severalOperatorsOnOneFieldAllHold() throws Exception {
        assertTrue(holds("{\"player.pos.1\":{\"gte\":64,\"lt\":65}}"));
        assertTrue(holds("{\"player.pos.1\":{\"gt\":63,\"lte\":64,\"ne\":63}}"));
        assertFalse(holds("{\"player.pos.1\":{\"gte\":64,\"lt\":64}}"));
        assertFalse(holds("{\"player.pos.1\":{\"gt\":64,\"lt\":70}}"));
    }

    @Test
    void allAnyAndNotCombine() throws Exception {
        assertTrue(holds("{\"any\":[{\"player.name\":\"Alex\"},{\"player.pos.1\":{\"gte\":60},\"tags\":{\"contains\":\"a\"}}]}"));
        assertFalse(holds("{\"any\":[{\"player.name\":\"Alex\"},{\"player.pos.1\":{\"gte\":60},\"tags\":{\"contains\":\"c\"}}]}"));
        assertFalse(holds("{\"state\":\"minecraft:stone\",\"any\":[{\"player.name\":\"Steve\"}]}"), "beside other entries it is one of them");
        assertTrue(holds("{\"not\":{\"player.name\":\"Alex\"}}"));
        assertTrue(holds("{\"not\":{\"player.name\":\"Steve\",\"player.pos.1\":0}}"), "not both");
        // The same field twice, and a choice of choices: what a flat object cannot say.
        assertTrue(holds("{\"all\":[{\"tags\":{\"contains\":\"a\"}},{\"tags\":{\"contains\":\"b\"}},{\"any\":[{\"not\":{\"state\":{\"exists\":true}}},{\"player.pos.2\":-3}]}]}"));
        assertFalse(holds("{\"all\":[{\"tags\":{\"contains\":\"a\"}},{\"tags\":{\"contains\":\"c\"}}]}"));
    }

    /** Saved data has yes and no as 1 and 0. */
    @Test
    void yesAndNoAreAskedOfSavedData() throws Exception {
        JsonObject mob = json("{\"data\":{\"NoAI\":1,\"Baby\":0,\"Color\":14},\"open\":true}");
        assertTrue(Condition.parse(json("{\"data.NoAI\":true,\"data.Baby\":false,\"open\":true,\"data.Color\":{\"ne\":true}}"), "where").holds(mob));
        assertFalse(Condition.parse(json("{\"data.Baby\":true}"), "where").holds(mob));
        assertFalse(Condition.parse(json("{\"open\":false}"), "where").holds(mob));
    }

    @Test
    void whatCannotHoldAsWrittenIsRefusedWithItsPlace() {
        for (String bad : new String[] {"{\"a\":{\"like\":1}}", "{\"a\":{}}", "{\"a\":{\"in\":\"x\"}}", "{\"a\":{\"in\":[]}}", "{\"a\":{\"lt\":\"5\"}}", "{\"a\":{\"gte\":null}}",
                "{\"a\":{\"exists\":\"true\"}}", "{\"a\":{\"exists\":1}}", "{\"a b\":1}", "{\".\":1}", "{\"any\":[]}", "{\"any\":{\"a\":1}}", "{\"all\":[{}]}", "{\"not\":[{\"a\":1}]}",
                "{\"not\":{}}", "{\"any\":[1]}"}) {
            assertThrows(RpcException.class, () -> holds(bad), bad);
        }
        String said = assertThrows(RpcException.class, () -> holds("{\"any\":[{\"a\":1},{\"b\":{\"lt\":\"5\"}}]}")).getMessage();
        assertTrue(said.contains("when.any.1.b.lt"), said);
        assertThrows(RpcException.class, () -> holds("{\"not\":".repeat(20) + "{\"a\":1}" + "}".repeat(20)), "deeper than it is read");
        assertThrows(RpcException.class, () -> holds("{\"any\":[" + "{\"a\":1},".repeat(64) + "{\"a\":1}]}"), "more than one event should be asked");
    }

    @Test
    void whetherItCanHoldWithoutAField() throws Exception {
        for (String can : new String[] {"{\"a\":1}", "{\"x\":null}", "{\"x\":{\"ne\":1}}", "{\"x\":{\"exists\":false}}", "{\"not\":{\"x\":1}}", "{\"any\":[{\"x\":1},{\"a\":1}]}",
                "{\"not\":{\"x\":1,\"a\":1}}", "{\"not\":{\"any\":[{\"x\":1},{\"a\":1}]}}"}) {
            assertTrue(Condition.parse(json(can), "when").mayHold("x"::equals), can);
        }
        for (String never : new String[] {"{\"x\":1,\"a\":1}", "{\"x\":{\"lt\":1}}", "{\"x\":{\"exists\":true}}", "{\"not\":{\"x\":{\"ne\":1}}}", "{\"any\":[{\"x\":1},{\"x\":2,\"a\":1}]}",
                "{\"not\":{\"any\":[{\"x\":null},{\"a\":1}]}}"}) {
            assertFalse(Condition.parse(json(never), "when").mayHold("x"::equals), never);
        }
    }

    @Test
    void itTellsEveryFieldItAsksForAndIsDividedByThem() throws Exception {
        Condition c = Condition.parse(json("{\"a.x\":1,\"files.war.on\":true,\"all\":[{\"b\":1},{\"any\":[{\"c\":1},{\"not\":{\"files.war.red\":1}}]}]}"), "when");
        assertEquals(Set.of("a.x", "files.war.on", "b", "c", "files.war.red"), c.paths());
        Condition files = c.part(p -> p.stream().allMatch(x -> x.startsWith("files."))), event = c.part(p -> p.stream().noneMatch(x -> x.startsWith("files.")));
        assertEquals(Set.of("files.war.on"), files.paths());
        assertEquals(Set.of("a.x", "b"), event.paths(), "an all is taken apart, an any is one entry");
        assertSame(Condition.ALWAYS, c.part(p -> false));
        assertSame(Condition.ALWAYS, Condition.parse(null, "when"));
    }
}
