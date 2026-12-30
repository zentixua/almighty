package ua.zentix.almighty.rules;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What of a rule's time counts against its budget of 5 ms a tick, 100 ms a window: its work at once, waiting when it goes on, a pause never. */
class TimeBudgetTest {
    private static final long MS = 1_000_000L;
    private final TimeBudget time = new TimeBudget(5);

    /** One fire in {@code tick}; why it is over, or null. */
    private String fire(long tick, long heldMs, long cpuMs) {
        time.window(tick);
        time.charge(heldMs * MS, cpuMs * MS);
        return time.over(tick);
    }

    @Test
    void itsOwnWorkTurnsItOffWithinTheWindow() {
        for (int tick = 0; tick < 16; tick++) assertNull(fire(tick, 6, 6), "tick " + tick);
        String why = fire(16, 6, 6);
        assertTrue(why != null && why.startsWith("102.0 ms over 20 ticks with a budget of 5.0 ms per tick"), why);
    }

    @Test
    void workWithinTheBudgetGoesOnForever() {
        for (int tick = 0; tick < 2000; tick++) assertNull(fire(tick, 5, 5), "tick " + tick);
    }

    /** The real case: fires of almost no work, one of them stopped for 147 ms; also a pause of seconds, and one every other second. */
    @Test
    void aPauseIsNotCharged() {
        for (int tick = 0; tick < 4000; tick++) {
            long pause = tick == 10 ? 147 : tick == 100 ? 5000 : tick >= 200 && tick % 40 == 0 ? 138 : 0;
            assertNull(fire(tick, 1 + pause, 1), "tick " + tick);
        }
    }

    @Test
    void waitingEachTimeTurnsItOff() {
        for (long wait : new long[] {8, 80, 3000}) {
            TimeBudget t = new TimeBudget(5);
            String why = null;
            long held = 0;
            for (int tick = 0; tick < 400 && why == null; tick++) {
                t.window(tick);
                t.charge(wait * MS, 0);
                held += wait;
                why = t.over(tick);
            }
            assertTrue(why != null && why.contains("without computing 10 times in a row"), wait + ": " + why);
            assertTrue(held <= 10 * (100 + wait), wait + ": held " + held);
        }
    }

    /** A rule that fires seldom and waits long each time: the time between its fires does not end the row. */
    @Test
    void aSeldomRuleThatWaitsTurnsOff() {
        for (int i = 0; i < 9; i++) assertNull(fire(i * 1200L, 3000, 1), "fire " + i);
        assertTrue(fire(9 * 1200L, 3000, 1) != null);
    }

    /** Windows shows CPU time in steps of about 16 ms: a step never charges a short fire with more than it held. */
    @Test
    void aCoarseCpuClockNeverChargesMoreThanTheWallClock() {
        for (int tick = 0; tick < 2000; tick++) assertNull(fire(tick, 1, 16), "tick " + tick);
    }
}
