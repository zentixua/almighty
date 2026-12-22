package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.world.WorldHistory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/**
 * The last job of a rollback ({@link HistoryUndo}): what went into containers and out of them, newest first, after the
 * blocks stand again; its description is the whole rollback's result. The logger's own code moves the items, and reads
 * the block without asking whether its chunk is loaded: every row therefore checks its chunk, and that of a double
 * chest's other half, first. Both halves go into the change, since the items may land in either.
 */
final class HistoryItems extends LeasedRows {
    private static final Logger LOG = LogUtils.getLogger();
    /** Players and items named in the result at most. */
    private static final int NAMED = 50;

    private record Took(String player, String item) {}

    private final String logger;
    private final Journal.Change change;
    private final long before;
    private final WorldHistory.Taken taken;
    private final HistoryPlan plan;
    private final Map<Took, Integer> returned = new LinkedHashMap<>();
    private int rows, moved, conflicts, noContainer, notLoaded, refused;

    HistoryItems(GmServer gm, ServerLevel level, String logger, Journal.Change change, List<BuildJob> blocks, WorldHistory.Taken taken,
                 HistoryPlan plan, List<List<Integer>> pieces) {
        super("history", gm, level, blocks, pieces);
        this.logger = logger;
        this.change = change;
        this.before = change.count();
        this.taken = taken;
        this.plan = plan;
    }

    /** The container rows cut into pieces. */
    static List<List<Integer>> pieces(HistoryPlan plan) {
        List<WorldHistory.ItemStep> items = plan.items();
        return RevertPieces.of(IntStream.range(0, items.size()).boxed().toList(), i -> 0, i -> items.get(i).pos().asLong());
    }

    /** Whether the rollback changed nothing: its pieces that still wait are stopped first. */
    boolean wroteNothing() {
        for (BuildJob b : blocks) if (!b.state().finished()) gm.jobs().cancel(b.id());
        // What a failed journal did not keep was written all the same.
        return change.count() == before && !change.lost();
    }

    @Override
    BlockPos at(int row) {
        return plan.items().get(row).pos();
    }

    @Override
    void row(int row) {
        put(plan.items().get(row));
    }

    private void put(WorldHistory.ItemStep s) {
        rows++;
        BlockPos pos = s.pos();
        for (BuildJob b : blocks) {
            if (b.conflicted(pos)) {
                conflicts++;
                return;
            }
        }
        if (!loaded(pos)) {
            notLoaded++;
            return;
        }
        BlockPos other = otherHalf(level.getBlockState(pos), pos);
        if (other != null && !loaded(other)) {
            notLoaded++;
            return;
        }
        BlockEntity box = level.getBlockEntity(pos), half = other == null ? null : level.getBlockEntity(other);
        if (!(box instanceof Container)) {
            noContainer++;
            return;
        }
        Journal.beforeEdit(box);
        if (half != null) Journal.beforeEdit(half);
        boolean ok;
        try {
            ok = s.apply(level.getServer());
        } catch (RuntimeException | LinkageError e) {
            LOG.warn("Almighty: {} could not take back {} at {}: {}", logger, s.item(), pos, e.toString());
            ok = false;
        }
        left(box);
        if (half != null) left(half);
        if (!ok) {
            refused++;
            return;
        }
        moved += s.count();
        if (s.takenBy() != null) returned.merge(new Took(s.takenBy(), s.item()), s.count(), Integer::sum);
    }

    /** What a container the blocks brought back holds now: the undo empties it only while it holds that. */
    private void left(BlockEntity be) {
        if (be instanceof Container c && !be.isRemoved()) change.left(dim, be.getBlockPos(), Fingerprints.contents(level.registryAccess(), c));
    }

    private static BlockPos otherHalf(BlockState s, BlockPos pos) {
        return s.getBlock() instanceof ChestBlock && s.getValue(ChestBlock.TYPE) != ChestType.SINGLE
                ? pos.relative(ChestBlock.getConnectedDirection(s)) : null;
    }

    @Override
    public double progress() {
        return plan.items().isEmpty() ? -1 : (double) rows / plan.items().size();
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("dimension", dim);
        out.addProperty("logger", logger);
        long back = 0, unchanged = 0, changedSince = 0;
        for (BuildJob b : blocks) {
            JsonObject d = b.describe();
            back += d.get("changed").getAsLong();
            if (d.has("unchanged")) unchanged += d.get("unchanged").getAsLong();
            if (d.has("conflicts")) changedSince += d.get("conflicts").getAsLong();
        }
        JsonObject b = new JsonObject();
        b.addProperty("put_back", back);
        number(b, "already_so", unchanged);
        number(b, "changed_since", changedSince + plan.between());
        number(b, "left_out_below_owner", plan.leftOut());
        number(b, "mod_gone", plan.gone());
        out.add("blocks", b);
        JsonObject i = new JsonObject();
        i.addProperty("moved", moved);
        number(i, "changed_since", conflicts);
        number(i, "of_a_container_since_gone", plan.otherBoxes());
        number(i, "container_gone", noContainer);
        number(i, "chunk_not_loaded", notLoaded);
        number(i, "no_room_or_not_there", refused);
        out.add("container_items", i);
        if (!returned.isEmpty()) {
            List<Map.Entry<Took, Integer>> most = new ArrayList<>(returned.entrySet());
            most.sort(Collections.reverseOrder(Map.Entry.comparingByValue()));
            JsonArray a = new JsonArray();
            for (var e : most.subList(0, Math.min(NAMED, most.size()))) {
                JsonObject o = new JsonObject();
                o.addProperty("player", e.getKey().player());
                o.addProperty("item", e.getKey().item());
                o.addProperty("count", e.getValue());
                a.add(o);
            }
            out.add("returned_though_taken_by", a);
            number(out, "returned_more", Math.max(0, most.size() - NAMED));
            out.addProperty("copies", "what these players took is back in its container, and they still have theirs");
        }
        if (taken.drops() > 0) out.addProperty("dropped", taken.drops() + " rows of dropped items, not taken back: whoever picked them up has them");
        number(out, "not_a_block_or_container", taken.other());
        if (!state().finished()) return;
        if (state() == State.DONE) {
            out.addProperty("undo", "undo {change: " + change.id + "} brings back what this rolled back");
        } else if (wroteNothing()) {
            out.addProperty("undo", "nothing was changed; the rows are given back to the log");
        } else {
            out.addProperty("half_done", HistoryUndo.halfDone(change.id));
        }
    }

    private static void number(JsonObject o, String key, long n) {
        if (n > 0) o.addProperty(key, n);
    }
}
