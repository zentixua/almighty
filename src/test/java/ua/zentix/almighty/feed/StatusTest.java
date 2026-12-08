package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * gm-sessions WP3 (VISION V2, V4): a player's line holds while the host has taken their line to a mind, shows their
 * place only while a hold (busy, budget) keeps it back, and never ends in silence: a line no host took is told.
 */
class StatusTest {
    private static final long T = 1_000_000;

    private static Status.Shown thinking() {
        return new Status.Shown(Status.Line.THINKING, T + Status.HOLD_MS);
    }

    private static ua.zentix.almighty.mind.Host.Waiting taken() {
        return new ua.zentix.almighty.mind.Host.Waiting(true, 0, null);
    }

    private static ua.zentix.almighty.mind.Host.Waiting waiting(int position, String limit) {
        return new ua.zentix.almighty.mind.Host.Waiting(false, position, limit);
    }

    @Test
    void aTakenLineKeepsTheStatusFarPastTheHold() {
        Status.Shown s = thinking();
        for (long t = T; t < T + 10 * Status.HOLD_MS; t += 500) assertEquals(Status.Outcome.KEEP, Status.step(s, taken(), t));
        assertEquals(Status.Line.THINKING, s.line);
    }

    @Test
    void withoutALineToAMindTheStatusLastsTheHoldThenEndsQuietly() {
        Status.Shown s = thinking();
        assertEquals(Status.Outcome.KEEP, Status.step(s, null, T + 10_000), "longer than the old 10 s");
        assertEquals(Status.Outcome.END, Status.step(s, null, T + Status.HOLD_MS));
    }

    @Test
    void aPlaceInLineOnlyWhileAHoldKeepsItBack() {
        Status.Shown s = thinking();
        assertEquals(Status.Outcome.KEEP, Status.step(s, waiting(0, null), T + 1000));
        assertEquals(Status.Line.THINKING, s.line, "not held: no place in line");
        s.dirty = false;
        assertEquals(Status.Outcome.KEEP, Status.step(s, waiting(3, "busy"), T + 2000));
        assertEquals(Status.Line.QUEUED, s.line);
        assertEquals(3, s.position);
        assertTrue(s.dirty, "sent at once");
        // Behind a hold the line stays as long as the hold does.
        assertEquals(Status.Outcome.KEEP, Status.step(s, waiting(2, "budget"), T + 5 * Status.HOLD_MS));
        assertEquals(Status.Line.QUEUED_BUDGET, s.line);
        assertEquals(2, s.position);
        assertEquals(Status.Outcome.KEEP, Status.step(s, waiting(0, null), T + 5 * Status.HOLD_MS + 500));
        assertEquals(Status.Line.THINKING, s.line, "the hold lifted: thinking again");
        assertEquals(Status.Outcome.KEEP, Status.step(s, taken(), T + 6 * Status.HOLD_MS));
    }

    @Test
    void aLineNobodyTakesIsToldNotDropped() {
        Status.Shown s = new Status.Shown(Status.Line.ON_IT, T + Status.HOLD_MS);
        assertEquals(Status.Outcome.KEEP, Status.step(s, waiting(0, null), T + Status.HOLD_MS - 1));
        assertEquals(Status.Outcome.WAITING, Status.step(s, waiting(0, null), T + Status.HOLD_MS));
    }

    /**
     * Game 08.12: a hold whose end the host named, with at least {@link Status#TELL_HELD_MS} left, goes to chat once
     * (the actionbar alone hid a weekly model limit); a short or endless hold does not; a later end is told again.
     */
    @Test
    void aLongHoldWithItsEndIsToldInChatOnce() {
        Status.Shown s = thinking();
        var held = new ua.zentix.almighty.mind.Host.Waiting(false, 1, "model_limit", T + 3_600_000, 3_600_000);
        assertEquals(Status.Outcome.KEEP, Status.step(s, held, T + 1000));
        assertTrue(Status.tellHeld(s, held), "told");
        assertFalse(Status.tellHeld(s, held), "once");
        var later = new ua.zentix.almighty.mind.Host.Waiting(false, 1, "model_limit", T + 7_200_000, 7_200_000);
        assertTrue(Status.tellHeld(s, later), "a later end is a new hold");
        Status.Shown t = thinking();
        var brief = new ua.zentix.almighty.mind.Host.Waiting(false, 1, "model_limit", T + 30_000, 30_000);
        Status.step(t, brief, T + 1000);
        assertFalse(Status.tellHeld(t, brief), "a short hold stays on the actionbar");
        var endless = waiting(1, "model_limit");
        assertFalse(Status.tellHeld(t, endless), "no end named: nothing to tell");
        assertFalse(Status.tellHeld(thinking(), taken()), "not held");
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
