package ua.zentix.almighty.audit;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;

/**
 * Writes to be taken back, cut into pieces of consecutive ones, each within one dimension and 128×128 blocks: what is
 * spread over the map goes back piece by piece, each leasing only its own chunks. One cut for the journal's undo and the
 * rollback of a logging mod's rows ({@link HistoryUndo}).
 */
final class RevertPieces {
    private RevertPieces() {}

    /** At most this many pieces of consecutive writes; more: one per region. */
    static final int MOST = 64;

    /**
     * The pieces of {@code kept} (indices, oldest write first), the last writes' piece first: they run one after another
     * (a block beside a piece edge, such as redstone wire, may rewrite itself when its neighbour changes).
     */
    static List<List<Integer>> of(List<Integer> kept, IntUnaryOperator dim, IntToLongFunction pos) {
        List<List<Integer>> groups = new ArrayList<>();
        List<Integer> piece = null;
        int minX = 0, maxX = 0, minZ = 0, maxZ = 0, pieceDim = -1;
        for (int i : kept) {
            long pp = pos.applyAsLong(i);
            int x = BlockPos.getX(pp), z = BlockPos.getZ(pp);
            boolean fits = piece != null && dim.applyAsInt(i) == pieceDim && Math.max(maxX, x) - Math.min(minX, x) < 128
                    && Math.max(maxZ, z) - Math.min(minZ, z) < 128;
            if (!fits) {
                piece = new ArrayList<>();
                groups.add(piece);
                pieceDim = dim.applyAsInt(i);
                minX = maxX = x;
                minZ = maxZ = z;
            }
            piece.add(i);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        if (groups.size() > MOST) {
            // Writes alternating between far places (thousands of runs): bound the pieces by area instead, one per
            // dimension and 128×128-block region, newest last write first. Exact order then holds within a region.
            Map<String, List<Integer>> byRegion = new LinkedHashMap<>();
            for (int i : kept) {
                long pp = pos.applyAsLong(i);
                String k = dim.applyAsInt(i) + "/" + (BlockPos.getX(pp) >> 7) + "/" + (BlockPos.getZ(pp) >> 7);
                byRegion.computeIfAbsent(k, x -> new ArrayList<>()).add(i);
            }
            groups = new ArrayList<>(byRegion.values());
            groups.sort(Comparator.comparingInt(g -> g.get(g.size() - 1)));
        }
        Collections.reverse(groups);
        return groups;
    }
}
