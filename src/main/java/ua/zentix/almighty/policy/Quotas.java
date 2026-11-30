package ua.zentix.almighty.policy;

import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-player quotas over a sliding hour (plan 4.3 {@code almighty.quota.<counter>}): how much one player's requests
 * may take. Charged before the work runs; a request over the quota is refused (429) and nothing is charged.
 * Thread-safe.
 */
public final class Quotas {
    static final long HOUR_MS = 3_600_000;

    private record Use(long time, long amount) {}

    private final LongSupplier clockMillis;
    private final Map<String, Deque<Use>> uses = new ConcurrentHashMap<>();

    public Quotas(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** Charge {@code amount} of {@code counter} to {@code player}, at most {@code perHour}; 429 if it would exceed it. */
    public void charge(UUID player, String counter, long amount, long perHour) throws RpcException {
        charge(player.toString(), counter, amount, perHour);
    }

    /**
     * Charge to {@code who}: a player's UUID, or {@code agent:<name>} for the agent's own initiative (its calls
     * without a ticket are charged too, or dropping the ticket would lift the quota).
     */
    public synchronized void charge(String who, String counter, long amount, long perHour) throws RpcException {
        RpcException[] over = new RpcException[1];
        // Atomic per key with prune(): a window pruned while being charged would lose the charge.
        uses.compute(who + "/" + counter, (k, d) -> {
            if (d == null) d = new ArrayDeque<>();
            long now = clockMillis.getAsLong();
            while (!d.isEmpty() && now - d.peekFirst().time >= HOUR_MS) d.pollFirst();
            long used = 0;
            for (Use u : d) used += u.amount;
            if (used + amount > perHour) {
                over[0] = new RpcException(429, "quota", "Over the hourly quota " + counter + " (" + used + " of " + perHour
                        + " used in the last hour)");
            } else {
                d.addLast(new Use(now, amount));
            }
            return d;
        });
        if (over[0] != null) throw over[0];
    }

    /**
     * One counter's share of a call: {@code amount} against {@code limit} over a sliding {@code windowMs}; {@code limit}
     * true for the owner's limits (F9: 429 {@code limit}, "N in 10 minutes is this server's limit") rather than an
     * hourly quota.
     */
    public record Charge(String counter, long amount, long perHour, long windowMs, boolean ownerLimit) {
        public Charge(String counter, long amount, long perHour) {
            this(counter, amount, perHour, HOUR_MS, false);
        }

        String key(String who) {
            return windowMs == HOUR_MS ? who + "/" + counter : who + "/" + counter + "@" + windowMs;
        }
    }

    /**
     * Charge several counters to {@code who} at once (a command that gives items and summons): all or nothing, so a
     * call refused for one counter takes nothing from the others.
     */
    public synchronized void chargeAll(String who, java.util.List<Charge> charges) throws RpcException {
        long now = clockMillis.getAsLong();
        for (Charge c : charges) {
            if (c.amount <= 0) continue;
            Deque<Use> d = uses.get(c.key(who));
            long used = 0;
            // Deques change only inside charge, which holds this lock too.
            if (d != null) for (Use u : d) if (now - u.time < c.windowMs) used += u.amount;
            if (used + c.amount > c.perHour) {
                long minutes = c.windowMs / 60_000;
                RpcException e = new RpcException(429, c.ownerLimit ? "limit" : "quota", c.ownerLimit
                        ? c.perHour + " " + c.counter + " in " + minutes + " minutes is this server's limit (" + used + " used; this call needs "
                        + c.amount + ")"
                        : "Over the hourly quota " + c.counter + " (" + used + " of " + c.perHour + " used in the last hour; this call needs "
                        + c.amount + ")");
                e.detail("counter", new com.google.gson.JsonPrimitive(c.counter));
                e.detail("limit", new com.google.gson.JsonPrimitive(c.perHour));
                e.detail("used", new com.google.gson.JsonPrimitive(used));
                e.detail("needs", new com.google.gson.JsonPrimitive(c.amount));
                e.detail("window_minutes", new com.google.gson.JsonPrimitive(minutes));
                throw e;
            }
        }
        for (Charge c : charges) if (c.amount > 0) add(c.key(who), now, c.amount, c.windowMs);
    }

    private void add(String key, long now, long amount, long windowMs) {
        uses.compute(key, (k, d) -> {
            if (d == null) d = new ArrayDeque<>();
            while (!d.isEmpty() && now - d.peekFirst().time >= windowMs) d.pollFirst();
            d.addLast(new Use(now, amount));
            return d;
        });
    }

    /** Forget windows with nothing in the last hour. */
    public void prune() {
        long now = clockMillis.getAsLong();
        for (String key : uses.keySet()) {
            uses.computeIfPresent(key, (k, d) -> d.isEmpty() || now - d.peekLast().time >= HOUR_MS ? null : d);
        }
    }
}
