package ua.zentix.almighty.documents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Almighty's documents (ADR-7, VISION principle 6: settings keep their history and can be undone): small text files in
 * one root ({@code config/almighty/} or {@code <world>/almighty/}), written one way. A write is validated, compared and
 * swapped (a base hash, when the writer gives one), written atomically, and followed by the document's reloader; the
 * text it replaced is kept beside the document, in {@code <name>.history/} (the document's name without its
 * extension: {@code policy.history/}, {@code norms.history/}, the folders these files always used, so older history
 * stays readable), {@value #KEEP} entries by count. Each entry {@code <stamp>.<ext>} has a {@code <stamp>.sha} beside it
 * (the hash of the text that replaced it), and {@code last.<ext>.sha} holds the hash of the text the store itself put last,
 * so an undo tells a hand edit still pending and refuses it (409) instead of losing it; once the store writes again
 * (or an undo puts an earlier text back), walking back goes on. An undo writes the newest entry's text back, moves the
 * text it replaces to {@code <name>.history/undone/}, and drops the entry.
 *
 * <p>Why our own: no library keeps per-document history for a game server's config (NightConfig reads and writes, it
 * keeps no versions; git would be a dependency and a process). One store per root, one lock per store; small files on
 * the calling thread (bridge or console), never the server thread's tick.
 */
public final class DocumentStore {
    /** History entries kept per document. */
    public static final int KEEP = 50;

    private static final Map<Path, DocumentStore> STORES = new ConcurrentHashMap<>();

    /** Told of every write and undo that changed a document (E4.3: the journal's file pointers), inside the store's lock. */
    public interface Listener {
        void changed(DocumentStore store, String path, String before, String after);
    }

    private static volatile Listener listener;

    /** The server's listener (null: none, as in unit tests). */
    public static void listen(Listener l) {
        listener = l;
    }

    private static final ThreadLocal<Boolean> UNRECORDED = new ThreadLocal<>();

    /** Runs {@code work} with its document writes kept in history but told to no listener (bookkeeping saves). */
    public static void unrecorded(Runnable work) {
        Boolean before = UNRECORDED.get();
        UNRECORDED.set(Boolean.TRUE);
        try {
            work.run();
        } finally {
            if (before == null) UNRECORDED.remove();
            else UNRECORDED.set(before);
        }
    }

    private void told(String path, String before, String after) {
        Listener l = listener;
        if (l == null || UNRECORDED.get() != null) return;
        try {
            l.changed(this, path, before, after);
        } catch (RuntimeException e) {
            // A pointer not recorded never fails the write itself: the document's own history still has it.
            org.slf4j.LoggerFactory.getLogger(DocumentStore.class).warn("Almighty documents: {} not recorded in the journal: {}", path, e.toString());
        }
    }

    /** The store of one root (one per absolute folder, shared by every writer there). */
    public static DocumentStore at(Path root) {
        return STORES.computeIfAbsent(root.toAbsolutePath().normalize(), DocumentStore::new);
    }

    /** How one document is checked and reloaded. {@code validate}: null when the text is good, else why not. */
    private record Kind(Function<String, String> validate, Supplier<String> reload, boolean emptyDeletes) {}

    private final Path root;
    private final Object lock = new Object();
    /** The newest history entry's time (under the lock). */
    private long stamp;
    private final Map<String, Kind> kinds = new ConcurrentHashMap<>();

    private DocumentStore(Path root) {
        this.root = root;
    }

    /**
     * Declares a document: its validator (null: any text), its reloader (null: read live; else run after every write
     * and undo, its answer null or why the live state did not follow), and whether an empty text removes the file.
     */
    public DocumentStore register(String path, Function<String, String> validate, Supplier<String> reload, boolean emptyDeletes) {
        kinds.put(path, new Kind(validate, reload, emptyDeletes));
        return this;
    }

    /** Declares a plain document (any text, read live) unless it is declared already. */
    public DocumentStore declare(String path, boolean emptyDeletes) {
        kinds.putIfAbsent(path, new Kind(null, null, emptyDeletes));
        return this;
    }

    /** Null when {@code text} passes the document's validator (none: any text), else why not (E4.4: checked before writing). */
    public String validate(String path, String text) {
        Kind kind = kinds.get(path);
        return kind == null || kind.validate == null ? null : kind.validate.apply(text);
    }

    /** Whether a document is declared here. */
    public boolean has(String path) {
        return kinds.containsKey(path);
    }

    public Path root() {
        return root;
    }

    public Path file(String path) {
        return root.resolve(path);
    }

    /** {@code policy.toml} → {@code policy.history/}, beside the document. */
    public Path historyDir(String path) {
        Path f = file(path);
        String name = f.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return f.resolveSibling((dot > 0 ? name.substring(0, dot) : name) + ".history");
    }

    private static String ext(String path) {
        int dot = path.lastIndexOf('.');
        return dot > path.lastIndexOf('/') && dot >= 0 ? path.substring(dot + 1) : "txt";
    }

    /** The document's text, empty when it does not exist. */
    public String read(String path) throws IOException {
        Path f = file(path);
        return Files.isRegularFile(f) ? Files.readString(f, StandardCharsets.UTF_8) : "";
    }

    /** Saved earlier texts, oldest first (the {@code .sha} beside each is not one). */
    public List<Path> history(String path) throws IOException {
        Path h = historyDir(path);
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(h)) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(h, "*." + ext(path))) {
            s.forEach(out::add);
        }
        out.sort(null);
        return out;
    }

    /** The outcome of a write or an undo. {@code saved}: the history entry the old text went to (null: none). */
    public record Result(String path, boolean changed, Path saved, String before, String after, String reload, boolean undone) {}

    /** The text does not pass the document's validator: nothing was written. */
    public static final class Invalid extends Exception {
        Invalid(String why) {
            super(why, null, false, false);
        }
    }

    /** The document is not what the writer expected (changed since it was read, or edited by hand since): nothing written. */
    public static final class Conflict extends Exception {
        Conflict(String why) {
            super(why, null, false, false);
        }
    }

    /**
     * Writes a text the live state already holds (the owner of that state saving itself: rules, roles): history,
     * pointer and atomic write as {@link #write}, without the reloader, which is for texts the live state does not
     * hold yet (an undo, a revert, another writer).
     */
    public Result save(String path, String text) throws IOException, Invalid, Conflict {
        return write(path, text, null, null, false);
    }

    /** As {@link #write(String, String, String, String)} without a base or undo. */
    public Result write(String path, String text) throws IOException, Invalid, Conflict {
        return write(path, text, null, null);
    }

    /**
     * Writes {@code text} as the document. {@code base}: the hash ({@link #sha}) of the text the writer read (null: no
     * comparison); another text there now is a {@link Conflict}. {@code undoOf}: the name of the history entry this
     * write restores; when it is the newest entry and holds exactly {@code text}, the write is that entry's undo (see
     * the class comment), else a plain write (a caller naming an older entry never drops it).
     */
    public Result write(String path, String text, String base, String undoOf) throws IOException, Invalid, Conflict {
        return write(path, text, base, undoOf, true);
    }

    private Result write(String path, String text, String base, String undoOf, boolean reload) throws IOException, Invalid, Conflict {
        Kind kind = kinds.get(path);
        if (kind != null && kind.validate != null) {
            String why = kind.validate.apply(text);
            if (why != null) throw new Invalid(why);
        }
        synchronized (lock) {
            String now = read(path);
            String before = sha(now);
            if (base != null && !base.equals(before)) {
                throw new Conflict(path + " changed after it was read: not written; read it again");
            }
            List<Path> h = history(path);
            Path newest = h.isEmpty() ? null : h.get(h.size() - 1);
            if (undoOf != null && newest != null && newest.getFileName().toString().equals(undoOf)
                    && Files.readString(newest, StandardCharsets.UTF_8).equals(text)) {
                return undoLocked(path, kind, newest, now);
            }
            boolean exists = Files.exists(file(path));
            boolean emptyDeletes = kind != null && kind.emptyDeletes;
            if (now.equals(text) && (exists || text.isEmpty())) return new Result(path, false, null, before, before, null, false);
            // A document whose empty text means "none" (norms) keeps "none" as an entry too, so its first write undoes.
            Path saved = exists || emptyDeletes ? save(path, now, sha(text)) : null;
            put(path, text, kind);
            prune(path);
            told(path, now, text);
            return new Result(path, true, saved, before, sha(text), reload ? reload(kind) : null, false);
        }
    }

    /**
     * Puts the newest saved text back. Refused ({@link Conflict}) when the document was edited by hand after the
     * write that replaced that text (its {@code .sha} no longer matches); entries from before the store have no
     * {@code .sha} and are restored as they are.
     */
    public Result undo(String path) throws IOException, Invalid, Conflict {
        synchronized (lock) {
            List<Path> h = history(path);
            if (h.isEmpty()) return null;
            Path newest = h.get(h.size() - 1);
            Kind kind = kinds.get(path);
            String back = Files.readString(newest, StandardCharsets.UTF_8);
            if (kind != null && kind.validate != null) {
                String why = kind.validate.apply(back);
                if (why != null) throw new Invalid(why);
            }
            return undoLocked(path, kind, newest, read(path));
        }
    }

    private Result undoLocked(String path, Kind kind, Path entry, String now) throws IOException, Conflict {
        Path mark = sidecar(entry);
        // The store's own last text if it knows it, else the entry's own mark (written before last.sha existed).
        Path last = last(path);
        Path check = Files.isRegularFile(last) ? last : mark;
        if (Files.isRegularFile(check) && !Files.readString(check, StandardCharsets.UTF_8).strip().equals(sha(now))) {
            throw new Conflict(path + " was edited by hand after its last change: undo would lose that edit; read it and write what you want");
        }
        String back = Files.readString(entry, StandardCharsets.UTF_8);
        Path undone = historyDir(path).resolve("undone");
        Files.createDirectories(undone);
        Files.writeString(undone.resolve(entry.getFileName()), now, StandardCharsets.UTF_8);
        put(path, back, kind);
        Files.deleteIfExists(entry);
        Files.deleteIfExists(mark);
        told(path, now, back);
        return new Result(path, true, null, sha(now), sha(back), reload(kind), true);
    }

    /**
     * Removes a document and everything the store kept of it (VISION principle 6's exception: a person's right to be
     * forgotten): the file, its history entries and their marks, its undone and kept texts and its last mark; the history
     * folder goes when nothing else (a same-named document of another extension) is left in it. No other copy exists:
     * the journal of every world names texts by hash and reads them here ({@link #kept}). False when there was nothing to remove.
     */
    public boolean purge(String path) throws IOException {
        synchronized (lock) {
            Path f = file(path);
            boolean any = Files.exists(f);
            String ext = ext(path);
            for (Path entry : history(path)) {
                Files.deleteIfExists(entry);
                Files.deleteIfExists(sidecar(entry));
                any = true;
            }
            for (String folder : List.of("undone", "texts")) {
                Path dir = historyDir(path).resolve(folder);
                if (!Files.isDirectory(dir)) continue;
                try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*." + ext)) {
                    for (Path u : s) {
                        Files.deleteIfExists(u);
                        any = true;
                    }
                }
                deleteIfEmpty(dir);
            }
            Files.deleteIfExists(historyDir(path).resolve("last." + ext + ".sha"));
            Files.deleteIfExists(f);
            deleteIfEmpty(historyDir(path));
            return any;
        }
    }

    /** Keeps {@code text} by its hash as long as the document lives (the journal's changes name texts by hash). */
    void keep(String path, String text) throws IOException {
        Path f = text(path, sha(text));
        if (!text.isEmpty() && !Files.exists(f)) ua.zentix.almighty.platform.AtomicFiles.write(f, text);
    }

    /** The text of the document kept with this hash, or null (never kept, or purged). */
    String kept(String path, String sha) throws IOException {
        if (sha.equals(sha(""))) return "";
        Path f = text(path, sha);
        return Files.isRegularFile(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
    }

    private Path text(String path, String sha) {
        return historyDir(path).resolve("texts").resolve(sha + "." + ext(path));
    }

    private static void deleteIfEmpty(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir)) {
            if (s.iterator().hasNext()) return;
        }
        Files.deleteIfExists(dir);
    }

    private static String reload(Kind kind) {
        return kind == null || kind.reload == null ? null : kind.reload.get();
    }

    private static Path sidecar(Path entry) {
        String n = entry.getFileName().toString();
        int dot = n.lastIndexOf('.');
        return entry.resolveSibling((dot > 0 ? n.substring(0, dot) : n) + ".sha");
    }

    /** Keeps {@code old} as the newest history entry, with the hash of the text replacing it. */
    private Path save(String path, String old, String afterSha) throws IOException {
        Path h = historyDir(path);
        Files.createDirectories(h);
        String ext = ext(path);
        // One order for every entry of the store, also within a millisecond: FileTree matches a file's texts with its metadata.
        long t = Math.max(System.currentTimeMillis(), stamp + 1);
        // Never before the newest entry (a clock that went back would misorder the walk), never two in one name.
        for (Path q : history(path)) {
            String n = q.getFileName().toString();
            n = n.substring(0, n.length() - ext.length() - 1);
            if (n.matches("\\d{15}")) t = Math.max(t, Long.parseLong(n) + 1);
        }
        while (Files.exists(h.resolve(String.format(Locale.ROOT, "%015d.%s", t, ext)))) t++;
        stamp = t;
        Path entry = h.resolve(String.format(Locale.ROOT, "%015d.%s", t, ext));
        Files.writeString(entry, old, StandardCharsets.UTF_8);
        Files.writeString(sidecar(entry), afterSha + "\n", StandardCharsets.UTF_8);
        return entry;
    }

    private void prune(String path) throws IOException {
        List<Path> all = history(path);
        for (int i = 0; i + KEEP < all.size(); i++) {
            Files.deleteIfExists(all.get(i));
            Files.deleteIfExists(sidecar(all.get(i)));
        }
    }

    /**
     * The store's own last text's hash, per document: {@code last.<ext>.sha} (a script and a JSON file of the same
     * name share one history folder, never this mark). Before E4.2 it was {@code last.sha}, still read.
     */
    private Path last(String path) {
        Path own = historyDir(path).resolve("last." + ext(path) + ".sha");
        Path old = historyDir(path).resolve("last.sha");
        return !Files.exists(own) && Files.exists(old) ? old : own;
    }

    private void put(String path, String text, Kind kind) throws IOException {
        Files.createDirectories(historyDir(path));
        Files.writeString(historyDir(path).resolve("last." + ext(path) + ".sha"), sha(text) + "\n", StandardCharsets.UTF_8);
        Files.deleteIfExists(historyDir(path).resolve("last.sha"));
        Path f = file(path);
        if (text.isEmpty() && kind != null && kind.emptyDeletes) {
            Files.deleteIfExists(f);
            return;
        }
        ua.zentix.almighty.platform.AtomicFiles.write(f, text);
    }

    /** SHA-256 of a text, in hex (the empty text's hash stands for a missing document). */
    public static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
