package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.knowledge.Frontmatter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.IntSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The {@code file} method: everything that must outlive a conversation, as one versioned tree of files (memory about
 * people, game state, saved skills, how-tos, facts about places) beside the server's own tables.
 *
 * <p>Paths by where they live:
 * <ul>
 * <li>the owner's tables ({@link #table}): {@code policy.toml}, {@code settings.toml}, {@code norms.md},
 * {@code world.toml}, {@code rights/}, {@code effects/}, {@code profiles/}, {@code scripts/}, {@code roles/},
 * {@code datapacks/}: handed to {@code policy/ConfigFiles}, which keeps their validators, rights rows and friction;</li>
 * <li>the mod's manual, read-only: {@code notes/almighty/} (the jar's notes, the base, the role templates) and
 * {@code notes/<namespace>/} for notes other mods and datapacks ship ({@code data/<ns>/almighty/notes/});</li>
 * <li>the live catalog, read-only: {@code catalog/<kind>} (mods, blocks, items, tags, recipes ...), searched;</li>
 * <li>everything else, the world's tree under {@code <world>/almighty/files/}: {@code notes/}, {@code skills/<name>.md}
 * (Agent Skills front matter: name, description, parameters), {@code memory/<person>/}, {@code games/<name>/},
 * {@code world/}, any other folder.</li>
 * </ul>
 * The world's tree is one {@link DocumentStore} (the one store mechanism: validate, compare-and-set, atomic write,
 * history of 50, undo refused after a hand edit), so every write is listed in its call's journal change and undone
 * with it. A file's version is the first {@value #VERSION_CHARS} hex digits of its text's SHA-256 ({@code new}: no
 * file); {@code base} makes a write compare-and-set (409 with the current text and version). Each file's metadata
 * ({@link FileAccess}: readers, writers, subject, creator) is a document of the same store under
 * {@code files.meta/<path>.json}, so it is journaled and undone beside the text. List and search never show a file
 * the caller cannot read, not even its name. Purge removes a file, its metadata and every text kept of it (history,
 * the journal's copies). Every write, undo and purge is announced ({@link Listener}: the {@code file/<path>} stream).
 *
 * <p>Why our own: a file tree with per-file readers for named minds and players, versions the model can name and a
 * journal shared with the world's other changes has no library equivalent; the storage under it is the existing store.
 */
public final class FileTree {
    /** The tree's folder under {@code <world>/almighty}. */
    public static final String DIR = "files";
    /** The metadata documents' folder under {@code <world>/almighty}. */
    public static final String META = "files.meta";
    /** A file's text, at most (game state as JSON, a person's memory, a skill). */
    public static final int MAX_CHARS = 64_000;
    /** Hex digits of a version. */
    public static final int VERSION_CHARS = 10;
    /** The version of a file that does not exist. */
    public static final String NEW = "new";
    /** Entries one list or search answers with, at most. */
    static final int MAX_LISTED = 200;
    public static final int MAX_FOUND = 50;

    /** A path segment: lowercase letters, digits, {@code _ - .}, not starting with a dot. */
    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9_-][a-z0-9_.-]{0,63}");
    /** Windows device names: a file named so would be a device on a Windows server. */
    private static final Pattern RESERVED = Pattern.compile("(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");
    private static final Set<String> TABLE_FILES = Set.of("policy.toml", "settings.toml", "norms.md", "world.toml");
    private static final List<String> TABLE_DIRS = List.of("rights/", "effects/", "profiles/", "scripts/", "roles/", "datapacks/");
    /** The mod's own manual: read-only whatever the namespaces in data. */
    public static final String MANUAL = "notes/almighty/";
    public static final String CATALOG = "catalog/";

    /** Told of every change to a file of the tree (the {@code file/<path>} stream; its readers filter who hears it). */
    public interface Listener {
        void changed(String path, String action, String version, FileAccess.Who by, FileAccess.Meta meta);
    }

    /** Hides a path from a caller beyond the file's own readers (a mind's {@code drop: file:<path>}). */
    public interface Hide {
        boolean hidden(FileAccess.Who who, String path);
    }

    /** One read-only note: its path in the tree and its text. */
    public record Manual(String path, String text) {}

    /** The live catalog: kinds, and a search of one kind or all, paged (on the server thread where it must be). */
    public interface Catalog {
        List<String> kinds();

        CompletableFuture<JsonObject> search(String kind, String query, int offset, int limit);
    }

    /** The owner's tables ({@code policy/ConfigFiles}): its {@code call} with action read, write, undo or list. */
    public interface Tables {
        JsonObject call(Args a) throws RpcException;

        /** Where a table's history is kept: its store and its path there; null when none is kept. */
        StoredAt stored(String path);
    }

    public record StoredAt(DocumentStore store, String path) {}

    private final Path root;
    private final DocumentStore store;
    private final Object lock = new Object();
    private volatile Tables tables;
    private volatile java.util.function.Supplier<CompletableFuture<List<Manual>>> manual = () -> CompletableFuture.completedFuture(List.of());
    private volatile Catalog catalog;
    private volatile Listener listener;
    private volatile Hide hide = (who, path) -> false;
    private volatile IntSupplier maxFiles = () -> ua.zentix.almighty.policy.Policy.Defaults.live().maxFiles();

    /** {@code root}: the world's {@code <world>/almighty} folder. */
    public FileTree(Path root) {
        this.root = root;
        this.store = DocumentStore.at(root);
    }

    public FileTree tables(Tables t) {
        this.tables = t;
        return this;
    }

    public FileTree manual(java.util.function.Supplier<CompletableFuture<List<Manual>>> m) {
        this.manual = m;
        return this;
    }

    public FileTree catalog(Catalog c) {
        this.catalog = c;
        return this;
    }

    public FileTree listen(Listener l) {
        this.listener = l;
        return this;
    }

    public FileTree hide(Hide h) {
        this.hide = h == null ? (who, path) -> false : h;
        return this;
    }

    public FileTree maxFiles(IntSupplier max) {
        this.maxFiles = max;
        return this;
    }

    public Path dir() {
        return root.resolve(DIR);
    }

    /** Whether {@code path} is one of the owner's tables (handed to {@code ConfigFiles}). */
    public static boolean table(String path) {
        if (TABLE_FILES.contains(path)) return true;
        for (String d : TABLE_DIRS) if (path.startsWith(d)) return true;
        return false;
    }

    /** A text's version: the first hex digits of its SHA-256; {@link #NEW} for no text. */
    public static String version(String text) {
        return text == null || text.isEmpty() ? NEW : DocumentStore.sha(text).substring(0, VERSION_CHARS);
    }

    /**
     * A path as the tree knows it: lowercase, {@code /}-separated segments of letters, digits, {@code _ - .}, no
     * {@code ..}, no segment of the store's own ({@code *.history}), at most 8 deep and 200 long. {@code folder}: a
     * trailing {@code /} is allowed and kept (the root is {@code ""}).
     */
    public static String clean(String given, boolean folder) throws RpcException {
        String p = given == null ? "" : given.strip().replace('\\', '/').toLowerCase(Locale.ROOT);
        while (p.startsWith("/")) p = p.substring(1);
        boolean slash = p.endsWith("/");
        if (slash) p = p.substring(0, p.length() - 1);
        if (p.isEmpty()) {
            if (folder) return "";
            throw RpcException.badRequest("path: a file's path, such as memory/steve/likes.md");
        }
        if (p.length() > 200) throw RpcException.badRequest("path: at most 200 characters");
        String[] parts = p.split("/", -1);
        if (parts.length > 8) throw RpcException.badRequest("path: at most 8 folders deep");
        for (String s : parts) {
            if (!SEGMENT.matcher(s).matches() || s.endsWith(".history") || s.contains("..") || RESERVED.matcher(s).matches()) {
                throw RpcException.badRequest("path: \"" + given + "\": lowercase letters, digits, _ - . in each part, separated by /"
                        + " (no .., no part ending .history, not a Windows device name such as con)");
            }
        }
        if (slash && !folder) throw RpcException.badRequest("path: a file, not a folder (" + given + ")");
        return slash ? p + "/" : p;
    }

    /** {@code file {action, path, text, base, readers, writers, subject, query}} for {@code who}. Bridge thread. */
    public CompletableFuture<JsonElement> call(Args a, FileAccess.Who who) throws RpcException {
        String action = a.string("action", "list");
        boolean folderAction = action.equals("list") || action.equals("search");
        String path = clean(a.has("path") ? a.string("path") : "", folderAction);
        try {
            if (!path.isEmpty() && table(path)) return CompletableFuture.completedFuture(table(a, action, path));
            if (path.startsWith(CATALOG) || path.equals("catalog")) return catalog(a, action);
            return switch (action) {
                case "read" -> manualOr(path, m -> m != null ? manualRead(m) : read(path, who));
                case "write" -> changing(path, () -> write(a, path, who));
                case "list" -> manual.get().thenApply(m -> unchecked(() -> list(path, who, m)));
                case "search" -> {
                    String query = a.string("query", "").strip();
                    if (query.isEmpty()) throw RpcException.badRequest("query: the words to find (in names and text)");
                    yield manual.get().thenApply(m -> unchecked(() -> search(path, query, who, m)));
                }
                case "history" -> manualOr(path, m -> {
                    if (m != null) throw RpcException.badRequest(path + " is the mod's manual: it keeps no history here");
                    return history(path, who);
                });
                case "undo" -> changing(path, () -> undo(path, who));
                case "purge" -> changing(path, () -> purge(path, who));
                default -> throw RpcException.badRequest("action: read, write, list, search, history, undo or purge");
            };
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
    }

    private static CompletableFuture<JsonElement> done(JsonElement e) {
        return CompletableFuture.completedFuture(e);
    }

    private interface Io<T> {
        T get() throws IOException, RpcException;
    }

    private static <T> T unchecked(Io<T> io) {
        try {
            return io.get();
        } catch (IOException e) {
            throw new java.util.concurrent.CompletionException(new RpcException(500, "io", e.getMessage()));
        } catch (RpcException e) {
            throw new java.util.concurrent.CompletionException(e);
        }
    }

    private interface OnManual {
        JsonElement apply(Manual m) throws IOException, RpcException;
    }

    /** {@code then} with the read-only note at {@code path} (null when it is none). */
    private CompletableFuture<JsonElement> manualOr(String path, OnManual then) throws IOException, RpcException {
        // Off notes/ there is no manual to wait for: the answer (or the refusal) comes at once, on this thread.
        if (!path.startsWith("notes/")) return CompletableFuture.completedFuture(then.apply(null));
        return manual.get().thenApply(all -> unchecked(() -> {
            Manual found = null;
            for (Manual m : all) if (m.path().equals(path)) found = m;
            if (found == null && path.startsWith(MANUAL)) throw RpcException.notFound("No " + path + " in the mod's manual; file {action: \"list\", path: \"" + MANUAL + "\"}");
            return then.apply(found);
        }));
    }

    /** A write, undo or purge, refused on the manual (a world file never shadows a note a mod or datapack ships). */
    private CompletableFuture<JsonElement> changing(String path, Io<JsonElement> change) throws IOException, RpcException {
        RpcException readOnly = new RpcException(403, "policy", path + " is the manual a mod or datapack ships: read-only (write your own how-to "
                + "under notes/<name>.md)");
        if (path.startsWith(MANUAL)) throw readOnly;
        return manualOr(path, m -> {
            if (m != null) throw readOnly;
            return change.get();
        });
    }

    private static JsonElement manualRead(Manual m) {
        JsonObject out = new JsonObject();
        out.addProperty("path", m.path());
        out.addProperty("text", m.text());
        out.addProperty("version", version(m.text()));
        out.addProperty("read_only", true);
        return out;
    }

    // ---- the world's tree --------------------------------------------------------------------------------------

    private static String doc(String path) {
        return DIR + "/" + path;
    }

    private static String metaDoc(String path) {
        return META + "/" + path + ".json";
    }

    /** The file's metadata, null when it has none (the default). */
    FileAccess.Meta meta(String path) throws IOException {
        return FileAccess.Meta.parse(store.read(metaDoc(path)));
    }

    private boolean mayRead(FileAccess.Who who, String path, FileAccess.Meta meta) {
        return FileAccess.mayRead(who, meta) && (who.server() || !hide.hidden(who, path));
    }

    private JsonElement read(String path, FileAccess.Who who) throws IOException, RpcException {
        FileAccess.Meta meta = meta(path);
        String text = store.read(doc(path));
        // Unreadable reads as missing: the name of a private file is not told either.
        if (text.isEmpty() || !mayRead(who, path, meta)) throw RpcException.notFound("No " + path + " (or not yours to read); file {action: \"list\"}");
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("version", version(text));
        out.addProperty("text", text);
        if (meta != null) meta.json().entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
        return out;
    }

    /** Writes {@code text} (empty removes the file; its history stays), with the metadata given. */
    private JsonElement write(Args a, String path, FileAccess.Who who) throws IOException, RpcException {
        String text = a.string("text");
        if (text.length() > MAX_CHARS) throw RpcException.badRequest("text: at most " + MAX_CHARS + " characters (split it into files)");
        String base = a.has("base") ? a.string("base").strip().toLowerCase(Locale.ROOT) : null;
        List<String> readers, writers;
        try {
            readers = FileAccess.names(a.has("readers") ? a.strings("readers") : null, "readers");
            writers = FileAccess.names(a.has("writers") ? a.strings("writers") : null, "writers");
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest(e.getMessage());
        }
        String subject = a.has("subject") ? a.string("subject").strip() : null;
        if (subject != null && !subject.isEmpty() && !subject.matches("[A-Za-z0-9_.-]{1,64}")) throw RpcException.badRequest("subject: a person's name");
        String why = check(path, text);
        if (why != null) throw RpcException.badRequest(why);
        FileAccess.Meta meta, next;
        String version;
        boolean removed, metaChanged;
        DocumentStore.Result r;
        synchronized (lock) {
            meta = meta(path);
            String now = store.read(doc(path));
            boolean exists = !now.isEmpty();
            if ((exists || meta != null) && !FileAccess.mayWrite(who, meta) || !mayRead(who, path, meta)) {
                throw new RpcException(403, "policy", path + " is not yours to write (its readers and writers say who may)")
                        .detail("who_can_allow", "its writers, or the owner by purging it");
            }
            if (base != null) {
                String have = version(now);
                boolean same = base.equals(NEW) ? !exists : exists && base.length() >= 6 && DocumentStore.sha(now).startsWith(base);
                if (!same) {
                    throw RpcException.conflict(path + " changed since version " + base + ": not written; it is " + have
                            + " now, read below, merge and write again with base " + have)
                            .detail("version", have).detail("text", now);
                }
            }
            if (!exists && !text.isEmpty() && count() >= maxFiles.getAsInt()) {
                int max = maxFiles.getAsInt();
                throw new RpcException(429, "limit", "The world already keeps " + max + " files ([defaults] max_files in policy.toml, the owner's): "
                        + "merge or remove some first").detail("limit", new JsonPrimitive(max));
            }
            next = meta;
            if (meta == null && (exists || !text.isEmpty())) {
                // A new file records who made it, when, and (under memory/<person>/) whom it is about.
                String about = subject;
                if (about == null && path.startsWith("memory/") && path.indexOf('/', 7) > 7) about = path.substring(7, path.indexOf('/', 7));
                next = new FileAccess.Meta(readers, writers, about == null || about.isEmpty() ? null : about, who.principal(),
                        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            } else if (meta != null && (readers != null || writers != null || subject != null)) {
                next = meta.with(readers, writers, subject);
            }
            try {
                store.declare(doc(path), true);
                r = store.write(doc(path), text, base == null ? null : DocumentStore.sha(now), null);
                metaChanged = next != null && !next.equals(meta);
                if (metaChanged) {
                    store.declare(metaDoc(path), true);
                    store.write(metaDoc(path), next.json().toString());
                }
            } catch (DocumentStore.Invalid e) {
                throw RpcException.badRequest(e.getMessage());
            } catch (DocumentStore.Conflict e) {
                throw RpcException.conflict(e.getMessage()).detail("version", version(store.read(doc(path))));
            }
            version = version(text);
            removed = text.isEmpty();
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", !r.changed() && !metaChanged ? "unchanged" : removed ? "removed" : "written");
        out.addProperty("version", version);
        if (next != null && next.restricted()) out.addProperty("private", true);
        out.addProperty("undo", "file {action: \"undo\", path: \"" + path + "\"} goes back one version");
        if (r.changed() || metaChanged) announce(path, removed ? "remove" : "write", version, who, next);
        return out;
    }

    /** Why a text cannot be this file, or null: a skill needs its front matter (name and description). */
    static String check(String path, String text) {
        if (path.startsWith("skills/") && path.endsWith(".md") && !text.isEmpty()) {
            Frontmatter f = Frontmatter.parse(text);
            if (f.get("name") == null || f.get("name").isBlank() || f.get("description") == null || f.get("description").isBlank()) {
                return path + ": a skill starts with front matter: ---, name: <name>, description: <when to use it>, parameters: <what it takes>, --- and then its steps";
            }
        }
        return null;
    }

    private JsonElement undo(String path, FileAccess.Who who) throws IOException, RpcException {
        DocumentStore.Result r;
        FileAccess.Meta meta;
        synchronized (lock) {
            meta = meta(path);
            if (!mayRead(who, path, meta)) throw RpcException.notFound("No " + path + " (or not yours)");
            if (!FileAccess.mayWrite(who, meta)) throw new RpcException(403, "policy", path + " is not yours to write (its readers and writers say who may)");
            try {
                r = store.undo(doc(path));
            } catch (DocumentStore.Invalid e) {
                throw RpcException.badRequest(e.getMessage());
            } catch (DocumentStore.Conflict e) {
                throw RpcException.conflict(e.getMessage());
            }
        }
        if (r == null) throw RpcException.notFound("No earlier version of " + path + " to go back to");
        String version = version(store.read(doc(path)));
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", "undone");
        out.addProperty("version", version);
        announce(path, "undo", version, who, meta);
        return out;
    }

    private JsonElement purge(String path, FileAccess.Who who) throws IOException, RpcException {
        FileAccess.Meta meta;
        boolean any;
        synchronized (lock) {
            meta = meta(path);
            boolean exists = Files.exists(store.file(doc(path))) || !store.history(doc(path)).isEmpty() || meta != null;
            if (!exists) throw RpcException.notFound("No " + path);
            if (!FileAccess.mayPurge(who, meta)) {
                throw new RpcException(403, "policy", path + " is purged only by its subject" + (meta != null && meta.subject() != null
                        ? " (" + meta.subject() + ", with for)" : "") + " or the owner").detail("who_can_allow", "the owner");
            }
            any = store.purge(doc(path));
            any |= store.purge(metaDoc(path));
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", any ? "purged" : "nothing to purge");
        out.addProperty("undoable", "none");
        announce(path, "purge", NEW, who, meta);
        return out;
    }

    private JsonElement history(String path, FileAccess.Who who) throws IOException, RpcException {
        FileAccess.Meta meta = meta(path);
        if (!mayRead(who, path, meta)) throw RpcException.notFound("No " + path + " (or not yours to read)");
        return history(store, doc(path), path);
    }

    private static JsonElement history(DocumentStore st, String doc, String path) throws IOException, RpcException {
        List<Path> h = st.history(doc);
        String now = st.read(doc);
        if (h.isEmpty() && now.isEmpty()) throw RpcException.notFound("No " + path);
        JsonArray versions = new JsonArray();
        for (int i = h.size() - 1; i >= 0; i--) {
            Path e = h.get(i);
            String text = Files.readString(e, StandardCharsets.UTF_8);
            JsonObject v = new JsonObject();
            v.addProperty("version", version(text));
            String stamp = e.getFileName().toString();
            stamp = stamp.substring(0, stamp.indexOf('.'));
            if (stamp.matches("\\d{1,15}")) v.addProperty("replaced", Instant.ofEpochMilli(Long.parseLong(stamp)).truncatedTo(ChronoUnit.SECONDS).toString());
            v.addProperty("chars", text.length());
            versions.add(v);
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("version", version(now));
        out.add("earlier", versions);
        out.addProperty("undo", "file {action: \"undo\", path} puts the newest earlier version back");
        return out;
    }

    /** Files of the tree under {@code folder} (relative paths), sorted; histories and metadata are never files. */
    private List<String> files(String folder) throws IOException {
        Path dir = root.resolve(DIR);
        Path start = folder.isEmpty() ? dir : dir.resolve(folder);
        if (!Files.isDirectory(start)) return List.of();
        try (Stream<Path> w = Files.walk(start, 9)) {
            return w.filter(Files::isRegularFile).map(p -> dir.relativize(p).toString().replace('\\', '/'))
                    .filter(FileTree::treePath).sorted().toList();
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }

    private static boolean treePath(String rel) {
        for (String s : rel.split("/")) if (s.endsWith(".history") || !SEGMENT.matcher(s).matches()) return false;
        return true;
    }

    private int count() throws IOException {
        return files("").size();
    }

    /** The first line a list shows: a note's description, else its first non-empty line. */
    static String first(String text) {
        String d = Frontmatter.parse(text).description();
        return ua.zentix.almighty.platform.PlainText.clip(ua.zentix.almighty.platform.PlainText.noControls(d).strip(), 120);
    }

    private JsonElement list(String folder, FileAccess.Who who, List<Manual> manual) throws IOException, RpcException {
        JsonArray out = new JsonArray();
        int more = 0;
        if (!folder.isEmpty() && table(folder)) return tableFolder(folder);
        // The owner's tables first at the root (one line each), then the manual, then the tree.
        if (folder.isEmpty() && tables != null) {
            for (JsonElement t : tableList("")) {
                if (out.size() < MAX_LISTED) out.add(t);
                else more++;
            }
        }
        Set<String> seen = new java.util.HashSet<>();
        for (Manual m : manual) {
            if (!m.path().startsWith(folder)) continue;
            seen.add(m.path());
            if (out.size() >= MAX_LISTED) {
                more++;
                continue;
            }
            JsonObject f = new JsonObject();
            f.addProperty("path", m.path());
            f.addProperty("first", first(m.text()));
            f.addProperty("read_only", true);
            out.add(f);
        }
        for (String p : files(folder)) {
            if (seen.contains(p)) continue;
            FileAccess.Meta meta = meta(p);
            if (!mayRead(who, p, meta)) continue;
            if (out.size() >= MAX_LISTED) {
                more++;
                continue;
            }
            String text = store.read(doc(p));
            JsonObject f = new JsonObject();
            f.addProperty("path", p);
            f.addProperty("first", first(text));
            f.addProperty("version", version(text));
            if (meta != null && meta.restricted()) f.addProperty("private", true);
            out.add(f);
        }
        JsonObject res = new JsonObject();
        res.addProperty("path", folder);
        res.add("files", out);
        if (more > 0) res.addProperty("more", more + " more: list a narrower folder or search");
        if (folder.isEmpty()) {
            res.addProperty("folders", "notes/ (how-tos; notes/almighty/ is the mod's manual), skills/<name>.md, memory/<person>/, games/<name>/, "
                    + "world/ (facts about places), rights/ and the owner's tables, catalog/<kind> (what is installed: search it)");
        }
        return res;
    }

    private JsonElement search(String folder, String query, FileAccess.Who who, List<Manual> manual) throws IOException {
        String[] words = query.toLowerCase(Locale.ROOT).split("\\s+");
        JsonArray found = new JsonArray();
        int more = 0;
        Set<String> seen = new java.util.HashSet<>();
        for (Manual m : manual) {
            if (!m.path().startsWith(folder)) continue;
            seen.add(m.path());
            JsonObject hit = hit(m.path(), m.text(), words);
            if (hit == null) continue;
            if (found.size() < MAX_FOUND) found.add(hit);
            else more++;
        }
        for (String p : files(folder)) {
            if (seen.contains(p)) continue;
            FileAccess.Meta meta = meta(p);
            if (!mayRead(who, p, meta)) continue;
            JsonObject hit = hit(p, store.read(doc(p)), words);
            if (hit == null) continue;
            if (found.size() < MAX_FOUND) found.add(hit);
            else more++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("query", query);
        out.add("files", found);
        if (more > 0) out.addProperty("more", more + " more: add words or search a narrower folder");
        return out;
    }

    /** A search hit: every word in the path or the text; with the first line holding a word. */
    private static JsonObject hit(String path, String text, String[] words) {
        String hay = (path + "\n" + text).toLowerCase(Locale.ROOT);
        for (String w : words) if (!hay.contains(w)) return null;
        JsonObject h = new JsonObject();
        h.addProperty("path", path);
        h.addProperty("first", first(text));
        h.addProperty("version", version(text));
        for (String line : text.split("\n")) {
            String low = line.toLowerCase(Locale.ROOT);
            for (String w : words) {
                if (low.contains(w)) {
                    h.addProperty("line", ua.zentix.almighty.platform.PlainText.clip(line.strip(), 160));
                    return h;
                }
            }
        }
        return h;
    }

    private void announce(String path, String action, String version, FileAccess.Who who, FileAccess.Meta meta) {
        Listener l = listener;
        if (l == null) return;
        try {
            l.changed(path, action, version, who, meta);
        } catch (RuntimeException e) {
            org.slf4j.LoggerFactory.getLogger(FileTree.class).warn("Almighty files: {} not announced: {}", path, e.toString());
        }
    }

    // ---- the owner's tables -----------------------------------------------------------------------------------

    private Tables tablesOrFail() throws RpcException {
        Tables t = tables;
        if (t == null) throw RpcException.notFound("No owner's tables on this server");
        return t;
    }

    private Args tableArgs(Args a, String action, String path) {
        JsonObject p = a.raw().deepCopy();
        p.addProperty("action", action);
        p.addProperty("path", path);
        for (String k : List.of("base", "readers", "writers", "subject", "query")) p.remove(k);
        return new Args(p, a.caller());
    }

    private JsonElement table(Args a, String action, String path) throws IOException, RpcException {
        Tables t = tablesOrFail();
        for (String k : List.of("readers", "writers", "subject")) {
            if (a.has(k)) throw RpcException.badRequest(k + ": the owner's tables are decided by their own rights rows, not by readers and writers");
        }
        switch (action) {
            case "read" -> {
                JsonObject out = t.call(tableArgs(a, "read", path));
                if (out.has("text")) out.addProperty("version", version(out.get("text").getAsString()));
                return out;
            }
            case "write" -> {
                if (a.has("base")) {
                    // Compare-and-set as for any file; the table's own writer then validates and applies it.
                    String now;
                    try {
                        JsonObject cur = t.call(tableArgs(a, "read", path));
                        now = cur.has("text") ? cur.get("text").getAsString() : "";
                    } catch (RpcException e) {
                        if (e.status() != 404) throw e;
                        now = "";
                    }
                    String base = a.string("base").strip().toLowerCase(Locale.ROOT);
                    boolean same = base.equals(NEW) ? now.isEmpty() : !now.isEmpty() && base.length() >= 6 && DocumentStore.sha(now).startsWith(base);
                    if (!same) {
                        throw RpcException.conflict(path + " changed since version " + base + ": not written; it is " + version(now) + " now")
                                .detail("version", version(now)).detail("text", now);
                    }
                }
                JsonObject out = t.call(tableArgs(a, "write", path));
                out.addProperty("version", version(a.string("text")));
                return out;
            }
            case "undo" -> {
                return t.call(tableArgs(a, "undo", path));
            }
            case "history" -> {
                StoredAt at = t.stored(path);
                if (at == null) throw RpcException.badRequest(path + ": its history is not kept as a file's (" + (path.equals("world.toml")
                        ? "choose the profile again" : "file {action: \"undo\", path} walks it back") + ")");
                return history(at.store(), at.path(), path);
            }
            case "list", "search" -> {
                return tableFolder(path);
            }
            case "purge" -> throw RpcException.badRequest(path + " is the owner's table: write an empty text to remove it (its history stays)");
            default -> throw RpcException.badRequest("action: read, write, list, history or undo for the owner's tables");
        }
    }

    private JsonElement tableFolder(String folder) throws RpcException {
        JsonObject res = new JsonObject();
        res.addProperty("path", folder);
        res.add("files", tableList(folder));
        return res;
    }

    private JsonArray tableList(String folder) throws RpcException {
        JsonArray out = new JsonArray();
        Tables t = tables;
        if (t == null) return out;
        JsonObject p = new JsonObject();
        p.addProperty("action", "list");
        JsonObject all = t.call(new Args(p, ua.zentix.almighty.bridge.Caller.INTERNAL));
        for (JsonElement e : all.getAsJsonArray("files")) {
            JsonObject f = e.getAsJsonObject();
            String path = f.get("path").getAsString();
            if (!path.startsWith(folder)) continue;
            JsonObject o = new JsonObject();
            o.addProperty("path", path);
            o.addProperty("first", "the owner's table");
            out.add(o);
        }
        return out;
    }

    // ---- the catalog ------------------------------------------------------------------------------------------

    private CompletableFuture<JsonElement> catalog(Args a, String action) throws RpcException {
        Catalog c = catalog;
        if (c == null) throw RpcException.notFound("No catalog on this server");
        String path = a.has("path") ? clean(a.string("path"), true) : CATALOG;
        String kind = path.length() > CATALOG.length() ? path.substring(CATALOG.length()).replace("/", "") : null;
        if (kind != null && kind.isEmpty()) kind = null;
        if (kind != null && !c.kinds().contains(kind)) throw RpcException.badRequest("path: catalog/<kind>, one of " + String.join(", ", c.kinds()));
        switch (action) {
            case "list" -> {
                if (kind != null) return c.search(kind, null, 0, MAX_FOUND).thenApply(o -> o);
                JsonArray kinds = new JsonArray();
                for (String k : c.kinds()) {
                    JsonObject f = new JsonObject();
                    f.addProperty("path", CATALOG + k);
                    f.addProperty("first", "what this server has: " + k + " (search it with query)");
                    kinds.add(f);
                }
                JsonObject out = new JsonObject();
                out.addProperty("path", CATALOG);
                out.add("files", kinds);
                return CompletableFuture.completedFuture(out);
            }
            case "search" -> {
                String query = a.string("query", "").strip();
                if (query.isEmpty() && kind == null) throw RpcException.badRequest("query: the words to find, or a namespace (\"create:\")");
                return c.search(kind, query.isEmpty() ? null : query, a.integer("offset", 0, 0, Integer.MAX_VALUE), MAX_FOUND).thenApply(o -> o);
            }
            default -> throw RpcException.badRequest("catalog/ is the live catalog: list or search it (it is read-only)");
        }
    }
}
