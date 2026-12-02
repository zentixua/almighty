package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * E0.3: a message a worker takes ({@code requests.take}, {@code requests.heartbeat}) within {@code feed.away_seconds}
 * gets no "is away right now" notice; one nobody reads or takes still does; reading the feed still counts.
 */
class AwayTimerTest {
    private final UUID ann = UUID.randomUUID(), bob = UUID.randomUUID();

    @Test
    void aTakenMessageIsNotReportedAway() {
        AwayTimer t = new AwayTimer();
        t.add(5, "gm", ann, 30_000);
        t.add(6, "gm", bob, 30_000);
        t.taken("gm", ann);
        assertEquals(List.of(), t.due(29_999, agent -> Long.MIN_VALUE, agent -> false), "before the deadline nobody is told");
        assertEquals(List.of(bob), t.due(30_000, agent -> Long.MIN_VALUE, agent -> false), "only the message nobody took");
        assertFalse(t.has(ann) || t.has(bob));
    }

    @Test
    void anotherAgentsTakeLeavesIt() {
        AwayTimer t = new AwayTimer();
        t.add(5, "gm", ann, 30_000);
        t.taken("builder", ann);
        assertEquals(List.of(ann), t.due(30_000, agent -> Long.MIN_VALUE, agent -> false));
    }

    @Test
    void readingTheFeedStillCounts() {
        AwayTimer t = new AwayTimer();
        t.add(5, "gm", ann, 30_000);
        t.add(9, "gm", bob, 30_000);
        assertEquals(List.of(bob), t.due(30_000, agent -> agent.equals("gm") ? 5 : Long.MIN_VALUE, agent -> false), "read up to 5: Ann's was read");
    }

    /** An agent working through requests is not away: its queue is its owner's limits, told by the status line. */
    @Test
    void anAgentServingRequestsIsNotAway() {
        AwayTimer t = new AwayTimer();
        t.add(5, "gm", ann, 30_000);
        t.add(6, "other", bob, 30_000);
        assertEquals(List.of(bob), t.due(30_000, agent -> Long.MIN_VALUE, agent -> agent.equals("gm")));
        assertFalse(t.has(ann), "forgotten, never told");
    }
}
