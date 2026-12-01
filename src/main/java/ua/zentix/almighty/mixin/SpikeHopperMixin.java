package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.SpikeUndo;

/** SPIKE (Q5c): hoppers override the container methods without calling super. */
@Mixin(HopperBlockEntity.class)
abstract class SpikeHopperMixin {
    @Inject(method = "setItem", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        SpikeUndo.beforeEdit((HopperBlockEntity) (Object) this);
    }

    @Inject(method = "removeItem", at = @At("HEAD"))
    private void almighty$remove(int slot, int amount, CallbackInfoReturnable<ItemStack> ci) {
        SpikeUndo.beforeEdit((HopperBlockEntity) (Object) this);
    }
}
