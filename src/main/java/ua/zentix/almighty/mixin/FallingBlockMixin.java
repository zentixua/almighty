package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * G119: a falling block a GM change placed (sand, gravel, concrete powder) falls on a later tick, outside the change:
 * while it ticks, its removal and the falling entity it becomes record into that change ({@link Afterwards#fluid}, the
 * window a poured fluid has), so an undo takes it back. Why a mixin: no loader event brackets a block's scheduled tick.
 * Blocks no change placed pass with one map check.
 */
@Mixin(FallingBlock.class)
abstract class FallingBlockMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Afterwards.fluid(level, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Afterwards.end();
    }
}
