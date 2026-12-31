package ua.zentix.almighty.documents;

import com.google.common.hash.Hashing;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.AtomicFiles;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.web.Fetch;
import ua.zentix.almighty.web.resource.Pictures;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Pictures and other data that pages, programs and resource packs use by name: the files of the tree under {@code media/}
 * ({@link FileTree}). As with resource packs ({@code packs/Packs}), the bytes lie apart, immutable and named by their
 * SHA-256 ({@code <world>/almighty/media/<sha256>}); the file's own text is a line of JSON that names them and says what
 * they are. So a read never carries the bytes, and readers, history, undo, purge and export are those of any file.
 */
public final class Media {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    public static final String DIR = "media/";
    /** One file: as much as a page reads of one address ({@code web/loader/Loader}); as base64 it still fits one call. */
    public static final int MAX_BYTES = 8 << 20;
    /** All of them with their kept versions, on the world's disk; what no version names any more goes first. */
    static final long MAX_ALL = 512L << 20;
    /** A picture's address is often answered by a redirect or two (a store, then its delivery network). */
    private static final Fetch.Limits WEB = new Fetch.Limits(MAX_BYTES, Duration.ofSeconds(20), 4);
    private static final Set<String> PICTURES = Set.of("png", "jpg", "jpeg", "gif", "webp", "bmp");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");

    /** Refuses a call that may not read a web address. */
    public interface Web {
        void require(Args a) throws RpcException;
    }

    /** What {@code {url}} or {@code {base64}} gave and, of the first, from where; {@code by}: the client that sent it, null for none. */
    public record Given(byte[] bytes, String from, Sender by) {
        Given(byte[] bytes, String from) {
            this(bytes, from, null);
        }
    }

    /** The player whose client handed a file up, and the program there that did ({@code program} null: one run once). */
    public record Sender(UUID id, String player, String program) {
        /** Whether this file's text says that this player's client put it there. */
        boolean put(JsonObject line) {
            return id.toString().equals(JsonFields.string(line, PLAYER_ID));
        }
    }

    /** The field of a file's text that names the account its bytes came from. */
    private static final String PLAYER_ID = "player_id";
    /** A write's {@code text} for bytes that came from a client: the ticket {@link #arrived} gave. */
    public static final String ARRIVED = "arrived";
    /** What players' clients hand up may take of {@link #MAX_ALL}, kept versions included: each, and all of them. The rest stays the game master's, whatever clients do. */
    static final long MAX_PLAYER = 64L << 20, MAX_PLAYERS = 256L << 20;
    /** Names under {@link #DIR} that one player's client may fill: files are counted ({@code max_files}). */
    static final int MAX_NAMES = 64;
    /** Contents kept of one player's client, and of all: however small, each is some files, read again with every one that comes. */
    static final int MAX_KEPT = 256, MAX_KEPT_ALL = 1024;

    /** The bytes a file's text names. */
    public record Named(String sha, int bytes) {}

    private final Path dir, texts;
    private final Web web;
    private final BooleanSupplier serverThread;
    private final AtomicBoolean sweeping = new AtomicBoolean();
    /** Bytes stored for a text that is not written yet. */
    private final List<String> landing = new ArrayList<>();
    /** Bytes from a client on their way into a write, by ticket. */
    private final Map<String, Given> arrived = new ConcurrentHashMap<>();

    /** {@code world}: {@code <world>/almighty}; {@code serverThread}: whether this is the server's thread, which waits for no disk or web of these. */
    public Media(Path world, Web web, BooleanSupplier serverThread) {
        this.serverThread = serverThread;
        this.dir = world.resolve(DIR);
        this.texts = world.resolve(FileTree.DIR).resolve(DIR);
        this.web = web;
    }

    void offTheTick(String path) throws RpcException {
        if (serverThread.getAsBoolean()) {
            throw RpcException.badRequest(path + ": a file under " + DIR + " is written and read off the server thread, never in a rule's then or in gm.sync:"
                    + " what a rule changes goes into the program's data (client/<name>), anything else into a file call of yours");
        }
    }

    // ---- writing ------------------------------------------------------------------------------------------------------

    /** Holds what a client handed up for the one write that names the ticket; {@link #gone} lets it go. A ticket cannot be guessed: no caller can say in its place whose bytes they are. */
    public String arrived(Given given) {
        String ticket = UUID.randomUUID().toString();
        arrived.put(ticket, given);
        return ticket;
    }

    public void gone(String ticket) {
        arrived.remove(ticket);
    }

    /** The bytes an object stands for: {@code {url}} (the server reads it now) or {@code {base64}}; {@code what} it is for, in a refusal. */
    public Given given(Args a, String what, JsonObject o) throws RpcException {
        String url = JsonFields.string(o, "url");
        if (url == null || o.size() != 1) return new Given(base64(what, o), null);
        web.require(a);
        offTheTick(what);
        Fetch.Page page;
        try {
            page = Fetch.get(url, "*/*", WEB);
        } catch (Fetch.Refused e) {
            throw RpcException.badRequest(what + ": " + url + " was not read: " + e.getMessage());
        }
        if (page.status() != 200) throw RpcException.badRequest(what + ": " + url + " answered HTTP " + page.status());
        return new Given(page.body(), url);
    }

    public static byte[] base64(String what, JsonObject o) throws RpcException {
        String text = JsonFields.string(o, "base64");
        if (text == null || o.size() != 1) throw RpcException.badRequest(what + ": a text, {\"url\": \"https://...\"} or {\"base64\": \"...\"}");
        try {
            return java.util.Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest(what + ": base64");
        }
    }

    /** Writes the line of JSON as the file's text ({@link FileTree}): its rights, its history. */
    interface Landing {
        JsonObject write(String text) throws IOException, RpcException;
    }

    /** What a call's {@code text} stands for; null for an empty one, which removes the file. */
    Given given(Args a, String path) throws RpcException {
        if (a.raw().get("text") instanceof JsonObject o) {
            Given up = JsonFields.string(o, ARRIVED) == null ? null : arrived.get(JsonFields.string(o, ARRIVED));
            return up != null ? up : given(a, path, o);
        }
        String text = a.string("text");
        return text.isEmpty() ? null : new Given(text.getBytes(StandardCharsets.UTF_8), null);
    }

    /** Keeps the bytes, writes their line and answers what they are. */
    JsonObject put(String path, Given given, Landing file) throws IOException, RpcException {
        offTheTick(path);
        byte[] bytes = given.bytes();
        JsonObject what = describe(path, bytes);
        if (given.from() != null) what.addProperty("from", given.from());
        if (given.by() != null) {
            what.addProperty("player", given.by().player());
            if (given.by().program() != null) what.addProperty("program", given.by().program());
        }
        String sha = Hashing.sha256().hashBytes(bytes).toString();
        JsonObject line = what.deepCopy();
        line.addProperty("sha256", sha);
        if (given.by() != null) {
            line.addProperty(PLAYER_ID, given.by().id().toString());
            fits(path, given.by(), sha, bytes.length);
        }
        store(sha, bytes);
        try {
            JsonObject out = file.write(line.toString());
            // Only now: one that is refused costs no version.
            if (given.by() != null) trim(given.by().id().toString());
            what.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
            return out;
        } finally {
            synchronized (this) {
                landing.remove(sha);
            }
        }
    }

    /** What the bytes are; refused when the name says a picture and they are none (an address often answers with a web page). */
    static JsonObject describe(String path, byte[] bytes) throws RpcException {
        if (bytes.length == 0) throw RpcException.badRequest(path + ": nothing came, 0 bytes");
        if (bytes.length > MAX_BYTES) throw RpcException.badRequest(path + ": " + bytes.length + " bytes; a file under " + DIR + " holds at most " + (MAX_BYTES >> 20) + " MB");
        Picture p = Picture.of(bytes);
        String words = p != null ? null : words(bytes);
        if (p == null && PICTURES.contains(path.substring(path.lastIndexOf('.') + 1))) {
            throw RpcException.badRequest(path + ": not a picture (png, jpg, gif, webp, bmp)" + (words == null ? "" : ", but a text that begins: "
                    + PlainText.clip(words.strip().replaceAll("\\s+", " "), 80)));
        }
        JsonObject o = new JsonObject();
        o.addProperty("kind", p != null ? p.kind() : words != null ? "text" : "data");
        if (p != null) {
            o.addProperty("width", p.width());
            o.addProperty("height", p.height());
        }
        o.addProperty("bytes", bytes.length);
        if (p != null && (long) p.width() * p.height() > Pictures.MOST) o.addProperty("note", "over " + Pictures.MOST + " pixels: a page does not show it, take a smaller one");
        return o;
    }

    private static String words(byte[] bytes) {
        try {
            String words = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            // Zeros are letters too, and nobody's text: raw pixels, samples.
            return words.indexOf(0) < 0 ? words : null;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /** One content of one player's client; another's that is the same has a share and a history of its own. */
    private record Whose(String id, String sha) {}

    /** What names it: files now, and what is kept (versions, the journal's copies), the last of it when. */
    private static final class Up {
        final Set<String> files = new HashSet<>();
        final List<Path> kept = new ArrayList<>();
        long bytes, time;
    }

    /** Refuses what does not fit beside the files clients have there now; their earlier versions make room ({@link #trim}). */
    private synchronized void fits(String path, Sender by, String sha, long more) throws IOException, RpcException {
        String id = by.id().toString();
        long mine = more, all = more;
        Set<String> names = new HashSet<>();
        for (var e : ups().entrySet()) {
            Up u = e.getValue();
            boolean own = e.getKey().id().equals(id);
            if (own) names.addAll(u.files);
            // What this file holds now is an earlier version in a moment.
            if (own && e.getKey().sha().equals(sha) || u.files.stream().allMatch(path::equals)) continue;
            all += u.bytes;
            if (own) mine += u.bytes;
        }
        names.remove(path);
        if (names.size() >= MAX_NAMES) {
            throw new RpcException(429, "limit", MAX_NAMES + " files under " + DIR + " came from " + by.player() + "'s client already: put it under one of their names, or the game master removes some");
        }
        if (mine > MAX_PLAYER) throw full(by.player() + "'s client", MAX_PLAYER);
        if (all > MAX_PLAYERS) throw full("players' clients", MAX_PLAYERS);
    }

    private static RpcException full(String whose, long share) {
        return new RpcException(429, "limit", "The files under " + DIR + " that came from " + whose + " hold " + (share >> 20) + " MB already: the game master makes room by removing some");
    }

    /**
     * Past the share of this player's client its oldest earlier contents go, with every text that names them; past the share of
     * all clients the oldest of any. So a program that writes one picture again and again goes on, and no client fills the disk.
     */
    private synchronized void trim(String id) throws IOException {
        Map<Whose, Up> all = ups();
        trim(all.entrySet().stream().filter(e -> e.getKey().id().equals(id)).map(Map.Entry::getValue).toList(), MAX_PLAYER, MAX_KEPT);
        // Without those that just went.
        trim(all.values().stream().filter(u -> !u.kept.isEmpty() || !u.files.isEmpty()).toList(), MAX_PLAYERS, MAX_KEPT_ALL);
    }

    private void trim(List<Up> all, long share, int most) throws IOException {
        long bytes = all.stream().mapToLong(u -> u.bytes).sum();
        int count = all.size();
        for (Up u : all.stream().filter(u -> u.files.isEmpty()).sorted(java.util.Comparator.comparingLong(u -> u.time)).toList()) {
            if (bytes <= share && count <= most) return;
            for (Path f : u.kept) DocumentStore.at(texts.getParent().getParent()).forget(f);
            u.kept.clear();
            bytes -= u.bytes;
            count--;
        }
    }

    private Map<Whose, Up> ups() throws IOException {
        Map<Whose, Up> out = new java.util.HashMap<>();
        each((f, text) -> {
            if (!text.contains(PLAYER_ID)) return;
            try {
                String id = JsonFields.string(line(text), PLAYER_ID);
                Named named = named(text);
                if (id == null) return;
                Up u = out.computeIfAbsent(new Whose(id, named.sha()), k -> new Up());
                u.bytes = named.bytes();
                String path = texts.relativize(f).toString().replace('\\', '/');
                if (!path.contains(".history/")) {
                    u.files.add(DIR + path);
                    return;
                }
                u.kept.add(f);
                // An entry of the history is named by its time.
                String stamp = f.getFileName().toString().replaceFirst("\\..*", "");
                u.time = Math.max(u.time, stamp.matches("\\d{1,15}") ? Long.parseLong(stamp) : Files.getLastModifiedTime(f).toMillis());
            } catch (IOException | RuntimeException notOurs) {
                // Put there by hand, or gone meanwhile.
            }
        });
        return out;
    }

    private synchronized void store(String sha, byte[] bytes) throws IOException, RpcException {
        Path f = dir.resolve(sha);
        if (!Files.isRegularFile(f)) {
            if (size() + bytes.length > MAX_ALL) sweep();
            if (size() + bytes.length > MAX_ALL) {
                throw new RpcException(429, "limit", "The files under " + DIR + " and their kept versions hold " + (MAX_ALL >> 20) + " MB already: the owner, or the person a file is about, makes room with file {action: \"purge\"} (a removed file keeps its versions)");
            }
            AtomicFiles.write(f, bytes);
        }
        landing.add(sha);
    }

    private long size() throws IOException {
        long all = 0;
        for (Path f : stored()) all += Files.size(f);
        return all;
    }

    private List<Path> stored() throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(f -> SHA.matcher(f.getFileName().toString()).matches()).toList();
        }
    }

    /** Deletes the bytes no text names any more, neither a file's nor a version's kept of it. After a purge, and when the room is used up. */
    public synchronized void sweep() throws IOException {
        Set<String> named = new HashSet<>(landing);
        // Twice: an undo moves a text from the history to its file, perhaps past the first look.
        names(named);
        names(named);
        for (Path f : stored()) if (!named.contains(f.getFileName().toString())) Files.deleteIfExists(f);
    }

    /** A sweep soon, on a thread of its own: one for all that is purged until it begins. */
    public void sweepLater() {
        if (sweeping.getAndSet(true)) return;
        CompletableFuture.runAsync(() -> {
            sweeping.set(false);
            try {
                sweep();
            } catch (IOException e) {
                LOG.warn("Almighty: the bytes of purged files under {} are not deleted: {}", DIR, e.toString());
            }
        });
    }

    /** Adds every hash the texts name. */
    private void names(Set<String> into) throws IOException {
        each((f, text) -> {
            for (Matcher m = SHA.matcher(text); m.find(); ) into.add(m.group());
        });
    }

    private interface Text {
        void at(Path file, String text);
    }

    /** Every text kept of the files here, versions and metadata included; one that goes meanwhile is passed over. */
    private void each(Text found) throws IOException {
        if (Files.isDirectory(texts)) Files.walkFileTree(texts, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                try {
                    found.at(f, Files.readString(f, StandardCharsets.UTF_8));
                } catch (NoSuchFileException gone) {
                    // Its text is in its history or was purged.
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path f, IOException e) throws IOException {
                if (e instanceof NoSuchFileException) return FileVisitResult.CONTINUE;
                throw e;
            }
        });
    }

    // ---- reading ------------------------------------------------------------------------------------------------------

    /** What a file's text names; {@link IOException} for one that names nothing (put there by hand). */
    public static Named named(String text) throws IOException {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            String sha = o.get("sha256").getAsString();
            if (SHA.matcher(sha).matches()) return new Named(sha, o.get("bytes").getAsInt());
        } catch (RuntimeException e) {
            // Said below.
        }
        throw new IOException("its text was not written by file {action: \"write\"}");
    }

    private static JsonObject line(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    /** Whether this thread may read bytes ({@link #offTheTick}). */
    boolean reads() {
        return !serverThread.getAsBoolean();
    }

    /**
     * Whether a client may write over the file with this text (empty: none is there): one that came from the same player's.
     * The name of its program says nothing: any client that runs it could then replace what another player's sent.
     */
    static void over(String path, String now, Sender by) throws RpcException {
        boolean own = now.isEmpty();
        try {
            own = own || by.put(line(now));
        } catch (RuntimeException byHand) {
            // Nobody's client wrote that.
        }
        if (!own) throw new RpcException(403, "policy", path + " did not come from this player's client: what a client hands up never takes the place of another's file, put it under a name of its own (with the player's in it, when several players run the program)")
                .detail("who_can_allow", "whoever wrote it, by removing it");
    }

    /** The longer side of a picture as a read shows it, unless the call says another: a player's screen is readable at it, for some 750 tokens (a token is 28 x 28 pixels). */
    static final int SHOWN = 1008;
    /** The largest that can be asked for, and the most bytes of the PNG: what the models' interfaces take. */
    static final int MAX_SHOWN = 2048, MAX_PNG = 3_500_000;

    /**
     * What a read answers of a file here, beside its line: a picture as {@code png_base64}, its longer side {@code size} pixels
     * (0: the line alone), a text as the text itself with the line in {@code file}. Not on the server thread.
     */
    JsonObject shown(JsonObject read, Integer size) throws IOException {
        String text = read.get("text").getAsString();
        Named named;
        try {
            named = named(text);
        } catch (IOException byHand) {
            return read;
        }
        JsonObject line = line(text);
        String kind = JsonFields.string(line, "kind");
        boolean words = "text".equals(kind);
        if (words) {
            read.addProperty("text", new String(part(named, 0, MAX_BYTES), StandardCharsets.UTF_8));
            read.add("file", line);
        } else if (!"data".equals(kind) && (size == null || size > 0)) {
            try {
                Shown s = Shown.of(part(named, 0, MAX_BYTES), size == null ? SHOWN : size, size != null, MAX_PNG);
                read.addProperty("png_base64", java.util.Base64.getEncoder().encodeToString(s.png()));
                read.addProperty("shown", s.width() + "x" + s.height());
            } catch (RpcException e) {
                read.addProperty("not_shown", e.getMessage());
            } catch (LinkageError e) {
                read.addProperty("not_shown", "this server's Java cannot read pictures (no java.desktop): it needs a full Java runtime");
            }
        }
        // A client's word is its player's, in a picture as well.
        if (line.has(PLAYER_ID)) read.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted(words ? "text" : "picture"));
        return read;
    }

    /** The bytes a file names from {@code at} on, at most {@code most}. */
    public byte[] part(Named file, int at, int most) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(dir.resolve(file.sha()).toFile(), "r")) {
            byte[] out = new byte[Math.clamp(f.length() - at, 0, most)];
            f.seek(at);
            f.readFully(out);
            return out;
        }
    }
}
