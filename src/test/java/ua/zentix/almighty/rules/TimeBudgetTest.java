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
        time.charge(heldMs * MS, cpuMs * MS, true);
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

    /** The real case: fires of almost no work, one of them stopped for 147 ms; also a pause of seconds, and one every 12 seconds. */
    @Test
    void aPauseIsNotCharged() {
        for (int tick = 0; tick < 4000; tick++) {
            long pause = tick == 10 ? 147 : tick == 100 ? 5000 : tick >= 200 && tick % 240 == 0 ? 138 : 0;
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
                t.charge(wait * MS, 0, true);
                held += wait;
                why = t.over(tick);
            }
            assertTrue(why != null && why.contains("without computing 10 times"), wait + ": " + why);
            assertTrue(held <= 10 * (100 + wait), wait + ": held " + held);
        }
    }

    /** A rule that fires seldom and waits long each time: the time between its fires does not end the row. */
    @Test
    void aSeldomRuleThatWaitsTurnsOff() {
        for (int i = 0; i < 9; i++) assertNull(fire(i * 1200L, 3000, 1), "fire " + i);
        assertTrue(fire(9 * 1200L, 3000, 1) != null);
    }

    /** Cheap fires between the waits, of its script or of a condition that does not hold, do not hide them. */
    @Test
    void waitsBetweenCheapFiresTurnItOff() {
        for (int every : new int[] {10, 20, 40, 160, 1200}) {
            TimeBudget t = new TimeBudget(5);
            // Up to a wait every 160 ticks its script runs each tick; at one a minute only its condition is asked in between.
            boolean runs = every <= 160;
            int waits = 0;
            String why = null;
            for (int tick = 0; tick < 20 * every && why == null; tick++) {
                boolean wait = tick % every == 0;
                if (wait) waits++;
                t.window(tick);
                t.charge(wait ? 3000 * MS : MS / 50, MS / 50, wait || runs);
                why = t.over(tick);
            }
            assertTrue(why != null, "every " + every);
            assertTrue(waits == 10, "every " + every + ": " + waits);
        }
    }

    /** Windows shows CPU time in steps of about 16 ms: a step never charges a short fire with more than it held. */
    @Test
    void aCoarseCpuClockNeverChargesMoreThanTheWallClock() {
        for (int tick = 0; tick < 2000; tick++) assertNull(fire(tick, 1, 16), "tick " + tick);
    }

    /** A guard stays on past its budget, but not when it alone fills every tick of the window. */
    @Test
    void wholeTicksAreFarPastABudget() {
        TimeBudget b = new TimeBudget(5);
        b.window(0);
        b.charge(400_000_000L, 400_000_000L, true);
        assertTrue(b.over(1) != null && !b.wholeTicks());
        b.charge(600_000_000L, 600_000_000L, true);
        assertTrue(b.wholeTicks());
    }
}
