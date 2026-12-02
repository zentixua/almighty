package ua.zentix.almighty.feed;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The owner's limits as the harness reports them (VISION Scalability: "when a limit is reached, the player sees which
 * and their place in line, never silence"; ADR-6). Only a harness knows when its owner's caps hold requests back, so it
 * says so with {@code requests.limit {reached, reason, lane?}} and repeats it while it lasts. A word lapses after
 * {@value #TTL_MS} ms unless repeated, so a dispatcher that died never leaves players reading "busy".
 *
 * <p>Per worker (E8.4; spike Q4.3: two runners on one agent overwrote each other's word 78 times in one run): each
 * worker of an agent (the client's {@code X-Almighty-Worker}) holds its own word, and an agent's requests count as held
 * back only while <em>every</em> live worker of it reports a limit: while one worker still takes requests, nobody is in
 * line. The reason the players read is the most binding one any of them gives ({@link #REASONS}, in that order).
 *
 * <p>Plain Java: a few entries keyed by agent, worker and lane. Guarded by {@link Requests}' lock.
 */
final class Limits {
    /** A limit lasts this long unless the harness repeats it. */
    static final long TTL_MS = 60_000;
    /**
     * Why requests wait, most binding first: the owner's budget is spent for now; the model's provider limits it; the
     * server's tick rate holds the GM back; the harness has no room for another live session; all of the owner's
     * workers are busy. Each has its own line for the player ({@code almighty.status.queued_*}).
     */
    static final List<String> REASONS = List.of("budget", "model_limit", "tps", "capacity", "workers");

    record Limit(String reason, long until) {}

    /** agent → worker ("" when unnamed) → lane ("" for every lane) → its limit. */
    private final Map<String, Map<String, Map<String, Limit>>> limits = new HashMap<>();

    /** A worker's word: {@code reached} sets (or renews) its limit, otherwise clears it. */
    void set(String agent, String worker, String lane, String reason, boolean reached, long now) {
        Map<String, Map<String, Limit>> byWorker = limits.computeIfAbsent(agent, a -> new HashMap<>());
        Map<String, Limit> byLane = byWorker.computeIfAbsent(worker == null ? "" : worker, w -> new HashMap<>());
        String key = lane == null ? "" : lane;
        if (reached) byLane.put(key, new Limit(reason, now + TTL_MS));
        else byLane.remove(key);
        if (byLane.isEmpty()) byWorker.remove(worker == null ? "" : worker);
        if (byWorker.isEmpty()) limits.remove(agent);
    }

    /**
     * The limit holding back {@code agent}'s requests in {@code lane}, or null: only when every live worker of the agent
     * ({@code live}: those that took, renewed or reported lately; a worker that reported counts as live) has one for
     * that lane (its own first, then every lane's); the most binding reason of theirs.
     */
    Limit of(String agent, String lane, long now, java.util.Collection<String> live) {
        Map<String, Map<String, Limit>> byWorker = limits.get(agent);
        if (byWorker == null) return null;
        for (var it = byWorker.values().iterator(); it.hasNext(); ) {
            Map<String, Limit> byLane = it.next();
            byLane.values().removeIf(l -> l.until <= now);
            if (byLane.isEmpty()) it.remove();
        }
        if (byWorker.isEmpty()) {
            limits.remove(agent);
            return null;
        }
        java.util.Set<String> workers = new java.util.HashSet<>(live);
        workers.addAll(byWorker.keySet());
        Limit worst = null;
        for (String w : workers) {
            Map<String, Limit> byLane = byWorker.get(w);
            Limit l = byLane == null ? null : byLane.getOrDefault(lane, byLane.get(""));
            if (l == null) return null;   // this worker still takes requests: nobody waits behind a limit
            if (worst == null || REASONS.indexOf(l.reason) < REASONS.indexOf(worst.reason)) worst = l;
        }
        return worst;
    }
}
