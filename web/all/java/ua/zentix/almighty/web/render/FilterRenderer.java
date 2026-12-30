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
import ua.zentix.almighty.web.spi.AuiRenderService;
import ua.zentix.almighty.web.spi.FboHandle;
import ua.zentix.almighty.web.spi.MeshBuilder;
import ua.zentix.almighty.web.spi.MeshFormat;
import ua.zentix.almighty.web.spi.MeshMode;
import ua.zentix.almighty.web.style.Filter;
import ua.zentix.almighty.web.style.MaskImage;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.viewport.ApricityViewport;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Stack;

public class FilterRenderer {
    private static final Stack<FboHandle> fboStack = new Stack<>();
    private static final List<FboHandle> fboPool = new ArrayList<>();
    private static final List<FboHandle> backdropPool = new ArrayList<>();
    private static final float MAX_REASONABLE_BACKDROP_BLUR = 32.0f;
    private static FboHandle mainRenderTarget;
    private static FboHandle screenRenderTarget;
    private static int poolPointer = 0;
    private static int backdropPoolPointer = 0;
    /**
     * Optional external backdrop used by mix-blend-mode and backdrop-filter.
     */
    private static FboHandle compositingReference;
    private static boolean stencilCapabilityResolved;
    private static boolean stencilAvailable = true;

    /**
     * Returns whether AUI may allocate/use a stencil attachment for the
     * current GL context. Desktop OpenGL keeps the existing path; GLES is
     * conservatively treated as unavailable because some Android drivers
     * reject Minecraft's depth/stencil framebuffer combination.
     */
    public static boolean isStencilAvailable() {
        resolveStencilCapability();
        return stencilAvailable;
    }

    /**
     * Latches stencil off for this client session after a framebuffer rejects
     * the attachment. Callers must do this before returning to the render loop
     * so later masks use their scissor fallback instead of retrying the failure.
     */
    public static void markStencilUnavailable(String reason, RuntimeException failure) {
        stencilCapabilityResolved = true;
        if (!stencilAvailable) return;
        stencilAvailable = false;
        if (failure == null) {
            ApricityUI.LOGGER.warn(
                    "[ApricityUI] stencil masks are unavailable ({}); using scissor fallback",
                    reason
            );
        } else {
            ApricityUI.LOGGER.warn(
                    "[ApricityUI] stencil masks are unavailable ({}); using scissor fallback",
                    reason,
                    failure
            );
        }
    }

    private static void resolveStencilCapability() {
        if (stencilCapabilityResolved) return;

        // Resolve lazily from the render thread, after a context exists. If a
        // test/headless context cannot answer the query, preserve the desktop
        // behavior rather than disabling stencil for the whole process.
        stencilCapabilityResolved = true;
        try {
            if (!AuiServices.render().supportsStencil()) {
                stencilAvailable = false;
                ApricityUI.LOGGER.warn("[ApricityUI] stencil masks are unavailable on this render backend; using scissor fallback");
                return;
            }
            String version = AuiServices.render().getGLVersionString();
            if (version != null && version.toLowerCase(Locale.ROOT).contains("opengl es")) {
                stencilAvailable = false;
                ApricityUI.LOGGER.warn(
                        "[ApricityUI] OpenGL ES detected ({}); disabling stencil-backed masks for compatibility",
                        version
                );
            }
        } catch (RuntimeException ignored) {
            stencilAvailable = true;
        }
    }

    private static final Stack<Mask.TargetState> targetMaskStack = new Stack<>();

    public static void beginFrame() {
        BackgroundPainter.beginFrame();
        warnOffscreenLeak("beginFrame");
        discardOffscreenLayers();
        mainRenderTarget = AuiServices.render().getMainRenderTarget();
        poolPointer = 0;
        backdropPoolPointer = 0;
        PageGuard.layers = 0;
        // The reference is a frame-scoped backdrop source. Holding an FBO
        // from the previous frame can sample a destroyed or resized target.
        compositingReference = null;
    }

    public static void endFrame() {
        warnOffscreenLeak("endFrame");
        discardOffscreenLayers();
        compositingReference = null;
    }

    private static void discardOffscreenLayers() {
        while (!fboStack.isEmpty()) {
            fboStack.pop();
            restoreParentTarget(fboStack.isEmpty() ? mainRenderTarget : fboStack.peek(), targetMaskStack.pop());
        }
    }

    private static void restoreParentTarget(FboHandle target, Mask.TargetState state) {
        if (target != null) AuiServices.render().bindWrite(target, true);
        Mask.restoreTargetState(state);
    }

    public static void pushFilter() {
        // Pending parent draws must land in the parent target before the child
        // filter binds its offscreen target. Otherwise they inherit the child's opacity.

        Base.commitDraws();

        if (fboStack.isEmpty()) {
            mainRenderTarget = getCurrentTarget();
        }
        PageGuard.layer(fboStack.size());
        poolPointer = fboStack.size();

        FboHandle temp;
        double width = AuiServices.client().getWindowWidth();
        double height = AuiServices.client().getWindowHeight();

        if (poolPointer < fboPool.size()) {
            temp = fboPool.get(poolPointer);
            if (temp.width != (int) width || temp.height != (int) height) {
                AuiServices.render().destroyBuffers(temp);
                temp = AuiServices.render().createOffscreenTarget((int) width, (int) height, true);
                fboPool.set(poolPointer, temp);
            }
        } else {
            temp = AuiServices.render().createOffscreenTarget((int) width, (int) height, true);
            fboPool.add(temp);
        }
        poolPointer++;

        Mask.TargetState parentState = Mask.beginOffscreen();
        try {
            AuiServices.render().clear(temp, 0f, 0f, 0f, 0f);
            AuiServices.render().bindWrite(temp, false);
        } catch (RuntimeException | Error failure) {
            restoreParentTarget(fboStack.isEmpty() ? mainRenderTarget : fboStack.peek(), parentState);
            throw failure;
        }
        targetMaskStack.push(parentState);
        fboStack.push(temp);
    }

    private static void warnOffscreenLeak(String phase) {
        if (fboStack.isEmpty()) return;
        if (!Boolean.getBoolean("almighty.test.logRenderPhases")) return;
        ApricityUI.LOGGER.warn(
                "[AUI Filter] offscreen compositing layer leaked at {}: depth={} (subtree content will be dropped)",
                phase,
                fboStack.size()
        );
    }

    private static final ThreadLocal<Stack<FboHandle>> SCREEN_TARGETS = ThreadLocal.withInitial(Stack::new);

    public static AuiRenderService.RenderStateScope pushScreenTarget(FboHandle target) {
        Stack<FboHandle> targets = SCREEN_TARGETS.get();
        targets.push(target);
        return () -> {
            if (!targets.isEmpty()) targets.pop();
            if (targets.isEmpty()) SCREEN_TARGETS.remove();
        };
    }

    public static FboHandle getCurrentTarget() {
        if (!fboStack.isEmpty()) return fboStack.peek();
        Stack<FboHandle> targets = SCREEN_TARGETS.get();
        return targets.isEmpty() ? AuiServices.render().getMainRenderTarget() : targets.peek();
    }

    public static void popMaskImage(Element target, PoseStack poseStack) {
        if (fboStack.isEmpty()) return;
        Base.commitDraws();

        FboHandle contentFbo = fboStack.peek();
        try {
            List<MaskImage.ResolvedLayer> layers = MaskImage.layersOf(target);
            pushFilter();
            FboHandle maskFbo = fboStack.peek();
            MaskPaintResult paint;
            try {
                paint = paintMaskLayers(target, poseStack, layers, maskFbo);
            } finally {
                try {
                    Base.commitDraws();
                } finally {
                    fboStack.pop();
                    restoreParentTarget(contentFbo, targetMaskStack.pop());
                }
            }
            if (!paint.painted() && !paint.pending()) return;
            if (paint.painted()) {
                drawMaskBlit(maskFbo, MaskImage.effectiveLuminance(layers));
            }
            AuiServices.render().resolveTarget(contentFbo);
            fboStack.pop();
            Mask.TargetState parentState = targetMaskStack.pop();
            FboHandle parentFbo = fboStack.isEmpty() ? mainRenderTarget : fboStack.peek();
            try {
                restoreParentTarget(parentFbo, parentState);
                drawWithShader(contentFbo, contentFbo, Filter.FilterState.EMPTY, 1.0f);
            } finally {
                restoreParentTarget(parentFbo, parentState);
            }
        } finally {
            if (!fboStack.isEmpty() && fboStack.peek() == contentFbo) {
                fboStack.pop();
                restoreParentTarget(fboStack.isEmpty() ? mainRenderTarget : fboStack.peek(), targetMaskStack.pop());
            }
        }
    }

    private static MaskPaintResult paintMaskLayers(Element target, PoseStack poseStack,
                                                   List<MaskImage.ResolvedLayer> layers, FboHandle maskFbo) {
        boolean painted = false;
        boolean pending = false;
        for (int i = layers.size() - 1; i >= 0; i--) {
            MaskImage.ResolvedLayer layer = layers.get(i);
            AuiRenderService.MaskCompositeOp op = mergeOpOf(layer.composite());
            if (op == null || i == layers.size() - 1) {
                MaskImagePainter.LayerPaint result = MaskImagePainter.paintLayer(target, poseStack, layer);
                painted |= result == MaskImagePainter.LayerPaint.PAINTED;
                pending |= result == MaskImagePainter.LayerPaint.PENDING;
                continue;
            }
            pushFilter();
            FboHandle scratchFbo = fboStack.peek();
            MaskImagePainter.LayerPaint result;
            try {
                result = MaskImagePainter.paintLayer(target, poseStack, layer);
            } finally {
                try {
                    Base.commitDraws();
                } finally {
                    fboStack.pop();
                    restoreParentTarget(maskFbo, targetMaskStack.pop());
                }
            }
            if (result == MaskImagePainter.LayerPaint.PENDING) pending = true;
            if (result == MaskImagePainter.LayerPaint.PAINTED) {
                AuiServices.render().bindWrite(maskFbo, true);
                drawMaskMergeBlit(scratchFbo, op);
                painted = true;
            }
        }
        return new MaskPaintResult(painted, pending);
    }

    private static AuiRenderService.MaskCompositeOp mergeOpOf(String composite) {
        return switch (composite) {
            case "intersect" -> AuiRenderService.MaskCompositeOp.INTERSECT;
            case "subtract" -> AuiRenderService.MaskCompositeOp.SUBTRACT;
            case "exclude" -> AuiRenderService.MaskCompositeOp.EXCLUDE;
            default -> null;
        };
    }

    private static void drawMaskBlit(FboHandle maskFbo, boolean luminance) {
        Object shader = AuiServices.render().getFilterMaskShader(luminance);
        if (shader == null) return;

        withBlendRenderState(true, () -> {
            Base.setShader(shader);
            AuiServices.render().setBlendFuncSeparate(
                    GL11.GL_ZERO, GL11.GL_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_SRC_ALPHA);
            AuiServices.render().bindColorTexture(maskFbo, 0);
            Base.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            AuiServices.render().setShaderUniformFloat("MaskLuminance", luminance ? 1.0f : 0.0f);

            float guiW = (float) AuiServices.client().getScaledWidth();
            float guiH = (float) AuiServices.client().getScaledHeight();
            Base.setProjectionMatrix(orthoProjection(guiW, guiH));

            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, guiH, 0, 0, 0);
            mesh.vertexUV(identity, guiW, guiH, 0, 1, 0);
            mesh.vertexUV(identity, guiW, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    private static void drawMaskMergeBlit(FboHandle scratchFbo, AuiRenderService.MaskCompositeOp op) {
        Object shader = AuiServices.render().getFilterMaskMergeShader(op);
        if (shader == null) return;

        withBlendRenderState(true, () -> {
            Base.setShader(shader);
            int src = op == AuiRenderService.MaskCompositeOp.INTERSECT ? GL11.GL_DST_ALPHA
                    : GL11.GL_ONE_MINUS_DST_ALPHA;
            int dst = op == AuiRenderService.MaskCompositeOp.EXCLUDE
                    ? GL11.GL_ONE_MINUS_SRC_ALPHA : GL11.GL_ZERO;
            AuiServices.render().setBlendFuncSeparate(src, dst, src, dst);
            AuiServices.render().bindColorTexture(scratchFbo, 0);
            Base.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

            float guiW = (float) AuiServices.client().getScaledWidth();
            float guiH = (float) AuiServices.client().getScaledHeight();
            Base.setProjectionMatrix(orthoProjection(guiW, guiH));

            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, guiH, 0, 0, 0);
            mesh.vertexUV(identity, guiW, guiH, 0, 1, 0);
            mesh.vertexUV(identity, guiW, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    public static void popFilter(Filter.FilterState state) {
        popFilter(state, 1.0f);
    }

    /**
     * Clears the external compositing reference and restores parent sampling.
     */
    public static void clearCompositingReference() {
        compositingReference = null;
    }

    /**
     * Returns the currently configured external compositing reference.
     */
    public static FboHandle getCompositingReference() {
        return compositingReference;
    }

    /**
     * Supplies the framebuffer that CSS compositing effects should sample as
     * their backdrop. The reference is never written by AUI; it is copied to
     * an internal snapshot immediately before each pass, which makes it safe
     * to point at the currently bound parent target.
     */
    public static void setCompositingReference(FboHandle reference) {
        compositingReference = reference;
    }

    public static void popFilter(Filter.FilterState state, float dynamicRangeLimit) {
        if (fboStack.isEmpty()) return;

        Base.commitDraws();

        FboHandle currentFbo = fboStack.pop();
        Mask.TargetState parentState = targetMaskStack.pop();
        FboHandle parentFbo = fboStack.isEmpty() ? mainRenderTarget : fboStack.peek();
        Mask.beginOffscreen();
        try {
            FboHandle filteredFbo = prepareFullFilterSource(currentFbo, state.blurRadius());
            FboHandle shadowFbo = state.hasDropShadow()
                    ? prepareFullFilterSource(currentFbo, state.dropShadowBlur()) : currentFbo;
            // The composite samples the layer that was just drawn into; resolve it
            // first so the sampler sees this layer's content rather than the pixels
            // the pooled group held before.
            AuiServices.render().resolveTarget(filteredFbo);
            if (shadowFbo != filteredFbo) AuiServices.render().resolveTarget(shadowFbo);
            restoreParentTarget(parentFbo, parentState);
            drawWithShader(filteredFbo, shadowFbo, state, dynamicRangeLimit);
        } finally {
            backdropPoolPointer = 0;
            restoreParentTarget(parentFbo, parentState);
        }
    }

    /**
     * Composites an isolated element layer using CSS Compositing and Blending
     * Level 1. Both textures are sampled by the shader; fixed-function
     * blending is disabled so darken/lighten/HSL operators and partial alpha
     * use the same formula on every backend.
     */
    public static void popBlend(String mode) {
        if (fboStack.isEmpty()) return;

        Base.commitDraws();
        FboHandle source = fboStack.pop();
        Mask.TargetState parentState = targetMaskStack.pop();
        FboHandle parent = fboStack.isEmpty() ? mainRenderTarget : fboStack.peek();
        Mask.beginOffscreen();
        try {
            if (parent == null) return;
            FboHandle reference = compositingReference != null ? compositingReference : parent;
            FboHandle backdrop = snapshotReference(reference);
            AuiServices.render().resolveTarget(source);
            if (backdrop != null) AuiServices.render().resolveTarget(backdrop);
            restoreParentTarget(parent, parentState);
            drawBlend(source, backdrop, mode);
        } finally {
            backdropPoolPointer = 0;
            restoreParentTarget(parent, parentState);
        }
    }

    private static FboHandle snapshotReference(FboHandle reference) {
        if (reference == null || reference.width <= 0 || reference.height <= 0) return null;
        FboHandle snapshot = acquireBackdropTarget(reference.width, reference.height);
        blitRegion(reference, snapshot, 0, 0, reference.width, reference.height);
        return snapshot;
    }

    private static void drawBlend(FboHandle source, FboHandle backdrop, String mode) {
        Object shader = AuiServices.render().getFilterBlendShader();
        if (shader == null || backdrop == null) {
            // Third-party bridges compiled before the blend SPI can still
            // display the layer with ordinary source-over compositing.
            drawSourceOver(source);
            return;
        }

        withBlendRenderState(false, () -> {
            Base.setShader(shader);
            AuiServices.render().setShaderUniformFloat("BlendMode", CssBlendMode.id(mode));
            AuiServices.render().bindColorTexture(source, 0);
            if (backdrop != null) AuiServices.render().bindColorTexture(backdrop, 1);
            Base.setShaderColor(1, 1, 1, 1);

            float width = (float) AuiServices.client().getScaledWidth();
            float height = (float) AuiServices.client().getScaledHeight();
            Base.setProjectionMatrix(orthoProjection(width, height));
            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, height, 0, 0, 0);
            mesh.vertexUV(identity, width, height, 0, 1, 0);
            mesh.vertexUV(identity, width, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    private static void drawSourceOver(FboHandle source) {
        Object shader = AuiServices.render().getFilterShader();
        if (shader == null) return;
        withBlendRenderState(true, () -> {
            Base.setShader(shader);
            setupUniforms(shader, Filter.FilterState.EMPTY, source, false, true, 1.0f,
                    1.0f / Math.max(1, AuiServices.client().getScaledWidth()),
                    1.0f / Math.max(1, AuiServices.client().getScaledHeight()));
            AuiServices.render().bindColorTexture(source, 0);
            Base.setShaderColor(1, 1, 1, 1);
            float width = (float) AuiServices.client().getScaledWidth();
            float height = (float) AuiServices.client().getScaledHeight();
            Base.setProjectionMatrix(orthoProjection(width, height));
            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, height, 0, 0, 0);
            mesh.vertexUV(identity, width, height, 0, 1, 0);
            mesh.vertexUV(identity, width, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    /**
     * Runs a shader pass with the standard filter blend/depth state.
     */
    private static void withBlendRenderState(boolean enableBlend, Runnable body) {
        Matrix4f oldProjection = new Matrix4f(Base.getProjectionMatrix());
        AuiRenderService.RenderStateScope scope = AuiServices.render().pushFilterRenderState();
        if (scope == null) scope = AuiRenderService.RenderStateScope.NOOP;
        if (enableBlend) {
            AuiServices.render().enableBlend();
            AuiServices.render().setBlendFuncSeparate(
                    GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA
            );
        } else {
            AuiServices.render().disableBlend();
        }
        AuiServices.render().disableDepthTest();
        AuiServices.render().setDepthMask(false);
        AuiServices.render().disableCull();
        try {
            body.run();
        } finally {
            try {
                AuiServices.render().setDepthMask(true);
                if (Base.isDepthTestEnabled()) AuiServices.render().enableDepthTest();
                else AuiServices.render().disableDepthTest();
                Base.setProjectionMatrix(oldProjection);
            } finally {
                scope.close();
            }
        }
    }

    private static void drawWithShader(FboHandle fbo, FboHandle shadowFbo, Filter.FilterState state,
                                       float dynamicRangeLimit) {
        Object shader = AuiServices.render().getFilterShader();

        withBlendRenderState(true, () -> {
            if (shader == null) {
                Base.setPositionColorShader();
            } else {
                Base.setShader(shader);
                // Blur is precomputed as two separable passes. The composite shader
                // only applies the inexpensive color/opacity/shadow operations.
                setupUniforms(shader, state, fbo, false, true, dynamicRangeLimit,
                        1.0f / Math.max(1, AuiServices.client().getScaledWidth()),
                        1.0f / Math.max(1, AuiServices.client().getScaledHeight()));
            }

            AuiServices.render().bindColorTexture(fbo, 0);
            AuiServices.render().bindColorTexture(shadowFbo, 1);
            Base.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);

            float guiW = (float) AuiServices.client().getScaledWidth();
            float guiH = (float) AuiServices.client().getScaledHeight();
            Base.setProjectionMatrix(orthoProjection(guiW, guiH));

            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, guiH, 0, 0, 0);
            mesh.vertexUV(identity, guiW, guiH, 0, 1, 0);
            mesh.vertexUV(identity, guiW, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    public static void renderBackdrop(Element target, PoseStack poseStack) {
        // A backdrop snapshot must include every draw submitted before this
        // element. It also creates a natural batch boundary for the FBO copy.
        Base.commitDraws();

        FboHandle destination = getCurrentTarget();
        FboHandle sampleSource = compositingReference != null ? compositingReference : destination;
        Filter.FilterState state = Filter.getBackdropFilterOf(target);
        Rect rect = Rect.of(target);
        float[] layout = layoutSize(target);
        Mask.TargetState destinationState = Mask.beginOffscreen();
        try {
            BackdropSource source = prepareBackdropSource(sampleSource, rect, state.blurRadius(), layout[0], layout[1]);
            if (source == null) return;
            FboHandle shadowTarget = prepareBackdropShadow(source, state);

            restoreParentTarget(destination, destinationState);
            drawBackdropWithShader(source, shadowTarget, state, rect, layout[0], layout[1]);
        } finally {
            backdropPoolPointer = 0;
            restoreParentTarget(destination, destinationState);
        }
    }

    private static void drawBackdropWithShader(BackdropSource source, FboHandle shadowTarget,
                                               Filter.FilterState state, Rect rect,
                                               float layoutW, float layoutH) {
        Object shader = AuiServices.render().getFilterShader();
        if (shader == null) return;

        withBlendRenderState(true, () -> {
            Position p = rect.getBodyRectPosition();
            Size s = rect.getBodyRectSize();

            // The element rect lives in the document's layout space, so the ortho
            // projection and the clip uniforms must use that same space. Using the
            // GUI-scaled window size here would scale the quad (and the sampled UVs)
            // by layoutSize/guiSize, which magnifies the backdrop instead of blurring
            // it and paints its top-left corner over the element.
            Base.setProjectionMatrix(orthoProjection(layoutW, layoutH));

            Base.setShader(shader);
            setupUniforms(shader, state, source.target(), true, true, 1.0f, source.uvPerGuiX(), source.uvPerGuiY());
            setupBackdropClipUniforms(shader, rect, layoutW, layoutH);
            AuiServices.render().bindColorTexture(source.target(), 0);
            AuiServices.render().bindColorTexture(shadowTarget, 1);
            Base.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            Base.setProjectionMatrix(orthoProjection(layoutW, layoutH));

            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            float x0 = (float) p.x;
            float y0 = (float) p.y;
            float x1 = x0 + (float) s.width();
            float y1 = y0 + (float) s.height();

            mesh.vertexUV(identity, x0, y1, 0, source.u0(), source.vBottom());
            mesh.vertexUV(identity, x1, y1, 0, source.u1(), source.vBottom());
            mesh.vertexUV(identity, x1, y0, 0, source.u1(), source.vTop());
            mesh.vertexUV(identity, x0, y0, 0, source.u0(), source.vTop());
            mesh.submit();
        });
    }

    /**
     * Layout-space size of the document the element belongs to. Backdrop sampling mixes
     * element rects (layout space) with source-texture pixels, so every factor in that
     * path has to be derived from this size. Falls back to the GUI-scaled window size
     * for elements without a document (e.g. detached render nodes).
     */
    private static float[] layoutSize(Element target) {
        try {
            if (target != null && target.document != null) {
                ApricityViewport viewport = target.document.getViewport();
                if (viewport != null) {
                    double width = viewport.layoutWidth();
                    double height = viewport.layoutHeight();
                    if (width > 0 && height > 0) return new float[]{(float) width, (float) height};
                }
            }
        } catch (RuntimeException ignored) {
            // fall through to the GUI size
        }
        return new float[]{(float) AuiServices.client().getScaledWidth(),
                (float) AuiServices.client().getScaledHeight()};
    }

    private static BackdropSource prepareBackdropSource(FboHandle source, Rect rect, float cssBlurRadius,
                                                        float layoutW, float layoutH) {
        if (source == null || source.width <= 0 || source.height <= 0) return null;
        if (layoutW <= 0 || layoutH <= 0) return null;

        Position position = rect.getBodyRectPosition();
        Size size = rect.getBodyRectSize();
        // Rect coordinates are in the document's layout space, so the layout -> source
        // pixel factor has to come from that same space (not from the GUI-scaled window
        // size, which shrinks with guiScale and would sample the wrong region).
        float scaleX = source.width / layoutW;
        float scaleY = source.height / layoutH;
        float physicalRadius = Math.min(MAX_REASONABLE_BACKDROP_BLUR, Math.max(0, cssBlurRadius))
                * Math.max(scaleX, scaleY);
        float padding = physicalRadius + 2.0f;

        int srcX0 = clamp((int) Math.floor(position.x * scaleX - padding), 0, source.width);
        int srcX1 = clamp((int) Math.ceil((position.x + size.width()) * scaleX + padding), 0, source.width);
        int srcY0 = clamp((int) Math.floor(source.height - (position.y + size.height()) * scaleY - padding), 0, source.height);
        int srcY1 = clamp((int) Math.ceil(source.height - position.y * scaleY + padding), 0, source.height);
        if (srcX1 <= srcX0 || srcY1 <= srcY0) return null;

        int downsample = chooseDownsample(physicalRadius);
        int targetWidth = Math.max(1, (int) Math.ceil((srcX1 - srcX0) / (double) downsample));
        int targetHeight = Math.max(1, (int) Math.ceil((srcY1 - srcY0) / (double) downsample));
        FboHandle ping = acquireBackdropTarget(targetWidth, targetHeight);
        // The scratch target is pooled and still holds the previous element's/frame's
        // contents. On 26.1 the snapshot copy below only becomes visible to the blur
        // passes that sample this target in the same frame when the destination has
        // already been written through the normal clear path: without the clear the
        // blur passes read the stale (cleared) contents, so the backdrop ends up
        // empty and the composite paints nothing — backdrop-filter silently degrades
        // to "no filter at all" (or, with ForceAlpha, to opaque black).
        AuiServices.render().clear(ping, 0, 0, 0, 0);
        blitRegion(source, ping, srcX0, srcY0, srcX1, srcY1);

        float reducedRadius = physicalRadius / downsample;
        if (reducedRadius >= 0.5f) {
            FboHandle pong = acquireBackdropTarget(targetWidth, targetHeight);
            drawBlurPass(ping, pong, reducedRadius, 1.0f / targetWidth, 0.0f);
            drawBlurPass(pong, ping, reducedRadius, 0.0f, 1.0f / targetHeight);
        }

        float sourceWidth = srcX1 - srcX0;
        float sourceHeight = srcY1 - srcY0;
        float u0 = (float) ((position.x * scaleX - srcX0) / sourceWidth);
        float u1 = (float) (((position.x + size.width()) * scaleX - srcX0) / sourceWidth);
        float vTop = (float) ((source.height - position.y * scaleY - srcY0) / sourceHeight);
        float vBottom = (float) ((source.height - (position.y + size.height()) * scaleY - srcY0) / sourceHeight);
        float uvPerGuiX = scaleX / sourceWidth;
        float uvPerGuiY = scaleY / sourceHeight;
        return new BackdropSource(ping, u0, vBottom, u1, vTop, uvPerGuiX, uvPerGuiY);
    }

    private static FboHandle prepareBackdropShadow(BackdropSource source, Filter.FilterState state) {
        if (!state.hasDropShadow() || state.dropShadowBlur() < 0.5f) return source.target();
        float textureRadius = state.dropShadowBlur() * Math.max(
                source.uvPerGuiX() * source.target().width,
                source.uvPerGuiY() * source.target().height
        );
        return blurTexture(source.target(), textureRadius);
    }

    private static FboHandle prepareFullFilterSource(FboHandle source, float cssBlurRadius) {
        if (source == null || cssBlurRadius < 0.5f) return source;
        float guiW = Math.max(1.0f, (float) AuiServices.client().getScaledWidth());
        float guiH = Math.max(1.0f, (float) AuiServices.client().getScaledHeight());
        float physicalRadius = Math.max(0, cssBlurRadius)
                * Math.max(source.width / guiW, source.height / guiH);
        return blurTexture(source, physicalRadius);
    }

    private static FboHandle blurTexture(FboHandle source, float physicalRadius) {
        int downsample = chooseDownsample(physicalRadius);
        int width = Math.max(1, (int) Math.ceil(source.width / (double) downsample));
        int height = Math.max(1, (int) Math.ceil(source.height / (double) downsample));
        FboHandle ping = acquireBackdropTarget(width, height);
        blitRegion(source, ping, 0, 0, source.width, source.height);
        FboHandle pong = acquireBackdropTarget(width, height);
        float reducedRadius = Math.min(32.0f, physicalRadius / downsample);
        drawBlurPass(ping, pong, reducedRadius, 1.0f / width, 0.0f);
        drawBlurPass(pong, ping, reducedRadius, 0.0f, 1.0f / height);
        return ping;
    }

    private static int chooseDownsample(float physicalRadius) {
        int result = physicalRadius >= 6.0f ? 2 : 1;
        while (physicalRadius / result > 18.0f && result < 64) result *= 2;
        return result;
    }

    private static FboHandle acquireBackdropTarget(int width, int height) {
        PageGuard.layer(backdropPoolPointer);
        FboHandle target;
        if (backdropPoolPointer < backdropPool.size()) {
            target = backdropPool.get(backdropPoolPointer);
            if (target.width != width || target.height != height) {
                AuiServices.render().destroyBuffers(target);
                target = AuiServices.render().createOffscreenTarget(width, height, false);
                backdropPool.set(backdropPoolPointer, target);
            }
        } else {
            target = AuiServices.render().createOffscreenTarget(width, height, false);
            backdropPool.add(target);
        }
        backdropPoolPointer++;
        return target;
    }

    private static void blitRegion(FboHandle source, FboHandle target,
                                   int srcX0, int srcY0, int srcX1, int srcY1) {
        AuiServices.render().blitFramebuffer(source, target, srcX0, srcY0, srcX1, srcY1);
    }

    private static void drawBlurPass(FboHandle source, FboHandle target, float radius,
                                     float directionX, float directionY) {
        Object shader = AuiServices.render().getFilterBlurShader();
        if (shader == null) return;

        AuiServices.render().clear(target, 0, 0, 0, 0);
        AuiServices.render().bindWrite(target, true);
        withBlendRenderState(false, () -> {
            Base.setProjectionMatrix(orthoProjection(target.width, target.height));
            Base.setShader(shader);
            AuiServices.render().setShaderUniform2f("Direction", directionX, directionY);
            AuiServices.render().setShaderUniformFloat("Radius", Math.min(32.0f, radius));
            AuiServices.render().bindColorTexture(source, 0);
            Base.setShaderColor(1, 1, 1, 1);

            MeshBuilder mesh = AuiServices.render().beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f identity = new Matrix4f();
            mesh.vertexUV(identity, 0, target.height, 0, 0, 0);
            mesh.vertexUV(identity, target.width, target.height, 0, 1, 0);
            mesh.vertexUV(identity, target.width, 0, 0, 1, 1);
            mesh.vertexUV(identity, 0, 0, 0, 0, 1);
            mesh.submit();
        });
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void setupUniforms(Object shader, Filter.FilterState state, FboHandle fbo,
                                      boolean forceAlpha, boolean preBlurred, float dynamicRangeLimit,
                                      float uvPerGuiX, float uvPerGuiY) {
        float blurRadius = preBlurred ? 0.0f
                : (forceAlpha ? Math.min(state.blurRadius(), MAX_REASONABLE_BACKDROP_BLUR) : state.blurRadius());
        AuiServices.render().setShaderUniformFloat("BlurRadius", blurRadius);
        AuiServices.render().setShaderUniformFloat("Brightness", state.brightness());
        AuiServices.render().setShaderUniformFloat("Contrast", state.contrast());
        AuiServices.render().setShaderUniformFloat("Saturate", state.saturate());
        AuiServices.render().setShaderUniformFloat("Sepia", state.sepia());
        AuiServices.render().setShaderUniformFloat("Grayscale", state.grayscale());
        AuiServices.render().setShaderUniformFloat("Invert", state.invert());
        AuiServices.render().setShaderUniformFloat("HueRotate", state.hueRotate());
        AuiServices.render().setShaderUniformFloat("Opacity", state.opacity());
        AuiServices.render().setShaderUniformFloat("DynamicRangeLimit", dynamicRangeLimit);
        AuiServices.render().setShaderUniform2f("ShadowOffset", state.dropShadowX(), state.dropShadowY());
        AuiServices.render().setShaderUniformFloat("ShadowBlur", state.dropShadowBlur());
        int c = state.dropShadowColor();
        float a = ((c >>> 24) & 0xFF) / 255f;
        float r = ((c >>> 16) & 0xFF) / 255f;
        float g = ((c >>> 8) & 0xFF) / 255f;
        float b = (c & 0xFF) / 255f;
        AuiServices.render().setShaderUniform4f("ShadowColor", r, g, b, a);
        AuiServices.render().setShaderUniform2f("InSize", (float) fbo.width, (float) fbo.height);
        AuiServices.render().setShaderUniformFloat("ForceAlpha", forceAlpha ? 1.0f : 0.0f);
        AuiServices.render().setShaderUniformFloat("ClipEnabled", 0.0f);
        AuiServices.render().setShaderUniform2f("GuiSize",
                (float) AuiServices.client().getScaledWidth(), (float) AuiServices.client().getScaledHeight());
        AuiServices.render().setShaderUniform2f("UvPerGuiPixel", uvPerGuiX, uvPerGuiY);
    }

    private static void setupBackdropClipUniforms(Object shader, Rect rect, float guiW, float guiH) {
        Position p = rect.getBodyRectPosition();
        Size s = rect.getBodyRectSize();
        float[] radii = rect.getBodyRadius();
        AuiServices.render().setShaderUniformFloat("ClipEnabled", 1.0f);
        AuiServices.render().setShaderUniform4f("ClipRect",
                (float) p.x, (float) p.y, (float) s.width(), (float) s.height());
        AuiServices.render().setShaderUniform4f("ClipRadii", radii[0], radii[2], radii[4], radii[6]);
        AuiServices.render().setShaderUniform4f("ClipRadiiY", radii[1], radii[3], radii[5], radii[7]);
        AuiServices.render().setShaderUniform2f("GuiSize", guiW, guiH);
    }

    private static Matrix4f orthoProjection(float width, float height) {
        return new Matrix4f().setOrtho(0, width, height, 0, -1000, 1000);
    }

    private record MaskPaintResult(boolean painted, boolean pending) {
    }

    private record BackdropSource(FboHandle target, float u0, float vBottom, float u1, float vTop,
                                  float uvPerGuiX, float uvPerGuiY) {
    }
}
