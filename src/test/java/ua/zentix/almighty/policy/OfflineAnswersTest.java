package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Offline permission answers never wait for the handler (stability audit M10): asked in the background, cached. */
class OfflineAnswersTest {
    private final List<Runnable> queued = new ArrayList<>();
    private final AtomicLong now = new AtomicLong(1_000);
    private final OfflineAnswers<Boolean> answers = new OfflineAnswers<>(queued::add, now::get);
    private final UUID bob = UUID.randomUUID();

    /** The answer for this generation; null: none for it yet. */
    private Boolean current(long generation, java.util.function.Supplier<Boolean> ask) {
        var a = answers.get(bob, generation, ask);
        return a.current() ? a.value() : null;
    }

    @Test
    void firstAskReturnsAtOnceAndTheAnswerCountsOnceKnown() {
        AtomicInteger asked = new AtomicInteger();
        assertNull(current(0, () -> {
            asked.incrementAndGet();
            return true;
        }), "no answer yet: the ladder decides; the handler was not called on this thread");
        assertEquals(0, asked.get());
        assertNull(current(0, () -> true), "still asking: not asked twice");
        assertEquals(1, queued.size());
        queued.remove(0).run();
        assertEquals(1, asked.get());
        assertEquals(Boolean.TRUE, current(0, () -> false));
        assertTrue(queued.isEmpty(), "a fresh answer is not asked again");
    }

    @Test
    void staleAnswersAreRefreshedInTheBackground() {
        current(0, () -> true);
        queued.remove(0).run();
        now.addAndGet(OfflineAnswers.FRESH_MS);
        assertEquals(Boolean.TRUE, current(0, () -> false), "the old answer while asking again");
        queued.remove(0).run();
        assertEquals(Boolean.FALSE, current(0, () -> false));
    }

    @Test
    void aFailingHandlerLeavesTheLadderInCharge() {
        current(0, () -> {
            throw new IllegalStateException("no handler yet");
        });
        queued.remove(0).run();
        assertNull(current(0, () -> true));
    }

    @Test
    void aPolicyOrRoleChangeDropsTheAnswers() {
        current(0, () -> true);
        queued.remove(0).run();
        assertEquals(Boolean.TRUE, current(0, () -> true));
        assertNull(current(1, () -> false), "a role changed: the ladder decides until the new answer");
        queued.remove(0).run();
        assertEquals(Boolean.FALSE, current(1, () -> true));
    }

    /** Review of #95: an ask still running for an old generation does not leave the new one unanswered. */
    @Test
    void aChangeWhileAskingStartsItsOwnAsk() {
        current(0, () -> true);
        assertNull(current(1, () -> false), "changed while the first ask runs");
        assertEquals(2, queued.size(), "the new generation asks too");
        queued.remove(0).run();
        assertNull(current(1, () -> false), "the old answer does not count for the new generation");
        queued.remove(0).run();
        assertEquals(Boolean.FALSE, current(1, () -> false));
    }

    /** The last answer stays readable over a change, marked as not for it: a known "no" holds until the new one ({@code Nodes}). */
    @Test
    void theLastAnswerOutlivesAChange() {
        current(0, () -> false);
        queued.remove(0).run();
        var a = answers.get(bob, 1, () -> true);
        assertEquals(Boolean.FALSE, a.value());
        assertFalse(a.current(), "asked again");
        queued.remove(0).run();
        assertEquals(Boolean.TRUE, current(1, () -> true));
    }

    /** What was read as they left counts at once, nothing is asked while it is fresh. */
    @Test
    void anAnswerReadAsTheyLeftCountsAtOnce() {
        answers.put(bob, 3, true);
        assertEquals(Boolean.TRUE, current(3, () -> false));
        assertTrue(queued.isEmpty());
        now.addAndGet(OfflineAnswers.FRESH_MS);
        assertEquals(Boolean.TRUE, current(3, () -> false));
        assertEquals(1, queued.size(), "asked again once stale");
    }

    /** A plugin built for another permission API (LuckPerms on NeoForge 26.4.1): the ask ends and is made again later. */
    @Test
    void aPluginThatCannotAnswerIsAskedAgain() {
        current(0, () -> false);
        queued.remove(0).run();
        now.addAndGet(OfflineAnswers.FRESH_MS);
        current(0, () -> {
            throw new AbstractMethodError("built for another API");
        });
        queued.remove(0).run();
        assertEquals(Boolean.FALSE, answers.get(bob, 0, () -> true).value(), "the known no stays");
        assertEquals(1, queued.size(), "and it is asked again");
        queued.remove(0).run();
        assertEquals(Boolean.TRUE, current(0, () -> true));
    }
}
