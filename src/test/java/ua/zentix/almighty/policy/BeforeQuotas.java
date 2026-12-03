package ua.zentix.almighty.policy;

import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The quota charge before the rights table decided it (frozen for {@link RightsTableDiffTest}'s oracle,
 * {@link BeforeTable}): per-player quotas over a sliding hour (plan 4.3 {@code almighty.quota.<counter>}): how much one player's requests
 * may take. Charged before the work runs; a request over the quota is refused (429) and nothing is charged.
 * Thread-safe.
 */
final class BeforeQuotas {
    static final long HOUR_MS = 3_600_000;

    private record Use(long time, long amount) {}

    private final LongSupplier clockMillis;
    private final Map<String, Deque<Use>> uses = new ConcurrentHashMap<>();

    BeforeQuotas(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** Charge {@code amount} of {@code counter} to {@code who} over the hour, at most {@code perHour}: {@link #chargeAll} of one. */
    public void charge(String who, String counter, long amount, long perHour) throws RpcException {
        chargeAll(who, java.util.List.of(new Charge(counter, amount, perHour)));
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
