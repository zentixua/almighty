package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.platform.Mc;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The undo of what a rollback moved in containers it did not place ({@link HistoryItems}), after the blocks. A job of its
 * own, unlike other changes' edits: a rollback reaches containers where nobody is, so its undo must too. Each goes back
 * only while it holds what the rollback left in it, known by the hash from that moment, not from the change's end: a
 * player may take the items while later rows still run.
 */
final class HistoryEdits extends LeasedRows {
    private final Journal.Change change;
    private final List<JournalFiles.Edited> edits;
    private final Map<Long, Integer> left;
    private final Set<Long> back = new HashSet<>();
    private int conflicts, notLoaded;

    HistoryEdits(GmServer gm, ServerLevel level, Journal.Change change, List<BuildJob> blocks, List<JournalFiles.Edited> edits,
                 Map<Long, Integer> left) {
        super("revert", gm, level, blocks, RevertPieces.of(edits.size(), i -> edits.get(i).pos()));
        this.change = change;
        this.edits = edits;
        this.left = left == null ? Map.of() : left;
    }

    /** The containers put back so far. */
    Set<Long> back() {
        return back;
    }

    @Override
    BlockPos at(int row) {
        return BlockPos.of(edits.get(row).pos());
    }

    @Override
    void row(int row) {
        BlockPos pos = at(row);
        if (!loaded(pos)) {
            notLoaded++;
            return;
        }
        if (!(level.getBlockEntity(pos) instanceof Container c)
                || Fingerprints.contents(level.registryAccess(), c) != left.getOrDefault(pos.asLong(), 0)
                || !Mc.replaceBlockEntity(level, pos, edits.get(row).before())) {
            conflicts++;
            return;
        }
        if (change != null && level.getBlockEntity(pos) instanceof Container now) {
            change.left(dim, pos, Fingerprints.contents(level.registryAccess(), now));
        }
        back.add(pos.asLong());
    }

    @Override
    void last() {
        if (notLoaded > 0) fail(notLoaded + " containers are in chunks that did not load: undo the change again");
        else finish();
    }

    @Override
    public double progress() {
        return edits.isEmpty() ? -1 : (double) (back.size() + conflicts + notLoaded) / edits.size();
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("dimension", dim);
        JsonObject be = new JsonObject();
        be.addProperty("restored", back.size());
        if (conflicts > 0) be.addProperty("conflicts", conflicts);
        if (notLoaded > 0) be.addProperty("unloaded", notLoaded);
        out.add("block_entities", be);
    }
}
