package ua.zentix.almighty.mind;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.mind.HostRunner.Phase;
import ua.zentix.almighty.mind.HostRunner.State;
import ua.zentix.almighty.ui.UiProtocol;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an owner's window is told, and when an agent app keeps it away. */
class HostStatusTest {
    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @Test
    void anAgentAppThatPlaysNeedsNoHost() {
        Agents own = Agents.of(Map.of("gm", TOKEN));
        assertFalse(HostStatus.appPlays(own, "gm"), "the host agent's token is always there");
        own.get("gm").seen("127.0.0.1");
        assertTrue(HostStatus.appPlays(own, "gm"), "an app called with it");
        assertTrue(HostStatus.appPlays(Agents.of(Map.of("gm", TOKEN, "claude", TOKEN + "1")), "gm"), "an app has signed in");
    }

    @Test
    void theWindowFollowsTheHost() throws Exception {
        State absent = new State(Phase.ABSENT, "");
        assertEquals(UiProtocol.HOST_MISSING, UiProtocol.parse(HostStatus.message(absent, false)).string("state"));
        assertNull(HostStatus.message(absent, true), "no window where an app plays");
        assertNull(HostStatus.message(new State(Phase.WAITING, ""), false), "no window before it is known");
        UiProtocol.Message ended = UiProtocol.parse(HostStatus.message(new State(Phase.ENDED, "no sign-in"), false));
        assertEquals(UiProtocol.HOST_ENDED, ended.string("state"));
        assertEquals("no sign-in", ended.string("detail"));
        assertEquals(UiProtocol.HOST_CONNECTED, UiProtocol.parse(HostStatus.message(new State(Phase.CONNECTED, ""), false)).string("state"));
    }
}
