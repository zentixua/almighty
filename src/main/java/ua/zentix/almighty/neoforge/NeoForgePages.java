package ua.zentix.almighty.neoforge;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.bus.api.IEventBus;
//? if >=26.1 {
/*import net.neoforged.neoforge.client.event.RegisterPictureInPictureRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import ua.zentix.almighty.web.client.gui.pip.ApricityUiPipRenderState;
import ua.zentix.almighty.web.client.gui.pip.ApricityUiPipRenderer;
import ua.zentix.almighty.web.platform.PipelineRegistry;
*///?} else {
import net.minecraft.server.packs.resources.ResourceProvider;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import ua.zentix.almighty.web.platform.ShaderRegistry;
//?}
//? if <26.3 {
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
//?}
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.client.page.Pages;

/** Where the pages of client programs ({@code client/page/}) meet NeoForge: their layer of the HUD, their shaders, the world's end of a frame. */
final class NeoForgePages {
    private NeoForgePages() {}

    static void register(IEventBus modBus) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Almighty.ID, "pages");
        //? if >=26.4 {
        /*modBus.addListener((net.neoforged.neoforge.client.event.RegisterHudLayersEvent e) -> e.registerAboveAll(id, Pages::hud));
        *///?} else
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterGuiLayersEvent e) -> e.registerAboveAll(id, (graphics, delta) -> Pages.hud(graphics)));
        //? if >=26.1 {
        /*modBus.addListener((RegisterPictureInPictureRenderersEvent e) -> e.register(ApricityUiPipRenderState.class, ApricityUiPipRenderer::new));
        //? if >=26.4 {
        /^modBus.addListener((RegisterRenderPipelinesEvent e) -> PipelineRegistry.registerPipelines(p -> e.registerStaticPipeline(p, net.minecraft.client.renderer.RenderPassLayouts.COLOR_ONLY)));
        ^///?} else
        modBus.addListener((RegisterRenderPipelinesEvent e) -> PipelineRegistry.registerPipelines(e::registerPipeline));
        *///?} else {
        modBus.addListener((RegisterShadersEvent e) -> {
            try {
                ShaderRegistry.register(e.getResourceProvider(), e::registerShader);
                e.registerShader(new net.minecraft.client.renderer.ShaderInstance(e.getResourceProvider(), ResourceLocation.fromNamespaceAndPath(Almighty.ID, "page_depth"),
                        com.mojang.blaze3d.vertex.DefaultVertexFormat.POSITION_TEX), ua.zentix.almighty.web.render.PageTarget::shader);
            } catch (java.io.IOException x) {
                throw new java.io.UncheckedIOException(x);
            }
        });
        //?}
        // From 26.3 the level's projection is caught where it is made (PageWorldMixin).
        //? if >=26.1 && <26.3 {
        /*NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent.AfterTranslucentBlocks e) -> Pages.world(e.getPoseStack(), new org.joml.Matrix4f(e.getModelViewMatrix()),
                e.getLevelRenderState().cameraRenderState.projectionMatrix));
        *///?} else if <26.1 {
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent e) -> {
            if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) Pages.world(e.getPoseStack(), e.getModelViewMatrix(), e.getProjectionMatrix());
        });
        //?}
    }
}
