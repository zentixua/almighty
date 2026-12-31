package ua.zentix.almighty.client.program;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.IOException;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Files on their way from programs here to the server ({@code media.put}), as {@link MediaFiles} are the other way: each is
 * offered, then the server asks for its parts one after the other and says at last what it wrote, or why not. Any thread.
 */
public final class MediaPuts {
    /** How long the server may be silent about one: it takes a few at a time, each for up to four and a half minutes, and lets the others wait. */
    static final long WAIT_MS = 300_000;

    private static final class Put {
        final String path;
        final byte[] bytes;
        final CompletableFuture<Object> done = new CompletableFuture<>();
        long heard = System.currentTimeMillis();

        Put(String path, byte[] bytes) {
            this.path = path;
            this.bytes = bytes;
        }
    }

    private static final Map<Long, Put> PUTS = new LinkedHashMap<>();
    private static long ids;

    private MediaPuts() {}

    /** Offers {@code bytes} as {@code path}, on behalf of {@code whose} ({@link Box.Out#whose}); what the server wrote. A cancelled one is let go. */
    static synchronized CompletableFuture<Object> put(JsonObject whose, String path, byte[] bytes, @Nullable JsonArray readers) {
        Put put = new Put(path, bytes);
        long id = ++ids;
        PUTS.put(id, put);
        put.done.whenComplete((v, e) -> {
            synchronized (MediaPuts.class) {
                PUTS.remove(id);
            }
        });
        JsonObject o = whose.deepCopy();
        o.addProperty("id", id);
        o.addProperty("path", path);
        o.addProperty("size", bytes.length);
        if (readers != null) o.add("readers", readers);
        MediaFiles.say(UiProtocol.emit(UiProtocol.MEDIA_PUT, o));
        return put.done;
    }

    /** The server's {@code media.want} or {@code media.done}. */
    public static void receive(UiProtocol.Message m) {
        long id = (long) m.number("id", -1);
        Put put;
        synchronized (MediaPuts.class) {
            put = PUTS.get(id);
            if (put != null) put.heard = System.currentTimeMillis();
        }
        if (m.type().equals(UiProtocol.MEDIA_WANT)) {
            // Off the game's thread: a part is a good hundred thousand letters.
            CompletableFuture.runAsync(() -> MediaFiles.say(part(id, put, m.number("at", -1), m.number("most", 0))));
        } else if (put != null) {
            JsonObject file = m.object("file");
            if (file != null) put.done.complete(plain(file));
            else put.done.completeExceptionally(new IOException(put.path + " was not put: " + (m.string("error") == null ? "the server's answer is not understood" : m.string("error"))));
        }
    }

    private static String part(long id, Put put, double from, double most) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        if (put == null || !(from >= 0 && from < put.bytes.length && most >= 1)) {
            o.addProperty("error", "gone");
        } else {
            int at = (int) from, to = (int) Math.min(put.bytes.length, at + Math.min(most, UiProtocol.UP_PART));
            o.addProperty("at", at);
            o.addProperty("data", Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(put.bytes, at, to)));
        }
        return UiProtocol.emit(UiProtocol.MEDIA_DATA, o);
    }

    /** What the server says of the file, as a program gets values: texts and numbers. */
    private static Map<String, Object> plain(JsonObject file) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : file.entrySet()) {
            if (e.getValue().isJsonPrimitive()) out.put(e.getKey(), e.getValue().getAsJsonPrimitive().isNumber() ? (Object) e.getValue().getAsDouble() : e.getValue().getAsString());
        }
        return out;
    }

    /** Client tick: a server that says nothing about one is not waited for any longer. */
    public static void tick() {
        long now = System.currentTimeMillis();
        for (Put put : open()) {
            if (now - put.heard > WAIT_MS) put.done.completeExceptionally(new IOException(put.path + " was not put: the server did not answer in " + WAIT_MS / 1000 + " s"));
        }
    }

    /** The connection is gone, and every file on its way with it. */
    public static void left() {
        for (Put put : open()) put.done.completeExceptionally(new IOException("the connection is gone"));
    }

    private static synchronized List<Put> open() {
        return PUTS.isEmpty() ? List.of() : List.copyOf(PUTS.values());
    }
}
