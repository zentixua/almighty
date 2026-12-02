package ua.zentix.almighty.mixin;

import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;

/**
 * The change journal's hooks on block entities (E3.3): {@code data merge|modify block} loads new data into an entity,
 * so its data before is kept first ({@code loadWithComponents}, HEAD; its arguments differ between 1.21.1 and 26.x, so
 * the handler takes none); every edit ends in {@code setChanged}, which detects edits no before-hook saw (a mod's
 * container) and makes the undo partial. No loader event reports a block entity's edits before they happen
 * ({@code setChanged} fires after, and hoppers never call it), so these are mixins.
 */
@Mixin(BlockEntity.class)
abstract class BlockEntityEditMixin {
    @Inject(method = "loadWithComponents", at = @At("HEAD"))
    private void almighty$load(CallbackInfo ci) {
        Journal.beforeEdit((BlockEntity) (Object) this);
    }

    @Inject(method = "setChanged()V", at = @At("HEAD"))
    private void almighty$changed(CallbackInfo ci) {
        Journal.changed((BlockEntity) (Object) this);
    }
}
