package ua.zentix.almighty.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bridge over real loopback HTTP: per-agent tokens, caller identity, origin rule, failed-auth lockout, separate pools
 * for long polls and calls, request parsing, method errors. Unicode payloads exercise UTF-8 round trips.
 */
class BridgeTest {
    private Bridge bridge;
    private final AtomicLong clock = new AtomicLong(1_000_000);
    /** Released at test end: "hold" calls block a long-poll thread until then. */
    private final CountDownLatch release = new CountDownLatch(1);
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    @BeforeEach
    void start() throws Exception {
        Map<String, Method> methods = new java.util.HashMap<>(Map.of(
                "echo", a -> CompletableFuture.completedFuture(a.raw()),
                "need", a -> CompletableFuture.completedFuture(new JsonPrimitive(a.integer("n", 1, 10))),
                "boom", a -> CompletableFuture.failedFuture(new IllegalStateException("broken")),
                "late", a -> CompletableFuture.failedFuture(RpcException.conflict("busy")),
                "throws", a -> {
                    throw new IllegalArgumentException("immediate");
                },
                "whoami", a -> CompletableFuture.completedFuture(new JsonPrimitive(a.caller().name())),
                "late429", a -> CompletableFuture.failedFuture(new RpcException(429, "rate", "slow down")),
                "jobwait", a -> CompletableFuture.completedFuture(new JsonPrimitive("job done")),
                "hold", a -> {
                    CompletableFuture<com.google.gson.JsonElement> f = new CompletableFuture<>();
                    Thread.ofVirtual().start(() -> {
                        try {
                            release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        f.complete(new JsonPrimitive("released"));
                    });
                    return f;
                }));
        // A job wait that stays until release, on the wait lane.
        methods.put("holdjob", methods.get("hold"));
        Agents agents = Agents.of(Map.of("gm", "secret-abc", "builder", "secret-builder"));
        bridge = new Bridge(new InetSocketAddress("127.0.0.1", 0), agents, new Dispatch(methods), new Lanes(Set.of("hold"), Set.of("jobwait", "holdjob")),
                Set.of("https://allowed.example"), null, clock::get);
        bridge.start();
    }

    @AfterEach
    void stop() {
        release.countDown();
        bridge.stop();
    }

    private HttpResponse<String> post(String token, String body) throws Exception {
        return post(token, body, null);
    }

    private List<CompletableFuture<HttpResponse<String>>> holds(String method, int n) {
        List<CompletableFuture<HttpResponse<String>>> held = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            held.add(http.sendAsync(request("secret-abc", "{\"method\":\"" + method + "\"}", null), HttpResponse.BodyHandlers.ofString()));
        }
        return held;
    }

    private HttpRequest request(String token, String body, String origin) {
        HttpRequest.Builder r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + bridge.address().getPort() + "/rpc"))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) r.header("Authorization", "Bearer " + token);
        if (origin != null) r.header("Origin", origin);
        return r.build();
    }

    private HttpResponse<String> post(String token, String body, String origin) throws Exception {
        return http.send(request(token, body, origin), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonObject json(HttpResponse<String> r) {
        return JsonParser.parseString(r.body()).getAsJsonObject();
    }

    @Test
    void echoWithToken() throws Exception {
        HttpResponse<String> r = post("secret-abc", "{\"method\":\"echo\",\"params\":{\"слово\":\"привет\"}}");
        assertEquals(200, r.statusCode());
        JsonObject body = json(r);
        assertTrue(body.get("ok").getAsBoolean());
        assertEquals("привет", body.getAsJsonObject("result").get("слово").getAsString());
    }

    /**
     * An answer never waits for the client's delayed acknowledgement (Java 21: 44 ms a call over a kept connection, 0.2 ms
     * with it). Checked by the property, not the clock: the JDK reads it once per JVM, and another test's server may come first.
     */
    @Test
    void answersAreSentAtOnce() {
        assertEquals("true", System.getProperty("sun.net.httpserver.nodelay"));
    }

    @Test
    void wrongOrMissingTokenRejected() throws Exception {
        assertEquals(401, post(null, "{\"method\":\"echo\"}").statusCode());
        assertEquals(401, post("secret-abd", "{\"method\":\"echo\"}").statusCode());
        assertEquals("unauthorized", json(post("x", "{}")).getAsJsonObject("error").get("code").getAsString());
    }

    @Test
    void getRejected() throws Exception {
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + bridge.address().getPort() + "/rpc"))
                .header("Authorization", "Bearer secret-abc").GET().build();
        assertEquals(405, http.send(r, HttpResponse.BodyHandlers.ofString()).statusCode());
    }

    @Test
    void badRequests() throws Exception {
        assertEquals(400, post("secret-abc", "не json").statusCode());
        assertEquals(400, post("secret-abc", "[1, 2]").statusCode());
        assertEquals(400, post("secret-abc", "{\"params\":{}}").statusCode());
        assertEquals(400, post("secret-abc", "{\"method\":\"echo\",\"params\":[1]}").statusCode());
        HttpResponse<String> missing = post("secret-abc", "{\"method\":\"нет\"}");
        assertEquals(404, missing.statusCode());
        assertTrue(json(missing).getAsJsonObject("error").get("message").getAsString().contains("echo"), "method list");
        HttpResponse<String> range = post("secret-abc", "{\"method\":\"need\",\"params\":{\"n\":11}}");
        assertEquals(400, range.statusCode());
        assertFalse(json(range).get("ok").getAsBoolean());
    }

    @Test
    void methodErrors() throws Exception {
        assertEquals(500, post("secret-abc", "{\"method\":\"boom\"}").statusCode());
        assertEquals(500, post("secret-abc", "{\"method\":\"throws\"}").statusCode());
        HttpResponse<String> late = post("secret-abc", "{\"method\":\"late\"}");
        assertEquals(409, late.statusCode());
        assertEquals("busy", json(late).getAsJsonObject("error").get("message").getAsString());
    }

    @Test
    void eachAgentIsItsOwnCaller() throws Exception {
        assertEquals("gm", json(post("secret-abc", "{\"method\":\"whoami\"}")).get("result").getAsString());
        assertEquals("builder", json(post("secret-builder", "{\"method\":\"whoami\"}")).get("result").getAsString());
        assertEquals("gm", json(post("secret-abc", "{\"method\":\"whoami\",\"params\":{\"agent\":\"builder\"}}"))
                .get("result").getAsString(), "parameters cannot change who is calling");
        assertTrue(bridge.agents().get("builder").lastSeenMillis() > 0, "presence recorded");
    }

    @Test
    void browserOriginsRefusedUnlessAllowed() throws Exception {
        HttpResponse<String> r = post("secret-abc", "{\"method\":\"echo\"}", "http://evil.example");
        assertEquals(403, r.statusCode());
        assertEquals("forbidden_origin", json(r).getAsJsonObject("error").get("code").getAsString());
        assertEquals(403, post("secret-abc", "{\"method\":\"echo\"}", "null").statusCode());
        assertEquals(200, post("secret-abc", "{\"method\":\"echo\"}", "https://allowed.example").statusCode());
        assertEquals(200, post("secret-abc", "{\"method\":\"echo\"}").statusCode(), "no Origin: native client");
    }

    @Test
    void failedAuthenticationLocksTheAddressOut() throws Exception {
        for (int i = 0; i < AuthGuard.FREE_FAILURES; i++) assertEquals(401, post("guess-" + i, "{\"method\":\"echo\"}").statusCode());
        HttpResponse<String> locked = post("secret-right-guess", "{\"method\":\"echo\"}");
        assertEquals(429, locked.statusCode(), "guessing waits out the lockout");
        assertEquals("locked_out", json(locked).getAsJsonObject("error").get("code").getAsString());
        assertEquals(200, post("secret-abc", "{\"method\":\"echo\"}").statusCode(),
                "a valid token still passes: a stale client on the same address cannot lock the live agents out");
        for (int i = 0; i < AuthGuard.FREE_FAILURES; i++) post("guess-" + i, "{\"method\":\"echo\"}");
        clock.addAndGet(AuthGuard.FIRST_LOCK_MS);
        assertEquals(401, post("guess-again", "{\"method\":\"echo\"}").statusCode(), "lockout over");
    }

    /** An app looks for the sign-in with a request that has no token: never counted as a guess, and answered 401 in a lockout too. */
    @Test
    void requestsWithoutATokenAreNeverLockedOut() throws Exception {
        for (int i = 0; i < 3 * AuthGuard.FREE_FAILURES; i++) assertEquals(401, unsigned().statusCode());
        assertEquals(401, post("guess", "{\"method\":\"echo\"}").statusCode(), "they locked nobody out");
        for (int i = 0; i < AuthGuard.FREE_FAILURES; i++) post("guess-" + i, "{\"method\":\"echo\"}");
        assertEquals(429, post("guess", "{\"method\":\"echo\"}").statusCode());
        assertEquals(401, unsigned().statusCode(), "behind one proxy, others' wrong tokens do not stop a new sign-in");
    }

    private HttpResponse<String> unsigned() throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + bridge.address().getPort() + "/rpc"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"method\":\"echo\"}")).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void longPollsDoNotStarveCalls() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> held = holds("hold", Lanes.Lane.POLL.threads);
        // Every long-poll thread is busy: a call still answers at once.
        long start = System.nanoTime();
        assertEquals(200, post("secret-abc", "{\"method\":\"echo\"}").statusCode());
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
        release.countDown();
        for (CompletableFuture<HttpResponse<String>> f : held) assertEquals(200, f.get(30, TimeUnit.SECONDS).statusCode());
    }

    /**
     * Standing feed polls, as many as the poll lane holds and its queue on top, never delay a call that
     * waits for a job: it has its own threads. The overflow of polls is refused 503 and counted in the poll lane only.
     */
    @Test
    void pollersCannotStarveJobWaits() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> held = holds("hold", Lanes.Lane.POLL.threads + Lanes.Lane.POLL.queue + 8);
        int busy = 0;
        for (int i = 0; i < 400 && busy < 8; i++) {
            Thread.sleep(25);
            busy = 0;
            for (CompletableFuture<HttpResponse<String>> f : held) if (f.isDone() && f.get().statusCode() == 503) busy++;
        }
        assertEquals(8, busy, "only the polls beyond threads and queue are refused");
        assertEquals(Lanes.Lane.POLL.queue, bridge.queued(Lanes.Lane.POLL));
        for (int i = 0; i < 20; i++) {
            long start = System.nanoTime();
            HttpResponse<String> r = post("secret-abc", "{\"method\":\"jobwait\"}");
            assertEquals(200, r.statusCode());
            assertEquals("job done", json(r).get("result").getAsString());
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2), "a job wait answers at once beside a full poll lane");
        }
        JsonObject lanes = bridge.saturation();
        assertEquals(8, lanes.getAsJsonObject("poll").get("rejected_503").getAsLong());
        assertEquals(Lanes.Lane.POLL.threads, lanes.getAsJsonObject("poll").get("busy").getAsInt());
        assertEquals(Lanes.Lane.POLL.queue, lanes.getAsJsonObject("poll").get("queued").getAsInt());
        assertEquals(0, lanes.getAsJsonObject("wait").get("rejected_503").getAsLong());
        assertEquals(0, lanes.getAsJsonObject("call").get("rejected_503").getAsLong());
        release.countDown();
        for (CompletableFuture<HttpResponse<String>> f : held) {
            int status = f.get(30, TimeUnit.SECONDS).statusCode();
            assertTrue(status == 200 || status == 503, "status " + status);
        }
    }

    /**
     * The owner sizes each lane (almighty-common.toml [bridge]); the queue stays bounded at the owner's size, and
     * the defaults are today's figures.
     */
    @Test
    void lanesTakeTheOwnersSizes() throws Exception {
        bridge.stop();
        bridge = new Bridge(new InetSocketAddress("127.0.0.1", 0), Agents.of(Map.of("gm", "secret-abc")),
                new Dispatch(Map.of("hold", a -> {
                    CompletableFuture<com.google.gson.JsonElement> f = new CompletableFuture<>();
                    Thread.ofVirtual().start(() -> {
                        try {
                            release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        f.complete(new JsonPrimitive("released"));
                    });
                    return f;
                })), new Lanes(Set.of("hold"), Set.of()).sized(Map.of(Lanes.Lane.POLL, new Lanes.Size(2, 3))), Set.of(), null, clock::get);
        bridge.start();
        List<CompletableFuture<HttpResponse<String>>> held = holds("hold", 2 + 3 + 4);
        int busy = 0;
        for (int i = 0; i < 400 && busy < 4; i++) {
            Thread.sleep(25);
            busy = 0;
            for (CompletableFuture<HttpResponse<String>> f : held) if (f.isDone() && f.get().statusCode() == 503) busy++;
        }
        assertEquals(4, busy, "beyond the owner's 2 threads and 3 queued: 503 at once");
        JsonObject poll = bridge.saturation().getAsJsonObject("poll");
        assertEquals(2, poll.get("threads").getAsInt());
        assertEquals(3, poll.get("queue").getAsInt());
        assertEquals(Lanes.Lane.CALL.threads, bridge.saturation().getAsJsonObject("call").get("threads").getAsInt(), "unsized lanes keep the defaults");
        release.countDown();
        for (CompletableFuture<HttpResponse<String>> f : held) f.get(30, TimeUnit.SECONDS);
    }

    @Test
    void defaultSizesAreTodaysFigures() {
        Lanes l = new Lanes(Set.of(), Set.of());
        assertEquals(new Lanes.Size(8, 64), l.size(Lanes.Lane.CALL));
        assertEquals(new Lanes.Size(64, 64), l.size(Lanes.Lane.WAIT));
        assertEquals(new Lanes.Size(128, 128), l.size(Lanes.Lane.POLL));
        assertEquals(8, ua.zentix.almighty.GmConfig.BRIDGE_CALL_THREADS.get());
        assertEquals(128, ua.zentix.almighty.GmConfig.BRIDGE_POLL_QUEUE.get());
        assertEquals(32, ua.zentix.almighty.GmConfig.JOBS_PER_SCOPE.get());
        assertEquals(256, ua.zentix.almighty.GmConfig.JOBS_PER_AGENT.get());
    }

    /** Job waits that fill their own lane do not hold back polls or calls either. */
    @Test
    void jobWaitsDoNotStarvePolls() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> held = holds("holdjob", Lanes.Lane.WAIT.threads);
        for (int i = 0; i < 400 && bridge.saturation().getAsJsonObject("wait").get("busy").getAsInt() < Lanes.Lane.WAIT.threads; i++) Thread.sleep(10);
        assertEquals(200, post("secret-abc", "{\"method\":\"echo\"}").statusCode());
        CompletableFuture<HttpResponse<String>> poll = http.sendAsync(request("secret-abc", "{\"method\":\"hold\"}", null),
                HttpResponse.BodyHandlers.ofString());
        for (int i = 0; i < 400 && bridge.saturation().getAsJsonObject("poll").get("busy").getAsInt() < 1; i++) Thread.sleep(10);
        assertEquals(1, bridge.saturation().getAsJsonObject("poll").get("busy").getAsInt(), "the poll runs at once");
        release.countDown();
        assertEquals(200, poll.get(30, TimeUnit.SECONDS).statusCode());
        for (CompletableFuture<HttpResponse<String>> f : held) assertEquals(200, f.get(30, TimeUnit.SECONDS).statusCode());
    }

    /** status's saturation counts a method's 429 against the pool that served it. */
    @Test
    void refusalsAreCountedPerPool() throws Exception {
        assertEquals(429, post("secret-abc", "{\"method\":\"late429\"}").statusCode());
        assertEquals(1, bridge.saturation().getAsJsonObject("call").get("limited_429").getAsLong());
        assertEquals(0, bridge.saturation().getAsJsonObject("poll").get("limited_429").getAsLong());
    }

    /** A request is a method and its params: a field that is neither is refused, not passed over. */
    @Test
    void aRequestTakesNothingElse() throws Exception {
        assertEquals(400, post("secret-abc", "{\"method\":\"echo\",\"key\":\"k1\"}").statusCode());
    }

    @Test
    void fullPoolAnswersBusy() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> held = holds("hold", Lanes.Lane.POLL.threads + Lanes.Lane.POLL.queue + 8);
        boolean busy = false;
        for (int i = 0; i < 200 && !busy; i++) {
            Thread.sleep(25);
            for (CompletableFuture<HttpResponse<String>> f : held) {
                if (f.isDone() && f.get().statusCode() == 503) busy = true;
            }
        }
        java.util.Map<Integer, Integer> seen = new java.util.TreeMap<>();
        for (CompletableFuture<HttpResponse<String>> f : held) if (f.isDone()) seen.merge(f.get().statusCode(), 1, Integer::sum);
        assertTrue(busy, "overflow is refused with 503, not queued without bound; done: " + seen);
        release.countDown();
        for (CompletableFuture<HttpResponse<String>> f : held) {
            int status = f.get(30, TimeUnit.SECONDS).statusCode();
            assertTrue(status == 200 || status == 503, "status " + status);
        }
    }

    /** Stop() runs on the server thread at shutdown; queued long polls are answered, never run there. */
    @Test
    void stopAnswersQueuedRequestsWithoutRunningThem() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> held = holds("hold", Lanes.Lane.POLL.threads + 4);
        for (int i = 0; i < 400 && bridge.queued(Lanes.Lane.POLL) < 4; i++) Thread.sleep(10);
        assertEquals(4, bridge.queued(Lanes.Lane.POLL), "four holds wait in the queue");
        long start = System.nanoTime();
        bridge.stop();
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2), "stop does not wait for queued polls");
        int stopping = 0;
        for (CompletableFuture<HttpResponse<String>> f : held) {
            try {
                HttpResponse<String> r = f.get(5, TimeUnit.SECONDS);
                if (r.statusCode() == 503 && "stopping".equals(json(r).getAsJsonObject("error").get("code").getAsString())) stopping++;
            } catch (java.util.concurrent.ExecutionException e) {
                // A running hold's connection closed by the stop.
            }
        }
        assertEquals(4, stopping, "each queued request is answered 503 stopping");
    }

    /** Plan 9.1, F1: a valid token from an address outside the agent's allow_from is refused (and counts as a failure). */
    @Test
    void allowFromRefusesOtherAddresses() throws Exception {
        ua.zentix.almighty.policy.Policy p = ua.zentix.almighty.policy.Policy.parse("[agents.builder]\nallow_from = [\"10.0.0.0/8\"]\n");
        ua.zentix.almighty.policy.Nodes.start(null, () -> p);
        try {
            HttpResponse<String> r = post("secret-builder", "{\"method\":\"whoami\"}");
            assertEquals(403, r.statusCode());
            assertEquals("not_allowed_from", json(r).getAsJsonObject("error").get("code").getAsString());
            assertEquals(200, post("secret-abc", "{\"method\":\"whoami\"}").statusCode(), "another agent without allow_from");
        } finally {
            ua.zentix.almighty.policy.Nodes.start(null, ua.zentix.almighty.policy.Policy::defaults);
        }
    }
}
