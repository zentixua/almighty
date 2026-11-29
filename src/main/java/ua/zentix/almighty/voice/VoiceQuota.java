package ua.zentix.almighty.voice;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Speech minutes: each player over a sliding hour and the whole server over a sliding day. Every issued token
 * reserves up to {@link #MAX_UTTERANCE} seconds at once (the provider also closes that session after them, so a
 * client cannot stream longer than it reserved); the client's {@code voice.used} report then settles the reservation
 * down to what it streamed, at least {@link #MIN_CHARGE} seconds. A client that never reports keeps the whole
 * reservation charged, and a new token for the same player settles the previous one in full. So a modified client can
 * at worst under-report within its reservation; it can never use more than the quotas reserve. Thread-safe.
 */
public final class VoiceQuota {
    /** Longest utterance a token is reserved for (the client's hard cap). */
    public static final int MAX_UTTERANCE = 60;
    /** Seconds a settled token is charged at least (connecting costs the provider too). */
    public static final int MIN_CHARGE = 2;
    /** A token is issued only when at least this much is left. */
    public static final int MIN_START = 5;
    static final long HOUR_MS = 3_600_000;
    static final long DAY_MS = 24 * HOUR_MS;

    private static final class Use {
        final long time;
        final UUID player;
        final int reserved;
        int seconds;
        boolean open;

        Use(long time, UUID player, int reserved) {
            this.time = time;
            this.player = player;
            this.reserved = reserved;
            this.seconds = reserved;
            this.open = true;
        }
    }

    /** The outcome of a reservation: seconds reserved, or the refusal key. */
    public record Reservation(int seconds, String refusal) {
        public boolean granted() {
            return refusal == null;
        }
    }

    private final LongSupplier clock;
    private final List<Use> uses = new ArrayList<>();

    public VoiceQuota(LongSupplier clock) {
        this.clock = clock;
    }

    /** Reserve an utterance for {@code player}, within {@code perHour} seconds an hour and the server's {@code perDay}. */
    public synchronized Reservation reserve(UUID player, int perHour, int perDay) {
        long now = clock.getAsLong();
        prune(now);
        // An earlier token never reported: it stays charged in full.
        for (Use u : uses) if (u.open && u.player.equals(player)) u.open = false;
        int playerLeft = perHour - used(player, now);
        int serverLeft = perDay - used(null, now);
        if (serverLeft < MIN_START) return new Reservation(0, "quota_server");
        if (playerLeft < MIN_START) return new Reservation(0, "quota_player");
        int seconds = Math.min(MAX_UTTERANCE, Math.min(playerLeft, serverLeft));
        uses.add(new Use(now, player, seconds));
        return new Reservation(seconds, null);
    }

    /** The client's report: charge what it streamed (within its open reservation), once. */
    public synchronized void settle(UUID player, double seconds) {
        for (Use u : uses) {
            if (u.open && u.player.equals(player)) {
                double s = Double.isFinite(seconds) ? seconds : u.reserved;
                u.seconds = (int) Math.max(MIN_CHARGE, Math.min(u.reserved, Math.ceil(s)));
                u.open = false;
                return;
            }
        }
    }

    /** The token was never issued (the provider refused): its reservation goes back. */
    public synchronized void refund(UUID player) {
        for (Iterator<Use> it = uses.iterator(); it.hasNext(); ) {
            Use u = it.next();
            if (u.open && u.player.equals(player)) {
                it.remove();
                return;
            }
        }
    }

    /** Seconds this player may still speak now. */
    public synchronized int left(UUID player, int perHour, int perDay) {
        long now = clock.getAsLong();
        prune(now);
        return Math.max(0, Math.min(perHour - used(player, now), perDay - used(null, now)));
    }

    /** Seconds the whole server used in the last day. */
    public synchronized int usedToday() {
        long now = clock.getAsLong();
        prune(now);
        return used(null, now);
    }

    /** Seconds over the last hour (a player) or day (null: the server). */
    private int used(UUID player, long now) {
        int sum = 0;
        for (Use u : uses) {
            if (player == null) sum += u.seconds;
            else if (u.player.equals(player) && now - u.time < HOUR_MS) sum += u.seconds;
        }
        return sum;
    }

    private void prune(long now) {
        uses.removeIf(u -> now - u.time >= DAY_MS);
    }
}
