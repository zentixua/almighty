/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.canvas;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.render.Base;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

public class OffscreenCanvas extends Canvas {
    public OffscreenCanvas(int width, int height) {
        super(null);
        setWidth(width);
        setHeight(height);
    }

    public CanvasImageBitmap transferToImageBitmap() {
        BufferedImage surface = getSurface();
        BufferedImage snapshot = new BufferedImage(getWidth(), getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = snapshot.createGraphics();
        try {
            Canvas.applyGraphicsDefaults(g);
            g.drawImage(surface, 0, 0, null);
        } finally {
            g.dispose();
        }
        getContext("2d").clear();
        return new CanvasImageBitmap(snapshot);
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
    }
}
