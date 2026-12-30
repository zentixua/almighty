package ua.zentix.almighty.clients;

import java.util.function.LongSupplier;

/** How many events one client may send: {@link #PER_SECOND} on average, a burst of {@link #BURST}. What did not pass is counted for the next that does. */
final class EventRate {
    static final int PER_SECOND = 20;
    static final int BURST = 60;

    private final LongSupplier nanos;
    private double left = BURST;
    private long last;
    private int dropped;

    EventRate(LongSupplier nanos) {
        this.nanos = nanos;
        this.last = nanos.getAsLong();
    }

    /** Whether one more passes now; else it counts as dropped. */
    boolean take() {
        long now = nanos.getAsLong();
        left = Math.min(BURST, left + (now - last) * PER_SECOND / 1e9);
        last = now;
        if (left < 1) {
            dropped++;
            return false;
        }
        left--;
        return true;
    }

    /** One that is not taken whatever the rate (too large). */
    void drop() {
        dropped++;
    }

    /** The events dropped since this was last asked. */
    int dropped() {
        int n = dropped;
        dropped = 0;
        return n;
    }
}
