package ua.zentix.almighty.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The choke point: checks run before every method; idempotency keys make a retry return the first result. */
class DispatchTest {
    private final AtomicInteger runs = new AtomicInteger();
    private final AtomicLong clock = new AtomicLong(0);
    private final Agents agents = Agents.of(Map.of("gm", "a".repeat(32), "builder", "b".repeat(32)));
    private final Caller gm = new Caller(agents.get("gm"), "127.0.0.1");
    private final Caller builder = new Caller(agents.get("builder"), "127.0.0.1");
    private final Dispatch dispatch = new Dispatch(Map.of(
            "count", a -> CompletableFuture.completedFuture(new JsonPrimitive(runs.incrementAndGet())),
            "pending", a -> new CompletableFuture<>(),
            "look", a -> CompletableFuture.completedFuture(new JsonPrimitive(runs.incrementAndGet())),
            "flaky", a -> CompletableFuture.failedFuture(new RpcException(504, "timeout", "late " + runs.incrementAndGet()))),
            List.of((caller, method, params) -> {
                if (params.has("forbidden")) throw new RpcException(403, "denied", "no");
            }), (m, p) -> m.equals("look"), clock::get);

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @Test
    void checksRunFirst() {
        RpcException e = assertThrows(RpcException.class, () -> dispatch.invoke(gm, "count", json("{\"forbidden\":1}")));
        assertEquals(403, e.status());
        assertEquals(0, runs.get(), "a refused call never runs");
    }

    @Test
    void retryWithKeyRunsOnce() throws Exception {
        assertEquals(1, dispatch.invoke(gm, "count", json("{\"x\":1}"), "k1").get().getAsInt());
        assertEquals(1, dispatch.invoke(gm, "count", json("{\"x\":1}"), "k1").get().getAsInt(), "same result, not run again");
        assertEquals(1, runs.get());
        assertEquals(2, dispatch.invoke(builder, "count", json("{\"x\":1}"), "k1").get().getAsInt(), "keys are per agent");
        assertEquals(3, dispatch.invoke(gm, "count", json("{\"x\":1}")).get().getAsInt(), "no key: runs every time");
        RpcException e = assertThrows(RpcException.class, () -> dispatch.invoke(gm, "count", json("{\"x\":2}"), "k1"));
        assertEquals(409, e.status(), "same key, different call");
        clock.addAndGet(Dispatch.KEY_TTL_MS + 1);
        assertEquals(4, dispatch.invoke(gm, "count", json("{\"x\":1}"), "k1").get().getAsInt(), "expired keys are forgotten");
    }

    @Test
    void retryJoinsARunningCall() throws Exception {
        CompletableFuture<?> first = dispatch.invoke(gm, "pending", null, "slow");
        CompletableFuture<?> retry = dispatch.invoke(gm, "pending", null, "slow");
        assertEquals(false, first.isDone());
        assertEquals(false, retry.isDone(), "the retry waits for the first call instead of starting another");
    }

    @Test
    void refusedCallDoesNotKeepItsKey() throws Exception {
        assertThrows(RpcException.class, () -> dispatch.invoke(gm, "count", json("{\"forbidden\":1}"), "k2"));
        assertEquals(1, dispatch.invoke(gm, "count", json("{\"ok\":1}"), "k2").get().getAsInt());
    }

    @Test
    void readOnlyCallsIgnoreKeys() throws Exception {
        assertEquals(1, dispatch.invoke(gm, "look", null, "v").get().getAsInt());
        assertEquals(2, dispatch.invoke(gm, "look", null, "v").get().getAsInt(), "a view runs again; its image is never kept");
    }

    @Test
    void failedCallForgetsItsKey() {
        assertThrows(Exception.class, () -> dispatch.invoke(gm, "flaky", null, "f").get());
        assertThrows(Exception.class, () -> dispatch.invoke(gm, "flaky", null, "f").get());
        assertEquals(2, runs.get(), "a retry after a failure runs afresh");
    }

    @Test
    void boundedKeys() throws Exception {
        for (int i = 0; i < Dispatch.MAX_KEYS + 10; i++) dispatch.invoke(gm, "count", null, "k" + i);
        assertEquals(Dispatch.MAX_KEYS + 10, runs.get());
    }

    /** Stability audit M1: one agent's many keys never push out another agent's retry protection. */
    @Test
    void keysAreKeptPerAgent() throws Exception {
        dispatch.invoke(builder, "count", null, "mine").get();
        for (int i = 0; i < Dispatch.MAX_KEYS + 10; i++) dispatch.invoke(gm, "count", null, "k" + i);
        int before = runs.get();
        dispatch.invoke(builder, "count", null, "mine").get();
        assertEquals(before, runs.get(), "the builder's retry still gets its first result");
    }
    /**
     * Scaling X2: a call carrying a lease acts only as that request's player: for is derived from the lease, a for of
     * another player is 400 wrong_requester, an ended lease is refused before the method runs.
     */
    @Test
    void aLeaseBindsTheRequester() throws Exception {
        java.util.UUID ann = java.util.UUID.randomUUID(), bob = java.util.UUID.randomUUID();
        Map<String, java.util.UUID> tickets = Map.of("t-ann", ann, "t-bob", bob);
        java.util.concurrent.atomic.AtomicReference<Caller> seen = new java.util.concurrent.atomic.AtomicReference<>();
        Dispatch d = new Dispatch(Map.of("echo", a -> {
            seen.set(a.caller());
            return CompletableFuture.completedFuture(a.raw());
        }, "requests.heartbeat", a -> CompletableFuture.completedFuture(a.raw())), List.of(), (m, p) -> false, clock::get);
        d.requester((caller, params) -> tickets.get(params.get("for").getAsString()));
        d.leases((caller, lease) -> {
            if (!lease.equals("live")) throw new RpcException(409, "lease", "ended");
            return new Dispatch.Binding(ann, "Ann", "t-ann");
        });
        JsonObject out = d.invoke(gm, "echo", json("{\"lease\":\"live\"}")).get().getAsJsonObject();
        assertEquals("t-ann", out.get("for").getAsString(), "for derived from the lease");
        assertEquals(ann, seen.get().requester());
        d.invoke(gm, "echo", json("{\"lease\":\"live\",\"for\":\"t-ann\"}")).get();
        assertEquals(ann, seen.get().requester(), "the same player's own ticket is fine");
        RpcException wrong = assertThrows(RpcException.class, () -> d.invoke(gm, "echo", json("{\"lease\":\"live\",\"for\":\"t-bob\"}")));
        assertEquals(400, wrong.status());
        assertEquals("wrong_requester", wrong.code());
        assertThrows(RpcException.class, () -> d.invoke(gm, "echo", json("{\"lease\":\"live\",\"for\":\"forged\"}")));
        RpcException ended = assertThrows(RpcException.class, () -> d.invoke(gm, "echo", json("{\"lease\":\"dead\"}")));
        assertEquals(409, ended.status());
        assertEquals(json("{\"lease\":\"dead\"}"), d.invoke(gm, "requests.heartbeat", json("{\"lease\":\"dead\"}")).get(),
                "the requests methods take the lease as their subject");
    }

    /**
     * Spike Q0 (AUDIT S5, defect read from the code): a ticket lives 10 minutes, a queued request up to 60. A request
     * taken after 11 minutes in the queue cannot be answered with its own lease, not even a reply to its own player.
     * Wires the real Requests and Tickets with the binding GmServer installs (GmServer.java:434-437). Expected today: 403.
     */
    @Test
    void spikeQ0aLeaseOnARequestOlderThanItsTicketCannotEvenSay() throws Exception {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1_000_000);
        ua.zentix.almighty.policy.Tickets tickets = new ua.zentix.almighty.policy.Tickets(now::get);
        ua.zentix.almighty.feed.Requests rq = new ua.zentix.almighty.feed.Requests(now::get, null);
        java.util.UUID ann = java.util.UUID.randomUUID();
        String id = ua.zentix.almighty.policy.Tickets.newId();
        tickets.mint(id, ann, "Ann", "gm", 1, true);
        rq.message(ann, "Ann", "gm", new ua.zentix.almighty.feed.Requests.Message(id, "hi, build me a hut", now.get(), "gm", null,
                "minecraft:overworld", new int[] {0, 64, 0}), true, false, ua.zentix.almighty.memory.Privacy.Flags.NONE);
        Dispatch d = new Dispatch(Map.of("say", a -> CompletableFuture.completedFuture(a.raw())), List.of(), (m, p) -> false, now::get);
        d.leases((caller, lease) -> {
            var b = rq.bound(lease, caller.name());
            return new Dispatch.Binding(b.player(), b.name(), b.ticket() != null && tickets.peek(b.ticket()) != null ? b.ticket() : null);
        });
        now.addAndGet(11 * 60_000);   // the runner was over budget / at max workers / restarting for 11 minutes
        JsonObject taken = rq.take("gm", null, "w1", 0, (a, p) -> true);
        assertEquals("Ann", taken.get("player").getAsString(), "the request is still queued (IDLE_MS is 60 minutes)");
        String lease = taken.get("lease").getAsString();
        RpcException e = assertThrows(RpcException.class,
                () -> d.invoke(gm, "say", json("{\"text\":\"sorry for the wait\",\"to\":[\"Ann\"],\"lease\":\"" + lease + "\"}")));
        assertEquals(403, e.status(), "today: even the reply to the lease's own player is refused");
        assertEquals("ticket", e.code());
        System.out.println("SPIKE-Q0 ticket after 11 min in queue: " + e.status() + " " + e.code() + ": " + e.getMessage());
    }

    /** Spike Q3: a wake of the agent's own rule has no ticket; its lease acts unasked (no `for`), not 403. */
    @Test
    void spikeQ3aSystemLeaseActsUnasked() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Caller> seen = new java.util.concurrent.atomic.AtomicReference<>();
        Dispatch d = new Dispatch(Map.of("say", a -> {
            seen.set(a.caller());
            return CompletableFuture.completedFuture(a.raw());
        }), List.of(), (m, p) -> false, clock::get);
        d.leases((caller, lease) -> new Dispatch.Binding(java.util.UUID.randomUUID(), "rule:greet", null, true));
        JsonObject out = d.invoke(gm, "say", json("{\"text\":\"welcome\",\"lease\":\"l1\"}")).get().getAsJsonObject();
        assertEquals(false, out.has("for"), "no ticket: the call is the agent's own");
        assertEquals(null, seen.get().requester());
    }
}
