package ua.zentix.almighty.feed;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * The owner's limits as the harness reports them (VISION V2, brief X5): only a dispatcher knows when its owner's
 * caps (max workers, the budget) hold requests back, so it says so with {@code requests.limit {reached, reason, lane?}}
 * and repeats it while it lasts. While a limit holds, the players whose requests wait behind it see their place in
 * line; with no word from the harness, no player ever sees a queue (no queue by design). A word lapses after
 * {@value #TTL_MS} ms unless repeated, so a dispatcher that died never leaves players reading "busy".
 *
 * <p>Plain Java: a few entries keyed by agent and lane. Guarded by {@link Requests}' lock.
 */
final class Limits {
    /** A limit lasts this long unless the harness repeats it. */
    static final long TTL_MS = 60_000;
    /** Why requests wait: all of the owner's workers are busy, or the owner's budget is spent for now. */
    static final Set<String> REASONS = Set.of("workers", "budget");

    record Limit(String reason, long until) {}

    /** agent → lane ("" for every lane) → its limit. */
    private final Map<String, Map<String, Limit>> limits = new HashMap<>();

    /** The harness's word: {@code reached} sets (or renews) the limit, otherwise clears it. */
    void set(String agent, String lane, String reason, boolean reached, long now) {
        Map<String, Limit> byLane = limits.computeIfAbsent(agent, a -> new HashMap<>());
        String key = lane == null ? "" : lane;
        if (reached) byLane.put(key, new Limit(reason, now + TTL_MS));
        else byLane.remove(key);
        if (byLane.isEmpty()) limits.remove(agent);
    }

    /** The limit holding back {@code agent}'s requests in {@code lane}, or null: a lane's own first, then every lane's. */
    Limit of(String agent, String lane, long now) {
        Map<String, Limit> byLane = limits.get(agent);
        if (byLane == null) return null;
        byLane.values().removeIf(l -> l.until <= now);
        Limit own = byLane.get(lane);
        return own != null ? own : byLane.get("");
    }
}
