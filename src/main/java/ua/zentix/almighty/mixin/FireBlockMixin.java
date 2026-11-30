package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * Fire a GM change lit (feedback F8): while a fire block the journal knows as that change's ticks, what it burns and
 * where it spreads is recorded into the change ({@link Afterwards#fire}), and new fire there is known in turn. Why a
 * mixin: no loader event reports a fire tick (fire spreads through {@code FireBlock.tick} alone), and the journal's
 * write hook needs the change current exactly during it. One map lookup per fire tick while a GM fire burns; none
 * otherwise (the map is empty).
 */
@Mixin(FireBlock.class)
abstract class FireBlockMixin {
    @Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Afterwards.fire(level, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(BlockState state, ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Afterwards.fireEnded(level, pos);
    }
}
