package ua.zentix.almighty.mixin.client;

//? if >=26.3 {
/*import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.client.page.Pages;
import ua.zentix.almighty.web.platform.RenderService;
import ua.zentix.almighty.web.render.OutputTargets;
import ua.zentix.almighty.web.world.WorldProjection;
import ua.zentix.almighty.web.world.WorldWindow;

/^*
 * Programs' pages in the world, drawn after the level on both loaders. From 26.3 the level's own projection, with its sway
 * and nausea, is only seen as it is handed to the graphics card, and no event of either loader names it.
 ^/
@Mixin(GameRenderer.class)
abstract class PageWorldMixin {
    @ModifyArg(method = "renderLevel()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"), index = 0)
    private Matrix4f almighty$projection(Matrix4f projection) {
        WorldProjection.FRAME.capture(projection);
        return projection;
    }

    @Inject(method = "renderLevel()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;render", shift = At.Shift.AFTER))
    private void almighty$pages(CallbackInfo ci) {
        Matrix4f projection = WorldProjection.FRAME.take();
        if (WorldWindow.windows.isEmpty() || projection == null) return;
        GameRenderer renderer = (GameRenderer) (Object) this;
        Matrix4f view = new Matrix4f(renderer.gameRenderState().levelRenderState.cameraRenderState.viewRotationMatrix);
        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try (var ignored = RenderService.INSTANCE.pushWorldProjection(projection)) {
            modelView.set(view);
            OutputTargets.setCurrent(renderer.mainRenderTarget());
            Pages.world(new PoseStack(), view, projection, Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false));
        } finally {
            OutputTargets.setCurrent(null);
            modelView.popMatrix();
        }
    }
}
*///?}
