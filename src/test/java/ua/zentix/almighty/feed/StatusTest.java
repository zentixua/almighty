package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Brief X5 (VISION V2, V4): a player's line holds while a worker holds their request, shows their place in line only
 * while the owner's limits hold it back, and never ends in silence where the agent works through requests.
 */
class StatusTest {
    private static final long T = 1_000_000;

    private static Status.Shown thinking() {
        return new Status.Shown(Status.Line.THINKING, T + Status.HOLD_MS);
    }

    private static Requests.View leased() {
        return new Requests.View(true, true, 0, 0, null);
    }

    private static Requests.View queued(long lostAt, int position, String limit) {
        return new Requests.View(true, false, lostAt, position, limit);
    }

    @Test
    void aHeldRequestKeepsTheLineFarPastTheOldTenSeconds() {
        Status.Shown s = thinking();
        for (long t = T; t < T + 10 * Status.HOLD_MS; t += 500) assertEquals(Status.Outcome.KEEP, Status.step(s, leased(), t));
        assertEquals(Status.Line.THINKING, s.line);
    }

    @Test
    void withoutRequestsTheLineLastsTheHoldThenEndsQuietly() {
        Status.Shown s = thinking();
        assertEquals(Status.Outcome.KEEP, Status.step(s, null, T + 10_000), "longer than the old 10 s");
        assertEquals(Status.Outcome.END, Status.step(s, null, T + Status.HOLD_MS));
        Status.Shown legacy = thinking();
        assertEquals(Status.Outcome.END, Status.step(legacy, new Requests.View(false, false, 0, 0, null), T + Status.HOLD_MS),
                "an agent that does not work through requests: the old quiet end");
    }

    @Test
    void aPlaceInLineOnlyWhileALimitHolds() {
        Status.Shown s = thinking();
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(0, 0, null), T + 1000));
        assertEquals(Status.Line.THINKING, s.line, "queued with no limit: no place in line");
        s.dirty = false;
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(0, 3, "workers"), T + 2000));
        assertEquals(Status.Line.QUEUED, s.line);
        assertEquals(3, s.position);
        assertTrue(s.dirty, "sent at once");
        // Behind a limit the line holds as long as the limit does.
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(0, 2, "budget"), T + 5 * Status.HOLD_MS));
        assertEquals(Status.Line.QUEUED_BUDGET, s.line);
        assertEquals(2, s.position);
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(0, 0, null), T + 5 * Status.HOLD_MS + 500));
        assertEquals(Status.Line.THINKING, s.line, "the limit lifted: thinking again");
        assertEquals(Status.Outcome.KEEP, Status.step(s, leased(), T + 6 * Status.HOLD_MS));
    }

    @Test
    void aLostLeaseIsToldAfterTheGrace() {
        Status.Shown s = thinking();
        long lost = T + 3000;
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(lost, 0, null), lost + Status.LOST_GRACE_MS - 1),
                "another worker may still take it");
        assertEquals(Status.Outcome.LOST, Status.step(s, queued(lost, 0, null), lost + Status.LOST_GRACE_MS));
    }

    @Test
    void aRequestNobodyTakesIsToldNotDropped() {
        Status.Shown s = new Status.Shown(Status.Line.ON_IT, T + Status.HOLD_MS);
        assertEquals(Status.Outcome.KEEP, Status.step(s, queued(0, 0, null), T + Status.HOLD_MS - 1));
        assertEquals(Status.Outcome.WAITING, Status.step(s, queued(0, 0, null), T + Status.HOLD_MS));
    }

    /** E8.4: the player reads which limit holds them: one line per reason. */
    @Test
    void eachLimitHasItsOwnLine() {
        assertEquals(Status.Line.QUEUED, Status.Line.queued("workers"));
        assertEquals(Status.Line.QUEUED_BUDGET, Status.Line.queued("budget"));
        assertEquals(Status.Line.QUEUED_MODEL, Status.Line.queued("model_limit"));
        assertEquals(Status.Line.QUEUED_TPS, Status.Line.queued("tps"));
        assertEquals(Status.Line.QUEUED_CAPACITY, Status.Line.queued("capacity"));
        for (Status.Line l : Status.Line.values()) {
            if (l.queued()) assertTrue(l.key.startsWith("almighty.status.queued"), l.key);
        }
    }
}
