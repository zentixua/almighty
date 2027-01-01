package ua.zentix.almighty.audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.AtomicFiles;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The journal's folder: {@code <id>.bin}, a change's records ({@link JournalFiles}), appended as it records, and
 * {@code index.jsonl}, one line for each time a change's index entry was written: the last line of a change counts, and
 * {@code {"id": …, "gone": true}} takes it off the list. One thread does every write in the order they were handed over, so
 * nobody waits for the disk, and a change is in the index before its records reach its file, unless the disk refuses the index
 * and takes the records: after a crash whatever file the index does not name holds nothing the world has.
 *
 * <p>Why our own: vanilla's region files and saved data are kept by chunk or rewritten whole, and a database would be one more
 * library in the jar for two kinds of appended files.
 */
final class JournalStore {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final ThreadPoolExecutor WRITER = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
        Thread t = new Thread(r, "Almighty journal");
        t.setDaemon(true);
        return t;
    });

    private final Path dir, index;
    /** Lines written since the index had one for each change. Writer thread. */
    private int lines;
    /** Index lines the disk has not taken yet. Writer thread. */
    private final ByteArrayOutputStream unsaved = new ByteArrayOutputStream();
    /** Changes whose file misses records: what followed would be read by names it does not have. Writer thread. */
    private final Set<Long> broken = new HashSet<>();
    /** The disk refused the index last time: said once, not at every try. Writer thread. */
    private boolean refused;

    JournalStore(Path dir) {
        this.dir = dir;
        this.index = dir.resolve("index.jsonl");
    }

    /** The index as it was left, by id, and the next id to give out. */
    record Opened(TreeMap<Long, JsonObject> index, long next) {}

    /** Reads what the folder holds; files of changes the index does not list go. Waits for the disk. */
    Opened open() {
        return CompletableFuture.supplyAsync(() -> {
            TreeMap<Long, JsonObject> entries = new TreeMap<>();
            long last = 0;
            if (!Files.isDirectory(dir)) return new Opened(entries, 1);
            boolean read = false;
            try {
                entries = inOrder();
                read = true;
            } catch (IOException e) {
                LOG.error("Almighty journal: cannot read {}; earlier changes cannot be undone: {}", index, e.toString());
            }
            if (!entries.isEmpty()) last = entries.lastKey();
            try (var files = Files.newDirectoryStream(dir, "[0-9]*.*")) {
                for (Path f : files) {
                    String name = f.getFileName().toString();
                    long id = Long.parseLong(name.substring(0, name.indexOf('.')));
                    if (entries.containsKey(id)) continue;
                    // Never given out again: a file that stays would become part of the new change.
                    last = Math.max(last, id);
                    if (!read) continue;
                    if (name.endsWith(".bin") && Files.size(f) > 0) LOG.warn("Almighty journal: change {} is not in the index: what its file holds cannot be undone", id);
                    try {
                        Files.deleteIfExists(f);
                    } catch (IOException e) {
                        LOG.warn("Almighty journal: cannot delete {}: {}", f, e.toString());
                    }
                }
                // The index of versions before this one; its changes went with the files above.
                if (read) Files.deleteIfExists(dir.resolve("index.json"));
            } catch (IOException | DirectoryIteratorException | NumberFormatException e) {
                LOG.warn("Almighty journal: cannot clear {}: {}", dir, e.toString());
            }
            return new Opened(entries, last + 1);
        }, WRITER).join();
    }

    /** Reads the index and leaves one line for each change in it. Writer thread. */
    private TreeMap<Long, JsonObject> inOrder() throws IOException {
        lines = 0;
        TreeMap<Long, JsonObject> entries = new TreeMap<>();
        // A crash in the middle leaves the temporary file; the index itself is whole either way.
        AtomicFiles.removeLeftovers(index);
        if (!Files.isRegularFile(index)) return entries;
        String[] written = new String(Files.readAllBytes(index), StandardCharsets.UTF_8).split("\n");
        for (String line : written) {
            JsonObject e = new JsonObject();
            long id;
            try {
                // The names once, not once for each change.
                for (var field : JsonParser.parseString(line).getAsJsonObject().entrySet()) e.add(field.getKey().intern(), field.getValue());
                id = e.get("id").getAsLong();
                if (!e.has("gone")) e.get("time").getAsLong();
            } catch (RuntimeException torn) {
                // The line a crash cut, or no entry at all.
                continue;
            }
            if (e.has("gone")) entries.remove(id);
            else entries.put(id, e);
        }
        if (written.length > entries.size()) try {
            AtomicFiles.write(index, false, out -> {
                for (JsonObject e : entries.values()) out.write(line(e));
            });
        } catch (IOException e) {
            LOG.warn("Almighty journal: the index stays as long as it is for now: {}", e.toString());
            // Its last line may be cut: what comes next begins on a line of its own.
            if (unsaved.size() == 0) unsaved.write('\n');
        }
        return entries;
    }

    private static byte[] line(JsonObject entry) {
        return (GSON.toJson(entry) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Writes a change's index entry as it is now. */
    void index(JsonObject entry) {
        byte[] line = line(entry);
        WRITER.execute(() -> {
            unsaved.writeBytes(line);
            lines++;
            saveIndex();
        });
    }

    /** Appends the lines not on disk yet; what a full disk refuses waits for the next time. Writer thread. */
    private void saveIndex() {
        if (unsaved.size() == 0) return;
        try {
            append(index, unsaved.toByteArray());
            unsaved.reset();
            refused = false;
            // A server that runs for months: about 20 MB.
            if (lines >= 4 * Journal.MAX_CHANGES) inOrder();
        } catch (IOException e) {
            if (!refused) LOG.warn("Almighty journal: cannot save the index yet: {}", e.toString());
            refused = true;
            // A part of a line may be there: the next try begins on a line of its own.
            byte[] again = unsaved.toByteArray();
            unsaved.reset();
            if (again.length > 0 && again[0] != '\n') unsaved.write('\n');
            unsaved.writeBytes(again);
        }
    }

    /** Appends records to change {@code id}'s file, none after some were lost; both {@code records} and {@code failed} run on the writer's thread. */
    void records(long id, java.util.function.Supplier<byte[]> records, Consumer<IOException> failed) {
        WRITER.execute(() -> {
            // The change's own line first, if the disk refused it: a file the index does not name goes at the next start.
            saveIndex();
            if (broken.contains(id)) return;
            try {
                append(file(id), records.get());
            } catch (IOException e) {
                broken.add(id);
                failed.accept(e);
            }
        });
    }

    /** Takes a change off the list, with its files. */
    void drop(long id) {
        JsonObject gone = new JsonObject();
        gone.addProperty("id", id);
        gone.addProperty("gone", true);
        index(gone);
        WRITER.execute(() -> {
            try {
                Files.deleteIfExists(file(id));
                Files.deleteIfExists(dir.resolve(id + Journal.DOCUMENTS));
            } catch (IOException e) {
                LOG.warn("Almighty journal: cannot delete change {}: {}", id, e.toString());
            }
        });
    }

    /**
     * Done, on the writer's thread, once all that was handed over so far is on disk, with what the entries say of records it
     * refused (handed over while they were tried, so behind the first turn).
     */
    CompletableFuture<Void> written() {
        return CompletableFuture.runAsync(() -> {}, WRITER).thenRunAsync(this::saveIndex, WRITER);
    }

    Path file(long id) {
        return dir.resolve(id + ".bin");
    }

    private void append(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(dir);
        Files.write(file, bytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
