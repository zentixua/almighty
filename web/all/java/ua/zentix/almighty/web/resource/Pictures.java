package ua.zentix.almighty.web.resource;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.resource.async.image.DecodedImage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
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
    /** Passes of a progressive JPEG: cameras and programs write about ten. One more over {@link #MOST} pixels takes 63 ms and ten bytes of the file. */
    static final int PASSES = 32;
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

    /** Whether {@link #check} lets it pass. */
    public static boolean fits(byte[] data) {
        try {
            check(data);
            return true;
        } catch (IOException refused) {
            return false;
        }
    }

    /**
     * Says why this is no picture for a page, by its header alone, before anything of it is unpacked. SVG has limits of its own.
     * Java's reader of JPEG goes over the whole picture once for each pass the file names, however short that pass is.
     */
    public static void check(byte[] data) throws IOException {
        if (data == null || data.length == 0) throw new IOException("the file is empty");
        if (ImageFormatSniffer.starts(data, 8, "WEBP") || ImageFormatSniffer.starts(data, 4, "ftyp")) {
            throw new IOException("WebP, AVIF and HEIC are not read here: make it a JPEG or a PNG");
        }
        if (ImageFormatSniffer.looksLikeHtmlOrJsonError(data)) throw new IOException("it is a text, not a picture");
        long width, height, frames = 1;
        // In memory: ImageIO's own way writes each picture to a file first.
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                boolean pointer = data.length > 3 && data[0] == 0 && data[1] == 0 && (data[2] == 1 || data[2] == 2) && data[3] == 0;
                if (pointer || ImageFormatSniffer.isAni(data) || ImageFormatSniffer.looksLikeSvg(data)) return;
                throw new IOException("not a picture of a kind that is read here: PNG, JPEG, GIF or SVG");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                width = reader.getWidth(0);
                height = reader.getHeight(0);
                if (ImageFormatSniffer.isGif(data)) frames = Math.max(1, reader.getNumImages(true));
            } catch (IOException | RuntimeException broken) {
                throw new IOException("the file is broken");
            } finally {
                reader.dispose();
            }
        }
        if (width * height * frames > MOST) throw new IOException("too large: " + width + " x " + height + " pixels" + (frames > 1 ? ", " + frames + " frames" : "") + ", at most " + MOST + " together");
        int passes = 0;
        if (data[0] == (byte) 0xff) for (int i = 1; i < data.length; i++) if (data[i] == (byte) 0xda && data[i - 1] == (byte) 0xff) passes++;
        if (passes > PASSES) throw new IOException("a JPEG of " + passes + " passes, at most " + PASSES);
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
