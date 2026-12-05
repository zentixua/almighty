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
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The streams on disk: {@code <world>/almighty/streams/<first seq>.jsonl}, one JSON event per line, a new segment
 * every {@value #SEGMENT} events. Written by its own thread (never the server thread), as the audit is; a segment
 * whose every event the retention dropped is deleted, but never the newest one, so the last {@code seq} is always on
 * disk and numbering continues after a restart ({@code seq} keeps it too, written at stop and at each new segment).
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
    private static final Line END = new Line(0, null, 0);

    private record Line(long seq, String json, long keptFrom) {}

    /** What was on disk: the kept events in seq order and the newest seq seen. */
    record Loaded(List<JsonObject> events, long last) {}

    private final Path dir;
    private final BlockingQueue<Line> pending = new ArrayBlockingQueue<>(65_536);
    private final AtomicLong lost = new AtomicLong();
    private final Thread writer;

    StreamFiles(Path dir) {
        this.dir = dir;
        this.writer = new Thread(this::run, "almighty streams");
        writer.setDaemon(true);
    }

    /** Read every segment (server start, before anything appends). A line that does not parse is skipped, said once. */
    Loaded load() {
        long last = readSeq();
        List<JsonObject> events = new ArrayList<>();
        boolean warned = false;
        for (Path f : segments().values()) {
            try (BufferedReader in = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                for (String line; (line = in.readLine()) != null; ) {
                    if (line.isBlank()) continue;
                    try {
                        JsonObject e = JsonParser.parseString(line).getAsJsonObject();
                        long seq = e.get("seq").getAsLong();
                        if (!events.isEmpty() && seq <= events.getLast().get("seq").getAsLong()) continue;
                        events.add(e);
                        last = Math.max(last, seq);
                    } catch (RuntimeException bad) {
                        if (!warned) LOG.warn("Almighty streams: skipped an unreadable line in {}", f);
                        warned = true;
                    }
                }
            } catch (IOException e) {
                LOG.error("Almighty streams: cannot read {}: {}", f, e.toString());
            }
        }
        // A gap (a lost tail, a skipped line) would break the index arithmetic: keep the run that ends at the newest.
        int from = events.size();
        while (from > 0 && (from == events.size()
                || events.get(from - 1).get("seq").getAsLong() == events.get(from).get("seq").getAsLong() - 1)) from--;
        return new Loaded(new ArrayList<>(events.subList(from, events.size())), last);
    }

    /** Queue one event for the disk; {@code keptFrom}: the oldest seq still kept in memory (older segments may go). */
    void write(JsonObject event, long keptFrom) {
        if (writer.getState() == Thread.State.NEW) {
            synchronized (writer) {
                if (writer.getState() == Thread.State.NEW) writer.start();
            }
        }
        if (!pending.offer(new Line(event.get("seq").getAsLong(), GSON.toJson(event), keptFrom))) {
            if (lost.incrementAndGet() == 1) LOG.error("Almighty streams: the disk writer is behind; events are kept in memory only");
        }
    }

    void stop(long last) {
        if (writer.getState() != Thread.State.NEW) {
            pending.offer(END);
            try {
                writer.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        writeSeq(last);
    }

    private void run() {
        Writer out = null;
        int lines = 0;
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
                    if (out != null) out.flush();
                    continue;
                }
                if (out == null || lines >= SEGMENT) {
                    boolean opening = out == null;
                    if (out != null) out.close();
                    Files.createDirectories(dir);
                    // After a restart the newest segment continues while it has room; else a new one named by its first seq.
                    var newest = segments().lastEntry();
                    long segmentFirst = line.seq();
                    lines = 0;
                    if (opening && newest != null) {
                        int had = count(newest.getValue());
                        if (had < SEGMENT) {
                            segmentFirst = newest.getKey();
                            lines = had;
                        }
                    }
                    out = new java.io.BufferedWriter(new java.io.OutputStreamWriter(
                            new java.io.FileOutputStream(file(segmentFirst).toFile(), true), StandardCharsets.UTF_8));
                    writeSeq(line.seq());
                    prune(line.keptFrom());
                }
                out.write(line.json());
                out.write('\n');
                lines++;
                if (pending.isEmpty()) out.flush();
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
            if (out != null) out.close();
        } catch (IOException e) {
            LOG.warn("Almighty streams: closing {}: {}", dir, e.toString());
        }
    }

    /** Delete segments whose every event is older than {@code keptFrom}; never the newest. */
    private void prune(long keptFrom) {
        Long next = null;
        for (var e : segments().descendingMap().entrySet()) {
            if (next != null && next - 1 < keptFrom) {
                try {
                    Files.deleteIfExists(e.getValue());
                } catch (IOException ex) {
                    LOG.warn("Almighty streams: cannot delete {}: {}", e.getValue(), ex.toString());
                }
            }
            next = e.getKey();
        }
    }

    private static int count(Path f) throws IOException {
        try (var lines = Files.lines(f, StandardCharsets.UTF_8)) {
            return (int) lines.filter(l -> !l.isBlank()).count();
        }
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
