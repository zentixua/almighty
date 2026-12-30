/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.util.MathUtil;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.MeshBuilder;
import ua.zentix.almighty.web.spi.MeshFormat;
import ua.zentix.almighty.web.spi.MeshMode;

import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.parser.Gradient;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;

import ua.zentix.almighty.web.parser.CSS;

public class Graph {
    static final int MAX_REPEAT_PERIODS = 4096;
    private static final int SEGMENTS = 12;
    private static final int TOTAL_STEPS = SEGMENTS * 4;
    private static final float[] COS_TABLE = new float[TOTAL_STEPS + 1];
    private static final float[] SIN_TABLE = new float[TOTAL_STEPS + 1];

    private static final float SHADOW_SIGMA_PER_BLUR = 0.5f;

    private static final float SHADOW_EXTENT_PER_BLUR = 1.5f;
    private static final float INV_SQRT_2 = (float) (1.0 / Math.sqrt(2.0));
    private static final int SHADOW_MIN_BANDS = 4;
    private static final int SHADOW_MAX_BANDS = 6;
    private static final float SHADOW_BAND_PIXELS = 8f;

    private static final ConstColorResolver CONST_COLOR_RESOLVER = new ConstColorResolver();
    private static boolean batchActive = false;
    private static boolean batchHasVertices = false;
    private static boolean batchStarted = false;
    private static boolean batchDepthTest = true;

    static {
        double stepAngle = 360.0 / TOTAL_STEPS;
        for (int i = 0; i <= TOTAL_STEPS; i++) {
            double angleRad = Math.toRadians(i * stepAngle);
            COS_TABLE[i] = (float) Math.cos(angleRad);
            SIN_TABLE[i] = (float) Math.sin(angleRad);
        }
    }

    public static void vtx(MeshBuilder mesh, Matrix4f mat, float x, float y, int color, float alphaMultiplier) {
        ensureBatchStarted();

        if (mesh == null) mesh = Base.getMesh();
        if (mesh == null) return;
        mesh.vertex(mat, x, y, color, alphaMultiplier);
        if (batchActive) batchHasVertices = true;
    }

    public static void vtx(MeshBuilder mesh, Matrix4f mat, float x, float y, int color) {
        vtx(mesh, mat, x, y, color, 1.0f);
    }

    public static void addRect(MeshBuilder mesh, Matrix4f mat, float x0, float y0, float x1, float y1, int color) {
        addRect(mesh, mat, x0, y0, x1, y1, color, color, color, color);
    }

    private static void addRect(MeshBuilder mesh, Matrix4f mat, float x0, float y0, float x1, float y1, int cTL, int cBL, int cBR, int cTR) {
        if (Math.abs(x1 - x0) < 0.001f || Math.abs(y1 - y0) < 0.001f) return;
        vtx(mesh, mat, x0, y0, cTL);
        vtx(mesh, mat, x0, y1, cBL);
        vtx(mesh, mat, x1, y1, cBR);
        vtx(mesh, mat, x0, y0, cTL);
        vtx(mesh, mat, x1, y1, cBR);
        vtx(mesh, mat, x1, y0, cTR);
    }

    private static void addRect(MeshBuilder mesh, Matrix4f mat, float x0, float y0, float x1, float y1, ColorResolver colorRes) {
        if (Math.abs(x1 - x0) < 0.001f || Math.abs(y1 - y0) < 0.001f) return;

        int cTL = colorRes.resolve(x0, y0);
        int cBL = colorRes.resolve(x0, y1);
        int cBR = colorRes.resolve(x1, y1);
        int cTR = colorRes.resolve(x1, y0);

        vtx(mesh, mat, x0, y0, cTL);
        vtx(mesh, mat, x0, y1, cBL);
        vtx(mesh, mat, x1, y1, cBR);
        vtx(mesh, mat, x0, y0, cTL);
        vtx(mesh, mat, x1, y1, cBR);
        vtx(mesh, mat, x1, y0, cTR);
    }

    private static void prepare(MeshBuilder mesh) {
        Base.setPositionColorShader();
    }

    public static void beginBatch() {
        if (batchActive) return;
        ImageDrawer.flushBatch();
        batchActive = true;
        batchHasVertices = false;
        batchStarted = false;
        batchDepthTest = true;
    }

    public static void beginLayeredBatch() {
        endBatch();
        ImageDrawer.flushBatch();
        batchActive = true;
        batchHasVertices = false;
        batchStarted = false;
        batchDepthTest = false;
    }

    public static void endBatch() {
        if (!batchActive) return;
        if (batchStarted) {
            MeshBuilder mesh = Base.getMesh();
            if (mesh != null) {
                // Other deferred backends may have changed the shader since this batch began.
                prepare(mesh);
                mesh.submit();
            }
            // The builder is finalized after submit(); a stale reference would
            // later fail addVertex("Not building!"). Each loader's begin() may
            // allocate a fresh BufferBuilder, so never keep the old one around.
            Base.setMesh(null);
            if (!batchDepthTest) {
                if (Base.isDepthTestEnabled()) {
                    AuiServices.render().enableDepthTest();
                    AuiServices.render().setDepthMask(true);
                } else {
                    AuiServices.render().disableDepthTest();
                    AuiServices.render().setDepthMask(false);
                }
            }
            Base.finishRendering();
            RenderBatchStats.recordGraphFlush();
        }
        batchActive = false;
        batchHasVertices = false;
        batchStarted = false;
        batchDepthTest = true;
    }

    private static void ensureBatchStarted() {
        if (!batchActive || batchStarted) return;
        MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.TRIANGLES, MeshFormat.POSITION_COLOR);
        Base.setMesh(mesh);
        Base.beginRendering();
        if (!batchDepthTest) {
            AuiServices.render().disableDepthTest();
            AuiServices.render().setDepthMask(false);
        }
        prepare(mesh);
        batchStarted = true;
    }

    /**
     * Emits vertices either into the active batch (when batching) or as a single
     * immediate-mode draw. The emitter obtains the current mesh via
     * {@link Base#getMesh()}.
     */
    private static void withBatchOrImmediate(Runnable emitVertices) {
        if (batchActive) {
            emitVertices.run();
            return;
        }
        MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.TRIANGLES, MeshFormat.POSITION_COLOR);
        Base.setMesh(mesh);
        Base.beginRendering();
        prepare(mesh);
        emitVertices.run();
        mesh.submit();
        Base.setMesh(null);
        Base.finishRendering();
    }

    private static MeshBuilder beginImmediateIfNeeded() {
        if (batchActive) return null;
        MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.TRIANGLES, MeshFormat.POSITION_COLOR);
        Base.setMesh(mesh);
        Base.beginRendering();
        prepare(mesh);
        return mesh;
    }

    private static void endImmediateIfNeeded(MeshBuilder immediate) {
        if (immediate == null) return;
        immediate.submit();
        Base.setMesh(null);
        Base.finishRendering();
    }

    public static void drawFillRect(Matrix4f matrix, float x0, float y0, float x1, float y1, int color) {
        MeshBuilder immediate = beginImmediateIfNeeded();
        addRect(Base.getMesh(), matrix, x0, y0, x1, y1, color);
        endImmediateIfNeeded(immediate);
    }

    public static void drawDiamond(Matrix4f matrix, float cx, float cy, float diagonal, int color) {
        int rows = Math.max(1, Math.round(diagonal));
        float half = rows / 2.0f;
        for (int row = 0; row < rows; row++) {
            float distanceFromCenter = Math.abs(row + 0.5f - half) / half;
            float rowWidth = diagonal * (1.0f - distanceFromCenter);
            if (rowWidth <= 0) continue;
            float y = cy - half + row;
            drawFillRect(matrix, cx - rowWidth / 2.0f, y, cx + rowWidth / 2.0f, y + 1f, color);
        }
    }

    public static void drawUnifiedRoundedRect(Matrix4f mat, float x, float y, float w, float h, float[] radii, int color) {
        CONST_COLOR_RESOLVER.color = color;
        MeshBuilder immediate = beginImmediateIfNeeded();
        addUnifiedRoundedRectVertices(Base.getMesh(), mat, x, y, w, h, radii, CONST_COLOR_RESOLVER);
        endImmediateIfNeeded(immediate);
    }

    public static void drawUnifiedRoundedRect(Matrix4f mat, float x, float y, float w, float h, float[] radii, Gradient gradient) {
        drawUnifiedRoundedRect(mat, x, y, w, h, radii, (px, py) -> gradient.getColorAt(px, py, x, y, w, h));
    }

    public static void drawGradientRect(Matrix4f mat, float x, float y, float w, float h, Gradient gradient) {
        if (gradient == null || w <= 0 || h <= 0) return;

        MeshBuilder immediate = beginImmediateIfNeeded();
        addLinearGradientVertices(Base.getMesh(), mat, x, y, w, h, gradient);
        endImmediateIfNeeded(immediate);
    }

    /**
     * A single continuous interval can be represented by a rounded quad, but only
     * when both stops sit at the ends of the box.  The fast path resolves the four
     * corners, so a stop strictly inside (0, 100%) loses its position and the ramp
     * runs the full box instead: {@code linear-gradient(180deg, A 0, B 45%)} paints
     * {@code a(y) = a0·(1 - y/h)} instead of reaching B at 45% (t13 navbar, see
     * .tmp/t13-nav-attribution.md).  Such gradients need the per-stop band geometry.
     */
    public static boolean requiresStopGeometry(Gradient gradient) {
        if (gradient == null) return false;
        if (gradient.hasHardStops() || gradient.stops().size() > 2) return true;
        for (int i = 0; i < gradient.stops().size(); i++) {
            float position = gradient.stops().get(i).position;
            if (position > 0.001f && position < 0.999f) return true;
        }
        return false;
    }

    public static boolean drawAxisAlignedHardStopGradientRect(Matrix4f mat, float x, float y, float w, float h, Gradient gradient) {
        if (gradient == null || w <= 0 || h <= 0 || gradient.stops().size() != 2) return false;
        Gradient.Stop first = gradient.stops().get(0);
        Gradient.Stop second = gradient.stops().get(1);
        if (first.color == second.color) return false;

        float angle = MathUtil.normalizeAngle(gradient.angle());
        boolean vertical = Math.abs(angle - 180f) < 0.01f || Math.abs(angle) < 0.01f;
        boolean horizontal = Math.abs(angle - 90f) < 0.01f || Math.abs(angle - 270f) < 0.01f;
        if (!vertical && !horizontal) return false;

        float axis = vertical ? h : w;
        float firstPos = MathUtil.clamp01(first.position) * axis;
        float secondPos = MathUtil.clamp01(second.position) * axis;
        if (Math.abs(firstPos - secondPos) > 0.001f) return false;

        float stop = Math.max(0f, Math.min(axis, firstPos));
        int beforeColor = first.color;
        int afterColor = second.color;
        boolean reverse = Math.abs(angle) < 0.01f || Math.abs(angle - 270f) < 0.01f;
        if (reverse) {
            stop = axis - stop;
            beforeColor = second.color;
            afterColor = first.color;
        }

        MeshBuilder immediate = beginImmediateIfNeeded();
        addAxisAlignedHardStopVertices(Base.getMesh(), mat, x, y, w, h, vertical, stop, beforeColor, afterColor);
        endImmediateIfNeeded(immediate);
        return true;
    }

    public static boolean drawAxisAlignedStopGradientRect(Matrix4f mat, float x, float y, float w, float h, Gradient gradient) {
        if (gradient == null || w <= 0 || h <= 0 || gradient.stops().size() < 2) return false;

        float angle = MathUtil.normalizeAngle(gradient.angle());
        boolean vertical = Math.abs(angle - 180f) < 0.01f || Math.abs(angle) < 0.01f;
        boolean horizontal = Math.abs(angle - 90f) < 0.01f || Math.abs(angle - 270f) < 0.01f;
        if (!vertical && !horizontal) return false;

        MeshBuilder immediate = beginImmediateIfNeeded();
        addAxisAlignedStopGradientVertices(Base.getMesh(), mat, x, y, w, h, gradient, vertical, angle);
        endImmediateIfNeeded(immediate);
        return true;
    }

    private static void addAxisAlignedStopGradientVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float w, float h,
                                                           Gradient gradient, boolean vertical, float angle) {
        float axis = vertical ? h : w;
        boolean reverse = Math.abs(angle) < 0.01f || Math.abs(angle - 270f) < 0.01f;
        Gradient.Stop first = gradient.stops().get(0);
        Gradient.Stop last = gradient.stops().get(gradient.stops().size() - 1);
        float period = last.position - first.position;
        if (gradient.repeating() && period > 0.0001f) {
            int startCycle = (int) Math.floor(-first.position / period);
            int endCycle = repeatCycleEnd(startCycle, (int) Math.ceil((1f - first.position) / period));
            for (int cycle = startCycle; cycle < endCycle; cycle++) {
                float offset = cycle * period;
                for (int i = 0; i < gradient.stops().size() - 1; i++) {
                    Gradient.Stop start = gradient.stops().get(i);
                    Gradient.Stop end = gradient.stops().get(i + 1);
                    float a = (start.position + offset) * axis;
                    float b = (end.position + offset) * axis;
                    float from = Math.max(0f, a);
                    float to = Math.min(axis, b);
                    if (to - from <= 0.001f) continue;
                    int colorFrom = lerpColor(start.color, end.color, (from - a) / (b - a));
                    int colorTo = lerpColor(start.color, end.color, (to - a) / (b - a));
                    if (reverse) {
                        float rf = axis - to;
                        to = axis - from;
                        from = rf;
                        int tmp = colorFrom;
                        colorFrom = colorTo;
                        colorTo = tmp;
                    }
                    addAxisAlignedSegment(mesh, mat, x, y, w, h, vertical, from, to, colorFrom, colorTo);
                }
            }
            return;
        }
        float firstPosition = MathUtil.clamp01(first.position) * axis;
        float lastPosition = MathUtil.clamp01(last.position) * axis;
        addAxisAlignedSegment(mesh, mat, x, y, w, h, vertical,
                reverse ? axis - firstPosition : 0, reverse ? axis : firstPosition, first.color, first.color);
        addAxisAlignedSegment(mesh, mat, x, y, w, h, vertical,
                reverse ? 0 : lastPosition, reverse ? axis - lastPosition : axis, last.color, last.color);
        for (int i = 0; i < gradient.stops().size() - 1; i++) {
            Gradient.Stop start = gradient.stops().get(i);
            Gradient.Stop end = gradient.stops().get(i + 1);
            float a = MathUtil.clamp01(start.position) * axis;
            float b = MathUtil.clamp01(end.position) * axis;
            if (Math.abs(b - a) <= 0.001f) continue;
            float from = Math.min(a, b);
            float to = Math.max(a, b);
            int colorFrom = a <= b ? start.color : end.color;
            int colorTo = a <= b ? end.color : start.color;
            if (reverse) {
                float rf = axis - to;
                float rt = axis - from;
                from = rf;
                to = rt;
                int tmp = colorFrom;
                colorFrom = colorTo;
                colorTo = tmp;
            }
            addAxisAlignedSegment(mesh, mat, x, y, w, h, vertical, from, to, colorFrom, colorTo);
        }
    }

    private static void addAxisAlignedSegment(MeshBuilder mesh, Matrix4f mat, float x, float y, float w, float h,
                                              boolean vertical, float from, float to, int colorFrom, int colorTo) {
        if (to - from <= 0.001f) return;
        if (vertical ? addProjectedThinBand(mesh, mat, x, y + from, x + w, y + to, colorFrom, colorTo)
                : addProjectedThinBand(mesh, mat, x + from, y, x + to, y + h, colorFrom, colorTo)) return;
        if (colorFrom == colorTo) {
            if (vertical) addRect(mesh, mat, x, y + from, x + w, y + to, colorFrom);
            else addRect(mesh, mat, x + from, y, x + to, y + h, colorFrom);
            return;
        }
        // Endpoint colors are already known; avoid a resolver allocation and preserve subpixel ramps.
        if (vertical) addRect(mesh, mat, x, y + from, x + w, y + to, colorFrom, colorTo, colorTo, colorFrom);
        else addRect(mesh, mat, x + from, y, x + to, y + h, colorFrom, colorFrom, colorTo, colorTo);
    }

    static boolean addProjectedThinBand(MeshBuilder mesh, Matrix4f mat, float x0, float y0, float x1, float y1,
                                        int colorFrom, int colorTo) {
        if (mat.isAffine() || Math.abs(mat.m01()) > 0.00001f || Math.abs(mat.m03()) > 0.00001f) return false;
        var top = mat.transformProject(new Vector3f(x0, y0, 0));
        var bottom = mat.transformProject(new Vector3f(x0, y1, 0));
        float scaleX = (float) (AuiServices.client().getWindowWidth() / Math.max(1, AuiServices.client().getScaledWidth()));
        float scaleY = (float) (AuiServices.client().getWindowHeight() / Math.max(1, AuiServices.client().getScaledHeight()));
        if (!(scaleX > 0) || !(scaleY > 0)) return false;
        top.mul(scaleX, scaleY, 1);
        bottom.mul(scaleX, scaleY, 1);
        float height = bottom.y - top.y;
        if (!Float.isFinite(height) || height <= 0) return false;
        var rightTop = mat.transformProject(new Vector3f(x1, y0, 0)).mul(scaleX, scaleY, 1);
        var rightBottom = mat.transformProject(new Vector3f(x1, y1, 0)).mul(scaleX, scaleY, 1);
        boolean column = height > 1;
        if (column && (rightTop.x - top.x > 1 || rightBottom.x - bottom.x > 1
                || rightTop.x <= top.x || rightBottom.x <= bottom.x)) return false;
        if (((colorFrom | colorTo) >>> 24) == 0) return true;
        if ((colorFrom >>> 24) == 0) colorFrom = colorTo & 0xFFFFFF;
        if ((colorTo >>> 24) == 0) colorTo = colorFrom & 0xFFFFFF;
        Matrix4f identity = new Matrix4f().scaling(1 / scaleX, 1 / scaleY, 1);
        if (column) {
            int color = (int) Color.mixColors(colorFrom, colorTo, 0.5);
            for (int row = (int) Math.floor(top.y); row < Math.ceil(bottom.y); row++) {
                float start = Math.max(top.y, row);
                float end = Math.min(bottom.y, row + 1);
                float t = ((start + end) * 0.5f - top.y) / height;
                float left = top.x + (bottom.x - top.x) * t;
                float right = rightTop.x + (rightBottom.x - rightTop.x) * t;
                for (int col = (int) Math.floor(left); col < Math.ceil(right); col++) {
                    float coverage = (Math.min(right, col + 1) - Math.max(left, col)) * (end - start);
                    int alpha = Math.round((color >>> 24) * coverage);
                    addRect(mesh, identity, col, row, col + 1, row + 1, (color & 0xFFFFFF) | (alpha << 24));
                }
            }
            return true;
        }
        // Integrate subpixel coverage instead of losing a compressed gradient between pixel centers.
        for (int row = (int) Math.floor(top.y); row < Math.ceil(bottom.y); row++) {
            float start = Math.max(top.y, row);
            float end = Math.min(bottom.y, row + 1);
            float t = ((start + end) * 0.5f - top.y) / height;
            int color = (int) Color.mixColors(colorFrom, colorTo, t);
            int alpha = Math.round((color >>> 24) * (end - start));
            color = (color & 0xFFFFFF) | (alpha << 24);
            float left = top.x + (bottom.x - top.x) * t;
            float right = rightTop.x + (rightBottom.x - rightTop.x) * t;
            addRect(mesh, identity, left, row, right, row + 1, color);
        }
        return true;
    }

    private static void addAxisAlignedHardStopVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float w, float h,
                                                       boolean vertical, float stop, int beforeColor, int afterColor) {
        if (vertical) {
            if (stop > 0.001f) addRect(mesh, mat, x, y, x + w, y + stop, beforeColor);
            if (h - stop > 0.001f) addRect(mesh, mat, x, y + stop, x + w, y + h, afterColor);
        } else {
            if (stop > 0.001f) addRect(mesh, mat, x, y, x + stop, y + h, beforeColor);
            if (w - stop > 0.001f) addRect(mesh, mat, x + stop, y, x + w, y + h, afterColor);
        }
    }

    /**
     * Emits one clipped polygon for every CSS color-stop interval.  The old
     * implementation sampled hard stops in 0.5px cells, making vertex count
     * proportional to pixel area.  A linear gradient is affine, so clipping
     * the rectangle against each stop interval preserves the same result with
     * O(number of intervals) vertices, including diagonal and hard-stop gradients.
     * Repeating gradients emit each stop interval once per visible period.
     */
    private static void addLinearGradientVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float w, float h,
                                                  Gradient gradient) {
        List<Gradient.Stop> stops = gradient.stops();
        if (stops.isEmpty()) return;
        if (stops.size() == 1) {
            addRect(mesh, mat, x, y, x + w, y + h, stops.get(0).color);
            return;
        }

        GradientScratch scratch = GRADIENT_SCRATCH.get();
        // A backend can re-enter drawing while emitting a vertex. Never overwrite its caller's polygon.
        if (scratch.inUse) scratch = new GradientScratch();
        scratch.inUse = true;
        try {
            gradientRectangle(scratch.rectangle, x, y, w, h, gradient.angle());
            Gradient.Stop first = stops.get(0);
            Gradient.Stop last = stops.get(stops.size() - 1);
            float period = last.position - first.position;
            if (gradient.repeating() && period > 0.0001f) {
                int startCycle = (int) Math.floor(-first.position / period);
                int endCycle = repeatCycleEnd(startCycle, (int) Math.ceil((1f - first.position) / period));
                for (int cycle = startCycle; cycle < endCycle; cycle++) {
                    float offset = cycle * period;
                    for (int i = 0; i < stops.size() - 1; i++) {
                        Gradient.Stop start = stops.get(i);
                        Gradient.Stop end = stops.get(i + 1);
                        addGradientBand(mesh, mat, scratch, start.position + offset, end.position + offset,
                                start.color, end.color);
                    }
                }
                return;
            }
            float firstPosition = MathUtil.clamp01(first.position);
            addGradientBand(mesh, mat, scratch, 0f, firstPosition, first.color, first.color);
            for (int i = 0; i < stops.size() - 1; i++) {
                Gradient.Stop start = stops.get(i);
                Gradient.Stop end = stops.get(i + 1);
                addGradientBand(mesh, mat, scratch, MathUtil.clamp01(start.position), MathUtil.clamp01(end.position), start.color, end.color);
            }
            addGradientBand(mesh, mat, scratch, MathUtil.clamp01(last.position), 1f, last.color, last.color);
        } finally {
            scratch.inUse = false;
        }
    }

    static int repeatCycleEnd(int startCycle, int endCycle) {
        if ((long) endCycle - startCycle <= MAX_REPEAT_PERIODS) return endCycle;
        return startCycle + MAX_REPEAT_PERIODS;
    }

    private static void gradientRectangle(float[] rectangle, float x, float y, float w, float h, float angle) {
        double radians = Math.toRadians(90f - angle);
        float cos = (float) Math.cos(radians);
        float sin = (float) Math.sin(radians);
        float centerX = x + w * 0.5f;
        float centerY = y + h * 0.5f;
        float maxDistance = Math.abs(w * 0.5f * cos) + Math.abs(h * 0.5f * sin);
        if (maxDistance <= 0.0001f) maxDistance = 1f;
        for (int i = 0; i < 4; i++) {
            float px = i >= 2 ? x + w : x;
            float py = i == 1 || i == 2 ? y + h : y;
            rectangle[i * 3] = px;
            rectangle[i * 3 + 1] = py;
            rectangle[i * 3 + 2] = MathUtil.clamp01(0.5f
                    + ((px - centerX) * cos + (py - centerY) * -sin) / (maxDistance * 2f));
        }
    }

    private static void addGradientBand(MeshBuilder mesh, Matrix4f mat, GradientScratch scratch,
                                        float from, float to, int fromColor, int toColor) {
        if (to - from <= 0.0001f || to <= 0f || from >= 1f) return;
        int count = clipGradientPolygon(scratch.rectangle, 4, scratch.first, from, true);
        count = clipGradientPolygon(scratch.first, count, scratch.second, to, false);
        if (count < 3) return;
        float[] polygon = scratch.second;
        int anchorColor = gradientBandColor(polygon[2], from, to, fromColor, toColor);
        for (int i = 1; i < count - 1; i++) {
            vtx(mesh, mat, polygon[0], polygon[1], anchorColor);
            emitGradientVertex(mesh, mat, polygon, i * 3, from, to, fromColor, toColor);
            emitGradientVertex(mesh, mat, polygon, (i + 1) * 3, from, to, fromColor, toColor);
        }
    }

    private static int clipGradientPolygon(float[] source, int count, float[] target,
                                            float boundary, boolean keepAbove) {
        if (count == 0) return 0;
        int written = 0;
        int previous = (count - 1) * 3;
        boolean previousInside = keepAbove ? source[previous + 2] >= boundary : source[previous + 2] <= boundary;
        for (int current = 0; current < count * 3; current += 3) {
            boolean currentInside = keepAbove ? source[current + 2] >= boundary : source[current + 2] <= boundary;
            if (currentInside != previousInside) {
                float delta = source[current + 2] - source[previous + 2];
                float ratio = Math.abs(delta) <= 0.000001f ? 0f : (boundary - source[previous + 2]) / delta;
                target[written++] = source[previous] + (source[current] - source[previous]) * ratio;
                target[written++] = source[previous + 1] + (source[current + 1] - source[previous + 1]) * ratio;
                target[written++] = boundary;
            }
            if (currentInside) {
                target[written++] = source[current];
                target[written++] = source[current + 1];
                target[written++] = source[current + 2];
            }
            previous = current;
            previousInside = currentInside;
        }
        return written / 3;
    }

    private static void emitGradientVertex(MeshBuilder mesh, Matrix4f mat, float[] polygon, int offset,
                                            float from, float to, int fromColor, int toColor) {
        vtx(mesh, mat, polygon[offset], polygon[offset + 1],
                gradientBandColor(polygon[offset + 2], from, to, fromColor, toColor));
    }

    private static int gradientBandColor(float t, float from, float to, int fromColor, int toColor) {
        if (fromColor == toColor) return fromColor;
        return lerpColor(fromColor, toColor, MathUtil.clamp01((t - from) / Math.max(0.000001f, to - from)));
    }

    private static void drawUnifiedRoundedRect(Matrix4f mat, float x, float y, float w, float h, float[] radii, ColorResolver colorRes) {
        withBatchOrImmediate(() -> {
            MeshBuilder mesh = Base.getMesh();
            addUnifiedRoundedRectVertices(mesh, mat, x, y, w, h, radii, colorRes);
        });
    }

    public static void addUnifiedRoundedRectVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float width, float height, float[] radii, int color) {
        CONST_COLOR_RESOLVER.color = color;
        addUnifiedRoundedRectVertices(mesh, mat, x, y, width, height, radii, CONST_COLOR_RESOLVER);
    }

    static float[] expandRadii(float[] radii) {
        if (radii == null) return new float[8];
        if (radii.length >= 8) return radii;
        float[] expanded = new float[8];
        for (int i = 0; i < 4; i++) {
            float v = i < radii.length ? radii[i] : 0;
            expanded[i * 2] = v;
            expanded[i * 2 + 1] = v;
        }
        return expanded;
    }

    public static void addUnifiedRoundedRectVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float width, float height, float[] radii, ColorResolver colorRes) {
        if (width <= 0 || height <= 0) return;
        float[] r = expandRadii(radii);
        float tlH = r[0], tlV = r[1], trH = r[2], trV = r[3];
        float brH = r[4], brV = r[5], blH = r[6], blV = r[7];

        if (tlH + trH > width || blH + brH > width || tlV + blV > height || trV + brV > height
                || Math.max(tlV, trV) + Math.max(blV, brV) > height) {
            addClippedRoundedRectVertices(mesh, mat, x, y, width, height, r, colorRes);
            return;
        }

        if (tlH > 0 && tlV > 0) addCorner(mesh, mat, x + tlH, y + tlV, tlH, tlV, SEGMENTS * 2, colorRes);
        if (trH > 0 && trV > 0) addCorner(mesh, mat, x + width - trH, y + trV, trH, trV, SEGMENTS * 3, colorRes);
        if (brH > 0 && brV > 0) addCorner(mesh, mat, x + width - brH, y + height - brV, brH, brV, 0, colorRes);
        if (blH > 0 && blV > 0) addCorner(mesh, mat, x + blH, y + height - blV, blH, blV, SEGMENTS, colorRes);

        float maxTopR = Math.max(tlV, trV), maxBottomR = Math.max(blV, brV);

        addRect(mesh, mat, x + tlH, y, x + width - trH, y + maxTopR, colorRes);
        addRect(mesh, mat, x + blH, y + height - maxBottomR, x + width - brH, y + height, colorRes);

        float midY1 = y + maxTopR, midY2 = y + height - maxBottomR;
        if (midY1 < midY2) addRect(mesh, mat, x, midY1, x + width, midY2, colorRes);

        if (maxTopR > tlV) addRect(mesh, mat, x, y + tlV, x + tlH, y + maxTopR, colorRes);
        if (maxTopR > trV) addRect(mesh, mat, x + width - trH, y + trV, x + width, y + maxTopR, colorRes);
        if (maxBottomR > blV) addRect(mesh, mat, x, y + height - maxBottomR, x + blH, y + height - blV, colorRes);
        if (maxBottomR > brV)
            addRect(mesh, mat, x + width - brH, y + height - maxBottomR, x + width, y + height - brV, colorRes);
    }

    private static void addClippedRoundedRectVertices(MeshBuilder mesh, Matrix4f mat,
                                                     float x, float y, float width, float height,
                                                     float[] radii, ColorResolver colorRes) {
        float[] polygon = new float[(TOTAL_STEPS + 8) * 3];
        float[] clipped = new float[polygon.length];
        for (int i = 0; i < 4; i++) {
            polygon[i * 3] = i >= 2 ? x + width : x;
            polygon[i * 3 + 1] = i == 1 || i == 2 ? y + height : y;
        }
        int count = 4;
        for (int corner = 0; corner < 4 && count >= 3; corner++) {
            float rx = radii[corner * 2], ry = radii[corner * 2 + 1];
            if (rx <= 0 || ry <= 0) continue;
            float cx = corner == 0 || corner == 3 ? x + rx : x + width - rx;
            float cy = corner < 2 ? y + ry : y + height - ry;
            int start = (corner + 2) % 4 * SEGMENTS;
            for (int i = start; i < start + SEGMENTS && count >= 3; i++) {
                float ax = cx + COS_TABLE[i] * rx, ay = cy + SIN_TABLE[i] * ry;
                float dx = (COS_TABLE[i + 1] - COS_TABLE[i]) * rx;
                float dy = (SIN_TABLE[i + 1] - SIN_TABLE[i]) * ry;
                for (int vertex = 0; vertex < count * 3; vertex += 3) {
                    polygon[vertex + 2] = dx * (polygon[vertex + 1] - ay) - dy * (polygon[vertex] - ax);
                }
                count = clipGradientPolygon(polygon, count, clipped, 0, true);
                float[] swap = polygon;
                polygon = clipped;
                clipped = swap;
            }
        }
        if (count < 3) return;
        int anchorColor = colorRes.resolve(polygon[0], polygon[1]);
        for (int i = 1; i < count - 1; i++) {
            vtx(mesh, mat, polygon[0], polygon[1], anchorColor);
            vtx(mesh, mat, polygon[i * 3], polygon[i * 3 + 1],
                    colorRes.resolve(polygon[i * 3], polygon[i * 3 + 1]));
            vtx(mesh, mat, polygon[(i + 1) * 3], polygon[(i + 1) * 3 + 1],
                    colorRes.resolve(polygon[(i + 1) * 3], polygon[(i + 1) * 3 + 1]));
        }
    }

    public static void addEllipseGeometry(MeshBuilder mesh, Matrix4f mat, float cx, float cy, float rx, float ry, int color) {
        for (int i = 0; i < TOTAL_STEPS; i++) {
            vtx(mesh, mat, cx, cy, color);
            vtx(mesh, mat, cx + COS_TABLE[i] * rx, cy + SIN_TABLE[i] * ry, color);
            vtx(mesh, mat, cx + COS_TABLE[i + 1] * rx, cy + SIN_TABLE[i + 1] * ry, color);
        }
    }

    private static void addCorner(MeshBuilder mesh, Matrix4f mat, float cx, float cy, float r, int startIndex, int color) {
        CONST_COLOR_RESOLVER.color = color;
        addCorner(mesh, mat, cx, cy, r, r, startIndex, CONST_COLOR_RESOLVER);
    }

    private static void addCorner(MeshBuilder mesh, Matrix4f mat, float cx, float cy, float rx, float ry, int startIndex, ColorResolver colorRes) {
        int centerColor = colorRes.resolve(cx, cy);

        for (int i = 0; i < SEGMENTS; i++) {
            int idx0 = startIndex + i;
            int idx1 = startIndex + i + 1;

            if (idx1 >= TOTAL_STEPS) idx1 -= TOTAL_STEPS;

            float x0 = cx + COS_TABLE[idx0] * rx;
            float y0 = cy + SIN_TABLE[idx0] * ry;
            float x1 = cx + COS_TABLE[idx1] * rx;
            float y1 = cy + SIN_TABLE[idx1] * ry;

            int c0 = colorRes.resolve(x0, y0);
            int c1 = colorRes.resolve(x1, y1);

            vtx(mesh, mat, cx, cy, centerColor);
            vtx(mesh, mat, x0, y0, c0);
            vtx(mesh, mat, x1, y1, c1);
        }
    }

    public static void drawUnifiedShadow(Matrix4f mat, float x, float y, float w, float h, float[] radii,
                                         float offsetX, float offsetY, float spread, float blur,
                                         int innerColor, int outerColor) {
        withBatchOrImmediate(() -> addOuterShadowVertices(Base.getMesh(), mat, x, y, w, h, radii,
                offsetX, offsetY, spread, blur, innerColor, outerColor));
    }

    private static void addOuterShadowVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float width, float height,
                                               float[] radii, float offsetX, float offsetY, float spread, float blur,
                                               int inC, int outC) {
        if (blur <= 0.001f) return;

        float shiftTop = spread - offsetY;
        float shiftRight = spread + offsetX;
        float shiftBottom = spread + offsetY;
        float shiftLeft = spread - offsetX;

        float shift = Math.max(Math.max(shiftTop, shiftRight), Math.max(shiftBottom, shiftLeft));
        float extent = Math.max(0f, shift) + blur * SHADOW_EXTENT_PER_BLUR;
        int bands = shadowBandCount(extent);
        for (int i = 0; i < bands; i++) {
            addShadowRingBand(mesh, mat, x, y, width, height, radii, extent * i / bands, extent * (i + 1) / bands,
                    blur, inC, outC, shiftTop, shiftRight, shiftBottom, shiftLeft);
        }
    }

    public static void addUnifiedShadowRingVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float width, float height, float[] radii, float blur, int inC, int outC) {
        addOuterShadowVertices(mesh, mat, x, y, width, height, radii, 0f, 0f, 0f, blur, inC, outC);
    }

    private static void addShadowRingBand(MeshBuilder mesh, Matrix4f mat, float x, float y, float width, float height,
                                          float[] radii, float inner, float outer, float blur, int inC, int outC,
                                          float shiftTop, float shiftRight, float shiftBottom, float shiftLeft) {
        float[] r = expandRadii(radii);
        float tlH = r[0], tlV = r[1], trH = r[2], trV = r[3];
        float brH = r[4], brV = r[5], blH = r[6], blV = r[7];

        int topIn = shadowEdgeColor(inC, outC, inner, shiftTop, blur);
        int topOut = shadowEdgeColor(inC, outC, outer, shiftTop, blur);
        int rightIn = shadowEdgeColor(inC, outC, inner, shiftRight, blur);
        int rightOut = shadowEdgeColor(inC, outC, outer, shiftRight, blur);
        int bottomIn = shadowEdgeColor(inC, outC, inner, shiftBottom, blur);
        int bottomOut = shadowEdgeColor(inC, outC, outer, shiftBottom, blur);
        int leftIn = shadowEdgeColor(inC, outC, inner, shiftLeft, blur);
        int leftOut = shadowEdgeColor(inC, outC, outer, shiftLeft, blur);

        addRect(mesh, mat, x + tlH, y - outer, x + width - trH, y - inner, topOut, topIn, topIn, topOut);
        addRect(mesh, mat, x + blH, y + height + inner, x + width - brH, y + height + outer, bottomIn, bottomOut, bottomOut, bottomIn);
        addRect(mesh, mat, x - outer, y + tlV, x - inner, y + height - blV, leftOut, leftOut, leftIn, leftIn);
        addRect(mesh, mat, x + width + inner, y + trV, x + width + outer, y + height - brV, rightIn, rightIn, rightOut, rightOut);

        float shiftTL = (shiftTop + shiftLeft) / 2f;
        float shiftTR = (shiftTop + shiftRight) / 2f;
        float shiftBR = (shiftBottom + shiftRight) / 2f;
        float shiftBL = (shiftBottom + shiftLeft) / 2f;
        if ((tlH > 0 && tlV > 0) || outer > 0)
            addCornerShadow(mesh, mat, x + tlH, y + tlV, tlH + inner, tlV + inner, tlH + outer, tlV + outer, SEGMENTS * 2, shadowEdgeColor(inC, outC, inner, shiftTL, blur), shadowEdgeColor(inC, outC, outer, shiftTL, blur));
        if ((trH > 0 && trV > 0) || outer > 0)
            addCornerShadow(mesh, mat, x + width - trH, y + trV, trH + inner, trV + inner, trH + outer, trV + outer, SEGMENTS * 3, shadowEdgeColor(inC, outC, inner, shiftTR, blur), shadowEdgeColor(inC, outC, outer, shiftTR, blur));
        if ((brH > 0 && brV > 0) || outer > 0)
            addCornerShadow(mesh, mat, x + width - brH, y + height - brV, brH + inner, brV + inner, brH + outer, brV + outer, 0, shadowEdgeColor(inC, outC, inner, shiftBR, blur), shadowEdgeColor(inC, outC, outer, shiftBR, blur));
        if ((blH > 0 && blV > 0) || outer > 0)
            addCornerShadow(mesh, mat, x + blH, y + height - blV, blH + inner, blV + inner, blH + outer, blV + outer, SEGMENTS, shadowEdgeColor(inC, outC, inner, shiftBL, blur), shadowEdgeColor(inC, outC, outer, shiftBL, blur));
    }

    private static void addCornerShadow(MeshBuilder mesh, Matrix4f mat, float cx, float cy, float rInX, float rInY, float rOutX, float rOutY, int startIndex, int inC, int outC) {
        for (int i = 0; i < SEGMENTS; i++) {
            int idx0 = startIndex + i;
            int idx1 = startIndex + i + 1;
            if (idx1 >= TOTAL_STEPS) idx1 -= TOTAL_STEPS;

            float c0 = COS_TABLE[idx0], s0 = SIN_TABLE[idx0];
            float c1 = COS_TABLE[idx1], s1 = SIN_TABLE[idx1];

            float ix0 = cx + c0 * rInX, iy0 = cy + s0 * rInY;
            float ix1 = cx + c1 * rInX, iy1 = cy + s1 * rInY;
            float ox0 = cx + c0 * rOutX, oy0 = cy + s0 * rOutY;
            float ox1 = cx + c1 * rOutX, oy1 = cy + s1 * rOutY;

            vtx(mesh, mat, ix0, iy0, inC);
            vtx(mesh, mat, ox0, oy0, outC);
            vtx(mesh, mat, ix1, iy1, inC);
            vtx(mesh, mat, ox0, oy0, outC);
            vtx(mesh, mat, ox1, oy1, outC);
            vtx(mesh, mat, ix1, iy1, inC);
        }
    }

    private static int shadowBandCount(float extent) {
        return Math.max(SHADOW_MIN_BANDS, Math.min(SHADOW_MAX_BANDS, Math.round(extent / SHADOW_BAND_PIXELS)));
    }

    private static int shadowEdgeColor(int inC, int outC, float distance, float shift, float blur) {
        return shadowRingColor(inC, outC, normalCdf((shift - distance) / (blur * SHADOW_SIGMA_PER_BLUR)));
    }

    private static int shadowRingColor(int inC, int outC, float coverage) {
        int alphaIn = (inC >>> 24) & 0xFF;
        int alphaOut = (outC >>> 24) & 0xFF;
        int alpha = Math.round(alphaIn * coverage + alphaOut * (1f - coverage));
        return (Math.max(0, Math.min(255, alpha)) << 24) | (inC & 0x00FFFFFF);
    }

    private static float normalCdf(float x) {
        float z = x * INV_SQRT_2;
        float t = 1f / (1f + 0.3275911f * Math.abs(z));
        float poly = t * (0.254829592f + t * (-0.284496736f + t * (1.421413741f + t * (-1.453152027f + t * 1.061405429f))));
        float erf = 1f - poly * (float) Math.exp(-z * z);
        return 0.5f * (1f + (z < 0 ? -erf : erf));
    }

    public static void drawComplexRoundedBorder(Matrix4f mat, float x, float y, float w, float h, float[] radii, float[] borders, int[] colors) {
        withBatchOrImmediate(() ->
                addComplexRoundedBorderVertices(Base.getMesh(), mat, x, y, w, h, radii, borders, colors));
    }

    private static void addComplexRoundedBorderVertices(MeshBuilder mesh, Matrix4f mat, float x, float y, float w, float h, float[] radii, float[] borders, int[] colors) {
        float tW = borders[0], rW = borders[1], bW = borders[2], lW = borders[3];
        int tC = colors[0], rC = colors[1], bC = colors[2], lC = colors[3];
        float[] r = expandRadii(radii);
        float tlH = r[0], tlV = r[1], trH = r[2], trV = r[3];
        float brH = r[4], brV = r[5], blH = r[6], blV = r[7];

        boolean tlRound = tlH > 0 && tlV > 0;
        boolean trRound = trH > 0 && trV > 0;
        boolean brRound = brH > 0 && brV > 0;
        boolean blRound = blH > 0 && blV > 0;

        boolean tlMiter = !tlRound && tW > 0 && lW > 0;
        boolean trMiter = !trRound && tW > 0 && rW > 0;
        boolean brMiter = !brRound && rW > 0 && bW > 0;
        boolean blMiter = !blRound && bW > 0 && lW > 0;

        if (tW > 0)
            addRect(mesh, mat, x + (tlRound ? tlH : tlMiter ? lW : 0), y, x + w - (trRound ? trH : trMiter ? rW : 0), y + tW, tC);
        if (bW > 0)
            addRect(mesh, mat, x + (blRound ? blH : blMiter ? lW : 0), y + h - bW, x + w - (brRound ? brH : brMiter ? rW : 0), y + h, bC);
        if (lW > 0)
            addRect(mesh, mat, x, y + (tlRound ? tlV : tlMiter ? tW : 0), x + lW, y + h - (blRound ? blV : blMiter ? bW : 0), lC);
        if (rW > 0)
            addRect(mesh, mat, x + w - rW, y + (trRound ? trV : trMiter ? tW : 0), x + w, y + h - (brRound ? brV : brMiter ? bW : 0), rC);

        if (tlRound)
            addComplexCorner(mesh, mat, x + tlH, y + tlV, tlH, tlV, lW, tW, SEGMENTS * 2, (lW > 0 ? lC : tC), (tW > 0 ? tC : lC));
        else if (tlMiter) addMiteredCorner(mesh, mat, x, y, x + lW, y + tW, tC, lC);
        if (trRound)
            addComplexCorner(mesh, mat, x + w - trH, y + trV, trH, trV, rW, tW, SEGMENTS * 3, (tW > 0 ? tC : rC), (rW > 0 ? rC : tC));
        else if (trMiter) addMiteredCorner(mesh, mat, x + w, y, x + w - rW, y + tW, tC, rC);
        if (brRound)
            addComplexCorner(mesh, mat, x + w - brH, y + h - brV, brH, brV, rW, bW, 0, (rW > 0 ? rC : bC), (bW > 0 ? bC : rC));
        else if (brMiter) addMiteredCorner(mesh, mat, x + w, y + h, x + w - rW, y + h - bW, bC, rC);
        if (blRound)
            addComplexCorner(mesh, mat, x + blH, y + h - blV, blH, blV, lW, bW, SEGMENTS, (bW > 0 ? bC : lC), (lW > 0 ? lC : bC));
        else if (blMiter) addMiteredCorner(mesh, mat, x, y + h, x + lW, y + h - bW, bC, lC);
    }

    private static void addMiteredCorner(MeshBuilder mesh, Matrix4f mat, float ox, float oy, float ix, float iy, int horizontalColor, int verticalColor) {
        vtx(mesh, mat, ox, oy, horizontalColor);
        vtx(mesh, mat, ix, oy, horizontalColor);
        vtx(mesh, mat, ix, iy, horizontalColor);

        vtx(mesh, mat, ox, oy, verticalColor);
        vtx(mesh, mat, ox, iy, verticalColor);
        vtx(mesh, mat, ix, iy, verticalColor);
    }

    public static void drawCursor(Matrix4f mat, float x, float y, float height, int color, long lastBlinkTime) {
        boolean blink = (System.currentTimeMillis() - lastBlinkTime) % 1000 < 500;
        if (blink) {
            withBatchOrImmediate(() -> {
                MeshBuilder mesh = Base.getMesh();
                addRect(mesh, mat, x - 0.7f, y, x, y + height, color | 0xFF000000);
            });
        }
    }

    private static void addComplexCorner(MeshBuilder mesh, Matrix4f mat, float cx, float cy, float rx, float ry, float thX, float thY, int startIndex, int cS, int cE) {
        for (int i = 0; i < SEGMENTS; i++) {
            int idx1 = startIndex + i;
            int idx2 = startIndex + i + 1;
            if (idx2 >= TOTAL_STEPS) idx2 -= TOTAL_STEPS;

            float cos1 = COS_TABLE[idx1], sin1 = SIN_TABLE[idx1];
            float cos2 = COS_TABLE[idx2], sin2 = SIN_TABLE[idx2];

            float t1 = (float) i / SEGMENTS;
            float t2 = (float) (i + 1) / SEGMENTS;

            float inRx = Math.max(0, rx - thX), inRy = Math.max(0, ry - thY);

            int color1 = lerpColor(cS, cE, t1);
            int color2 = lerpColor(cS, cE, t2);

            vtx(mesh, mat, cx + cos1 * rx, cy + sin1 * ry, color1);
            vtx(mesh, mat, cx + cos1 * inRx, cy + sin1 * inRy, color1);
            vtx(mesh, mat, cx + cos2 * inRx, cy + sin2 * inRy, color2);
            vtx(mesh, mat, cx + cos1 * rx, cy + sin1 * ry, color1);
            vtx(mesh, mat, cx + cos2 * inRx, cy + sin2 * inRy, color2);
            vtx(mesh, mat, cx + cos2 * rx, cy + sin2 * ry, color2);
        }
    }

    private static int lerpColor(int c1, int c2, float t) {
        if (c1 == c2) return c1;
        int a1 = (c1 >> 24) & 0xFF, r1 = (c1 >> 16) & 0xFF, g1 = (c1 >> 8) & 0xFF, b1 = c1 & 0xFF;
        int a2 = (c2 >> 24) & 0xFF, r2 = (c2 >> 16) & 0xFF, g2 = (c2 >> 8) & 0xFF, b2 = c2 & 0xFF;
        return ((int) (a1 + (a2 - a1) * t) << 24) |
                ((int) (r1 + (r2 - r1) * t) << 16) |
                ((int) (g1 + (g2 - g1) * t) << 8) |
                (int) (b1 + (b2 - b1) * t);
    }

    @FunctionalInterface
    public interface ColorResolver {
        int resolve(float x, float y);
    }

    private static final class ConstColorResolver implements ColorResolver {
        int color;

        @Override
        public int resolve(float x, float y) {
            return color;
        }
    }

    private static final ThreadLocal<GradientScratch> GRADIENT_SCRATCH = ThreadLocal.withInitial(GradientScratch::new);

    private static final class GradientScratch {
        final float[] rectangle = new float[4 * 3];
        // A convex rectangle clipped by two half-planes has at most six vertices;
        // two spare slots also accommodate vertices exactly on a clipping boundary.
        final float[] first = new float[8 * 3];
        final float[] second = new float[8 * 3];
        boolean inUse;
    }
}
