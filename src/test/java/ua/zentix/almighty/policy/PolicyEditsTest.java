package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.knowledge.Norms;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Policy and norms edits by asking (feedback F11): the house norms keep every earlier text, and undo walks back one
 * step at a time, keeping what it undid; a norms write never changes a right.
 */
class PolicyEditsTest {
    @TempDir
    Path tmp;

    /** G72: an agent answering to more names, or changing its display name, is a grant the owner approves. */
    @Test
    void namesAreAGrant() throws Exception {
        Policy old = Policy.parse("preset = \"friends\"\n[agents.chaos]\nnames = [\"chaos\"]\n");
        assertTrue(PolicyEdits.grants(old, Policy.parse("preset = \"friends\"\n[agents.chaos]\nnames = [\"chaos\", \"please\"]\n"))
                .contains("more names"));
        assertTrue(PolicyEdits.grants(old, Policy.parse("preset = \"friends\"\n[agents.chaos]\nnames = [\"chaos\"]\ndisplay_name = \"Almighty\"\n"))
                .contains("display name"));
        assertEquals(null, PolicyEdits.grants(old, Policy.parse("preset = \"friends\"\n[agents.chaos]\nnames = []\n")),
                "answering to fewer names only restricts");
    }

    @Test
    void normsHistoryAndUndo() throws Exception {
        Norms norms = new Norms(tmp, tmp.resolve("world"));
        assertFalse(norms.digest().get("set").getAsBoolean());
        norms.write("Creative friends, war without rules. Be reckless.", true, false);
        norms.write("Creative friends, war without rules. Calmer please.", true, false);
        assertEquals("Creative friends, war without rules. Calmer please.", norms.text());
        assertEquals(2, norms.saved(false).size(), "the empty start and the first text are kept");
        assertEquals("unchanged", norms.write("Creative friends, war without rules. Calmer please.", true, false).get("done").getAsString());
        assertEquals(2, norms.saved(false).size(), "an identical write keeps no history");
        norms.undo(true, false);
        assertEquals("Creative friends, war without rules. Be reckless.", norms.text());
        norms.undo(true, false);
        assertEquals("", norms.text(), "back to not described");
        assertFalse(Files.exists(norms.file(false)));
        assertThrows(RpcException.class, () -> norms.undo(true, false), "nothing earlier");
        norms.write("Survival.", true, false);
        Files.writeString(norms.file(false), "Edited by hand.\n");
        assertEquals(409, assertThrows(RpcException.class, () -> norms.undo(true, false)).status(), "E4.1: a hand edit since is a conflict");
        assertEquals("Edited by hand.", norms.text());
        norms.write("", true, false);
        try (var undone = Files.list(tmp.resolve("norms.history").resolve("undone"))) {
            assertEquals(2, undone.count(), "what was undone is kept");
        }
        RpcException tooLong = assertThrows(RpcException.class, () -> norms.write("x".repeat(Norms.maxChars() + 1), true, false));
        assertEquals(400, tooLong.status());
        for (int i = 0; i < 60; i++) norms.write("version " + i, true, false);
        assertTrue(norms.saved(false).size() <= 50, "history is bounded: " + norms.saved(false).size());
    }

    /**
     * What the owner decides for the server outlives a world: norms written on one world hold on the next, a world's
     * own win only there, and the server's, written later, are never hidden by them; each answer says how long it lasts.
     */
    @Test
    void normsOutliveAWorldUnlessWrittenForItAlone() throws Exception {
        Path config = tmp.resolve("config");
        Norms first = new Norms(config, tmp.resolve("first"));
        var wrote = first.write("Pranks are fine.", true, false);
        assertTrue(wrote.get("kept").getAsString().startsWith("with the server"), wrote.toString());
        Norms next = new Norms(config, tmp.resolve("next"));
        assertEquals("Pranks are fine.", next.text(), "a new world starts with the server's norms");
        assertEquals("norms.md", next.digest().get("path").getAsString());

        wrote = next.write("An arena: no building.", true, true);
        assertEquals("world/norms.md", wrote.get("id").getAsString());
        assertTrue(wrote.get("kept").getAsString().startsWith("with this world only"), wrote.toString());
        assertEquals("An arena: no building.", next.text());
        assertEquals("world/norms.md", next.digest().get("path").getAsString());
        assertEquals("Pranks are fine.", first.text(), "another world keeps the server's");

        wrote = next.write("No pranks at all.", true, false);
        assertEquals("No pranks at all.", next.text(), "the owner's last word holds here too");
        assertTrue(wrote.has("replaced") && wrote.get("undo").getAsString().contains("world/norms.md"), wrote.toString());
        assertEquals("No pranks at all.", first.text());
        next.undo(true, false);
        next.undo(true, true);
        assertEquals("An arena: no building.", next.text(), "both undone, as the answer said");
        next.write("", true, true);
        assertEquals("Pranks are fine.", next.text(), "without its own the world is back on the server's");
    }
}
