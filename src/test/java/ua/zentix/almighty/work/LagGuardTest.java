package ua.zentix.almighty.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Lag guard: on after 10 s above the target tick length, off after 10 s below; short spikes change nothing. */
class LagGuardTest {
    @Test
    void holdsForTenSeconds() {
        LagGuard g = new LagGuard();
        long t = 0;
        for (; t < LagGuard.HOLD_MS; t += 50) assertFalse(g.update(80, 50, t), "not yet at " + t);
        assertTrue(g.update(80, 50, t));
        assertTrue(g.lagging());
        // A short dip does not release it.
        g.update(20, 50, t += 50);
        g.update(80, 50, t += 50);
        assertTrue(g.lagging());
        long start = t;
        for (t += 50; t - start <= LagGuard.HOLD_MS + 50; t += 50) g.update(20, 50, t);
        assertFalse(g.lagging());
    }

    @Test
    void spikesIgnored() {
        LagGuard g = new LagGuard();
        for (long t = 0; t < 60_000; t += 50) g.update(t % 5000 < 4000 ? 80 : 10, 50, t);
        assertFalse(g.lagging(), "lag that never lasts 10 s straight does not trip the guard");
    }

    /** G3: the owner's margin and hold; a modpack at 55-60 ms with a 15 ms margin never trips it. */
    @Test
    void theOwnersMarginAndHold() {
        LagGuard g = new LagGuard();
        for (long t = 0; t <= 60_000; t += 50) g.update(58, 50, t, 15, 10_000);
        assertFalse(g.lagging(), "58 ms under a 15 ms margin is no lag");
        long t = 0;
        for (; t < 30_000; t += 50) assertFalse(g.update(70, 50, t, 15, 30_000), "a 30 s hold: not yet at " + t);
        assertTrue(g.update(70, 50, t, 15, 30_000), "past the margin for the owner's 30 s");
    }

    @Test
    void followsTheTickRate() {
        LagGuard g = new LagGuard();
        for (long t = 0; t <= LagGuard.HOLD_MS + 50; t += 50) g.update(60, 100, t);
        assertFalse(g.lagging(), "60 ms is no lag at /tick rate 10");
        for (long t = 0; t <= LagGuard.HOLD_MS + 50; t += 50) g.update(30, 25, t);
        assertTrue(g.lagging(), "30 ms is lag at /tick rate 40");
    }
}
