package ua.zentix.almighty.audit;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Caller;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Hard rule 2 (E0.8): the owner's red button pauses agents, never the console, internal callers or the owner's commands. */
class PauseTest {
    @Test
    void pauseOfAllNeverPausesInternalCallers() {
        Pause pause = new Pause();
        pause.pause(null);
        assertTrue(pause.paused("gm"), "every agent paused");
        assertFalse(pause.paused(Caller.INTERNAL.name()), "the console's and the owner's commands (internal) run on");
        assertFalse(pause.paused(null), "no agent: never paused");
        pause.resume(null);
        pause.pause("builder");
        assertTrue(pause.paused("builder"));
        assertFalse(pause.paused("gm"));
        assertFalse(pause.paused(Caller.INTERNAL.name()));
    }
}
