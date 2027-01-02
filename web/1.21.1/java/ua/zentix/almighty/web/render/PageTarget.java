/* Written for Almighty. */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import ua.zentix.almighty.web.spi.AuiRenderService;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.FboHandle;
import ua.zentix.almighty.web.spi.MeshBuilder;
import ua.zentix.almighty.web.spi.MeshFormat;
import ua.zentix.almighty.web.spi.MeshMode;

/**
 * What pages are drawn into on 1.21.1: the colours of the game's own picture, over a depth and a stencil of ours. A rounded corner needs a
 * stencil, and giving the game's target one changes the format of its depth in the middle of play: whoever keeps a copy of that depth, another
 * mod's smoke, say, goes on with a dead one. So the game's target is never changed. From 26.1 on a page is a picture of its own anyway.
 */
public final class PageTarget extends RenderTarget {
    private static PageTarget kept;
    private static ShaderInstance copy;

    private PageTarget() {
        super(true);
    }

    /** The shader that copies a depth: registered with the others of the pages. */
    public static void shader(ShaderInstance ready) {
        copy = ready;
    }

    /**
     * Pages drawn until the scope is closed go here. Over the interface they begin with an empty depth, each time above what is there.
     *
     * @param world they stand in the world: its depth is brought here before, and theirs is brought back after, for the clouds and the rain
     */
    public static AuiRenderService.RenderStateScope open(boolean world) {
        RenderTarget game = Minecraft.getInstance().getMainRenderTarget();
        int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        // Without a stencil the corners do not clip; the page is there all the same. So it is where somebody has the game drawn into a target of theirs.
        if (!FilterRenderer.isStencilAvailable() || world && copy == null || !games(draw, game)) return () -> { };
        int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int[] view = new int[4];
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, view);
        if (kept == null) kept = new PageTarget();
        PageTarget to = kept;
        try {
            to.over(game);
        } catch (RuntimeException e) {
            to.destroyBuffers();
            bind(draw, read);
            FilterRenderer.markStencilUnavailable("a depth and a stencil of the pages' own were refused", e);
            return () -> { };
        }
        to.empty();
        if (world) depth(game, to, GL11.GL_ALWAYS);
        to.bindWrite(true);
        AuiRenderService.RenderStateScope pages = FilterRenderer.pushScreenTarget(FboHandle.of(to, to.width, to.height));
        return () -> {
            try {
                Base.commitDraws();
                AuiServices.render().flushSharedBuffers();
                if (world) depth(to, game, GL11.GL_LESS);
            } finally {
                pages.close();
                // A page that failed on the way leaves them as they were.
                AuiRenderService render = AuiServices.render();
                render.disableStencilTest();
                render.setStencilMask(0xFF);
                render.disableScissorTest();
                bind(draw, read);
                GlStateManager._viewport(view[0], view[1], view[2], view[3]);
            }
        };
    }

    /** The game draws into its own target now, or, in Fabulous graphics, into the one of what is translucent, which it lays over that. */
    private static boolean games(int draw, RenderTarget game) {
        RenderTarget translucent = Minecraft.getInstance().levelRenderer.getTranslucentTarget();
        return draw == game.frameBufferId || translucent != null && draw == translucent.frameBufferId;
    }

    /** No page is shown: its depth, 8 bytes a point of the screen, goes back to the card. */
    public static void free() {
        if (kept != null) kept.destroyBuffers();
        kept = null;
    }

    public static boolean is(int framebuffer) {
        return kept != null && framebuffer >= 0 && kept.frameBufferId == framebuffer;
    }

    private static void bind(int draw, int read) {
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
    }

    /** The game may have another picture since the last time: another size, or another mod's. */
    private void over(RenderTarget game) {
        if (frameBufferId < 0 || width != game.width || height != game.height) createBuffers(game.width, game.height, false);
        colorTextureId = game.getColorTextureId();
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, frameBufferId);
        GlStateManager._glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, colorTextureId, 0);
        checkStatus();
    }

    @Override
    public void createBuffers(int width, int height, boolean clearError) {
        destroyBuffers();
        this.width = viewWidth = width;
        this.height = viewHeight = height;
        frameBufferId = GlStateManager.glGenFramebuffers();
        depthBufferId = TextureUtil.generateTextureId();
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(depthBufferId);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GlStateManager._texImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_DEPTH32F_STENCIL8, width, height, 0,
                GL30.GL_DEPTH_STENCIL, GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV, null);
        GlStateManager._bindTexture(texture);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, frameBufferId);
        GlStateManager._glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_STENCIL_ATTACHMENT, GL11.GL_TEXTURE_2D, depthBufferId, 0);
    }

    /** The colours are the game's: they stay. */
    @Override
    public void destroyBuffers() {
        colorTextureId = -1;
        if (depthBufferId >= 0) TextureUtil.releaseTextureId(depthBufferId);
        if (frameBufferId >= 0) GlStateManager._glDeleteFramebuffers(frameBufferId);
        depthBufferId = frameBufferId = -1;
    }

    private void empty() {
        bindWrite(true);
        AuiRenderService render = AuiServices.render();
        try (AuiRenderService.RenderStateScope before = render.pushFilterRenderState()) {
            render.disableScissorTest();
            render.setStencilMask(0xFF);
            render.clearStencilBuffer();
            render.clearDepthBuffer();
        }
    }

    private static void depth(RenderTarget from, RenderTarget to, int where) {
        AuiRenderService render = AuiServices.render();
        try (AuiRenderService.RenderStateScope before = render.pushFilterRenderState()) {
            to.bindWrite(true);
            render.disableScissorTest();
            render.disableStencilTest();
            render.disableBlend();
            render.disableCull();
            render.enableDepthTest();
            render.setDepthFunc(where);
            render.setDepthMask(true);
            render.setColorMask(false, false, false, false);
            render.setShader(copy);
            RenderSystem.setShaderTexture(0, from.getDepthTextureId());
            MeshBuilder mesh = render.beginMesh(MeshMode.QUADS, MeshFormat.POSITION_TEX);
            Matrix4f flat = new Matrix4f();
            mesh.vertexUV(flat, -1, -1, 0, 0, 0);
            mesh.vertexUV(flat, 1, -1, 0, 1, 0);
            mesh.vertexUV(flat, 1, 1, 0, 1, 1);
            mesh.vertexUV(flat, -1, 1, 0, 0, 1);
            mesh.submit();
        } finally {
            render.setColorMask(true, true, true, true);
        }
    }
}
