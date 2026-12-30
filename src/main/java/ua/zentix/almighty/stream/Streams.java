package ua.zentix.almighty.stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * The world's streams (contract C3): one durable, append-only log of everything that happened, each event on a named
 * stream ({@code player/<p>}, {@code chat}, {@code game/<type>}, {@code server}, {@code system}, {@code out/<n>},
 * {@code file/<path>}, {@code mind/<m>}, {@code to/<p>}, {@code clock}). One global {@code seq} numbers every event;
 * it survives restarts ({@link StreamFiles}: JSON-lines segments in {@code <world>/almighty/streams/}, written off the
 * server thread like the audit), so a reader's cursor stays valid across them. Every event carries {@code seq},
 * {@code time}, {@code stream} and {@code source {kind, name}}: the mod stamps the source from the authenticated
 * caller or the game, never from parameters ({@link Source}).
 *
 * <p>Kept in memory for reads: at most {@code streams.max_events} events no older than {@code streams.days} (the
 * owner's retention, {@link Retention}). Past the count the stream with the most events loses its oldest, so one noisy
 * stream never pushes out the others: seq has gaps wherever an event went. Readers long-poll ({@link #read}): a lock
 * and condition rather than {@code synchronized}/{@code wait}, so a parked poll never pins a carrier thread if the
 * bridge moves to virtual threads (JEP 491). In GameTest the log lives in memory only.
 */
public final class Streams {
    private static final Logger LOG = LogUtils.getLogger();

    /** The owner's default for {@code streams.max_events} (the setting replaces it at start). */
    public static final int MAX_EVENTS = 50_000;
    /** The owner's default for {@code streams.days}. */
    public static final int DAYS = 7;
    /** Fields the mod stamps on every event: never taken from the caller's fields. */
    static final java.util.Set<String> STAMPED = java.util.Set.of("seq", "time", "stream", "source");

    /** Who caused an event: kind player, agent, mind, rule, server or out, and its name. */
    public record Source(String kind, String name) {
        public static final Source SERVER = new Source("server", "server");

        public Source {
            if (!java.util.Set.of("player", "agent", "mind", "rule", "server", "out").contains(kind)) {
                throw new IllegalArgumentException("source kind: " + kind);
            }
            if (name == null || name.isEmpty()) throw new IllegalArgumentException("source name");
        }

        public static Source player(String name) {
            return new Source("player", name);
        }

        public static Source rule(String name) {
            return new Source("rule", name);
        }

        /**
         * The authenticated caller: its mind, else its agent; {@code server} for an in-process call (the server's own
         * work, GameTest).
         */
        public static Source of(ua.zentix.almighty.bridge.Caller caller) {
            if (caller.mind() != null) return new Source("mind", caller.mind());
            if (caller.agent() == null) return SERVER;
            return new Source("agent", caller.agent().name());
        }

        JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("kind", kind);
            o.addProperty("name", name);
            return o;
        }
    }

    /**
     * What a reader may see of an event: the event, a redacted copy (never the stored event changed), or null (not
     * readable). Called outside the streams' lock, so a slow view never holds up an append.
     */
    @FunctionalInterface
    public interface Reader {
        JsonObject view(JsonObject event);
    }

    /** Every event as it is (in-process readers, tests). */
    public static final Reader ALL = e -> e;

    /** The owner's retention: events kept by count and by age. */
    public record Retention(int maxEvents, long maxAgeMs) {
        public static Retention live() {
            return new Retention(ua.zentix.almighty.GmConfig.STREAMS_MAX_EVENTS.get(), ua.zentix.almighty.GmConfig.STREAMS_DAYS.get() * 86_400_000L);
        }
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition added = lock.newCondition();
    /** Every kept event by its seq. Seq has gaps (the retention, a line lost on disk): never index arithmetic. */
    private final TreeMap<Long, JsonObject> all = new TreeMap<>();
    /** Each stream's kept events by seq, by the stream's lowercase name; never an empty one. */
    private final Map<String, TreeMap<Long, JsonObject>> byStream = new HashMap<>();
    /** The same streams, the one with the most events last (of equals, the one with the oldest event). */
    private final TreeSet<TreeMap<Long, JsonObject>> bySize = new TreeSet<>(
            Comparator.<TreeMap<Long, JsonObject>>comparingInt(TreeMap::size).thenComparing(TreeMap::firstKey, Comparator.reverseOrder()));
    private final StreamFiles files;
    /** Told every appended event after the append (rules: {@code Rules#appended}); must not wait on the server thread. */
    private final java.util.List<java.util.function.Consumer<JsonObject>> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final java.util.function.Supplier<Retention> retention;
    private final LongSupplier clock;
    /** The newest event's seq; 0 before the first. Written under the lock, read without it by {@link #caughtUp}. */
    private volatile long last;

    /** {@code dir} null: memory only (GameTest, unit tests). */
    public Streams(Path dir, java.util.function.Supplier<Retention> retention, LongSupplier clock) {
        this.retention = retention;
        this.clock = clock;
        this.files = dir == null ? null : new StreamFiles(dir, this::between);
        if (files != null) {
            StreamFiles.Loaded loaded = files.load();
            for (JsonObject e : loaded.events()) keep(e);
            last = Math.max(loaded.last(), all.isEmpty() ? 0 : all.lastKey());
            prune();
            if (last > 0) LOG.info("Almighty: streams continue at seq {} ({} events kept)", last + 1, all.size());
        }
    }

    /** Memory only, the live retention (GameTest). */
    public Streams() {
        this(null, Retention::live, System::currentTimeMillis);
    }

    /** A stream name: a lowercase kind, then {@code /} and a name, or the kind alone; no whitespace. */
    public static boolean validName(String stream) {
        if (stream == null || stream.isEmpty() || stream.length() > 256) return false;
        int slash = stream.indexOf('/');
        String kind = slash < 0 ? stream : stream.substring(0, slash);
        if (kind.isEmpty() || !kind.chars().allMatch(c -> c >= 'a' && c <= 'z')) return false;
        if (slash >= 0 && slash == stream.length() - 1) return false;
        for (int i = 0; i < stream.length(); i++) {
            char c = stream.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '*') return false;
        }
        return true;
    }

    /**
     * Append an event to {@code stream}: {@code fields} go beside the stamped {@code seq}, {@code time}, {@code stream}
     * and {@code source} (fields of those names are dropped). Returns its seq. Any thread.
     */
    public long append(String stream, Source source, JsonObject fields) {
        if (!validName(stream)) throw new IllegalArgumentException("stream name: " + stream);
        JsonObject appended;
        lock.lock();
        try {
            JsonObject e = new JsonObject();
            long seq = last + 1;
            e.addProperty("seq", seq);
            e.addProperty("time", clock.getAsLong());
            e.addProperty("stream", stream);
            e.add("source", source.json());
            for (Map.Entry<String, JsonElement> f : fields.entrySet()) if (!STAMPED.contains(f.getKey())) e.add(f.getKey(), f.getValue());
            keep(e);
            last = seq;
            prune();
            if (files != null) files.write(e);
            added.signalAll();
            appended = e;
        } finally {
            lock.unlock();
        }
        for (java.util.function.Consumer<JsonObject> l : listeners) l.accept(appended);
        return appended.get("seq").getAsLong();
    }

    /**
     * Tell {@code l} of every event appended from now on, on the appending thread after the append (the event as kept:
     * a listener copies what it changes). It may run on any thread, a bridge thread included: it never waits on the
     * server thread. It may append ({@code mind/News} routes the server's own changes to a mind as a note; that append tells every
     * listener again, so a listener ignores what it appended itself).
     */
    public void listen(java.util.function.Consumer<JsonObject> l) {
        listeners.add(l);
    }

    /** Stop telling {@code l} (the same instance {@link #listen} was given). */
    public void unlisten(java.util.function.Consumer<JsonObject> l) {
        listeners.remove(l);
    }

    private void keep(JsonObject e) {
        long seq = e.get("seq").getAsLong();
        all.put(seq, e);
        TreeMap<Long, JsonObject> s = byStream.computeIfAbsent(key(e.get("stream").getAsString()), k -> new TreeMap<>());
        if (!s.isEmpty()) bySize.remove(s);
        s.put(seq, e);
        bySize.add(s);
    }

    private void drop(JsonObject e) {
        long seq = e.get("seq").getAsLong();
        all.remove(seq);
        String k = key(e.get("stream").getAsString());
        TreeMap<Long, JsonObject> s = byStream.get(k);
        bySize.remove(s);
        s.remove(seq);
        if (s.isEmpty()) byStream.remove(k);
        else bySize.add(s);
    }

    /** Drop events past the owner's age, then past the count: each time the oldest of the stream that has the most. Under the lock. */
    private void prune() {
        Retention r = retention.get();
        long oldest = clock.getAsLong() - r.maxAgeMs();
        while (!all.isEmpty() && all.firstEntry().getValue().get("time").getAsLong() < oldest) drop(all.firstEntry().getValue());
        while (all.size() > r.maxEvents()) drop(bySize.last().firstEntry().getValue());
    }

    /** The kept events from {@code from} up to, not including, {@code to} (what a segment on disk still has to hold). */
    private List<JsonObject> between(long from, long to) {
        lock.lock();
        try {
            return new ArrayList<>(all.subMap(from, to).values());
        } finally {
            lock.unlock();
        }
    }

    private static String key(String stream) {
        return stream.toLowerCase(Locale.ROOT);
    }

    /** Whether a stream name matches any of {@code patterns} ({@code *} as in {@link #read}). */
    public static boolean matches(List<String> patterns, String stream) {
        return Patterns.of(patterns).test(key(stream));
    }

    /** The newest event's seq (0: none yet). */
    public long last() {
        return last;
    }

    /** When the newest event was appended (0: none); the time the server was last up, read before this run appends. */
    public long lastTime() {
        lock.lock();
        try {
            return all.isEmpty() ? 0 : all.lastEntry().getValue().get("time").getAsLong();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Whether a reader whose cursor is {@code after} has every event (it would wait now): the bridge's call rate does
     * not count such a poll. A missing, stale or older cursor returns at once and is counted like any call.
     */
    public boolean caughtUp(long after) {
        return after == last;
    }

    /** Every stream, every event (in-process readers and tests): {@link #read(List, long, int, long, Reader)}. */
    public JsonObject read(long after, int limit, long waitMillis) throws InterruptedException {
        return read(List.of("*"), after, limit, waitMillis, ALL);
    }

    /**
     * Events after {@code after} on streams matching {@code patterns} ({@code *} matches any run of characters:
     * {@code game/*}, {@code player/*}, {@code *}), as {@code reader} may see them, at most {@code limit}; when none
     * is there yet, wait up to {@code waitMillis} for one. The page: {@code next} (the cursor for the next read; it
     * covers skipped and unreadable events too), {@code dropped} (the events between the cursor and {@code next},
     * of any stream, that are no longer kept: over a run of pages each is counted once) and {@code events}. A cursor
     * beyond the newest event (another world's) reads from the start.
     *
     * <p>The lock is held only to copy references, at most {@link #HOLD} events at a time; the reader's view (rights,
     * redaction) runs outside it, so an append on the server thread never waits on a reader's work.
     * It examines every kept event after the cursor, which makes {@code dropped} exact: a few ms from the start of 50,000
     * events, next to nothing for a reader that keeps up.
     */
    public JsonObject read(List<String> patterns, long after, int limit, long waitMillis, Reader reader) throws InterruptedException {
        Patterns match = Patterns.of(patterns);
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        long cursor = after > last ? 0 : after;
        long dropped = 0;
        JsonArray events = new JsonArray();
        while (true) {
            Batch batch;
            lock.lock();
            try {
                batch = collect(cursor);
            } finally {
                lock.unlock();
            }
            for (JsonObject e : batch.events()) {
                long seq = e.get("seq").getAsLong();
                dropped += seq - cursor - 1;
                cursor = seq;
                if (!match.test(key(e.get("stream").getAsString()))) continue;
                JsonObject seen = reader.view(e);
                if (seen == null) continue;
                events.add(seen);
                if (events.size() >= limit) return page(cursor, dropped, events);
            }
            dropped += batch.upTo() - cursor;
            cursor = batch.upTo();
            if (!batch.caughtUp()) continue;
            if (!events.isEmpty()) break;
            long left = deadline - System.nanoTime();
            if (left <= 0) break;
            lock.lock();
            try {
                while (last == cursor && left > 0) left = added.awaitNanos(left);
            } finally {
                lock.unlock();
            }
            if (last == cursor) break;
        }
        return page(cursor, dropped, events);
    }

    /** Events examined per hold of the lock by a read. */
    static final int HOLD = 1024;

    /** Kept events after a cursor ({@code upTo}: the seq examined up to; {@code caughtUp}: nothing newer is kept). */
    private record Batch(List<JsonObject> events, long upTo, boolean caughtUp) {}

    private static JsonObject page(long next, long dropped, JsonArray events) {
        JsonObject page = new JsonObject();
        page.addProperty("next", next);
        page.addProperty("dropped", dropped);
        page.add("events", events);
        return page;
    }

    /** Under the lock: references to the next kept events after {@code after}, at most {@link #HOLD}. */
    private Batch collect(long after) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject e : all.tailMap(after, false).values()) {
            if (out.size() == HOLD) return new Batch(out, out.getLast().get("seq").getAsLong(), false);
            out.add(e);
        }
        return new Batch(out, last, true);
    }

    /** One stream's kept events after {@code after}, oldest first, without waiting (the server's own reads). */
    public List<JsonObject> stream(String name, long after) {
        lock.lock();
        try {
            TreeMap<Long, JsonObject> s = byStream.get(key(name));
            return s == null ? List.of() : new ArrayList<>(s.tailMap(after, false).values());
        } finally {
            lock.unlock();
        }
    }

    /** One event by its seq if it is still kept, else null. */
    public JsonObject get(long seq) {
        lock.lock();
        try {
            return all.get(seq);
        } finally {
            lock.unlock();
        }
    }

    /** Write out what is queued and stop the writer (server stop). */
    public void stop() {
        if (files != null) files.stop();
    }
}
