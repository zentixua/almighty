/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.resource.Font;
import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.style.Text;

import java.awt.font.LineMetrics;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class FontDrawer {
    private static final String[] RETIRED_PROPERTIES = {
            "almighty.fontRaster.targetPhysical",
            "almighty.fontRaster.aaMode",
            "almighty.fontRaster.composite",
            "almighty.fontRaster.filter",
            "almighty.fontRaster.quadMode",
            "almighty.fontRaster.fractionalMetrics",
            "almighty.fontRaster.alphaGamma",
            "almighty.fontRaster.alphaScale",
            "almighty.fontRaster.alphaCap",
            "almighty.fontRaster.alphaRemap",
            "almighty.fontRaster.source",
            "almighty.fontRaster.strokeControl",
            "almighty.fontRaster.frc",
    };

    private static final ThreadLocal<ArrayDeque<Double>> PIXEL_SCALE_STACK =
            ThreadLocal.withInitial(ArrayDeque::new);
    private static final ThreadLocal<ArrayDeque<Boolean>> PAINT_COMPLETENESS =
            ThreadLocal.withInitial(ArrayDeque::new);

    private static final ThreadLocal<LineScratch> LINE_SCRATCH = ThreadLocal.withInitial(LineScratch::new);

    static {
        warnRetiredTuning();
    }

    private static void warnRetiredTuning() {
        ArrayList<String> set = new ArrayList<>();
        for (String key : RETIRED_PROPERTIES) {
            String value = System.getProperty(key);
            if (value == null || value.isBlank()) {
                value = System.getenv(key.replace('.', '_').toUpperCase(Locale.ROOT));
            }
            if (value != null && !value.isBlank()) set.add(key);
        }
        if (!set.isEmpty()) {
            String atlas = System.getProperty("almighty.fontRaster.atlasSize");
            ApricityUI.LOGGER.warn(
                    "[AUI Font] these font raster tunables no longer take effect (glyphs are now cached per-glyph"
                            + " and rasterized 1:1 at their on-screen size): {}{}",
                    set,
                    atlas == null ? "" : "; apricityui.fontRaster.atlasSize is still honored");
        }
    }

    public static void beginPaintCompletenessTracking() {
        PAINT_COMPLETENESS.get().push(Boolean.TRUE);
    }

    public static void markPaintIncomplete() {
        ArrayDeque<Boolean> stack = PAINT_COMPLETENESS.get();
        if (stack.isEmpty()) return;
        stack.pop();
        stack.push(Boolean.FALSE);
    }

    public static boolean endPaintCompletenessTracking() {
        ArrayDeque<Boolean> stack = PAINT_COMPLETENESS.get();
        if (stack.isEmpty()) return false;
        boolean complete = stack.pop();
        if (stack.isEmpty()) PAINT_COMPLETENESS.remove();
        return complete;
    }

    public static void pushDocumentPixelScale(double scale) {
        double safe = scale > 0 && Double.isFinite(scale) ? scale : 1.0d;
        PIXEL_SCALE_STACK.get().push(safe);
    }

    public static void popDocumentPixelScale() {
        ArrayDeque<Double> stack = PIXEL_SCALE_STACK.get();
        if (!stack.isEmpty()) stack.pop();
    }

    private static double currentPixelScale() {
        ArrayDeque<Double> stack = PIXEL_SCALE_STACK.get();
        if (stack.isEmpty()) return 1.0d;
        Double scale = stack.peek();
        return scale != null && scale > 0 && Double.isFinite(scale) ? scale : 1.0d;
    }

    public static void beginFrame() {
        GlyphCache.beginFrame();
        drainCompletedRasters();
    }

    public static void drainCompletedRasters() {
        int[] state = GlyphCache.storageState();
        RenderBatchStats.setFontStorageState(state[0], state[1], GlyphCache.cachedGlyphs(), state[2] != 0);
    }

    public static void clearCache() {
        GlyphCache.clear();
    }

    public static int evictFontGlyphs(java.awt.Font replaced) {
        return GlyphCache.evictFont(replaced);
    }

    public static void drawFont(PoseStack poseStack, Element element) {
        Text text = Text.of(element);
        if (element != null) text.color = new Color(Text.getFontColor(element));
        drawFont(poseStack, text, Rect.of(element).position);
    }

    public static void drawFont(PoseStack poseStack, Text text, Position position) {
        drawFont(poseStack, text, position, Double.NaN);
    }

    /**
     * Baseline-anchored variant used by normal-flow text runs: position.y is
     * the CSS line-box top and each backend anchors its rendered baseline at
     * position.y + baselineOffset.
     */
    public static void drawFontOnBaseline(PoseStack poseStack, Text text, Position position, double baselineOffset) {
        drawFont(poseStack, text, position, baselineOffset);
    }

    private static void drawFont(PoseStack poseStack, Text text, Position position, double baselineOffset) {
        if (text == null || position == null) return;
        String content = text.content;
        if (content == null || content.isEmpty()) return;

        boolean nativeFont = text.fontFamily == null || "unset".equals(text.fontFamily);
        // Native glyphs use the loader's shared buffers, outside AUI's local batches.
        if (nativeFont) Base.commitDraws();
        try {
            List<Text.Shadow> shadows = text.shadows;
            int minimumAlpha = nativeFont && !shadows.isEmpty() ? AuiServices.client().minimumDefaultFontAlpha() : 1;
            for (int index = shadows.size() - 1; index >= 0; index--) {
                drawTextShadow(poseStack, text, content, position, baselineOffset, shadows.get(index), minimumAlpha);
            }
            drawContent(poseStack, text, content, position, baselineOffset);
        } finally {
            if (nativeFont) Base.commitDraws();
        }
    }

    private static void drawTextShadow(PoseStack poseStack, Text text, String content, Position position,
                                       double baselineOffset, Text.Shadow shadow, int minimumAlpha) {
        int color = shadow.color().getValue();
        if ((color >>> 24) < minimumAlpha) return;

        Color previousColor = text.color;
        Color previousStrokeColor = text.strokeColor;
        Color shadowColor = new Color(color);
        try {
            text.color = shadowColor;
            // Shadow the complete painted glyph, including a configured text stroke.
            text.strokeColor = shadowColor;
            if (shadow.blurRadius() <= 0) {
                drawContent(poseStack, text, content,
                        new Position(position.x + shadow.offsetX(), position.y + shadow.offsetY()), baselineOffset);
                return;
            }

            for (TextShadowBlur.Tap tap : TextShadowBlur.taps()) {
                int tapColor = TextShadowBlur.colorForTap(color, tap.weight());
                if ((tapColor >>> 24) < minimumAlpha) continue;
                shadowColor.set(tapColor);
                double x = position.x + shadow.offsetX() + tap.xScale() * shadow.blurRadius();
                double y = position.y + shadow.offsetY() + tap.yScale() * shadow.blurRadius();
                drawContent(poseStack, text, content, new Position(x, y), baselineOffset);
            }
        } finally {
            text.color = previousColor;
            text.strokeColor = previousStrokeColor;
        }
    }

    private static void drawContent(PoseStack poseStack, Text text, String content, Position position, double baselineOffset) {
        if (text.fontFamily == null || "unset".equals(text.fontFamily)) {
            drawDefaultFontLines(poseStack, text, content, position, baselineOffset);
        } else {
            drawCustomFontLines(poseStack, text, content, position, baselineOffset);
        }
    }

    private static void drawDefaultFontLines(PoseStack poseStack, Text text, String content,
                                             Position position, double baselineOffset) {
        boolean baselineAnchored = !Double.isNaN(baselineOffset);
        double y = position.y;
        int len = content.length();
        int start = 0;
        while (start <= len) {
            int nl = content.indexOf('\n', start);
            String line = nl < 0 ? (start < len ? content.substring(start) : "") : content.substring(start, nl);
            if (!line.isEmpty()) {
                Position drawPosition = baselineAnchored
                        ? new Position(position.x, y + baselineOffset - Text.renderedAscent(text))
                        : new Position(position.x, y);
                AuiServices.client().drawDefaultFont(poseStack, text, line, drawPosition);
            }
            if (nl < 0) break;
            y += text.lineHeight;
            start = nl + 1;
        }
    }

    private static void drawCustomFontLines(PoseStack poseStack, Text text, String content,
                                            Position position, double baselineOffset) {
        double pixelScale = currentPixelScale();
        double drawScale = 1.0d / pixelScale;
        double size = text.renderedFontSize();
        if (size <= 0 || !Double.isFinite(size)) return;

        float rasterSize = (float) Math.max(1.0d, size * pixelScale);
        int fontStyle = fontStyleOf(text);
        int strokeRaster = Math.max(0, (int) Math.ceil(text.strokeWidth * pixelScale));
        boolean baselineAnchored = !Double.isNaN(baselineOffset);

        double baselineOffsetFromTop = Text.renderedBaselineOffset(text);
        double lineHeight = text.lineHeight;
        double y = position.y;
        int len = content.length();
        int start = 0;
        while (start <= len) {
            int nl = content.indexOf('\n', start);
            String line = nl < 0 ? (start < len ? content.substring(start) : "") : content.substring(start, nl);
            if (!line.isEmpty()) {
                double baselineY = baselineAnchored ? y + baselineOffset : y + baselineOffsetFromTop;

                drawGlyphLine(poseStack, text, line, position.x, y,
                        baselineAnchored ? Double.NaN : lineHeight, baselineY,
                        rasterSize, drawScale, fontStyle, strokeRaster);
            }
            if (nl < 0) break;
            y += lineHeight;
            start = nl + 1;
        }
    }

    private static int fontStyleOf(Text text) {
        int fontStyle = java.awt.Font.PLAIN;
        if (text.isBold()) fontStyle |= java.awt.Font.BOLD;
        if (text.isOblique()) fontStyle |= java.awt.Font.ITALIC;
        return fontStyle;
    }

    private static void drawGlyphLine(PoseStack poseStack, Text text, String line,
                                      double originX, double lineTop, double lineHeight, double baselineY,
                                      float rasterSize, double drawScale, int fontStyle, int strokeRaster) {
        List<Font.FontRun> runs = Font.planFontRuns(text.fontFamily, fontStyle, rasterSize, line);
        if (runs.isEmpty()) return;

        int count = line.codePointCount(0, line.length());
        if (count <= 0) return;

        LineScratch scratch = LINE_SCRATCH.get();
        GlyphCache.Glyph[] fills = scratch.fills(count);
        GlyphCache.Glyph[] strokes = strokeRaster > 0 ? scratch.strokes(count) : null;
        double[] penX = scratch.penX(count);

        double res = 1.0d / drawScale;
        double snapOrigin = Math.round(originX * res) / res;
        double letterSpacing = text.letterSpacing;
        double cursor = snapOrigin;
        int index = 0;
        java.awt.Font firstFont = null;

        double inkTop = Double.POSITIVE_INFINITY;
        double inkBottom = Double.NEGATIVE_INFINITY;
        for (Font.FontRun run : runs) {
            if (run == null || run.font() == null || run.text() == null) continue;
            if (firstFont == null) firstFont = run.font();
            String runText = run.text();
            for (int offset = 0; offset < runText.length() && index < count; ) {
                int cp = runText.codePointAt(offset);
                GlyphCache.Glyph fill = GlyphCache.entry(run.font(), cp, 0);
                fills[index] = fill;
                GlyphCache.Glyph stroke = strokes == null ? null : GlyphCache.entry(run.font(), cp, strokeRaster);
                if (strokes != null) strokes[index] = stroke;
                if ((fill != null && fill.hasInk && !fill.drawable())
                        || (stroke != null && stroke.hasInk && !stroke.drawable())) {
                    markPaintIncomplete();
                }
                penX[index] = cursor;
                index++;
                if (fill != null) {

                    cursor += fill.advance() * drawScale + letterSpacing;
                    if (fill.hasInk) {
                        inkTop = Math.min(inkTop, fill.inkTop() * drawScale);
                        inkBottom = Math.max(inkBottom, (fill.inkTop() + fill.inkHeight()) * drawScale);
                    }
                }
                offset += Character.charCount(cp);
            }
        }

        double lineBaselineOriginal = baselineY;
        if (!Double.isNaN(lineHeight) && inkBottom > inkTop) {
            double inkCenter = (inkTop + inkBottom) / 2.0d;
            double desiredInkCenter = (lineTop - baselineY) + lineHeight / 2.0d;
            lineBaselineOriginal = baselineY + (desiredInkCenter - inkCenter);
        }
        double snapBaseline = Math.round(lineBaselineOriginal * res) / res;

        int mainColor = text.color == null ? 0xFFFFFFFF : text.color.getValue();
        int strokeColor = text.strokeColor == null ? 0xFF000000 : text.strokeColor.getValue();

        if (strokes != null && ((strokeColor >>> 24) != 0)) {
            for (int i = 0; i < index; i++) {
                GlyphCache.Glyph entry = strokes[i];
                if (entry == null || !entry.drawable()) continue;
                drawGlyphImage(poseStack, entry, penX[i], snapBaseline, drawScale, strokeColor);
            }
        }
        if ((mainColor >>> 24) != 0) {
            for (int i = 0; i < index; i++) {
                GlyphCache.Glyph entry = fills[i];
                if (entry == null || !entry.drawable()) continue;
                drawGlyphImage(poseStack, entry, penX[i], snapBaseline, drawScale, mainColor);
            }
        }

        drawDecorations(poseStack, text, snapOrigin, snapBaseline, cursor - snapOrigin, drawScale, fills, penX, index,
                firstFont, mainColor);
    }

    private static void drawGlyphImage(PoseStack poseStack, GlyphCache.Glyph entry,
                                       double penX, double baselineY, double drawScale, int tintArgb) {
        int pad = entry.pad();
        double res = 1.0d / drawScale;
        double imageLeft = penX + (entry.inkLeft() - pad) * drawScale;
        double imageTop = baselineY + (entry.inkTop() - pad) * drawScale;
        double left = Math.round(imageLeft * res) / res;
        double top = Math.round(imageTop * res) / res;
        double right = Math.round((imageLeft + entry.imageWidth() * drawScale) * res) / res;
        double bottom = Math.round((imageTop + entry.imageHeight() * drawScale) * res) / res;
        float x = (float) left;
        float y = (float) top;
        float w = (float) (right - left);
        float h = (float) (bottom - top);
        if (w <= 0f || h <= 0f) return;
        ImageDrawer.drawWithUvWindow(poseStack, entry.location(),
                x, y, w, h, true,
                entry.textureWidth(), entry.textureHeight(),
                entry.regionX(), entry.regionY(), entry.imageWidth(), entry.imageHeight(), tintArgb);
    }

    private static void drawDecorations(PoseStack poseStack, Text text, double originX, double baselineY,
                                        double lineAdvanceLogical, double drawScale,
                                        GlyphCache.Glyph[] fills, double[] penX, int count,
                                        java.awt.Font rasterFont, int tintArgb) {
        if ((!text.isUnderlined() && !text.isStrikethrough()) || (tintArgb >>> 24) == 0) return;

        double thickness = 1.0d;
        double underlineOffset = 1.0d;
        double strikethroughOffset = -0.5d;
        double strikethroughThickness = 1.0d;
        if (rasterFont != null) {

            LineMetrics lm = rasterFont.getLineMetrics("Hg", GlyphCache.FRC);
            thickness = Math.max(1.0d, lm.getUnderlineThickness() * drawScale);
            underlineOffset = Math.max(1.0d, lm.getUnderlineOffset() * drawScale);
            strikethroughOffset = lm.getStrikethroughOffset() * drawScale;
            strikethroughThickness = Math.max(1.0d, lm.getStrikethroughThickness() * drawScale);
        }
        double left = originX;
        double right = originX + lineAdvanceLogical;
        for (int i = 0; i < count; i++) {
            GlyphCache.Glyph entry = fills[i];
            if (entry == null || !entry.hasInk) continue;
            double inkLeft = penX[i] + entry.inkLeft() * drawScale;
            double inkRight = inkLeft + entry.inkWidth() * drawScale;
            left = Math.min(left, inkLeft);
            right = Math.max(right, inkRight);
        }

        double pad = Math.max(1.0d, Math.ceil(thickness));
        double x = left - pad;
        double width = Math.max(0.0d, right - left) + pad * 2.0d;

        if (text.isUnderlined()) {
            drawSolidRect(poseStack, x, baselineY + underlineOffset, width, thickness, tintArgb);
        }
        if (text.isStrikethrough()) {
            drawSolidRect(poseStack, x, baselineY + strikethroughOffset, width, strikethroughThickness, tintArgb);
        }
    }

    private static void drawSolidRect(PoseStack poseStack, double x, double y, double width, double height, int tintArgb) {
        if (width <= 0 || height <= 0) return;
        ImageDrawer.drawWithUvWindow(poseStack, GlyphCache.whiteTile(),
                (float) x, (float) y, (float) width, (float) height, true,
                1, 1, 0, 0, 1, 1, tintArgb);
    }

    private static final class LineScratch {
        private GlyphCache.Glyph[] fills = new GlyphCache.Glyph[0];
        private GlyphCache.Glyph[] strokes = new GlyphCache.Glyph[0];
        private double[] penX = new double[0];

        GlyphCache.Glyph[] fills(int count) {
            if (fills.length < count) fills = new GlyphCache.Glyph[count];
            Arrays.fill(fills, 0, count, null);
            return fills;
        }

        GlyphCache.Glyph[] strokes(int count) {
            if (strokes.length < count) strokes = new GlyphCache.Glyph[count];
            Arrays.fill(strokes, 0, count, null);
            return strokes;
        }

        double[] penX(int count) {
            if (penX.length < count) penX = new double[count];
            return penX;
        }
    }
}
