package ua.zentix.almighty.bridge;

import java.util.Set;

/**
 * Which of the bridge's pools serves a method (VISION V21, measurements E1): ordinary calls, waits for work (jobs,
 * views, confirmations) and feed long polls each have their own threads and queue, so no number of standing
 * {@code events} polls can hold back a build waiting for its job, and neither can hold back a {@code say}.
 *
 * <p>E1 (30.11.2026) found the first break of the bridge there: with one pool for both, 25 agents each holding one
 * {@code events {wait: 20}} took all 16 long-poll threads and a build's p95 went from 0.05 s to 18 s.
 */
public record Lanes(Set<String> polls, Set<String> waits, java.util.Map<Lane, Size> sizes) {
    public Lanes {
        polls = Set.copyOf(polls);
        waits = Set.copyOf(waits);
        java.util.EnumMap<Lane, Size> all = new java.util.EnumMap<>(Lane.class);
        for (Lane l : Lane.values()) all.put(l, sizes.getOrDefault(l, new Size(l.threads, l.queue)));
        sizes = java.util.Collections.unmodifiableMap(all);
    }

    /** The lanes at their default sizes (each lane's measured figures below). */
    public Lanes(Set<String> polls, Set<String> waits) {
        this(polls, waits, java.util.Map.of());
    }

    /**
     * A pool's threads and queue as the owner set them ({@code [bridge]} in almighty-common.toml, E8.5: no ceiling on
     * players from our side, only owner defaults); the queue stays bounded whatever the size, so a burst past it is a
     * 503 rather than unbounded memory.
     */
    public record Size(int threads, int queue) {
        public Size {
            if (threads < 1 || queue < 1) throw new IllegalArgumentException("a lane needs at least one thread and one queue place");
        }
    }

    /** These lanes with other sizes. */
    public Lanes sized(java.util.Map<Lane, Size> sizes) {
        return new Lanes(polls, waits, sizes);
    }

    public Size size(Lane lane) {
        return sizes.get(lane);
    }

    /**
     * One pool: its threads (created on demand, idle ones end after a minute) and its queue (full → 503 busy). The
     * figures here are the defaults; the owner's config may size each pool otherwise ({@link Size}).
     */
    public enum Lane {
        /**
         * Calls that answer at once or after one world call. E1: never more than 8 busy at 275 calls a second, its
         * queue never past 19 of 64; a call takes milliseconds, so 8 threads serve hundreds of workers.
         */
        CALL(8, 64),
        /**
         * Waits for a job, a player's answer or a web page ({@code build}, {@code map}, {@code job {wait}},
         * {@code pending {wait}}, {@code web.read} …).
         * A worker makes one call at a time, so it holds at most one of these: 64 covers 50 workers waiting at once
         * plus the dispatcher, with room.
         */
        WAIT(64, 64),
        /**
         * Parked polls ({@code events {wait}} on the feed, {@code host.poll {wait}} for the GM host), up to 55 s each.
         * 128 covers 100 workers that each keep a standing poll (the design has one dispatcher poll; this is the margin for harnesses that do not).
         * Platform threads, not virtual (the JDK's own answer to many parked waits): the feed's wait would unmount
         * (it uses a lock and condition), but each poll also passes the gate, which may call a permission plugin's
         * code; on Java 21 a virtual thread blocking inside that code's {@code synchronized} pins one of only as many
         * carriers as there are cores, and a few such polls would stall every lane. 128 parked platform threads
         * cost a little memory and nothing else.
         *
         * <p>Its queue is as large as its threads: an event answers every standing poll at once and each poller sends
         * the next one at once, while the answered polls' threads are still finishing; with a queue of 64, 100 such
         * pollers got a few 503s on each event (X4's E1 rerun: 15 in 60 s).
         */
        POLL(128, 128);

        public final int threads;
        /** Requests that may wait for a thread; past it, 503 at once rather than piling up without bound. */
        public final int queue;

        Lane(int threads, int queue) {
            this.threads = threads;
            this.queue = queue;
        }

        public String id() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public Lane of(String method) {
        return polls.contains(method) ? Lane.POLL : waits.contains(method) ? Lane.WAIT : Lane.CALL;
    }
}
