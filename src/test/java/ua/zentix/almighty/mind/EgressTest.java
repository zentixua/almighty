package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.audit.Audit;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #618: {@code host.report egress} is bounded (at most 64 destinations, a host of at most 255 characters, counts from
 * 0) and never refused: what cannot be shown one by one folds into one {@code other} entry with the counts summed, so a
 * report's tasks and spend always land. Each report with egress is one audit entry of the mind, marked never undone.
 */
class EgressTest {
    private static JsonArray egress(String s) {
        return MindMethods.egress(JsonParser.parseString(s));
    }

    private static JsonObject last(JsonArray a) {
        return a.get(a.size() - 1).getAsJsonObject();
    }

    @Test
    void validEntriesStayAndTheRestFoldIntoOther() {
        JsonArray ok = egress("[{\"host\":\"minecraft.wiki\",\"allowed\":3},{\"host\":\"[2001:db8::1]:443\",\"allowed\":0,\"denied\":2}]");
        assertEquals(2, ok.size());
        assertEquals(0, ok.get(0).getAsJsonObject().get("denied").getAsInt(), "a missing count is 0");
        for (String bad : List.of("1", "{\"allowed\":1}", "{\"host\":\"\",\"allowed\":1}", "{\"host\":\"a b\",\"allowed\":1}",
                "{\"host\":\"x\\ny\",\"allowed\":1}", "{\"host\":\"" + "a".repeat(256) + "\",\"allowed\":1}", "{\"host\":\"other\",\"allowed\":1}")) {
            JsonArray r = egress("[{\"host\":\"minecraft.wiki\",\"allowed\":2}," + bad + "]");
            assertEquals(2, r.size(), bad);
            assertEquals("minecraft.wiki", r.get(0).getAsJsonObject().get("host").getAsString(), "the valid entry stays: " + bad);
            assertEquals("other", last(r).get("host").getAsString(), bad);
            assertEquals(bad.equals("1") ? 0 : 1, last(r).get("allowed").getAsInt(), bad);
        }
        JsonObject counts = egress("[{\"host\":\"a\",\"allowed\":-1,\"denied\":1.5}]").get(0).getAsJsonObject();
        assertEquals(0, counts.get("allowed").getAsInt(), "no whole count from 0: 0");
        assertEquals(0, counts.get("denied").getAsInt());
        assertEquals(1, egress("[{\"host\":\"" + "a".repeat(255) + "\"}]").size());
        assertEquals(0, egress("\"not a list\"").size(), "not a list: nothing to audit, the report still lands");
        assertEquals(0, MindMethods.egress(null).size());
    }

    @Test
    void aListPastTheBoundFoldsTheRest() {
        JsonArray many = new JsonArray();
        for (int i = 0; i < 100; i++) {
            JsonObject d = new JsonObject();
            d.addProperty("host", "h" + i + ".example");
            d.addProperty("allowed", 1);
            d.addProperty("denied", 2);
            many.add(d);
        }
        JsonArray r = MindMethods.egress(many);
        assertEquals(MindMethods.MAX_EGRESS, r.size());
        assertEquals("other", last(r).get("host").getAsString());
        assertEquals(100 - (MindMethods.MAX_EGRESS - 1), last(r).get("allowed").getAsInt(), "every request is counted");
        assertEquals(2 * (100 - (MindMethods.MAX_EGRESS - 1)), last(r).get("denied").getAsInt());
    }

    @Test
    void aReportWithEgressIsOneAuditEntryOfTheMind() {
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
