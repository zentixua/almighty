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
        Norms norms = new Norms(tmp);
        assertFalse(norms.digest().get("set").getAsBoolean());
        norms.write("Creative friends, war without rules. Be reckless.", true);
        norms.write("Creative friends, war without rules. Calmer please.", true);
        assertEquals("Creative friends, war without rules. Calmer please.", norms.text());
        assertEquals(2, norms.saved().size(), "the empty start and the first text are kept");
        assertEquals("unchanged", norms.write("Creative friends, war without rules. Calmer please.", true).get("done").getAsString());
        assertEquals(2, norms.saved().size(), "an identical write keeps no history");
        norms.undo(true);
        assertEquals("Creative friends, war without rules. Be reckless.", norms.text());
        norms.undo(true);
        assertEquals("", norms.text(), "back to not described");
        assertFalse(Files.exists(norms.file()));
        assertThrows(RpcException.class, () -> norms.undo(true), "nothing earlier");
        norms.write("Survival.", true);
        Files.writeString(norms.file(), "Edited by hand.\n");
        assertEquals(409, assertThrows(RpcException.class, () -> norms.undo(true)).status(), "E4.1: a hand edit since is a conflict");
        assertEquals("Edited by hand.", norms.text());
        norms.write("", true);
        try (var undone = Files.list(tmp.resolve("norms.history").resolve("undone"))) {
            assertEquals(2, undone.count(), "what was undone is kept");
        }
        RpcException tooLong = assertThrows(RpcException.class, () -> norms.write("x".repeat(Norms.maxChars() + 1), true));
        assertEquals(400, tooLong.status());
        for (int i = 0; i < 60; i++) norms.write("version " + i, true);
        assertTrue(norms.saved().size() <= 50, "history is bounded: " + norms.saved().size());
    }
}
