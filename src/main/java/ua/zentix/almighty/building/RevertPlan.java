package ua.zentix.almighty.building;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * What a revert ({@link BuildJob#revert}) puts back, one piece of a change: what its writes found, in the order the change
 * made them, and the order they go back in. Made off the server thread: two million positions take a third of a second.
 */
public final class RevertPlan {
    /** What {@link #next} says of a place this piece does not write, or no longer does ({@code BACK - } the index of its last write). */
    static final int NONE = -1, BACK = -2;

    /** By index, a write each: its position, the state it found and the state it left. */
    final long[] pos;
    final int[] state, expect;
    /** What the block entity it found held; absent: nothing. */
    final Int2ObjectOpenHashMap<CompoundTag> nbt = new Int2ObjectOpenHashMap<>();
    /** The contents (hash) it left in a container, from the journal's records; absent: none. */
    final Int2IntOpenHashMap contents = new Int2IntOpenHashMap();
    final int[] bounds = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
    private final int[] order;
    /** By index: the write at the same position that goes back after it (an earlier one of the change). */
    private final int[] following;
    /** By position: {@link #next}. */
    private final Places pending = new Places(NONE);
    private int step;

    /**
     * The first {@code n} writes of a piece, oldest first: what each position held {@code before} (with its block entity's
     * data, {@code tags}) and {@code after} it. {@code contents}: what the last write at a position left in a container there,
     * by position; null: none. Any thread.
     */
    public RevertPlan(long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tags, int n, Long2IntMap contents) {
        this.pos = java.util.Arrays.copyOf(pos, n);
        this.state = new int[n];
        this.expect = new int[n];
        this.following = new int[n];
        for (int i = 0; i < n; i++) {
            state[i] = Block.getId(before[i]);
            // No new block (its mod is gone, the owner forced the revert): the world loads it as air, so air is what the
            // change left there; anything built since is a conflict as usual.
            expect[i] = Block.getId(after[i] == null ? Blocks.AIR.defaultBlockState() : after[i]);
            if (tags[i] != null) nbt.put(i, tags[i]);
            int[] c = {BlockPos.getX(pos[i]), BlockPos.getY(pos[i]), BlockPos.getZ(pos[i])};
            for (int a = 0; a < 3; a++) {
                bounds[a] = Math.min(bounds[a], c[a]);
                bounds[a + 3] = Math.max(bounds[a + 3], c[a]);
            }
            // A position written twice goes back through its latest write first.
            following[i] = pending.put(pos[i], i);
        }
        if (contents != null) {
            // It belongs to the last write at a position only: an earlier one's revert must not expect it.
            LongOpenHashSet seen = new LongOpenHashSet();
            for (int i = n - 1; i >= 0; i--) if (seen.add(pos[i]) && contents.containsKey(pos[i])) this.contents.put(i, contents.get(pos[i]));
        }
        this.order = bottomUp(this.pos);
    }

    /**
     * The order a revert writes in (#587): lowest position first, and at one height in the reverse of the change's
     * order, so a position written twice goes back to what it held first. Bottom up, a block that needs support (a
     * rail, redstone wire, a torch) finds it already there: placed first, redstone wire checks its support at once
     * and removes itself, which would lose it. A stable counting sort by height: linear in the positions.
     */
    static int[] bottomUp(long[] pos) {
        int[] order = new int[pos.length];
        if (pos.length == 0) return order;
        int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
        for (long p : pos) {
            min = Math.min(min, BlockPos.getY(p));
            max = Math.max(max, BlockPos.getY(p));
        }
        int[] start = new int[max - min + 2];
        for (long p : pos) start[BlockPos.getY(p) - min + 1]++;
        for (int k = 1; k < start.length; k++) start[k] += start[k - 1];
        for (int i = pos.length - 1; i >= 0; i--) order[start[BlockPos.getY(pos[i]) - min]++] = i;
        return order;
    }

    int size() {
        return pos.length;
    }

    /** The index of the write that goes back now; {@link #NONE}: all have. */
    int advance() {
        if (step == order.length) return NONE;
        int i = order[step++];
        pending.put(pos[i], following[i] == NONE ? BACK - i : following[i]);
        return i;
    }

    /** The index of the next write at a position; from {@link #BACK} down once the last one there went back; {@link #NONE}: not a place of this piece. */
    int next(BlockPos at) {
        int x = at.getX(), z = at.getZ();
        return x < bounds[0] || x > bounds[3] || z < bounds[2] || z > bounds[5] ? NONE : pending.get(at.asLong());
    }
}
