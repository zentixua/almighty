package ua.zentix.almighty.stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** C3 streams: the store, its patterns, retention, restart and the per-reader view the events ACL is built on. */
class StreamsTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    private Streams memory(int maxEvents, long maxAgeMs) {
        return new Streams(null, () -> new Streams.Retention(maxEvents, maxAgeMs), now::get);
    }

    private static JsonObject typed(String type) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        return o;
    }

    private static List<String> streams(JsonObject page) {
        List<String> out = new java.util.ArrayList<>();
        for (var e : page.getAsJsonArray("events")) out.add(e.getAsJsonObject().get("stream").getAsString());
        return out;
    }

    /** One global seq across every stream; the mod stamps seq, time, stream and source, and a caller cannot forge them. */
    @Test
    void oneSeqAndStampedFields() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        JsonObject forged = typed("chat");
        forged.addProperty("seq", 99);
        forged.addProperty("stream", "server");
        forged.addProperty("time", 5);
        assertEquals(1, s.append("chat", Streams.Source.player("Alex"), forged));
        assertEquals(2, s.append("player/Alex", Streams.Source.player("Alex"), typed("gm")));
        assertEquals(3, s.append("server", Streams.Source.SERVER, typed("lag")));
        JsonObject e = s.get(1);
        assertEquals(1, e.get("seq").getAsLong());
        assertEquals("chat", e.get("stream").getAsString());
        assertEquals(now.get(), e.get("time").getAsLong());
        assertEquals("player", e.getAsJsonObject("source").get("kind").getAsString());
        assertEquals("Alex", e.getAsJsonObject("source").get("name").getAsString());
        assertEquals(3, s.last());
        assertThrows(IllegalArgumentException.class, () -> s.append("bad name", Streams.Source.SERVER, typed("x")));
        assertThrows(IllegalArgumentException.class, () -> s.append("game/*", Streams.Source.SERVER, typed("x")));
        assertThrows(IllegalArgumentException.class, () -> new Streams.Source("god", "x"));
    }

    /** C3 patterns: names and {@code *} globs mixed in one read, case-insensitive; no regular expression from a caller. */
    @Test
    void patterns() throws Exception {
        assertTrue(Streams.matches(List.of("player/*"), "player/Alex"));
        assertTrue(Streams.matches(List.of("PLAYER/alex"), "player/Alex"));
        assertTrue(Streams.matches(List.of("*"), "system"));
        assertTrue(Streams.matches(List.of("chat", "game/*"), "chat"), "a name beside a glob still matches");
        assertTrue(Streams.matches(List.of("chat", "game/*"), "game/death"));
        assertFalse(Streams.matches(List.of("game/*"), "game"));
        assertFalse(Streams.matches(List.of("player/*"), "to/Alex"));
        assertTrue(Streams.matches(List.of("*/alex"), "to/Alex"));
        assertFalse(Streams.matches(List.of("chat"), "chatter"));
        assertTrue(Patterns.glob("a*b*c", "axxbyyc"));
        assertFalse(Patterns.glob("a*b*c", "axxbyy"));
        assertFalse(Patterns.glob("[a]", "a"), "brackets are literal");
        Streams s = memory(100, Long.MAX_VALUE);
        s.append("chat", Streams.Source.player("Alex"), typed("chat"));
        s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        s.append("game/death", Streams.Source.player("Alex"), typed("death"));
        s.append("system", Streams.Source.SERVER, typed("job"));
        s.append("player/Bob", Streams.Source.player("Bob"), typed("gm"));
        assertEquals(List.of("chat", "player/Alex", "game/death", "player/Bob"),
                streams(s.read(List.of("player/*", "chat", "game/*"), 0, 100, 0, Streams.ALL)));
        assertEquals(List.of("player/Alex", "player/Bob"), streams(s.read(List.of("player/bob", "player/alex"), 0, 100, 0, Streams.ALL)),
                "several names, in seq order");
        assertEquals(5, s.read(List.of("*"), 0, 100, 0, Streams.ALL).getAsJsonArray("events").size());
        assertEquals(List.of("player/Bob"), streams(s.read(List.of("player/*"), 2, 100, 0, Streams.ALL)), "after the cursor only");
    }

    /** C3 read: limit pages with next as the cursor; a page never skips an event and next covers what was read. */
    @Test
    void limitAndNext() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        for (int i = 0; i < 10; i++) s.append(i % 2 == 0 ? "chat" : "system", Streams.Source.SERVER, typed("t" + i));
        JsonObject page = s.read(List.of("chat"), 0, 2, 0, Streams.ALL);
        assertEquals(2, page.getAsJsonArray("events").size());
        assertEquals(3, page.get("next").getAsLong(), "next is the last event returned");
        page = s.read(List.of("chat"), 3, 100, 0, Streams.ALL);
        assertEquals(3, page.getAsJsonArray("events").size());
        assertEquals(10, page.get("next").getAsLong(), "a full read covers up to the newest");
        page = s.read(List.of("ch*"), 0, 2, 0, Streams.ALL);
        assertEquals(3, page.get("next").getAsLong(), "the same through the scan");
        assertTrue(s.caughtUp(10));
        assertFalse(s.caughtUp(3));
        assertEquals(5, s.read(List.of("chat"), 999, 100, 0, Streams.ALL).getAsJsonArray("events").size(),
                "a cursor from another world reads from the start");
    }

    /** C3 read: a long-poll waits for the first matching event and returns as soon as one lands. */
    @Test
    void longPollWakesOnAppend() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        CompletableFuture<JsonObject> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return s.read(List.of("player/*"), 0, 10, 10_000, Streams.ALL);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        Thread.sleep(50);
        s.append("system", Streams.Source.SERVER, typed("job"));
        Thread.sleep(50);
        assertFalse(waiting.isDone(), "an event on another stream does not end the wait");
        long start = System.nanoTime();
        s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        JsonObject page = waiting.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(System.nanoTime() - start < 5_000_000_000L);
        assertEquals(List.of("player/Alex"), streams(page));
        long t0 = System.nanoTime();
        JsonObject empty = s.read(List.of("chat"), 2, 10, 100, Streams.ALL);
        assertTrue(empty.getAsJsonArray("events").isEmpty());
        assertTrue(System.nanoTime() - t0 >= 90_000_000L, "an empty read waits its time out");
        assertEquals(2, empty.get("next").getAsLong());
    }

    /** C3 ACL: a reader sees its own view of each event (null: unreadable, or a redacted copy); the cursor still moves. */
    @Test
    void readerViewDecidesWhatIsSeen() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        s.append("player/Bob", Streams.Source.player("Bob"), typed("gm"));
        s.append("mind/scout", Streams.Source.SERVER, typed("note"));
        Streams.Reader onlyAlex = e -> {
            if (e.get("stream").getAsString().equals("player/Bob")) return null;
            JsonObject copy = e.deepCopy();
            copy.addProperty("redacted", true);
            return copy;
        };
        JsonObject page = s.read(List.of("player/*", "mind/*"), 0, 100, 0, onlyAlex);
        assertEquals(List.of("player/Alex", "mind/scout"), streams(page));
        assertTrue(page.getAsJsonArray("events").get(0).getAsJsonObject().get("redacted").getAsBoolean());
        assertFalse(s.get(1).has("redacted"), "a view never changes the stored event");
        assertEquals(3, page.get("next").getAsLong());
        JsonObject none = s.read(List.of("player/Bob"), 0, 100, 0, onlyAlex);
        assertTrue(none.getAsJsonArray("events").isEmpty());
        assertEquals(3, none.get("next").getAsLong(), "unreadable events are passed, not re-read");
    }

    /** [streams] max_events: past it the stream with the most events loses its oldest, whatever the streams are named. */
    @Test
    void aNoisyStreamPushesOutOnlyItself() throws Exception {
        Streams s = memory(Streams.MAX_EVENTS, Long.MAX_VALUE);
        long line = s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        for (int i = 0; i < 100_000; i++) {
            s.append("game/bot_done", Streams.Source.SERVER, typed("bot_done"));
            if (i % 1000 == 0) s.append("chat", Streams.Source.player("Alex"), typed("chat"));
        }
        assertEquals("gm", s.get(line).get("type").getAsString(), "the first line outlives 100,000 events of another stream");
        assertEquals(100, s.stream("chat", 0).size());
        List<JsonObject> noisy = s.stream("game/bot_done", 0);
        assertEquals(Streams.MAX_EVENTS - 101, noisy.size(), "the limit holds for all of them together");
        assertEquals(s.last(), noisy.getLast().get("seq").getAsLong(), "the noisy stream keeps its newest");

        // Two noisy ones share what is left; the one that has the most goes first, not the one that spoke last.
        Streams two = memory(10, Long.MAX_VALUE);
        two.append("chat", Streams.Source.SERVER, typed("c"));
        for (int i = 0; i < 9; i++) two.append("game/a", Streams.Source.SERVER, typed("a"));
        for (int i = 0; i < 20; i++) two.append("game/b", Streams.Source.SERVER, typed("b"));
        assertEquals(1, two.stream("chat", 0).size());
        assertEquals(9, two.stream("game/a", 0).size() + two.stream("game/b", 0).size());
        assertTrue(two.stream("game/a", 0).size() >= 4, "a: " + two.stream("game/a", 0).size());
    }

    /** The events tool, "dropped counts events removed before you read them": with gaps too, each once over a run of pages. */
    @Test
    void droppedCountsEveryGapOnce() throws Exception {
        Streams s = memory(20, Long.MAX_VALUE);
        for (int i = 0; i < 300; i++) s.append(i % 30 == 0 ? "chat" : "game/bot_done", Streams.Source.SERVER, typed("t"));
        for (List<String> patterns : List.of(List.of("*"), List.of("chat"), List.of("ch*"))) {
            long after = 0, dropped = 0;
            for (int pages = 0; after < s.last(); pages++) {
                assertTrue(pages < 100, "the pages end");
                JsonObject page = s.read(patterns, after, 3, 0, Streams.ALL);
                dropped += page.get("dropped").getAsLong();
                after = page.get("next").getAsLong();
            }
            assertEquals(280, dropped, "300 appended, 20 kept: " + patterns);
        }
        assertEquals(0, s.read(List.of("*"), 295, 100, 0, Streams.ALL).get("dropped").getAsLong(), "a reader who kept up missed nothing");
        assertEquals(29, s.read(List.of("chat"), 1, 1, 0, Streams.ALL).get("dropped").getAsLong(), "only up to next");
    }

    /** A name the game takes and a stream does not (without accounts): its person is told by id, and nothing is thrown. */
    @Test
    void aPersonHasAStreamWhateverTheirName() {
        java.util.UUID id = new java.util.UUID(1, 2);
        assertEquals("seen/Ann", Streams.person("seen", "Ann", id));
        assertEquals("seen/" + id, Streams.person("seen", "a*b", id));
    }

    /** The records of many players are one stream in this: however many play, they push out no chat. */
    @Test
    void theRecordsOfAllPlayersCountAsOneStream() {
        java.util.concurrent.atomic.AtomicLong now = new java.util.concurrent.atomic.AtomicLong(1);
        Streams s = new Streams(null, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        for (int i = 0; i < 40; i++) s.append("chat", Streams.Source.SERVER, new JsonObject());
        for (int i = 0; i < 200; i++) s.append("seen/P" + i % 20, Streams.Source.SERVER, new JsonObject());
        assertEquals(40, s.stream("chat", 0).size());
        assertEquals(3, s.stream("seen/p7", 0).size());
    }

    /** Retention on disk: segments hold what is kept, not everything since the oldest kept line; a restart reads the same back. */
    @Test
    void anOldLineDoesNotKeepTheNoiseOnDisk(@TempDir Path dir) throws Exception {
        java.util.function.Supplier<Streams.Retention> keep = () -> new Streams.Retention(1000, Long.MAX_VALUE);
        Streams s = new Streams(dir, keep, now::get);
        long line = s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        int noise = StreamFiles.SEGMENT * 5;
        for (int i = 0; i < noise; i++) s.append("game/bot_done", Streams.Source.SERVER, typed("bot_done"));
        s.stop();
        long lines = 0;
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".jsonl")).toList()) lines += Files.readAllLines(f).size();
        }
        assertTrue(lines <= 1000 + 2 * StreamFiles.SEGMENT, "on disk: " + lines);
        for (int run = 0; run < 2; run++) {
            Streams again = new Streams(dir, keep, now::get);
            assertEquals(noise + 1 + run, again.last());
            assertEquals("gm", again.get(line).get("type").getAsString(), "the old line is still there");
            JsonObject page = again.read(List.of("*"), 0, 2000, 0, Streams.ALL);
            assertEquals(1000, page.getAsJsonArray("events").size());
            assertEquals(again.last() - 1000, page.get("dropped").getAsLong(), "the missed ones are still counted");
            // The first append of a run cleans up too.
            again.append("game/bot_done", Streams.Source.SERVER, typed("bot_done"));
            again.stop();
        }
    }

    /** StreamFiles: a damaged byte costs its own line, not the segment, also once the segment is written again. */
    @Test
    void aDamagedByteCostsOneLine(@TempDir Path dir) throws Exception {
        java.util.function.Supplier<Streams.Retention> keep = () -> new Streams.Retention(100_000, Long.MAX_VALUE);
        Streams s = new Streams(dir, keep, now::get);
        for (int i = 0; i < 3000; i++) s.append("chat", Streams.Source.SERVER, typed("c"));
        s.stop();
        Path segment = dir.resolve("0000000000000001.jsonl");
        byte[] bytes = Files.readAllBytes(segment);
        int line = 0, at = 0;
        while (line < 1499) if (bytes[at++] == '\n') line++;
        bytes[at] = (byte) 0xff;
        Files.write(segment, bytes);
        Streams again = new Streams(dir, keep, now::get);
        assertEquals(2999, again.stream("chat", 0).size());
        assertNull(again.get(1500));
        for (int i = 0; i < StreamFiles.SEGMENT; i++) again.append("chat", Streams.Source.SERVER, typed("c"));
        again.stop();
        Streams third = new Streams(dir, keep, now::get);
        assertEquals(2999 + StreamFiles.SEGMENT, third.stream("chat", 0).size());
        third.stop();
    }

    /** StreamFiles: a segment that cannot be read at a start (here a folder in its place) is not written to or removed. */
    @Test
    void anUnreadableSegmentIsLeftAlone(@TempDir Path dir) throws Exception {
        java.util.function.Supplier<Streams.Retention> keep = () -> new Streams.Retention(100_000, Long.MAX_VALUE);
        Streams s = new Streams(dir, keep, now::get);
        for (int i = 0; i < StreamFiles.SEGMENT + 10; i++) s.append("chat", Streams.Source.SERVER, typed("c"));
        s.stop();
        Path newest = dir.resolve("0000000000004097.jsonl"), aside = dir.resolve("aside");
        Files.move(newest, aside);
        Files.createDirectory(newest);
        Streams again = new Streams(dir, keep, now::get);
        for (int i = 0; i < StreamFiles.SEGMENT + 10; i++) again.append("chat", Streams.Source.SERVER, typed("c"));
        again.stop();
        assertTrue(Files.isDirectory(newest), "left for the next start");
        Files.delete(newest);
        Files.move(aside, newest);
        Streams third = new Streams(dir, keep, now::get);
        assertEquals(2 * (StreamFiles.SEGMENT + 10), third.stream("chat", 0).size(), "nothing was lost");
        third.stop();
    }

    /** As above when {@code seq} stands just before the unreadable segment (a crash): the next event does not take its name. */
    @Test
    void numberingGoesOnPastAnUnreadableNewestSegment(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("seq"), "4096");
        Files.createDirectory(dir.resolve("0000000000004097.jsonl"));
        Streams s = new Streams(dir, () -> new Streams.Retention(100_000, Long.MAX_VALUE), now::get);
        assertEquals(4097 + StreamFiles.SEGMENT, s.append("chat", Streams.Source.SERVER, typed("c")));
        s.stop();
        assertTrue(Files.isRegularFile(dir.resolve("0000000000008193.jsonl")), "written to a segment of its own");
    }

    /** [streams] max_events and days: the oldest go first; a reader behind them learns how many it missed. */
    @Test
    void retentionByCountAndAge() throws Exception {
        Streams s = memory(5, 60_000);
        for (int i = 0; i < 8; i++) s.append("chat", Streams.Source.SERVER, typed("c" + i));
        assertNull(s.get(3), "past the count");
        assertEquals(4, s.get(4).get("seq").getAsLong());
        JsonObject page = s.read(List.of("chat"), 0, 100, 0, Streams.ALL);
        assertEquals(5, page.getAsJsonArray("events").size());
        assertEquals(3, page.get("dropped").getAsLong());
        assertEquals(2, s.stream("chat", 6).size(), "the index is pruned with the log");
        now.addAndGet(61_000);
        s.append("system", Streams.Source.SERVER, typed("late"));
        assertNull(s.get(8), "past the age");
        assertEquals(List.of("system"), streams(s.read(List.of("*"), 0, 100, 0, Streams.ALL)));
        assertTrue(s.stream("chat", 0).isEmpty());
        assertEquals(9, s.last(), "seq never goes back");
    }

    /** C3 durability: a restart reads the log back and numbering continues; segments past retention go, the newest stays. */
    @Test
    void restartKeepsSeqAndEvents(@TempDir Path dir) throws Exception {
        Streams s = new Streams(dir, () -> new Streams.Retention(100_000, Long.MAX_VALUE), now::get);
        s.append("chat", Streams.Source.player("Alex"), typed("chat"));
        s.append("player/Alex", Streams.Source.player("Alex"), typed("gm"));
        s.append("server", Streams.Source.SERVER, typed("stop"));
        s.stop();
        Streams again = new Streams(dir, () -> new Streams.Retention(100_000, Long.MAX_VALUE), now::get);
        assertEquals(3, again.last());
        assertEquals(now.get(), again.lastTime(), "when the server was last up (server start's down_since)");
        assertEquals(List.of("player/Alex"), streams(again.read(List.of("player/*"), 0, 100, 0, Streams.ALL)), "the index is rebuilt");
        assertEquals(4, again.append("server", Streams.Source.SERVER, typed("start")));
        again.stop();

        // Many events across segments, a retention of a few: old segments are deleted, the newest always stays.
        Streams big = new Streams(dir, () -> new Streams.Retention(10, Long.MAX_VALUE), now::get);
        for (int i = 0; i < StreamFiles.SEGMENT * 2 + 5; i++) big.append("chat", Streams.Source.SERVER, typed("c"));
        big.stop();
        Streams after = new Streams(dir, () -> new Streams.Retention(10, Long.MAX_VALUE), now::get);
        long last = 4 + StreamFiles.SEGMENT * 2L + 5;
        assertEquals(last, after.last());
        assertEquals(10, after.read(List.of("*"), 0, 100, 0, Streams.ALL).getAsJsonArray("events").size());
        // Counted after a start's first write: how far ahead of the disk the events were at an earlier clean-up is chance.
        assertEquals(++last, after.append("chat", Streams.Source.SERVER, typed("c")));
        after.stop();
        long segments;
        try (var files = Files.list(dir)) {
            segments = files.filter(f -> f.toString().endsWith(".jsonl")).count();
        }
        assertTrue(segments <= 2, "old segments go: " + segments);

        // Everything but the seq file lost: numbering still continues.
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(f -> f.toString().endsWith(".jsonl")).toList()) Files.delete(f);
        }
        Streams bare = new Streams(dir, () -> new Streams.Retention(10, Long.MAX_VALUE), now::get);
        assertEquals(last + 1, bare.append("chat", Streams.Source.SERVER, typed("c")));
        bare.stop();
    }

    /** A seq file ahead of the log keeps numbering and keeps every event the log holds. */
    @Test
    void seqAheadKeepsHistory(@TempDir Path dir) throws Exception {
        Streams s = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        s.append("chat", Streams.Source.SERVER, typed("c"));
        s.append("chat", Streams.Source.SERVER, typed("c"));
        s.stop();
        Files.writeString(dir.resolve("seq"), "7");
        Streams again = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        assertEquals(7, again.last());
        assertEquals(8, again.append("chat", Streams.Source.SERVER, typed("c")));
        assertEquals(List.of(1L, 2L, 8L), seqs(again.read(List.of("*"), 0, 100, 0, Streams.ALL)), "the history around a gap is kept");
        assertEquals(List.of(8L), seqs(again.read(List.of("chat"), 2, 100, 0, Streams.ALL)), "a cursor inside the gap");
        assertNull(again.get(5));
        assertEquals(8, again.get(8).get("seq").getAsLong());
        again.stop();
        Streams third = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        assertEquals(List.of(1L, 2L, 8L), seqs(third.read(List.of("*"), 0, 100, 0, Streams.ALL)), "and after the next restart");
        third.stop();
    }

    /** A torn last line (a crash mid-write) is cut before the segment is appended to; nothing else is lost. */
    @Test
    void aTornLastLineIsCut(@TempDir Path dir) throws Exception {
        Streams s = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        s.append("chat", Streams.Source.SERVER, typed("one"));
        s.append("chat", Streams.Source.SERVER, typed("two"));
        s.stop();
        Path segment;
        try (var files = Files.list(dir)) {
            segment = files.filter(f -> f.toString().endsWith(".jsonl")).findFirst().orElseThrow();
        }
        Files.writeString(segment, "{\"seq\":3,\"ti", java.nio.file.StandardOpenOption.APPEND);
        Streams again = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        assertEquals(2, again.last(), "the torn line is no event");
        assertEquals(3, again.append("chat", Streams.Source.SERVER, typed("three")));
        again.stop();
        assertFalse(Files.readString(segment).contains("\"ti{"), "the next line starts on its own");
        Streams third = new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), now::get);
        assertEquals(List.of(1L, 2L, 3L), seqs(third.read(List.of("chat"), 0, 100, 0, Streams.ALL)));
        assertEquals("three", third.get(3).get("type").getAsString());
        third.stop();
    }

    /** A reader's view runs outside the lock: an append never waits on a slow reader. */
    @Test
    void appendsNeverWaitOnAReader() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        s.append("chat", Streams.Source.SERVER, typed("c"));
        java.util.concurrent.CountDownLatch inView = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        CompletableFuture<JsonObject> reading = CompletableFuture.supplyAsync(() -> {
            try {
                return s.read(List.of("*"), 0, 100, 0, e -> {
                    inView.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException x) {
                        throw new RuntimeException(x);
                    }
                    return e;
                });
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        });
        assertTrue(inView.await(5, java.util.concurrent.TimeUnit.SECONDS));
        CompletableFuture<Long> append = CompletableFuture.supplyAsync(() -> s.append("chat", Streams.Source.SERVER, typed("d")));
        assertEquals(2, append.get(2, java.util.concurrent.TimeUnit.SECONDS), "the append went through while the view ran");
        release.countDown();
        assertEquals(List.of(1L), seqs(reading.get(5, java.util.concurrent.TimeUnit.SECONDS)).subList(0, 1));
    }

    /** What a reader gets is its own: changing it changes nothing kept, nulls and all. */
    @Test
    void aReadersEventIsItsOwn() throws Exception {
        Streams s = memory(100, Long.MAX_VALUE);
        JsonObject fields = typed("chat");
        fields.add("nothing", com.google.gson.JsonNull.INSTANCE);
        s.append("chat", Streams.Source.SERVER, fields);
        s.read(List.of("chat"), 0, 10, 0, e -> {
            e.remove("type");
            return e;
        });
        assertEquals("chat", s.get(1).get("type").getAsString());
        assertTrue(s.get(1).get("nothing").isJsonNull());
        fields.addProperty("type", "changed");
        assertEquals("chat", s.get(1).get("type").getAsString(), "nor does its writer");
    }

    /** A read past {@link Streams#HOLD} events (several holds of the lock) misses none and keeps order. */
    @Test
    void longReadsSpanSeveralHolds() throws Exception {
        Streams s = memory(10_000, Long.MAX_VALUE);
        for (int i = 0; i < Streams.HOLD * 3 + 7; i++) s.append(i % 3 == 0 ? "chat" : "system", Streams.Source.SERVER, typed("t"));
        int chats = (Streams.HOLD * 3 + 7 + 2) / 3;
        assertEquals(chats, s.read(List.of("ch*"), 0, 10_000, 0, Streams.ALL).getAsJsonArray("events").size());
        List<Long> exact = seqs(s.read(List.of("chat", "system"), 0, 10_000, 0, Streams.ALL));
        assertEquals(Streams.HOLD * 3 + 7, exact.size());
        for (int i = 1; i < exact.size(); i++) assertTrue(exact.get(i) > exact.get(i - 1), "in seq order");
        assertEquals(s.last(), s.read(List.of("nothing"), 0, 10, 0, Streams.ALL).get("next").getAsLong());
    }

    private static List<Long> seqs(JsonObject page) {
        List<Long> out = new java.util.ArrayList<>();
        for (var e : page.getAsJsonArray("events")) out.add(e.getAsJsonObject().get("seq").getAsLong());
        return out;
    }
}
