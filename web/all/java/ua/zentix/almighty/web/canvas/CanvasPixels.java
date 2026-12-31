package ua.zentix.almighty.web.canvas;

import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.element.Img;
import ua.zentix.almighty.web.init.Document;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A canvas's pixels as a browser gives and takes them. Written for Almighty: ApricityUI reads the pixels of the screen, of
 * which a canvas has more than of its own on a fine one. Each of its own is a cell of those kept; what is put in is read back as it was.
 */
public final class CanvasPixels {
    /** Pixels of the pictures kept unpacked for {@code drawImage}, which a program calls for every frame: 64 MiB. */
    private static final int KEPT_PIXELS = 1 << 24;
    /** By their element, the one drawn last at the end. */
    private static final Map<Img, Kept> KEPT = new LinkedHashMap<>(16, 0.75f, true);
    /** SVG as pixels, by address: what is in one has no end that could be reckoned, so only the picture threads draw it. */
    private static final Map<String, BufferedImage> SVG = new LinkedHashMap<>(16, 0.75f, true);

    private record Kept(String address, BufferedImage picture) {}

    private CanvasPixels() {}

    static synchronized BufferedImage kept(Img img, String address) {
        Kept k = KEPT.get(img);
        return k != null && k.address.equals(address) ? k.picture : null;
    }

    static synchronized BufferedImage keep(Img img, String address, BufferedImage picture) {
        if (picture == null) return null;
        KEPT.put(img, new Kept(address, picture));
        long all = 0;
        for (Kept k : KEPT.values()) all += (long) k.picture.getWidth() * k.picture.getHeight();
        for (var i = KEPT.values().iterator(); all > KEPT_PIXELS; i.remove()) {
            BufferedImage p = i.next().picture;
            all -= (long) p.getWidth() * p.getHeight();
        }
        return picture;
    }

    /** A picture thread drew this SVG. */
    public static synchronized BufferedImage svg(String address, BufferedImage picture) {
        SVG.put(address, picture);
        long all = 0;
        for (BufferedImage p : SVG.values()) all += (long) p.getWidth() * p.getHeight();
        for (var i = SVG.values().iterator(); all > KEPT_PIXELS / 2 && SVG.size() > 1; i.remove()) {
            BufferedImage p = i.next();
            all -= (long) p.getWidth() * p.getHeight();
        }
        return picture;
    }

    static synchronized BufferedImage svg(String address) {
        return SVG.get(address);
    }

    /** The page is gone; {@code last}: no other is left. */
    public static synchronized void forget(Document page, boolean last) {
        KEPT.keySet().removeIf(i -> i.document == page);
        if (last) SVG.clear();
    }

    private static int cell(int own, double scale) {
        return (int) Math.ceil(own * scale - 0.5);
    }

    private static int[] raster(Canvas canvas) {
        return ((DataBufferInt) canvas.getSurface().getRaster().getDataBuffer()).getData();
    }

    /** This part of it in its own pixels, ARGB; what lies beside the canvas is clear. */
    private static int[] argb(Canvas canvas, int x, int y, int width, int height) {
        int[] out = new int[width * height], all = raster(canvas);
        double scale = canvas.getSurfaceScale();
        int across = canvas.getBitmapWidth(), down = canvas.getBitmapHeight();
        int left = Math.max(0, x), right = (int) Math.min((long) x + width, canvas.getWidth());
        for (int row = Math.max(0, y); row < Math.min((long) y + height, canvas.getHeight()); row++) {
            int to = (row - y) * width - x;
            if (scale == 1) {
                if (right > left) System.arraycopy(all, row * across + left, out, to + left, right - left);
                continue;
            }
            int y0 = cell(row, scale), y1 = Math.min(cell(row + 1, scale), down);
            for (int col = left; col < right; col++) {
                int x0 = cell(col, scale), x1 = Math.min(cell(col + 1, scale), across), n = 0;
                long a = 0, r = 0, g = 0, b = 0;
                for (int i = y0; i < y1; i++) {
                    for (int j = x0; j < x1; j++, n++) {
                        int p = all[i * across + j], alpha = p >>> 24;
                        a += alpha;
                        r += (p >> 16 & 255) * alpha;
                        g += (p >> 8 & 255) * alpha;
                        b += (p & 255) * alpha;
                    }
                }
                if (a > 0) out[to + col] = (int) ((a + n / 2) / n << 24 | (r + a / 2) / a << 16 | (g + a / 2) / a << 8 | (b + a / 2) / a);
            }
        }
        return out;
    }

    /** {@code getImageData}: four bytes a pixel, red first. */
    public static byte[] read(Canvas canvas, int x, int y, int width, int height) {
        int[] argb = argb(canvas, x, y, width, height);
        byte[] out = new byte[argb.length * 4];
        for (int i = 0, o = 0; i < argb.length; i++) {
            int p = argb[i];
            out[o++] = (byte) (p >> 16);
            out[o++] = (byte) (p >> 8);
            out[o++] = (byte) p;
            out[o++] = (byte) (p >>> 24);
        }
        return out;
    }

    /** {@code putImageData}: this part of the picture ({@code width} wide) in place of what is there, whatever is set to draw with. */
    public static void write(Canvas canvas, byte[] rgba, int width, int height, int dx, int dy, int partX, int partY, int partWidth, int partHeight) {
        int[] all = raster(canvas);
        double scale = canvas.getSurfaceScale();
        int across = canvas.getBitmapWidth(), down = canvas.getBitmapHeight();
        int left = (int) Math.max(Math.max(0L, partX), -(long) dx), right = (int) Math.min(Math.min(width, (long) partX + partWidth), (long) canvas.getWidth() - dx);
        int top = (int) Math.max(Math.max(0L, partY), -(long) dy), bottom = (int) Math.min(Math.min(height, (long) partY + partHeight), (long) canvas.getHeight() - dy);
        if (left >= right || top >= bottom) return;
        for (int row = top; row < bottom; row++) {
            int y0 = cell(dy + row, scale), y1 = Math.min(cell(dy + row + 1, scale), down);
            for (int col = left; col < right; col++) {
                int i = (row * width + col) * 4;
                int p = (rgba[i + 3] & 255) << 24 | (rgba[i] & 255) << 16 | (rgba[i + 1] & 255) << 8 | rgba[i + 2] & 255;
                int x1 = Math.min(cell(dx + col + 1, scale), across);
                for (int y = y0; y < y1; y++) for (int x = cell(dx + col, scale); x < x1; x++) all[y * across + x] = p;
            }
        }
        canvas.markSurfaceDirty(new Rectangle2D.Double((dx + left) * scale - 1, (dy + top) * scale - 1, (right - left) * scale + 2, (bottom - top) * scale + 2));
    }

    /** The whole of it as a picture of its own, for {@link #file}. {@code opaque}: on black, as a JPEG has no clear pixels. */
    public static BufferedImage picture(Canvas canvas, boolean opaque) {
        int width = canvas.getWidth(), height = canvas.getHeight();
        BufferedImage out = new BufferedImage(width, height, opaque ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        int[] argb = argb(canvas, 0, 0, width, height);
        if (opaque) {
            for (int i = 0; i < argb.length; i++) {
                int p = argb[i], a = p >>> 24;
                if (a < 255) argb[i] = (p >> 16 & 255) * a / 255 << 16 | (p >> 8 & 255) * a / 255 << 8 | (p & 255) * a / 255;
            }
        }
        System.arraycopy(argb, 0, ((DataBufferInt) out.getRaster().getDataBuffer()).getData(), 0, argb.length);
        return out;
    }

    /** A file of it, PNG or JPEG. Any thread. Java's own writers and memory alone: ImageIO's short way goes over a file. */
    public static byte[] file(BufferedImage picture, boolean jpeg, double quality) throws IOException {
        ImageWriter writer = null;
        for (var all = ImageIO.getImageWritersByFormatName(jpeg ? "jpeg" : "png"); all.hasNext() && writer == null; ) {
            ImageWriter w = all.next();
            if (w.getClass().getModule() == ImageIO.class.getModule()) writer = w;
            else w.dispose();
        }
        if (writer == null) throw new IOException("Java writes no such picture here");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream to = new MemoryCacheImageOutputStream(out)) {
            writer.setOutput(to);
            ImageWriteParam how = writer.getDefaultWriteParam();
            if (jpeg) {
                how.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                how.setCompressionQuality((float) (quality >= 0 && quality <= 1 ? quality : 0.92));
            }
            writer.write(null, new IIOImage(picture, null, null), how);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /** What {@code filter} costs here: each of its functions goes over every pixel kept, one for each of the canvas's own if {@code plain}. */
    public static long filtered(Canvas canvas, String filter, boolean plain) {
        if (!CanvasFilterSupport.hasFilter(filter)) return 0;
        return (plain ? (long) canvas.getWidth() * canvas.getHeight() : (long) canvas.getBitmapWidth() * canvas.getBitmapHeight()) * (1 + filter.chars().filter(c -> c == '(').count());
    }
}
