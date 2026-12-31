package ua.zentix.almighty.bridge;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Call rate: at most {@code perShare} calls of one share of an agent in any 60 s, and at most {@code perAgent} of all the
 * agent's calls together; more get 429 with the seconds until a call is free again. Refused calls are not counted, so a
 * client that backs off recovers. In-process callers (GameTest, the server) are never limited. Thread-safe; one agent's
 * calls share one short lock.
 *
 * <p>A share is the scope a call acts in ({@link Caller#share}): one token carries many minds, their subagents and
 * conversations. Measured 30.11.2026: 50 sessions on one token at 1200 calls a minute for the token got 12 calls through
 * in a minute; game 08.12: one looping script took the whole window, and its siblings and its own {@code job cancel} got
 * 429. A share's own limit keeps a runaway loop from starving the others; the agent's ceiling keeps one token from
 * flooding the server however many scopes it names. A limiter library (Bucket4j, Guava's {@code RateLimiter}) would add a
 * dependency for the sliding window kept here.
 */
public final class CallRate {
    static final long WINDOW_MS = 60_000;
    /** Shares kept per agent before idle ones are swept early (else once a minute; the next threshold is twice the kept). */
    static final int SWEEP_AT = 256;

    private final LongSupplier clockMillis;
    private final Map<String, AgentCalls> agents = new ConcurrentHashMap<>();

    public CallRate(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    private static final class AgentCalls {
        final ArrayDeque<Long> all = new ArrayDeque<>();
        final Map<String, ArrayDeque<Long>> shares = new HashMap<>();
        int sweepAt = SWEEP_AT;
        long sweptAt;
    }

    /**
     * Count one call of {@code share} ("": the agent's own) of {@code agent}; 429 when the share already made
     * {@code perShare} calls in the last minute or the agent {@code perAgent} (0: no limit for either).
     */
    public void charge(String agent, String share, long perShare, long perAgent) throws RpcException {
        if (perShare <= 0 && perAgent <= 0) return;
        AgentCalls a = agents.computeIfAbsent(agent, k -> new AgentCalls());
        long wait;
        String over;
        synchronized (a) {
            long now = clockMillis.getAsLong();
            // A refused call adds no window: made-up scopes cost memory only for calls that pass.
            ArrayDeque<Long> mine = a.shares.get(share);
            if (mine != null) trim(mine, now, perShare);
            trim(a.all, now, perAgent);
            if (mine != null && perShare > 0 && mine.size() >= perShare) {
                wait = waitSeconds(mine, now);
                over = "Over " + perShare + " calls a minute for " + (share.isEmpty() ? "" : "scope " + share + " of ") + "agent " + agent + " ([quotas] calls_per_minute, per scope)";
            } else if (perAgent > 0 && a.all.size() >= perAgent) {
                wait = waitSeconds(a.all, now);
                over = "Over " + perAgent + " calls a minute for agent " + agent + " across all its scopes ([quotas] agent_calls_per_minute)";
            } else {
                if (perShare > 0) a.shares.computeIfAbsent(share, k -> new ArrayDeque<>()).addLast(now);
                if (perAgent > 0) a.all.addLast(now);
                if (a.shares.size() > a.sweepAt || now - a.sweptAt >= WINDOW_MS) sweep(a, now);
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

    /** Forget shares with no call in the last minute: memory stays bounded by the calls of one window. */
    private static void sweep(AgentCalls a, long now) {
        for (Iterator<ArrayDeque<Long>> i = a.shares.values().iterator(); i.hasNext(); ) {
            ArrayDeque<Long> times = i.next();
            if (times.isEmpty() || now - times.peekLast() >= WINDOW_MS) i.remove();
        }
        a.sweepAt = Math.max(SWEEP_AT, a.shares.size() * 2);
        a.sweptAt = now;
    }

    /** Shares of an agent with a window kept (tests). */
    int shares(String agent) {
        AgentCalls a = agents.get(agent);
        if (a == null) return 0;
        synchronized (a) {
            return a.shares.size();
        }
    }
}
