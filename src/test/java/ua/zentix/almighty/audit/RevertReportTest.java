package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every revert result says what it restored, kept and missed, from its own fields and its block jobs. */
class RevertReportTest {
    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void everyPartIsCounted() {
        JsonObject result = json("""
                {"change": 7, "positions": 10, "skipped": 2,
                 "entities": {"removed": 3, "kept": 1, "missing": 1},
                 "players": [{"player": "a", "restored": 4, "conflicts": 1}, {"player": "b", "offline": true, "restored": 0}],
                 "incomplete": ["b"],
                 "globals": {"restored": ["time", "weather"], "conflicts": ["gamerule"], "missing": ["score a b"]},
                 "block_entities": {"restored": 1, "conflicts": 2, "unloaded": 3}}""");
        JsonObject r = RevertReport.of(result, List.of(json("{\"state\": \"done\", \"done\": 10, \"changed\": 7, \"unchanged\": 1, \"conflicts\": 2}")),
                "unrecorded");
        assertEquals(json("""
                {"blocks": 8, "summoned_removed": 3, "player_parts": 4, "globals": 2, "block_entities": 1}"""), r.get("restored"));
        assertEquals(json("""
                {"blocks": 2, "summoned": 1, "player_parts": 1, "globals": 1, "block_entities": 2}"""), r.get("kept"));
        assertEquals(json("""
                {"blocks_of_missing_mods": 2, "summoned": 1, "players_offline": 1, "globals": 1, "block_entities": 3, "unrecorded": "unrecorded"}"""),
                r.get("missed"));
        assertFalse(r.has("pending"));
    }

    /** Blocks whose pieces are still running are pending, not claimed as restored; a stopped piece's rest is missed. */
    @Test
    void unfinishedPiecesArePendingAndStoppedOnesMissed() {
        JsonObject result = json("{\"positions\": 100}");
        JsonObject running = RevertReport.of(result, List.of(json("{\"state\": \"done\", \"done\": 40, \"changed\": 40}"),
                json("{\"state\": \"running\", \"done\": 10, \"changed\": 9, \"conflicts\": 1}")), null);
        assertEquals(49, running.getAsJsonObject("restored").get("blocks").getAsInt());
        assertEquals(50, running.getAsJsonObject("pending").get("blocks").getAsInt());
        JsonObject none = RevertReport.of(result, List.of(), null);
        assertEquals(100, none.getAsJsonObject("pending").get("blocks").getAsInt(), "no job seen yet: all pending");
        JsonObject stopped = RevertReport.of(result, List.of(json("{\"state\": \"cancelled\", \"done\": 30, \"changed\": 30}")), null);
        assertEquals(70, stopped.getAsJsonObject("missed").get("blocks").getAsInt());
        assertTrue(stopped.getAsJsonObject("kept").isEmpty());
    }

    /** A change with no blocks (a time set) reports only what it had. */
    @Test
    void aChangeWithoutBlocks() {
        JsonObject r = RevertReport.of(json("{\"positions\": 0, \"globals\": {\"restored\": [\"time\"]}}"), List.of(), null);
        assertEquals(json("{\"globals\": 1}"), r.get("restored"));
        assertTrue(r.getAsJsonObject("missed").isEmpty() && !r.has("pending"));
    }

    /** Files and rules are parts too: one edited or replaced since is kept, one that could not be read is missed. */
    @Test
    void filesAndRulesAreCounted() {
        JsonObject r = RevertReport.of(json("""
                {"positions": 0, "files": {"restored": ["config:a.md"], "conflicts": ["config:b.md (changed since)"]},
                 "rules": {"removed": ["night"], "restored": ["day"], "conflicts": ["dusk (replaced since: kept)"]}}"""), List.of(), null);
        assertEquals(json("{\"files\": 1, \"rules\": 2}"), r.get("restored"));
        assertEquals(json("{\"files\": 1, \"rules\": 1}"), r.get("kept"));
        assertEquals(json("{\"files\": 1}"), RevertReport.of(json("{\"files\": {\"error\": \"x\"}}"), List.of(), null).get("missed"));
    }

    /** Whoever an undo moved is named, at once or by a job of its own; who only got things back is not. */
    @org.junit.jupiter.api.Test
    void namesWhomItMoved() {
        var r = RevertReport.of(json("{\"players\": [{\"player\": \"Ann\", \"restored\": 2, \"back\": [\"place\", \"game mode\"]}, {\"player\": \"Ben\", \"restored\": 1, \"back\": [\"experience\"]}],"
                + " \"places\": [{\"player\": \"Cat\", \"restored\": 1, \"back\": [\"place\"]}]}"), List.of(), null);
        assertEquals(com.google.gson.JsonParser.parseString("[\"Ann\", \"Cat\"]"), r.get("moved"));
    }

    /** What a finished revert left, summed for the player's one line; nothing when everything came back. */
    @org.junit.jupiter.api.Test
    void leftSumsKeptAndMissed() {
        com.google.gson.JsonObject r = com.google.gson.JsonParser.parseString(
                "{\"kept\":{\"blocks\":2,\"summoned\":3},\"missed\":{\"players_offline\":1,\"unrecorded\":\"truncated\"}}").getAsJsonObject();
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[] {5, 2}, RevertReport.left(r));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new long[] {0, 0}, RevertReport.left(new com.google.gson.JsonObject()));
    }
}
