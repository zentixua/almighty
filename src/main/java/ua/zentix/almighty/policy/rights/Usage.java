package ua.zentix.almighty.policy.rights;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * What each subject used of the table's {@code rate} rows (the {@code how_much} column): sliding windows per
 * subject, counter and window. State only: whether a call fits is the row's ({@link RightsTable.HowMuch#fits}), and a
 * call is charged all or nothing, before its work runs. Thread-safe.
 */
public final class Usage {
    /** One counter's share of a call: {@code amount} against its row. */
    public record Need(RightsTable.HowMuch row, long amount) {
        String key(String who) {
            return row.windowMs() == RightsCompiler.HOUR ? who + "/" + row.counter() : who + "/" + row.counter() + "@" + row.windowMs();
        }
    }

    /** The first need its row refuses: how much was used in the window and how much the call needs. */
    public record Over(RightsTable.HowMuch row, long used, long needs) {}

    private record Use(long time, long amount) {}

    private final LongSupplier clockMillis;
    private final Map<String, Deque<Use>> uses = new ConcurrentHashMap<>();

    public Usage(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /**
     * Charge every need to {@code who} at once (a command that gives items and summons): null when all fit and are
     * charged; else the first that does not, and nothing is charged.
     */
    public synchronized Over charge(String who, List<Need> needs) {
        Over over = over(who, needs);
        if (over != null) return over;
        long now = clockMillis.getAsLong();
        for (Need n : needs) if (n.amount > 0) add(n.key(who), now, n.amount, n.row.windowMs());
        return null;
    }

    /** The first need that does not fit now, or null; charges nothing. */
    public synchronized Over over(String who, List<Need> needs) {
        long now = clockMillis.getAsLong();
        for (Need n : needs) {
            if (n.amount <= 0) continue;
            long used = 0;
            Deque<Use> d = uses.get(n.key(who));
            // Deques change only inside charge, which holds this lock too.
            if (d != null) for (Use u : d) if (now - u.time < n.row.windowMs()) used += u.amount;
            if (!n.row.fits(used, n.amount)) return new Over(n.row, used, n.amount);
        }
        return null;
    }

    private void add(String key, long now, long amount, long windowMs) {
        uses.compute(key, (k, d) -> {
            if (d == null) d = new ArrayDeque<>();
            while (!d.isEmpty() && now - d.peekFirst().time >= windowMs) d.pollFirst();
            d.addLast(new Use(now, amount));
            return d;
        });
    }

    public synchronized void clear() {
        uses.clear();
    }

    /** Forget windows with nothing in the last hour. */
    public void prune() {
        long now = clockMillis.getAsLong();
        for (String key : uses.keySet()) {
            uses.computeIfPresent(key, (k, d) -> d.isEmpty() || now - d.peekLast().time >= RightsCompiler.HOUR ? null : d);
        }
    }
}
