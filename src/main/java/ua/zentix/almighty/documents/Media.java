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
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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

    /** What {@code {url}} or {@code {base64}} gave and, of the first, from where. */
    public record Given(byte[] bytes, String from) {}

    /** The bytes a file's text names. */
    public record Named(String sha, int bytes) {}

    private final Path dir, texts;
    private final Web web;
    private final BooleanSupplier serverThread;
    private final AtomicBoolean sweeping = new AtomicBoolean();
    /** Bytes stored for a text that is not written yet. */
    private final List<String> landing = new ArrayList<>();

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
        if (a.raw().get("text") instanceof JsonObject o) return given(a, path, o);
        String text = a.string("text");
        return text.isEmpty() ? null : new Given(text.getBytes(StandardCharsets.UTF_8), null);
    }

    /** Keeps the bytes, writes their line and answers what they are. */
    JsonObject put(String path, Given given, Landing file) throws IOException, RpcException {
        offTheTick(path);
        byte[] bytes = given.bytes();
        JsonObject what = describe(path, bytes);
        if (given.from() != null) what.addProperty("from", given.from());
        String sha = Hashing.sha256().hashBytes(bytes).toString();
        JsonObject line = what.deepCopy();
        line.addProperty("sha256", sha);
        store(sha, bytes);
        try {
            JsonObject out = file.write(line.toString());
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
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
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

    /** Adds every hash the texts name; one that goes meanwhile is passed over. */
    private void names(Set<String> into) throws IOException {
        if (Files.isDirectory(texts)) Files.walkFileTree(texts, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                try {
                    for (Matcher m = SHA.matcher(Files.readString(f, StandardCharsets.ISO_8859_1)); m.find(); ) into.add(m.group());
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
