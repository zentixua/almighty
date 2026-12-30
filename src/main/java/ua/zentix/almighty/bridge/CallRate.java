package ua.zentix.almighty.bridge;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Call rate (plan S6, F2, F14; VISION V21): at most {@code perWorker} calls of one worker of an agent in any 60 s, and
 * at most {@code perAgent} of all the agent's workers together; more get 429 with the seconds until a call is free
 * again. Refused calls are not counted, so a client that backs off recovers. In-process callers (GameTest, the server)
 * are never limited. Thread-safe; one agent's calls share one short lock.
 *
 * <p>Why per worker: one token may carry a dispatcher and dozens of workers (one per conversation). E1 (30.11.2026):
 * 50 sessions on one token at 1200 calls a minute for the token got 12 calls through in a minute. A worker's own
 * limit keeps a runaway loop in one conversation from starving the others; the agent's ceiling keeps one token
 * from flooding the server however many worker names it makes up.
 *
 * <p>The worker is the name the client sends ({@link Bridge#WORKER_HEADER}), as API gateways key rate limits on a
 * request header (Envoy's rate-limit descriptors, NGINX {@code limit_req_zone $http_…}). The established handles do
 * not fit: MCP's {@code Mcp-Session-Id} is issued by servers that keep sessions, and this endpoint is sessionless by
 * design (the modern protocol era has none); a TCP connection is not a worker (clients pool and reopen them); a
 * limiter library (Bucket4j, Guava's {@code RateLimiter}) would add a dependency for the sliding window kept here.
 * A call without a name counts in the window of the scope it acts in ({@code Caller.scope}, which a mind's host stamps on
 * each subagent's calls): game 08.12, a mind's workers sent no header, so one worker's looping script took the whole
 * window and its siblings and its own {@code job cancel} got 429. Calls with neither share the agent's default window.
 */
public final class CallRate {
    static final long WINDOW_MS = 60_000;
    /** Workers kept per agent before idle ones are swept early (else once a minute; the next threshold is twice the kept). */
    static final int SWEEP_AT = 256;

    private final LongSupplier clockMillis;
    private final Map<String, AgentCalls> agents = new ConcurrentHashMap<>();

    public CallRate(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    private static final class AgentCalls {
        final ArrayDeque<Long> all = new ArrayDeque<>();
        final Map<String, ArrayDeque<Long>> workers = new HashMap<>();
        int sweepAt = SWEEP_AT;
        long sweptAt;
    }

    /**
     * Count one call of {@code worker} (null: the agent's default) of {@code agent}; 429 when the worker already made
     * {@code perWorker} calls in the last minute or the agent {@code perAgent} (0: no limit for either).
     */
    public void charge(String agent, String worker, long perWorker, long perAgent) throws RpcException {
        charge(agent, worker, null, perWorker, perAgent);
    }

    /**
     * As {@link #charge(String, String, long, long)}, a call without a worker name counting in the window of
     * {@code scope}, the scope it acts in (null: the agent's default window). A named worker's window is its name's,
     * whatever scope it acts in.
     */
    public void charge(String agent, String worker, String scope, long perWorker, long perAgent) throws RpcException {
        if (perWorker <= 0 && perAgent <= 0) return;
        // Worker names and scope paths never collide: a scope's window key starts with a character a header cannot send.
        String key = worker != null ? worker : scope != null ? "\n" + scope : "";
        AgentCalls a = agents.computeIfAbsent(agent, k -> new AgentCalls());
        long wait;
        String over;
        synchronized (a) {
            long now = clockMillis.getAsLong();
            // A refused call adds no window: made-up worker names cost memory only for calls that pass.
            ArrayDeque<Long> mine = a.workers.get(key);
            if (mine != null) trim(mine, now, perWorker);
            trim(a.all, now, perAgent);
            if (mine != null && perWorker > 0 && mine.size() >= perWorker) {
                wait = waitSeconds(mine, now);
                over = "Over " + perWorker + " calls a minute for " + (worker != null ? "worker " + worker + " of agent " + agent
                        : scope != null ? "scope " + scope + " of agent " + agent : "agent " + agent)
                        + " ([quotas] calls_per_minute: per " + Bridge.WORKER_HEADER + " worker, else per scope)";
            } else if (perAgent > 0 && a.all.size() >= perAgent) {
                wait = waitSeconds(a.all, now);
                over = "Over " + perAgent + " calls a minute for agent " + agent + " across all its workers ([quotas] agent_calls_per_minute)";
            } else {
                if (perWorker > 0) a.workers.computeIfAbsent(key, k -> new ArrayDeque<>()).addLast(now);
                if (perAgent > 0) a.all.addLast(now);
                if (a.workers.size() > a.sweepAt || now - a.sweptAt >= WINDOW_MS) sweep(a, now);
                return;
            }
        }
        throw new RpcException(429, "rate", over + ": wait " + wait + " s, and look for a loop that repeats a call");
    }

    /** Forget {@code agent}'s calls (GameTest: the tests share an agent, not its minute). */
    public void forget(String agent) {
        agents.remove(agent);
    }

    /** Drop calls older than the window, and beyond a limit lowered since (it then applies at once). */
    private static void trim(ArrayDeque<Long> times, long now, long limit) {
        while (!times.isEmpty() && now - times.peekFirst() >= WINDOW_MS) times.pollFirst();
        if (limit > 0) while (times.size() > limit) times.pollFirst();
    }

    private static long waitSeconds(ArrayDeque<Long> times, long now) {
        return Math.max(1, (WINDOW_MS - (now - times.peekFirst()) + 999) / 1000);
    }

    /** Forget workers with no call in the last minute: memory stays bounded by the calls of one window. */
    private static void sweep(AgentCalls a, long now) {
        for (Iterator<ArrayDeque<Long>> i = a.workers.values().iterator(); i.hasNext(); ) {
            ArrayDeque<Long> times = i.next();
            if (times.isEmpty() || now - times.peekLast() >= WINDOW_MS) i.remove();
        }
        a.sweepAt = Math.max(SWEEP_AT, a.workers.size() * 2);
        a.sweptAt = now;
    }

    /** Workers of an agent with a window kept (tests). */
    int workers(String agent) {
        AgentCalls a = agents.get(agent);
        if (a == null) return 0;
        synchronized (a) {
            return a.workers.size();
        }
    }
}
