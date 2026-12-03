package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.building.BuildJob;

/**
 * Lead's N9: while a build, undo or revert writes ({@link BuildJob#writing}), a block that breaks because of it (a
 * lantern hanging from a ceiling the undo removed, a torch on a removed wall) drops no item: vanilla clears
 * {@code UPDATE_SUPPRESS_DROPS} for the shape updates of neighbours, so the job's own flag does not reach them.
 * Anything else that destroys a block (a player, an explosion, another mod) is untouched: one thread-local read.
 * Not covered: blocks that pop off in {@code neighborChanged} through {@code dropResources} (rails, redstone wire,
 * repeaters) rather than {@code destroyBlock}.
 *
 * <p>Any other {@code destroyBlock} with drops inside GM work (a command's {@code setblock|fill … destroy}) is not
 * undoable: its loot lies for anyone to pick up, so the change steps out while it runs ({@link Journal#stepOut}) and the
 * journal's write hook never records it; recorded, an undo would put a chest back full beside its contents. The effect
 * tables read those commands {@code undoable: none}. No loader event brackets the whole call. One volatile read outside
 * GM work. PR 5b, which deletes the write hook, revisits this, as it does {@code ExplosionMixin}.
 */
@Mixin(Level.class)
abstract class LevelMixin {
    @ModifyVariable(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("HEAD"),
            argsOnly = true, ordinal = 0)
    private boolean almighty$noDropWhileWriting(boolean drop) {
        return drop && !BuildJob.writing();
    }

    @Inject(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("HEAD"))
    private void almighty$unrecorded(BlockPos pos, boolean drop, net.minecraft.world.entity.Entity by, int recursion,
                                     CallbackInfoReturnable<Boolean> cir, @Share("steppedOut") LocalBooleanRef steppedOut) {
        if (!drop || !Journal.recording() || BuildJob.writing() || ((Level) (Object) this).isClientSide()) return;
        Journal.stepOut();
        steppedOut.set(true);
    }

    @Inject(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("RETURN"))
    private void almighty$recordedAgain(BlockPos pos, boolean drop, net.minecraft.world.entity.Entity by, int recursion,
                                        CallbackInfoReturnable<Boolean> cir, @Share("steppedOut") LocalBooleanRef steppedOut) {
        if (steppedOut.get()) Journal.stepBack();
    }
}
