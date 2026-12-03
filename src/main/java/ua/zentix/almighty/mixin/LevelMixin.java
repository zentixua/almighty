package ua.zentix.almighty.mixin;

import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.building.BuildJob;

/**
 * Lead's N9: while a build, undo or revert writes ({@link BuildJob#writing}), a block that breaks because of it (a
 * lantern hanging from a ceiling the undo removed, a torch on a removed wall) drops no item: vanilla clears
 * {@code UPDATE_SUPPRESS_DROPS} for the shape updates of neighbours, so the job's own flag does not reach them.
 * Anything else that destroys a block (a player, an explosion, another mod) is untouched: one thread-local read.
 * Not covered: blocks that pop off in {@code neighborChanged} through {@code dropResources} (rails, redstone wire,
 * repeaters) rather than {@code destroyBlock}.
 *
 * <p>G108: any other {@code destroyBlock} with drops inside GM work (a command's {@code setblock|fill … destroy}) opens
 * the journal's break frame, the one a bot's break uses (G12), so its drops are recorded and an undo never puts a
 * container back full while its contents lie or were picked up. No event brackets the whole call.
 */
@Mixin(Level.class)
abstract class LevelMixin {
    @ModifyVariable(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("HEAD"),
            argsOnly = true, ordinal = 0)
    private boolean almighty$noDropWhileWriting(boolean drop) {
        return drop && !BuildJob.writing();
    }

    @Inject(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("HEAD"))
    private void almighty$destroying(BlockPos pos, boolean drop, net.minecraft.world.entity.Entity by, int recursion, CallbackInfoReturnable<Boolean> cir) {
        if (!drop || BuildJob.writing() || ((Level) (Object) this).isClientSide()) {
            Journal.destroying(null, null);
            return;
        }
        Journal.destroying(Mc.id(((Level) (Object) this).dimension()).toString(), pos);
    }

    @Inject(method = "destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z", at = @At("RETURN"))
    private void almighty$destroyed(BlockPos pos, boolean drop, net.minecraft.world.entity.Entity by, int recursion, CallbackInfoReturnable<Boolean> cir) {
        Journal.destroyed(pos, Boolean.TRUE.equals(cir.getReturnValue()));
    }
}
