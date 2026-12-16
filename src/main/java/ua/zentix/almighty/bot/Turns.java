package ua.zentix.almighty.bot;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Bot ticks within a time budget (#654: 100 moving bots held the server thread until vanilla's watchdog stopped it).
 * Each server tick runs the bots in turn from where the previous tick stopped, while the budget lasts and at least one,
 * so the bots' share of a tick is bounded by the budget plus one bot's tick, whatever they do or how many there are.
 * A bot left out this tick goes first next tick (round robin): every bot ticks at least once in as many ticks as there
 * are bots, and as often as a player when the budget holds them all. A skipped tick is what a player on a slow
 * connection does: the server hears nothing from it that tick.
 *
 * <p>Why our own: vanilla ticks a real player's connection once per tick with no budget, and bots skip that tick
 * ({@link Bots#tick}); neither the game nor the loaders bound fake players' work. The budget is {@link
 * ua.zentix.almighty.work.Budget}, as for jobs. Server thread.
 */
final class Turns {
    /** Where the next tick starts, an index into the list as it is then (the list may shrink or grow between ticks). */
    private int next;
    private int lastRun;

    /**
     * Runs {@code each} on items of {@code items} in turn from where the last call stopped: the first always, the next
     * while {@code left} holds, each item at most once. Returns how many ran.
     */
    <T> int run(List<T> items, BooleanSupplier left, Consumer<T> each) {
        int n = items.size();
        lastRun = 0;
        if (n == 0) return 0;
        int start = Math.floorMod(next, n);
        int run = 0;
        do {
            each.accept(items.get((start + run) % n));
            run++;
        } while (run < n && left.getAsBoolean());
        next = (start + run) % n;
        lastRun = run;
        return run;
    }

    /** How many ran in the last call. */
    int lastRun() {
        return lastRun;
    }
}
