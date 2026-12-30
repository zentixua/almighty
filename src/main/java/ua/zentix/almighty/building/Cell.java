package ua.zentix.almighty.building;

import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.policy.ContentLimits;

/**
 * What a build does at a position, and what the checks before it need to know of it. Exactly one of {@code block},
 * {@code state} and {@code save} is set.
 *
 * @param block written as {@code /setblock} writes it: a state left out follows its neighbours
 * @param state written exactly, as a structure template holds it, and only where it differs
 * @param data with {@code state}: the block entity's data; null: the template tells none
 * @param dataLeft with {@code state}: the template has data here that the caller may not write
 * @param save nothing is written: the position is read into this template
 * @param carried what the block's data carries, for the quotas
 * @param explosive an explosive block (TNT)
 * @param kills it kills whoever stands in it
 * @param spreads it spreads by itself (fire, a fluid)
 */
public record Cell(BlockInput block, BlockState state, CompoundTag data, boolean dataLeft, TemplateSave save,
                   ContentLimits.Amounts carried, boolean explosive, boolean kills, boolean spreads) {
    /** Whether it clears the position. */
    public boolean air() {
        return save == null && (block != null ? block.getState() : state).isAir();
    }
}
