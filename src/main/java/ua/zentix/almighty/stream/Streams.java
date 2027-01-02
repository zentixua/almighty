package ua.zentix.almighty.stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Caller;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The world's streams: one durable, append-only log of everything that happened, each event on a named
 * stream ({@code player/<p>}, {@code chat}, {@code game/<type>}, {@code server}, {@code system}, {@code out/<n>},
 * {@code file/<path>}, {@code mind/<m>}, {@code to/<p>}, {@code seen/<p>}). One global {@code seq} numbers every event;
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
    static final Set<String> STAMPED = Set.of("seq", "time", "stream", "source");

    /** Who caused an event: kind player, agent, mind, rule, server or out, and its name. */
    public record Source(String kind, String name) {
        public static final Source SERVER = new Source("server", "server");

        public Source {
            if (!Set.of("player", "agent", "mind", "rule", "server", "out").contains(kind)) {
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
        public static Source of(Caller caller) {
            // As what the rule says itself: it never hears it.
            if (caller.standing()) return rule(caller.rule());
            if (caller.mind() != null) return new Source("mind", caller.mind());
            if (caller.agent() == null) return SERVER;
            return new Source("agent", caller.agent().name());
        }

        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("kind", kind);
            o.addProperty("name", name);
            return o;
        }
    }

    /**
     * What a reader may see of an event, a copy of its own that it may change: the event, less of it, or null (not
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
            return new Retention(GmConfig.STREAMS_MAX_EVENTS.get(), GmConfig.STREAMS_DAYS.get() * 86_400_000L);
        }
    }

    private final ReentrantLock lock = new ReentrantLock();
    private final Condition added = lock.newCondition();
    /** Every kept event by its seq. Seq has gaps (the retention, a line lost on disk): never index arithmetic. */
    private final TreeMap<Long, Event> all = new TreeMap<>();
    /** Each stream's kept events by seq, by the stream's lowercase name; never an empty one. */
    private final Map<String, TreeMap<Long, Event>> byStream = new HashMap<>();
    /** The same streams, the one with the most events last (of equals, the one with the oldest event). */
    private final TreeSet<TreeMap<Long, Event>> bySize = new TreeSet<>(
            Comparator.<TreeMap<Long, Event>>comparingInt(TreeMap::size).thenComparing(TreeMap::firstKey, Comparator.reverseOrder()));
    /** The events of all {@code seen/<p>}: one noisy stream in what is dropped first, though each player reads apart. */
    private final TreeMap<Long, Event> seen = new TreeMap<>();
    private final StreamFiles files;
    /** Told every appended event after the append (rules: {@code Rules#appended}); must not wait on the server thread. */
    private final List<Consumer<JsonObject>> listeners = new CopyOnWriteArrayList<>();
    private final Supplier<Retention> retention;
    private final LongSupplier clock;
    /** The newest event's seq; 0 before the first. Written under the lock, read without it by {@link #caughtUp}. */
    private volatile long last;

    /** {@code dir} null: memory only (GameTest, unit tests). */
    public Streams(Path dir, Supplier<Retention> retention, LongSupplier clock) {
        this.retention = retention;
        this.clock = clock;
        this.files = dir == null ? null : new StreamFiles(dir, this::between);
        if (files != null) {
            StreamFiles.Loaded loaded = files.load();
            loaded.events().forEach(this::keep);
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
     * A person's stream: by name, or by id where the name can be none (without accounts the game takes a name with {@code *}).
     */
    public static String person(String kind, String name, java.util.UUID id) {
        String stream = kind + "/" + name;
        return validName(stream) ? stream : kind + "/" + id;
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
            Event kept = Event.of(e);
            keep(kept);
            last = seq;
            prune();
            if (files != null) files.write(kept);
            added.signalAll();
            appended = e;
        } finally {
            lock.unlock();
        }
        for (Consumer<JsonObject> l : listeners) l.accept(appended);
        return appended.get("seq").getAsLong();
    }

    /**
     * Tell {@code l} of every event appended from now on, on the appending thread after the append (the event as kept:
     * a listener copies what it changes). It may run on any thread, a bridge thread included: it never waits on the
     * server thread. It may append ({@code mind/News} routes the server's own changes to a mind as a note; that append tells every
     * listener again, so a listener ignores what it appended itself).
     */
    public void listen(Consumer<JsonObject> l) {
        listeners.add(l);
    }

    /** Tell {@code l} of the kept events on {@code pattern}, oldest first, then of each one appended to it, as {@link #listen}. */
    public void follow(String pattern, Consumer<JsonObject> l) {
        Patterns match = Patterns.of(List.of(pattern));
        between(0, Long.MAX_VALUE).stream().filter(e -> match.test(e.stream())).map(Event::read).forEach(l);
        listen(e -> {
            if (match.test(Event.key(e.get("stream").getAsString()))) l.accept(e);
        });
    }

    /** Stop telling {@code l} (the same instance {@link #listen} was given). */
    public void unlisten(Consumer<JsonObject> l) {
        listeners.remove(l);
    }

    private void keep(Event e) {
        all.put(e.seq(), e);
        TreeMap<Long, Event> s = byStream.computeIfAbsent(e.stream(), k -> new TreeMap<>());
        if (e.stream().startsWith("seen/")) {
            s.put(e.seq(), e);
            s = seen;
        }
        if (!s.isEmpty()) bySize.remove(s);
        s.put(e.seq(), e);
        bySize.add(s);
    }

    private void drop(Event e) {
        all.remove(e.seq());
        TreeMap<Long, Event> own = byStream.get(e.stream()), s = e.stream().startsWith("seen/") ? seen : own;
        bySize.remove(s);
        s.remove(e.seq());
        own.remove(e.seq());
        if (own.isEmpty()) byStream.remove(e.stream());
        if (!s.isEmpty()) bySize.add(s);
    }

    /** Drop events past the owner's age, then past the count: each time the oldest of the stream that has the most. Under the lock. */
    private void prune() {
        Retention r = retention.get();
        long oldest = clock.getAsLong() - r.maxAgeMs();
        while (!all.isEmpty() && all.firstEntry().getValue().time() < oldest) drop(all.firstEntry().getValue());
        while (all.size() > r.maxEvents()) drop(bySize.last().firstEntry().getValue());
    }

    /** The kept events from {@code from} up to, not including, {@code to} (what a segment on disk still has to hold). */
    private List<Event> between(long from, long to) {
        lock.lock();
        try {
            return new ArrayList<>(all.subMap(from, to).values());
        } finally {
            lock.unlock();
        }
    }

    /** The kinds of streams there are, and those of them that are one stream, with no name below them. */
    public static final List<String> KINDS = List.of("player", "chat", "game", "out", "file", "system", "server", "to", "mind", "client", "seen");
    public static final List<String> FLAT = List.of("chat", "system", "server");

    /** Why no event can ever be on {@code pattern} (a name or a {@code *} pattern): its kind does not exist or is named wrongly; null: one may. */
    public static String unknown(String pattern) {
        int slash = pattern.indexOf('/');
        String kind = (slash < 0 ? pattern : pattern.substring(0, slash)).toLowerCase(java.util.Locale.ROOT);
        if (kind.indexOf('*') >= 0) return null;
        if (!KINDS.contains(kind)) return "no stream " + kind + "; the kinds are " + String.join(", ", KINDS);
        if (FLAT.contains(kind) == slash < 0) return null;
        return slash < 0 ? kind + " streams have a name: " + kind + "/<name>, or " + kind + "/* for all of them"
                : kind + " is one stream, with nothing below it: its events differ by their fields, where {\"type\": ...}";
    }

    /** Whether a stream name matches any of {@code patterns} ({@code *} as in {@link #read}). */
    public static boolean matches(List<String> patterns, String stream) {
        return Patterns.of(patterns).test(Event.key(stream));
    }

    /** The newest event's seq (0: none yet). */
    public long last() {
        return last;
    }

    /** When the newest event was appended (0: none); the time the server was last up, read before this run appends. */
    public long lastTime() {
        lock.lock();
        try {
            return all.isEmpty() ? 0 : all.lastEntry().getValue().time();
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
     * It examines every kept event after the cursor, which makes {@code dropped} exact, and parses those on the streams
     * asked for: over 50,000 events some 7 ms, and 4 µs for each one parsed; next to nothing for a reader that keeps up.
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
            for (Event e : batch.events()) {
                dropped += e.seq() - cursor - 1;
                cursor = e.seq();
                if (!match.test(e.stream())) continue;
                JsonObject seen = reader.view(e.read());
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
    private record Batch(List<Event> events, long upTo, boolean caughtUp) {}

    private static JsonObject page(long next, long dropped, JsonArray events) {
        JsonObject page = new JsonObject();
        page.addProperty("next", next);
        page.addProperty("dropped", dropped);
        page.add("events", events);
        return page;
    }

    /** Under the lock: references to the next kept events after {@code after}, at most {@link #HOLD}. */
    private Batch collect(long after) {
        List<Event> out = new ArrayList<>();
        for (Event e : all.tailMap(after, false).values()) {
            if (out.size() == HOLD) return new Batch(out, out.getLast().seq(), false);
            out.add(e);
        }
        return new Batch(out, last, true);
    }

    /** One stream's kept events after {@code after}, oldest first, without waiting (the server's own reads). Each is parsed: not for a hot path. */
    public List<JsonObject> stream(String name, long after) {
        List<Event> kept;
        lock.lock();
        try {
            TreeMap<Long, Event> s = byStream.get(Event.key(name));
            if (s == null) return List.of();
            kept = new ArrayList<>(s.tailMap(after, false).values());
        } finally {
            lock.unlock();
        }
        return kept.stream().map(Event::read).toList();
    }

    /** One stream's last {@code most} kept events, newest first. */
    public List<JsonObject> latest(String name, int most) {
        List<Event> kept;
        lock.lock();
        try {
            TreeMap<Long, Event> s = byStream.get(Event.key(name));
            if (s == null) return List.of();
            kept = s.descendingMap().values().stream().limit(most).toList();
        } finally {
            lock.unlock();
        }
        return kept.stream().map(Event::read).toList();
    }

    /** One event by its seq if it is still kept, else null. */
    public JsonObject get(long seq) {
        Event e;
        lock.lock();
        try {
            e = all.get(seq);
        } finally {
            lock.unlock();
        }
        return e == null ? null : e.read();
    }

    /** Write out what is queued and stop the writer (server stop). */
    public void stop() {
        if (files != null) files.stop();
    }
}
