package ua.zentix.almighty.mixin.client;

//? if >=26.4 {
/*import com.mojang.renderpearl.api.pipeline.StencilTest;
import org.lwjgl.opengl.GL11C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/^*
 * A pipeline may have a stencil test, and under OpenGL the game sets one up and never switches it on: what a program's page clips stays
 * whole. The game's own pipelines have none, so nothing of its picture changes.
 ^/
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlRenderPipeline")
abstract class StencilTestMixin {
    @Shadow
    @Final
    private StencilTest stencilTest;

    @Inject(method = "bind", at = @At("TAIL"))
    private void almighty$test(CallbackInfo ci) {
        if (stencilTest != null) GL11C.glEnable(GL11C.GL_STENCIL_TEST);
        else GL11C.glDisable(GL11C.GL_STENCIL_TEST);
    }
}
*///?}
