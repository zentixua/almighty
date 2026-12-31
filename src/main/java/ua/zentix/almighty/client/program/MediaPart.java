package ua.zentix.almighty.client.program;

import com.google.gson.JsonArray;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The box's {@code media}: the game master's files under {@code media/} by name, read as text, JSON or bytes
 * ({@link MediaFiles}), and written from the program ({@link MediaPuts}).
 */
final class MediaPart implements BoxPart {
    /** Bytes of one file a program reads: as text and as what it is parsed into it takes several times that of the program's 16 MiB. */
    static final int MAX_READ = 2 << 20;
    /** Files one program waits for at once. */
    static final int MAX_WAITS = 64;
    /** Bytes handed over at once: the box unpacks about a million a second, and one of its turns ends at two seconds. */
    private static final int PIECE = 1 << 18;

    private final Box box;
    private final AtomicInteger waits = new AtomicInteger();
    /** What the program hands over, piece by piece, as letters (bytes: 0 to 255); one file at a time. */
    private StringBuilder given;
    private String path;
    private CompletableFuture<Object> putting;

    MediaPart(Box box) {
        this.box = box;
    }

    @Override
    public String name() {
        return "media";
    }

    @Override
    public String js() {
        return """
                const text = async (name) => call('text', String(name));
                // One after the other: each lies in Java's memory until the server has it.
                const PIECE = 1 << 17, RUN = 1 << 12, chars = String.fromCharCode;
                const letters = (b) => { let s = ''; for (let i = 0; i < b.length; i += RUN) s += chars.apply(null, b.subarray(i, i + RUN)); return s; };
                let last = Promise.resolve();
                const send = async (name, v, readers) => {
                  if (typeof v?.arrayBuffer === 'function') v = await v.arrayBuffer();
                  const words = typeof v === 'string', b = words ? v : v instanceof Uint8Array ? v : v instanceof ArrayBuffer ? new Uint8Array(v) : new Uint8Array(v.buffer, v.byteOffset, v.byteLength);
                  await call('begin', name, b.length);
                  for (let at = 0; at < b.length; at += PIECE) await call('add', words ? b.slice(at, at + PIECE) : letters(b.subarray(at, at + PIECE)));
                  return call('put', words, readers);
                };
                const put = (name, value, options) => {
                  const bytes = value instanceof ArrayBuffer || ArrayBuffer.isView(value) || typeof value?.arrayBuffer === 'function';
                  if (!bytes && typeof value !== 'string') value = JSON.stringify(value);
                  if (value === undefined) throw new TypeError('media.put(name, value): value is bytes, a text or an object');
                  const done = last.then(() => send(String(name), value, options?.readers));
                  last = done.catch(() => {});
                  return done;
                };
                return { put, text, json: async (name) => JSON.parse(await text(name)), bytes: async (name) => {
                  const out = new Uint8Array(await call('size', String(name)));
                  for (let at = 0; at < out.length; ) {
                    const s = await call('bytes', String(name), at);
                    if (!s) throw new Error(name + ' was written anew while it was read');
                    for (let i = 0; i < s.length; ) out[at++] = s.charCodeAt(i++);
                  }
                  return out;
                } };""";
    }

    @Override
    public CompletionStage<Object> call(String op, List<Object> args) {
        switch (op) {
            case "begin" -> {
                String name = named((String) args.getFirst());
                if (putting != null) throw new IllegalStateException("another file is on its way");
                if (((Number) args.get(1)).doubleValue() > MediaFiles.MAX_BYTES) throw tooLong(name, ((Number) args.get(1)).longValue());
                path = name;
                given = new StringBuilder();
                return here();
            }
            case "add" -> {
                if (given == null) throw new IllegalStateException("no file was begun");
                given.append((String) args.getFirst());
                if (given.length() > MediaFiles.MAX_BYTES) {
                    int length = given.length();
                    given = null;
                    throw tooLong(path, length);
                }
                // Answered in the next turn: a long file is many short turns, never one over its time.
                return here();
            }
            case "put" -> {
                if (given == null) throw new IllegalStateException("no file was begun");
                byte[] bytes = given.toString().getBytes(Boolean.TRUE.equals(args.getFirst()) ? StandardCharsets.UTF_8 : StandardCharsets.ISO_8859_1);
                given = null;
                if (bytes.length > MediaFiles.MAX_BYTES) throw tooLong(path, bytes.length);
                JsonArray readers = null;
                if (args.get(1) != null) {
                    readers = new JsonArray();
                    for (Object x : args.get(1) instanceof List<?> l ? l : List.of(args.get(1))) readers.add(String.valueOf(x));
                }
                putting = MediaPuts.put(box.whose(), path, bytes, readers);
                CompletableFuture<Object> now = putting;
                return now.whenComplete((v, e) -> {
                    if (putting == now) putting = null;
                });
            }
            default -> { }
        }
        return read(op, args);
    }

    private static CompletionStage<Object> here() {
        return CompletableFuture.completedFuture(null);
    }

    private static IllegalArgumentException tooLong(String name, long length) {
        return new IllegalArgumentException(name + " would have " + length + " bytes; a file under media/ holds at most " + MediaFiles.MAX_BYTES + ": split it, or make it smaller");
    }

    private static String named(String path) {
        if (!path.startsWith("media/")) throw new IllegalArgumentException("media has the game master's files under media/, not " + path);
        return path;
    }

    private CompletionStage<Object> read(String op, List<Object> args) {
        String path = named((String) args.getFirst());
        if (waits.get() >= MAX_WAITS) throw new IllegalStateException("over " + MAX_WAITS + " files at once: await some first");
        waits.incrementAndGet();
        return MediaFiles.get(path).whenComplete((bytes, e) -> waits.decrementAndGet()).thenApply(bytes -> {
            if (bytes.length > MAX_READ) throw new IllegalArgumentException(path + " has " + bytes.length + " bytes; a program reads at most " + MAX_READ + ": split it");
            if (op.equals("size")) return bytes.length;
            if (!op.equals("bytes")) return new String(bytes, StandardCharsets.UTF_8);
            int at = Math.clamp(((Number) args.get(1)).longValue(), 0, bytes.length);
            // Bytes as letters 0 to 255: the shortest way into the box.
            return new String(bytes, at, Math.min(PIECE, bytes.length - at), StandardCharsets.ISO_8859_1);
        });
    }

    /** A file that is not there yet is the program's no more: the server is told when it asks for the next part. */
    @Override
    public void close() {
        given = null;
        if (putting != null) putting.cancel(false);
    }
}
