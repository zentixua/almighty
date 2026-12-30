package ua.zentix.almighty.policy;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * What a permission handler says about players who are offline ({@code T}: all of it for one player, {@link
 * PluginValues}), for the server thread: asked in the background and cached. A handler may load an offline user from its
 * storage before answering (LuckPerms does), which on the server thread would stall the tick (stability audit M10):
 * {@link #get} never waits. An answer older than {@link #FRESH_MS} is still used while a new one is asked. A change of the
 * policy or a role ({@code generation}) makes every answer stale at once ({@link Answer#current}).
 */
public final class OfflineAnswers<T> {
    /** How long an answer counts as current before it is asked again. */
    public static final long FRESH_MS = 30_000;
    /** At most this many players kept; beyond it the cache starts over. */
    static final int MAX = 4096;

    /** The handler's last answer (null before any) and whether it is for the generation asked about. */
    public record Answer<T>(T value, boolean current) {}

    private static final class Entry<T> {
        T last;
        /** When it was last asked for {@link #answered}, whether or not it answered; the generation {@link #last} is for. */
        long at;
        long answered = -1;
        long of = -1;
        /** The generation an ask is running for; -1 for none. */
        long asking = -1;
    }

    private final Map<UUID, Entry<T>> answers = new ConcurrentHashMap<>();
    private final Executor background;
    private final LongSupplier clock;

    public OfflineAnswers(Executor background, LongSupplier clock) {
        this.background = background;
        this.clock = clock;
    }

    /** One daemon thread: lookups are rare (offline requesters and creators of rules) and must never pile up threads. */
    public static <T> OfflineAnswers<T> background() {
        ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "almighty offline permissions");
            t.setDaemon(true);
            return t;
        });
        return new OfflineAnswers<>(pool, System::currentTimeMillis);
    }

    /** An answer known without asking again: read while the player was still online, or just asked on another thread. */
    public void put(UUID player, long generation, T value) {
        Entry<T> e = entry(player);
        synchronized (e) {
            e.last = value;
            e.of = generation;
            e.answered = generation;
            e.at = clock.getAsLong();
        }
    }

    private Entry<T> entry(UUID player) {
        if (answers.size() > MAX) answers.clear();
        return answers.computeIfAbsent(player, k -> new Entry<>());
    }

    /** The answer to use now (see the class comment); asks again in the background when stale. Never waits. */
    public Answer<T> get(UUID player, long generation, Supplier<T> ask) {
        Entry<T> e = entry(player);
        Answer<T> answer;
        boolean start;
        synchronized (e) {
            boolean fresh = e.answered == generation && clock.getAsLong() - e.at < FRESH_MS;
            start = !fresh && e.asking != generation;
            if (start) e.asking = generation;
            answer = new Answer<>(e.last, e.last != null && e.of == generation);
        }
        if (start) {
            try {
                background.execute(() -> {
                    T v = null;
                    try {
                        v = ask.get();
                    } catch (RuntimeException | LinkageError ignored) {
                        // No handler yet, nodes not gathered, no answer in time or a plugin built for another API: keep
                        // what we had.
                    }
                    synchronized (e) {
                        // Only the generation that asked is answered by it; a newer one has its own ask running.
                        if (e.asking != generation) return;
                        e.asking = -1;
                        // A first ask that failed waits before the next; a failed refresh is asked again at once.
                        if (v != null || e.answered != generation) {
                            e.answered = generation;
                            e.at = clock.getAsLong();
                        }
                        if (v == null) return;
                        e.last = v;
                        e.of = generation;
                    }
                });
            } catch (RejectedExecutionException rejected) {
                synchronized (e) {
                    if (e.asking == generation) e.asking = -1;
                }
            }
        }
        return answer;
    }
}
