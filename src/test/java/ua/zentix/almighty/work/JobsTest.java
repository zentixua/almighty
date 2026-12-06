package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The tick budget between agents (plan S6, F2): one agent's huge build never starves another's. */
class JobsTest {
    /** A job of {@code units} work units, each costing 1 ms on the test clock. */
    private static class Units extends Job {
        final AtomicLong clock;
        long left;
        int done;

        Units(AtomicLong clock, long units) {
            super("test");
            this.clock = clock;
            this.left = units;
        }

        @Override
        protected void step(Budget budget) {
            running();
            do {
                clock.addAndGet(1_000_000L);
                done++;
                if (--left == 0) {
                    finish();
                    return;
                }
            } while (budget.left());
        }

        @Override
        protected void release() {}

        @Override
        protected void details(JsonObject out) {}
    }

    /**
     * VISION V21 (X4's E1 rerun): many workers share one token, so the job bound counts per worker, under a bound for
     * the whole agent; calls naming no worker share one count, as before.
     */
    @Test
    void jobBoundCountsPerWorkerUnderTheAgentBound() throws Exception {
        AtomicLong t = new AtomicLong();
        Jobs jobs = new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
        for (int i = 0; i < Jobs.MAX_PER_WORKER; i++) jobs.submit(new Units(t, 1), "gm", null, "w1");
        ua.zentix.almighty.bridge.RpcException full = org.junit.jupiter.api.Assertions.assertThrows(
                ua.zentix.almighty.bridge.RpcException.class, () -> jobs.admit("gm", "w1"));
        assertEquals(429, full.status());
        jobs.admit("gm", "w2");
        jobs.admit("gm", null);
        jobs.admit("other", "w1");
        for (int w = 2; jobs.active().size() < Jobs.MAX_PER_AGENT; w++) {
            for (int i = 0; i < Jobs.MAX_PER_WORKER && jobs.active().size() < Jobs.MAX_PER_AGENT; i++) {
                jobs.submit(new Units(t, 1), "gm", null, "w" + w);
            }
        }
        org.junit.jupiter.api.Assertions.assertThrows(ua.zentix.almighty.bridge.RpcException.class,
                () -> jobs.admit("gm", "fresh"));
        jobs.admit("other", "fresh");
        for (int i = 0; i < Jobs.MAX_PER_WORKER; i++) jobs.submit(new Units(t, 1), "solo", null, null);
        org.junit.jupiter.api.Assertions.assertThrows(ua.zentix.almighty.bridge.RpcException.class,
                () -> jobs.admit("solo", null));
    }

    @Test
    void oneAgentKeepsSubmissionOrder() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
        Units big = jobs.submit(new Units(t, 1000), "a", null);
        Units small = jobs.submit(new Units(t, 2), "a", null);
        jobs.tick(3_000_000L);
        assertEquals(3, big.done);
        assertEquals(0, small.done);
    }

    @Test
    void severalAgentsShareEachTick() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
        Units big = jobs.submit(new Units(t, 1000), "a", null);
        Units small = jobs.submit(new Units(t, 4), "b", null);
        for (int tick = 0; tick < 4 && !small.state().finished(); tick++) jobs.tick(4_000_000L);
        assertTrue(small.state().finished(), "the second agent's build finishes beside the first's");
        assertTrue(big.done > 0 && !big.state().finished());
        // Within the budget: 4 ms a tick, each agent at most its share plus one unit.
        long before = t.get();
        Units more = jobs.submit(new Units(t, 1000), "b", null);
        jobs.tick(4_000_000L);
        assertTrue(t.get() - before <= 6_000_000L, "one tick took " + (t.get() - before) / 1_000_000 + " ms");
        assertTrue(more.done > 0);
    }

    @Test
    void pausedAgentsJobsWait() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
        jobs.paused(j -> j.agent().equals("a"));
        Units frozen = new Units(t, 10) {
            @Override
            public boolean effects() {
                return true;
            }
        };
        jobs.submit(frozen, "a", null);
        Units other = jobs.submit(new Units(t, 2), "b", null);
        jobs.tick(3_000_000L);
        assertEquals(0, frozen.done);
        assertTrue(other.state().finished());
    }
}
