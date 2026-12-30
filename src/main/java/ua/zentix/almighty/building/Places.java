package ua.zentix.almighty.building;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2IntOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * A number per block position, kept by section: a block and the six beside it are asked together, and one map of a large
 * change's positions sends every question to another part of memory.
 */
final class Places {
    private final Long2ObjectOpenHashMap<Short2IntOpenHashMap> sections = new Long2ObjectOpenHashMap<>();
    private final int none;
    /** The section last asked for; null: it has no place. */
    private Short2IntOpenHashMap last;
    private long lastKey = Long.MIN_VALUE;

    /** {@code none}: what a position without a number answers. */
    Places(int none) {
        this.none = none;
    }

    int get(long pos) {
        Short2IntOpenHashMap section = section(pos);
        return section == null ? none : section.get(within(pos));
    }

    /** The number it had. */
    int put(long pos, int value) {
        Short2IntOpenHashMap section = section(pos);
        if (section == null) {
            section = last = new Short2IntOpenHashMap();
            section.defaultReturnValue(none);
            sections.put(lastKey, section);
        }
        return section.put(within(pos), value);
    }

    private Short2IntOpenHashMap section(long pos) {
        long key = SectionPos.blockToSection(pos);
        if (key != lastKey) {
            lastKey = key;
            last = sections.get(key);
        }
        return last;
    }

    private static short within(long pos) {
        return (short) ((BlockPos.getX(pos) & 15) << 8 | (BlockPos.getZ(pos) & 15) << 4 | BlockPos.getY(pos) & 15);
    }
}
