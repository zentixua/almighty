/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.client.gui.pip;

import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.platform.RenderService;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Mask;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.jspecify.annotations.NonNull;


/**
 * Renders AUI documents into the PIP texture.
 *
 * <p>The vanilla PIP pose (translate-to-centre + guiScale) targets physical
 * pixels and centres the coordinate system, which does not match AUI's
 * immediate-mode GUI-coordinate drawing — feeding AUI content through it puts
 * everything half a texture off-centre. Instead this renderer installs the
 * same state AUI used on 1.21.1's main target: an orthographic projection in
 * GUI units, an identity model-view, and a fresh identity {@link PoseStack}.
 * The fullscreen PIP texture is exactly the window's physical size, so the
 * device-pixel scissor rectangles computed by {@link Mask} line up with the
 * window coordinate system.</p>
 */
public final class ApricityUiPipRenderer extends PictureInPictureRenderer<ApricityUiPipRenderState> {
    private static final float MIN_PIP_DEPTH_RANGE = 1024.0F;
    private GpuTexture stencilDepthTexture;
    private GpuTextureView stencilDepthTextureView;

    public ApricityUiPipRenderer(MultiBufferSource.BufferSource bufferSource) {
        super(bufferSource);
    }

    @Override
    public @NonNull Class<ApricityUiPipRenderState> getRenderStateClass() {
        return ApricityUiPipRenderState.class;
    }

    /**
     * Vanilla allocates the PIP depth attachment as {@code DEPTH32} (no stencil
     * bits), which silently disables {@link Mask}'s stencil clips (rounded
     * corners, masks under transformed ancestors) for every overlay document.
     * Swap in our own depth-stencil texture while the PIP pass renders; vanilla
     * resets the override to null right after {@code renderToTexture}.
     */
    private void installStencilDepthOverride() {
        GpuTextureView override = RenderSystem.outputDepthTextureOverride;
        if (override == null) return;
        GpuTexture vanilla = override.texture();
        if (vanilla.getFormat().hasStencilAspect()) return;
        int width = vanilla.getWidth(0);
        int height = vanilla.getHeight(0);
        if (stencilDepthTexture == null || stencilDepthTexture.getWidth(0) != width
                || stencilDepthTexture.getHeight(0) != height) {
            closeStencilDepth();
            GpuDevice device = RenderSystem.getDevice();
            stencilDepthTexture = device.createTexture(
                    () -> "almighty_pip_depth_stencil",
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_DST,
                    TextureFormat.DEPTH32_STENCIL8, width, height, 1, 1);
            stencilDepthTextureView = device.createTextureView(stencilDepthTexture);
        }
        RenderSystem.outputDepthTextureOverride = stencilDepthTextureView;
        // Vanilla cleared its own depth texture before renderToTexture; ours
        // needs the same per-frame reset (depth + stencil).
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.clearDepthTexture(stencilDepthTexture, 1.0);
        encoder.clearStencilTexture(stencilDepthTexture, 0);
    }

    private void closeStencilDepth() {
        if (stencilDepthTextureView != null) {
            stencilDepthTextureView.close();
            stencilDepthTextureView = null;
        }
        if (stencilDepthTexture != null) {
            stencilDepthTexture.close();
            stencilDepthTexture = null;
        }
    }

    @Override
    public void close() {
        closeStencilDepth();
        super.close();
    }

    @Override
    protected void renderToTexture(ApricityUiPipRenderState renderState, @NonNull PoseStack poseStack) {
        installStencilDepthOverride();
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try {
            modelView.identity();
            int guiWidth = Math.max(1, renderState.x1() - renderState.x0());
            int guiHeight = Math.max(1, renderState.y1() - renderState.y0());
            float depthRange = Math.max(
                    MIN_PIP_DEPTH_RANGE,
                    Base.getFlatOverlayZ() + renderState.documents().size() * ua.zentix.almighty.web.render.GuiItemDepths.FLAT_DOCUMENT_LAYER_STEP + Base.getGuiItemDecorationZ() + 1.0F
            );
            RenderService.INSTANCE.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0f, guiWidth, guiHeight, 0.0f, -depthRange, depthRange));

            PoseStack guiPose = new PoseStack();
            {
                Mask.resetDepth();
                Base.FlatLayerPlan flatLayers = Base.planFlatLayers();
                for (Document document : renderState.documents()) {
                    ua.zentix.almighty.web.render.PageGuard.run(document, () -> Base.drawOverlayDocument(guiPose, document,
                        flatLayers.baseZOf(document) + renderState.documents().indexOf(document) * ua.zentix.almighty.web.render.GuiItemDepths.FLAT_DOCUMENT_LAYER_STEP));
                    // Resource previews are intentionally excluded from the
                    // normal document pass and draw themselves inside the owner's
                    // viewport. Draw them right after the owner so the previewed
                    // HTML stays below the DevTools tool document and the toast.
                }
                // Floating container items share the same PoseStack backend but
                // must not inherit the final document's clip or stencil state.
                Mask.resetDepth();
                // Ensure scissor/mask state never leaks into later GUI rendering.
                Mask.resetDepth();
            }
            // Font text queued by the documents lives in the shared buffer
            // source; flush it while the PIP override is still active.
            Minecraft.getInstance().renderBuffers().bufferSource().endBatch();
        } finally {
            modelView.popMatrix();
        }
    }

    @Override
    protected @NonNull String getTextureLabel() {
        return "almighty";
    }
}
