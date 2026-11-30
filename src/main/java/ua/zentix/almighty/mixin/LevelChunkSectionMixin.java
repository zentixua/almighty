package ua.zentix.almighty.mixin;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.StrikeShots;

/**
 * Strike snapshots (feedback F8b): the first write into a section an open strike window watches copies the section
 * first ({@link StrikeShots#writing}). Why a mixin: no event reports a block write, and mods write sections directly
 * (Incoming's nuclear ruins never reach {@code LevelChunk.setBlockState}, the journal's other hook); this method is
 * where every block write ends, vanilla's included. Costs one volatile read while no window is open, else one
 * identity-map lookup (worldgen threads write unwatched sections: a miss).
 */
@Mixin(LevelChunkSection.class)
abstract class LevelChunkSectionMixin {
    @Inject(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("HEAD"))
    private void almighty$copy(int x, int y, int z, BlockState state, boolean lock, CallbackInfoReturnable<BlockState> cir) {
        if (StrikeShots.watching()) StrikeShots.writing((LevelChunkSection) (Object) this);
    }
}
