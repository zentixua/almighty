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
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The {@code file} method: everything that must outlive a conversation, as one versioned tree of files (memory about
 * people, game state, saved skills, how-tos, facts about places) beside the server's own tables.
 *
 * <p>Paths by where they live:
 * <ul>
 * <li>the owner's tables ({@link #table}): {@code policy.toml}, {@code settings.toml}, {@code norms.md},
 * {@code world.toml} (this world's own of the two under {@code world/}), {@code rights/}, {@code effects/}, {@code profiles/}, {@code scripts/}, {@code roles/},
 * {@code datapacks/}: handed to {@code policy/ConfigFiles}, which keeps their validators, rights rows and friction;</li>
 * <li>the mod's manual, read-only: {@code notes/almighty/} (the jar's notes, the base, the role templates) and
 * {@code notes/<namespace>/} for notes other mods and datapacks ship ({@code data/<ns>/almighty/notes/});</li>
 * <li>the live catalog, read-only: {@code catalog/<kind>} (mods, blocks, items, tags, recipes ...), searched;</li>
 * <li>the server's logs, read-only: {@code logs/} ({@link Logs});</li>
 * <li>everything else, the game masters' own files. A file is the server's ({@code config/almighty/files/}) and
 * outlives a world: {@code notes/}, {@code skills/<name>.md} (Agent Skills front matter: name, description, parameters),
 * {@code memory/<person>/}, any other folder; unless its path says it is about this world ({@link #ofWorld}:
 * {@code world/}, {@code games/<name>/}, {@code media/} (its bytes lie apart: {@link Media}), {@code rights/grants/}), then it lies in {@code <world>/almighty/files/} and
 * goes with it.</li>
 * </ul>
 * One path has one home, so reading, listing, history and undo never merge two. What a server's file says may still
 * be about the world it was written in (a place, coordinates): its metadata records that world, and a read, list or
 * search in another one says so.
 *
 * <p>Each part is one {@link DocumentStore} (the one store mechanism: validate, compare-and-set, atomic write,
 * history of 50, undo refused after a hand edit), so every write is listed in its call's journal change and undone
 * with it. A file's version is the first {@value #VERSION_CHARS} hex digits of its text's SHA-256 ({@code new}: no
 * file); {@code base} makes a write compare-and-set (409 with the current text and version). Each file's metadata
 * ({@link FileAccess}: readers, writers, subject, creator, for whom it was written) is a document of the same store under
 * {@code files.meta/<path>.json}, so it is journaled and undone beside the text. List and search never show a file
 * the caller cannot read, not even its name. Purge removes a file, its metadata and every text kept of it (the
 * texts the journal of every world only points at). Every write, undo and purge is announced
 * ({@link Listener}: the {@code file/<path>} stream).
 *
 * <p>Why our own: a file tree with per-file readers for named minds and players, versions the model can name and a
 * journal shared with the world's other changes has no library equivalent; the storage under it is the existing store.
 */
public final class FileTree {
    /** The tree's folder under {@code config/almighty} and {@code <world>/almighty}. */
    public static final String DIR = "files";
    /** The metadata documents' folder beside it. */
    public static final String META = "files.meta";
    /** This world's id, made once: names repeat (a new map is "world" again), a copy of the world keeps it. */
    private static final String WORLD_ID = "world.id";
    /**
     * A file's length, at most. A rule adds a line on the server's tick, and a line costs reading, hashing and writing the
     * whole file: measured, 2 ms at 64,000 bytes and 7 at a million, 14 in Cyrillic (a rule's budget is 5 ms a tick on average, {@code rules/Rules}).
     */
    public static final int MAX_BYTES = 1_000_000;
    /** The longest part of a text one answer carries ({@code offset} reads on): what a model's client takes whole ({@code mcp/ResultBudget}). */
    public static final int PART_CHARS = 64_000;
    /** Hex digits of a version: 128 bits, since it also says which text a script call runs ({@code script {path, version}}). */
    public static final int VERSION_CHARS = 32;
    /** The version of a file that does not exist. */
    public static final String NEW = "new";
    /** Entries one list or search answers with, at most. */
    static final int MAX_LISTED = 200;
    public static final int MAX_FOUND = 50;

    /** A path segment: lowercase letters, digits, {@code _ - .}, not starting with a dot. */
    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9_-][a-z0-9_.-]{0,63}");
    /** Never a file's name: a file while it is written, or what a crash left of it ({@code AtomicFiles}): it has a file's text and none of its metadata. */
    private static final Pattern HALF = Pattern.compile("\\.tmp$");
    /** Windows device names: a file named so would be a device on a Windows server. */
    private static final Pattern RESERVED = Pattern.compile("(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");
    /** The owner's single-file tables, in the order the root hint names them. */
    private static final List<String> TABLE_FILES_SHOWN = List.of("settings.toml", "policy.toml", "norms.md", "world.toml");
    /** With this world's own norms and profile, which win over the server's here. */
    private static final Set<String> TABLE_FILES = Set.of("settings.toml", "policy.toml", "norms.md", "world.toml", "world/norms.md", "world/world.toml");
    private static final List<String> TABLE_DIRS = List.of("rights/", "effects/", "profiles/", "scripts/", "roles/", "datapacks/");
    /** The mod's own manual: read-only whatever the namespaces in data. */
    public static final String MANUAL = "notes/almighty/";
    public static final String CATALOG = "catalog/";
    /** Answers that went out cut ({@code mcp/Answers}): no files of the tree, only read here. Any other name in the folder is an ordinary file. */
    public static final String ANSWERS = "answers/";
    private static final Pattern KEPT = Pattern.compile(ANSWERS + "cut-[0-9a-f]{8}\\.json");
    /** The server's log files, read-only ({@link Logs}). */
    public static final String LOGS = "logs/";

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

    private final DocumentStore server, world;
    private final String worldName;
    private String worldId;
    private final boolean unmoved;
    private final Object lock = new Object();
    /** The files at the last count and those written since; -1: not counted yet ({@link #full}). */
    private final AtomicInteger counted = new AtomicInteger(-1);
    private volatile Tables tables;
    private volatile Supplier<List<Manual>> manual = List::of;
    private volatile Catalog catalog;
    private volatile Kept answers;
    private volatile Logs logs;
    private volatile Listener listener;
    private volatile Hide hide = (who, path) -> false;
    private volatile Media media;
    private volatile IntSupplier maxFiles = () -> (int) ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.MAX_FILES);
    private volatile FileAccess.Known known = FileAccess.Known.NOBODY;
    /** When each live mind was opened (null when none): a grant to a mind names that mind's generation. */
    private volatile java.util.function.Function<String, Long> minds = name -> 0L;

    /** {@code server}: {@code config/almighty}; {@code world}: the world's {@code <world>/almighty} folder, {@code worldName} its name. */
    public FileTree(Path server, Path world, String worldName) {
        this.server = DocumentStore.at(server);
        this.world = DocumentStore.at(world);
        this.worldName = worldName;
        for (DocumentStore part : List.of(this.server, this.world)) {
            part.folder(DIR + "/", d -> metaDoc(d.substring(DIR.length() + 1))).folder(META + "/", null);
        }
        this.unmoved = findUnmoved();
    }

    /** Whether files lie in the world's folder that only the server's is read for (from before they were the server's). */
    private boolean findUnmoved() {
        // changes/files: the journal's copies of file texts, all of them from before.
        for (String part : List.of(DIR, META, "changes/files")) {
            Path dir = world.file(part);
            if (!Files.isDirectory(dir)) continue;
            try (Stream<Path> all = Files.walk(dir)) {
                if (all.filter(Files::isRegularFile).map(p -> dir.relativize(p).toString().replace('\\', '/')).anyMatch(p -> !ofWorld(p))) return true;
            } catch (IOException | java.io.UncheckedIOException e) {
                return true;
            }
        }
        return false;
    }

    /** What to tell of files left in the world's folder by an update, or null when there are none (looked for once, at the start). */
    public String unmoved() {
        return !unmoved ? null : "Files from before an update of Almighty may lie unread in this world's folder (almighty/files/, almighty/files.meta/, "
                + "almighty/changes/files/), and erasing does not reach them: the owner moves or deletes them (" + ua.zentix.almighty.Docs.url("install/updating.md", null) + ")";
    }

    private RpcException missing(String what) {
        return RpcException.notFound(unmoved ? what + ". " + unmoved() : what);
    }

    /** Whether a file is about this world and goes with it; any other is the server's. */
    static boolean ofWorld(String path) {
        return path.startsWith("world/") || path.startsWith("games/") || path.startsWith(Media.DIR) || path.startsWith(ua.zentix.almighty.policy.Grants.DIR);
    }

    private DocumentStore store(String path) {
        return ofWorld(path) ? world : server;
    }

    /** This world as a file's metadata names it: its name for people, its id to tell it from another of that name. */
    private String here() throws IOException {
        synchronized (lock) {
            if (worldId == null) {
                Path f = world.file(WORLD_ID);
                if (!Files.isRegularFile(f)) ua.zentix.almighty.platform.AtomicFiles.write(f, java.util.UUID.randomUUID().toString().substring(0, 8) + "\n");
                worldId = Files.readString(f, StandardCharsets.UTF_8).strip();
            }
            return worldName + " (" + worldId + ")";
        }
    }

    /** The other world a file's text was last written in; null when it was this one, or is not known. */
    private String elsewhere(FileAccess.Meta meta) throws IOException {
        if (meta == null || meta.world() == null) return null;
        here();
        return meta.world().endsWith("(" + worldId + ")") ? null : meta.world();
    }

    /** Whom the names in a file's metadata stand for as they are written. */
    public FileTree known(FileAccess.Known k) {
        this.known = k;
        return this;
    }

    public FileTree minds(java.util.function.Function<String, Long> opened) {
        this.minds = opened;
        return this;
    }

    public FileTree tables(Tables t) {
        this.tables = t;
        return this;
    }

    /** The bytes of the files under {@code media/}. */
    public FileTree media(Media m) {
        this.media = m;
        return this;
    }

    /** The manual, asked on the thread of the call. */
    public FileTree manual(Supplier<List<Manual>> m) {
        this.manual = m;
        return this;
    }

    /** Answers that went out cut, read whole ({@code mcp/Answers}): who asks, and at which path. */
    public interface Kept {
        String read(ua.zentix.almighty.bridge.Caller caller, String path) throws RpcException;
    }

    public FileTree answers(Kept k) {
        this.answers = k;
        return this;
    }

    public FileTree catalog(Catalog c) {
        this.catalog = c;
        return this;
    }

    public FileTree logs(Logs l) {
        this.logs = l;
        return this;
    }

    /** Whether {@code path} is what the server has now, not a file somebody wrote: the catalog, the logs. */
    public static boolean live(String path) {
        return path.startsWith(CATALOG) || path.startsWith(LOGS);
    }

    public FileTree listen(Listener l) {
        this.listener = l;
        return this;
    }

    public FileTree hide(Hide h) {
        // A drop of an owner's table hides this world's own copy of it too (file:norms.md: world/norms.md).
        this.hide = h == null ? (who, path) -> false : (who, path) -> h.hidden(who, path)
                || path.startsWith("world/") && TABLE_FILES.contains(path) && h.hidden(who, path.substring("world/".length()));
        return this;
    }

    public FileTree maxFiles(IntSupplier max) {
        this.maxFiles = max;
        return this;
    }

    /** The world's part of the tree ({@code policy/Grants} reads its files there). */
    public Path dir() {
        return world.file(DIR);
    }

    /** Whether {@code path} is one of the owner's tables (handed to {@code ConfigFiles}). */
    public static boolean table(String path) {
        // A person's consent lives in the world's tree beside the owner's rights tables, as a file they write themself.
        if (path.startsWith(ua.zentix.almighty.policy.Grants.DIR)) return false;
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
        // Past a datapack's name comes a key of its document, by the pack's own rules (longer, deeper): no file has that name.
        int inside = p.startsWith(ua.zentix.almighty.packs.DataPacks.DIR) ? p.indexOf('/', ua.zentix.almighty.packs.DataPacks.DIR.length()) : -1;
        if (inside > 0) {
            if (p.length() > 400) throw RpcException.badRequest("path: at most 400 characters inside a datapack");
            if (slash && !folder) throw RpcException.badRequest("path: a file, not a folder (" + given + ")");
            // The same for a folder: the gate reads a path in that form to choose the right it needs (Methods).
            return clean(p.substring(0, inside), false) + p.substring(inside) + (slash ? "/" : "");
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

    /**
     * A file's name has an extension ({@code plan.md}, not {@code plan}): the store keeps a file's history in
     * {@code <name>.history/} by extension and reads a bare name as {@code .txt}, so {@code plan} and {@code plan.txt}
     * would share one history, one's undo or purge reaching the other's (possibly private) text.
     */
    static void named(String path) throws RpcException {
        String last = path.substring(path.lastIndexOf('/') + 1);
        int dot = last.lastIndexOf('.');
        if (dot <= 0 || dot == last.length() - 1) {
            throw RpcException.badRequest("path: \"" + path + "\" needs an extension (.md for text, .json for data)");
        }
        if (HALF.matcher(last).find()) throw RpcException.badRequest("path: \"" + path + "\": .tmp names a file half written, take another extension");
    }

    /** {@code file {action, path, text, set, old, base, readers, writers, subject, query}} for {@code who}. Bridge thread. */
    public CompletableFuture<JsonElement> call(Args a, FileAccess.Who who) throws RpcException {
        String action = a.string("action", "list");
        boolean folderAction = action.equals("list") || action.equals("search");
        String given = clean(a.has("path") ? a.string("path") : "", folderAction);
        String path = folderAction ? given : grantPath(given, action, a, who);
        // Only the catalog pages a list; a list elsewhere is whole, so an offset there would be ignored silently.
        boolean inCatalog = path.startsWith(CATALOG) || path.equals("catalog");
        if (action.equals("list") && a.has("offset") && !inCatalog) throw RpcException.badRequest("offset: only lists and searches under catalog/ page (next_offset)");
        if (action.equals("read") && a.has("offset") && table(path) && !path.startsWith(ua.zentix.almighty.packs.DataPacks.DIR)) {
            throw RpcException.badRequest("offset: an owner's table is read whole; only a file inside a datapack is read in parts");
        }
        try {
            if (!path.isEmpty() && table(path) && !action.equals("search")) {
                // A mind's file: drop hides a table as it hides a world file: 404, like a missing one.
                if (!who.server() && hide.hidden(who, path)) throw RpcException.notFound("No file " + path);
                return done(FileTables.table(tables, a, action, path, p -> who.server() || !hide.hidden(who, p)));
            }
            if (KEPT.matcher(path).matches()) {
                if (!action.equals("read")) throw RpcException.badRequest(path + ": the server's own name for a cut answer, only read; choose another name");
                if (answers == null) throw RpcException.notFound("No " + path);
                JsonObject kept = new JsonObject();
                kept.addProperty("path", path);
                kept.addProperty("text", answers.read(a.caller(), path));
                // No version: it is no file to write back.
                kept.addProperty("chars", kept.get("text").getAsString().length());
                return done(a.has("offset") ? part(kept, a.integer("offset", 0, 0, Integer.MAX_VALUE)) : kept);
            }
            if (path.startsWith(CATALOG) || path.equals("catalog")) return FileTables.catalog(catalog, a, action);
            if (logs != null && (path + "/").startsWith(LOGS)) {
                Logs.Reading reading = logs.call(a, action, path, p -> !who.server() && hide.hidden(who, p));
                return walking(reading::get);
            }
            if (!folderAction) named(path);
            if (!folderAction && !who.server() && hide.hidden(who, path) && inManual(path) != null) throw RpcException.notFound("No file " + path);
            return switch (action) {
                case "read" -> {
                    Manual m = inManual(path);
                    JsonObject whole = m != null ? manualRead(m) : read(path, who);
                    Integer size = a.has("size") ? a.integer("size", 0, Media.MAX_SHOWN) : null, offset = a.has("offset") ? a.integer("offset", 0, Integer.MAX_VALUE) : null;
                    boolean bytes = media != null && path.startsWith(Media.DIR);
                    if (size != null && !bytes) throw RpcException.badRequest("size: only a picture under " + Media.DIR + " has one");
                    // On the server thread its line alone: a rule and gm.sync wait for no disk.
                    if (!bytes || !media.reads()) yield done(offset == null ? whole : part(whole, offset));
                    yield walking(() -> {
                        JsonObject shown;
                        try {
                            shown = media.shown(whole, size);
                        } catch (IOException e) {
                            throw gone(path, e);
                        }
                        return offset == null ? shown : part(shown, offset);
                    });
                }
                case "write", "append", "edit" -> {
                    notManual(path);
                    if (action.equals("edit")) TextEdit.check(a);
                    if (media != null && path.startsWith(Media.DIR)) {
                        if (!action.equals("write")) throw RpcException.badRequest(path + ": a file under " + Media.DIR + " is written whole");
                        Media.Given bytes = media.given(a, path);
                        yield done(bytes == null ? write(a, path, who, Text.whole("")) : put(path, bytes, a, who));
                    }
                    yield done(write(a, path, who, switch (action) {
                        case "write" -> Text.whole(a.string("text"));
                        case "append" -> Text.more(path, a.string("text"));
                        default -> new Text("edit", "edited", now -> TextEdit.apply(a, path, now));
                    }));
                }
                case "list" -> {
                    List<Manual> notes = manual.get().stream().filter(m -> who.server() || !hide.hidden(who, m.path())).toList();
                    yield walking(() -> list(path, who, notes));
                }
                case "search" -> {
                    String query = a.string("query", "").strip();
                    if (query.isEmpty()) throw RpcException.badRequest("query: the words to find (in names and text)");
                    // The owner's tables are read here, on the bridge thread, as the caller (their own rights rows decide).
                    FileTables.Found tableHits = FileTables.search(tables, a, path, words(query), p -> who.server() || !hide.hidden(who, p));
                    if (table(path) && !path.endsWith("/")) yield done(found(query, tableHits.hits(), tableHits.more()));
                    List<Manual> notes = manual.get().stream().filter(m -> who.server() || !hide.hidden(who, m.path())).toList();
                    yield walking(() -> search(path, query, who, notes, tableHits));
                }
                case "history" -> {
                    if (inManual(path) != null) throw RpcException.badRequest(path + " is the mod's manual: it keeps no history here");
                    yield done(history(path, who));
                }
                case "undo" -> {
                    notManual(path);
                    yield done(undo(path, who));
                }
                case "purge" -> {
                    notManual(path);
                    yield done(purge(path, who));
                }
                default -> throw RpcException.badRequest("action: read, write, append, edit, list, search, history, undo or purge");
            };
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        } catch (CompletionException e) {
            // The manual waited for a server that is stopping.
            if (e.getCause() instanceof RpcException why) throw why;
            throw e;
        }
    }

    private static CompletableFuture<JsonElement> done(JsonElement e) {
        return CompletableFuture.completedFuture(e);
    }

    private interface Io<T> {
        T get() throws IOException, RpcException;
    }

    /** A walk that reads every file: on a pool's thread, never the caller's, which may be the server's. */
    private static CompletableFuture<JsonElement> walking(Io<JsonElement> walk) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return walk.get();
            } catch (IOException e) {
                throw new CompletionException(new RpcException(500, "io", e.getMessage()));
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        });
    }

    /** The read-only note at {@code path}, or null when it is none. */
    private Manual inManual(String path) throws RpcException {
        if (!path.startsWith("notes/")) return null;
        for (Manual m : manual.get()) if (m.path().equals(path)) return m;
        if (path.startsWith(MANUAL)) throw RpcException.notFound("No " + path + " in the mod's manual; file {action: \"list\", path: \"" + MANUAL + "\"}");
        return null;
    }

    /** Refuses a change of the manual (a file of theirs never shadows a note a mod or datapack ships). */
    private void notManual(String path) throws RpcException {
        if (path.startsWith(MANUAL) || inManual(path) != null) {
            throw new RpcException(403, "policy", path + " is the manual a mod or datapack ships: read-only (write your own how-to under notes/<name>.md)");
        }
    }

    /**
     * What a read answered, its text from {@code offset} on, at most {@link #PART_CHARS}: with {@code chars}, the length of
     * the whole, and {@code next_offset} while there is more. A part has no version: written back with it, it would
     * replace the whole.
     */
    public static JsonObject part(JsonObject read, int offset) throws RpcException {
        String all = read.get("text").getAsString();
        if (offset > all.length()) throw RpcException.badRequest("offset: the file has " + all.length() + " characters");
        int end = Math.min(all.length(), offset + PART_CHARS);
        // Never between the halves of one character.
        if (end < all.length() && Character.isHighSurrogate(all.charAt(end - 1))) end--;
        if (offset > 0 || end < all.length()) read.remove("version");
        read.addProperty("chars", all.length());
        if (end < all.length()) read.addProperty("next_offset", end);
        read.addProperty("text", all.substring(offset, end));
        return read;
    }

    private static JsonObject manualRead(Manual m) {
        JsonObject out = new JsonObject();
        out.addProperty("path", m.path());
        out.addProperty("text", m.text());
        out.addProperty("version", version(m.text()));
        out.addProperty("read_only", true);
        return out;
    }

    // ---- the game masters' files --------------------------------------------------------------------------------------

    static String doc(String path) {
        return DIR + "/" + path;
    }

    /** The file of the tree whose text or metadata the document {@code doc} is; null for any other document. */
    static String fileOf(String doc) {
        if (doc.startsWith(DIR + "/")) return doc.substring(DIR.length() + 1);
        return doc.startsWith(META + "/") && doc.endsWith(".json") ? doc.substring(META.length() + 1, doc.length() - ".json".length()) : null;
    }

    static String metaDoc(String path) {
        return META + "/" + path + ".json";
    }

    /** Who may hear of a file, as its events carry it; null: every game master, or a file whose metadata cannot be read. */
    public JsonObject readers(String path) {
        try {
            FileAccess.Meta meta = meta(path);
            // A consent copied in by hand has none: the owner's alone, never everyone's.
            return meta != null ? meta.json() : ua.zentix.almighty.policy.Grants.isGrant(path) ? heardBy(FileAccess.OWNER, null) : null;
        } catch (IOException e) {
            return heardBy(FileAccess.OWNER, null);
        }
    }

    /** The same for what is no file of the tree: one person and the owner. */
    public static JsonObject heardBy(String name, java.util.UUID person) {
        return FileAccess.Meta.of(name, person).json();
    }

    /** The file's metadata document, null when it has none; a decision asks {@link #standing}. */
    FileAccess.Meta meta(String path) throws IOException {
        return FileAccess.Meta.parse(store(path).read(metaDoc(path)));
    }

    /**
     * An undo of change {@code id} puts back {@code paths} (files of the tree it wrote, {@code DocumentChanges.treeFiles}) only
     * for a caller who may change each now: the journal's undo is no way around a file's readers and writers (an earlier
     * metadata may be public; putting it back would open a private file to whoever undoes). 403 otherwise, naming no
     * private file. Nor around who may change whom a file is about.
     */
    public void mayRevert(long id, java.util.Map<String, DocumentChanges.Back> files, FileAccess.Who who) throws RpcException {
        if (who.server()) return;
        for (var file : files.entrySet()) {
            String path = file.getKey();
            FileAccess.Meta meta;
            boolean then = true;
            try {
                meta = standing(path);
                for (String beside : file.getValue().readers()) then &= couldRead(who, path, beside);
                for (String back : file.getValue().metas()) then &= mayChangeSubject(who, meta, described(path, back).subject());
            } catch (IOException e) {
                throw new RpcException(500, "io", e.getMessage());
            }
            if (then && writable(who, path, meta) && mayRead(who, path, meta)) continue;
            boolean seen = mayRead(who, path, meta);
            throw new RpcException(403, "policy", "Change " + id + " wrote " + (seen ? path : "a file that is not yours")
                    + ": putting it back needs one of its writers (its readers and writers say who), or the owner's console");
        }
    }

    /** Whether {@code who} may read the file at {@code path} with {@code meta} (its events too): its readers, and no drop of the mind's. */
    public boolean mayRead(FileAccess.Who who, String path, FileAccess.Meta meta) {
        return FileAccess.mayRead(who, meta) && (who.server() || !hide.hidden(who, path));
    }

    /**
     * Whether {@code who} could read an earlier text while it was the file's: {@code beside} is its metadata of then. When
     * that was not kept (null), under every metadata still kept of the file.
     */
    private boolean couldRead(FileAccess.Who who, String path, String beside) throws IOException {
        if (beside != null) return mayRead(who, path, described(path, beside));
        for (Path m : store(path).history(metaDoc(path))) {
            if (!mayRead(who, path, described(path, Files.readString(m, StandardCharsets.UTF_8)))) return false;
        }
        return true;
    }

    /** Names as given, each with whom it stands for now; null for null (not given). */
    private List<FileAccess.Name> named(List<String> names, FileAccess.Who who) {
        return names == null ? null : names.stream().map(n -> FileAccess.Name.of(n, known, who)).toList();
    }

    /** The list as given, each name the file ({@code meta}) already has still whom it was there ({@link FileAccess.Name#over}). */
    private static List<FileAccess.Name> again(List<FileAccess.Name> given, FileAccess.Meta meta) {
        List<FileAccess.Name> before = meta.names();
        return given.stream().map(n -> {
            FileAccess.Name out = n;
            for (FileAccess.Name b : before) if (out == n) out = n.over(b);
            return out;
        }).toList();
    }

    /** The file's metadata with the lists given (null: as they were) and whom it is about. */
    private static FileAccess.Meta given(FileAccess.Meta was, List<FileAccess.Name> readers, List<FileAccess.Name> writers, FileAccess.Name subject) {
        return was.with(readers != null ? again(readers, was) : was.readers(), writers != null ? again(writers, was) : was.writers(), subject);
    }

    /** A file's subject in words: its name, or that it was an earlier player's when somebody else has the name now. */
    private String whose(FileAccess.Name subject, FileAccess.Who who) {
        return subject.passedOn(known, who) ? "an earlier player called " + subject.name() : subject.name();
    }

    /** Whether {@code who} may make an existing file, with the metadata {@code was}, about {@code subject} (null: nobody). */
    private static boolean mayChangeSubject(FileAccess.Who who, FileAccess.Meta was, FileAccess.Name subject) {
        return FileAccess.Name.samePerson(was == null ? null : was.subject(), subject) || FileAccess.maySetSubject(who, was);
    }

    /**
     * Who a file belongs to and who may read it: every decision about a file asks here, never its metadata document. It
     * outlives the text: of a file whose creation was undone it is what its last kept text had. A text written there next
     * is a new one over the kept ones: neither side owns the other's ({@link #over}). Of a file nobody described (put there by hand) it names no creator. Null: nothing is there
     * and nothing is kept, and only then the writer of a file is its creator.
     */
    private FileAccess.Meta standing(String path) throws IOException {
        FileAccess.Meta meta = meta(path);
        DocumentStore store = store(path);
        if (meta != null) return meta;
        if (!store.knows(doc(path))) return null;
        if (!Files.exists(store.file(doc(path)))) {
            for (Path e : store.history(doc(path)).reversed()) {
                FileAccess.Meta then = FileAccess.Meta.parse(store.beside(doc(path), e));
                if (then != null) return then;
            }
            for (Path m : store.history(metaDoc(path)).reversed()) {
                FileAccess.Meta then = FileAccess.Meta.parse(Files.readString(m, StandardCharsets.UTF_8));
                if (then != null) return then;
            }
        }
        return described(path, null);
    }

    /**
     * The metadata of a new text written by {@code who} where the text of a file with {@code was} is gone. Its creator goes on
     * as before. For anyone else the file has no creator from now on: the old one has no claim on the new text, nor the
     * writer on the kept ones (each keeps the metadata it had).
     */
    private static FileAccess.Meta over(FileAccess.Meta was, FileAccess.Who who) {
        return FileAccess.creator(who, was) ? was : new FileAccess.Meta(was.readers(), was.writers(), was.subject(), null, null, null, null);
    }

    /** A creator is always let in; in a file with none, a list the writer gives has the writer itself in it, whoever it writes for. */
    private static FileAccess.Meta letIn(FileAccess.Meta meta, FileAccess.Who who, boolean readers, boolean writers) {
        if (who.server() || meta.createdBy() != null) return meta;
        FileAccess.Who alone = new FileAccess.Who(false, who.mind(), who.agent(), null, false, null, false, who.mindId(), null);
        if (readers && !FileAccess.mayRead(alone, meta)) meta = meta.with(with(meta.readers(), who), meta.writers(), meta.subject());
        if (writers && !FileAccess.mayWrite(alone, meta)) meta = meta.with(meta.readers(), with(meta.writers(), who), meta.subject());
        return meta;
    }

    private static List<FileAccess.Name> with(List<FileAccess.Name> names, FileAccess.Who more) {
        List<FileAccess.Name> out = new ArrayList<>(names);
        out.add(new FileAccess.Name(more.principal(), more.mindId(), null));
        return out;
    }

    /** The metadata {@code text} as a decision reads it; a file with none is about the person whose folder it is in. */
    private static FileAccess.Meta described(String path, String text) {
        FileAccess.Meta meta = FileAccess.Meta.parse(text);
        return meta != null ? meta : new FileAccess.Meta(null, null, about(path) == null ? null : new FileAccess.Name(about(path)), null, null, null, null);
    }

    /** Whom a file is about by its path: {@code memory/<person>/}, {@code rights/grants/<person>/}; null for any other. */
    private static String about(String path) {
        for (String folder : List.of("memory/", ua.zentix.almighty.policy.Grants.DIR)) {
            int end = path.indexOf('/', folder.length());
            if (path.startsWith(folder) && end > folder.length()) return path.substring(folder.length(), end);
        }
        return null;
    }

    /**
     * The one way a file's halves land: a write, an undo, a revert and an import all come here. {@code text}, {@code meta}:
     * what each half becomes, null to leave it; {@code textNow}, {@code metaNow}: the hash each must have now, null for
     * any. Metadata says who may read one text, so it lands only with that text or on it ({@code textNow} names it).
     * {@link DocumentStore.Conflict} when a half is another one than named, and nothing is written. The text first: the
     * one it replaces is kept with the metadata it had.
     */
    static DocumentStore.Result land(DocumentStore st, String path, String text, String textNow, String meta, String metaNow)
            throws IOException, DocumentStore.Invalid, DocumentStore.Conflict {
        if (text == null && textNow == null) throw new IllegalArgumentException(path + ": metadata without the text it is for");
        // A text's own comparison is the store's, made before anything is written.
        if (text == null && !textNow.equals(DocumentStore.sha(st.read(doc(path)))) || metaNow != null && !metaNow.equals(DocumentStore.sha(st.read(metaDoc(path))))) {
            throw new DocumentStore.Conflict(path + " changed after it was read: not written; read it again");
        }
        DocumentStore.Result r = text == null ? null : st.write(doc(path), text, textNow, null);
        if (meta != null) st.write(metaDoc(path), meta, metaNow, null);
        return r;
    }

    /** Work on files, for {@link #whole}. */
    public interface Change<T, X extends Exception> {
        T run() throws IOException, X;
    }

    /** Runs {@code change}, a text and its metadata one after the other, so that nobody reads one without the other. */
    public <T, X extends Exception> T whole(Change<T, X> change) throws IOException, X {
        synchronized (lock) {
            try {
                return change.run();
            } finally {
                // An import or a journal's undo brings files this tree did not write.
                counted.set(-1);
            }
        }
    }

    /**
     * Puts back what change {@code id} wrote ({@link DocumentChanges#revert}), and announces each file of the tree it brought
     * back as any other change of one: who listens to a file hears every way it changes.
     */
    public JsonObject revert(DocumentChanges changes, long id, FileAccess.Who who) throws IOException {
        JsonObject out = this.<JsonObject, RuntimeException>whole(() -> changes.revert(id));
        if (out == null) return null;
        Set<String> back = new java.util.LinkedHashSet<>();
        for (JsonElement e : out.getAsJsonArray("restored")) {
            String label = e.getAsString(), file = fileOf(label.substring(label.indexOf(':') + 1));
            if (file != null) back.add(file);
        }
        for (String path : back) landed(path, "undo", who);
        return out;
    }

    /** Announces a file another writer landed ({@link #land}: an undo of its change, an import), as it is now. After {@link #whole}, never in it. */
    void landed(String path, String action, FileAccess.Who who) throws IOException {
        Held held = held(path);
        announce(path, action, version(held.text()), who, held.meta());
    }

    /** A file's text and metadata, of one moment. */
    private record Held(FileAccess.Meta meta, String text) {}

    private Held held(String path) throws IOException {
        synchronized (lock) {
            return new Held(standing(path), store(path).read(doc(path)));
        }
    }

    private JsonObject read(String path, FileAccess.Who who) throws IOException, RpcException {
        Held held = held(path);
        FileAccess.Meta meta = held.meta();
        String text = held.text();
        // Unreadable reads as missing: the name of a private file is not told either.
        if (text.isEmpty() || !mayRead(who, path, meta)) throw missing("No " + path + " (or not yours to read); file {action: \"list\"}");
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("version", version(text));
        out.addProperty("text", text);
        if (meta != null) meta.of(null, meta.writtenFor()).shown().entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
        List<String> earlier = meta == null ? List.of() : meta.names().stream().filter(n -> n.passedOn(known, who)).map(FileAccess.Name::name).distinct().toList();
        if (!earlier.isEmpty()) {
            out.addProperty("names_note", String.join(", ", earlier) + ": here an earlier player of the name, not who has it now. "
                    + (meta.subject() != null && meta.subject().passedOn(known, who) ? "What you know of the one of now goes into another file"
                    : "To mean the one of now, write the file without the name, then with it"));
        }
        String other = elsewhere(meta);
        if (other != null) {
            out.addProperty("world", other);
            out.addProperty("note", "Last written in another world, " + other + "; this one is " + here()
                    + ": the places and coordinates in it may not be here, look before you use them");
        }
        return out;
    }

    /**
     * The longest current text a write conflict carries. An error longer than about 10,000 characters reaches a Claude
     * Code model without its middle, whatever size the tool declares, and a merge made from that loses the rest.
     */
    static final int MAX_CONFLICT_TEXT = 4_000;

    /** A write from an older version: the current text to merge with, or, when it is long, the way to it. */
    static RpcException changed(String path, String base, String now) {
        String have = version(now);
        String what = path + " changed since version " + base + ": not written; it is " + have + " now, ";
        if (now.length() > PART_CHARS) {
            // Too long for one answer: a model's read of it gives parts and no version.
            return RpcException.conflict(what + "maybe too long for one answer: edit without base changes a part of it" + (table(path) ? "" : ", append adds to it")
                    + ", a script reads it whole, merges and writes (gm.call('file', ...))").detail("version", have);
        }
        if (now.length() > MAX_CONFLICT_TEXT) {
            return RpcException.conflict(what + "read the file again (file {action: \"read\", path}), merge and write with the version it gives")
                    .detail("version", have);
        }
        return RpcException.conflict(what + "read below, merge and write again with base " + have).detail("version", have).detail("text", now);
    }

    /**
     * Writes a file under {@code media/}: {@code a} says its readers, writers, subject and base. Not on the server thread,
     * which would wait for the disk.
     */
    public JsonObject put(String path, Media.Given given, Args a, FileAccess.Who who) throws IOException, RpcException {
        if (given.by() != null) {
            Held held = held(path);
            String now = held.text();
            Media.over(path, now, given.by());
            // Still that one when it lands.
            a.raw().addProperty("base", version(now));
            // Whom it is for is said once: each other list would be kept with its version. Never passed over: what was meant for few would be everyone's.
            if (!now.isEmpty() && a.has("readers")) {
                Set<String> want = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER), have = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                want.addAll(a.strings("readers"));
                // No list is everyone, an empty one nobody but its maker.
                boolean all = held.meta() == null || held.meta().readers() == null;
                if (!all) held.meta().readers().forEach(n -> have.add(n.name()));
                if (all || !want.equals(have)) throw RpcException.badRequest(path + " is there already and for " + (all ? "everyone" : have.isEmpty() ? "its maker alone" : String.join(", ", have)) + ": a client sets readers on a new file alone, take another name");
                a.raw().remove("readers");
            }
        }
        return media.put(path, given, text -> write(a, path, who, Text.whole(text)));
    }

    /** The bytes of a file under {@code media/} that {@code who} may read. Not on the server thread. */
    public byte[] bytes(String path, FileAccess.Who who) throws RpcException {
        String clean = clean(path, false);
        if (!clean.startsWith(Media.DIR)) throw RpcException.badRequest(path + ": a file by name is one under " + Media.DIR);
        media.offTheTick(clean);
        try {
            return media.part(Media.named(read(clean, who).get("text").getAsString()), 0, Media.MAX_BYTES);
        } catch (IOException e) {
            throw gone(clean, e);
        }
    }

    /** Never the exception's own words: they name the server's folders. */
    private static RpcException gone(String path, IOException e) {
        return new RpcException(500, "io", path + ": its bytes are not here (" + e.getClass().getSimpleName() + "): write it again");
    }

    /** A file's line for a client, and whether readers limit it. */
    public record Served(String line, boolean limited) {}

    /** What a client is handed of a file under {@code media/} ({@link #serves}, and no drop of a mind whose program runs there); null: nothing. */
    public Served served(String path, List<FileAccess.Who> all) throws IOException {
        Held held = held(path);
        return held.text().isEmpty() || !serves(held.meta(), all) || all.stream().anyMatch(w -> hide.hidden(w, path)) ? null : new Served(held.text(), held.meta() != null && held.meta().restricted());
    }

    /**
     * Whether a client gets a file with this metadata: one without readers always, one with readers when the player and whoever
     * made a program that runs there may each read it, for any of those programs could tell its maker.
     */
    public static boolean serves(FileAccess.Meta meta, List<FileAccess.Who> all) {
        return meta == null || !meta.restricted() || all.stream().allMatch(w -> FileAccess.mayRead(w, meta));
    }

    /**
     * The text a write leaves, worked out from the one the file has at that moment ("" for none), so what others wrote
     * meanwhile stays; {@code action} as announced, {@code done} as answered.
     */
    private record Text(String action, String done, Made made) {
        interface Made {
            String of(String now) throws RpcException;
        }

        /** {@code text} whatever is there; empty removes the file (its history stays). */
        static Text whole(String text) throws RpcException {
            int bytes = bytes(text);
            if (bytes > MAX_BYTES) throw RpcException.badRequest("text: " + bytes + " bytes; a file holds at most " + MAX_BYTES + " (split it into files)");
            return new Text(text.isEmpty() ? "remove" : "write", text.isEmpty() ? "removed" : "written", now -> text);
        }

        /** {@code text} at the end of what is there, as it is, or a file begun with it. */
        static Text more(String path, String text) {
            return new Text("append", "appended", now -> {
                if ((long) bytes(now) + bytes(text) > MAX_BYTES) {
                    throw RpcException.badRequest(path + " has " + bytes(now) + " bytes and a file holds at most " + MAX_BYTES
                            + ": not added; go on in another file, or write this one shorter");
                }
                return now + text;
            });
        }

        boolean whole() {
            return action.equals("write") || action.equals("remove");
        }

        private static int bytes(String text) {
            return text.getBytes(StandardCharsets.UTF_8).length;
        }
    }

    /** Writes {@code change} with the metadata given; a text that ends empty removes the file. */
    private JsonObject write(Args a, String path, FileAccess.Who who, Text change) throws IOException, RpcException {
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
        boolean grant = ua.zentix.almighty.policy.Grants.isGrant(path);
        if (grant && (readers != null || writers != null || subject != null)) {
            throw RpcException.badRequest("A grant's readers and writers are fixed: its grantor, its grantee and the owner");
        }
        if (grant && !change.whole()) throw RpcException.badRequest("A grant is written whole");
        List<FileAccess.Name> readBy = named(readers, who), writtenBy = named(writers, who);
        FileAccess.Name about = subject == null || subject.isEmpty() ? null : FileAccess.Name.person(subject, known, who);
        FileAccess.Meta meta, next;
        String version, text = null;
        boolean removed, metaChanged;
        DocumentStore.Result r;
        DocumentStore store = store(path);
        // Asked before the lock, which the server thread may wait for: a count walks both trees.
        boolean full = !change.action().equals("remove") && !store.holds(doc(path)) && full();
        synchronized (lock) {
            FileAccess.Meta was = standing(path);
            meta = meta(path);
            String now = store.read(doc(path));
            boolean exists = !now.isEmpty();
            if (grant) {
                if (!FileAccess.mayWriteGrant(who, was)) throw grantRefusal(was);
                text = change.made().of(now);
                if (!text.isEmpty()) {
                    // The grantor is whoever writes it (from the request), never a name in the text; the console names one.
                    var written = consent(text, who);
                    if (!path.startsWith(ua.zentix.almighty.policy.Grants.DIR + written.grantor().toLowerCase(Locale.ROOT) + "/")) {
                        throw RpcException.badRequest("A grant is filed under its grantor's folder: " + ua.zentix.almighty.policy.Grants.DIR
                                + written.grantor().toLowerCase(Locale.ROOT) + "/<name>.json (or " + ua.zentix.almighty.policy.Grants.DIR + "<name>.json)");
                    }
                    text = written.text();
                    // The grantor by the id the grant itself carries, also when the console writes it for them.
                    FileAccess.Who grantor = new FileAccess.Who(false, null, null, written.grantor(), false,
                            ua.zentix.almighty.policy.Grants.parse(path, text).grantorId(), false);
                    readBy = named(List.of(written.grantor(), ua.zentix.almighty.scope.ScopePaths.root(written.grantee()), FileAccess.OWNER), grantor);
                    writtenBy = named(List.of(written.grantor(), FileAccess.OWNER), grantor);
                    about = FileAccess.Name.person(written.grantor(), known, grantor);
                }
            } else if (was != null && !FileAccess.mayWrite(who, was) || !mayRead(who, path, was)) {
                throw new RpcException(403, "policy", path + " is not yours to write (its readers and writers say who may)")
                        .detail("who_can_allow", "its writers, or the owner by purging it");
            }
            if (base != null) {
                String have = version(now);
                boolean same = base.equals(NEW) ? !exists : exists && base.length() >= 6 && DocumentStore.sha(now).startsWith(base);
                if (!same) {
                    // A grant may be written over by a later holder of the name, who does not read it.
                    throw mayRead(who, path, was) ? changed(path, base, now) : RpcException.conflict(path + " changed since version " + base + ": not written");
                }
            }
            if (!grant) text = change.made().of(now);
            int bytes = Text.bytes(text);
            if (bytes > MAX_BYTES) throw RpcException.badRequest(path + " would have " + bytes + " bytes; a file holds at most " + MAX_BYTES + ": not written");
            String why = check(path, text);
            if (why != null) throw RpcException.badRequest(why);
            if (!exists && full) {
                int max = maxFiles.getAsInt();
                throw new RpcException(429, "limit", "The game masters already keep " + max + " files ([defaults] max_files in policy.toml, the owner's): "
                        + "merge or remove some first").detail("limit", new JsonPrimitive(max));
            }
            if (!grant && about != null && was != null) {
                for (FileAccess.Name n : was.names()) if (n.person() != null) about = about.over(n);
            }
            if (!grant && subject != null && was != null && !mayChangeSubject(who, was, about)) {
                String may = was.subject() != null ? whose(was.subject(), who) + " (with for)" : was.createdBy() != null ? "its creator, " + was.createdBy().name() : null;
                throw new RpcException(403, "policy", "subject: its subject may erase " + path + ", so whom it is about is changed only by "
                        + (may == null ? "" : may + ", or ") + "the owner").detail("who_can_allow", (may == null ? "" : may + ", or ") + "the owner");
            }
            next = was;
            if (grant && about != null) {
                // A grant's file is its grantor's: readers and writers fixed each write (a rewrite by the owner hands it over).
                next = new FileAccess.Meta(readBy, writtenBy, about, new FileAccess.Name("person:" + about.name()),
                        was != null && FileAccess.Name.samePerson(about, was.subject()) ? was.created() : Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(), null, null);
            } else if (was != null && !exists && !text.isEmpty()) {
                next = letIn(given(over(was, who), readBy, writtenBy, subject != null ? about : was.subject()), who, readBy != null, writtenBy != null);
                FileAccess.Name meant = subject != null ? about : about(path) == null ? null : FileAccess.Name.person(about(path), known, who);
                if (readBy != null && next.createdBy() == null && next.subject() != null && !FileAccess.Name.samePerson(next.subject(), meant)) {
                    throw new RpcException(403, "policy", "Earlier versions of " + path + " are about " + whose(next.subject(), who)
                            + ", who would read this text too: give the file another name, or say subject: \"" + next.subject().name() + "\"")
                            .detail("who_can_allow", "the owner by purging it");
                }
            } else if (was != null) {
                next = letIn(given(was, readBy, writtenBy, subject != null ? about : was.subject()), who, readBy != null, writtenBy != null);
            } else if (!text.isEmpty()) {
                // A new file records who made it, when, and (under memory/<person>/) whom it is about.
                if (subject == null && about(path) != null) about = FileAccess.Name.person(about(path), known, who);
                next = new FileAccess.Meta(readBy, writtenBy, about, new FileAccess.Name(who.principal(), who.mindId(), null),
                        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString(), null, null);
            }
            if (!grant && next != null && next.subject() != null && !text.isEmpty() && !text.equals(now) && !who.server()
                    && !FileAccess.subject(who, next) && next.subject().passedOn(known, who)) {
                // What is learned of the player who has the name now would be the earlier one's to read and erase.
                String name = next.subject().name();
                throw RpcException.conflict(path + " is about " + whose(next.subject(), who) + ": not written; what you know of the "
                        + name + " of now goes into another file (in memory/" + name.toLowerCase(Locale.ROOT) + "/ under another name)");
            }
            if (next != null && !text.isEmpty() && !text.equals(now)) next = next.of(ofWorld(path) ? null : here(), who.acting());
            try {
                metaChanged = next != null && !next.equals(meta) && (meta != null || exists || !text.isEmpty());
                r = land(store, path, text, base == null && change.whole() ? null : DocumentStore.sha(now), metaChanged ? next.json().toString() : null, null);
            } catch (DocumentStore.Invalid e) {
                throw RpcException.badRequest(e.getMessage());
            } catch (DocumentStore.Conflict e) {
                throw RpcException.conflict(e.getMessage()).detail("version", version(store.read(doc(path))));
            }
            removed = text.isEmpty();
            if (!exists && !removed) counted.updateAndGet(n -> n < 0 ? n : n + 1);
            version = removed ? NEW : r.after().substring(0, VERSION_CHARS);
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", !r.changed() && !metaChanged ? "unchanged" : removed ? "removed" : change.done());
        if (change.action().equals("append")) out.addProperty("chars", text.length());
        out.addProperty("version", version);
        if (next != null && next.restricted()) out.addProperty("private", true);
        // Its subject reads it, private or not: also one it has from earlier texts.
        if (next != null && next.subject() != null) out.addProperty("subject", next.subject().name());
        if (r.changed() || metaChanged) announce(path, removed ? "remove" : change.action(), version, who, next);
        return out;
    }

    /**
     * A grant is filed under its grantor's folder, {@code rights/grants/<grantor>/<name>.json}, so one join button
     * sent to many people gives each their own file: a person's {@code rights/grants/<name>.json} is theirs
     * ({@link FileAccess.Who#person}); the console's write names the grantor in its text. Any other path as given.
     */
    private static String grantPath(String path, String action, Args a, FileAccess.Who who) {
        if (!ua.zentix.almighty.policy.Grants.isGrant(path) || path.indexOf('/', ua.zentix.almighty.policy.Grants.DIR.length()) >= 0) return path;
        String grantor = who.person();
        if (grantor == null && action.equals("write") && a.raw().get("text") instanceof JsonPrimitive t) {
            try {
                grantor = com.google.gson.JsonParser.parseString(t.getAsString()).getAsJsonObject().get("grantor").getAsString();
            } catch (RuntimeException e) {
                grantor = null;
            }
        }
        if (grantor == null || !grantor.matches("[A-Za-z0-9_]{1,16}")) return path;
        return ua.zentix.almighty.policy.Grants.DIR + grantor.toLowerCase(Locale.ROOT) + "/" + path.substring(ua.zentix.almighty.policy.Grants.DIR.length());
    }

    /** Whether {@code who} may change {@code path} now: a grant's own rule ({@link FileAccess#mayWriteGrant}), else its writers. */
    private static boolean writable(FileAccess.Who who, String path, FileAccess.Meta meta) {
        return ua.zentix.almighty.policy.Grants.isGrant(path) ? FileAccess.mayWriteGrant(who, meta) : FileAccess.mayWrite(who, meta);
    }

    private static RpcException grantRefusal(FileAccess.Meta meta) {
        String grantor = meta != null && meta.subject() != null ? meta.subject().name() : null;
        JsonArray who = new JsonArray();
        if (grantor != null) who.add(grantor);
        who.add("the owner");
        return new RpcException(403, "policy", "A grant is written, changed or removed only by the person who grants it, by their own click "
                + "(a button whose call writes it), or by the owner; never on someone's words" + (grantor != null ? " (" + grantor + " can)" : ""))
                .detail("who_can_allow", who);
    }

    /** A grant's text as stored, its grantor the writer: the person whose own click this is, or the one the console names. */
    private ua.zentix.almighty.policy.Grants.Written consent(String text, FileAccess.Who who) throws RpcException {
        long now = System.currentTimeMillis();
        if (who.person() != null && who.personId() != null) return ua.zentix.almighty.policy.Grants.normalize(text, who.person(), who.personId(), now, minds);
        // The console or an in-process call (the owner): it names the grantor in the text.
        String name;
        java.util.UUID id;
        try {
            JsonObject o = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
            name = o.get("grantor").getAsString();
            if (!name.matches("[A-Za-z0-9_]{1,16}")) throw new IllegalArgumentException("name");
            id = java.util.UUID.fromString(o.get("grantor_id").getAsString());
        } catch (RuntimeException e) {
            throw RpcException.badRequest("A grant the console writes names its grantor and grantor_id (their UUID)");
        }
        return ua.zentix.almighty.policy.Grants.normalize(text, name, id, now, minds);
    }

    /** Why a text cannot be this file, or null: a skill needs its front matter (name and description). */
    static String check(String path, String text) {
        if (path.startsWith("rules/") && path.endsWith(".json") && !text.isEmpty()) {
            return path + ": a file here never becomes a rule. rule {action: \"add\", name, on, then, persist} makes one: persist true keeps it with this"
                    + " world, \"server\" on every map (a rule's text to read later: another folder, such as notes/)";
        }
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
        FileAccess.Meta next;
        DocumentStore store = store(path);
        synchronized (lock) {
            FileAccess.Meta meta = standing(path);
            if (!mayRead(who, path, meta)) throw RpcException.notFound("No " + path + " (or not yours)");
            if (ua.zentix.almighty.policy.Grants.isGrant(path) && !FileAccess.mayWriteGrant(who, meta)) throw grantRefusal(meta);
            if (!writable(who, path, meta)) throw new RpcException(403, "policy", path + " is not yours to write (its readers and writers say who may)");
            try {
                List<Path> earlier = store.history(doc(path));
                String beside = earlier.isEmpty() ? null : store.beside(doc(path), earlier.getLast());
                if (!earlier.isEmpty() && !couldRead(who, path, beside)) {
                    throw new RpcException(403, "policy", "The version before was not yours to read: one of its readers of then puts it back")
                            .detail("who_can_allow", "its readers of then, or the owner's console");
                }
                FileAccess.Meta then = FileAccess.Meta.parse(beside);
                r = store.undo(doc(path));
                counted.set(-1);
                // The earlier text comes back with its own world and for whom it was written; its readers and writers stay
                // as they are now.
                next = meta == null ? null : meta.of(then == null ? null : then.world(), then == null ? null : then.writtenFor());
                if (r != null && next != null && !next.equals(meta(path))) land(store, path, null, r.after(), next.json().toString(), null);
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
        announce(path, "undo", version, who, next);
        return out;
    }

    private JsonElement purge(String path, FileAccess.Who who) throws IOException, RpcException {
        FileAccess.Meta meta;
        boolean any;
        DocumentStore store = store(path);
        synchronized (lock) {
            meta = standing(path);
            boolean may = FileAccess.mayPurge(who, meta);
            if (meta == null || !may && !mayRead(who, path, meta)) {
                if (unmoved) throw RpcException.conflict("No " + path + " (or not yours to read): nothing erased. " + unmoved());
                throw RpcException.notFound("No " + path + " (or not yours to read)");
            }
            if (!may) {
                throw new RpcException(403, "policy", path + " is purged only by its subject" + (meta.subject() != null
                        ? " (" + whose(meta.subject(), who) + ", with for)" : "") + " or the owner").detail("who_can_allow", "the owner");
            }
            any = store.purge(doc(path));
            any |= store.purge(metaDoc(path));
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", any ? "purged" : "nothing to purge");
        out.addProperty("undoable", "none");
        if (unmoved) out.addProperty("note", unmoved());
        announce(path, "purge", NEW, who, meta);
        return out;
    }

    private JsonElement history(String path, FileAccess.Who who) throws IOException, RpcException {
        synchronized (lock) {
            FileAccess.Meta meta = standing(path);
            if (!mayRead(who, path, meta)) throw RpcException.notFound("No " + path + " (or not yours to read)");
            List<Path> readable = new ArrayList<>();
            for (Path e : store(path).history(doc(path))) if (couldRead(who, path, store(path).beside(doc(path), e))) readable.add(e);
            return history(store(path), doc(path), path, readable);
        }
    }

    public static JsonElement history(DocumentStore st, String doc, String path, List<Path> h) throws IOException, RpcException {
        String now = st.read(doc);
        if (h.isEmpty() && now.isEmpty()) throw RpcException.notFound("No " + path);
        JsonArray versions = new JsonArray();
        for (int i = h.size() - 1; i >= 0; i--) {
            Path e = h.get(i);
            DocumentStore.Version then = DocumentStore.version(e);
            JsonObject v = new JsonObject();
            v.addProperty("version", then.chars() == 0 ? NEW : then.sha().substring(0, VERSION_CHARS));
            String stamp = e.getFileName().toString();
            stamp = stamp.substring(0, stamp.indexOf('.'));
            if (stamp.matches("\\d{1,15}")) v.addProperty("replaced", Instant.ofEpochMilli(Long.parseLong(stamp)).truncatedTo(ChronoUnit.SECONDS).toString());
            v.addProperty("chars", then.chars());
            versions.add(v);
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("version", version(now));
        out.add("earlier", versions);
        return out;
    }

    /** Files of the tree under {@code folder} (relative paths), sorted; histories and metadata are never files. */
    private List<String> files(String folder) throws IOException {
        List<String> out = new ArrayList<>();
        for (DocumentStore part : List.of(server, world)) {
            Path dir = part.file(DIR);
            DocumentStore.walk(folder.isEmpty() ? dir : dir.resolve(folder), f -> {
                String p = dir.relativize(f).toString().replace('\\', '/');
                if (treePath(p) && store(p) == part) out.add(p);
            }, history -> {});
        }
        out.sort(null);
        return out;
    }

    private static boolean treePath(String rel) {
        for (String s : rel.split("/")) if (s.endsWith(".history") || !SEGMENT.matcher(s).matches()) return false;
        return !HALF.matcher(rel).find();
    }

    /**
     * Whether the tree holds as many files as it may. Counted by a walk once, then the files written since are added, not on
     * the tick of every rule that makes one (14 ms beside 2,000 files), and again after an undo or an import; a refusal rests on a new count, since some have gone.
     */
    private boolean full() throws IOException {
        int max = maxFiles.getAsInt();
        if (counted.get() < 0 || counted.get() >= max) counted.set(files("").size());
        return counted.get() >= max;
    }

    /** The first line a list shows: a note's description, else its first non-empty line. */
    static String first(String text) {
        String d = Frontmatter.parse(text).description();
        return ua.zentix.almighty.platform.PlainText.clip(ua.zentix.almighty.platform.PlainText.noControls(d).strip(), 120);
    }

    private JsonElement list(String folder, FileAccess.Who who, List<Manual> manual) throws IOException, RpcException {
        JsonArray out = new JsonArray();
        int more = 0;
        // The owner's tables first at the root (one line each), then the manual, then the tree.
        if (folder.isEmpty() && tables != null) {
            for (JsonElement t : FileTables.list(tables, "")) {
                if (!who.server() && hide.hidden(who, t.getAsJsonObject().get("path").getAsString())) continue;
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
            Held held = held(p);
            FileAccess.Meta meta = held.meta();
            if (!mayRead(who, p, meta)) continue;
            if (out.size() >= MAX_LISTED) {
                more++;
                continue;
            }
            String text = held.text();
            if (text.isEmpty()) continue;   // removed since it was found
            JsonObject f = new JsonObject();
            f.addProperty("path", p);
            f.addProperty("first", first(text));
            f.addProperty("version", version(text));
            if (meta != null && meta.restricted()) f.addProperty("private", true);
            if (FileAccess.subject(who, meta)) f.addProperty("subject", who.person());
            String other = elsewhere(meta);
            if (other != null) f.addProperty("world", other);
            out.add(f);
        }
        JsonObject res = new JsonObject();
        int removed = 0;
        // A removed file about a person keeps its versions: listed to whoever may purge it, so "forget everything" finds it.
        for (DocumentStore part : List.of(server, world)) {
            for (String d : part.removed(doc(folder))) {
                String p = d.substring(DIR.length() + 1);
                FileAccess.Meta meta = held(p).meta();
                if (store(p) != part || meta == null || meta.subject() == null || !FileAccess.mayPurge(who, meta)
                        || !who.server() && hide.hidden(who, p)) continue;
                if (out.size() >= MAX_LISTED) {
                    more++;
                    removed++;
                    continue;
                }
                JsonObject f = new JsonObject();
                f.addProperty("path", p);
                f.addProperty("removed", true);
                f.addProperty("first", "removed; its earlier versions are kept until it is purged");
                out.add(f);
            }
        }
        res.addProperty("path", folder);
        res.add("files", out);
        if (more > 0) res.addProperty("more", more + " more" + (removed > 0 ? " (" + removed + " of them removed files about people, kept until purged)" : "")
                + ": list a narrower folder or search");
        if (unmoved) res.addProperty("note", unmoved());
        if (folder.isEmpty()) {
            res.addProperty("folders", "notes/ (how-tos; notes/almighty/ is the mod's manual), skills/<name>.md, memory/<person>/, "
                    + "any other folder: the server's, kept on every map; games/<name>/, world/ (facts about places): this world's; catalog/<kind> (what is installed: search it); logs/ (the server's log and the audit: read-only, searched by name); the owner's tables, every setting of the mod: "
                    + String.join(", ", TABLE_FILES_SHOWN) + ", " + String.join(", ", TABLE_DIRS) + " (search finds a key in them)");
        }
        return res;
    }

    static String[] words(String query) {
        return query.toLowerCase(Locale.ROOT).split("\\s+");
    }

    /**
     * Everything {@code list} shows this reader, searched: the owner's tables it may read first ({@code tableHits},
     * read on the bridge thread by {@link FileTables#search}), then the manual, then the game masters' files, so "search,
     * else list" never answers a false "nowhere".
     */
    private JsonElement search(String folder, String query, FileAccess.Who who, List<Manual> manual, FileTables.Found tableHits) throws IOException {
        String[] words = words(query);
        List<JsonObject> others = new java.util.ArrayList<>();
        int more = tableHits.more();
        Set<String> seen = new java.util.HashSet<>();
        for (Manual m : manual) {
            if (!m.path().startsWith(folder)) continue;
            seen.add(m.path());
            JsonObject hit = hit(m.path(), m.text(), words);
            if (hit == null) continue;
            if (others.size() < MAX_FOUND) others.add(hit);
            else more++;
        }
        for (String p : files(folder)) {
            if (seen.contains(p)) continue;
            Held held = held(p);
            FileAccess.Meta meta = held.meta();
            if (!mayRead(who, p, meta)) continue;
            JsonObject hit = hit(p, held.text(), words);
            if (hit == null) continue;
            String other = elsewhere(meta);
            if (other != null) hit.addProperty("world", other);
            if (others.size() < MAX_FOUND) others.add(hit);
            else more++;
        }
        // The owner's tables first, but a broad word never lets them crowd out the manual and the tree: they get at
        // least half the answer, and all of what the others leave.
        List<JsonObject> tables = tableHits.hits();
        int room = Math.min(tables.size(), Math.max(MAX_FOUND / 2, MAX_FOUND - others.size()));
        List<JsonObject> hits = new java.util.ArrayList<>(tables.subList(0, room));
        more += tables.size() - room;
        for (JsonObject h : others) {
            if (hits.size() < MAX_FOUND) hits.add(h);
            else more++;
        }
        return found(query, hits, more);
    }

    static JsonObject found(String query, List<JsonObject> hits, int more) {
        JsonArray found = new JsonArray();
        hits.forEach(found::add);
        JsonObject out = new JsonObject();
        out.addProperty("query", query);
        out.add("files", found);
        if (more > 0) out.addProperty("more", more + " more: add words or search a narrower folder");
        return out;
    }

    /** A search hit: every word in the path or the text; with the first line holding a word. */
    static JsonObject hit(String path, String text, String[] words) {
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
}
