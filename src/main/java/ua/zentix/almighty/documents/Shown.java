package ua.zentix.almighty.documents;

import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.view.MapPicture;
import ua.zentix.almighty.view.Png;

import java.awt.image.BufferedImage;

/** A picture made ready for a model to look at: a PNG no larger than it needs. Read by Java's own ImageIO, as {@link MapPicture} is. Any thread but the server's. */
record Shown(byte[] png, int width, int height) {
    /** What shines through where a picture is transparent: neither light nor dark text on it is lost. */
    private static final int BEHIND = 0x808080;

    /**
     * {@code file} with its longer side {@code size} pixels, each the mean of what it covers. A smaller one stays as it is, or,
     * {@code asked} for, grows by whole steps, so a texture's pixels stay squares. Over {@code most} bytes it is made smaller still.
     */
    static Shown of(byte[] file, int size, boolean asked, int most) throws RpcException {
        BufferedImage image = MapPicture.decode(file);
        int longer = Math.max(image.getWidth(), image.getHeight());
        if (longer <= size) {
            Png same = scaled(image, longer);
            Shown out = shown(asked ? same.upscale(size / longer, 0, 0, 0) : same);
            if (out.png().length <= most) return out;
        }
        for (int side = Math.min(size, longer); ; side = side * 3 / 4) {
            Shown out = shown(scaled(image, side));
            if (out.png().length <= most) return out;
        }
    }

    private static Shown shown(Png p) {
        return new Shown(p.encode(), p.width(), p.height());
    }

    private static Png scaled(BufferedImage image, int side) {
        int w = image.getWidth(), h = image.getHeight(), longer = Math.max(w, h);
        Png out = new Png(Math.max(1, Math.round((float) w * side / longer)), Math.max(1, Math.round((float) h * side / longer)));
        double[] mean = new double[4];
        for (int y = 0; y < out.height(); y++) {
            int y0 = (int) ((long) y * h / out.height()), y1 = Math.max(y0 + 1, (int) ((long) (y + 1) * h / out.height()));
            for (int x = 0; x < out.width(); x++) {
                int x0 = (int) ((long) x * w / out.width()), x1 = Math.max(x0 + 1, (int) ((long) (x + 1) * w / out.width()));
                MapPicture.average(image, x0, y0, x1, y1, mean);
                int color = 0;
                for (int c = 0; c < 3; c++) {
                    double opaque = mean[3] / 255, behind = BEHIND >> 16 - 8 * c & 255;
                    color = color << 8 | (int) Math.round(mean[c] * opaque + behind * (1 - opaque));
                }
                out.set(x, y, color);
            }
        }
        return out;
    }
}
