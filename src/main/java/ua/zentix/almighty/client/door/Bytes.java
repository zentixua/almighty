package ua.zentix.almighty.client.door;

import com.mojang.blaze3d.platform.NativeImage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Array;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * What the game keeps in bulk (the pixels of an image, an array of numbers, a stream) as bytes, and back. Always a copy, and every place in it is
 * checked here or by the game's own checked method: a program names a pixel or a length, never a place in memory. A buffer of
 * {@code java.nio} outside Java's heap is not among them: the game may have given its memory back already, and nothing in it says so.
 */
final class Bytes {
    private Bytes() {}

    /** As much as a program could hold beside itself. */
    private static final int MOST = 12 << 20;

    /** The part of an image: x, y, width, height; null for all of it. */
    static int[] box(List<Object> args, int from) {
        if (args.size() <= from) return null;
        if (args.size() != from + 4) throw new IllegalArgumentException("a part of an image is x, y, width, height");
        int[] at = new int[4];
        for (int i = 0; i < 4; i++) at[i] = ((Number) args.get(from + i)).intValue();
        return at;
    }

    static byte[] of(Object o, int[] at) {
        if (o instanceof NativeImage image) return pixels(image, at);
        if (at != null) throw new IllegalArgumentException("only an image has parts");
        if (o instanceof InputStream in) {
            try (in) {
                byte[] all = in.readNBytes(MOST + 1);
                enough(all.length);
                return all;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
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
            case char[] a -> from.asCharBuffer().get(a);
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
        if (image.format() != NativeImage.Format.RGBA) throw new IllegalArgumentException("an image of " + image.format() + ", not of colours");
        int w = image.getWidth(), h = image.getHeight();
        int[] in = at == null ? new int[]{0, 0, w, h} : at;
        if (in[0] < 0 || in[1] < 0 || in[2] < 1 || in[3] < 1 || in[2] > w - in[0] || in[3] > h - in[1]) throw new IllegalArgumentException("outside the image, which is " + w + " x " + h);
        enough(4L * in[2] * in[3]);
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
        for (int y = 0; y < in[3]; y++) for (int x = 0; x < in[2]; x++) set(image, in[0] + x, in[1] + y, from.getInt());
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
