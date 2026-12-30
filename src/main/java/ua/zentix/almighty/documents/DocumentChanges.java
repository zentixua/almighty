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
 * so a purge there leaves nothing for the journal of any world to bring back, for as long as a journal keeps a change
 * ({@link DocumentStore#forget}). Of a text the change only added to, the pointer has its length instead ({@code start}):
 * it is the beginning of the text the change left, and nothing is kept; additions one after another are one pointer. A write outside any change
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
    /** The hash of a document that is not there. */
    private static final String NONE = DocumentStore.sha("");
    /** How often what no journal can name any more is dropped (ms): it lists the journal's whole folder, too much for every write. */
    private static final long CLEANUP_MS = 24L * 3600_000;
    /** When that was done last; 0: not since the start. */
    private long cleaned;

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
     * masters' file tree, rules.json, packs.json, programs on clients).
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
            // A program on clients (client/) runs with its own maker's rights, whoever puts it back.
            // The file tree (FileTree, the server's part and the world's) under the usual undo rules too.
            if (path.startsWith(FileTree.DIR + "/") || path.startsWith(FileTree.META + "/")) continue;
            if (!(worldDoc && (path.equals("rules.json") || path.equals("packs.json") || path.startsWith("client/")))) out.add(new Doc(worldDoc, path));
        }
        return out;
    }

    /**
     * What an undo of a change would put back of one file of the tree: the metadata its texts had ({@code readers}) and
     * the metadata that would be the file's again ({@code metas}), as texts; null for one that is not known.
     */
    public record Back(java.util.List<String> readers, java.util.List<String> metas) {}

    /**
     * The tree's files (paths in {@link FileTree}, their metadata's file for a metadata document) change {@code id}
     * wrote: an undo puts each back only for a caller who may change it now and could read then what comes back
     * ({@link FileTree#mayRevert}).
     */
    public java.util.Map<String, Back> treeFiles(long id) throws IOException {
        java.util.Map<String, Back> out = new java.util.LinkedHashMap<>();
        Path list = dir.resolve(id + ".files.json");
        if (!Files.isRegularFile(list)) return out;
        JsonArray all;
        synchronized (lock) {
            all = read(list);
        }
        String made = null;
        for (var e : all) {
            JsonObject p = e.getAsJsonObject();
            String path = p.get("path").getAsString(), file = FileTree.fileOf(path);
            if (file == null) continue;
            Back back = out.computeIfAbsent(file, k -> new Back(new java.util.ArrayList<>(), new java.util.ArrayList<>()));
            boolean text = path.startsWith(FileTree.DIR + "/"), none = p.get("before").getAsString().equals(NONE);
            if (text) made = none ? file : null;
            // Nothing there before: undoing it removes the file, with its metadata, which gives nothing out.
            if (none && (text || file.equals(made))) continue;
            DocumentStore st = DocumentStore.at(Path.of(p.get("root").getAsString()));
            if (!text) back.metas().add(st.kept(path, p.get("before").getAsString()));
            else back.readers().add(p.has("beside") ? st.kept(FileTree.metaDoc(file), p.get("beside").getAsString()) : null);
        }
        return out;
    }

    @Override
    public void changed(DocumentStore store, String path, DocumentStore.Changed change) {
        Journal.Change c = Journal.current();
        boolean own = c == null;
        if (own) c = journal.begin("console", "file " + path, null);
        try {
            synchronized (lock) {
                boolean grew = change.start() >= 0;
                Path list = dir.resolve(c.id + ".files.json");
                JsonArray all = read(list);
                // The next step of the same document in the same change (a rule that keeps a client's data current): an undo goes
                // from the last to the first, so the texts between are not kept, else each second's would stay for days.
                JsonObject last = all.isEmpty() || FileTree.fileOf(path) != null ? null : all.get(all.size() - 1).getAsJsonObject();
                if (last != null && !last.has("start") && last.get("root").getAsString().equals(store.root().toString())
                        && last.get("path").getAsString().equals(path) && last.get("after").getAsString().equals(change.beforeSha())) {
                    last.addProperty("after", change.afterSha());
                    write(list, all.toString());
                    c.keep();
                    return;
                }
                if (!grew) {
                    store.keep(path, change.before(), change.beforeSha());
                    store.keep(path, change.after(), change.afterSha());
                }
                JsonObject p = new JsonObject();
                p.addProperty("root", store.root().toString());
                p.addProperty("path", path);
                p.addProperty("before", change.beforeSha());
                p.addProperty("after", change.afterSha());
                if (grew) p.addProperty("start", change.start());
                String file = FileTree.fileOf(path);
                if (file != null) {
                    // The file's other half as it is now: a text's metadata, a metadata's text.
                    boolean text = path.startsWith(FileTree.DIR + "/");
                    String other = text ? FileTree.metaDoc(file) : FileTree.doc(file), with = store.read(other), sha = DocumentStore.sha(with);
                    if (text) store.keep(other, with, sha);
                    p.addProperty("beside", sha);
                }
                if (grew && !all.isEmpty() && goesOn(all.get(all.size() - 1).getAsJsonObject(), p)) {
                    all.get(all.size() - 1).getAsJsonObject().add("after", p.get("after"));
                } else {
                    all.add(p);
                }
                write(list, all.toString());
                long now = System.currentTimeMillis();
                if (now - cleaned >= CLEANUP_MS) {
                    cleaned = now;
                    java.util.concurrent.CompletableFuture.runAsync(this::cleanUp);
                }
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

    /** Whether {@code next} adds to the very text {@code last} left by adding, beside the same other half: one step with it. */
    private static boolean goesOn(JsonObject last, JsonObject next) {
        if (!last.has("start") || !last.get("after").equals(next.get("before"))) return false;
        for (String k : new String[] {"root", "path", "beside"}) if (!java.util.Objects.equals(last.get(k), next.get(k))) return false;
        return true;
    }

    /** Whether change {@code id} wrote documents. */
    public boolean has(long id) {
        return Files.isRegularFile(dir.resolve(id + ".files.json"));
    }

    /**
     * Restores what change {@code id} wrote, newest first; {@code {restored: [root:path], conflicts: [...]}}, or null when
     * it wrote no document. A file of the tree goes back whole, its text with the metadata it had, or not at all: a text
     * never comes under other readers, nor other readers over a text written since. Runs the
     * documents' reloaders (rules on the server thread: call it there).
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
            String file = FileTree.fileOf(p.get("path").getAsString());
            if (file != null) {
                // A write changes the text, then the metadata: the two halves of one step.
                JsonObject meta = p.get("path").getAsString().startsWith(FileTree.META + "/") ? p : null, text = meta == null ? p : null;
                if (meta != null && i > 0) {
                    JsonObject q = all.get(i - 1).getAsJsonObject();
                    if (q.get("path").getAsString().equals(FileTree.doc(file)) && q.get("root").equals(p.get("root"))) {
                        text = q;
                        i--;
                    }
                }
                revertFile(file, text, meta, restored, conflicts);
                continue;
            }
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

    /**
     * Drops the pointer lists of changes the journal no longer has, then the texts beside the documents that are past the
     * journal's age and that no change of this world names. Those are every world's, and one that is not open cannot be asked: a map not played for longer than the age may still list
     * a change whose text is gone, and its undo says so.
     */
    void cleanUp() {
        long oldest = System.currentTimeMillis() - journal.maxAge();
        java.util.Set<String> named = new java.util.HashSet<>();
        try {
            synchronized (lock) {
                prune();
            }
        } catch (IOException e) {
            LOG.warn("Almighty documents: old changes' lists not cleaned up: {}", e.toString());
        }
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.files.json")) {
            for (Path f : s) {
                JsonArray all;
                synchronized (lock) {
                    all = read(f);
                }
                for (var e : all) for (String k : new String[] {"before", "after", "beside"}) {
                    if (e.getAsJsonObject().has(k)) named.add(e.getAsJsonObject().get(k).getAsString());
                }
            }
        } catch (IOException | java.nio.file.DirectoryIteratorException e) {
            LOG.warn("Almighty documents: old texts not cleaned up: {}", e.toString());
            return;
        }
        DocumentStore.forgetAll(oldest, named);
    }

    /** Puts one file of the tree back to before one step ({@code text}, {@code meta}: its pointers, null for a half it left alone), if both halves still are as the step left them. */
    private static void revertFile(String file, JsonObject text, JsonObject meta, JsonArray restored, JsonArray conflicts) throws IOException {
        JsonObject any = text != null ? text : meta;
        DocumentStore st = DocumentStore.at(Path.of(any.get("root").getAsString()));
        String doc = FileTree.doc(file), metaDoc = FileTree.metaDoc(file), label = st.root().getFileName() + ":";
        java.util.List<String> labels = new java.util.ArrayList<>();
        if (text != null) labels.add(label + doc);
        if (meta != null) labels.add(label + metaDoc);
        String why = null;
        String textThen = null;
        if (text != null && text.has("start")) {
            String now = st.read(doc);
            if (!DocumentStore.sha(now).equals(text.get("after").getAsString())) why = "changed since";
            else textThen = DocumentStore.start(now, text.get("start").getAsLong(), text.get("before").getAsString());
        } else if (text != null) {
            textThen = st.kept(doc, text.get("before").getAsString());
        }
        String metaThen = meta == null ? null : st.kept(metaDoc, meta.get("before").getAsString());
        if (why == null && (text != null && textThen == null || meta != null && metaThen == null)) why = "its earlier text is gone";
        try {
            if (why == null) FileTree.land(st, file, textThen, left(text, meta), metaThen, left(meta, text));
        } catch (DocumentStore.Conflict e) {
            why = "changed since";
        } catch (DocumentStore.Invalid e) {
            why = e.getMessage();
        }
        for (String l : labels) (why == null ? restored : conflicts).add(why == null ? l : l + " (" + why + ")");
    }

    /** The hash a step left one half of a file with: what it wrote there ({@code own}), else what stood beside the half it wrote. */
    private static String left(JsonObject own, JsonObject other) {
        if (own != null) return own.get("after").getAsString();
        return other.has("beside") ? other.get("beside").getAsString() : "";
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
