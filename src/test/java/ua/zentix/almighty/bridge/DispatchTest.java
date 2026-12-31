package ua.zentix.almighty.bridge;

import com.google.gson.JsonElement;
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

    /** A parameter a method does not take, or one it lacks, is refused by one wording that says what came and what goes, before any other check. */
    @Test
    void aRefusedParameterIsNamedWithWhatWasGivenAndWhatIsTaken() throws Exception {
        List<String> asked = new java.util.ArrayList<>();
        Dispatch d = new Dispatch(Map.of("blocks", a -> CompletableFuture.completedFuture(new JsonPrimitive(a.ints("from", 1).length)),
                "other", a -> CompletableFuture.completedFuture(new JsonPrimitive(1))), List.of((c, m, p) -> asked.add(m)), (m, p) -> true);
        d.takes(m -> m.equals("blocks") ? List.of("from", "to") : null);
        RpcException e = assertThrows(RpcException.class, () -> d.invoke(gm, "blocks", json("{\"start\":[1],\"to\":[2],\"for\":\"Ann\"}")));
        assertEquals("400 blocks: does not take start; it takes from, to", e.status() + " " + e.getMessage());
        assertTrue(asked.isEmpty(), "nobody is asked about a call that cannot run");
        e = assertThrows(RpcException.class, () -> d.invoke(gm, "blocks", json("{\"to\":[2],\"scope\":\"s\"}")));
        assertEquals("400 blocks: missing parameter from; given: to; it takes from, to", e.status() + " " + e.getMessage());
        // What every call may carry, the server's own notes and a null are no parameters of the method.
        assertEquals(1, d.invoke(gm, "blocks", json("{\"from\":[1],\"for\":\"Ann\",\"summary\":\"s\",\"_note\":1,\"x\":null}")).get().getAsInt());
        assertEquals(1, d.invoke(gm, "other", json("{\"anything\":1}")).get().getAsInt(), "not declared: not checked");
        e = assertThrows(RpcException.class, () -> new Args(json("{\"b\":1}")).string("a"));
        assertEquals("missing parameter a; given: b", e.getMessage(), "an object inside a call");
    }

    /**
     * Listeners (the audit, receipts) never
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
        d.invoke(gm, "file", json("{\"action\":\"edit\",\"path\":\"games/x/roles.json\",\"set\":{\"traitor\":\"Ann\"}}")).get();
        d.invoke(gm, "file", json("{\"action\":\"edit\",\"path\":\"games/x/roles.md\",\"old\":\"Bob is the traitor\",\"text\":\"Ann is\"}")).get();
        assertFalse(heard.toString().contains("traitor") || heard.toString().contains("Ann"), "nor what an edit changes: " + heard);
    }

    /** A script read from a file is audited by its path and version; its text is the file's. */
    @Test
    void aScriptFromAFileIsHeardByItsPathAndVersion() throws Exception {
        Dispatch d = new Dispatch(Map.of("script", a -> CompletableFuture.completedFuture(a.raw())));
        List<String> heard = new java.util.ArrayList<>();
        d.listen((caller, method, params, text, result, error, nanos, change) -> heard.add(text));
        d.invoke(gm, "script", json("{\"path\":\"games/x/a.groovy\",\"version\":\"abc123\",\"code\":\"'secret'\"}")).get();
        assertTrue(heard.getFirst().contains("games/x/a.groovy") && heard.getFirst().contains("abc123") && !heard.getFirst().contains("secret"), heard.getFirst());
        d.invoke(gm, "script", json("{\"code\":\"'sent'\"}")).get();
        assertTrue(heard.get(1).contains("sent"), "sent code is heard: " + heard.get(1));
    }

    /** The listeners have heard a call before its caller has the answer, also of a look answered on another thread. */
    @Test
    void aCallerIsAnsweredAfterTheListeners() throws Exception {
        CompletableFuture<JsonElement> later = new CompletableFuture<>();
        Dispatch d = new Dispatch(Map.of("look", a -> later));
        var hearing = new java.util.concurrent.CountDownLatch(1);
        var heard = new java.util.concurrent.CountDownLatch(1);
        d.listen((caller, method, params, text, result, error, nanos, change) -> {
            hearing.countDown();
            try {
                assertTrue(heard.await(10, java.util.concurrent.TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        CompletableFuture<JsonElement> answer = d.invoke(gm, "look", json("{}"));
        Thread other = new Thread(() -> later.complete(new com.google.gson.JsonPrimitive(1)));
        other.start();
        assertTrue(hearing.await(10, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(answer.isDone(), "the listener is still hearing it");
        heard.countDown();
        assertEquals(1, answer.get(10, java.util.concurrent.TimeUnit.SECONDS).getAsInt());
        other.join();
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

    /**
     * A call that first has to know something starts over once it does, its checks included: what was forbidden meanwhile
     * is refused, a retry under its key joins it, and a call that still waits then is refused rather than tried for ever.
     */
    @Test
    void aCallThatWaitsStartsOver() throws Exception {
        CompletableFuture<Void> known = new CompletableFuture<>();
        AtomicInteger counted = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean allowed = new java.util.concurrent.atomic.AtomicBoolean(true);
        Dispatch d = new Dispatch(Map.of(
                "waits", a -> known.isDone() ? CompletableFuture.completedFuture(new JsonPrimitive(runs.incrementAndGet()))
                        : CompletableFuture.failedFuture(new Waits(known, Runnable::run)),
                "never", a -> CompletableFuture.failedFuture(new Waits(known, Runnable::run))),
                List.of(Dispatch.Check.once((caller, method, params) -> counted.incrementAndGet()), (caller, method, params) -> {
                    if (!allowed.get() && !params.has("free")) throw new RpcException(423, "paused", "no");
                }), (m, p) -> false);
        var free = json("{\"free\":1}");
        CompletableFuture<JsonElement> first = d.invoke(gm, "waits", free, "k"), retry = d.invoke(gm, "waits", free, "k"),
                paused = d.invoke(gm, "waits", null), never = d.invoke(gm, "never", free);
        assertFalse(first.isDone() || retry.isDone() || paused.isDone() || never.isDone());
        allowed.set(false);
        known.complete(null);
        assertEquals(1, first.get().getAsInt());
        assertEquals(1, retry.get().getAsInt(), "one call, run once");
        assertEquals(423, status(paused), "checked again");
        assertEquals(503, status(never));
        assertEquals(1, runs.get());
        assertEquals(4, counted.get(), "each call counts once");
        CompletableFuture<Void> nobody = new CompletableFuture<>();
        var unknown = new Dispatch(Map.of("waits", a -> CompletableFuture.failedFuture(new Waits(nobody, Runnable::run)))).invoke(gm, "waits", null);
        nobody.completeExceptionally(RpcException.notFound("nobody"));
        assertEquals(404, status(unknown), "why it cannot be known is the answer");
    }

    private static int status(CompletableFuture<?> call) {
        Throwable e = assertThrows(java.util.concurrent.ExecutionException.class, call::get).getCause();
        return ((RpcException) e).status();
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

    /** One agent's many keys never push out another agent's retry protection. */
    @Test
    void keysAreKeptPerAgent() throws Exception {
        dispatch.invoke(builder, "count", null, "mine").get();
        for (int i = 0; i < Dispatch.MAX_KEYS + 10; i++) dispatch.invoke(gm, "count", null, "k" + i);
        int before = runs.get();
        dispatch.invoke(builder, "count", null, "mine").get();
        assertEquals(before, runs.get(), "the builder's retry still gets its first result");
    }
    /**
     * A mind's {@code for} names a person; the binder turns it into the ticket of their line delivered
     * to that mind before the requester is resolved, so the call acts as that person; a refused for is refused before
     * the method runs. Other callers' params pass unchanged.
     */
    @Test
    void theBinderResolvesAMindsForBeforeTheRequester() throws Exception {
        java.util.UUID ann = java.util.UUID.randomUUID();
        java.util.concurrent.atomic.AtomicReference<Caller> seen = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger ran = new java.util.concurrent.atomic.AtomicInteger();
        Dispatch d = new Dispatch(Map.of("echo", a -> {
            ran.incrementAndGet();
            seen.set(a.caller());
            return CompletableFuture.completedFuture(a.raw());
        }), List.of(), (m, p) -> false, clock::get);
        d.requester((caller, params) -> caller.withRequester(params.get("for").getAsString().equals("t-ann") ? ann : null));
        d.binder((caller, method, params) -> {
            if (caller.mind() == null || !params.has("for")) return params;
            if (!params.get("for").getAsString().equals("Ann")) throw new RpcException(403, "for", "no line from them");
            JsonObject bound = params.deepCopy();
            bound.addProperty("for", "t-ann");
            return bound;
        });
        Caller judge = new Caller(agents.get("gm"), "127.0.0.1", null, null, "judge");
        JsonObject out = d.invoke(judge, "echo", json("{\"for\":\"Ann\"}")).get().getAsJsonObject();
        assertEquals("t-ann", out.get("for").getAsString(), "the name became the delivered line's ticket");
        assertEquals(ann, seen.get().requester());
        RpcException refused = assertThrows(RpcException.class, () -> d.invoke(judge, "echo", json("{\"for\":\"Bob\"}")));
        assertEquals(403, refused.status());
        assertEquals(1, ran.get(), "a refused for never runs the method");
        d.invoke(gm, "echo", json("{\"for\":\"t-ann\"}")).get();
        assertEquals(ann, seen.get().requester(), "an agent that is not a mind passes a ticket as before");
    }

    /**
     * A mind's call needs no for: the server works out whom its turn acts as (the requester hook), the call runs
     * with that person's rights, and its result says so ({@code as}); a caller's own {@code as} field is not taken for it.
     */
    @Test
    void aMindsCallSaysWhomItActsAs() throws Exception {
        Agents agents = Agents.of(Map.of("gm", "g".repeat(32)));
        java.util.UUID ann = java.util.UUID.randomUUID();
        java.util.concurrent.atomic.AtomicReference<Caller> seen = new java.util.concurrent.atomic.AtomicReference<>();
        Dispatch d = new Dispatch(Map.of("echo", a -> {
            seen.set(a.caller());
            return CompletableFuture.completedFuture(new JsonObject());
        }, "deny", a -> {
            throw new RpcException(403, "policy", "Not allowed: guest may not blocks");
        }), List.of(), (m, p) -> false, () -> 0L);
        d.requester((caller, params) -> caller.withRequester(caller.mind() != null ? ann : null));
        d.as((caller, params) -> caller.mind() != null ? "Ann (member)" : null);
        Caller judge = new Caller(agents.get("gm"), "127.0.0.1", null, null, "judge");
        JsonObject out = d.invoke(judge, "echo", new JsonObject()).get().getAsJsonObject();
        assertEquals("Ann (member)", out.get("as").getAsString());
        assertEquals(ann, seen.get().requester(), "the person's rights, with no for");
        RpcException refused = assertThrows(RpcException.class, () -> d.invoke(judge, "deny", new JsonObject()));
        assertEquals("Ann (member)", refused.details().get("as").getAsString(), "a refusal says whom too, whichever layer refused");
        Caller gm = new Caller(agents.get("gm"), "127.0.0.1");
        JsonObject plain = d.invoke(gm, "echo", new JsonObject()).get().getAsJsonObject();
        assertFalse(plain.has("as"), "an agent's call without a ticket names nobody");
        assertEquals(null, seen.get().requester());
    }

    /**
     * A call whose change is not fully undoable says so in its result (on a copy: results can be shared). Either way
     * it answers once its change is closed.
     */
    @Test
    void aPartlyRecordedChangeIsSaidInTheResult() throws Exception {
        JsonObject shared = json("{\"done\":true}");
        java.util.concurrent.atomic.AtomicReference<String> why = new java.util.concurrent.atomic.AtomicReference<>("truncated");
        CompletableFuture<Void> closed = new CompletableFuture<>();
        Dispatch d = new Dispatch(Map.of("fill", a -> CompletableFuture.completedFuture(shared)), List.of(), (m, p) -> false, clock::get);
        d.around(new Dispatch.Around() {
            public Object begin(Caller caller, String method, JsonObject params) {
                return "token";
            }

            public <T, E extends Exception> T within(Object token, Dispatch.ThrowingSupplier<T, E> work) throws E {
                return work.get();
            }

            public CompletableFuture<?> end(Object token) {
                return closed;
            }

            public long id(Object token) {
                return 7;
            }

            public String partial(Object token) {
                return why.get();
            }
        });
        CompletableFuture<JsonElement> answer = d.invoke(gm, "fill", json("{}"));
        assertFalse(answer.isDone(), "no answer while the change is open: an undo right after it would be refused");
        closed.complete(null);
        JsonObject out = answer.get().getAsJsonObject();
        assertEquals("partial", out.get("undo").getAsString(), out.toString());
        assertTrue(out.get("undo_partial").getAsString().contains("only the first"), out.toString());
        assertFalse(shared.has("undo"), "the shared result is not changed");
        why.set(null);
        assertFalse(d.invoke(gm, "fill", json("{}")).get().getAsJsonObject().has("undo"), "a whole change says nothing");
    }

    /**
     * Every 403 {@code policy} refusal reaches the caller with {@code who_can_allow} and {@code plain},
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
                // The 429s of owner defaults (an hourly quota, prepared areas per agent).
                "quota", a -> {
                    throw new RpcException(429, "quota", "Over the hourly quota build.blocks");
                },
                "areas", a -> CompletableFuture.failedFuture(new RpcException(429, "areas", "Agent gm holds 16 prepared areas")),
                // The calls per minute, the jobs per worker and the admin asks are owner defaults too; a cap marked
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
