package ua.zentix.almighty.view;

import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Reflect;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;

/**
 * A picture in the colours of the game's maps, {@code wide} maps across and as many down as its shape needs: scaled by
 * the average of what each pixel covers, matched to the nearest map colour with most of the error handed on (Floyd and
 * Steinberg), so a photo keeps its shades. What the picture leaves of the last row, and what it has transparent, stays empty. Read by
 * Java's own ImageIO (PNG, JPEG, GIF's first frame, BMP). Any thread but the server's.
 */
public final class MapPicture {
    public static final int SIDE = 128;
    /** As many as one {@code command} call may hang ({@code CommandRunner.MAX_COMMANDS}, one frame a line). */
    public static final int MAX_MAPS = 100;
    /** Decoded it takes 4 bytes a pixel: the size a page takes too. */
    static final int MAX_PIXELS = 8 << 20;
    /** The longer side of what the game master is shown. */
    private static final int SHOWN = 512;
    /**
     * How much of a pixel's error its neighbours take. All of it speckles a pale sky with cyan and white, the few bright
     * colours maps have; at this share the sky stays even and smoke and skin still have their shades (looked at in the game).
     */
    private static final double HANDED_ON = 0.7;

    private static final int EMPTY = 0x808080;

    /** Colour of each packed map colour (id * 4 + shade), -1 where there is none. */
    private static final int[] COLORS = colors();

    public final int wide, high;
    private final byte[] packed;

    private MapPicture(int wide, int high, byte[] packed) {
        this.wide = wide;
        this.high = high;
        this.packed = packed;
    }

    private static int[] colors() {
        int[] out = new int[256];
        for (int id = 0; id < 64; id++) {
            for (MapColor.Brightness shade : MapColor.Brightness.values()) {
                int c = MapColor.byId(id).col;
                out[id * 4 + shade.id] = c == 0 ? -1 : (c >> 16 & 255) * shade.modifier / 255 << 16
                        | (c >> 8 & 255) * shade.modifier / 255 << 8 | (c & 255) * shade.modifier / 255;
            }
        }
        return out;
    }

    public static MapPicture read(byte[] file, int wide) throws RpcException {
        try {
            return drawn(file, wide);
        } catch (LinkageError e) {
            // A server's Java without its graphics library (some containers).
            throw RpcException.unavailable("This server's Java cannot read pictures (no java.desktop): it needs a full Java runtime");
        }
    }

    private static MapPicture drawn(byte[] file, int wide) throws RpcException {
        BufferedImage image = decode(file);
        int w = image.getWidth(), h = image.getHeight();
        long high = Math.max(1, ((long) wide * h + w - 1) / w);
        if (wide * high > MAX_MAPS) {
            throw RpcException.badRequest("wide: " + wide + " maps across make " + wide * high + " of this " + w + "x" + h
                    + " picture; at most " + MAX_MAPS + " in one call: a smaller wide, or the file cut into parts, each hung beside the other");
        }
        return new MapPicture(wide, (int) high, match(image, wide * SIDE, (int) high * SIDE));
    }

    /** A picture's pixels; refused by its head when they are too many. */
    public static BufferedImage decode(byte[] file) throws RpcException {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw RpcException.badRequest("picture: not a PNG, JPEG, GIF or BMP");
            ImageReader reader = readers.next();
            try {
                reader.setInput(in);
                // Its size stands in the head: a small file that unpacks to gigabytes is refused before it does.
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > MAX_PIXELS) {
                    throw RpcException.badRequest("picture: " + reader.getWidth(0) + "x" + reader.getHeight(0) + ", at most "
                            + MAX_PIXELS + " pixels: make it smaller first");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw RpcException.badRequest("picture: cannot be read (" + e.getMessage() + ")");
        }
    }

    /** The picture across the whole width of a canvas, from its top, in packed map colours; 0 where it is transparent or over. */
    private static byte[] match(BufferedImage image, int width, int height) {
        int w = image.getWidth(), h = image.getHeight();
        double scale = (double) w / width;
        byte[] out = new byte[width * height];
        // The error of the pixels before, for this row and the next, a cell of margin on both sides.
        double[][] row = new double[3][width + 2], next = new double[3][width + 2];
        double[] sum = new double[4], want = new double[3];
        for (int y = 0; y < height; y++) {
            if (y * scale >= h) break;
            int y0 = (int) (y * scale), y1 = Math.min(h, Math.max(y0 + 1, (int) Math.ceil((y + 1) * scale)));
            for (int x = 0; x < width; x++) {
                int x0 = Math.min(w - 1, (int) (x * scale)), x1 = Math.min(w, Math.max(x0 + 1, (int) Math.ceil((x + 1) * scale)));
                average(image, x0, y0, x1, y1, sum);
                if (sum[3] < 128) continue;
                for (int c = 0; c < 3; c++) want[c] = Math.clamp(sum[c] + row[c][x + 1], 0, 255);
                int best = nearest(want);
                out[y * width + x] = (byte) best;
                for (int c = 0; c < 3; c++) {
                    double off = HANDED_ON * (want[c] - (COLORS[best] >> 16 - 8 * c & 255));
                    row[c][x + 2] += off * 7 / 16;
                    next[c][x] += off * 3 / 16;
                    next[c][x + 1] += off * 5 / 16;
                    next[c][x + 2] += off / 16;
                }
            }
            double[][] done = row;
            row = next;
            next = done;
            for (double[] c : next) java.util.Arrays.fill(c, 0);
        }
        return out;
    }

    /** Mean red, green and blue of a box, each pixel by how opaque it is, and the mean opacity. */
    public static void average(BufferedImage image, int x0, int y0, int x1, int y1, double[] sum) {
        double r = 0, g = 0, b = 0, a = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                int p = image.getRGB(x, y), opaque = p >>> 24;
                a += opaque;
                r += (p >> 16 & 255) * opaque;
                g += (p >> 8 & 255) * opaque;
                b += (p & 255) * opaque;
            }
        }
        sum[0] = a == 0 ? 0 : r / a;
        sum[1] = a == 0 ? 0 : g / a;
        sum[2] = a == 0 ? 0 : b / a;
        sum[3] = a / ((x1 - x0) * (y1 - y0));
    }

    private static int nearest(double[] want) {
        int best = 0;
        double least = Double.MAX_VALUE;
        for (int i = 4; i < COLORS.length; i++) {
            int c = COLORS[i];
            if (c < 0) continue;
            double r = want[0] - (c >> 16 & 255), g = want[1] - (c >> 8 & 255), b = want[2] - (c & 255), off = r * r + g * g + b * b;
            if (off < least) {
                least = off;
                best = i;
            }
        }
        return best;
    }

    /** The colours of one map, as {@code MapItemSavedData} keeps them; {@code across} and {@code down} from the top left. */
    public byte[] map(int across, int down) {
        byte[] out = new byte[SIDE * SIDE];
        for (int y = 0; y < SIDE; y++) {
            System.arraycopy(packed, ((down * SIDE + y) * wide + across) * SIDE, out, y * SIDE, SIDE);
        }
        return out;
    }

    /**
     * Whether a map is such a picture and shows nobody's world: locked and following no one, which no map a player draws is
     * (a cartography table locks a map that follows its holder). {@code trackingPosition} has no reader of its own.
     */
    public static boolean is(MapItemSavedData map) {
        try {
            return map != null && map.locked && !Reflect.field(MapItemSavedData.class, "trackingPosition").getBoolean(map);
        } catch (IllegalAccessException | RuntimeException e) {
            return false;
        }
    }

    /** As it hangs there, for whoever hung it; empty places grey. */
    public Png shown() {
        int width = wide * SIDE, height = high * SIDE, step = Math.max(1, (Math.max(width, height) + SHOWN - 1) / SHOWN);
        Png out = new Png(width / step, height / step);
        for (int y = 0; y < out.height(); y++) {
            for (int x = 0; x < out.width(); x++) {
                // The mean of what a pixel covers: from afar the eye mixes the colours too.
                int r = 0, g = 0, b = 0;
                for (int i = 0; i < step * step; i++) {
                    int c = COLORS[packed[(y * step + i / step) * width + x * step + i % step] & 255];
                    if (c < 0) c = EMPTY;
                    r += c >> 16 & 255;
                    g += c >> 8 & 255;
                    b += c & 255;
                }
                out.set(x, y, r / (step * step) << 16 | g / (step * step) << 8 | b / (step * step));
            }
        }
        return out;
    }
}
