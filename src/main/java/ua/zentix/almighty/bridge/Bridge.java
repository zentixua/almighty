package ua.zentix.almighty.bridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;

/**
 * HTTP bridge: {@code POST /rpc} with body {@code {"method": "...", "params": {...}, "key": "..."}} (key: optional
 * idempotency key, {@link Dispatch}) and header
 * {@code Authorization: Bearer <token>} (one token per agent, {@link Agents}); response {@code {"ok": true, "result": ...}}
 * or {@code {"ok": false, "error": {"code": ..., "message": ...}}}. Uses Java's own HTTP server ({@code jdk.httpserver}).
 *
 * <p>Threads: a small accept pool checks the request (origin, lockout, token, body, JSON) and hands it to one of three
 * bounded pools ({@link Lanes}): calls, waits for work (jobs, views, confirmations) and feed long polls, so standing
 * polls never starve a build's wait and neither starves a call. A full queue answers 503 at once instead of piling up.
 * Each pool counts what it refused (503), what timed out (504) and what was limited (429) since start, for
 * {@code status} ({@link #saturation}). Bridge threads do not access the world; methods do so through the server thread.
 *
 * <p>A client may name its worker with the header {@value #WORKER_HEADER} (on {@code /mcp} also {@code ?worker=}):
 * many workers can share one token, and the call rate counts per worker ({@link CallRate}).
 *
 * <p>Five failed authentications in a minute lock an address out (429) for 5 s, doubling to 5 min; a valid token
 * always passes, so the lockout cannot be used against agents sharing the address.
 *
 * <p>Requests carrying an {@code Origin} header (browsers) are refused unless the origin is allowed: a web page cannot
 * drive the bridge through the owner's browser (DNS rebinding). Native clients send no {@code Origin}.
 */
public final class Bridge {
    private static final Logger LOG = LogUtils.getLogger();
    private final AtomicBoolean stopped = new AtomicBoolean();
    /** Maximum request body: a layered build plan for hundreds of thousands of positions takes a few MB. */
    private static final int MAX_BODY = 16 << 20;
    /**
     * How long the bridge thread waits for a method response. Methods themselves wait less (feed: up to 25 s,
     * build and snapshot: up to 50 s), so this limit is reached only when the server thread stalls.
     */
    private static final long TIMEOUT_SECONDS = 60;
    static final int ACCEPT_THREADS = 4;
    /** The header naming the client's worker: one token may carry many workers, each with its own call rate. */
    public static final String WORKER_HEADER = "X-Almighty-Worker";
    private static final Pattern WORKER = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    /** The pool the current thread belongs to, so a call's failure is counted against its pool. */
    private static final ThreadLocal<Pool> CURRENT = new ThreadLocal<>();
    /** JSON as every answer of this port is written: compact, characters as they are. */
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    static {
        // Java 21's server sends an answer's headers and its body apart, and without TCP_NODELAY the body then waits for the
        // client's delayed acknowledgement: 40 ms on every call over a kept connection. A documented property of the
        // jdk.httpserver module, read once when its first server is made.
        if (System.getProperty("sun.net.httpserver.nodelay") == null) System.setProperty("sun.net.httpserver.nodelay", "true");
    }

    private final HttpServer http;
    private final boolean tls;
    private final ExecutorService accept;
    private final EnumMap<Lanes.Lane, Pool> pools = new EnumMap<>(Lanes.Lane.class);
    private final Agents agents;
    private final Dispatch dispatch;
    private final Lanes lanes;
    private final Set<String> allowedOrigins;
    private final AuthGuard guard;

    /** With {@code tls} (from {@link Tls#context}) the bridge speaks HTTPS only; null: plain HTTP. */
    public Bridge(InetSocketAddress address, Agents agents, Dispatch dispatch, Lanes lanes, Set<String> allowedOrigins,
                  SSLContext tls) throws IOException {
        this(address, agents, dispatch, lanes, allowedOrigins, tls, System::currentTimeMillis);
    }

    Bridge(InetSocketAddress address, Agents agents, Dispatch dispatch, Lanes lanes, Set<String> allowedOrigins,
           SSLContext tls, LongSupplier clockMillis) throws IOException {
        this.agents = agents;
        this.dispatch = dispatch;
        this.lanes = lanes;
        this.allowedOrigins = Set.copyOf(allowedOrigins);
        this.guard = new AuthGuard(clockMillis);
        if (tls == null) {
            this.http = HttpServer.create(address, 64);
        } else {
            HttpsServer https = HttpsServer.create(address, 64);
            https.setHttpsConfigurator(new HttpsConfigurator(tls));
            this.http = https;
        }
        this.tls = tls != null;
        this.accept = pool("accept", ACCEPT_THREADS, Integer.MAX_VALUE, null);
        for (Lanes.Lane lane : Lanes.Lane.values()) pools.put(lane, new Pool(lane, lanes.size(lane)));
        http.setExecutor(accept);
        http.createContext("/rpc", this::handle);
    }

    private static ThreadPoolExecutor pool(String kind, int threads, int queue, Pool owner) {
        AtomicInteger n = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(threads, threads, 60, TimeUnit.SECONDS, queue == Integer.MAX_VALUE
                ? new LinkedBlockingQueue<>() : new ArrayBlockingQueue<>(queue), r -> {
            Thread t = new Thread(() -> {
                CURRENT.set(owner);
                r.run();
            }, "almighty bridge " + kind + " " + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        // Threads start on demand (a core thread is made per task until all exist) and idle ones end: 200 parked
        // threads only while that many polls and waits stand.
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** One lane's executor and its counts since start. */
    private static final class Pool {
        final Lanes.Lane lane;
        final ThreadPoolExecutor executor;
        final AtomicLong unavailable = new AtomicLong();
        final AtomicLong timeouts = new AtomicLong();
        final AtomicLong limited = new AtomicLong();

        final Lanes.Size size;

        Pool(Lanes.Lane lane, Lanes.Size size) {
            this.lane = lane;
            this.size = size;
            this.executor = pool(lane.id(), size.threads(), size.queue(), this);
        }

        void count(int status) {
            switch (status) {
                case 503 -> unavailable.incrementAndGet();
                case 504 -> timeouts.incrementAndGet();
                case 429 -> limited.incrementAndGet();
                default -> {
                }
            }
        }
    }

    public void start() {
        http.start();
    }

    /** Stop: answer queued requests "stopping", reject new requests and disconnect clients waiting for a response. */
    public void stop() {
        if (stopped.getAndSet(true)) return;
        // Queued requests never started: answer them "stopping" without running them. stop() runs on the server
        // thread at shutdown, and running a queued long poll there (an events wait of 25 s, a job wait of 50 s)
        // would hold the world save behind it. Answered before the server stops, so the clients read the answer.
        for (Pool p : pools.values()) drop(p.executor.shutdownNow());
        http.stop(0);
        accept.shutdownNow();
    }

    /** Requests waiting in a lane's queue (tests). */
    int queued(Lanes.Lane lane) {
        return pools.get(lane).executor.getQueue().size();
    }

    /**
     * How full the bridge is, per pool: threads busy and their limit, requests queued and the queue's size, and since
     * start the requests answered 503 (pool full, or the server stopping inside a call), 504 (the server thread did not answer) and 429 (rate,
     * quotas). Safe from any thread.
     */
    public JsonObject saturation() {
        JsonObject out = new JsonObject();
        for (Pool p : pools.values()) {
            JsonObject o = new JsonObject();
            o.addProperty("busy", p.executor.getActiveCount());
            o.addProperty("threads", p.size.threads());
            o.addProperty("queued", p.executor.getQueue().size());
            o.addProperty("queue", p.size.queue());
            o.addProperty("rejected_503", p.unavailable.get());
            o.addProperty("timeouts_504", p.timeouts.get());
            o.addProperty("limited_429", p.limited.get());
            out.add(p.lane.id(), o);
        }
        return out;
    }

    /** Which pool serves a method. */
    public Lanes lanes() {
        return lanes;
    }

    /** Answer queued work that never started; package-private for tests. */
    static void drop(List<Runnable> queued) {
        for (Runnable r : queued) {
            if (r instanceof Queued q) {
                try {
                    q.drop.run();
                } catch (RuntimeException e) {
                    LOG.debug("Almighty bridge: dropping a queued request failed", e);
                }
            }
        }
    }

    /** Work handed to a pool with what answers its client if the pool stops before it starts. */
    record Queued(Runnable work, Runnable drop) implements Runnable {
        @Override
        public void run() {
            work.run();
        }
    }

    public InetSocketAddress address() {
        return http.getAddress();
    }

    /** Whether the bridge speaks HTTPS. */
    public boolean tls() {
        return tls;
    }

    public Agents agents() {
        return agents;
    }

    public Dispatch dispatch() {
        return dispatch;
    }

    /**
     * The minds' tokens (gm-sessions C1): a bearer token of a live mind authenticates as the host agent acting as that
     * mind ({@link Caller#mind}). Set by the server; none in unit tests.
     */
    public interface MindTokens {
        /** The live mind whose token the header carries, or null. */
        String mind(String authorization);

        /** The agent the GM host runs as ({@code [minds] host_agent}). */
        String hostAgent();
    }

    private volatile MindTokens minds;

    public void minds(MindTokens m) {
        this.minds = m;
    }

    /** Mount another endpoint (the MCP endpoint) on the same port; it authenticates with {@link #authenticate}. */
    public void context(String path, HttpHandler handler) {
        http.createContext(path, handler);
    }

    /**
     * Check a request's origin, lockout and token; the caller on success. Every endpoint on this port goes through
     * here, so the origin rule, backoff and per-agent tokens apply to all of them.
     */
    public Caller authenticate(HttpExchange exchange) throws RpcException {
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && !allowedOrigins.contains(origin)) {
            throw new RpcException(403, "forbidden_origin", "Origin " + origin + " is not allowed (bridge.allowed_origins)");
        }
        String address = exchange.getRemoteAddress().getAddress().getHostAddress();
        // A valid token always passes: a lockout only slows guessing, so one stale or hostile client sharing an
        // address (all of loopback, a Docker NAT) cannot lock the live agents out.
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        Agent agent = agents.authenticate(authorization);
        String mind = null;
        MindTokens m = minds;
        if (agent == null && m != null) {
            mind = m.mind(authorization);
            // The host agent acts as the mind; with no such agent (removed) the token is no use.
            if (mind != null) agent = agents.get(m.hostAgent());
            if (agent == null) mind = null;
        }
        if (agent == null) {
            long locked = guard.lockedFor(address);
            if (locked > 0) {
                throw new RpcException(429, "locked_out", "Too many failed authentications from this address; retry in "
                        + (locked + 999) / 1000 + " s");
            }
            long lock = guard.failure(address);
            if (lock > 0) {
                LOG.warn("Almighty bridge: {} failed authentications from {}; locked out for {} s", AuthGuard.FREE_FAILURES, address, lock / 1000);
            } else if (guard.firstInWindow(address)) {
                LOG.warn("Almighty bridge: request without a valid token from {} (an AI app needs no key: it signs in by itself;"
                        + " Claude Code: claude mcp add --transport http almighty <the /mcp URL>, then sign in; /almighty connect shows it)", address);
            }
            throw new RpcException(401, "unauthorized", "Header Authorization: Bearer <token> required");
        }
        // allow_from (plan 9.1, F1): a valid token from an address the owner did not list counts as a failed attempt.
        if (!ua.zentix.almighty.policy.Nodes.policy().allowsFrom(agent.name(), address)) {
            long lock = guard.failure(address);
            LOG.warn("Almighty bridge: agent {}'s token used from {}, not in its allow_from{}", agent.name(), address,
                    lock > 0 ? "; locked out for " + lock / 1000 + " s" : "");
            throw new RpcException(403, "not_allowed_from", "This agent's token is not accepted from " + address + " (allow_from in policy.toml)");
        }
        guard.success(address);
        agent.seen(address);
        return new Caller(agent, address, null, worker(exchange.getRequestHeaders().getFirst(WORKER_HEADER)), mind);
    }

    /**
     * A worker name as a client sent it ({@value #WORKER_HEADER}, or {@code /mcp?worker=}); null when absent. Letters,
     * digits and {@code . _ : -}, at most 64: it keys a rate window and shows in logs, so nothing else is taken.
     */
    public static String worker(String raw) throws RpcException {
        if (raw == null || raw.isEmpty()) return null;
        if (!WORKER.matcher(raw).matches()) {
            throw RpcException.badRequest("worker (" + WORKER_HEADER + "): 1-64 letters, digits, '.', '_', ':' or '-'");
        }
        return raw;
    }

    /**
     * Run work on a lane's pool; false if that pool is full (counted as a 503 there). {@code drop} answers the client
     * instead (and closes its exchange) if the bridge stops before the work starts; it never runs the work.
     */
    public boolean submit(Lanes.Lane lane, Runnable work, Runnable drop) {
        Pool pool = pools.get(lane);
        try {
            pool.executor.execute(new Queued(work, drop));
            return true;
        } catch (RejectedExecutionException e) {
            pool.count(503);
            return false;
        }
    }

    private void handle(HttpExchange exchange) {
        boolean handedOff = false;
        try {
            Request request = accept(exchange);
            Lanes.Lane lane = lanes.of(request.method);
            handedOff = submit(lane, () -> {
                try {
                    finish(exchange, request);
                } finally {
                    exchange.close();
                }
            }, () -> {
                trySend(exchange, new RpcException(503, "stopping", "The server is stopping"));
                exchange.close();
            });
            if (!handedOff) send(exchange, 503, error("busy", "The bridge is busy (too many " + switch (lane) {
                case POLL -> "feed polls";
                case WAIT -> "waits for jobs";
                case CALL -> "calls";
            } + " waiting); retry shortly"));
        } catch (RpcException e) {
            trySend(exchange, e);
        } catch (IOException e) {
            // The client disconnected before receiving a response.
        } finally {
            if (!handedOff) exchange.close();
        }
    }

    private record Request(Caller caller, String method, JsonObject params, String key) {}

    private Request accept(HttpExchange exchange) throws RpcException, IOException {
        if (!"POST".equals(exchange.getRequestMethod())) throw new RpcException(405, "method_not_allowed", "Only POST /rpc");
        Caller caller = authenticate(exchange);
        byte[] body = body(exchange);
        if (body == null) throw new RpcException(413, "too_large", "Request body larger than " + (MAX_BODY >> 20) + " MB");
        JsonObject request;
        try {
            JsonElement parsed = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) throw RpcException.badRequest("Expected an object {\"method\": ..., \"params\": {...}}");
            request = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw RpcException.badRequest("Not JSON: " + e.getMessage());
        }
        JsonElement name = request.get("method");
        if (name == null || !name.isJsonPrimitive()) throw RpcException.badRequest("Missing field method");
        JsonElement params = request.get("params");
        if (params != null && !params.isJsonNull() && !params.isJsonObject()) throw RpcException.badRequest("params: expected an object");
        JsonElement key = request.get("key");
        if (key != null && !key.isJsonNull() && !key.isJsonPrimitive()) throw RpcException.badRequest("key: expected a string");
        return new Request(caller, name.getAsString(), params == null || params.isJsonNull() ? null : params.getAsJsonObject(),
                key == null || key.isJsonNull() ? null : key.getAsString());
    }

    private void finish(HttpExchange exchange, Request request) {
        try {
            send(exchange, 200, ok(call(request.caller, request.method, request.params, request.key)));
        } catch (RpcException e) {
            trySend(exchange, e);
        } catch (IOException e) {
            // The client disconnected before receiving a response.
        }
    }

    /** Invoke and wait for a method's result, mapping failures to bridge errors; {@code key}: idempotency key or null. */
    public JsonElement call(Caller caller, String method, JsonObject params, String key) throws RpcException {
        try {
            return invoke(caller, method, params, key);
        } catch (RpcException e) {
            Pool pool = CURRENT.get();
            if (pool != null) pool.count(e.status());
            throw e;
        }
    }

    private JsonElement invoke(Caller caller, String method, JsonObject params, String key) throws RpcException {
        try {
            return dispatch.invoke(caller, method, params, key).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RpcException rpc) throw rpc;
            LOG.warn("Almighty bridge: method {} failed", method, cause);
            throw new RpcException(500, "internal", cause.getClass().getSimpleName() + ": " + cause.getMessage());
        } catch (TimeoutException e) {
            throw new RpcException(504, "timeout",
                    "The server did not answer within " + TIMEOUT_SECONDS + " s (the server thread is busy); the call may still run later");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RpcException.unavailable("The bridge is stopping");
        } catch (RuntimeException e) {
            LOG.warn("Almighty bridge: method {} failed", method, e);
            throw new RpcException(500, "internal", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** {@code localhost} or a loopback IP literal; a name such as {@code 127.evil.example} is not. */
    public static boolean loopback(String host) {
        if (host == null) return false;
        String h = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if (h.equalsIgnoreCase("localhost")) return true;
        if (h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) return true;
        return h.matches("127\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")
                && java.util.Arrays.stream(h.split("\\.")).allMatch(x -> Integer.parseInt(x) <= 255);
    }

    private static void trySend(HttpExchange exchange, RpcException e) {
        try {
            send(exchange, e.status(), error(e));
        } catch (IOException ignored) {
            // The client disconnected before receiving a response.
        }
    }

    /** The request's whole body if no larger than {@link #MAX_BODY}; null otherwise. */
    public static byte[] body(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
        return body.length > MAX_BODY ? null : body;
    }

    private static JsonObject ok(JsonElement result) {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        out.add("result", result);
        return out;
    }

    /** The error object of a refusal, with its extra fields ({@code allowed}, {@code node} …). */
    public static JsonObject error(RpcException e) {
        JsonObject out = error(e.code(), e.getMessage());
        if (e.details() != null) {
            for (var d : e.details().entrySet()) out.getAsJsonObject("error").add(d.getKey(), d.getValue());
        }
        return out;
    }

    public static JsonObject error(String code, String message) {
        JsonObject err = new JsonObject();
        err.addProperty("code", code);
        err.addProperty("message", message);
        JsonObject out = new JsonObject();
        out.addProperty("ok", false);
        out.add("error", err);
        return out;
    }

    /** Answer with JSON, on every endpoint of this port. */
    public static void send(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
