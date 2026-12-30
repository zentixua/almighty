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
 * text it replaces to {@code <name>.history/undone/}, and drops the entry. A document that says something about another
 * (the metadata of a game master's file, {@link #folder}) is kept with each entry of it, in {@code <name>.history/beside/},
 * as it was while that text was there.
 *
 * <p>A text that only grew (a log, line by line) is not kept again for every step: in a folder ({@link #folder}) a write
 * that begins with the text it replaces is added at the end of the file, and its entry, in {@code <name>.history/starts/},
 * says how long the earlier text was ({@link Start}): it is still there, as the beginning of the next text kept whole or
 * of the file. Such an entry cannot give its text back once somebody changed that beginning by hand.
 *
 * <p>Why our own: no library keeps per-document history for a game server's config (NightConfig reads and writes, it
 * keeps no versions; git would be a dependency and a process). One store per root, one lock per store; small files on
 * the calling thread (bridge or console), never the server thread's tick.
 */
public final class DocumentStore {
    /** History entries kept per document. */
    public static final int KEEP = 50;
    /** The folder of the entries whose text is the beginning of the next one. */
    private static final String STARTS = "starts";

    private static final Map<Path, DocumentStore> STORES = new ConcurrentHashMap<>();

    /**
     * One change of a document: its texts and their hashes. {@code start}: the bytes of the text before, when the text
     * after only added to it, which holds it then; -1 for any other change.
     */
    public record Changed(String before, String after, String beforeSha, String afterSha, long start) {}

    /** Told of every write and undo that changed a document (E4.3: the journal's file pointers), inside the store's lock. */
    public interface Listener {
        void changed(DocumentStore store, String path, Changed change);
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

    private void told(String path, Changed change) {
        Listener l = listener;
        if (l == null || UNRECORDED.get() != null) return;
        try {
            l.changed(this, path, change);
        } catch (RuntimeException e) {
            // A pointer not recorded never fails the write itself: the document's own history still has it.
            org.slf4j.LoggerFactory.getLogger(DocumentStore.class).warn("Almighty documents: {} not recorded in the journal: {}", path, e.toString());
        }
    }

    /** {@link #forget} in every store of this server. */
    static void forgetAll(long time, java.util.Set<String> named) {
        for (DocumentStore st : STORES.values()) {
            try {
                st.forget(time, named);
            } catch (IOException e) {
                org.slf4j.LoggerFactory.getLogger(DocumentStore.class).warn("Almighty documents: old texts in {} not cleaned up: {}", st.root, e.toString());
            }
        }
    }

    /** The store of one root (one per absolute folder, shared by every writer there). */
    public static DocumentStore at(Path root) {
        return STORES.computeIfAbsent(root.toAbsolutePath().normalize(), DocumentStore::new);
    }

    /** How one document is checked and reloaded. {@code validate}: null when the text is good, else why not. */
    private record Kind(Function<String, String> validate, Supplier<String> reload, boolean emptyDeletes, Function<String, String> beside) {}

    private final Path root;
    private final Object lock = new Object();
    /** The newest history entry's time (under the lock). */
    private long stamp;
    private final Map<String, Kind> kinds = new ConcurrentHashMap<>();
    /** Kinds of whole folders, by their prefix ({@code files/}). */
    private final Map<String, Kind> folders = new ConcurrentHashMap<>();

    private DocumentStore(Path root) {
        this.root = root;
    }

    /**
     * Declares a document: its validator (null: any text), its reloader (null: read live; else run after every write
     * and undo, its answer null or why the live state did not follow), and whether an empty text removes the file.
     */
    public DocumentStore register(String path, Function<String, String> validate, Supplier<String> reload, boolean emptyDeletes) {
        kinds.put(path, new Kind(validate, reload, emptyDeletes, null));
        return this;
    }

    /** Declares a plain document (any text, read live) unless it is declared already. */
    public DocumentStore declare(String path, boolean emptyDeletes) {
        kinds.putIfAbsent(path, new Kind(null, null, emptyDeletes, null));
        return this;
    }

    /**
     * Declares every document under {@code prefix}: any text, read live, an empty one removes the file. {@code beside}:
     * the path of the document that says something about it (null: none has one), kept with each earlier text
     * ({@link #beside(String, Path)}). A writer that changes both writes the text first.
     */
    public DocumentStore folder(String prefix, Function<String, String> beside) {
        folders.put(prefix, new Kind(null, null, true, beside));
        return this;
    }

    private Kind kind(String path) {
        Kind own = kinds.get(path);
        if (own != null) return own;
        for (var f : folders.entrySet()) if (path.startsWith(f.getKey())) return f.getValue();
        return null;
    }

    /** The path of the document that says something about this one ({@link #folder}), or null. */
    String beside(String path) {
        Kind kind = kind(path);
        return kind == null || kind.beside == null ? null : kind.beside.apply(path);
    }

    /** That document as it was while {@code entry}'s text was there: empty when there was none, null when it was not kept. */
    String beside(String path, Path entry) throws IOException {
        Path f = besideFile(entry);
        return beside(path) != null && Files.isRegularFile(f) ? Files.readString(f, StandardCharsets.UTF_8) : null;
    }

    private static Path besideFile(Path entry) {
        return home(entry).resolve("beside").resolve(entry.getFileName());
    }

    /** The history folder an entry is of. */
    private static Path home(Path entry) {
        return isStart(entry) ? entry.getParent().getParent() : entry.getParent();
    }

    private static boolean isStart(Path entry) {
        return entry.getParent().getFileName().toString().equals(STARTS);
    }

    /** What such an entry holds: the earlier text's length in the file and in characters, and its hash. */
    private record Start(int bytes, int chars, String sha) {
        static Start read(Path entry) throws IOException {
            String[] p = Files.readString(entry, StandardCharsets.UTF_8).strip().split(" ");
            try {
                return new Start(Integer.parseInt(p[0]), Integer.parseInt(p[1]), p[2]);
            } catch (RuntimeException e) {
                throw new IOException(entry.getFileName() + ": not a history entry", e);
            }
        }

        @Override
        public String toString() {
            return bytes + " " + chars + " " + sha + "\n";
        }
    }

    /** The first {@code bytes} of {@code text} as the file holds it; null when it is shorter, or they are not the text with this hash. */
    static String start(String text, long bytes, String sha) {
        byte[] all = text.getBytes(StandardCharsets.UTF_8);
        if (bytes > all.length) return null;
        String start = new String(all, 0, (int) bytes, StandardCharsets.UTF_8);
        return sha(start).equals(sha) ? start : null;
    }

    /** The text of a history entry; null when it was the beginning of a text somebody changed by hand since. */
    String text(String path, Path entry) throws IOException {
        if (!isStart(entry)) return Files.readString(entry, StandardCharsets.UTF_8);
        Start start = Start.read(entry);
        String name = entry.getFileName().toString();
        for (Path later : history(path)) {
            if (later.getFileName().toString().compareTo(name) > 0 && !isStart(later)) {
                return start(Files.readString(later, StandardCharsets.UTF_8), start.bytes, start.sha);
            }
        }
        return start(read(path), start.bytes, start.sha);
    }

    /** What a list of versions says of a history entry. */
    record Version(String sha, int chars) {}

    static Version version(Path entry) throws IOException {
        if (isStart(entry)) {
            Start start = Start.read(entry);
            return new Version(start.sha, start.chars);
        }
        String text = Files.readString(entry, StandardCharsets.UTF_8);
        return new Version(sha(text), text.length());
    }

    /** Null when {@code text} passes the document's validator (none: any text), else why not (E4.4: checked before writing). */
    public String validate(String path, String text) {
        Kind kind = kind(path);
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

    /** Whether the document is there and not empty. */
    boolean holds(String path) throws IOException {
        Path f = file(path);
        return Files.isRegularFile(f) && Files.size(f) > 0;
    }

    /** The entries of its earlier texts, oldest first (the {@code .sha} beside each is not one); {@link #text} reads one. */
    public List<Path> history(String path) throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path h : List.of(historyDir(path), historyDir(path).resolve(STARTS))) {
            if (!Files.isDirectory(h)) continue;
            try (DirectoryStream<Path> s = Files.newDirectoryStream(h, "*." + ext(path))) {
                s.forEach(out::add);
            }
        }
        out.sort(java.util.Comparator.comparing(e -> e.getFileName().toString()));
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
        Kind kind = kind(path);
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
                    && text.equals(text(path, newest))) {
                return undoLocked(path, kind, newest, text, now);
            }
            boolean exists = Files.exists(file(path));
            boolean emptyDeletes = kind != null && kind.emptyDeletes;
            if (now.equals(text) && (exists || text.isEmpty())) return new Result(path, false, null, before, before, null, false);
            String after = sha(text);
            // The owner's documents keep every text whole: people read them there.
            long start = !now.isEmpty() && !kinds.containsKey(path) && kind != null && text.startsWith(now) ? Files.size(file(path)) : -1;
            // A document whose empty text means "none" (norms) keeps "none" as an entry too, so its first write undoes.
            Path saved = exists || emptyDeletes ? save(path, now, before, after, start) : null;
            if (start < 0) put(path, text, after, kind);
            else grow(path, text.substring(now.length()), before, after, start, saved);
            prune(path);
            told(path, new Changed(now, text, before, after, start));
            return new Result(path, true, saved, before, after, reload ? reload(kind) : null, false);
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
            Kind kind = kind(path);
            String back = text(path, newest);
            if (back == null) throw new Conflict(path + " was edited by hand after its last change, and its earlier text went with that edit; read it and write what you want");
            if (kind != null && kind.validate != null) {
                String why = kind.validate.apply(back);
                if (why != null) throw new Invalid(why);
            }
            return undoLocked(path, kind, newest, back, read(path));
        }
    }

    private Result undoLocked(String path, Kind kind, Path entry, String back, String now) throws IOException, Conflict {
        Path mark = sidecar(entry);
        // The store's own last text if it knows it, else the entry's own mark (written before last.sha existed).
        Path last = last(path);
        Path check = Files.isRegularFile(last) ? last : mark;
        if (Files.isRegularFile(check) && !Files.readString(check, StandardCharsets.UTF_8).strip().equals(sha(now))) {
            throw new Conflict(path + " was edited by hand after its last change: undo would lose that edit; read it and write what you want");
        }
        String before = sha(now), after = sha(back);
        Path undone = historyDir(path).resolve("undone");
        Files.createDirectories(undone);
        Files.writeString(undone.resolve(entry.getFileName()), now, StandardCharsets.UTF_8);
        put(path, back, after, kind);
        drop(entry);
        told(path, new Changed(now, back, before, after, -1));
        return new Result(path, true, null, before, after, reload(kind), true);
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
                drop(entry);
                any = true;
            }
            for (String folder : List.of("undone", "texts", "beside", STARTS)) {
                Path dir = historyDir(path).resolve(folder);
                if (!Files.isDirectory(dir)) continue;
                // With what a crash left half written.
                try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.{" + ext + "," + ext + "*.tmp}")) {
                    for (Path u : s) {
                        Files.deleteIfExists(u);
                        any = true;
                    }
                }
                deleteIfEmpty(dir);
            }
            Files.deleteIfExists(historyDir(path).resolve("last." + ext + ".sha"));
            Files.deleteIfExists(f);
            ua.zentix.almighty.platform.AtomicFiles.removeLeftovers(f);
            deleteIfEmpty(historyDir(path));
            return any;
        }
    }

    /** Whether the document is there, or anything the store kept of a removed one (all of it goes with {@link #purge}). */
    boolean knows(String path) throws IOException {
        return Files.exists(file(path)) || Files.exists(historyDir(path).resolve("last." + ext(path) + ".sha")) || !history(path).isEmpty();
    }

    /** The removed documents under {@code folder} (a path ending in {@code /}, or empty) of which the store still keeps texts. */
    List<String> removed(String folder) throws IOException {
        List<String> out = new ArrayList<>();
        walk(file(folder), f -> {}, h -> {
            String name = h.getFileName().toString();
            try (DirectoryStream<Path> marks = Files.newDirectoryStream(h, "last.*.sha")) {
                for (Path mark : marks) {
                    // likes.history/last.md.sha is likes.md's.
                    String m = mark.getFileName().toString();
                    Path f = h.resolveSibling(name.substring(0, name.length() - ".history".length()) + m.substring(4, m.length() - 4));
                    if (!Files.exists(f)) out.add(root.relativize(f).toString().replace('\\', '/'));
                }
            }
        });
        out.sort(null);
        return out;
    }

    interface At {
        void at(Path found) throws IOException;
    }

    /** Every file and every history folder under {@code start}, without looking inside the latter; what goes meanwhile is passed over (no lock is held). */
    static void walk(Path start, At file, At history) throws IOException {
        if (!Files.isDirectory(start)) return;
        Files.walkFileTree(start, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult preVisitDirectory(Path dir, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
                if (!dir.getFileName().toString().endsWith(".history")) return java.nio.file.FileVisitResult.CONTINUE;
                try {
                    history.at(dir);
                } catch (java.nio.file.NoSuchFileException gone) {
                    // Purged meanwhile.
                }
                return java.nio.file.FileVisitResult.SKIP_SUBTREE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFile(Path f, java.nio.file.attribute.BasicFileAttributes a) throws IOException {
                if (Files.isRegularFile(f)) file.at(f);
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                if (!(e instanceof java.nio.file.NoSuchFileException)) throw e;
                return java.nio.file.FileVisitResult.CONTINUE;
            }

            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null && !(e instanceof java.nio.file.NoSuchFileException)) throw e;
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    /** Keeps {@code text} by its hash for the journal's changes, which name texts by hash, from now on ({@link #forget}). */
    void keep(String path, String text) throws IOException {
        if (text.isEmpty()) return;
        Path f = text(path, sha(text));
        if (Files.exists(f)) Files.setLastModifiedTime(f, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
        else ua.zentix.almighty.platform.AtomicFiles.write(f, text);
    }

    /**
     * Drops the texts last kept before {@code time} (epoch ms), but those whose hash is in {@code named}. The documents' own
     * history is not touched.
     */
    void forget(long time, java.util.Set<String> named) throws IOException {
        walk(root, f -> {}, h -> {
            Path dir = h.resolve("texts");
            if (!Files.isDirectory(dir)) return;
            try (DirectoryStream<Path> texts = Files.newDirectoryStream(dir)) {
                for (Path f : texts) {
                    synchronized (lock) {
                        if (named.contains(f.getFileName().toString().replaceFirst("\\..*", ""))) continue;
                        if (Files.exists(f) && Files.getLastModifiedTime(f).toMillis() < time) Files.deleteIfExists(f);
                    }
                }
            }
        });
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
        return home(entry).resolve((dot > 0 ? n.substring(0, dot) : n) + ".sha");
    }

    /** Keeps {@code old} as the newest history entry, with the hash of the text replacing it; {@code start}: its bytes when that text begins with it, else -1. */
    private Path save(String path, String old, String sha, String afterSha, long start) throws IOException {
        Path h = historyDir(path);
        Files.createDirectories(h);
        String ext = ext(path);
        // One order for every entry of the store, also within a millisecond.
        long t = Math.max(System.currentTimeMillis(), stamp + 1);
        // Never before the newest entry (a clock that went back would misorder the walk), never two in one name.
        for (Path q : history(path)) {
            String n = q.getFileName().toString();
            n = n.substring(0, n.length() - ext.length() - 1);
            if (n.matches("\\d{15}")) t = Math.max(t, Long.parseLong(n) + 1);
        }
        while (Files.exists(h.resolve(String.format(Locale.ROOT, "%015d.%s", t, ext)))) t++;
        stamp = t;
        String name = String.format(Locale.ROOT, "%015d.%s", t, ext);
        Path entry = start < 0 ? h.resolve(name) : Files.createDirectories(h.resolve(STARTS)).resolve(name);
        Files.writeString(entry, start < 0 ? old : new Start((int) start, old.length(), sha).toString(), StandardCharsets.UTF_8);
        Files.writeString(sidecar(entry), afterSha + "\n", StandardCharsets.UTF_8);
        String beside = beside(path);
        if (beside != null) {
            Files.createDirectories(besideFile(entry).getParent());
            Files.writeString(besideFile(entry), read(beside), StandardCharsets.UTF_8);
        }
        return entry;
    }

    private static void drop(Path entry) throws IOException {
        Files.deleteIfExists(entry);
        Files.deleteIfExists(sidecar(entry));
        Files.deleteIfExists(besideFile(entry));
    }

    private void prune(String path) throws IOException {
        List<Path> all = history(path);
        for (int i = 0; i + KEEP < all.size(); i++) {
            drop(all.get(i));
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

    private void mark(String path, String sha) throws IOException {
        Files.createDirectories(historyDir(path));
        Files.writeString(historyDir(path).resolve("last." + ext(path) + ".sha"), sha + "\n", StandardCharsets.UTF_8);
        Files.deleteIfExists(historyDir(path).resolve("last.sha"));
    }

    /** Adds {@code more} at the end of the document; when it does not all go in (a full disk) the document is as it was. */
    private void grow(String path, String more, String before, String after, long size, Path saved) throws IOException {
        mark(path, after);
        try (var out = java.nio.channels.FileChannel.open(file(path), java.nio.file.StandardOpenOption.WRITE)) {
            var bytes = java.nio.ByteBuffer.wrap(more.getBytes(StandardCharsets.UTF_8));
            out.position(size);
            try {
                while (bytes.hasRemaining()) out.write(bytes);
            } catch (IOException e) {
                out.truncate(size);
                throw e;
            }
        } catch (IOException e) {
            drop(saved);
            mark(path, before);
            throw e;
        }
    }

    private void put(String path, String text, String sha, Kind kind) throws IOException {
        mark(path, sha);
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
