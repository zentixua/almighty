package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;

/**
 * A vanilla container's slot is about to change (E3.3; {@code item replace block}, {@code loot … block}, a script's
 * {@code setItem}): the journal keeps its data before ({@link BlockEntityEditMixin} explains why a mixin). The
 * three-argument {@code setItem} is NeoForge 26.x's transaction path ({@code require = 0} elsewhere).
 */
@Mixin(BaseContainerBlockEntity.class)
abstract class ContainerEditMixin {
    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        Journal.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }

    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;Z)V", at = @At("HEAD"), require = 0)
    private void almighty$setInTransaction(int slot, ItemStack stack, boolean inside, CallbackInfo ci) {
        Journal.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItem", at = @At("HEAD"))
    private void almighty$remove(int slot, int count, CallbackInfoReturnable<ItemStack> ci) {
        Journal.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItemNoUpdate", at = @At("HEAD"))
    private void almighty$take(int slot, CallbackInfoReturnable<ItemStack> ci) {
        Journal.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }
}
