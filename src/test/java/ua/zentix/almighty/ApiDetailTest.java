package ua.zentix.almighty;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 06.12 P4, the status and job tool descriptions: concise by default (what changes call to call, a setup or a
 * connection problem only when there is one), each section on request with detail, and a job without what its caller
 * already knows.
 */
class ApiDetailTest {
    private static final JsonObject FULL = JsonParser.parseString("""
            {"seq": 9, "tick": 100, "tps": 20.0, "tps_60s": 19.9, "mspt": 3.1, "mspt_max": 9.0, "players": ["Alex"],
             "version": "1.21.1", "tick_rate": 20.0, "frozen": false, "levels": [{"dimension": "minecraft:overworld"}],
             "gm": {"jobs": 1, "chunks_held": 2, "chunk_tickets": 0, "lag_guard": false, "journal": {"changes": 5}},
             "connection": {"preset": "public", "problems": []},
             "rights": {"agent": "gm", "ceiling": "owner", "floor": "member", "allowed": ["almighty.build"]},
             "norms": {"set": true, "text": "Be kind."}, "profile": {"name": "survival-friends"},
             "style": {"replies": "auto", "reply_privately": false}, "bridge": {"rpc": 1}}
            """).getAsJsonObject();

    @Test
    void conciseUnlessAsked() throws RpcException {
        JsonObject s = ApiDetail.status(FULL, ApiDetail.status(new Args(new JsonObject())));
        assertEquals(Set.of("seq", "tick", "tick_rate", "frozen", "tps", "tps_60s", "mspt", "mspt_max", "players", "gm", "rights", "reply_privately"), s.keySet());
        assertFalse(s.getAsJsonObject("rights").has("allowed"), "who it is and whose rights it carries, not the list");
        assertFalse(s.getAsJsonObject("gm").has("journal"));

        JsonObject problems = FULL.deepCopy();
        problems.getAsJsonObject("connection").add("problems", JsonParser.parseString("[\"offline mode\"]"));
        problems.add("setup", JsonParser.parseString("{\"hint\": \"Setup not done\"}"));
        JsonObject told = ApiDetail.status(problems, Set.of());
        assertTrue(told.has("setup") && told.getAsJsonObject("connection").has("problems"), "a setup or a problem is always said: " + told);

        JsonObject rights = ApiDetail.status(FULL, ApiDetail.status(new Args(JsonParser.parseString("{\"detail\": [\"rights\", \"norms\"]}").getAsJsonObject())));
        assertTrue(rights.getAsJsonObject("rights").has("allowed") && rights.has("norms") && !rights.has("profile"), rights.toString());
        JsonObject all = ApiDetail.status(FULL, ApiDetail.status(new Args(JsonParser.parseString("{\"detail\": true}").getAsJsonObject())));
        assertEquals(FULL.keySet(), all.keySet().stream().filter(k -> !k.equals("reply_privately")).collect(java.util.stream.Collectors.toSet()));
        assertThrows(RpcException.class, () -> ApiDetail.status(new Args(JsonParser.parseString("{\"detail\": [\"everything\"]}").getAsJsonObject())));
    }

    @Test
    void aJobWithoutWhatItsCallerKnows() {
        JsonObject job = JsonParser.parseString("{\"id\": 3, \"kind\": \"build\", \"agent\": \"gm\", \"scope\": \"agent:gm\", \"dimension\": \"x\","
                + " \"from\": [0, 0, 0], \"to\": [1, 1, 1], \"state\": \"running\", \"total\": 8, \"done\": 4}").getAsJsonObject();
        assertEquals(Set.of("id", "kind", "state", "total", "done"), ApiDetail.job(job, false).getAsJsonObject().keySet());
        assertEquals(job, ApiDetail.job(job, true));
        JsonObject prepare = JsonParser.parseString("{\"id\": 4, \"kind\": \"prepare\", \"agent\": \"gm\", \"state\": \"running\","
                + " \"area\": {\"chunks\": 9, \"ready\": 3, \"refused\": 0}}").getAsJsonObject();
        assertTrue(ApiDetail.job(prepare, false).getAsJsonObject().has("area"), "an area's progress stays");
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        list.add(job);
        assertEquals(Set.of("id", "kind", "agent", "scope", "state", "total", "done"), ApiDetail.jobs(list, false).getAsJsonArray().get(0).getAsJsonObject().keySet(),
                "the list holds every agent's jobs: it says whose each is");
    }

    /** 07.12b E, the job tool description ("An answer is concise"): a list row drops a job's long fields; by id they stay. */
    @Test
    void aListRowDropsWhatOneJobSaysAtLength() {
        JsonObject job = JsonParser.parseString("{\"id\": 38, \"kind\": \"script\", \"agent\": \"gm\", \"state\": \"done\","
                + " \"value\": {\"npcs\": [1, 2, 3]}, \"output\": \"line\", \"undo_partial\": \"words\","
                + " \"sync_ms_max\": 1.5, \"tick_ms_max\": 2.5, \"call_ms_max\": 0.5, \"error\": \"x\"}").getAsJsonObject();
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        list.add(job);
        assertEquals(Set.of("id", "kind", "agent", "state", "error"), ApiDetail.jobs(list, false).getAsJsonArray().get(0).getAsJsonObject().keySet());
        assertEquals(list, ApiDetail.jobs(list, true));
        JsonObject byId = ApiDetail.job(job, false).getAsJsonObject();
        for (String k : java.util.List.of("value", "output", "undo_partial", "sync_ms_max", "tick_ms_max", "call_ms_max"))
            assertTrue(byId.has(k), k + " stays for one job asked by id");
    }
}
