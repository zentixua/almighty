package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.NeighborUpdater;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.building.BuildJob;

/**
 * #817, #859: the places of a running undo, or of a template being laid, hear nothing of the changes beside them
 * until all are written ({@link BuildJob#holdsBack}). Every shape update and every neighbour change of a level reaches its block through these two methods, whoever sent it (the
 * undo's own write, a removed rail, a block outside that broke), so one place covers a torch that would pop off, a rail,
 * sand and water alike. A mixin because no loader has an event where one block hears: NeoForge's
 * {@code NeighborNotifyEvent} is for the sender, all its neighbours at once, and not for shape updates; Fabric has none.
 * {@code UPDATE_KNOWN_SHAPE}, which vanilla's structures are placed with, silences every neighbour, also those outside.
 */
@Mixin(NeighborUpdater.class)
interface NeighborUpdaterMixin {
    //? if >=26.1 {
    /*@Inject(method = "executeShapeUpdate", at = @At("HEAD"), cancellable = true)
    private static void almighty$shape(LevelAccessor level, Direction side, BlockPos pos, BlockPos from, BlockState neighbour, int flags, int limit,
            CallbackInfo ci) {
        if (BuildJob.holdsBack(level, pos, side)) ci.cancel();
    }

    @Inject(method = "executeUpdate", at = @At("HEAD"), cancellable = true)
    private static void almighty$neighbour(Level level, BlockState state, BlockPos pos, Block changed, net.minecraft.world.level.redstone.Orientation orientation,
            boolean moved, CallbackInfo ci) {
        if (BuildJob.holdsBack(level, pos, null)) ci.cancel();
    }
    *///?} else {
    @Inject(method = "executeShapeUpdate", at = @At("HEAD"), cancellable = true)
    private static void almighty$shape(LevelAccessor level, Direction side, BlockState neighbour, BlockPos pos, BlockPos from, int flags, int limit,
            CallbackInfo ci) {
        if (BuildJob.holdsBack(level, pos, side)) ci.cancel();
    }

    @Inject(method = "executeUpdate", at = @At("HEAD"), cancellable = true)
    private static void almighty$neighbour(Level level, BlockState state, BlockPos pos, Block changed, BlockPos from, boolean moved, CallbackInfo ci) {
        if (BuildJob.holdsBack(level, pos, null)) ci.cancel();
    }
    //?}
}
