package ua.zentix.almighty.bridge;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Calls a minute: a runaway loop gets 429; other agents, other scopes of the same agent and
 * a backed-off client go on; the agent's ceiling holds however many scopes a token makes up.
 */
class CallRateTest {
    @Test
    void limitsEachAgentWithinAMinute() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 5; i++) rate.charge("a", "", 5, 0);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("a", "", 5, 0));
        assertEquals(429, over.status());
        assertDoesNotThrow(() -> rate.charge("b", "", 5, 0), "another agent is not limited by the first");
        now.addAndGet(30_000);
        assertThrows(RpcException.class, () -> rate.charge("a", "", 5, 0), "refusals are not counted, but the minute is not over");
        now.addAndGet(30_000);
        assertDoesNotThrow(() -> rate.charge("a", "", 5, 0), "a minute after the first call one is free again");
        assertDoesNotThrow(() -> {
            for (int i = 0; i < 10_000; i++) rate.charge("c", "", 0, 0);
        }, "0 is no limit");
    }

    @Test
    void aForgottenAgentStartsANewMinute() throws Exception {
        CallRate rate = new CallRate(() -> 1);
        rate.charge("a", "", 1, 0);
        rate.charge("b", "", 1, 0);
        rate.forget("a");
        assertDoesNotThrow(() -> rate.charge("a", "", 1, 0));
        assertThrows(RpcException.class, () -> rate.charge("b", "", 1, 0), "another agent's minute stays");
    }

    @Test
    void aLowerLimitAppliesAtOnce() throws Exception {
        AtomicLong now = new AtomicLong();
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 10; i++) rate.charge("a", "", 100, 0);
        assertThrows(RpcException.class, () -> rate.charge("a", "", 3, 0));
    }

    /** One token, many scopes: one over its limit is refused, its siblings are not. */
    @Test
    void eachShareHasItsOwnLimit() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 5; i++) rate.charge("gm", "w1", 5, 1000);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("gm", "w1", 5, 1000));
        assertTrue(over.getMessage().contains("scope w1"), over.getMessage());
        for (int w = 2; w <= 50; w++) {
            for (int i = 0; i < 5; i++) rate.charge("gm", "w" + w, 5, 1000);
        }
        assertDoesNotThrow(() -> rate.charge("gm", "", 5, 1000), "calls that name no scope share their own window");
    }

    /** The agent's ceiling across scopes: made-up names cannot get past it. */
    @Test
    void theAgentCeilingHoldsAcrossScopes() throws Exception {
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

    /** A refused call with a made-up scope keeps nothing. */
    @Test
    void refusedCallsKeepNoWindow() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i < 3; i++) rate.charge("gm", "w" + i, 5, 3);
        for (int i = 0; i < 100; i++) {
            int n = i;
            assertThrows(RpcException.class, () -> rate.charge("gm", "fresh-" + n, 5, 3));
        }
        assertEquals(3, rate.shares("gm"));
    }

    /** Idle scopes are forgotten, so names cannot grow memory without bound. */
    @Test
    void idleScopesAreSwept() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        CallRate rate = new CallRate(now::get);
        for (int i = 0; i <= CallRate.SWEEP_AT; i++) rate.charge("gm", "old-" + i, 5, 0);
        now.addAndGet(CallRate.WINDOW_MS);
        rate.charge("gm", "new", 5, 0);
        assertEquals(1, rate.shares("gm"), "only the one with a call in the last minute is kept");
    }

    /** Game 08.12: calls count per scope, so one looping subagent leaves its siblings, and its mind, their calls. */
    @Test
    void eachScopeHasItsWindow() throws Exception {
        CallRate rate = new CallRate(new AtomicLong()::get);
        for (int i = 0; i < 3; i++) rate.charge("gm", "mind:gm/worker-a", 3, 0);
        RpcException over = assertThrows(RpcException.class, () -> rate.charge("gm", "mind:gm/worker-a", 3, 0));
        assertTrue(over.getMessage().contains("scope mind:gm/worker-a"), "the refusal names the window: " + over.getMessage());
        assertDoesNotThrow(() -> rate.charge("gm", "mind:gm/worker-b", 3, 0), "a sibling scope goes on");
        assertDoesNotThrow(() -> rate.charge("gm", "", 3, 0), "the agent's own calls go on");
        Agents agents = Agents.of(java.util.Map.of("gm", "g".repeat(32)));
        Caller caller = new Caller(agents.get("gm"), "test");
        assertEquals("", caller.share());
        assertEquals("mind:judge", caller.withMind("judge").share(), "a mind that names no scope counts in its own");
        assertEquals("mind:judge/a", caller.withMind("judge").withScope("mind:judge/a").share());
    }
}
