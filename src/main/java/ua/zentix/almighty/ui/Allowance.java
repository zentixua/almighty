package ua.zentix.almighty.ui;

import java.util.function.LongSupplier;

/** How much of something one client may send: so much a second on average, and a burst. What did not pass is counted for the next that does. */
public final class Allowance {
    private final LongSupplier nanos;
    private final double perSecond, burst;
    private double left;
    private long last;
    private int dropped;

    public Allowance(double perSecond, double burst, LongSupplier nanos) {
        this.perSecond = perSecond;
        this.burst = burst;
        this.left = burst;
        this.nanos = nanos;
        this.last = nanos.getAsLong();
    }

    /** Whether {@code amount} more passes now; else it counts as one dropped. */
    public boolean take(double amount) {
        refill();
        if (left < amount) {
            dropped++;
            return false;
        }
        left -= amount;
        return true;
    }

    /** Whether something of a size not known yet may begin: while anything is left, and it may overdraw; else it counts as one dropped. */
    public boolean begin(double amount) {
        refill();
        if (left <= 0) {
            dropped++;
            return false;
        }
        charge(amount);
        return true;
    }

    /** More of what began. */
    public void charge(double amount) {
        left = Math.max(-burst, left - amount);
    }

    private void refill() {
        long now = nanos.getAsLong();
        left = Math.min(burst, left + (now - last) * perSecond / 1e9);
        last = now;
    }

    /** One that is not taken whatever the rate (too large). */
    public void drop() {
        dropped++;
    }

    /** How many were dropped since this was last asked. */
    public int dropped() {
        int n = dropped;
        dropped = 0;
        return n;
    }
}
