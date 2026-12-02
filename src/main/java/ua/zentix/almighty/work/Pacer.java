package ua.zentix.almighty.work;

/**
 * Paces queued world calls after one that held the server thread longer than a tick (BUG-329). Vanilla's watchdog
 * ({@code max-tick-time}, 60 s) does not time one tick: it measures how far the server is behind its tick schedule, and
 * the schedule catches up by itself only when a tick is shorter than the tick length (vanilla's "Can't keep up" jump
 * comes at most every 15 s of <em>scheduled</em> time, about 300 s of wall time at one-second ticks). So a stream of
 * calls each well inside its own limit (a 1 s script under a 5 s deadline, one per tick because the queue always runs at
 * least one) fell 60 s behind in about a minute and the watchdog stopped the server, reporting a 60 s tick no call ever
 * took. After a call that ran past the tick length, the queue waits as many ticks as the server needs to pay that
 * overrun back: each tick repays the tick length less the server's own work in it (measured, {@link #own}), counted as
 * at least a tenth of a tick so the queue always moves. Heavy calls back to back then keep the server within about one
 * call of its schedule while its own work stays under nine tenths of a tick ({@code PacerTest}; past the tick length the
 * server lags by itself), and calls shorter than a tick are never paced. Counted in ticks, not wall time: a fast-ticking
 * server (sprint) waits no longer than it needs. Only a dedicated server paces (GmServer.paced): elsewhere no watchdog runs.
 *
 * <p>Why our own: neither vanilla nor the loaders pace work queued for the server thread ({@code server.execute} runs
 * every task between ticks); our queue's minimum of one call per tick is what this bounds.
 */
public final class Pacer {
    /** Weight of the newest tick in the server's own work per tick. */
    private static final double ALPHA = 0.1;

    private double ownNanos;
    private boolean waiting;
    private long resumeTick;

    /** The server's own work in one tick ({@code nanos}: its tick, without the GM's tick-end work). */
    public void own(long nanos) {
        ownNanos = ownNanos == 0 ? nanos : ownNanos + ALPHA * (nanos - ownNanos);
    }

    /** Whether a queued call may run in tick {@code tick}. */
    public boolean ready(long tick) {
        if (waiting && tick < resumeTick) return false;
        waiting = false;
        return true;
    }

    /**
     * A call ran from {@code start} to {@code end} ({@link System#nanoTime()}) in tick {@code tick}; {@code tickNanos}:
     * the tick length. Returns the ticks the queue now waits (0: none).
     */
    public long ran(long start, long end, long tickNanos, long tick) {
        // What this tick adds to the schedule's lag: the call and the server's own work in it, past one tick length.
        long over = end - start + (long) ownNanos - tickNanos;
        if (over <= 0) return 0;
        long repay = Math.max(tickNanos / 10, tickNanos - (long) ownNanos);
        long ticks = (over + repay - 1) / repay;
        waiting = true;
        // The ticks after this one: the next call runs in the tick after them.
        resumeTick = tick + 1 + ticks;
        return ticks;
    }
}
