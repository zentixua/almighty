package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Afterwards;

/**
 * Fire lava a GM change poured lights (G54): while lava the journal knows as that change's takes its random tick (the
 * one that sets fire to flammable blocks nearby), the fire it lights records into the change ({@link Afterwards#fluid}),
 * and that fire is known in turn ({@code FireBlockMixin}). Why a mixin: no loader event brackets a fluid's random tick
 * (NeoForge's {@code fireFluidPlaceBlockEvent} fires inside it, without an end, and Fabric has none). One emptiness
 * check per lava random tick while no GM lava or fire is known.
 */
@Mixin(LavaFluid.class)
abstract class LavaFluidMixin {
    //? if >=26.1 {
    /*@Inject(method = "randomTick", at = @At("HEAD"))
    private void almighty$begin(ServerLevel level, BlockPos pos, FluidState state, RandomSource random, CallbackInfo ci) {
        Afterwards.fluid(level, pos);
    }

    @Inject(method = "randomTick", at = @At("RETURN"))
    private void almighty$end(ServerLevel level, BlockPos pos, FluidState state, RandomSource random, CallbackInfo ci) {
        Afterwards.fireEnded(level, pos);
    }
    *///?} else {
    @Inject(method = "randomTick", at = @At("HEAD"))
    private void almighty$begin(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, RandomSource random, CallbackInfo ci) {
        if (level instanceof ServerLevel server) Afterwards.fluid(server, pos);
    }

    @Inject(method = "randomTick", at = @At("RETURN"))
    private void almighty$end(net.minecraft.world.level.Level level, BlockPos pos, FluidState state, RandomSource random, CallbackInfo ci) {
        if (level instanceof ServerLevel server) Afterwards.fireEnded(server, pos);
    }
    //?}
}
