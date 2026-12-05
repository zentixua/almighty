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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /**
     * WP5 (file: purge leaves no copy; a private file's text is not the audit's): listeners (the audit, receipts) never
     * see a file write's text, only its length; the method itself gets it whole.
     */
    @Test
    void aFilesTextNeverReachesTheListeners() throws Exception {
        Dispatch d = new Dispatch(Map.of("file", a -> CompletableFuture.completedFuture(a.raw())));
        List<String> heard = new java.util.ArrayList<>();
        d.listen((caller, method, params, text, result, error, nanos, change) -> heard.add(params + " " + text));
        var got = d.invoke(gm, "file", json("{\"action\":\"write\",\"path\":\"games/x/roles.md\",\"text\":\"Bob is the traitor\"}")).get();
        assertTrue(got.toString().contains("Bob is the traitor"), "the method gets the text");
        assertEquals(1, heard.size());
        assertFalse(heard.getFirst().contains("traitor"), "listeners do not: " + heard);
        assertTrue(heard.getFirst().contains("18 characters"), heard.getFirst());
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
        assertEquals(false, out.has("lease"), "bound: a call kept for a confirmation runs again after the lease ended");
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
     * G129: a call with effects that succeeds under a lease tells the server its request was acted on; a read-only call,
     * a refused call and the lease's own methods do not.
     */
    @Test
    void aCallWithEffectsUnderALeaseMarksItsRequest() throws Exception {
        Dispatch d = new Dispatch(Map.of("build", a -> CompletableFuture.completedFuture(a.raw()),
                "look", a -> CompletableFuture.completedFuture(a.raw()),
                "fail", a -> { throw RpcException.badRequest("no"); },
                "requests.heartbeat", a -> CompletableFuture.completedFuture(a.raw())), List.of(), (m, p) -> m.equals("look"), clock::get);
        d.leases((caller, lease) -> new Dispatch.Binding(java.util.UUID.randomUUID(), "Ann", "t-ann"));
        List<String> acted = new java.util.ArrayList<>();
        d.leaseActed((lease, method) -> acted.add(lease + " " + method));
        d.invoke(gm, "look", json("{\"lease\":\"l1\"}")).get();
        d.invoke(gm, "requests.heartbeat", json("{\"lease\":\"l1\"}")).get();
        assertThrows(RpcException.class, () -> d.invoke(gm, "fail", json("{\"lease\":\"l1\"}")));
        assertEquals(List.of(), acted, "reads, the lease's own methods and refusals change nothing");
        d.invoke(gm, "build", json("{\"lease\":\"l1\"}")).get();
        d.invoke(gm, "build", json("{}")).get();
        assertEquals(List.of("l1 build"), acted);
    }

    /**
     * ADR-6 (spike Q0): a request taken 11 or 59 minutes after its message, longer than a ticket's own life, can still
     * answer its player with that player's live rights. Wires the real Requests and Tickets as GmServer does.
     */
    @Test
    void aLeaseOnARequestOlderThanItsTicketStillAnswers() throws Exception {
        for (long minutes : new long[] {11, 59}) {
            AtomicLong now = new AtomicLong(1_000_000);
            ua.zentix.almighty.policy.Tickets tickets = new ua.zentix.almighty.policy.Tickets(now::get);
            ua.zentix.almighty.feed.Requests rq = new ua.zentix.almighty.feed.Requests(now::get, null);
            rq.tickets(tickets);
            java.util.UUID ann = java.util.UUID.randomUUID();
            String id = ua.zentix.almighty.policy.Tickets.newId();
            tickets.mint(id, ann, "Ann", "gm", 1, true);
            rq.message(ann, "Ann", "gm", new ua.zentix.almighty.feed.Requests.Message(id, "hi, build me a hut", now.get(), "gm", null,
                    "minecraft:overworld", new int[] {0, 64, 0}), true, false);
            java.util.concurrent.atomic.AtomicReference<Caller> seen = new java.util.concurrent.atomic.AtomicReference<>();
            Dispatch d = new Dispatch(Map.of("say", a -> {
                seen.set(a.caller());
                return CompletableFuture.completedFuture(a.raw());
            }), List.of(), (m, p) -> false, now::get);
            d.requester((caller, params) -> {
                try {
                    return tickets.check(params.get("for").getAsString(), caller.name()).player();
                } catch (RpcException e) {
                    return null;
                }
            });
            d.leases((caller, lease) -> {
                var b = rq.bound(lease, caller.name());
                return new Dispatch.Binding(b.player(), b.name(), b.ticket() != null && tickets.peek(b.ticket()) != null ? b.ticket() : null);
            });
            now.addAndGet(minutes * 60_000);
            JsonObject taken = rq.take("gm", null, "w1", 0, (a, p) -> true);
            String lease = taken.get("lease").getAsString();
            JsonObject out = d.invoke(gm, "say", json("{\"text\":\"sorry for the wait\",\"lease\":\"" + lease + "\"}")).get().getAsJsonObject();
            assertEquals(id, out.get("for").getAsString(), minutes + " min: the lease carries the request's ticket");
            assertEquals(ann, seen.get().requester(), minutes + " min: the call acts as Ann (rights evaluated live)");
            rq.done(lease, "gm");
            assertEquals(null, tickets.peek(id), "the ticket ends with its request");
        }
    }

    /**
     * G39, never two answers: a turn whose lease ended cannot answer, even with the ticket ({@code for}) beside it, once
     * another worker holds the request; a ticket alone still answers (harnesses that work by ticket), and the
     * holder's own lease and the requests methods are untouched. Wires the real Requests as GmServer does.
     */
    @Test
    void aTicketOfARequestAnotherLeaseHoldsIsRefused() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        ua.zentix.almighty.policy.Tickets tickets = new ua.zentix.almighty.policy.Tickets(now::get);
        ua.zentix.almighty.feed.Requests rq = new ua.zentix.almighty.feed.Requests(now::get, null);
        rq.tickets(tickets);
        java.util.UUID ann = java.util.UUID.randomUUID();
        String id = ua.zentix.almighty.policy.Tickets.newId();
        tickets.mint(id, ann, "Ann", "gm", 1, true);
        rq.message(ann, "Ann", "gm", new ua.zentix.almighty.feed.Requests.Message(id, "build me a hut", now.get(), "gm", null,
                "minecraft:overworld", new int[] {0, 64, 0}), true, false);
        Dispatch d = new Dispatch(Map.of("say", a -> CompletableFuture.completedFuture(a.raw()),
                "requests.heartbeat", a -> CompletableFuture.completedFuture(a.raw())), List.of(), (m, p) -> false, now::get);
        d.requester((caller, params) -> {
            try {
                return tickets.check(params.get("for").getAsString(), caller.name()).player();
            } catch (RpcException e) {
                return null;
            }
        });
        d.leases((caller, lease) -> {
            var b = rq.bound(lease, caller.name());
            return new Dispatch.Binding(b.player(), b.name(), b.ticket());
        });
        d.held(rq::leaseHolding);
        String say = "{\"text\":\"done\",\"for\":\"" + id + "\"}";
        // Queued: nobody holds it, the ticket answers.
        d.invoke(gm, "say", json(say)).get();
        String first = rq.take("gm", null, "w1", 0, (a, p) -> true).get("lease").getAsString();
        d.invoke(gm, "say", json("{\"text\":\"done\",\"for\":\"" + id + "\",\"lease\":\"" + first + "\"}")).get();
        // w1's turn stalls past its lease; w2 takes the request again.
        now.addAndGet(ua.zentix.almighty.feed.Requests.LEASE_MS + 1);
        String second = rq.take("gm", null, "w2", 0, (a, p) -> true).get("lease").getAsString();
        RpcException stale = assertThrows(RpcException.class,
                () -> d.invoke(gm, "say", json("{\"text\":\"done\",\"for\":\"" + id + "\",\"lease\":\"" + first + "\"}")));
        assertEquals(409, stale.status(), "the lost turn's old lease beside the ticket");
        assertEquals("lease", stale.code());
        // A harness that works by ticket alone (no lease) answers as before: it is its own single worker.
        d.invoke(gm, "say", json(say)).get();
        d.invoke(gm, "say", json("{\"text\":\"done\",\"for\":\"" + id + "\",\"lease\":\"" + second + "\"}")).get();
        d.invoke(gm, "say", json("{\"text\":\"done\",\"lease\":\"" + second + "\"}")).get();
        d.invoke(Caller.INTERNAL, "say", json(say)).get();
        d.invoke(gm, "requests.heartbeat", json("{\"lease\":\"" + first + "\",\"for\":\"" + id + "\"}")).get();
        rq.done(second, "gm");
        d.invoke(gm, "say", json(say)).get();
    }

    /** E0.11: a call whose change is not fully undoable says so in its result (on a copy: results can be shared). */
    @Test
    void aPartlyRecordedChangeIsSaidInTheResult() throws Exception {
        JsonObject shared = json("{\"done\":true}");
        java.util.concurrent.atomic.AtomicReference<String> why = new java.util.concurrent.atomic.AtomicReference<>("truncated");
        Dispatch d = new Dispatch(Map.of("fill", a -> CompletableFuture.completedFuture(shared)), List.of(), (m, p) -> false, clock::get);
        d.around(new Dispatch.Around() {
            public Object begin(Caller caller, String method, JsonObject params) {
                return "token";
            }

            public <T, E extends Exception> T within(Object token, Dispatch.ThrowingSupplier<T, E> work) throws E {
                return work.get();
            }

            public void end(Object token) {}

            public long id(Object token) {
                return 7;
            }

            public String partial(Object token) {
                return why.get();
            }
        });
        JsonObject out = d.invoke(gm, "fill", json("{}")).get().getAsJsonObject();
        assertEquals("partial", out.get("undo").getAsString(), out.toString());
        assertTrue(out.get("undo_partial").getAsString().contains("only the first"), out.toString());
        assertFalse(shared.has("undo"), "the shared result is not changed");
        why.set(null);
        assertFalse(d.invoke(gm, "fill", json("{}")).get().getAsJsonObject().has("undo"), "a whole change says nothing");
    }

    /**
     * G18 (principle 4): every 403 {@code policy} refusal reaches the caller with {@code who_can_allow} and {@code plain},
     * whether a check refused it before the method ran, the method threw, or its future failed; what a refusal says
     * itself is kept.
     */
    @Test
    void everyPolicyRefusalSaysWhoCanAllowIt() {
        Dispatch d = new Dispatch(Map.of(
                "zone", a -> {
                    throw ua.zentix.almighty.policy.ContentLimits.refusal("blocks.data", "a build below the owner takes block states only");
                },
                "ok", a -> CompletableFuture.completedFuture(new JsonPrimitive(1)),
                "hard", a -> CompletableFuture.failedFuture(RpcException.hard("a stability cap")),
                "later", a -> CompletableFuture.failedFuture(new RpcException(403, "policy", "inside a zone that denies build")),
                "said", a -> CompletableFuture.failedFuture(new RpcException(403, "policy", "x")
                        .detail("who_can_allow", new com.google.gson.JsonArray()).detail("plain", "Its own words.")),
                // G34: the 429s of owner defaults (an hourly quota, prepared areas per agent).
                "quota", a -> {
                    throw new RpcException(429, "quota", "Over the hourly quota build.blocks");
                },
                "areas", a -> CompletableFuture.failedFuture(new RpcException(429, "areas", "Agent gm holds 16 prepared areas")),
                // G56: the calls per minute, the jobs per worker and the admin asks are owner defaults too; a cap marked
                // hard (a player's waiting questions) says no right raises it.
                "busy", a -> {
                    throw new RpcException(429, "rate", "slow down");
                },
                "jobs", a -> {
                    throw new RpcException(429, "jobs", "Agent gm has 32 jobs waiting or running");
                },
                "asks", a -> CompletableFuture.failedFuture(a.has("cap")
                        ? new RpcException(429, "ask_limit", "Too many questions waiting").detail("hard", new JsonPrimitive(true))
                        : new RpcException(429, "ask_limit", "The admins are busy"))),
                List.of((caller, method, params) -> {
                    if (params.has("claim")) throw new RpcException(403, "policy", "a claimed chunk");
                }), (m, p) -> false, clock::get);
        d.explain((c, e) -> ua.zentix.almighty.policy.OwnerAsks.explain(e, java.util.Arrays.asList("Artem", null)));
        java.util.List<RpcException> seen = new java.util.ArrayList<>();
        seen.add(assertThrows(RpcException.class, () -> d.invoke(gm, "zone", json("{}"))));
        seen.add(assertThrows(RpcException.class, () -> d.invoke(gm, "ok", json("{\"claim\":1}"))));
        java.util.concurrent.ExecutionException later = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> d.invoke(gm, "later", json("{}")).get());
        seen.add((RpcException) later.getCause());
        seen.add(assertThrows(RpcException.class, () -> d.invoke(gm, "quota", json("{}"))));
        seen.add((RpcException) assertThrows(java.util.concurrent.ExecutionException.class, () -> d.invoke(gm, "areas", json("{}")).get()).getCause());
        seen.add(assertThrows(RpcException.class, () -> d.invoke(gm, "busy", json("{}"))));
        seen.add(assertThrows(RpcException.class, () -> d.invoke(gm, "jobs", json("{}"))));
        seen.add((RpcException) assertThrows(java.util.concurrent.ExecutionException.class, () -> d.invoke(gm, "asks", json("{}")).get()).getCause());
        assertEquals(8, seen.size());
        for (RpcException e : seen) {
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), e.getMessage());
            assertTrue(e.details().get("plain").getAsString().endsWith("Artem can allow it."), e.details().toString());
        }
        java.util.concurrent.ExecutionException said = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> d.invoke(gm, "said", json("{}")).get());
        assertEquals("Its own words.", ((RpcException) said.getCause()).details().get("plain").getAsString());
        java.util.concurrent.ExecutionException hard = assertThrows(java.util.concurrent.ExecutionException.class,
                () -> d.invoke(gm, "hard", json("{}")).get());
        assertEquals("[]", ((RpcException) hard.getCause()).details().get("who_can_allow").toString(), "nobody lifts a hard check");
        assertTrue(((RpcException) hard.getCause()).details().get("plain").getAsString().endsWith("No right on this server allows it."));
        RpcException other = assertThrows(RpcException.class, () -> dispatch.invoke(gm, "count", json("{\"forbidden\":1}")));
        assertTrue(other.details() == null || !other.details().has("plain"), "only policy refusals are explained");
        RpcException cap = (RpcException) assertThrows(java.util.concurrent.ExecutionException.class, () -> d.invoke(gm, "asks", json("{\"cap\":1}")).get()).getCause();
        assertEquals("[]", cap.details().get("who_can_allow").toString(), "a stability cap names nobody");
        assertTrue(cap.details().get("plain").getAsString().endsWith("No right on this server allows it."));    }
}
