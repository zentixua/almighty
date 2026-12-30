package ua.zentix.almighty.bridge;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Calls a minute (plan F2, F14; VISION V21): a runaway loop gets 429; other agents, other workers of the same agent and
 * a backed-off client go on; the agent's ceiling holds however many worker names a token makes up.
 */
class CallRateTest {
    @Test
    void limitsEachAgentWithinAMinute() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 5; i++) rate.charge("a", null, 5, 0);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("a", null, 5, 0));
        assertEquals(429, over.status());
        assertDoesNotThrow(() -> rate.charge("b", null, 5, 0), "another agent is not limited by the first");
        now.addAndGet(30_000);
        assertThrows(RpcException.class, () -> rate.charge("a", null, 5, 0), "refusals are not counted, but the minute is not over");
        now.addAndGet(30_000);
        assertDoesNotThrow(() -> rate.charge("a", null, 5, 0), "a minute after the first call one is free again");
        assertDoesNotThrow(() -> {
            for (int i = 0; i < 10_000; i++) rate.charge("c", null, 0, 0);
        }, "0 is no limit");
    }

    @Test
    void aForgottenAgentStartsANewMinute() throws Exception {
        CallRate rate = new CallRate(() -> 1);
        rate.charge("a", null, 1, 0);
        rate.charge("b", null, 1, 0);
        rate.forget("a");
        assertDoesNotThrow(() -> rate.charge("a", null, 1, 0));
        assertThrows(RpcException.class, () -> rate.charge("b", null, 1, 0), "another agent's minute stays");
    }

    @Test
    void aLowerLimitAppliesAtOnce() throws Exception {
        AtomicLong now = new AtomicLong();
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 10; i++) rate.charge("a", null, 100, 0);
        assertThrows(RpcException.class, () -> rate.charge("a", null, 3, 0));
    }

    /** One token, many workers: a worker over its limit is refused, its siblings are not. */
    @Test
    void eachWorkerHasItsOwnLimit() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 5; i++) rate.charge("gm", "w1", 5, 1000);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("gm", "w1", 5, 1000));
        assertTrue(over.getMessage().contains("worker w1"), over.getMessage());
        for (int w = 2; w <= 50; w++) {
            for (int i = 0; i < 5; i++) rate.charge("gm", "w" + w, 5, 1000);
        }
        assertDoesNotThrow(() -> rate.charge("gm", null, 5, 1000), "calls without a worker share their own window");
    }

    /** The agent's ceiling across workers: made-up worker names cannot get past it. */
    @Test
    void theAgentCeilingHoldsAcrossWorkers() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 100; i++) rate.charge("gm", "fresh-" + i, 5, 100);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("gm", "fresh-new", 5, 100));
        assertEquals(429, over.status());
        assertTrue(over.getMessage().contains("agent_calls_per_minute"), over.getMessage());
        assertDoesNotThrow(() -> rate.charge("other", "fresh-new", 5, 100), "another agent has its own ceiling");
        now.addAndGet(CallRate.WINDOW_MS);
        assertDoesNotThrow(() -> rate.charge("gm", "fresh-new", 5, 100), "the ceiling frees with the window");
    }

    /** A refused call with a made-up worker name keeps nothing. */
    @Test
    void refusedCallsKeepNoWindow() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 3; i++) rate.charge("gm", "w" + i, 5, 3);
        for (int i = 0; i < 100; i++) {
            int n = i;
            assertThrows(RpcException.class, () -> rate.charge("gm", "fresh-" + n, 5, 3));
        }
        assertEquals(3, rate.workers("gm"));
    }

    /** Idle workers are forgotten, so worker names cannot grow memory without bound. */
    @Test
    void idleWorkersAreSwept() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i <= CallRate.SWEEP_AT; i++) rate.charge("gm", "old-" + i, 5, 0);
        now.addAndGet(CallRate.WINDOW_MS);
        rate.charge("gm", "new", 5, 0);
        assertEquals(1, rate.workers("gm"), "only the worker with a call in the last minute is kept");
    }

    /** Game 08.12: calls without a worker name count per scope, so one looping subagent leaves its siblings their calls. */
    @Test
    void withoutAWorkerNameEachScopeHasItsWindow() throws Exception {
        AtomicLong now = new AtomicLong();
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 3; i++) rate.charge("gm", null, "mind:gm/worker-a", 3, 0);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("gm", null, "mind:gm/worker-a", 3, 0));
        assertTrue(over.getMessage().contains("scope mind:gm/worker-a"), "the refusal names the window: " + over.getMessage());
        assertDoesNotThrow(() -> rate.charge("gm", null, "mind:gm/worker-b", 3, 0), "a sibling scope goes on");
        assertDoesNotThrow(() -> rate.charge("gm", null, null, 3, 0), "the mind's own calls go on");
        assertDoesNotThrow(() -> rate.charge("gm", "mind:gm/worker-a", null, 3, 0), "a worker name never shares a scope's window");
        for (int i = 0; i < 3; i++) rate.charge("x", null, "s" + i, 3, 4);
        rate.charge("x", null, "s9", 3, 4);
        assertThrows(RpcException.class, () -> rate.charge("x", null, "s10", 3, 4), "the agent's ceiling holds across scopes");
    }
}
