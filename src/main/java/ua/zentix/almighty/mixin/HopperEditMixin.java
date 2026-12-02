package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;

/** Hoppers override the container's slot methods without calling super (E3.3, see {@link ContainerEditMixin}). */
@Mixin(HopperBlockEntity.class)
abstract class HopperEditMixin {
    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        Journal.beforeEdit((HopperBlockEntity) (Object) this);
    }

    @Inject(method = "removeItem", at = @At("HEAD"))
    private void almighty$remove(int slot, int count, CallbackInfoReturnable<ItemStack> ci) {
        Journal.beforeEdit((HopperBlockEntity) (Object) this);
    }
}
