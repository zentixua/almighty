package ua.zentix.almighty.scope;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.platform.AtomicFiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * {@code <world>/almighty/scopes.json}: the tree, written whole ({@link AtomicFiles}) on its own thread at most every
 * {@value #COALESCE_MS} ms, never on the server thread, as the open requests are.
 */
final class ScopeFile {
    private static final Logger LOG = LoggerFactory.getLogger(ScopeFile.class);
    static final long COALESCE_MS = 1000;

    private final Path file;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Almighty scopes writer");
        t.setDaemon(true);
        return t;
    });

    ScopeFile(Path file) {
        this.file = file;
    }

    /** The saved tree, or null (none yet, or unreadable: logged, and the next write replaces it). */
    JsonObject read() {
        if (!Files.isRegularFile(file)) return null;
        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            LOG.warn("Almighty: could not read {}: {}; starting with an empty scope tree", file, e.toString());
            return null;
        }
    }

    void saveSoon(Supplier<JsonObject> tree) {
        if (!queued.compareAndSet(false, true)) return;
        try {
            writer.schedule(() -> {
                queued.set(false);
                write(tree.get());
            }, COALESCE_MS, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.RejectedExecutionException closing) {
            queued.set(false);   // stopping: close() writes everything
        }
    }

    void close(Supplier<JsonObject> tree) {
        writer.shutdownNow();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        write(tree.get());
    }

    private synchronized void write(JsonObject tree) {
        try {
            AtomicFiles.write(file, tree.toString());
        } catch (IOException e) {
            LOG.warn("Almighty: could not write {}: {}", file, e.toString());
        }
    }
}
