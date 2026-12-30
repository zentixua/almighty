package ua.zentix.almighty.web.resource;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;

/**
 * How large a picture may unpack. Written for Almighty: a few kilobytes can name a picture of gigabytes, and a program
 * brings its own.
 */
public final class Pictures {
    /** Pixels, over all frames: 4096 x 4096, 64 MiB. */
    public static final int MOST = 1 << 24;
    /** The longest side of a canvas or of a letter. */
    public static final int SIDE = 4096;

    private Pictures() {}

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

    public static int side(int pixels) {
        return Math.clamp(pixels, 1, SIDE);
    }
}
