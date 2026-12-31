package ua.zentix.almighty.client.door;

import com.mojang.blaze3d.platform.NativeImage;
import ua.zentix.almighty.view.Png;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What the game keeps in bulk (the pixels of an image, an array of numbers, a stream) as bytes, and back. Always a copy, and every place in it is
 * checked here or by the game's own checked method: a program names a pixel or a length, never a place in memory. A buffer of
 * {@code java.nio} outside Java's heap is not among them: the game may have given its memory back already, and nothing in it says so.
 */
final class Bytes {
    private Bytes() {}

    /** As much as a program could hold beside itself: a full HD frame is 8 MB. */
    private static final int MOST = 12 << 20;

    /** What crosses into the box in one go: as text on its way it takes several times that of the program's memory. */
    private static final int PIECE = 1 << 20;

    /** Those of one program that wait to be fetched piece by piece. Let go with the last piece: no handle holds them, for a handle lives long. */
    static final class Waiting {
        /** A function of the program's that reads between two pieces needs a second one; a reading broken off is pushed out. */
        private static final int READINGS = 4;
        private final Map<Integer, byte[]> all = new LinkedHashMap<>();
        private int last;

        /** The bytes, or where they are too many for one go their number for {@link #piece} and their length. */
        synchronized Object whole(byte[] b) {
            if (b.length <= PIECE) return b;
            if (all.size() >= READINGS) all.remove(all.keySet().iterator().next());
            all.put(++last, b);
            return List.of(last, b.length);
        }

        synchronized byte[] piece(int number, int from) {
            byte[] b = all.get(number);
            if (b == null) throw new IllegalStateException("too many readings at once: read one after the other");
            if (from < 0 || from >= b.length) throw new IllegalArgumentException("past the end");
            if (b.length - from <= PIECE) all.remove(number);
            return Arrays.copyOfRange(b, from, Math.min(b.length, from + PIECE));
        }

        synchronized int size() {
            return all.size();
        }

        synchronized void clear() {
            all.clear();
        }
    }

    /** The part of an image a program means, checked: x, y, width, height. */
    static List<Integer> within(Object o, int[] at) {
        if (!(o instanceof NativeImage image)) throw new IllegalArgumentException("paint takes an image, not " + o.getClass().getName());
        return Arrays.stream(part(image, at)).boxed().toList();
    }

    /** The part of an image: x, y, width, height; null for all of it. */
    static int[] box(List<Object> args, int from) {
        if (args.size() <= from) return null;
        if (args.size() != from + 4) throw new IllegalArgumentException("a part of an image is x, y, width, height");
        int[] at = new int[4];
        for (int i = 0; i < 4; i++) at[i] = ((Number) args.get(from + i)).intValue();
        return at;
    }

    static byte[] of(Object o, int[] at, AtomicInteger reads) {
        if (o instanceof NativeImage image) {
            synchronized (image) { // its close() takes the same lock (Rewriter): a screenshot is given back by the thread that saved it
                return pixels(image, at);
            }
        }
        if (at != null) throw new IllegalArgumentException("only an image has parts");
        if (o instanceof InputStream in) return read(in, READ_MS, reads);
        int size = size(o.getClass());
        if (size == 0) throw new IllegalArgumentException("no bytes in " + o.getClass().getName() + ": an image, an array of numbers or a stream has them");
        int n = Array.getLength(o);
        enough((long) n * size);
        ByteBuffer to = ByteBuffer.allocate(n * size).order(ByteOrder.LITTLE_ENDIAN);
        switch (o) {
            case byte[] a -> to.put(a);
            case short[] a -> to.asShortBuffer().put(a);
            case char[] a -> to.asCharBuffer().put(a);
            case int[] a -> to.asIntBuffer().put(a);
            case long[] a -> to.asLongBuffer().put(a);
            case float[] a -> to.asFloatBuffer().put(a);
            default -> to.asDoubleBuffer().put((double[]) o);
        }
        return to.array();
    }

    /** Longest wait of the game for a stream: a large file of a pack comes within a few hundredths of a second. */
    private static final long READ_MS = 1000;

    /** Streams being read or left behind, of all programs together: each has a thread. */
    private static final int READERS = 32;
    private static final AtomicInteger ALL_READS = new AtomicInteger();

    /**
     * All of a stream, read on a thread of its own: one that has nothing to give for now would hold the game. Past its time it is closed, on
     * another thread, for that may wait as well; its reader ends with it, or is left behind, held as a program's work is. It is not
     * interrupted: in a file that would close what all of a mod's files are read through.
     *
     * @param reads the program's own streams that are still being read
     */
    static byte[] read(InputStream in, long ms, AtomicInteger reads) {
        if (reads.get() >= AT_ONCE) throw new IllegalStateException(AT_ONCE + " streams of the program's are still being read");
        if (ALL_READS.get() >= READERS) throw new IllegalStateException("too many streams of programs' are still being read");
        reads.incrementAndGet();
        ALL_READS.incrementAndGet();
        CompletableFuture<byte[]> all = new CompletableFuture<>();
        Thread reader = new Thread(() -> {
            Guard.hold();
            try (in) {
                all.complete(in.readNBytes(MOST + 1));
            } catch (Throwable t) {
                all.completeExceptionally(t);
            } finally {
                Guard.release();
                reads.decrementAndGet();
                ALL_READS.decrementAndGet();
            }
        }, "almighty-program-stream");
        reader.setDaemon(true);
        reader.start();
        try {
            byte[] b = all.get(ms, TimeUnit.MILLISECONDS);
            enough(b.length);
            return b;
        } catch (TimeoutException e) {
            giveUp(in);
            throw new IllegalStateException("the stream gave no end within " + ms + " ms");
        } catch (InterruptedException e) {
            giveUp(in);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted");
        } catch (ExecutionException e) {
            throw e.getCause() instanceof IOException io ? new UncheckedIOException(io) : new IllegalStateException(e.getCause());
        }
    }

    private static void giveUp(InputStream in) {
        WORK.execute(() -> {
            Guard.hold();
            try {
                in.close();
            } catch (IOException | RuntimeException e) {
                GamePart.LOG.debug("A stream was not closed: {}", e.toString());
            } finally {
                Guard.release();
            }
        });
    }

    private static void enough(long bytes) {
        if (bytes > MOST) throw new IllegalArgumentException(bytes + " bytes; at most " + MOST + " at once: take a part of it");
    }

    private static int size(Class<?> array) {
        Class<?> of = array.getComponentType();
        return of == byte.class ? 1 : of == short.class || of == char.class ? 2 : of == int.class || of == float.class ? 4 : of == long.class || of == double.class ? 8 : 0;
    }

    /** The program's bytes as an array of this type, or {@link Values#NO}: of a Float32Array, say, a float[]. */
    static Object as(byte[] b, Class<?> as) {
        if (as.isInstance(b)) return b.clone();
        int size = as.isArray() ? size(as) : 0;
        if (size == 0 || b.length % size != 0) return Values.NO;
        ByteBuffer from = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        Object to = Array.newInstance(as.getComponentType(), b.length / size);
        switch (to) {
            case short[] a -> from.asShortBuffer().get(a);
            case char[] a -> {
                from.asCharBuffer().get(a);
                Words.add(new String(a)); // letters, however they come
            }
            case int[] a -> from.asIntBuffer().get(a);
            case long[] a -> from.asLongBuffer().get(a);
            case float[] a -> from.asFloatBuffer().get(a);
            default -> from.asDoubleBuffer().get((double[]) to);
        }
        return to;
    }

    // ---- images: always RGBA, whichever way round this version of the game keeps a pixel ----

    /** Gives an image's memory back now: Java never does. Only of one a program's call made: another may be in use on some other thread. */
    static void close(Object o) {
        if (!(o instanceof NativeImage image) || !Guard.marked(o)) throw new IllegalArgumentException("closed is only an image your own call made, a screenshot, say");
        image.close();
    }

    private static int[] part(NativeImage image, int[] at) {
        int[] in = inside(image, at);
        enough(4L * in[2] * in[3]);
        return in;
    }

    private static int[] inside(NativeImage image, int[] at) {
        if (image.format() != NativeImage.Format.RGBA) throw new IllegalArgumentException("an image of " + image.format() + ", not of colours");
        int w = image.getWidth(), h = image.getHeight();
        int[] in = at == null ? new int[]{0, 0, w, h} : at;
        if (in[0] < 0 || in[1] < 0 || in[2] < 1 || in[3] < 1 || in[2] > w - in[0] || in[3] > h - in[1]) throw new IllegalArgumentException("outside the image, which is " + w + " x " + h);
        return in;
    }

    private static byte[] pixels(NativeImage image, int[] at) {
        int[] in = part(image, at);
        ByteBuffer to = ByteBuffer.allocate(4 * in[2] * in[3]).order(ByteOrder.LITTLE_ENDIAN);
        for (int y = 0; y < in[3]; y++) for (int x = 0; x < in[2]; x++) to.putInt(get(image, in[0] + x, in[1] + y));
        return to.array();
    }

    static void paint(Object o, Object bytes, int[] at) {
        if (!(o instanceof NativeImage image)) throw new IllegalArgumentException("paint takes an image, not " + o.getClass().getName());
        int[] in = part(image, at);
        if (!(bytes instanceof byte[] b) || b.length != 4 * in[2] * in[3]) throw new IllegalArgumentException("paint takes " + 4 * in[2] * in[3] + " bytes for " + in[2] + " x " + in[3] + " pixels: red, green, blue, alpha of each");
        ByteBuffer from = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        synchronized (image) {
            for (int y = 0; y < in[3]; y++) for (int x = 0; x < in[2]; x++) set(image, in[0] + x, in[1] + y, from.getInt());
        }
    }

    /**
     * An image as a PNG file, its longer side at most {@code side}, each pixel the mean of what it covers; without its transparency. Its pixels
     * are taken now, in one go, and the picture is made of them on a thread of its own: that takes up to a second.
     */
    static CompletionStage<byte[]> png(Object o, int side) {
        if (!(o instanceof NativeImage image)) throw new IllegalArgumentException("png takes an image, not " + o.getClass().getName());
        if (side < 1) throw new IllegalArgumentException("the longer side is at least 1 pixel");
        int[] in = inside(image, null);
        int w = in[2], h = in[3], longer = Math.max(w, h);
        if ((long) w * h > PICTURE) throw new IllegalArgumentException("an image of " + w + " x " + h + " is too large for a picture: at most " + PICTURE + " pixels");
        double k = Math.min(1, (double) side / longer);
        int wide = Math.max(1, (int) Math.round(w * k)), high = Math.max(1, (int) Math.round(h * k));
        if (3L * wide * high > MOST) throw new IllegalArgumentException("a picture of " + wide + " x " + high + " is too large: ask for a shorter side");
        if (PICTURES.getAndUpdate(n -> Math.min(n + 1, AT_ONCE)) >= AT_ONCE) throw new IllegalStateException(AT_ONCE + " pictures are in the making: await one first");
        try {
            int[] pixels;
            synchronized (image) {
                pixels = all(image);
            }
            return CompletableFuture.supplyAsync(() -> picture(pixels, w, h, new Png(wide, high)), WORK).whenComplete((b, e) -> PICTURES.decrementAndGet());
        } catch (Throwable t) {
            PICTURES.decrementAndGet();
            throw t;
        }
    }

    /** A frame of a 4K screen: its copy takes 32 MB until the picture is made. */
    private static final int PICTURE = 1 << 23;
    /** Pictures in the making, of all programs together, and streams being read, of one. */
    private static final int AT_ONCE = 4;
    private static final AtomicInteger PICTURES = new AtomicInteger();
    private static final ExecutorService WORK = Executors.newCachedThreadPool(work -> {
        Thread t = new Thread(work, "almighty-program-bytes");
        t.setDaemon(true);
        return t;
    });

    static byte[] picture(int[] pixels, int w, int h, Png to) {
        for (int y = 0; y < to.height(); y++) {
            int y0 = (int) ((long) y * h / to.height()), y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * h / to.height()));
            for (int x = 0; x < to.width(); x++) {
                int x0 = (int) ((long) x * w / to.width()), x1 = Math.max(x0 + 1, (int) ((long) (x + 1) * w / to.width()));
                long red = 0, green = 0, blue = 0, n = (long) (x1 - x0) * (y1 - y0);
                for (int b = y0; b < y1; b++) for (int a = x0; a < x1; a++) {
                    int p = pixels[b * w + a];
                    red += p & 255;
                    green += p >> 8 & 255;
                    blue += p >> 16 & 255;
                }
                to.set(x, y, (int) (red / n) << 16 | (int) (green / n) << 8 | (int) (blue / n));
            }
        }
        return to.encode();
    }

    /** Every pixel, row by row, the lowest byte red: the game's own copy in one go. It checks whether the image still has its memory. */
    private static int[] all(NativeImage image) {
        //? if >=26.1 {
        /*return image.getPixelsABGR();
        *///?} else
        return image.getPixelsRGBA();
    }

    // The lowest byte red. Each checks its place and whether the image still has its memory.
    private static int get(NativeImage image, int x, int y) {
        //? if >=26.1 {
        /*int p = image.getPixel(x, y);
        return p & 0xff00ff00 | p >> 16 & 0xff | (p & 0xff) << 16;
        *///?} else
        return image.getPixelRGBA(x, y);
    }

    private static void set(NativeImage image, int x, int y, int abgr) {
        //? if >=26.1 {
        /*image.setPixelABGR(x, y, abgr);
        *///?} else
        image.setPixelRGBA(x, y, abgr);
    }
}
