package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The "thinking" line of a conversation line needs an agent there to answer, as for /gm and named lines. */
class InboxPresenceTest {
    @Test
    void anAgentThatMadeNoCallIsNotThere() {
        Agents agents = Agents.of(Map.of("gm", "g".repeat(32)));
        assertFalse(Inbox.present(agents, "gm"), "never called: away");
        assertFalse(Inbox.present(agents, "nobody"), "unknown agent");
        agents.get("gm").seen("test");
        assertTrue(Inbox.present(agents, "gm"), "just called: present");
        assertTrue(Inbox.present(null, "gm"), "no bridge: presence unknown");
    }

    /** G58: with no bridge on a real server the player hears that no game master is connected, never "thinking". */
    @Test
    void noBridgeIsSaidOutsideGameTest() {
        org.junit.jupiter.api.Assertions.assertEquals("almighty.gm.unconnected", Inbox.noBridge(false));
        org.junit.jupiter.api.Assertions.assertNull(Inbox.noBridge(true), "GameTest has no bridge by design");
        assertTrue(GmMessages.raw("almighty.gm.unconnected", "en_us").contains("connected"));
    }
}
