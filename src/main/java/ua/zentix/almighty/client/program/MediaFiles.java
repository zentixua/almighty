package ua.zentix.almighty.client.program;

import com.google.gson.JsonObject;
import ua.zentix.almighty.ui.UiProtocol;
import ua.zentix.almighty.web.loader.Loader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The server's files under {@code media/} on this client: what pages name ({@link Loader}) and programs read ({@link MediaPart}).
 * Asked of the server alone, each once however often it is drawn, kept in memory by its hash and never written to disk, gone
 * with the connection. When the server says that one is another now, the new one is fetched first and then takes its place:
 * its address in a page gets a number, so the page's engine sees another picture. Any thread.
 */
public final class MediaFiles {
    /** Bytes kept, those used last; a page's pictures lie unpacked beside them ({@code web/resource/Pictures}). */
    static final int MAX_HELD = 64 << 20;
    /** The largest file: the server's own bound ({@code documents/Media}). */
    static final int MAX_BYTES = 8 << 20;
    /** Files on their way side by side; the others wait their turn. */
    static final int AT_ONCE = 4;
    /** How long the server may be silent about one it was asked for. */
    static final long WAIT_MS = 30_000;
    static final long AGAIN_MS = 5_000;

    /** One on its way. */
    private static final class Coming {
        final CompletableFuture<byte[]> done = new CompletableFuture<>();
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        String sha;
        boolean asked;
        /** Another one was written, or another program started, since it was asked for. */
        boolean changed, joined;
        /** The one held here is not this one any more: its bytes are asked for. */
        boolean fresh;
        long since;
    }

    /** Why one did not come, and until when it is not asked for again: a page asks at every frame. */
    private record Refused(IOException why, long until) {}

    /** Each file's hash as the server last said it, and how often it became another one. */
    private static final Map<String, String> SHAS = new HashMap<>();
    /** Those with readers: asked for anew once another program runs here, whose maker may not read them. */
    private static final Set<String> LIMITED = new HashSet<>();
    private static final Map<String, Integer> TURNS = new HashMap<>();
    private static final LinkedHashMap<String, byte[]> HELD = new LinkedHashMap<>(16, 0.75f, true);
    private static final Map<String, Coming> COMING = new LinkedHashMap<>();
    private static final Map<String, Refused> REFUSED = new HashMap<>();
    private static Consumer<String> send = m -> { };
    private static BooleanSupplier game = () -> false;
    private static Runnable changed = () -> { };

    private MediaFiles() {}

    /** {@code sender}: a whole message to the server; {@code gameThread}: whether this is the thread that may not wait; {@code redraw}: a file became another one. */
    public static void init(Consumer<String> sender, BooleanSupplier gameThread, Runnable redraw) {
        send = sender;
        game = gameThread;
        changed = redraw;
        Loader.media = new Loader.Media() {
            @Override
            public String address(String path) {
                synchronized (MediaFiles.class) {
                    Integer turn = TURNS.get(path);
                    return turn == null ? path : path + "#" + turn;
                }
            }

            @Override
            public byte[] now(String path) {
                CompletableFuture<byte[]> f = get(path);
                return f.isDone() && !f.isCompletedExceptionally() ? f.join() : null;
            }

            @Override
            public byte[] read(String path) throws IOException {
                CompletableFuture<byte[]> f = get(path);
                if (!f.isDone() && game.getAsBoolean()) throw new IOException(path + " is still on its way from the server");
                try {
                    return f.get();
                } catch (ExecutionException e) {
                    throw new IOException(e.getCause().getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted");
                }
            }
        };
    }

    /** To the server. */
    static void say(String message) {
        send.accept(message);
    }

    /** The bytes of this file; they fail with the server's reason. */
    static synchronized CompletableFuture<byte[]> get(String path) {
        byte[] held = HELD.get(SHAS.get(path));
        if (held != null) return CompletableFuture.completedFuture(held);
        Refused no = REFUSED.get(path);
        return no != null && System.currentTimeMillis() < no.until() ? CompletableFuture.failedFuture(no.why()) : fetch(path);
    }

    private static CompletableFuture<byte[]> fetch(String path) {
        Coming c = COMING.computeIfAbsent(path, k -> new Coming());
        next();
        return c.done;
    }

    private static void next() {
        int under = 0;
        for (var e : COMING.entrySet()) {
            if (!e.getValue().asked) ask(e.getKey(), e.getValue());
            if (++under == AT_ONCE) return;
        }
    }

    private static void ask(String path, Coming c) {
        c.asked = true;
        c.since = System.currentTimeMillis();
        JsonObject o = new JsonObject();
        o.addProperty("path", path);
        o.addProperty("at", c.data.size());
        if (!c.fresh && c.data.size() == 0 && HELD.containsKey(SHAS.get(path))) o.addProperty("have", SHAS.get(path));
        send.accept(UiProtocol.emit(UiProtocol.MEDIA_GET, o));
    }

    /** The server's {@code media.part} or {@code media.changed}. */
    public static void receive(UiProtocol.Message m) {
        String path = m.string("path");
        if (m.type().equals(UiProtocol.MEDIA_CHANGED)) {
            synchronized (MediaFiles.class) {
                REFUSED.clear();
                COMING.forEach((name, c) -> c.changed |= c.asked && (path == null || path.equals(name)));
                for (String known : new ArrayList<>(SHAS.keySet())) if (path == null || path.equals(known)) fetch(known);
            }
        } else if (path != null) {
            part(path, m);
        }
    }

    /** A program starts: what readers limit is the server's to decide again, for this one too. */
    static synchronized void joined() {
        for (String path : LIMITED) HELD.remove(SHAS.get(path));
        LIMITED.clear();
        COMING.values().forEach(c -> c.joined = c.asked);
    }

    private static synchronized void part(String path, UiProtocol.Message m) {
        Coming c = COMING.get(path);
        if (c == null || !c.asked) return;
        String sha = m.string("sha"), data = m.string("data"), error = m.string("error");
        if (error != null || sha == null) {
            end(path, c, null, null, error == null ? "the server's answer is not understood" : error);
            return;
        }
        boolean limited = m.body().has("limited");
        if (limited && c.joined) {
            c.joined = false;
            c.data.reset();
            ask(path, c);
            return;
        }
        if (limited) LIMITED.add(path);
        else LIMITED.remove(path);
        if (data == null) {
            if (HELD.containsKey(sha)) end(path, c, sha, HELD.get(sha), null);
            else {
                c.fresh = true;
                ask(path, c);
            }
            return;
        }
        if (c.data.size() > 0 && !sha.equals(c.sha)) {
            // Written anew in the meantime: from the beginning.
            c.data.reset();
            ask(path, c);
            return;
        }
        double size = m.number("size", -1);
        if (m.number("at", -1) != c.data.size()) return;
        c.sha = sha;
        try {
            c.data.writeBytes(Base64.getDecoder().decode(data));
        } catch (IllegalArgumentException e) {
            end(path, c, null, null, "the server's answer is not understood");
            return;
        }
        if (c.data.size() == size) end(path, c, sha, c.data.toByteArray(), null);
        else if (data.isEmpty() || !(size <= MAX_BYTES) || c.data.size() > size) end(path, c, null, null, "it came broken");
        else ask(path, c);
    }

    /** It is here ({@code bytes}), or it is not for this reason. */
    private static void end(String path, Coming c, String sha, byte[] bytes, String why) {
        COMING.remove(path, c);
        String was = bytes == null ? SHAS.remove(path) : SHAS.put(path, sha);
        if (bytes != null) {
            HELD.put(sha, bytes);
            long all = 0;
            for (byte[] b : HELD.values()) all += b.length;
            for (var i = HELD.values().iterator(); all > MAX_HELD; i.remove()) all -= i.next().length;
        }
        next();
        if (bytes == null) refuse(path, c, why);
        else c.done.complete(bytes);
        if (bytes != null && c.changed) fetch(path);
        if (was == null || was.equals(sha)) return;
        TURNS.merge(path, 1, Integer::sum);
        changed.run();
    }

    private static void refuse(String path, Coming c, String why) {
        IOException e = new IOException(path + " is not here: " + why);
        // A program may make up names without end.
        if (REFUSED.size() > 256) REFUSED.clear();
        REFUSED.put(path, new Refused(e, System.currentTimeMillis() + AGAIN_MS));
        c.done.completeExceptionally(e);
    }

    /** Client tick: a server that is silent about a file is not waited for any longer. */
    public static synchronized void tick() {
        if (COMING.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (var e : List.copyOf(COMING.entrySet())) {
            if (!e.getValue().asked || now - e.getValue().since <= WAIT_MS) continue;
            // What is here of it stays: the server only said nothing.
            COMING.remove(e.getKey());
            refuse(e.getKey(), e.getValue(), "the server did not answer in " + WAIT_MS / 1000 + " s");
        }
        next();
    }

    /** The connection is gone, and all of it with it. */
    public static synchronized void left() {
        List<Coming> open = List.copyOf(COMING.values());
        COMING.clear();
        SHAS.clear();
        LIMITED.clear();
        TURNS.clear();
        HELD.clear();
        REFUSED.clear();
        for (Coming c : open) c.done.completeExceptionally(new IOException("the connection is gone"));
    }
}
