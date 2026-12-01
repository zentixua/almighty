package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BaseContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.SpikeUndo;

/** SPIKE (Q5c): a container slot edit while a change records keeps the block entity's data before (once per position). */
@Mixin(BaseContainerBlockEntity.class)
abstract class SpikeContainerMixin {
    @Inject(method = "setItem", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        SpikeUndo.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItem", at = @At("HEAD"))
    private void almighty$remove(int slot, int amount, CallbackInfoReturnable<ItemStack> ci) {
        SpikeUndo.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItemNoUpdate", at = @At("HEAD"))
    private void almighty$take(int slot, CallbackInfoReturnable<ItemStack> ci) {
        SpikeUndo.beforeEdit((BaseContainerBlockEntity) (Object) this);
    }
}
