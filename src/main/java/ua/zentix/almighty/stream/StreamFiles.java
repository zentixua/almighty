package ua.zentix.almighty.stream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The streams on disk: {@code <world>/almighty/streams/<first seq>.jsonl}, one JSON event per line, a new segment
 * every {@value #SEGMENT} events. Written by its own thread (never the server thread), as the audit is. At each new
 * segment the older ones follow the retention ({@link #compact}): one that lost events is written again with the kept
 * ones, one with none left is deleted. The newest is never touched, so the last {@code seq} is always on disk and
 * numbering continues after a restart. {@code seq} keeps it too, for when every segment is gone: written only
 * after the lines up to it are flushed (at each new segment and at stop), never past what was written. A torn last
 * line (a crash mid-write) is cut off before the segment is appended to again; a line that does not parse is skipped
 * and the events around it are kept (the index allows gaps in seq).
 *
 * <p>Plain JSON lines rather than a database or a log library: the audit's own format, readable with any tool, and
 * nothing to bundle.
 */
final class StreamFiles {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    /** Events per segment file. */
    static final int SEGMENT = 4096;
    /** Queued after the last line at stop: the writer finishes and exits without being interrupted. */
    private static final Line END = new Line(0, null);

    private record Line(long seq, String json) {}

    /** What was on disk: the kept events in seq order and the newest seq seen. */
    record Loaded(List<JsonObject> events, long last) {}

    /** The events the streams still keep, from a seq up to, not including, another. */
    @FunctionalInterface
    interface Kept {
        List<JsonObject> between(long from, long to);
    }

    private final Path dir;
    private final Kept kept;
    /** How many events each older segment holds on disk, by its first seq. The writer's, after {@link #load}. */
    private final Map<Long, Integer> held = new HashMap<>();
    /** Segments {@link #load} could not read to the end: memory does not know all they hold, so they are never written to. */
    private final Set<Long> unread = new HashSet<>();
    private final BlockingQueue<Line> pending = new ArrayBlockingQueue<>(65_536);
    private final AtomicLong lost = new AtomicLong();
    /** The seq of the newest line flushed to disk (0: none this run); what {@code seq} may say at most. */
    private final AtomicLong flushed = new AtomicLong();
    private final Thread writer;

    StreamFiles(Path dir, Kept kept) {
        this.dir = dir;
        this.kept = kept;
        this.writer = new Thread(this::run, "almighty streams");
        writer.setDaemon(true);
    }

    /** Read every segment (server start, before anything appends). A line that does not parse is skipped, said once. */
    Loaded load() {
        long last = readSeq();
        List<JsonObject> events = new ArrayList<>();
        boolean warned = false;
        for (var segment : segments().entrySet()) {
            Path f = segment.getValue();
            int before = events.size();
            // It holds its first event even if that cannot be read: numbering, which names the next segment, goes on past it.
            last = Math.max(last, segment.getKey());
            // Not Files.newBufferedReader: it throws at a damaged byte, and the rest of the segment would go with it.
            try (BufferedReader in = new BufferedReader(new java.io.InputStreamReader(Files.newInputStream(f), StandardCharsets.UTF_8))) {
                for (String line; (line = in.readLine()) != null; ) {
                    if (line.isBlank()) continue;
                    try {
                        JsonObject e = JsonParser.parseString(line).getAsJsonObject();
                        long seq = e.get("seq").getAsLong();
                        events.add(e);
                        last = Math.max(last, seq);
                    } catch (RuntimeException bad) {
                        if (!warned) LOG.warn("Almighty streams: skipped an unreadable line in {}", f);
                        warned = true;
                    }
                }
                held.put(segment.getKey(), events.size() - before);
            } catch (IOException e) {
                unread.add(segment.getKey());
                LOG.error("Almighty streams: cannot read {}: {}", f, e.toString());
            }
        }
        // In seq order, each seq once (segments are named by their first seq; a restart may continue the newest).
        events.sort(java.util.Comparator.comparingLong(e -> e.get("seq").getAsLong()));
        List<JsonObject> unique = new ArrayList<>();
        for (JsonObject e : events) {
            if (unique.isEmpty() || unique.getLast().get("seq").getAsLong() < e.get("seq").getAsLong()) unique.add(e);
        }
        return new Loaded(unique, last);
    }

    /** Queue one event for the disk. */
    void write(JsonObject event) {
        if (writer.getState() == Thread.State.NEW) {
            synchronized (writer) {
                if (writer.getState() == Thread.State.NEW) writer.start();
            }
        }
        if (!pending.offer(new Line(event.get("seq").getAsLong(), GSON.toJson(event)))) {
            if (lost.incrementAndGet() == 1) LOG.error("Almighty streams: the disk writer is behind; events are kept in memory only");
        }
    }

    /** Write out what is queued, stop the writer, and record the newest seq that reached the disk. */
    void stop() {
        if (writer.getState() == Thread.State.NEW) return;
        try {
            if (pending.offer(END, 5, TimeUnit.SECONDS)) writer.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (flushed.get() > 0) writeSeq(flushed.get());
    }

    private void run() {
        Writer out = null;
        int lines = 0;
        long segment = 0, written = 0;
        boolean warned = false;
        while (true) {
            Line line;
            try {
                line = pending.poll(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                line = pending.poll();
            }
            if (line == END) break;
            try {
                if (line == null) {
                    if (out != null) {
                        out.flush();
                        flushed.set(written);
                    }
                    continue;
                }
                if (out == null || lines >= SEGMENT) {
                    boolean opening = out == null;
                    if (out != null) {
                        out.close();
                        held.put(segment, lines);
                        flushed.set(written);
                        writeSeq(written);
                    }
                    Files.createDirectories(dir);
                    // After a restart the newest segment continues while it has room; else a new one named by its first seq.
                    var newest = segments().lastEntry();
                    segment = line.seq();
                    lines = 0;
                    if (opening && newest != null && !unread.contains(newest.getKey())) {
                        int had = repair(newest.getValue());
                        held.put(newest.getKey(), had);
                        if (had < SEGMENT) {
                            segment = newest.getKey();
                            lines = had;
                        }
                    }
                    out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                            new java.io.FileOutputStream(file(segment).toFile(), true), StandardCharsets.UTF_8));
                    compact();
                }
                out.write(line.json());
                out.write('\n');
                lines++;
                written = line.seq();
                if (pending.isEmpty()) {
                    out.flush();
                    flushed.set(written);
                }
                warned = false;
            } catch (IOException e) {
                if (!warned) LOG.error("Almighty streams: cannot write to {}: {}", dir, e.toString());
                warned = true;
                lost.incrementAndGet();
                try {
                    if (out != null) out.close();
                } catch (IOException ignored) {
                    // Already failing.
                }
                out = null;
            }
        }
        try {
            if (out != null) {
                out.close();
                flushed.set(written);
            }
        } catch (IOException e) {
            LOG.warn("Almighty streams: closing {}: {}", dir, e.toString());
        }
    }

    /**
     * Make every segment but the newest hold what the streams keep and no more, so neither the disk nor the next start
     * grows past the retention when old events outlive newer ones. A stream loses its oldest first, so only the few
     * segments with the noisiest streams' oldest events change each time. One that could not be read is left alone until
     * nothing that old is kept.
     */
    private void compact() {
        Long next = null;
        for (var e : segments().descendingMap().entrySet()) {
            long from = e.getKey();
            if (next != null) {
                boolean known = !unread.contains(from);
                List<JsonObject> left = kept.between(known ? from : 0, next);
                try {
                    if (left.isEmpty()) {
                        Files.deleteIfExists(e.getValue());
                        held.remove(from);
                    } else if (known && held.getOrDefault(from, -1) != left.size()) {
                        replace(e.getValue(), left);
                        held.put(from, left.size());
                    }
                } catch (IOException ex) {
                    LOG.warn("Almighty streams: cannot clean up {}: {}", e.getValue(), ex.toString());
                }
            }
            next = from;
        }
    }

    /** Write a segment again, whole or not at all: forced to disk before it takes the old one's place, so a crash or a power loss leaves one of them. */
    private static void replace(Path f, List<JsonObject> events) throws IOException {
        Path tmp = f.resolveSibling("segment.tmp");
        try (java.io.FileOutputStream file = new java.io.FileOutputStream(tmp.toFile());
             Writer out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(file, StandardCharsets.UTF_8))) {
            for (JsonObject e : events) {
                out.write(GSON.toJson(e));
                out.write('\n');
            }
            out.flush();
            file.getFD().sync();
        }
        Files.move(tmp, f, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Before appending to a segment again: cut a torn last line (bytes after the last newline, a crash mid-write) so
     * the next line starts on its own; returns how many lines the segment holds.
     */
    static int repair(Path f) throws IOException {
        byte[] bytes = Files.readAllBytes(f);
        int end = bytes.length;
        while (end > 0 && bytes[end - 1] != '\n') end--;
        if (end != bytes.length) {
            try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(f, java.nio.file.StandardOpenOption.WRITE)) {
                ch.truncate(end);
            }
            LOG.warn("Almighty streams: cut a torn last line ({} bytes) from {}", bytes.length - end, f);
        }
        int lines = 0;
        for (int i = 0; i < end; i++) if (bytes[i] == '\n') lines++;
        return lines;
    }

    private Path file(long first) {
        return dir.resolve(String.format(java.util.Locale.ROOT, "%016d.jsonl", first));
    }

    /** The segment files by their first seq. */
    private TreeMap<Long, Path> segments() {
        TreeMap<Long, Path> out = new TreeMap<>();
        if (!Files.isDirectory(dir)) return out;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "*.jsonl")) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                try {
                    out.put(Long.parseLong(name.substring(0, name.length() - ".jsonl".length())), f);
                } catch (NumberFormatException ignored) {
                    // Not ours.
                }
            }
        } catch (IOException e) {
            LOG.error("Almighty streams: cannot list {}: {}", dir, e.toString());
        }
        return out;
    }

    private long readSeq() {
        try {
            Path f = dir.resolve("seq");
            return Files.isRegularFile(f) ? Long.parseLong(Files.readString(f, StandardCharsets.UTF_8).strip()) : 0;
        } catch (IOException | NumberFormatException e) {
            return 0;
        }
    }

    private void writeSeq(long seq) {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("seq.tmp");
            Files.writeString(tmp, Long.toString(Math.max(seq, readSeq())), StandardCharsets.UTF_8);
            Files.move(tmp, dir.resolve("seq"), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty streams: cannot write {}: {}", dir.resolve("seq"), e.toString());
        }
    }
}
