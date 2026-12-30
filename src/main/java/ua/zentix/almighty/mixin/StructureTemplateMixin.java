package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.audit.CommandRecord;

/**
 * {@code place template} writes a block without data over a lectern, a jukebox or a chest and lets it spill, where
 * {@code setblock}, {@code fill} and {@code clone} empty it first ({@code Clearable}). While the journal has a copy of the place
 * ({@link CommandRecord#recording}) it is emptied as they do: an undo brings it back full, and what it had spilled
 * would be there twice (#563; a chest's unrolled loot: {@link ContainersMixin}). A mixin because no event of either loader comes between a template and the block it writes;
 * the second of the method's {@code setBlock} calls is the template's own block, on every version.
 */
@Mixin(StructureTemplate.class)
abstract class StructureTemplateMixin {
    @WrapOperation(method = "placeInWorld", at = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/world/level/ServerLevelAccessor;setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"))
    private boolean almighty$emptied(ServerLevelAccessor level, BlockPos pos, BlockState state, int flags, Operation<Boolean> write) {
        // The same block in another state keeps its block entity, and what is in it.
        if (level instanceof ServerLevel server && CommandRecord.recording(server, pos) && !level.getBlockState(pos).is(state.getBlock())
                && level.getBlockEntity(pos) instanceof Clearable full) {
            full.clearContent();
        }
        return write.call(level, pos, state, flags);
    }
}
