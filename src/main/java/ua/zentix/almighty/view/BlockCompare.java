package ua.zentix.almighty.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Observe;
import ua.zentix.almighty.world.Rays;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A box beside another place or a structure template: only where they differ, grouped by what stands here and there. In portions. */
public final class BlockCompare extends Job {
    static final int MAX_PLACES = 64, MAX_PLACES_IN_ALL = 1024, MAX_PAIRS = 128;
    private static final int UNIT = 512;

    /** What the box is compared with, asked position by position, by height, then z, then x. */
    public interface Other {
        /** A portion begins: chunks may have loaded or gone since the last one. */
        default void begin() {}

        /** The block at an offset from the lowest corner; null: nothing to compare with ({@link #absent}). */
        BlockState at(int x, int y, int z);

        /** What a null means, as the answer's field. */
        String absent();

        void describe(JsonObject with);
    }

    private record Pair(BlockState here, BlockState there) {}

    private static final class Found {
        private long count;
        private final JsonArray places = new JsonArray();
    }

    private final ServerLevel level;
    private final int[] lo, size;
    /** Let go of when it ends: the last jobs stay in the history. */
    private Other other;
    private final String absentIs;
    private final JsonObject with = new JsonObject();
    private final Node needs;
    private final boolean properties;
    private Rays.Chunks chunks;
    private final Map<Pair, Found> found = new LinkedHashMap<>();
    private int x, y, z, listed;
    private long compared, different, notLoaded, absent;

    /**
     * {@code properties}: a block in another state differs too (a door open, stairs turned); {@code needs}: the right it was read
     * by where not everybody has it (a template may keep what no longer stands anywhere), null: anyone may know.
     */
    public BlockCompare(ServerLevel level, int[] lo, int[] size, Other other, boolean properties, Node needs) throws RpcException {
        super("compare");
        this.level = level;
        this.lo = lo;
        this.size = size;
        this.other = other;
        this.absentIs = other.absent();
        other.describe(with);
        this.properties = properties;
        this.needs = needs;
        for (int side : size) if (side < 1) throw RpcException.badRequest("Nothing to compare: it has no blocks (a template a datapack names and does not have is empty)");
        int most = GmConfig.BUILD_MAX_BLOCKS.get();
        if ((double) size[0] * size[1] * size[2] > most) throw RpcException.badRequest("Box: at most " + most + " blocks to compare: compare it in parts");
    }

    /** The place whose lowest corner is {@code from}, of any dimension. */
    public static Other place(ServerLevel level, int[] from) {
        return new Other() {
            private Rays.Chunks there;

            @Override
            public void begin() {
                there = new Rays.Chunks(level, 8);
            }

            @Override
            public BlockState at(int x, int y, int z) {
                return there.state(from[0] + x, from[1] + y, from[2] + z);
            }

            @Override
            public String absent() {
                return "not_loaded_there";
            }

            @Override
            public void describe(JsonObject with) {
                with.add("start", Observe.ints(from));
                with.addProperty("dimension", Dims.id(level));
            }
        };
    }

    @Override
    protected void step(Budget budget) {
        running();
        chunks = new Rays.Chunks(level, 8);
        other.begin();
        do {
            for (int n = 0; n < UNIT; n++) {
                cell();
                if (++x < size[0]) continue;
                x = 0;
                if (++z < size[2]) continue;
                z = 0;
                if (++y == size[1]) {
                    finish();
                    return;
                }
            }
        } while (budget.left());
    }

    private void cell() {
        BlockState there = other.at(x, y, z), here = chunks.state(lo[0] + x, lo[1] + y, lo[2] + z);
        if (here == null) notLoaded++;
        else if (there == null) absent++;
        else {
            compared++;
            // Air of any kind is nothing.
            if (properties ? here == there : here.getBlock() == there.getBlock()) return;
            if (here.isAir() && there.isAir()) return;
            different++;
            Pair pair = properties ? new Pair(here, there) : new Pair(here.getBlock().defaultBlockState(), there.getBlock().defaultBlockState());
            Found f = found.get(pair);
            if (f == null) {
                if (found.size() == MAX_PAIRS) return;
                found.put(pair, f = new Found());
            }
            f.count++;
            if (f.places.size() == MAX_PLACES || listed == MAX_PLACES_IN_ALL) return;
            listed++;
            f.places.add(Observe.ints(lo[0] + x, lo[1] + y, lo[2] + z));
        }
    }

    /** The call that waited has it. */
    @Override
    public boolean announce() {
        return unwatched();
    }

    @Override
    protected void release() {
        other = null;
        chunks = null;
    }

    private String name(BlockState s) {
        return properties ? BlockStateParser.serialize(s) : BuiltInRegistries.BLOCK.getKey(s.getBlock()).toString();
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("dimension", Dims.id(level));
        out.add("from", Observe.ints(lo));
        out.add("size", Observe.ints(size));
        out.add("with", with.deepCopy());
        out.addProperty("compared", compared);
        out.addProperty("different", different);
        if (notLoaded > 0) out.addProperty("not_loaded", notLoaded);
        if (absent > 0) out.addProperty(absentIs, absent);
    }

    @Override
    public Node payloadNeeds() {
        return needs;
    }

    /** What differs and where is for who asked: the job itself tells how much. */
    @Override
    protected void payload(JsonObject out) {
        List<Map.Entry<Pair, Found>> most = new ArrayList<>(found.entrySet());
        most.sort((a, b) -> Long.compare(b.getValue().count, a.getValue().count));
        JsonArray changes = new JsonArray();
        long shown = 0;
        for (var e : most) {
            Found f = e.getValue();
            JsonObject o = new JsonObject();
            o.addProperty("here", name(e.getKey().here()));
            o.addProperty("there", name(e.getKey().there()));
            o.addProperty("count", f.count);
            o.add("at", f.places.deepCopy());
            if (f.count > f.places.size()) o.addProperty("more", f.count - f.places.size());
            changes.add(o);
            shown += f.count;
        }
        out.add("changes", changes);
        if (shown < different) out.addProperty("other_changes", different - shown);
        found.clear();
        out.addProperty("note", "blocks alone: what containers and signs hold is not compared");
    }
}
