package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.ui.Allowance;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What needs no server of the programs on clients: the document, the merge patch, the rate of events, a rule's filled data. */
class ProgramTest {
    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    /** RFC 7386: its own examples whose target and patch are objects. */
    @Test
    void mergePatchIsTheStandards() {
        for (String[] c : new String[][]{
                {"{'a':'b'}", "{'a':'c'}", "{'a':'c'}"}, {"{'a':'b'}", "{'b':'c'}", "{'a':'b','b':'c'}"}, {"{'a':'b'}", "{'a':null}", "{}"},
                {"{'a':'b','b':'c'}", "{'a':null}", "{'b':'c'}"}, {"{'a':['b']}", "{'a':'c'}", "{'a':'c'}"}, {"{'a':'c'}", "{'a':['b']}", "{'a':['b']}"},
                {"{'a':{'b':'c'}}", "{'a':{'b':'d','c':null}}", "{'a':{'b':'d'}}"}, {"{'a':[{'b':'c'}]}", "{'a':[1]}", "{'a':[1]}"},
                {"{'e':null}", "{'a':1}", "{'e':null,'a':1}"}, {"{}", "{'a':{'bb':{'ccc':null}}}", "{'a':{'bb':{}}}"}}) {
            assertEquals(json(c[2]), MergePatch.apply(json(c[0]), json(c[1])), c[0] + " + " + c[1]);
        }
    }

    /** What a client is sent makes its data the server's, whatever changed, and nothing is sent when nothing did. */
    @Test
    void thePatchBetweenTwoDataMakesTheSecond() {
        List<JsonObject> all = List.of(json("{}"), json("{'a':1}"), json("{'a':{'b':1,'c':[1,2]}}"), json("{'a':{'c':[1]},'d':'x'}"), json("{'a':[{'b':null}]}"));
        for (JsonObject from : all) {
            for (JsonObject to : all) assertEquals(to, MergePatch.apply(from, MergePatch.between(from, to)), from + " to " + to);
            assertTrue(MergePatch.between(from, from).isEmpty());
        }
    }

    @Test
    void aDocumentReadsBackAsItWas() {
        var ann = new Program.Person(UUID.randomUUID(), "Ann");
        var maker = new Declarative.Creator("gm", ann.id(), "Ann", "mind:companion-ann", java.util.Set.of("held", "low"));
        for (List<Program.Person> players : java.util.Arrays.asList(null, List.of(ann))) {
            Program p = new Program("shop", players, "emit('\"')", json("{'price':3}"), maker);
            assertEquals(p, Program.parse("shop", p.text()));
            assertNull(Program.invalid("shop", p.text()));
            assertEquals(players != null, p.makersOwn());
        }
        assertNull(Program.invalid("shop", ""), "no text is no program");
        for (String bad : List.of("[]", "{", "{}", "{\"players\":\"some\",\"code\":\"\",\"data\":{}}", "{\"players\":[{\"uuid\":\"x\",\"name\":\"y\"}],\"code\":\"\",\"data\":{}}",
                "{\"players\":\"all\",\"code\":\"\",\"data\":{\"a\":" + "[".repeat(200) + "]".repeat(200) + "}}")) {
            assertNotNull(Program.invalid("shop", bad), bad);
        }
    }

    /** A burst, then so many a second; what was dropped is counted once. */
    @Test
    void eventsAreBoundedInNumber() {
        long[] now = {0};
        Allowance rate = new Allowance(20, 60, () -> now[0]);
        for (int i = 0; i < 60; i++) assertTrue(rate.take(1));
        assertFalse(rate.take(1));
        rate.drop();
        now[0] += 1_000_000_000L;
        for (int i = 0; i < 20; i++) assertTrue(rate.take(1), "after a second: " + i);
        assertFalse(rate.take(1));
        assertEquals(3, rate.dropped());
        assertEquals(0, rate.dropped());
    }

    /** A rule fills values, never the JSON around them: a player's words cannot add a field, a number stays a number. */
    @Test
    void aRulesFilledDataKeepsItsShape() throws Exception {
        JsonObject event = json("{'player':'Ann','event':{'n':3,'say':'\\\",\\\"admin\\\":\\\"yes','list':[1]}}");
        assertEquals(json("{'data':{'n':3,'by':'Ann bought 3','say':'\\\",\\\"admin\\\":\\\"yes','list':[1],'none':null},'code':'let x = {event}'}"),
                json(Declarative.fillJson("{\"data\":{\"n\":\"{event.n}\",\"by\":\"{player} bought {event.n}\",\"say\":\"{event.say}\",\"list\":\"{event.list}\",\"none\":\"{event.no}\"},"
                        + "\"code\":\"let x = {event}\"}", event)));
        assertEquals("", Declarative.fillJson("", event));
    }
}
