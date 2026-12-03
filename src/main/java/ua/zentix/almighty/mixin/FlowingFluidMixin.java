package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * A fluid a GM change poured flows (G54 lava, G67 any fluid): while a fluid the journal knows as that change's takes its
 * tick, what it spreads and what that writes (stone where lava meets water, a torch or crop water washes away, its drop
 * suppressed as a blast's) records into the change ({@link Afterwards#fluid}), so an undo takes the whole flow back.
 * Why a mixin: no loader event brackets a fluid tick. Fluids no change poured pass with one map check.
 */
@Mixin(FlowingFluid.class)
abstract class FlowingFluidMixin {
    //? if >=26.1 {
    /*@Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState block, FluidState state, CallbackInfo ci) {
        Afterwards.fluid(level, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState block, FluidState state, CallbackInfo ci) {
        Afterwards.fireEnded(level, pos);
    }
    *///?} else {
    @Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, CallbackInfo ci) {
        if (level instanceof ServerLevel server) Afterwards.fluid(server, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, CallbackInfo ci) {
        if (level instanceof ServerLevel server) Afterwards.fireEnded(server, pos);
    }
    //?}
}
