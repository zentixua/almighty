package ua.zentix.almighty.policy.rights;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * What each subject used of the table's {@code rate} rows (the {@code how_much} column), and of the limits on asking
 * people ({@link Need#one}): sliding windows per
 * subject, counter and window. State only: whether a call fits is the row's ({@link RightsTable.HowMuch#fits}), and a
 * call is charged all or nothing, before its work runs. Thread-safe.
 */
public final class Usage {
    /** One counter's share of a call: {@code amount} against its row. */
    public record Need(RightsTable.HowMuch row, long amount) {
        /** One more of {@code counter}, of which {@code n} fit a window: a limit that is no row of the table (questions, guesses). */
        public static Need one(String counter, long n, long windowMs) {
            return new Need(new RightsTable.HowMuch("rate", counter, n, windowMs), 1);
        }

        String key(String who) {
            return row.windowMs() == RightsCompiler.HOUR ? who + "/" + row.counter() : who + "/" + row.counter() + "@" + row.windowMs();
        }
    }

    /** The first need its row refuses: how much was used in the window and how much the call needs. */
    public record Over(RightsTable.HowMuch row, long used, long needs) {}

    private record Use(long time, long amount) {}

    /** What was used within one sliding window, with its sum: a call asks for the sum, however many came before it. */
    private static final class Window {
        final long ms;
        final Deque<Use> uses = new ArrayDeque<>();
        long sum;

        Window(long ms) {
            this.ms = ms;
        }

        long used(long now) {
            while (!uses.isEmpty() && now - uses.peekFirst().time >= ms) sum -= uses.pollFirst().amount;
            return sum;
        }

        void add(long now, long amount) {
            uses.addLast(new Use(now, amount));
            sum += amount;
        }
    }

    private final LongSupplier clockMillis;
    private final Map<String, Window> windows = new HashMap<>();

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
        for (Need n : needs) if (n.amount > 0) windows.computeIfAbsent(n.key(who), k -> new Window(n.row.windowMs())).add(now, n.amount);
        return null;
    }

    /** The first need that does not fit now, or null; charges nothing. */
    public synchronized Over over(String who, List<Need> needs) {
        long now = clockMillis.getAsLong();
        for (Need n : needs) {
            if (n.amount <= 0) continue;
            Window w = windows.get(n.key(who));
            long used = w == null ? 0 : w.used(now);
            if (!n.row.fits(used, n.amount)) return new Over(n.row, used, n.amount);
        }
        return null;
    }

    public synchronized void clear() {
        windows.clear();
    }

    /** Forget the windows with nothing left in them. */
    public synchronized void prune() {
        long now = clockMillis.getAsLong();
        windows.values().removeIf(w -> w.used(now) == 0);
    }
}
