package ua.zentix.almighty.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BUG-329: a stream of heavy world calls must not push the server behind its tick schedule until vanilla's watchdog
 * (60 s behind) stops it. The simulation replays E8.3's load run: a 1 s snapshot script always queued.
 */
class PacerTest {
    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;

    @Test
    void shortCallsAreNeverPaced() {
        Pacer p = new Pacer();
        assertEquals(0, p.ran(0, 40 * MS, TICK, 7));
        assertTrue(p.ready(7));
    }

    @Test
    void aLongCallWaitsTheTicksThatRepayItsOverrun() {
        Pacer p = new Pacer();
        p.own(5 * MS);
        // 955 ms over (the call and the server's own 5 ms, past 50), 45 ms repaid per tick: 22 ticks after this one.
        assertEquals(22, p.ran(0, 1000 * MS, TICK, 100));
        assertFalse(p.ready(100));
        assertFalse(p.ready(122));
        assertTrue(p.ready(123));
        assertTrue(p.ready(123), "and stays ready");
    }

    @Test
    void aBusyServerWaitsLongerButNeverForever() {
        Pacer p = new Pacer();
        p.own(200 * MS);   // the server itself is past the tick length: each tick still counts as a tenth repaid
        assertEquals(230, p.ran(0, 1000 * MS, TICK, 0));
        assertFalse(p.ready(230));
        assertTrue(p.ready(231));
    }

    @Test
    void backToBackHeavyCallsStayFarFromTheWatchdog() {
        for (long own : new long[] {5, 30, 40, 45}) {
            assertTrue(maxLagMs(null, own) > 60_000, own + " ms ticks without pacing: the server falls past the watchdog's 60 s");
            long paced = maxLagMs(new Pacer(), own);
            assertTrue(paced < 2_000, own + " ms ticks with pacing stay within about one call of the schedule: " + paced + " ms");
        }
    }

    /**
     * Ten minutes of vanilla's loop: the schedule moves one tick length per tick, a tick runs at once while behind (else
     * sleeps until due), the server's own work takes {@code ownMs}, and the GM runs one queued 1 s call per tick when
     * allowed. Vanilla's "Can't keep up" jump (2 s behind, every 15 s of scheduled time) is modelled too.
     */
    private static long maxLagMs(Pacer pacer, long ownMs) {
        long now = 0, next = 0, lastWarn = 0, maxLag = 0, tick = 0;
        while (now < 600_000 * MS) {
            if (now < next) now = next;
            now += ownMs * MS;
            if (pacer != null) pacer.own(ownMs * MS);
            if (pacer == null || pacer.ready(tick)) {
                long start = now;
                now += 1000 * MS;
                if (pacer != null) pacer.ran(start, now, TICK, tick);
            }
            next += TICK;
            tick++;
            long behind = now - next;
            maxLag = Math.max(maxLag, behind);
            if (behind > 2000 * MS && next - lastWarn >= 15_000 * MS) {
                next += behind / TICK * TICK;
                lastWarn = next;
            }
        }
        return maxLag / MS;
    }
}
