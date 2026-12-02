package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * A list of lever actions beside the journal's change files, {@code changes/<id>.<suffix>.json}: one JSON object per
 * action the change made, read back by its undo as the inverse to apply (rules, E5.2; memory, G7). Recording keeps the
 * change though it wrote no block; a list goes when the journal drops its change.
 *
 * <p>Why our own: the journal records block, entity and player states; no vanilla or loader mechanism records an Almighty
 * lever's state. One class for every such list, so each lever only says what its inverse is.
 */
public final class ChangeLists {
    private static final Logger LOG = LoggerFactory.getLogger(ChangeLists.class);

    private final Journal journal;
    private final Path dir;
    private final String suffix;

    /** {@code dir}: the journal's folder; {@code suffix}: the lever's name in the file ({@code rules}, {@code memory}). */
    public ChangeLists(Journal journal, Path dir, String suffix) {
        this.journal = journal;
        this.dir = dir;
        this.suffix = suffix;
        try {
            prune();
        } catch (IOException e) {
            LOG.warn("Almighty {}: {}", suffix, e.toString());
        }
    }

    /** Appends {@code entry} to the change running on this thread; none running: nothing to undo it by, false. */
    public boolean record(JsonObject entry) {
        Journal.Change c = Journal.current();
        if (c == null) return false;
        try {
            synchronized (this) {
                Path list = file(c.id);
                JsonArray all = read(list);
                all.add(entry);
                write(list, all.toString());
                prune();
            }
            c.keep();
            return true;
        } catch (IOException ex) {
            LOG.warn("Almighty {}: change {} cannot record its action: {}", suffix, c.id, ex.toString());
            return false;
        }
    }

    /** Whether change {@code id} listed anything. */
    public boolean has(long id) {
        return Files.isRegularFile(file(id));
    }

    /** What change {@code id} listed, oldest first (none: empty). */
    public JsonArray read(long id) throws IOException {
        synchronized (this) {
            return read(file(id));
        }
    }

    private Path file(long id) {
        return dir.resolve(id + "." + suffix + ".json");
    }

    /** Lists of changes the journal no longer has go. */
    private void prune() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*." + suffix + ".json")) {
            for (Path f : s) {
                String n = f.getFileName().toString();
                try {
                    if (journal.describe(Long.parseLong(n.substring(0, n.indexOf('.')))) == null) Files.deleteIfExists(f);
                } catch (NumberFormatException ignored) {
                    // Not ours.
                }
            }
        }
    }

    private static JsonArray read(Path f) throws IOException {
        if (!Files.isRegularFile(f)) return new JsonArray();
        try {
            return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray();
        } catch (RuntimeException e) {
            throw new IOException(f.getFileName() + ": " + e.getMessage());
        }
    }

    private static void write(Path f, String text) throws IOException {
        Files.createDirectories(f.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(f.toAbsolutePath().getParent(), f.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
