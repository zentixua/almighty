package ua.zentix.almighty.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Which blocks stand in a box too large to write out ({@link BlockText}), and where those asked for are. One 16-block section
 * at a time: its palette, vanilla's list of the states it holds, says at once that a block is not among its 4,096.
 */
public final class BlockCount extends Job {
    static final int MAX_EDGE = 1024, MAX_PLACES = 64, MAX_PLACES_IN_ALL = 1024;

    /** What was found of one block: how many and, where it was asked for, the box they lie in and the first of them. */
    private final class Found {
        private long count;
        private final int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        private final JsonArray places = new JsonArray();

        private void at(int... pos) {
            for (int a = 0; a < 3; a++) {
                lo[a] = Math.min(lo[a], pos[a]);
                hi[a] = Math.max(hi[a], pos[a]);
            }
            if (places.size() == MAX_PLACES || listed == MAX_PLACES_IN_ALL) return;
            listed++;
            places.add(array(pos));
        }
    }

    private final ServerLevel level;
    private final int[] lo = new int[3], hi = new int[3];
    private final Predicate<BlockState> wanted;
    private final Map<Block, Found> found = new IdentityHashMap<>();
    private int cx, cz, sectionY, missing, listed;

    /** {@code wanted}: the blocks to find, with their places; null: every block but air is counted. */
    public BlockCount(ServerLevel level, int[] from, int[] to, Predicate<BlockState> wanted) throws RpcException {
        super("blocks");
        this.level = level;
        this.wanted = wanted;
        for (int a = 0; a < 3; a++) {
            lo[a] = Math.min(from[a], to[a]);
            hi[a] = Math.max(from[a], to[a]);
        }
        if ((long) hi[0] - lo[0] >= MAX_EDGE || (long) hi[2] - lo[2] >= MAX_EDGE) throw RpcException.badRequest("Box: at most " + MAX_EDGE + " blocks each way");
        lo[1] = Math.max(lo[1], Mc.minBuildHeight(level));
        hi[1] = Math.min(hi[1], Mc.maxBuildHeight(level) - 1);
        if (lo[1] > hi[1]) throw RpcException.badRequest("Box is outside the world's height, " + Mc.minBuildHeight(level) + ".." + (Mc.maxBuildHeight(level) - 1));
        cx = lo[0] >> 4;
        cz = lo[2] >> 4;
        sectionY = lo[1] >> 4;
    }

    /** Whether a state is one of {@code blocks}, each as a command's block test names it: an id or {@code #tag}, with states where given. */
    public static Predicate<BlockState> wanted(HolderLookup<Block> registry, List<String> blocks) throws RpcException {
        if (blocks.isEmpty()) throw RpcException.badRequest("find: at least one block");
        // The states themselves: one look per block of the box, however many were named.
        Set<BlockState> any = new ReferenceOpenHashSet<>();
        for (String text : new LinkedHashSet<>(blocks)) {
            try {
                BlockStateParser.parseForTesting(registry, text, false).ifLeft(block -> block.blockState().getBlock().getStateDefinition().getPossibleStates().stream()
                        .filter(s -> block.properties().entrySet().stream().allMatch(p -> s.getValue(p.getKey()).equals(p.getValue()))).forEach(any::add))
                .ifRight(tag -> tag.tag().forEach(block -> block.value().getStateDefinition().getPossibleStates().stream()
                        .filter(s -> tag.vagueProperties().entrySet().stream().allMatch(p -> has(s, p.getKey(), p.getValue()))).forEach(any::add)));
            } catch (CommandSyntaxException e) {
                throw RpcException.badRequest("find \"" + text + "\": " + e.getMessage());
            }
        }
        return any::contains;
    }

    private static boolean has(BlockState state, String name, String value) {
        Property<?> p = state.getBlock().getStateDefinition().getProperty(name);
        return p != null && p.getValue(value).filter(state.getValue(p)::equals).isPresent();
    }

    @Override
    protected void step(Budget budget) {
        running();
        do {
            LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
            if (chunk == null) missing++;
            else read(chunk.getSection(chunk.getSectionIndexFromSectionY(sectionY)));
            if (chunk != null && ++sectionY <= hi[1] >> 4) continue;
            sectionY = lo[1] >> 4;
            if (++cx <= hi[0] >> 4) continue;
            cx = lo[0] >> 4;
            if (++cz > hi[2] >> 4) {
                finish();
                return;
            }
        } while (budget.left());
    }

    private void read(LevelChunkSection section) {
        if (wanted == null ? section.hasOnlyAir() : !section.maybeHas(wanted)) return;
        int x0 = cx << 4, y0 = sectionY << 4, z0 = cz << 4;
        int ax = Math.max(lo[0] - x0, 0), ay = Math.max(lo[1] - y0, 0), az = Math.max(lo[2] - z0, 0);
        int bx = Math.min(hi[0] - x0, 15), by = Math.min(hi[1] - y0, 15), bz = Math.min(hi[2] - z0, 15);
        for (int y = ay; y <= by; y++) {
            for (int z = az; z <= bz; z++) {
                for (int x = ax; x <= bx; x++) {
                    BlockState state = section.getBlockState(x, y, z);
                    if (wanted == null ? state.isAir() : !wanted.test(state)) continue;
                    Found f = found.computeIfAbsent(state.getBlock(), b -> new Found());
                    f.count++;
                    if (wanted != null) f.at(x0 + x, y0 + y, z0 + z);
                }
            }
        }
    }

    /** The call that waited has it. */
    @Override
    public boolean announce() {
        return unwatched();
    }

    @Override
    protected void release() {}

    @Override
    protected void details(JsonObject out) {
        out.addProperty("dimension", Dims.id(level));
        out.add("from", array(lo));
        out.add("to", array(hi));
        List<Map.Entry<Block, Found>> most = new ArrayList<>(found.entrySet());
        most.sort((a, b) -> Long.compare(b.getValue().count, a.getValue().count));
        JsonObject blocks = new JsonObject();
        for (Map.Entry<Block, Found> e : most) {
            Found f = e.getValue();
            String id = BuiltInRegistries.BLOCK.getKey(e.getKey()).toString();
            if (wanted == null) {
                blocks.addProperty(id, f.count);
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("count", f.count);
            o.add("from", array(f.lo));
            o.add("to", array(f.hi));
            o.add("at", f.places.deepCopy());
            if (f.count > f.places.size()) o.addProperty("more", f.count - f.places.size());
            blocks.add(id, o);
        }
        out.add("blocks", blocks);
        if (missing > 0) out.addProperty("chunks_not_loaded", missing);
        if (wanted == null) out.addProperty("note", "Counted, too large to write out (at most " + BlockText.MAX_EDGE + " a side, " + BlockText.MAX_BLOCKS + " in all); find: [blocks] says where they are");
    }

    private static JsonArray array(int... pos) {
        JsonArray out = new JsonArray();
        for (int v : pos) out.add(v);
        return out;
    }
}
