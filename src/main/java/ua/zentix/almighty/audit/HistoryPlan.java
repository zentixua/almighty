package ua.zentix.almighty.audit;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.effect.EffectReader;
import ua.zentix.almighty.world.WorldHistory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * What a rollback writes, worked out from the logger's rows before anything is touched. Each position gets one step, from
 * what stands there after its last row to what stood before its first: a chest placed, filled and broken in between never
 * stands again, where taking the rows back one by one would leave it there full. Pure; any thread.
 *
 * @param blocks     one step a position, oldest last row first
 * @param items      the container rows of the containers that then stand there, oldest first
 * @param leftOut    positions left as they are below the owner: fire, a fluid, an explosive or a block never built for
 *                   others stood there, and nothing before it
 * @param gone       positions whose block's mod is gone
 * @param between    positions where somebody outside these rows changed the block between two of them: only what came
 *                   after is taken back
 * @param otherBoxes container rows left out, since they were about a container that does not stand there then
 */
public record HistoryPlan(List<WorldHistory.BlockStep> blocks, List<WorldHistory.ItemStep> items, int leftOut, int gone, int between, int otherBoxes) {
    /** The rows, by their order, of the container that stands at a position after the rollback: later than {@code from}, up to {@code to}. */
    private record Window(long from, long to) {}

    /** {@code limited}: below the owner. */
    public static HistoryPlan of(WorldHistory.Taken t, boolean limited) {
        Map<Long, List<WorldHistory.BlockStep>> at = new HashMap<>();
        for (WorldHistory.BlockStep s : t.blocks()) at.computeIfAbsent(s.pos().asLong(), k -> new ArrayList<>()).add(s);
        List<WorldHistory.BlockStep> blocks = new ArrayList<>(at.size());
        Map<Long, Window> windows = new HashMap<>();
        int leftOut = 0, gone = 0, between = 0;
        for (var e : at.entrySet()) {
            List<WorldHistory.BlockStep> rows = e.getValue();
            int last = rows.size() - 1, first = last;
            while (first > 0 && sameBlock(rows.get(first - 1).after(), rows.get(first).before())) first--;
            if (first > 0) between++;
            BlockState after = rows.get(last).after();
            int to = first;
            while (to <= last && !writable(rows.get(to).before(), limited)) to++;
            if (after == null || to > first) {
                if (after == null || rows.get(first).before() == null) gone++;
                else leftOut++;
            }
            if (after == null || to > last) {
                // Nothing is written there: what stands there came with the last row.
                windows.put(e.getKey(), new Window(rows.get(last).order(), Long.MAX_VALUE));
                continue;
            }
            WorldHistory.BlockStep back = rows.get(to);
            windows.put(e.getKey(), new Window(to == 0 ? Long.MIN_VALUE : rows.get(to - 1).order(), back.order()));
            BlockState before = limited ? dry(back.before()) : back.before();
            CompoundTag data = back.data();
            if (before != after || data != null) blocks.add(new WorldHistory.BlockStep(rows.get(last).order(), back.pos(), before, after, data));
        }
        blocks.sort(Comparator.comparingLong(WorldHistory.BlockStep::order));
        List<WorldHistory.ItemStep> items = new ArrayList<>(t.items().size());
        for (WorldHistory.ItemStep i : t.items()) {
            Window w = windows.get(i.pos().asLong());
            if (w == null || i.order() > w.from() && i.order() <= w.to()) items.add(i);
        }
        return new HistoryPlan(blocks, items, leftOut, gone, between, t.items().size() - items.size());
    }

    /** The block steps cut into pieces ({@link RevertPieces}), the last one first. */
    List<List<Integer>> blockPieces() {
        return RevertPieces.of(IntStream.range(0, blocks.size()).boxed().toList(), i -> 0, i -> blocks.get(i).pos().asLong());
    }

    private static boolean sameBlock(BlockState a, BlockState b) {
        return a == null ? b == null : b != null && a.getBlock() == b.getBlock();
    }

    private static boolean writable(BlockState s, boolean limited) {
        return s != null && !(limited && (spreads(dry(s)) || s.is(ContentLimits.NEVER_BUILD)));
    }

    /** Below the owner a waterlogged block comes back without its water, which would flow. */
    private static BlockState dry(BlockState s) {
        return s.hasProperty(BlockStateProperties.WATERLOGGED) ? s.setValue(BlockStateProperties.WATERLOGGED, false) : s;
    }

    static boolean spreads(BlockState s) {
        return s.is(EffectReader.EXPLOSIVE_BLOCK) || EffectReader.spreads(s);
    }
}
