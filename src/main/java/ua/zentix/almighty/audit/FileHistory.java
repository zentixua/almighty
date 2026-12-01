package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SPIKE (vision plan Q8): one history for every file the GM writes. A write inside a journal change is recorded in
 * that change as {@code {root, path, before, after}} (SHA-256 of the texts; texts kept content-addressed in
 * {@code changes/files/<sha>.txt}), so {@code undo {change}} restores the file, conflict-aware: only while the file
 * still holds what the change wrote (compare-and-swap on the hash). Each root/path prefix may name a reloader (the
 * live state the file feeds: the policy, rules), run after a restore.
 */
public final class FileHistory {
    private FileHistory() {}

    /** SPIKE: everything of this spike off (baseline runs): the flag file /tmp/almighty-spike-off. */
    static final boolean OFF = java.nio.file.Files.exists(java.nio.file.Path.of("/tmp/almighty-spike-off"));

    /** Roots by name ({@code config} = config/almighty, {@code world} = &lt;world&gt;/almighty), set at server start. */
    private static final Map<String, Path> ROOTS = new LinkedHashMap<>();
    /** Reloaders by "root:path prefix", run after a restore touched a file under it. */
    private static final Map<String, Runnable> RELOADERS = new LinkedHashMap<>();

    public static synchronized void root(String name, Path dir) {
        ROOTS.put(name, dir);
    }

    public static synchronized void reloader(String rootAndPrefix, Runnable reload) {
        RELOADERS.put(rootAndPrefix, reload);
    }

    public static String sha(String text) {
        if (text == null) return null;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String read(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Record that {@code path} under {@code root} went from {@code before} to {@code after} (null: absent) in the
     * current change, if one records on this thread. Returns whether it was recorded.
     */
    public static boolean recorded(String root, String path, String before, String after) {
        Journal.Change c = Journal.current();
        if (OFF || c == null || java.util.Objects.equals(before, after)) return false;
        c.file(root, path, store(c.journal(), before), store(c.journal(), after));
        return true;
    }

    private static String store(Journal j, String text) {
        if (text == null) return null;
        String sha = sha(text);
        Path blob = j.dir().resolve("files").resolve(sha + ".txt");
        try {
            if (!Files.exists(blob)) {
                Files.createDirectories(blob.getParent());
                Files.writeString(blob, text, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return sha;
    }

    /**
     * Restore a change's file records, newest first: a file goes back only while it holds what the change wrote; the
     * rest are {@code conflicts}. Then the reloaders of what was restored run. Returns {@code files} for the result.
     */
    public static JsonObject restore(Journal j, JsonArray records) {
        JsonArray restored = new JsonArray(), conflicts = new JsonArray();
        java.util.Set<Runnable> reload = new java.util.LinkedHashSet<>();
        for (int i = records.size() - 1; i >= 0; i--) {
            JsonObject r = records.get(i).getAsJsonObject();
            String root = r.get("root").getAsString(), path = r.get("path").getAsString();
            String before = r.has("before") ? r.get("before").getAsString() : null;
            String after = r.has("after") ? r.get("after").getAsString() : null;
            Path dir = ROOTS.get(root);
            if (dir == null) {
                conflicts.add(root + ":" + path + " (root unknown here)");
                continue;
            }
            Path f = dir.resolve(path);
            String now = sha(read(f));
            if (!java.util.Objects.equals(now, after)) {
                conflicts.add(root + ":" + path + " (changed since)");
                continue;
            }
            try {
                if (before == null) {
                    Files.deleteIfExists(f);
                } else {
                    String text = Files.readString(j.dir().resolve("files").resolve(before + ".txt"), StandardCharsets.UTF_8);
                    Path tmp = f.resolveSibling(f.getFileName() + ".undo.tmp");
                    Files.createDirectories(f.getParent());
                    Files.writeString(tmp, text, StandardCharsets.UTF_8);
                    Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                }
                restored.add(root + ":" + path);
                for (var e : RELOADERS.entrySet()) {
                    if ((root + ":" + path).startsWith(e.getKey())) reload.add(e.getValue());
                }
            } catch (IOException e) {
                conflicts.add(root + ":" + path + " (" + e.getMessage() + ")");
            }
        }
        reload.forEach(Runnable::run);
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        if (!conflicts.isEmpty()) out.add("conflicts", conflicts);
        return out;
    }
}
