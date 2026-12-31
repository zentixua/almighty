package ua.zentix.almighty.act;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** C6 say: addresses parse on the bridge thread (selectors by vanilla's parser), and a button is a routed, ownerless call. */
class DeliveriesTest {
    private static final Caller CONSOLE = new Caller(null, "test");

    private static List<Deliveries.Delivery> parse(String json) throws RpcException {
        return Deliveries.parse(new Args(JsonParser.parseString(json).getAsJsonObject(), CONSOLE));
    }

    /** Every address form, and a wrong one is the sender's 400 before anything is sent. */
    @Test
    void addresses() throws RpcException {
        assertEquals(new Deliveries.ToPlayer("Alex"), Deliveries.audience("to/Alex"));
        assertEquals(new Deliveries.ToAll(), Deliveries.audience("to/@all"));
        // A player may be named All; everyone is a form no name can take.
        assertEquals(new Deliveries.ToPlayer("All"), Deliveries.audience("to/All"));
        assertEquals(new Deliveries.ToPlayer("all"), Deliveries.audience("to/all"));
        assertEquals("All", Deliveries.personName("to/All"));
        for (String notPerson : List.of("to/@all", "to/@a[name=All]", "to/@near(0,0,0,5)", "mind/All", "out/All", "All")) {
            assertEquals(null, Deliveries.personName(notPerson), notPerson);
        }
        assertEquals(new Deliveries.ToMind("scout"), Deliveries.audience("mind/scout"));
        // Mind names are lowercase, as a rule's deliver and the companion's name are: a capital still reaches the mind.
        assertEquals(new Deliveries.ToMind("companion-alex"), Deliveries.audience("mind/companion-Alex"));
        assertEquals(new Deliveries.ToOut("log"), Deliveries.audience("out/log"));
        assertEquals(new Deliveries.ToNear(1, 64, -3.5, 16, "minecraft:overworld"), Deliveries.audience("to/@near(1, 64, -3.5, 16)"));
        assertEquals("minecraft:the_nether", ((Deliveries.ToNear) Deliveries.audience("to/@near(0,0,0,8,the_nether)")).dimension());
        // Selectors (vanilla's parser needs the game's registries): GmStreamsGameTests.aSelectorPicksItsAudience.
        for (String bad : List.of("Alex", "to/", "to/@near(1,2,3)", "to/@near(1,2,3,0)",
                "to/@near(1,2,x,4)", "to/two words", "mind/", "out/a b", "file/x")) {
            assertThrows(RpcException.class, () -> Deliveries.audience(bad), bad);
        }
    }

    /** Buttons are routed when said (a wrong call fails the say), carry no sender ticket, and live ttl_minutes. */
    @Test
    void buttonsAreRoutedCalls() throws RpcException {
        List<Deliveries.Delivery> ds = parse("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"Day?\",\"buttons\":[{\"label\":\"day\","
                + "\"call\":{\"tool\":\"command\",\"args\":{\"commands\":[\"time set day\"],\"for\":\"t1\"}},\"ttl_minutes\":2}]},"
                + "{\"to\":\"mind/scout\",\"text\":\"note\"}]}");
        assertEquals(2, ds.size());
        Deliveries.Button b = ds.get(0).buttons().get(0);
        assertEquals("command", b.call().get("method").getAsString());
        assertFalse(b.call().getAsJsonObject("params").has("for"), "the click is the clicker's request, never the sender's ticket");
        assertEquals(120_000, b.ttlMs());
        assertTrue(ds.get(1).buttons().isEmpty());
        for (String bad : List.of(
                "{\"deliveries\":[]}",
                "{\"deliveries\":[{\"to\":\"to/@all\"}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"component\":\"b\"}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"style\":\"loud\"}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"colour\":\"red\"}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"buttons\":[{\"label\":\"l\",\"ttl\":5,\"call\":{\"tool\":\"status\"}}]}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"buttons\":[{\"label\":\"l\",\"call\":{\"tool\":\"status\",\"arguments\":{\"player\":\"Alex\"}}}]}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"as\":\"Line\\nbreak\"}]}",
                "{\"deliveries\":[{\"to\":\"mind/x\",\"text\":\"a\",\"buttons\":[{\"label\":\"l\",\"call\":{\"tool\":\"status\"}}]}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"style\":\"title\",\"buttons\":[{\"label\":\"l\",\"call\":{\"tool\":\"status\"}}]}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"buttons\":[{\"label\":\"l\",\"call\":{\"tool\":\"nope\"}}]}]}",
                "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"a\",\"buttons\":[{\"label\":\"l\",\"call\":{\"tool\":\"status\"},\"ttl_minutes\":0}]}]}")) {
            assertThrows(RpcException.class, () -> parse(bad), bad);
        }
        StringBuilder many = new StringBuilder("{\"deliveries\":[");
        for (int i = 0; i <= Deliveries.MAX_DELIVERIES; i++) many.append(i == 0 ? "" : ",").append("{\"to\":\"to/@all\",\"text\":\"a\"}");
        assertThrows(RpcException.class, () -> parse(many + "]}"), "at most MAX_DELIVERIES");
        JsonObject one = new JsonObject();
        assertThrows(RpcException.class, () -> Deliveries.parse(new Args(one, CONSOLE)), "deliveries is required");
    }

    /** A line kept for an offline requester reaches them (it answers their request); everyone is many. */
    @Test
    void reachedCountsKeptLines() {
        JsonObject result = JsonParser.parseString("{\"deliveries\":[{\"to\":\"to/Ann\",\"style\":\"chat\",\"received\":[],\"kept\":true},"
                + "{\"to\":\"to/@all\",\"style\":\"chat\",\"received\":[\"All\",\"Bob\"]},{\"to\":\"mind/x\",\"seq\":4}]}").getAsJsonObject();
        Deliveries.Reached r = Deliveries.Reached.of(result);
        assertEquals(List.of("Ann"), r.direct());
        assertEquals(List.of("All", "Bob"), r.many(), "a player named All reached by everyone is one of many");
    }
}
