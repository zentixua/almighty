package ua.zentix.almighty.building;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2ByteLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import ua.zentix.almighty.platform.Mc;

/**
 * What the places of a running revert or template did not hear of the changes beside them ({@link BuildJob#holdsBack}), to be
 * told once all of it is written. By section, then by the place in it: one map of two million places takes 0.4 s to grow once,
 * in one tick.
 */
final class Unheard {
    /** A bit per side whose shape update it missed, and one for the neighbour changes. */
    private static final int NEIGHBOUR = 1 << 6, EVERYTHING = (1 << 7) - 1;
    private final Long2ObjectLinkedOpenHashMap<Short2ByteLinkedOpenHashMap> sections = new Long2ObjectLinkedOpenHashMap<>();

    /** {@code side}: where the changed block is, for a shape update; null for a neighbour change. */
    void add(BlockPos pos, Direction side) {
        add(pos, side == null ? NEIGHBOUR : 1 << side.ordinal());
    }

    void addAll(BlockPos pos) {
        add(pos, EVERYTHING);
    }

    private void add(BlockPos pos, int what) {
        var places = sections.computeIfAbsent(SectionPos.asLong(pos), k -> new Short2ByteLinkedOpenHashMap());
        short at = SectionPos.sectionRelativePos(pos);
        places.put(at, (byte) (places.get(at) | what));
    }

    boolean isEmpty() {
        return sections.isEmpty();
    }

    /** The first of the places hears what it missed. */
    void tellNext(ServerLevel level, int flags) {
        long section = sections.firstLongKey();
        var places = sections.get(section);
        // Its own position: a block may keep the one it is given (a piston's block event).
        BlockPos pos = SectionPos.of(section).relativeToBlockPos(places.firstShortKey());
        int what = places.removeFirstByte();
        if (places.isEmpty()) sections.removeFirst();
        if (level.getBlockState(pos).isAir()) return;
        for (Direction side : Direction.values()) {
            if ((what & 1 << side.ordinal()) == 0) continue;
            BlockPos beside = pos.relative(side);
            Mc.shapeUpdate(level, side, pos, level.getBlockState(beside), beside, flags & ~Block.UPDATE_SUPPRESS_DROPS);
        }
        // Of no block in particular: a door takes no notice of a change of its own kind.
        if ((what & NEIGHBOUR) != 0) Mc.neighborChanged(level, pos, Blocks.AIR);
    }

    void clear() {
        sections.clear();
        sections.trim();
    }
}
