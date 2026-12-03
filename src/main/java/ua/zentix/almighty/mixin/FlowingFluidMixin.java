package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * Lava a GM change poured flows (G54): while lava the journal knows as that change's takes its fluid tick, the lava it
 * spreads (and what that writes: stone where it meets water) records into the change ({@link Afterwards#lava}), so an
 * undo takes the whole flow back and the fire the flow lights is the change's too. Why a mixin: no loader event
 * brackets a fluid tick. Water and every other fluid pass with one type check.
 */
@Mixin(FlowingFluid.class)
abstract class FlowingFluidMixin {
    //? if >=26.1 {
    /*@Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState block, FluidState state, CallbackInfo ci) {
        if ((Object) this instanceof LavaFluid) Afterwards.lava(level, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(ServerLevel level, BlockPos pos, net.minecraft.world.level.block.state.BlockState block, FluidState state, CallbackInfo ci) {
        if ((Object) this instanceof LavaFluid) Afterwards.fireEnded(level, pos);
    }
    *///?} else {
    @Inject(method = "tick", at = @At("HEAD"))
    private void almighty$begin(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, CallbackInfo ci) {
        if ((Object) this instanceof LavaFluid && level instanceof ServerLevel server) Afterwards.lava(server, pos);
    }

    @Inject(method = "tick", at = @At("RETURN"))
    private void almighty$end(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, CallbackInfo ci) {
        if ((Object) this instanceof LavaFluid && level instanceof ServerLevel server) Afterwards.fireEnded(server, pos);
    }
    //?}
}
