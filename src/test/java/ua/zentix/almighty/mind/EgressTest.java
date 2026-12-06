package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.audit.Audit;
import ua.zentix.almighty.bridge.RpcException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #618: {@code host.report egress} is bounded and validated (at most 64 destinations, a host of at most 255 characters,
 * counts from 0), and each report with egress is one audit entry attributed to the mind, its destinations summarised,
 * marked as never undone.
 */
class EgressTest {
    private static JsonArray json(String s) {
        return JsonParser.parseString(s).getAsJsonArray();
    }

    @Test
    void egressIsBoundedAndValidated() throws Exception {
        JsonArray ok = MindMethods.egress(json("[{\"host\":\"minecraft.wiki\",\"allowed\":3},{\"host\":\"[2001:db8::1]:443\",\"allowed\":0,\"denied\":2}]"));
        assertEquals(2, ok.size());
        assertEquals(0, ok.get(0).getAsJsonObject().get("denied").getAsInt(), "a missing count is 0");
        for (String bad : new String[] {"[1]", "[{\"allowed\":1}]", "[{\"host\":\"\"}]", "[{\"host\":\"a b\"}]", "[{\"host\":\"x\\ny\"}]",
                "[{\"host\":\"" + "a".repeat(256) + "\"}]", "[{\"host\":\"a\",\"allowed\":-1}]", "[{\"host\":\"a\",\"denied\":1.5}]"}) {
            RpcException e = assertThrows(RpcException.class, () -> MindMethods.egress(json(bad)), bad);
            assertEquals(400, e.status(), bad);
        }
        MindMethods.egress(json("[{\"host\":\"" + "a".repeat(255) + "\"}]"));
        JsonArray many = new JsonArray();
        for (int i = 0; i <= MindMethods.MAX_EGRESS; i++) {
            JsonObject d = new JsonObject();
            d.addProperty("host", "h" + i + ".example");
            many.add(d);
        }
        assertThrows(RpcException.class, () -> MindMethods.egress(many), "at most 64 destinations");
    }

    @Test
    void aReportWithEgressIsOneAuditEntryOfTheMind() throws Exception {
        Audit audit = new Audit(null, 30);
        JsonArray egress = new JsonArray();
        for (int i = 0; i < 10; i++) {
            JsonObject d = new JsonObject();
            d.addProperty("host", "h" + i + ".example");
            d.addProperty("allowed", i);
            d.addProperty("denied", i == 1 ? 4 : 0);
            egress.add(d);
        }
        audit.egress("gm", "judge", MindMethods.egress(egress));
        JsonArray recent = audit.recent(10, e -> true);
        assertEquals(1, recent.size());
        JsonObject e = recent.get(0).getAsJsonObject();
        assertEquals("egress", e.get("method").getAsString());
        assertEquals("judge", e.get("mind").getAsString());
        assertEquals("gm", e.get("agent").getAsString());
        assertEquals("none", e.get("undoable").getAsString(), "outside actions are audited, not undone");
        assertEquals(10, e.getAsJsonArray("egress").size());
        String text = e.get("params").getAsString();
        assertTrue(text.startsWith("h0.example: 0 allowed; h1.example: 1 allowed, 4 denied"), text);
        assertTrue(text.endsWith("and 2 more"), text);
    }
}
