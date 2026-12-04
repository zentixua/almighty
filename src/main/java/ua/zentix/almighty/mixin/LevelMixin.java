package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import com.llamalad7.mixinextras.sugar.Local;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import ua.zentix.almighty.audit.CommandRecord;

/**
 * Lead's N9: a block a knock-on update breaks (a lantern under a ceiling an undo removed, a torch on a block a
 * {@code fill … replace} removed) drops no item only where an undo would put it back ({@link CommandRecord#restores}):
 * vanilla clears {@code UPDATE_SUPPRESS_DROPS} for neighbours' shape updates, so the write's own flag does not reach
 * them, and a block back beside its drop would be duplicated. Anywhere else vanilla drops it: nothing records it, so
 * nothing brings it back. One thread-local read when no change is open. A mixin because Fabric has no event for a
 * block's drops before they spawn (NeoForge's {@code BlockDropsEvent} would serve there), so one mixin serves both
 * loaders. Not covered: blocks that pop off in {@code neighborChanged} through {@code dropResources} (rails, redstone
 * wire, repeaters) rather than {@code destroyBlock} (#587).
 */
@Mixin(Level.class)
abstract class LevelMixin {
    @ModifyVariable(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("HEAD"),
            argsOnly = true, ordinal = 0)
    private boolean almighty$noDropWhereUndoRestores(boolean drop, @Local(argsOnly = true) BlockPos pos) {
        return drop && !CommandRecord.restores((Level) (Object) this, pos);
    }
}
