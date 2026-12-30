package ua.zentix.almighty.rules;

import ua.zentix.almighty.work.CpuTime;

import java.util.Locale;

/**
 * A rule's time over {@link Rules#WINDOW} ticks against its {@code budget_ms}. What it computes (its thread's CPU time) is
 * its own work: past the budget it is over at once. The rest of the time its fires held the tick is a wait of its own
 * (a lock, a chunk, a reply) or a pause it has no part in (a garbage collection, a machine short of cores), and nothing
 * the JVM offers tells every such wait from a pause. How often it happens does: a pause strikes a rule now and then, a
 * rule that waits does so again and again. So that rest is over only once it passed the budget {@value #STALLS} times
 * with never {@value #STALLS} windows of runs within the budget between two of them. Fires whose condition did not hold
 * end nothing. What
 * stays open: a script that waits only in some of its own runs, less often than that. Server thread.
 */
final class TimeBudget {
    /** As many as errors in a row turn a rule off. */
    static final int STALLS = Rules.ERRORS_OFF;

    private final double budgetMs;
    private final double limitNanos;
    /** The window's first tick; one window before zero until the first. */
    private long since = -Rules.WINDOW;
    private long held, cpu;
    /** Whether the rule's actions ran in this window. */
    private boolean ran;
    /** Windows that held the tick past the budget without computing, and the windows of runs within the budget since the last. */
    private int stalls, calm;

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
        if (ran && ++calm >= STALLS) stalls = 0;
        restart(tick);
    }

    private void restart(long tick) {
        since = tick;
        held = cpu = 0;
        ran = false;
    }

    /** The time since {@code start} is the rule's; {@code ran}: its actions ran, not only its condition. */
    void charge(Start start, boolean ran) {
        charge(start.held(), CpuTime.nanos() - start.cpu(), ran);
    }

    void charge(long heldNanos, long cpuNanos, boolean ran) {
        this.ran |= ran;
        held += heldNanos;
        cpu += cpuNanos;
    }

    /** Whether the work of this window alone fills its ticks (50 ms each): the server cannot keep its pace, whatever else it does. */
    boolean wholeTicks() {
        return Math.min(cpu, held) >= Rules.WINDOW * 50_000_000L;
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
        calm = 0;
        restart(tick);
        if (stalls < STALLS) return null;
        return String.format(Locale.ROOT, "it held the server thread without computing %d times, last for %.1f ms within %d ticks"
                + " with a budget of %.1f ms per tick (budget_ms): it waits for something (wait in a script call instead), or the machine is short of CPU", stalls, rest / 1e6, Rules.WINDOW, budgetMs);
    }
}
