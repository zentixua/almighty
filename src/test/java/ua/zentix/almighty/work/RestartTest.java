package ua.zentix.almighty.work;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** G84: the owner's stop calls off a server stop still counting down; it never halts, and players hear it is off. */
class RestartTest {
    @Test
    void aPendingStopIsCalledOff() throws Exception {
        assertFalse(Restart.cancel(), "nothing pending: nothing to call off");
        assertTrue(Restart.arm());
        List<Integer> said = new CopyOnWriteArrayList<>();
        AtomicBoolean stopped = new AtomicBoolean();
        Restart.countdown(3, Runnable::run, said::add, () -> stopped.set(true));
        Thread.sleep(200);
        assertTrue(Restart.cancel(), "a pending stop is called off");
        for (int i = 0; i < 50 && !said.contains(-1); i++) Thread.sleep(50);
        Thread.sleep(3500);
        assertFalse(stopped.get(), "never halted");
        assertEquals(-1, said.get(said.size() - 1), "players hear it is off: " + said);
        assertFalse(Restart.scheduled());
    }
}
