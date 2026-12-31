package ua.zentix.almighty.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.client.diagnose.Recorder;

/**
 * The game measures how busy the graphics card is, but only while F3 shows it: here also while the record of the player's game is
 * kept. A mixin because the game has no switch for it. The game's own sampler and none of ours: OpenGL has one such timer
 * for everybody, and mods that measure the card already live with this one.
 */
@Mixin(Minecraft.class)
abstract class CardMixin {
    // Not required: without it the record lacks one number.
    //? if >=26.1 {
    /*@ModifyExpressionValue(method = "renderFrame", require = 0, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/components/debug/DebugScreenEntryList;isCurrentlyEnabled"))
    *///?} else {
    @ModifyExpressionValue(method = "runTick", require = 0, at = @At(value = "INVOKE", ordinal = 0,
            target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;showDebugScreen()Z"))
    //?}
    private boolean almighty$measured(boolean shown) {
        return shown || Recorder.on();
    }
}
