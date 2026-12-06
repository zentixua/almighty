package ua.zentix.almighty.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Status {@code tps} and the lag guard read the measured tick rate, not one derived from the average tick time (06.12
 * session, B3: status said 16 TPS from mspt 61 while the server ran 7, and the guard stayed off).
 */
class TickRateTest {
    private static final long MS = 1_000_000L;

    /** Ticks of 30 ms work that start 140 ms apart: ~7 TPS measured, and the guard trips although mspt is 30. */
    @Test
    void timeBetweenTicksIsLag() {
        TickRate rate = new TickRate();
        LagGuard guard = new LagGuard();
        long t = 0;
        boolean tripped = false;
        for (int i = 0; i < 200; i++, t += 140 * MS) {
            rate.started(t);
            double read = rate.guardMspt(30, 20, TickRate.SHORT_NANOS, t + 30 * MS);
            tripped |= guard.update(read, 50, (t + 30 * MS) / MS);
        }
        double tps = rate.tps(TickRate.SHORT_NANOS, t);
        assertEquals(7.1, tps, 0.2, "measured over 5 s");
        assertTrue(tripped && guard.lagging(), "the guard reads the measured period");
    }

    /** A healthy server, a fraction of a tick behind (the count's rounding, 19.9 TPS), reads as its mspt: no guard. */
    @Test
    void aHealthyServerIsNoLag() {
        TickRate rate = new TickRate();
        LagGuard guard = new LagGuard();
        long t = 0;
        for (int i = 0; i < 2000; i++, t += 50 * MS + (i % 3 == 0 ? 2 * MS : 0)) {
            rate.started(t);
            guard.update(rate.guardMspt(20, 20, TickRate.SHORT_NANOS, t + 20 * MS), 50, (t + 20 * MS) / MS);
        }
        assertEquals(19.7, rate.tps(TickRate.SHORT_NANOS, t), 0.4);
        assertEquals(20, rate.guardMspt(20, 20, TickRate.SHORT_NANOS, t), 1e-9, "within a tick per second of the rate");
        assertFalse(guard.lagging());
    }

    /** The minute window, a server that has run less than the window, and too few ticks to read. */
    @Test
    void windows() {
        TickRate rate = new TickRate();
        assertTrue(Double.isNaN(rate.tps(TickRate.SHORT_NANOS, 0)), "nothing to read yet");
        long t = 0;
        // 30 s at 20 TPS, then 30 s at 5 TPS.
        for (; t < 30_000 * MS; t += 50 * MS) rate.started(t);
        assertEquals(20, rate.tps(TickRate.LONG_NANOS, t), 0.1, "the server ran 30 s: the rate over those");
        for (; t < 60_000 * MS; t += 200 * MS) rate.started(t);
        assertEquals(4.8, rate.tps(TickRate.SHORT_NANOS, t), 0.05, "24 ticks started in the last 5 s");
        assertEquals(12.5, rate.tps(TickRate.LONG_NANOS, t), 0.2);
        // A stall: no tick for 4 s reads in the 5 s window at once.
        assertEquals(0.8, rate.tps(TickRate.SHORT_NANOS, t + 4_000 * MS), 0.05);
    }
}
