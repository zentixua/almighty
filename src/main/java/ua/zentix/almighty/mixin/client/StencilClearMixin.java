package ua.zentix.almighty.mixin.client;

//? if >=26.4 {
/*import org.lwjgl.opengl.GL11C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/^*
 * Under OpenGL a stencil is cleared by the write mask the last pipeline left, which may let nothing through: the shape of one clip
 * would stay for the next. The game opens the mask before it clears in a render pass, and forgets it here.
 ^/
@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder")
abstract class StencilClearMixin {
    @Inject(method = "clearStencilTexture", at = @At("HEAD"))
    private void almighty$all(CallbackInfo ci) {
        GL11C.glStencilMask(-1);
    }
}
*///?}
