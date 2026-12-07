package ua.zentix.almighty.work;

/**
 * The tick rate as measured: ticks started per second of wall time over a window, from each tick's start. The
 * server's average tick time (mspt) counts only the work inside ticks; time between them (main-thread tasks, chunk IO,
 * other mods' work, autosave, calls drained between ticks) is invisible to it, so on 06.12 status read 16 TPS from
 * mspt 61 while the server ran 7 ticks a second (B3). Vanilla has no such reading on the server ({@code /tick query}
 * shows mspt percentiles only), so it is counted here. Server thread for {@link #started}; readings from any thread.
 */
public final class TickRate {
    /** The longest window read: a minute of ticks at 20 TPS, with room for a sprint. */
    static final int RING = 4096;
    public static final long SHORT_NANOS = 5_000_000_000L;
    public static final long LONG_NANOS = 60_000_000_000L;

    private final long[] starts = new long[RING];
    private int count;
    private int next;
    private long first = Long.MIN_VALUE;

    /** A tick started at {@code nanos} (a monotonic clock). */
    public synchronized void started(long nanos) {
        if (first == Long.MIN_VALUE) first = nanos;
        starts[next] = nanos;
        next = (next + 1) % RING;
        if (count < RING) count++;
    }

    /**
     * Ticks started per second over the last {@code window} nanoseconds up to {@code now} (since the first tick when the
     * server has run less), or NaN before two ticks.
     */
    public synchronized double tps(long window, long now) {
        if (count < 2) return Double.NaN;
        long from = now - window;
        int n = 0;
        long oldest = now;
        for (int i = 1; i <= count; i++) {
            long t = starts[Math.floorMod(next - i, RING)];
            if (t <= from) break;
            n++;
            oldest = t;
        }
        // A full window: the ticks started in it. A server that has run less than the window, or a ring holding fewer
        // ticks than the window spans (a sprint): the intervals between the ticks held, up to now.
        if (now - first >= window && !(n == count && count == RING)) return n * 1e9 / window;
        long span = now - oldest;
        if (n < 2 || span <= 0) return Double.NaN;
        return (n - 1) * 1e9 / span;
    }

    /**
     * What the lag guard reads ({@link LagGuard}, in tick milliseconds): the average tick time, or the measured tick
     * period when the server runs more than 5 % short of its rate over {@code window} (time lost between ticks is lag
     * too). A server a fraction of a tick behind (19.9 TPS, the count's own rounding) reads as its mspt.
     */
    public double guardMspt(double mspt, double rate, long window, long now) {
        double tps = tps(window, now);
        if (Double.isNaN(tps) || tps >= rate * 0.95) return mspt;
        return Math.max(mspt, 1000.0 / Math.max(tps, 1e-3));
    }
}
