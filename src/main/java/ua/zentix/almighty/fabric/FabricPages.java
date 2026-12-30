package ua.zentix.almighty.fabric;

import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.ResourceLocation;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.client.page.Pages;
import ua.zentix.almighty.web.client.gui.pip.ApricityUiPipRenderer;

/** Where the pages of client programs ({@code client/page/}) meet Fabric: as {@code neoforge/NeoForgePages}. */
final class FabricPages {
    private FabricPages() {}

    static void register() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Almighty.ID, "pages");
        //? if >=26.4 {
        /*HudElementRegistry.addLast(id, Pages::hud);
        *///?} else
        HudElementRegistry.addLast(id, (graphics, delta) -> Pages.hud(graphics));
        //? if >=26.3 {
        /*PictureInPictureRendererRegistry.register(context -> new ApricityUiPipRenderer());
        *///?} else {
        PictureInPictureRendererRegistry.register(context -> new ApricityUiPipRenderer(context.bufferSource()));
        // From 26.3 the level's projection is caught where it is made (PageWorldMixin).
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(context -> {
            var camera = context.levelState().cameraRenderState;
            Pages.world(context.poseStack(), camera.viewRotationMatrix, camera.projectionMatrix);
        });
        //?}
    }
}
