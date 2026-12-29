package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.audit.Journal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executor;

/**
 * Change records point at document history (ADR-7, E4.3): one undo covers files too. Every document write the store
 * makes inside a journal change ({@link Journal#current()}: a bridge call with effects, a world task it runs) is listed
 * in {@code changes/<id>.files.json} as {@code {root, path, before, after}} (hashes), and the change is kept though it
 * wrote no block. The texts live once each, by hash, beside the document in its own store ({@link DocumentStore#keep}),
 * so a purge there leaves nothing for the journal of any world to bring back. A write outside any change
 * (the console, an owner's command) opens a change of its own, so it is undoable too. {@code undo {change}} restores
 * the files newest first through the store, each only while it still holds that change's text (else a conflict: a
 * hand edit or a later write stays), and the document's reloader runs. The document's own history
 * ({@code <name>.history/}) never depends on the journal: when the journal drops old changes, their pointers go, the
 * documents' history stays.
 */
public final class DocumentChanges implements DocumentStore.Listener {
    private static final Logger LOG = LoggerFactory.getLogger(DocumentChanges.class);

    private final Journal journal;
    private final Path dir;
    private final Executor serverThread;
    private final java.util.function.BooleanSupplier onServerThread;
    private final Object lock = new Object();

    /** {@code dir}: the journal's folder; {@code serverThread}: where a change of its own is released. */
    public DocumentChanges(Journal journal, Path dir, Executor serverThread, java.util.function.BooleanSupplier onServerThread) {
        this.journal = journal;
        this.dir = dir;
        this.serverThread = serverThread;
        this.onServerThread = onServerThread;
        // A crash between a document write and its change's end leaves a pointer list the rebuilt journal does not
        // know; its id may be handed out again: the list goes now, never attached to a new change.
        try {
            synchronized (lock) {
                prune();
            }
        } catch (IOException e) {
            LOG.warn("Almighty documents: {}", e.toString());
        }
    }

    /** A document a change wrote: its path under the world's directory ({@code world}) or the config root. */
    public record Doc(boolean world, String path) {}

    /**
     * Every document change {@code id} wrote that others may not put back under the usual undo rules (policy, profile,
     * norms, roles, grants, scripts, approvals, the owner's notes, settings, datapacks): who may is the caller's rule
     * per document ({@code ConfigFiles.walksBack}). Empty when every document is one others may restore (the game
     * masters' file tree, rules.json, packs.json).
     */
    public java.util.List<Doc> restricted(long id) throws IOException {
        java.util.List<Doc> out = new java.util.ArrayList<>();
        Path list = dir.resolve(id + ".files.json");
        if (!Files.isRegularFile(list)) return out;
        JsonArray all;
        synchronized (lock) {
            all = read(list);
        }
        Path world = dir.toAbsolutePath().normalize().getParent();
        for (var e : all) {
            JsonObject p = e.getAsJsonObject();
            String path = p.get("path").getAsString();
            boolean worldDoc = Path.of(p.get("root").getAsString()).toAbsolutePath().normalize().equals(world);
            // packs.json (E6.6): an undo pops or pushes packs back, under the usual undo rules.
            // The file tree (FileTree, the server's part and the world's) under the usual undo rules too.
            if (path.startsWith(FileTree.DIR + "/") || path.startsWith(FileTree.META + "/")) continue;
            if (!(worldDoc && (path.equals("rules.json") || path.equals("packs.json")))) out.add(new Doc(worldDoc, path));
        }
        return out;
    }

    /**
     * The tree's files (paths in {@link FileTree}, their metadata's file for a metadata document) change {@code id}
     * wrote: an undo puts each back only for a caller who may change it now ({@link FileTree#mayRevert}).
     */
    public java.util.Set<String> treeFiles(long id) throws IOException {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        Path list = dir.resolve(id + ".files.json");
        if (!Files.isRegularFile(list)) return out;
        JsonArray all;
        synchronized (lock) {
            all = read(list);
        }
        for (var e : all) {
            String path = e.getAsJsonObject().get("path").getAsString();
            if (path.startsWith(FileTree.DIR + "/")) out.add(path.substring(FileTree.DIR.length() + 1));
            else if (path.startsWith(FileTree.META + "/") && path.endsWith(".json")) {
                out.add(path.substring(FileTree.META.length() + 1, path.length() - ".json".length()));
            }
        }
        return out;
    }

    @Override
    public void changed(DocumentStore store, String path, String before, String after) {
        Journal.Change c = Journal.current();
        boolean own = c == null;
        if (own) c = journal.begin("console", "file " + path, null);
        try {
            synchronized (lock) {
                store.keep(path, before);
                store.keep(path, after);
                Path list = dir.resolve(c.id + ".files.json");
                JsonArray all = read(list);
                JsonObject p = new JsonObject();
                p.addProperty("root", store.root().toString());
                p.addProperty("path", path);
                p.addProperty("before", DocumentStore.sha(before));
                p.addProperty("after", DocumentStore.sha(after));
                all.add(p);
                write(list, all.toString());
                prune();
            }
            c.keep();
        } catch (IOException e) {
            LOG.warn("Almighty documents: change {} cannot point at {}: {}", c.id, path, e.toString());
        } finally {
            if (own) {
                Journal.Change mine = c;
                // Released on the server thread, as every change: its file is written there.
                if (onServerThread.getAsBoolean()) mine.release();
                else serverThread.execute(mine::release);
            }
        }
    }

    /** Whether change {@code id} wrote documents. */
    public boolean has(long id) {
        return Files.isRegularFile(dir.resolve(id + ".files.json"));
    }

    /**
     * Restores what change {@code id} wrote, newest first; {@code {restored: [root:path], conflicts: [...]}}, or null
     * when it wrote no document. Runs the documents' reloaders (rules on the server thread: call it there).
     */
    public JsonObject revert(long id) throws IOException {
        Path list = dir.resolve(id + ".files.json");
        if (!Files.isRegularFile(list)) return null;
        JsonArray all;
        synchronized (lock) {
            all = read(list);
        }
        JsonArray restored = new JsonArray(), conflicts = new JsonArray();
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject p = all.get(i).getAsJsonObject();
            String path = p.get("path").getAsString();
            DocumentStore st = DocumentStore.at(Path.of(p.get("root").getAsString()));
            String label = st.root().getFileName() + ":" + path;
            String back = st.kept(path, p.get("before").getAsString());
            if (back == null) {
                conflicts.add(label + " (its earlier text is gone)");
                continue;
            }
            try {
                DocumentStore.Result r = st.write(path, back, p.get("after").getAsString(), null);
                if (r.reload() != null) conflicts.add(label + " (restored, but " + r.reload() + ")");
                else restored.add(label);
            } catch (DocumentStore.Conflict e) {
                conflicts.add(label + " (changed since)");
            } catch (DocumentStore.Invalid e) {
                conflicts.add(label + " (" + e.getMessage() + ")");
            }
        }
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        out.add("conflicts", conflicts);
        return out;
    }

    /** Pointer lists of changes the journal no longer has go (their documents keep their own history). */
    private void prune() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.files.json")) {
            for (Path f : s) {
                String n = f.getFileName().toString();
                try {
                    long id = Long.parseLong(n.substring(0, n.indexOf('.')));
                    if (journal.describe(id) == null) Files.deleteIfExists(f);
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
        ua.zentix.almighty.platform.AtomicFiles.write(f, text);
    }
}
