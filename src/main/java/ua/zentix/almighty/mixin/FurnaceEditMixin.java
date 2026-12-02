package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;

/**
 * Furnaces override {@code setItem} without calling super (E3.3; see {@link BlockEntityEditMixin}). The three-argument
 * form is NeoForge 26.x's transaction path ({@code require = 0} elsewhere).
 */
@Mixin(AbstractFurnaceBlockEntity.class)
abstract class FurnaceEditMixin {
    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        Journal.beforeEdit((AbstractFurnaceBlockEntity) (Object) this);
    }

    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;Z)V", at = @At("HEAD"), require = 0)
    private void almighty$setInTransaction(int slot, ItemStack stack, boolean inside, CallbackInfo ci) {
        Journal.beforeEdit((AbstractFurnaceBlockEntity) (Object) this);
    }
}
