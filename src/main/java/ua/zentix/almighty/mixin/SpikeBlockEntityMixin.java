package ua.zentix.almighty.mixin;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.SpikeUndo;

/**
 * SPIKE (Q5c): {@code data merge|modify block} loads new data into the entity (before), and every edit ends in
 * {@code setChanged} (after: counts edits no before-hook saw, the coverage gap).
 */
@Mixin(BlockEntity.class)
abstract class SpikeBlockEntityMixin {
    @Inject(method = "loadWithComponents", at = @At("HEAD"))
    private void almighty$load(CompoundTag tag, HolderLookup.Provider registries, CallbackInfo ci) {
        SpikeUndo.beforeEdit((BlockEntity) (Object) this);
    }

    @Inject(method = "setChanged()V", at = @At("HEAD"))
    private void almighty$changed(CallbackInfo ci) {
        SpikeUndo.changed((BlockEntity) (Object) this);
    }
}
