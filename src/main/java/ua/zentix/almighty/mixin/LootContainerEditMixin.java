package ua.zentix.almighty.mixin;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;

/**
 * Loot containers (chests, barrels, hoppers, dispensers, shulker boxes) roll their loot table before every slot edit,
 * then call the base methods: the journal keeps their data before the roll, loot table and all, or an undo would leave
 * an empty chest where unopened loot stood (E3.3; see {@link BlockEntityEditMixin} for why a mixin).
 */
@Mixin(RandomizableContainerBlockEntity.class)
abstract class LootContainerEditMixin {
    @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void almighty$set(int slot, ItemStack stack, CallbackInfo ci) {
        Journal.beforeEdit((RandomizableContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItem", at = @At("HEAD"))
    private void almighty$remove(int slot, int count, CallbackInfoReturnable<ItemStack> ci) {
        Journal.beforeEdit((RandomizableContainerBlockEntity) (Object) this);
    }

    @Inject(method = "removeItemNoUpdate", at = @At("HEAD"))
    private void almighty$take(int slot, CallbackInfoReturnable<ItemStack> ci) {
        Journal.beforeEdit((RandomizableContainerBlockEntity) (Object) this);
    }
}
