/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.parser.Gradient;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.image.ImageHandle;
import ua.zentix.almighty.web.style.Background;
import ua.zentix.almighty.web.style.MaskImage;

public final class MaskImagePainter {
    /**
     * Paints one resolved mask layer into the currently bound target.
     *
     * @return how the layer resolved; {@link LayerPaint#UNAVAILABLE} means the layer
     * can never contribute mask content
     */
    public static LayerPaint paintLayer(Element target, PoseStack poseStack, MaskImage.ResolvedLayer resolved) {
        Background.Layer layer = resolved.layer();
        if (layer == null) return LayerPaint.UNAVAILABLE;
        boolean isGradient = layer.gradient != null;
        if (!isGradient) {
            if (!layer.hasDrawableContent()) return LayerPaint.UNAVAILABLE;

            if (!ImageDrawer.isTextureReady(layer.imagePath, target)) {
                return loadingOrUnavailable(layer.imagePath, target);
            }
        }

        Rect rect = Rect.of(target);
        float[] origin = boxArea(rect, resolved.origin());
        if (origin[2] <= 0 || origin[3] <= 0) return LayerPaint.UNAVAILABLE;
        boolean clipped = !"no-clip".equals(resolved.clip());
        float[] clip = clipped ? boxArea(rect, resolved.clip()) : null;
        float[] clipRadii = clipped ? boxRadii(rect, resolved.clip(), clip[2], clip[3]) : null;

        poseStack.pushPose();
        try {
            Base.applyTransform(poseStack, target);
            if (clipped) {
                Mask.pushMask(poseStack, clip[0], clip[1], clip[2], clip[3], clipRadii);
            }
            try {
                if (isGradient) {
                    paintGradientLayer(poseStack, origin[0], origin[1], origin[2], origin[3], layer);
                } else {
                    ImageDrawer.drawComplexBackground(poseStack, origin[0], origin[1], origin[2], origin[3], layer, target);
                }
            } finally {
                if (clipped) {
                    Mask.popMask(poseStack, clip[0], clip[1], clip[2], clip[3], clipRadii);
                }
            }
        } finally {
            poseStack.popPose();
        }
        return LayerPaint.PAINTED;
    }

    private static LayerPaint loadingOrUnavailable(String path, Element requester) {
        ImageHandle handle = ImageAsyncHandler.INSTANCE.request(path, requester, false);
        if (handle == null) return LayerPaint.UNAVAILABLE;
        return switch (handle.state()) {
            case FAILED, READY -> LayerPaint.UNAVAILABLE;
            default -> LayerPaint.PENDING;
        };
    }

    private static float[] boxArea(Rect rect, String box) {
        Position p = rect.getBodyRectPosition();
        Size s = rect.getBodyRectSize();
        return switch (box) {
            case "padding-box" -> new float[]{(float) p.x, (float) p.y, (float) s.width(), (float) s.height()};
            case "content-box" -> new float[]{
                    (float) (p.x + rect.box.getPaddingLeft()),
                    (float) (p.y + rect.box.getPaddingTop()),
                    (float) (s.width() - rect.box.getPaddingHorizontal()),
                    (float) (s.height() - rect.box.getPaddingVertical())};
            default -> new float[]{
                    (float) (p.x - rect.box.getBorderLeft()),
                    (float) (p.y - rect.box.getBorderTop()),
                    (float) (s.width() + rect.box.getBorderHorizontal()),
                    (float) (s.height() + rect.box.getBorderVertical())};
        };
    }

    private static float[] boxRadii(Rect rect, String box, float w, float h) {
        return switch (box) {
            case "padding-box" -> rect.getBodyRadius();
            case "content-box" -> rect.getContentRadius();
            default -> rect.paintBox().getCalculatedRadii(w, h);
        };
    }

    private static void paintGradientLayer(PoseStack poseStack, float x, float y, float w, float h,
                                           Background.Layer layer) {
        ImageDrawer.GradientTile tile = ImageDrawer.resolveGradientTile(layer, w, h);
        Graph.endBatch();
        Graph.beginBatch();
        Gradient scaled = layer.gradient.scaledTo(tile.width(), tile.height());
        for (float ix = tile.startX(); ix < tile.endX(); ix += tile.width()) {
            for (float iy = tile.startY(); iy < tile.endY(); iy += tile.height()) {
                boolean drawn = Graph.drawAxisAlignedHardStopGradientRect(PoseMatrices.of(poseStack),
                        x + ix, y + iy, tile.width(), tile.height(), scaled);
                if (!drawn) {
                    drawn = Graph.drawAxisAlignedStopGradientRect(PoseMatrices.of(poseStack),
                            x + ix, y + iy, tile.width(), tile.height(), scaled);
                }
                if (!drawn) {
                    Graph.drawGradientRect(PoseMatrices.of(poseStack),
                            x + ix, y + iy, tile.width(), tile.height(), scaled);
                }
            }
        }
        Graph.endBatch();
        Graph.beginBatch();
    }

    public enum LayerPaint {
        PAINTED,
        PENDING,
        UNAVAILABLE
    }

}
