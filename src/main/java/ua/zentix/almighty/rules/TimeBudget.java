package ua.zentix.almighty.rules;

import ua.zentix.almighty.work.CpuTime;

import java.util.Locale;

/**
 * A rule's time over {@link Rules#WINDOW} ticks against its {@code budget_ms}. What it computes (its thread's CPU time) is
 * its own work: past the budget it is over at once. The rest of the time its fires held the tick is a wait of its own
 * (a lock, a chunk, a reply) or a pause it has no part in (a garbage collection, a machine short of cores), and nothing
 * the JVM offers tells every such wait from a pause. How often it happens does: a pause strikes a fire now and then, a
 * rule that waits does so each time. So that rest is over only when it passes the budget
 * {@value #STALLS} times in a row. Server thread.
 */
final class TimeBudget {
    /** As many as errors in a row turn a rule off. */
    static final int STALLS = Rules.ERRORS_OFF;

    private final double budgetMs;
    private final double limitNanos;
    /** The window's first tick; one window before zero until the first. */
    private long since = -Rules.WINDOW;
    private long held, cpu;
    /** Windows in a row whose fires held the tick past the budget without computing. */
    private int stalls;

    TimeBudget(double budgetMs) {
        this.budgetMs = budgetMs;
        this.limitNanos = budgetMs * 1e6 * Rules.WINDOW;
    }

    /** Where a fire began, on both clocks. */
    record Start(long wall, long cpu) {
        static Start now() {
            return new Start(System.nanoTime(), CpuTime.nanos());
        }

        /** How long the tick has been held since. */
        long held() {
            return System.nanoTime() - wall;
        }
    }

    /** A fire in {@code tick}: starts a new window when the last is over. */
    void window(long tick) {
        if (tick - since < Rules.WINDOW) return;
        // A window that ran within the budget ends the row; one without a fire says nothing.
        if (held > 0) stalls = 0;
        restart(tick);
    }

    private void restart(long tick) {
        since = tick;
        held = cpu = 0;
    }

    void charge(Start start) {
        charge(start.held(), CpuTime.nanos() - start.cpu());
    }

    void charge(long heldNanos, long cpuNanos) {
        held += heldNanos;
        cpu += cpuNanos;
    }

    /** Asked once after each fire, in {@code tick}: why the rule is over its budget, or null while it is within. */
    String over(long tick) {
        // Never more than the wall clock shows: CPU time is coarse on Windows (CpuTime).
        long own = Math.min(cpu, held), rest = held - own;
        if (own > limitNanos) {
            return String.format(Locale.ROOT, "%.1f ms over %d ticks with a budget of %.1f ms per tick (budget_ms)", own / 1e6, Rules.WINDOW, budgetMs);
        }
        if (rest <= limitNanos) return null;
        stalls++;
        restart(tick);
        if (stalls < STALLS) return null;
        return String.format(Locale.ROOT, "it held the server thread without computing %d times in a row, last for %.1f ms within %d ticks"
                + " with a budget of %.1f ms per tick (budget_ms): it waits for something; wait in a script call instead", stalls, rest / 1e6, Rules.WINDOW, budgetMs);
    }
}
