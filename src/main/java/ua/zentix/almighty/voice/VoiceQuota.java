package ua.zentix.almighty.voice;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Speech minutes: each player over a sliding hour and the whole server over a sliding day. Every token reserves up to
 * the owner's {@code [voice] utterance_seconds} ({@code cap}) when it is asked for (the provider closes that session
 * after them plus a little grace). Once the token was issued, the client's {@code voice.used} report for that utterance (its number {@code n})
 * settles the reservation to what it streamed, but never below {@link #MIN_CHARGE} seconds; a report before the
 * token was issued, for another utterance, or a second one, changes nothing. A token never reported stays charged in
 * full, and so does an issued one still open when the same player asks for the next.
 *
 * <p>The server cannot hear what a client streams: a modified client that under-reports pays {@link #MIN_CHARGE}
 * per token while the provider may run each session up to its reservation. The minimum charge bounds that: at most
 * {@code quota / MIN_CHARGE} tokens an hour (240 at the default 60 minutes), so such a client can use at most about
 * {@code (cap + 5) / MIN_CHARGE} times its quota (about 4 at the default 60 s; the owner who raises the cap raises this
 * bound with it), and the server's daily cap bounds the owner's
 * bill the same way. An honest short message costs {@link #MIN_CHARGE}. Thread-safe.
 *
 * <p>Not {@code policy/rights/Usage}: that one charges a known amount before the work runs, per player and hour; speech is
 * reserved before it is known, settled later by a report, and also capped server-wide per day.
 */
public final class VoiceQuota {
    /** Seconds a token is charged at least, whatever the client reports (see the class comment). */
    public static final int MIN_CHARGE = 15;
    /** A token is issued only when at least this much is left. */
    public static final int MIN_START = 5;
    static final long HOUR_MS = 3_600_000;
    static final long DAY_MS = 24 * HOUR_MS;

    private enum State { MINTING, ISSUED, SETTLED }

    private static final class Use {
        final long time;
        final UUID player;
        final long n;
        final int reserved;
        int seconds;
        State state = State.MINTING;

        Use(long time, UUID player, long n, int reserved) {
            this.time = time;
            this.player = player;
            this.n = n;
            this.reserved = reserved;
            this.seconds = reserved;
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

    /**
     * Reserve utterance {@code n} for {@code player}, at most {@code cap} seconds, within {@code perHour} seconds an hour
     * and the server's {@code perDay}.
     */
    public synchronized Reservation reserve(UUID player, long n, int perHour, int perDay, int cap) {
        long now = clock.getAsLong();
        prune(now);
        // An earlier token issued but never reported: it stays charged in full.
        for (Use u : uses) if (u.state == State.ISSUED && u.player.equals(player)) u.state = State.SETTLED;
        int playerLeft = perHour - used(player, now);
        int serverLeft = perDay - used(null, now);
        if (serverLeft < MIN_START) return new Reservation(0, "quota_server");
        if (playerLeft < MIN_START) return new Reservation(0, "quota_player");
        int seconds = Math.min(cap, Math.min(playerLeft, serverLeft));
        uses.add(new Use(now, player, n, seconds));
        return new Reservation(seconds, null);
    }

    /** The token for utterance {@code n} reached the client: from now on its report counts. */
    public synchronized void issued(UUID player, long n) {
        Use u = find(player, n, State.MINTING);
        if (u != null) u.state = State.ISSUED;
    }

    /**
     * The client's report for utterance {@code n}: charge what it streamed (at least {@link #MIN_CHARGE}), once;
     * false when it counted for nothing (not issued, another utterance, a repeat).
     */
    public synchronized boolean settle(UUID player, long n, double seconds) {
        Use u = find(player, n, State.ISSUED);
        if (u == null) return false;
        double s = Double.isFinite(seconds) ? seconds : u.reserved;
        u.seconds = (int) Math.max(Math.min(MIN_CHARGE, u.reserved), Math.min(u.reserved, Math.ceil(s)));
        u.state = State.SETTLED;
        return true;
    }

    /** The token for utterance {@code n} was never issued (the provider refused): its reservation goes back. */
    public synchronized void refund(UUID player, long n) {
        for (Iterator<Use> it = uses.iterator(); it.hasNext(); ) {
            Use u = it.next();
            if (u.state == State.MINTING && u.player.equals(player) && u.n == n) {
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

    private Use find(UUID player, long n, State state) {
        for (Use u : uses) if (u.state == state && u.player.equals(player) && u.n == n) return u;
        return null;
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
