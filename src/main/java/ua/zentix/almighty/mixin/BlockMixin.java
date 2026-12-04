package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.CommandRecord;

/**
 * Lead's N9 and #587: a block a knock-on update breaks (a lantern under a ceiling an undo removed, a torch on a block a
 * {@code fill … replace} removed, a rail or redstone wire that pops off its support) drops no item only where an undo
 * would put it back ({@link CommandRecord#restores}): vanilla clears {@code UPDATE_SUPPRESS_DROPS} for neighbours' shape
 * updates, so the write's own flag does not reach them, and a block back beside its drop would be duplicated. Anywhere
 * else vanilla drops it: nothing records it, so nothing brings it back.
 *
 * <p>The hook is on {@code Block.dropResources}, where a broken block's own drops go: {@code Level.destroyBlock}
 * (lanterns, torches) and blocks that pop off in {@code neighborChanged} themselves (rails, redstone wire, repeaters)
 * both call it. Not covered: a container's contents ({@code Containers.dropContents}; writes clear containers before
 * they replace them), direct {@code popResource} calls, and blocks that break on a later scheduled tick (sugar cane,
 * cactus, scaffolding), outside the change. One thread-local read when no change is open. A mixin because Fabric has no event for a block's drops
 * before they spawn; NeoForge's {@code BlockDropsEvent} would serve there, but one mixin serves both loaders.
 */
@Mixin(Block.class)
abstract class BlockMixin {
    @Inject(method = "dropResources(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V",
            at = @At("HEAD"), cancellable = true)
    private static void almighty$noDrop(BlockState state, Level level, BlockPos pos, CallbackInfo ci) {
        if (level != null && CommandRecord.restores(level, pos)) ci.cancel();
    }

    @Inject(method = "dropResources(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/LevelAccessor;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;)V",
            at = @At("HEAD"), cancellable = true)
    private static void almighty$noDropAccessor(BlockState state, LevelAccessor level, BlockPos pos, BlockEntity blockEntity, CallbackInfo ci) {
        if (level instanceof Level l && CommandRecord.restores(l, pos)) ci.cancel();
    }

    @Inject(method = "dropResources(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/item/ItemStack;)V",
            at = @At("HEAD"), cancellable = true)
    private static void almighty$noDropBroken(BlockState state, Level level, BlockPos pos, BlockEntity blockEntity, Entity breaker, ItemStack tool,
            CallbackInfo ci) {
        if (level != null && CommandRecord.restores(level, pos)) ci.cancel();
    }
}
