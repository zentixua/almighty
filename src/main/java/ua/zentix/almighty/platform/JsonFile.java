package ua.zentix.almighty.platform;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * One JSON state file of the world ({@code scopes.json}, {@code minds.json}), written whole ({@link AtomicFiles}) on its
 * own thread at most every {@value #COALESCE_MS} ms, never on the server thread. {@code secret}: owner-only file
 * permissions, as the agents' tokens.
 */
public final class JsonFile {
    private static final Logger LOG = LoggerFactory.getLogger(JsonFile.class);
    public static final long COALESCE_MS = 1000;
    /**
     * How a saved object's fields are written and read: by their own names in snake_case, nulls left out, what the file
     * lacks as the class's no-argument constructor leaves it. A field Gson sets is not final (Java 26 warns of it).
     */
    public static final Gson GSON = new GsonBuilder().setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES).create();

    /** A set of names: nothing for none, the name itself for one (all an earlier version can read there), a list for more. */
    public static final class Names extends com.google.gson.TypeAdapter<java.util.Set<String>> {
        @Override
        public void write(com.google.gson.stream.JsonWriter out, java.util.Set<String> names) throws IOException {
            if (names == null || names.isEmpty()) out.nullValue();
            else if (names.size() == 1) out.value(names.iterator().next());
            else {
                out.beginArray();
                for (String n : names) out.value(n);
                out.endArray();
            }
        }

        @Override
        public java.util.Set<String> read(com.google.gson.stream.JsonReader in) throws IOException {
            return java.util.Set.copyOf(JsonFields.strings(JsonParser.parseReader(in)));
        }
    }

    private final Path file;
    private final boolean secret;
    private final String name;
    private final AtomicBoolean queued = new AtomicBoolean();
    private final ScheduledExecutorService writer;

    public JsonFile(Path file, String name, boolean secret) {
        this.file = file;
        this.name = name;
        this.secret = secret;
        this.writer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Almighty " + name + " writer");
            t.setDaemon(true);
            return t;
        });
    }

    /** The saved state, or null (none yet, or unreadable: logged, and the next write replaces it). */
    public JsonObject read() {
        if (!Files.isRegularFile(file)) return null;
        try {
            return JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException | RuntimeException e) {
            LOG.warn("Almighty: could not read {}: {}; starting with empty {}", file, e.toString(), name);
            return null;
        }
    }

    public void saveSoon(Supplier<JsonObject> tree) {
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

    public void close(Supplier<JsonObject> tree) {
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
            if (secret) AtomicFiles.writeSecret(file, tree.toString());
            else AtomicFiles.write(file, tree.toString());
        } catch (IOException e) {
            LOG.warn("Almighty: could not write {}: {}", file, e.toString());
        }
    }
}
