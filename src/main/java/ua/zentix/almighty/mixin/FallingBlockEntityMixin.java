package ua.zentix.almighty.mixin;

import net.minecraft.world.entity.item.FallingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * G119: a falling block entity a GM change made (its tag) lands on its own tick: the block it places records into that
 * change ({@link Afterwards#tagged}), so an undo removes it where it landed. Why a mixin: no loader event brackets an
 * entity's tick. Untagged ones pass with one tag scan.
 */
@Mixin(FallingBlockEntity.class)
abstract class FallingBlockEntityMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(CallbackInfo ci) {
        Afterwards.tagged((FallingBlockEntity) (Object) this);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(CallbackInfo ci) {
        Afterwards.end();
    }
}
