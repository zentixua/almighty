package ua.zentix.almighty.audit;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;

import java.util.List;

/**
 * A job over containers after the blocks around them are written: piece by piece ({@link RevertPieces}), each with its own
 * chunk lease, its rows from the last to the first, inside the tick budget.
 */
abstract class LeasedRows extends Job {
    protected final GmServer gm;
    protected final ServerLevel level;
    protected final String dim;
    protected final List<BuildJob> blocks;
    private final List<List<Integer>> pieces;
    private Areas.Lease lease;
    private int piece, row = -1;
    /** When the piece's wait began ({@link #ticks}, {@link System#nanoTime}); -1: not yet. */
    private long sinceTick = -1, since;

    LeasedRows(String kind, GmServer gm, ServerLevel level, List<BuildJob> blocks, List<List<Integer>> pieces) {
        super(kind);
        this.gm = gm;
        this.level = level;
        this.dim = Dims.id(level);
        this.blocks = List.copyOf(blocks);
        this.pieces = pieces;
    }

    abstract BlockPos at(int row);

    /** One row; its chunk may still be missing ({@link #loaded}). */
    abstract void row(int row);

    /** Every row was handled. */
    void last() {
        finish();
    }

    @Override
    public boolean effects() {
        return true;
    }

    @Override
    protected boolean working() {
        for (BuildJob b : blocks) if (b.state() != State.DONE) return false;
        return piece == pieces.size() || row >= 0 || lease != null && lease.isReady();
    }

    @Override
    protected void step(Budget budget) {
        for (BuildJob b : blocks) {
            if (!b.state().finished()) return;
            if (b.state() != State.DONE) {
                fail("The blocks were not all put back (job #" + b.id() + ": " + b.state().id() + "), so the containers were left");
                return;
            }
        }
        running();
        do {
            if (piece == pieces.size()) {
                last();
                return;
            }
            List<Integer> now = pieces.get(piece);
            if (row < 0) {
                if (!ready(now)) return;
                row = now.size();
            }
            row(now.get(--row));
            if (row == 0) next();
        } while (budget.left());
    }

    /** Whether the piece can go on: its chunks are there, or were waited for long enough (its rows then find theirs or not). */
    private boolean ready(List<Integer> rows) {
        if (sinceTick < 0) {
            sinceTick = ticks();
            since = System.nanoTime();
        }
        // Both: chunks load by the clock, and ticks may race (/tick sprint) or crawl.
        boolean enough = ticks() - sinceTick > HistoryUndo.CHUNK_WAIT_TICKS && System.nanoTime() - since > HistoryUndo.CHUNK_WAIT_TICKS * 50_000_000L;
        if (lease == null) {
            int x1 = Integer.MAX_VALUE, z1 = Integer.MAX_VALUE, x2 = Integer.MIN_VALUE, z2 = Integer.MIN_VALUE;
            for (int i : rows) {
                BlockPos p = at(i);
                x1 = Math.min(x1, p.getX());
                z1 = Math.min(z1, p.getZ());
                x2 = Math.max(x2, p.getX());
                z2 = Math.max(z2, p.getZ());
            }
            try {
                lease = gm.areas().acquire(level, kind() + " #" + id(), x1, z1, x2, z2, 0);
            } catch (RpcException e) {
                // No room for more chunks now: others release theirs.
                return enough;
            }
        }
        return enough || lease.isReady() || lease.refusal() != null;
    }

    private void next() {
        release();
        lease = null;
        piece++;
        row = -1;
        sinceTick = -1;
    }

    protected final boolean loaded(BlockPos p) {
        return level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) != null;
    }

    @Override
    protected void release() {
        if (lease != null) lease.release();
    }
}
