package ua.zentix.almighty.rules;

import java.util.ArrayDeque;

/**
 * One rule's wakes over a sliding hour (E5.4): a wake is a model turn the owner pays for, so each rule gets the owner's
 * {@code wakes_per_hour} (or fewer, its own) and turns off past it, as a rule past its tick budget does. Server thread.
 */
final class WakeBudget {
    static final long HOUR_MS = 3_600_000L;
    private final ArrayDeque<Long> times = new ArrayDeque<>();

    /** Counts a wake at {@code now} if fewer than {@code perHour} fell in the last hour; false (not counted) otherwise. */
    boolean take(long now, int perHour) {
        drop(now);
        if (times.size() >= perHour) return false;
        times.addLast(now);
        return true;
    }

    /** Wakes in the hour before {@code now}. */
    int used(long now) {
        drop(now);
        return times.size();
    }

    private void drop(long now) {
        while (!times.isEmpty() && now - times.peekFirst() >= HOUR_MS) times.removeFirst();
    }
}
