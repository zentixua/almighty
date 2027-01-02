package ua.zentix.almighty.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.act.Searches;

/**
 * Finding a large village's pieces may take a minute: a cancelled {@code place} ends at the next piece ({@code act/Searches}). A mixin
 * because vanilla's search for pieces has no way to stop.
 */
@Mixin(targets = "net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement$Placer")
abstract class JigsawPlacerMixin {
    @Inject(method = "tryPlacingChildren", at = @At("HEAD"))
    private void almighty$goOn(CallbackInfo info) {
        Searches.assembling();
    }
}
