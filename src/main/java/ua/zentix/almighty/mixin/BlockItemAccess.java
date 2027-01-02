package ua.zentix.almighty.mixin;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** What an item would place, asked without placing it: {@code BlockItem.place} works it out itself and says it to nobody. */
@Mixin(BlockItem.class)
public interface BlockItemAccess {
    @Invoker("getPlacementState")
    BlockState almighty$placement(BlockPlaceContext context);
}
