package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    /**
     * A job that ends unheard is news to the mind that started it ({@code mind/News} reads the mark; contributing/
     * architecture/minds.md): an end no call waited for is marked once, a heard or cancelled one never, one call's crowd
     * of jobs once and its first failure before that, and what a rule's fire started only when it failed.
     */
    @Test
    void anEndNobodyWaitedForIsNewsOnce(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        AtomicLong t = new AtomicLong();
        var streams = new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get);
        java.util.List<JsonObject> news = new java.util.ArrayList<>();
        streams.listen(e -> {
            if (e.has("unasked")) news.add(e);
        });
        Jobs jobs = new Jobs(streams, t::get);

        Units alone = jobs.submit(new Units(t, 1), "gm", null);
        jobs.tick(1_000_000_000L);
        assertEquals(1, news.size(), "nobody waited: " + news);
        assertEquals(alone.id(), news.getFirst().get("job").getAsLong());
        assertEquals("done", news.getFirst().get("state").getAsString());

        news.clear();
        Units heard = jobs.submit(new Units(t, 1), "gm", null);
        heard.awaited(heard.done());
        jobs.tick(1_000_000_000L);
        assertTrue(heard.state().finished() && news.isEmpty(), "the waiting call hears it: " + news);

        Units late = jobs.submit(new Units(t, 1), "gm", null);
        var gaveUp = new java.util.concurrent.CompletableFuture<Void>();
        late.awaited(gaveUp);
        gaveUp.complete(null);
        jobs.tick(1_000_000_000L);
        assertEquals(1, news.size(), "a call that gave up waiting heard nothing: " + news);

        news.clear();
        jobs.cancel(jobs.submit(new Units(t, 1), "gm", null).id());
        assertTrue(news.isEmpty(), "whoever cancelled it knows: " + news);

        ua.zentix.almighty.audit.Journal journal = new ua.zentix.almighty.audit.Journal(dir);
        var call = journal.begin("gm", "undo", null);
        ua.zentix.almighty.audit.Journal.with(call, () -> {
            // Some end in the same tick, some later.
            for (int i = 0; i < 30; i++) jobs.submit(new Units(t, 1 + i % 3 * 5L), "gm", null);
            return null;
        });
        while (jobs.running() > 0) jobs.tick(20_000_000L);
        assertEquals(1, news.size(), "thirty jobs of one call: " + news);

        news.clear();
        ua.zentix.almighty.audit.Journal.with(call, () -> {
            for (int i = 0; i < 5; i++) jobs.submit(new Failing(t), "gm", null);
            return null;
        });
        jobs.tick(1_000_000_000L);
        assertEquals(java.util.List.of("failed", "failed"), news.stream().map(e -> e.get("state").getAsString()).toList(),
                "five failures of one call: the first, and the call's end");
        call.release();

        news.clear();
        var fire = journal.begin("gm", "rule wave", null);
        fire.fires = true;
        ua.zentix.almighty.audit.Journal.with(fire, () -> jobs.submit(new Units(t, 1), "gm", null));
        jobs.tick(1_000_000_000L);
        assertTrue(news.isEmpty(), "a rule's fire is nobody's call: " + news);
        for (int i = 0; i < 5; i++) {
            ua.zentix.almighty.audit.Journal.with(fire, () -> jobs.submit(new Failing(t), "gm", null));
            jobs.tick(1_000_000_000L);
        }
        assertEquals(1, news.size(), "its first failure is told: " + news);
        fire.release();
    }

    /**
     * A script is the job its call answered with, what it builds beside itself is not: the script's own end is told
     * whatever its builds do (one failed before, one still runs, one is cancelled after it), and a build that outlives
     * it speaks last.
     */
    @Test
    void aScriptsOwnEndIsAlwaysTold(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        for (boolean fails : new boolean[] {true, false}) {
            for (boolean cancelled : new boolean[] {true, false}) {
                AtomicLong t = new AtomicLong();
                var streams = new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get);
                java.util.List<String> news = new java.util.ArrayList<>();
                streams.listen(e -> {
                    if (e.has("unasked")) news.add(e.get("job").getAsLong() + " " + e.get("state").getAsString());
                });
                Jobs jobs = new Jobs(streams, t::get);
                ua.zentix.almighty.audit.Journal journal = new ua.zentix.almighty.audit.Journal(dir.resolve(fails + "-" + cancelled));
                var call = journal.begin("gm", "script", null);
                boolean[] over = {false};
                Units script = new Units(t, 1) {
                    @Override
                    protected void step(Budget budget) {
                        if (!over[0]) return;
                        if (fails) fail("thrown");
                        else finish();
                    }
                };
                ua.zentix.almighty.audit.Journal.with(call, () -> jobs.submit(script, "gm", null));
                call.joinsCalls = true;
                Units[] builds = new Units[2];
                ua.zentix.almighty.audit.Journal.with(call, () -> {
                    jobs.submit(new Units(t, 1), "gm", null);
                    builds[0] = jobs.submit(new Failing(t), "gm", null);
                    builds[1] = jobs.submit(new Units(t, 1_000), "gm", null);
                    return null;
                });
                jobs.tick(20_000_000L);
                assertEquals(java.util.List.of(builds[0].id() + " failed"), news, "while it runs, only the first failure");
                over[0] = true;
                jobs.tick(20_000_000L);
                assertTrue(script.state().finished() && !builds[1].state().finished(), "the script ends beside its build");
                assertEquals(script.id() + (fails ? " failed" : " done"), news.getLast(), "its own end: " + news);
                assertEquals(2, news.size(), news.toString());
                if (cancelled) jobs.cancel(builds[1].id());
                while (jobs.running() > 0) jobs.tick(1_000_000_000L);
                assertEquals(cancelled ? 2 : 3, news.size(), "what outlived it: " + news);
                call.release();
            }
        }
    }

    /** A job that writes and fails at its first step. */
    private static final class Failing extends Units {
        Failing(AtomicLong clock) {
            super(clock, 1);
        }

        @Override
        public boolean effects() {
            return true;
        }

        @Override
        protected void step(Budget budget) {
            fail("no");
        }
    }

    /** A build: its requester must keep {@code build} while it runs. */
    private static final class Build extends Units {
        Build(AtomicLong clock, long units) {
            super(clock, units);
        }

        @Override
        public ua.zentix.almighty.policy.Node needs() {
            return ua.zentix.almighty.policy.Node.BUILD;
        }

        @Override
        public boolean effects() {
            return true;
        }
    }

    /**
     * 06.12 P1: a build whose requester lost the right it needs is held in place (not run, not ended), told once; it
     * goes on when the right comes back, and someone whose rights cover it can adopt it.
     */
    @Test
    void aBuildWaitsWhileItsRequesterLacksTheRight() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
        java.util.UUID ann = java.util.UUID.randomUUID(), bob = java.util.UUID.randomUUID();
        java.util.Set<java.util.UUID> holders = new java.util.HashSet<>(java.util.Set.of(ann, bob));
        ua.zentix.almighty.scope.Held held = new ua.zentix.almighty.scope.Held();
        java.util.List<ua.zentix.almighty.scope.Held.Item> told = new java.util.ArrayList<>();
        held.notice(told::add);
        jobs.rights(j -> holders.contains(j.approvedBy() != null ? j.approvedBy() : j.requester()) ? null : "no build", held);   // as the server asks
        jobs.scopes(() -> "agent:gm/for-ann", (scope, nanos) -> { });
        Build b = jobs.submit(new Build(t, 1000), "gm", ann);
        jobs.tick(2_000_000L);
        int before = b.done;
        assertTrue(before > 0, "runs while Ann holds build");
        holders.remove(ann);
        ua.zentix.almighty.policy.Policies.CHANGES.incrementAndGet();   // a role change: asked again at once
        for (int i = 0; i < 40; i++) jobs.tick(2_000_000L);
        assertEquals(before, b.done, "held: not one more step");
        assertEquals("held", b.describe().get("state").getAsString());
        assertEquals(1, told.size(), "told once, not at every tick");
        assertEquals(1, held.in(null).size());
        holders.add(ann);
        ua.zentix.almighty.policy.Policies.CHANGES.incrementAndGet();
        jobs.tick(2_000_000L);
        assertTrue(b.done > before, "Ann's right came back: it goes on");
        assertTrue(held.in(null).isEmpty());
        before = b.done;
        holders.remove(ann);
        ua.zentix.almighty.policy.Policies.CHANGES.incrementAndGet();
        jobs.tick(2_000_000L);
        assertEquals(before, b.done);
        assertEquals(2, told.size(), "held again: told again");
        assertEquals(0, jobs.adopt("agent:gm/other", bob).getAsJsonArray("adopted").size(), "adopt reaches only its scope");
        holders.remove(bob);
        assertEquals(1, jobs.adopt("agent:gm", java.util.UUID.randomUUID()).getAsJsonArray("refused").size(), "nobody adopts what their rights do not cover");
        holders.add(bob);
        assertEquals(1, jobs.adopt("agent:gm", bob).getAsJsonArray("adopted").size(), "Bob adopts it");
        assertEquals(bob, b.requester());
        jobs.tick(2_000_000L);
        assertTrue(b.done > before, "it goes on for Bob");
        // A build the gate admitted another way (a profile deciding by effect): lacking the node from the start is no loss.
        // A build an admin approved re-checks the admin; adopting it checks the adopter on their own rights.
        b.approvedBy = ann;
        holders.remove(ann);
        ua.zentix.almighty.policy.Policies.CHANGES.incrementAndGet();
        jobs.tick(2_000_000L);
        assertEquals("held", b.describe().get("state").getAsString(), "the approving admin lost it: held");
        holders.add(ann);
        java.util.UUID carol = java.util.UUID.randomUUID();
        assertEquals(1, jobs.adopt("agent:gm", carol).getAsJsonArray("refused").size(), "the admin's right is no adopter's");
        assertEquals(ann, b.approvedBy(), "a refused adoption leaves it as it was");
        holders.add(carol);
        assertEquals(1, jobs.adopt("agent:gm", carol).getAsJsonArray("adopted").size());
        assertNull(b.approvedBy(), "adopted: on Carol's own rights");
        assertEquals(0, jobs.adopt("agent:gm", carol).getAsJsonArray("adopted").size(), "nothing held: adopting again does nothing");
        jobs.cancel(b.id());
        Build other = jobs.submit(new Build(t, 1000), "gm", java.util.UUID.randomUUID());
        jobs.tick(2_000_000L);
        assertTrue(other.done > 0, "not held for a node it never needed");
    }

    /** A job that only looks (a script waiting for its end, a build for its chunks) until {@code come}. */
    private static final class Looks extends Job {
        boolean come, knows;
        int steps;
        long waited;

        Looks() {
            super("test");
        }

        @Override
        public boolean effects() {
            return true;
        }

        @Override
        protected boolean working() {
            return false;
        }

        @Override
        protected boolean due() {
            return knows && come;
        }

        @Override
        protected void step(Budget budget) {
            steps++;
            waited = ticks();
            if (come) finish();
        }

        @Override
        protected void release() {}

        @Override
        protected void details(JsonObject out) {}
    }

    private static Jobs jobs(AtomicLong t) {
        return new Jobs(new ua.zentix.almighty.stream.Streams(null, () -> new ua.zentix.almighty.stream.Streams.Retention(1000, Long.MAX_VALUE), t::get), t::get);
    }

    /** A build uses every tick's whole budget; what waits beside it still sees its time come in the same tick. */
    @Test
    void aJobThatLooksStepsEveryTickBesideABuild() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = jobs(t);
        Units build = jobs.submit(new Units(t, 1000), "a", null);
        Looks script = jobs.submit(new Looks(), "a", null), others = jobs.submit(new Looks(), "b", null);
        for (int tick = 1; tick <= 5; tick++) {
            jobs.tick(3_000_000L);
            assertEquals(tick, script.steps);
            assertEquals(tick, others.steps);
        }
        assertEquals(15, build.done, "a look takes nothing of the build's budget");
        script.come = true;
        jobs.tick(3_000_000L);
        assertEquals(Job.State.DONE, script.state());
        assertEquals(2, jobs.running());
    }

    /** Idle time with nothing to do costs nothing: no step, and the server is told that it may sleep. */
    @Test
    void nothingToDoIsNoWork() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = jobs(t);
        assertTrue(!jobs.work(2_000_000L), "no jobs");
        Looks sleeping = jobs.submit(new Looks(), "a", null);
        jobs.paused(j -> j.agent().equals("paused"));
        Units frozen = jobs.submit(new Units(t, 10) {
            @Override
            public boolean effects() {
                return true;
            }
        }, "paused", null);
        jobs.tick(3_000_000L);
        for (int i = 0; i < 100; i++) assertTrue(!jobs.work(2_000_000L), "a sleeping script and a paused build are no work");
        assertEquals(1, sleeping.steps);
        assertEquals(0, frozen.done);
        assertTrue(jobs.goingOn(), "the script goes on");
        jobs.cancel(sleeping.id());
        assertTrue(jobs.goingOn(), "so does a frozen build, whose chunks are held");
        jobs.cancel(frozen.id());
        assertTrue(!jobs.goingOn(), "nothing left");
        Units build = jobs.submit(new Units(t, 4), "a", null);
        assertTrue(jobs.work(2_000_000L));
        assertEquals(2, build.done);
        assertTrue(jobs.work(2_000_000L));
        assertEquals(Job.State.DONE, build.state());
        assertTrue(!jobs.work(2_000_000L), "done: no work again");
    }

    /** What a job waited for and knows of is taken between ticks (a script's start and end), not at the next tick's end; a pause holds it. */
    @Test
    void whatHasComeIsTakenAtOnce() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = jobs(t);
        Looks script = jobs.submit(new Looks(), "a", null), paused = jobs.submit(new Looks(), "paused", null);
        jobs.paused(j -> j.agent().equals("paused"));
        script.knows = paused.knows = true;
        assertTrue(!jobs.work(2_000_000L), "nothing has come");
        script.come = paused.come = true;
        assertTrue(jobs.work(2_000_000L));
        assertEquals(Job.State.DONE, script.state());
        assertEquals(0, paused.steps);
        assertTrue(!jobs.work(2_000_000L), "taken once: the server may sleep");
    }

    /** A wait is limited in ticks: turns between ticks do not count, nor do ticks the job was held. */
    @Test
    void aWaitCountsTicks() {
        AtomicLong t = new AtomicLong();
        Jobs jobs = jobs(t);
        boolean[] paused = {false};
        jobs.paused(j -> paused[0]);
        Looks waiting = jobs.submit(new Looks(), "a", null);
        jobs.submit(new Units(t, 100_000), "b", null);
        jobs.tick(3_000_000L);
        for (int i = 0; i < 1000; i++) jobs.work(2_000_000L);
        jobs.tick(3_000_000L);
        assertEquals(2, waiting.waited);
        paused[0] = true;
        jobs.tick(3_000_000L);
        paused[0] = false;
        jobs.tick(3_000_000L);
        assertEquals(3, waiting.waited);
    }
}
