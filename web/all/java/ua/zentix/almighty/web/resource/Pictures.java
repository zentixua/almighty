package ua.zentix.almighty.web.resource;

import com.mojang.blaze3d.platform.NativeImage;
import org.glavo.webp.WebPException;
import org.glavo.webp.WebPFrame;
import org.glavo.webp.WebPImageReader;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Owner;
import ua.zentix.almighty.web.resource.async.image.DecodedImage;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Shape;
import java.awt.geom.PathIterator;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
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
    /** Frames of a picture that moves: each is a texture of its own. */
    static final int FRAMES = 1000;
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
    private static final Map<Document, Map<Canvas, Long>> DRAWN = new WeakHashMap<>();

    private static long told;

    private Pictures() {}

    /** Counts a picture's pixels among all pages': false when there is no room for it. */
    public static synchronized boolean hold(Document page, long pixels) {
        if (held + pixels > ALL || !room(page, pixels)) return false;
        held += pixels;
        OWN.merge(Owner.of(page), pixels, Long::sum);
        return true;
    }

    /** Whether this page's own share has room for it. Those no page is known for (a pointer's) have one share together. */
    public static synchronized boolean room(Document page, long pixels) {
        return OWN.getOrDefault(Owner.of(page), 0L) + pixels <= ALL / 2;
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
        OWN.computeIfPresent(Owner.of(page), (p, own) -> own > pixels ? own - pixels : null);
    }

    /** Whether so many pictures, or so much of them, is held that what is not used now should go. */
    public static synchronized boolean many(int pictures) {
        return pictures > 256 || held > ALL / 2;
    }

    /** The name its texture gets: the address, or in place of a long one ({@code data:}) its hash. */
    static String name(String address) {
        return address.length() <= 200 ? address : "picture-" + com.google.common.hash.Hashing.sha256().hashUnencodedChars(address);
    }

    public static long size(DecodedImage image) {
        if (!image.isAnimated()) return (long) image.getWidth() * image.getHeight();
        long all = 0;
        for (NativeImage frame : image.getFrames()) all += (long) frame.getWidth() * frame.getHeight();
        return all;
    }

    /**
     * A canvas of this page takes this many pixels now, 0 when it is gone. Without room for it those kept beside the page go,
     * the one not used for longest first: whether a program still holds one cannot be known. Before any goes, those kept finer
     * than their own pixels are so no more. Render thread.
     */
    public static void canvas(Document page, Canvas canvas, long pixels) {
        Map<Canvas, Long> of = DRAWN.computeIfAbsent(Owner.of(page), p -> new WeakHashMap<>());
        if (pixels > 0) of.put(canvas, pixels);
        else of.remove(canvas);
        if (pixels > 0 && sum(of) > CANVASES) for (Canvas c : new ArrayList<>(of.keySet())) if (c != canvas && c.getSurfaceScale() > 1) c.plain();
        while (pixels > 0 && sum(of) > CANVASES) {
            Canvas oldest = null;
            for (Canvas c : of.keySet()) if (c != canvas && beside(c, c.document) && (oldest == null || c.used < oldest.used)) oldest = c;
            if (oldest == null) {
                of.remove(canvas);
                throw new IllegalStateException("the canvases of a page hold at most " + CANVASES + " pixels together, as one of 3840 x 2160");
            }
            oldest.lost = true;
            oldest.gone();
        }
    }

    private static long sum(Map<Canvas, Long> of) {
        long all = 0;
        for (long n : of.values()) all += n;
        return all;
    }

    /** Pixels this canvas may take without any other giving way. */
    public static long roomFor(Document page, Canvas canvas) {
        Map<Canvas, Long> of = DRAWN.get(Owner.of(page));
        return of == null ? CANVASES : CANVASES - sum(of) + of.getOrDefault(canvas, 0L);
    }

    private static boolean beside(Element e, Document page) {
        for (Element up = e; up != null; up = up.parentElement) if (up == page.getHead()) return true;
        return false;
    }

    /**
     * Says why this is no picture for a page, by its header alone, before anything of it is unpacked. SVG has limits of its own.
     * Java's reader of JPEG goes over the whole picture once for each pass the file names, however short that pass is.
     */
    public static void check(byte[] data) throws IOException {
        if (data == null || data.length == 0) throw new IOException("the file is empty");
        if (ImageFormatSniffer.starts(data, 4, "ftyp")) throw new IOException("AVIF and HEIC are not read here: make it a WebP, a JPEG or a PNG");
        if (webp(data)) {
            try (WebPImageReader in = WebPImageReader.open(new ByteArrayInputStream(sound(data)))) {
                fits(in.getSourceWidth(), in.getSourceHeight(), Math.max(1, in.getFrameCount()), (long) in.getSourceWidth() * in.getSourceHeight() * Math.max(1, in.getFrameCount()));
            } catch (WebPException | RuntimeException broken) {
                throw new IOException("the file is broken");
            }
            return;
        }
        if (ImageFormatSniffer.looksLikeHtmlOrJsonError(data)) throw new IOException("it is a text, not a picture");
        String format = format(data);
        if (format == null) {
            if (ImageFormatSniffer.isPointer(data) || ImageFormatSniffer.isAni(data) || ImageFormatSniffer.looksLikeSvg(data)) return;
            throw new IOException("not a picture of a kind that is read here: PNG, JPEG, WebP, GIF, BMP or SVG");
        }
        if (format.equals("bmp")) plain(data);
        long width, height, all, frames = 1;
        ImageReader reader = reader(format);
        try (ImageInputStream in = input(data)) {
            reader.setInput(in);
            width = reader.getWidth(0);
            height = reader.getHeight(0);
            all = width * height;
            if (format.equals("gif")) {
                // Each frame has a size of its own, beside that of the screen they are shown on.
                frames = reader.getNumImages(true);
                all = 0;
                for (int i = 0; i < Math.min(frames, FRAMES) && all <= MOST; i++) all += (long) reader.getWidth(i) * reader.getHeight(i);
                long screen = (long) unsigned(data, 6) * unsigned(data, 8);
                if (screen > MOST) {
                    width = unsigned(data, 6);
                    height = unsigned(data, 8);
                    all = screen;
                    frames = Math.min(frames, 1);
                }
            }
        } catch (IOException | RuntimeException broken) {
            throw new IOException("the file is broken");
        } finally {
            reader.dispose();
        }
        fits(width, height, frames, all);
        int passes = 0;
        if (format.equals("jpeg")) for (int i = 1; i < data.length; i++) if (data[i] == (byte) 0xda && data[i - 1] == (byte) 0xff) passes++;
        if (passes > PASSES) throw new IOException("a JPEG of " + passes + " passes, at most " + PASSES);
    }

    private static void fits(long width, long height, long frames, long all) throws IOException {
        if (frames > FRAMES) throw new IOException("too long: " + frames + " frames, at most " + FRAMES);
        if (all > MOST) throw new IOException("too large: " + (frames > 1 ? frames + " frames" : width + " x " + height + " pixels") + ", at most " + MOST + " pixels together");
    }

    static boolean webp(byte[] data) {
        return ImageFormatSniffer.starts(data, 0, "RIFF") && ImageFormatSniffer.starts(data, 8, "WEBP");
    }

    /**
     * The file itself, up to its end, when each of its parts lies within it and each picture is as large as the head says. The reader
     * believes them: it would take the memory a part or a picture claims.
     */
    static byte[] sound(byte[] data) throws IOException {
        try {
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            long end = 8 + (b.getInt(4) & 0xffffffffL);
            if (end > data.length) throw new IOException("the file is cut short");
            int pictures = parts(data, b, 12, (int) end, -1, -1);
            if (pictures == 0) throw new IOException("the file is broken");
            return end == data.length ? data : java.util.Arrays.copyOf(data, (int) end);
        } catch (IndexOutOfBoundsException broken) {
            throw new IOException("the file is broken");
        }
    }

    /** How many pictures there are in these parts of a WebP; within a frame or after a head each has the size named there. */
    private static int parts(byte[] data, ByteBuffer b, int from, int end, int width, int height) throws IOException {
        int pictures = 0;
        boolean moves = false;
        for (int at = from; at + 8 <= end; ) {
            int size = b.getInt(at + 4), body = at + 8, w = -1, h = -1;
            if (size < 0 || size > end - body) throw new IOException("the file is broken");
            if (ImageFormatSniffer.starts(data, at, "VP8X")) {
                if (at != 12) throw new IOException("the file is broken");
                moves = (b.get(body) & 2) != 0;
                width = 1 + (b.getInt(body + 4) & 0xffffff);
                height = 1 + (b.getInt(body + 6) >>> 8);
            } else if (ImageFormatSniffer.starts(data, at, "ANMF")) {
                if (size < 16 || parts(data, b, body + 16, body + size, 1 + (b.getInt(body + 6) & 0xffffff), 1 + (b.getInt(body + 8) >>> 8)) != 1) throw new IOException("the file is broken");
                pictures++;
            } else if (ImageFormatSniffer.starts(data, at, "VP8 ")) {
                w = b.getShort(body + 6) & 0x3fff;
                h = b.getShort(body + 8) & 0x3fff;
            } else if (ImageFormatSniffer.starts(data, at, "VP8L")) {
                int bits = b.getInt(body + 1);
                w = 1 + (bits & 0x3fff);
                h = 1 + (bits >>> 14 & 0x3fff);
            }
            if (w >= 0) {
                if (width >= 0 && (w != width || h != height) || ++pictures > 1) throw new IOException("the file is broken");
            }
            at = body + size + (size & 1);
        }
        if (moves && from == 12 && pictures > FRAMES) throw new IOException("too long: " + pictures + " frames, at most " + FRAMES);
        return pictures;
    }

    /** A bitmap that is one itself: some have a PNG or a JPEG inside, for which Java takes any reader there is, over a file. */
    private static void plain(byte[] data) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int head = data.length < 26 ? 0 : b.getInt(14);
        if (head == 12) return;
        if (head < 40 || data.length < 14 + head || b.getInt(30) < 0 || b.getInt(30) > 3 || b.getInt(46) < 0 || b.getInt(46) > 256
                || head >= 124 && (b.getInt(14 + 116) < 0 || b.getInt(14 + 116) > data.length)) throw new IOException("a BMP of a kind that is not read here");
    }

    /** A picture of a WebP that moves, or the only one. */
    static BufferedImage frame(WebPFrame f) {
        BufferedImage out = new BufferedImage(f.getWidth(), f.getHeight(), BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, f.getWidth(), f.getHeight(), f.getArgbArray(), 0, f.getScanlineStride());
        return out;
    }

    /** The camera's turn (EXIF 0x0112), 1 to 8: 1 as it is. */
    static int turn(byte[] data) {
        try {
            ByteBuffer b = ByteBuffer.wrap(data);
            if (webp(data)) {
                b.order(ByteOrder.LITTLE_ENDIAN);
                for (int at = 12; at + 8 <= data.length; at += 8 + b.getInt(at + 4) + (b.getInt(at + 4) & 1)) {
                    if (b.getInt(at + 4) < 0) return 1;
                    // Some write the head of a JPEG's segment here too.
                    if (ImageFormatSniffer.starts(data, at, "EXIF")) return turn(b, at + 8 + (ImageFormatSniffer.starts(data, at + 8, "Exif") ? 6 : 0));
                }
            } else if ("jpeg".equals(format(data))) {
                for (int at = 2; (b.getShort(at) & 0xff00) == 0xff00 && (b.get(at + 1) & 0xff) != 0xda; at += 2 + (b.getShort(at + 2) & 0xffff)) {
                    if ((b.get(at + 1) & 0xff) == 0xe1 && ImageFormatSniffer.starts(data, at + 4, "Exif")) return turn(b, at + 10);
                }
            }
        } catch (IndexOutOfBoundsException cut) {
            // Without its turn, then.
        }
        return 1;
    }

    private static int turn(ByteBuffer b, int tiff) {
        b.order(b.get(tiff) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        int list = tiff + b.getInt(tiff + 4), many = b.getShort(list) & 0xffff;
        for (int i = 0; i < many; i++) {
            int at = list + 2 + i * 12;
            if ((b.getShort(at) & 0xffff) == 0x0112) {
                int turn = b.getShort(at + 8);
                return turn >= 1 && turn <= 8 ? turn : 1;
            }
        }
        return 1;
    }

    /** As the camera was held: a browser turns it, and its width and height with it. */
    static BufferedImage turned(BufferedImage in, int turn) {
        if (turn == 1) return in;
        int w = in.getWidth(), h = in.getHeight();
        int[] from = in.getRGB(0, 0, w, h, null, 0, w), to = new int[from.length];
        int across = turn > 4 ? h : w, down = turn > 4 ? w : h;
        for (int y = 0, i = 0; y < down; y++) {
            for (int x = 0; x < across; x++) {
                int a = turn > 4 ? y : x, b = turn > 4 ? x : y;
                to[i++] = from[(turn == 3 || turn == 4 || turn == 6 || turn == 7 ? h - 1 - b : b) * w + (turn == 2 || turn == 3 || turn == 7 || turn == 8 ? w - 1 - a : a)];
            }
        }
        BufferedImage out = new BufferedImage(across, down, BufferedImage.TYPE_INT_ARGB);
        out.setRGB(0, 0, across, down, to, 0, across);
        return out;
    }

    private static int unsigned(byte[] data, int at) {
        return data[at] & 0xff | (data[at + 1] & 0xff) << 8;
    }

    /** What Java reads for a page, by the first bytes; null for everything else, whatever ImageIO could make of it. */
    private static String format(byte[] data) {
        return ImageFormatSniffer.isPng(data) ? "png" : ImageFormatSniffer.starts(data, 0, "BM") ? "bmp" : ImageFormatSniffer.isGif(data) ? "gif"
                : data.length > 2 && data[0] == (byte) 0xff && data[1] == (byte) 0xd8 && data[2] == (byte) 0xff ? "jpeg" : null;
    }

    /** Java's own reader of this format: another mod may have registered one, whose limits nobody here knows. */
    static ImageReader reader(String format) throws IOException {
        for (var all = ImageIO.getImageReadersByFormatName(format); all.hasNext(); ) {
            ImageReader reader = all.next();
            if (reader.getClass().getModule() == ImageIO.class.getModule()) return reader;
            reader.dispose();
        }
        throw new IOException("Java reads no " + format + " here");
    }

    /** In memory: ImageIO's own way writes each picture to a file first. */
    static ImageInputStream input(byte[] data) {
        return new MemoryCacheImageInputStream(new ByteArrayInputStream(data));
    }

    /** The picture, the first of several, once {@link #check} let it pass; null for what Java does not read. */
    public static BufferedImage read(byte[] data) throws IOException {
        check(data);
        if (webp(data)) {
            try (WebPImageReader in = WebPImageReader.open(new ByteArrayInputStream(sound(data)))) {
                return turned(frame(in.readNextFrame()), turn(data));
            }
        }
        String format = format(data);
        if (format == null) return null;
        ImageReader reader = reader(format);
        try (ImageInputStream in = input(data)) {
            // Its texts are not wanted, and may unpack to anything.
            reader.setInput(in, true, true);
            return turned(reader.read(0), turn(data));
        } finally {
            reader.dispose();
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
