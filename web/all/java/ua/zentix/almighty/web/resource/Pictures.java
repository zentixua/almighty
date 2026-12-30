package ua.zentix.almighty.web.resource;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.resource.async.image.DecodedImage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Shape;
import java.awt.geom.PathIterator;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * How large a picture may unpack. Written for Almighty: a few kilobytes can name a picture of gigabytes, and a program
 * brings its own.
 */
public final class Pictures {
    /** Pixels, over all frames: a screen of 3840 x 2160, 32 MiB. */
    public static final int MOST = 1 << 23;
    /** Pixels of all pages' pictures together: 128 MiB, and as much again on the card. */
    public static final int ALL = 1 << 25;
    /** Pixels of one page's canvases together. */
    public static final int CANVASES = 1 << 23;
    /** The widest blur of a canvas's shadow: each shape with one costs a layer that much larger than itself. */
    public static final int SHADOW = 64;
    static final int DASHES = 10_000;
    /** The longest side of a canvas or of a letter. */
    public static final int SIDE = 4096;

    private static long held;
    /** Of them, each page's own: none takes more than half of the room. */
    private static final Map<Document, Long> OWN = new WeakHashMap<>();
    private static final Map<Document, Map<Object, Long>> DRAWN = new WeakHashMap<>();

    private static long told;

    private Pictures() {}

    /** Counts a picture's pixels among all pages': false when there is no room for it. */
    public static synchronized boolean hold(Document page, long pixels) {
        if (held + pixels > ALL || !room(page, pixels)) return false;
        held += pixels;
        OWN.merge(page, pixels, Long::sum);
        return true;
    }

    /** Whether this page's own share has room for it. Those no page is known for (a pointer's) have one share together. */
    public static synchronized boolean room(Document page, long pixels) {
        return OWN.getOrDefault(page, 0L) + pixels <= ALL / 2;
    }

    /** Whether to log that there was no room: once a minute, for it is tried again every few seconds. */
    public static synchronized boolean tell() {
        long now = System.nanoTime();
        if (told != 0 && now - told < 60_000_000_000L) return false;
        told = now;
        return true;
    }

    public static synchronized void release(Document page, long pixels) {
        held -= pixels;
        OWN.computeIfPresent(page, (p, own) -> own > pixels ? own - pixels : null);
    }

    /** Whether so many pictures, or so much of them, is held that what is not used now should go. */
    public static synchronized boolean many(int pictures) {
        return pictures > 256 || held > ALL / 2;
    }

    public static long size(DecodedImage image) {
        return (long) image.getWidth() * image.getHeight() * Math.max(1, image.getFrames().size());
    }

    /** A canvas of this page takes this many pixels now, 0 when it is gone. Render thread. */
    public static void canvas(Document page, Object canvas, long pixels) {
        Map<Object, Long> of = DRAWN.computeIfAbsent(page, p -> new WeakHashMap<>());
        long all = pixels;
        for (var c : of.entrySet()) if (c.getKey() != canvas) all += c.getValue();
        if (pixels > 0 && all > CANVASES) throw new IllegalStateException("the canvases of a page hold at most " + CANVASES + " pixels together, as one of 3840 x 2160");
        if (pixels > 0) of.put(canvas, pixels);
        else of.remove(canvas);
    }

    /** Whether the header names at most {@link #MOST} pixels; true as well for kinds this cannot read (SVG has a limit of its own). */
    public static boolean fits(byte[] data) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) return true;
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                return (long) reader.getWidth(0) * reader.getHeight(0) * Math.max(1, reader.getNumImages(true)) <= MOST;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException broken) {
            return false;
        }
    }

    /** Whether the line has few enough dashes to be worked out: past {@value #DASHES} it is drawn whole. */
    public static boolean dashes(Shape line, double[] dash, double offset) {
        double length = Math.abs(offset), x = 0, y = 0, x0 = 0, y0 = 0, turn = 0;
        for (double d : dash) turn += d;
        double[] p = new double[6];
        for (PathIterator i = line.getPathIterator(null); !i.isDone(); i.next()) {
            int kind = i.currentSegment(p);
            if (kind == PathIterator.SEG_MOVETO) {
                x0 = x = p[0];
                y0 = y = p[1];
            } else if (kind == PathIterator.SEG_CLOSE) {
                length += Math.hypot(x0 - x, y0 - y);
                x = x0;
                y = y0;
            } else {
                for (int k = 0; k < (kind == PathIterator.SEG_LINETO ? 2 : kind == PathIterator.SEG_QUADTO ? 4 : 6); k += 2) {
                    length += Math.hypot(p[k] - x, p[k + 1] - y);
                    x = p[k];
                    y = p[k + 1];
                }
            }
        }
        return length / turn * dash.length <= DASHES;
    }

    public static int side(int pixels) {
        return Math.clamp(pixels, 1, SIDE);
    }
}
