package ua.zentix.almighty.feed;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/**
 * Messages waiting to be picked up by their agent, for the "{name} is away right now" notice: a message counts as
 * picked up when its agent reads the feed past it ({@code events}) or when a worker takes or renews the player's
 * request ({@code requests.take}, {@code requests.heartbeat}: {@link #taken}), so a harness that works through
 * requests and never reads {@code events} is not reported away. Plain Java for unit tests; the caller keeps it on one
 * thread (the server thread).
 */
final class AwayTimer {
    private record Waiting(long seq, String agent, UUID player, long deadline) {}

    private final List<Waiting> waiting = new ArrayList<>();

    void add(long seq, String agent, UUID player, long deadline) {
        waiting.add(new Waiting(seq, agent, player, deadline));
    }

    /** A worker of {@code agent} took or renewed {@code player}'s request: every message of it so far reached it. */
    void taken(String agent, UUID player) {
        waiting.removeIf(w -> w.player.equals(player) && w.agent.equals(agent));
    }

    boolean has(UUID player) {
        for (Waiting w : waiting) if (w.player.equals(player)) return true;
        return false;
    }

    boolean isEmpty() {
        return waiting.isEmpty();
    }

    /**
     * The players to tell their agent is away now: messages past their deadline that the agent has not read
     * ({@code readUpTo}: the feed position the agent read up to, {@code Long.MIN_VALUE} when unknown), unless the
     * agent works through requests ({@code serving}: its queue is then its owner's limits, told by the status line).
     * Read ones are forgotten too.
     */
    List<UUID> due(long now, ToLongFunction<String> readUpTo, Predicate<String> serving) {
        List<UUID> out = new ArrayList<>();
        for (Iterator<Waiting> it = waiting.iterator(); it.hasNext(); ) {
            Waiting w = it.next();
            if (readUpTo.applyAsLong(w.agent) >= w.seq) {
                it.remove();
            } else if (now >= w.deadline && serving.test(w.agent)) {
                it.remove();
            } else if (now >= w.deadline) {
                it.remove();
                out.add(w.player);
            }
        }
        return out;
    }
}
