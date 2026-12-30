package ua.zentix.almighty.client.program;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionStage;

/** The box's {@code media}: the game master's files under {@code media/} by name, as text, JSON or bytes ({@link MediaFiles}). */
final class MediaPart implements BoxPart {
    /** Bytes of one file a program reads: as text and as what it is parsed into it takes several times that of the program's 16 MiB. */
    static final int MAX_READ = 2 << 20;
    /** Files one program waits for at once. */
    static final int MAX_WAITS = 64;
    /** Bytes handed over at once: the box unpacks about a million a second, and one of its turns ends at two seconds. */
    private static final int PIECE = 1 << 18;

    private final java.util.concurrent.atomic.AtomicInteger waits = new java.util.concurrent.atomic.AtomicInteger();

    @Override
    public String name() {
        return "media";
    }

    @Override
    public String js() {
        return """
                const text = async (name) => call('text', String(name));
                return { text, json: async (name) => JSON.parse(await text(name)), bytes: async (name) => {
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
        String path = (String) args.getFirst();
        if (!path.startsWith("media/")) throw new IllegalArgumentException("media reads the game master's files under media/, not " + path);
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

    @Override
    public void close() {}
}
