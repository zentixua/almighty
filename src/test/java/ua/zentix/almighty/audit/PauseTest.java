package ua.zentix.almighty.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Caller;

import java.nio.file.Files;
import java.nio.file.Path;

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

    /** E0.9: the owner's pause survives a restart (the state file read again); a missing file is not paused. */
    @Test
    void pauseSurvivesAReload(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("pause.json");
        assertFalse(new Pause(file).paused("gm"), "no file: not paused");
        Pause pause = new Pause(file);
        pause.pause("builder");
        Pause again = new Pause(file);
        assertTrue(again.paused("builder") && again.pausedAlone("builder"), "one agent stays paused");
        assertFalse(again.paused("gm"));
        again.pause(null);
        assertTrue(new Pause(file).all(), "pause of all stays");
        again.resume(null);
        Pause resumed = new Pause(file);
        assertFalse(resumed.all() || resumed.paused("builder"), "resume is kept too");
        Files.writeString(file, "{not json");
        assertTrue(new Pause(file).all(), "an unreadable file keeps every agent paused (the owner meant a stop)");
    }
}
