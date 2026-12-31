/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.canvas;

import java.awt.geom.AffineTransform;
import java.awt.Paint;
import java.awt.TexturePaint;
import java.awt.image.BufferedImage;
import java.awt.geom.Rectangle2D;
import java.util.Locale;

public class CanvasPattern {
    private BufferedImage image;
    private final String repetition;
    private AffineTransform transform = new AffineTransform();

    public CanvasPattern(BufferedImage image, String repetition) {
        this.image = image;
        this.repetition = normalizeRepetition(repetition);
    }

    private static String normalizeRepetition(String value) {
        if (value == null || value.isBlank()) return "repeat";
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "repeat-x", "repeat-y", "no-repeat" -> normalized;
            default -> "repeat";
        };
    }

    Paint toPaint() {
        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
            return null;
        }
        return new TexturePaint(image, new Rectangle2D.Double(0, 0, image.getWidth(), image.getHeight()));
    }

    public String getRepetition() {
        return repetition;
    }

    public void setTransform(double a, double b, double c, double d, double e, double f) {
        transform = new AffineTransform(a, b, c, d, e, f);
    }

    public void resetTransform() {
        transform = new AffineTransform();
    }

    AffineTransform getTransform() {
        return new AffineTransform(transform);
    }

    public void setTransform(Object matrix) {
        transform = DOMMatrix.from(matrix);
    }

    public long pixels() {
        return image == null ? 0 : (long) image.getWidth() * image.getHeight();
    }

    /** Let go: whoever draws with it hears so. */
    public void gone() {
        image = null;
    }

    BufferedImage getImage() {
        if (image == null) throw new IllegalStateException("this pattern was let go: a page's patterns hold at most 4194304 pixels together, a canvas of 2048 x 2048. Make one once, and smaller");
        return image;
    }
}
