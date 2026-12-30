package ua.zentix.almighty.fabric.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.client.program.Programs;

/**
 * Every frame, for the server's programs on this client (NeoForge: {@code RenderFrameEvent}). A gap: Fabric API has client
 * ticks and events inside the drawing of a level, but none for a frame, with or without a level.
 */
@Mixin(Minecraft.class)
abstract class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void almighty$frame(boolean render, CallbackInfo ci) {
        Programs.frame();
    }
}
