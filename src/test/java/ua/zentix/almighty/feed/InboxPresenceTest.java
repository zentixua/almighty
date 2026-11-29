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
}
