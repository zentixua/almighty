package ua.zentix.almighty.engine.utils;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.utils.pathing.BetterWorldBorder;

/**
 * The only way the engine reads blocks (written for Almighty; {@code EngineSourceTest} holds it to that). On the server
 * thread it reads ready chunks ({@code getChunkNow}); a chunk that is not there counts as not loaded and is never loaded.
 * A search on the worker reads a {@link Copy} of the sections around the bot, made before, and never the world.
 */
public class BlockStateInterface {
    /** Chunks each way a copy holds: 121 columns, more than one search walks before the next one. */
    public static final int RADIUS = 5;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** What a player walks over without a jump. */
    private static final double STEP = 0.6;

    protected final Level world;
    private final ServerLevel level;
    public final BlockPos.MutableBlockPos isPassableBlockPos = new BlockPos.MutableBlockPos();
    public final BlockGetter access;
    public final BetterWorldBorder worldBorder;
    public final int minY, maxY;
    private final int height;
    private final Copy copy;
    private int prevX, prevZ;
    private boolean asked;
    private PalettedContainer<BlockState>[] prev;
    private LevelChunk prevChunk;

    public BlockStateInterface(IPlayerContext ctx) {
        this(ctx, false);
    }

    /** @param forAnotherThread read the context's finished copy instead of the world */
    public BlockStateInterface(IPlayerContext ctx, boolean forAnotherThread) {
        level = ctx.level();
        world = level;
        worldBorder = new BetterWorldBorder(level.getWorldBorder());
        minY = level.dimensionType().minY();
        height = level.dimensionType().height();
        maxY = minY + height - 1;
        access = new BlockStateInterfaceAccessWrapper(this);
        copy = forAnotherThread ? java.util.Objects.requireNonNull(ctx.copy, "no copy to search") : null;
    }

    /**
     * The block sections around a point, copied a few columns a tick: one piece of 121 columns took up to 36 ms. The parts
     * may differ by some ticks; the path is checked against the live world while it is walked. Server thread.
     */
    public static final class Copy {
        private final Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> columns = new Long2ObjectOpenHashMap<>();
        private final int cx, cz, radius;
        private int next;

        public Copy(int cx, int cz, int radius) {
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
        }

        public boolean around(int x, int z) {
            return x == cx && z == cz;
        }

        /** Copies up to {@code count} more columns; true when all are done. */
        public boolean step(ServerLevel level, int count) {
            int side = 2 * radius + 1;
            for (int end = Math.min(side * side, next + count); next < end; next++) {
                int x = cx - radius + next / side, z = cz - radius + next % side;
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk != null) columns.put(key(x, z), sections(chunk));
            }
            return next == side * side;
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private static PalettedContainer<BlockState>[] sections(LevelChunk chunk) {
            LevelChunkSection[] from = chunk.getSections();
            PalettedContainer<BlockState>[] to = new PalettedContainer[from.length];
            for (int i = 0; i < from.length; i++) if (!from[i].hasOnlyAir()) to[i] = from[i].getStates().copy();
            return to;
        }
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    /** Whether the chunk is there; keeps it for {@link #get0}. */
    private boolean at(int x, int z) {
        if (!asked || x != prevX || z != prevZ) {
            asked = true;
            prevX = x;
            prevZ = z;
            if (copy == null) prevChunk = level.getChunkSource().getChunkNow(x, z);
            else prev = copy.columns.get(key(x, z));
        }
        return copy == null ? prevChunk != null : prev != null;
    }

    /** Upstream keeps a block cache for the thread that searches; the copy is one already. */
    public void claimCache() {}

    public void releaseCache() {}

    public boolean worldContainsLoadedChunk(int x, int z) {
        return at(x >> 4, z >> 4);
    }

    public boolean isLoaded(int x, int z) {
        return at(x >> 4, z >> 4);
    }

    public static Block getBlock(IPlayerContext ctx, BlockPos pos) {
        return get(ctx, pos).getBlock();
    }

    public static BlockState get(IPlayerContext ctx, BlockPos pos) {
        return ready(ctx.world(), pos);
    }

    /** A block of a ready chunk, air elsewhere. Server thread. */
    public static BlockState ready(Level world, BlockPos pos) {
        LevelChunk chunk = ((ServerLevel) world).getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk == null ? AIR : chunk.getBlockState(pos);
    }

    public BlockState get0(BlockPos pos) {
        return get0(pos.getX(), pos.getY(), pos.getZ());
    }

    public BlockState get0(int x, int y, int z) {
        y -= minY;
        if (y < 0 || y >= height || !at(x >> 4, z >> 4)) return AIR;
        if (copy == null) {
            LevelChunkSection section = prevChunk.getSections()[y >> 4];
            return section.hasOnlyAir() ? AIR : section.getBlockState(x & 15, y & 15, z & 15);
        }
        PalettedContainer<BlockState> section = prev[y >> 4];
        return section == null ? AIR : section.get(x & 15, y & 15, z & 15);
    }

    /** The top of a block's collision shape: below zero for none, infinite for a mod's shape that needs its place in the world. */
    public static double top(BlockState state) {
        try {
            return state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).max(Direction.Axis.Y);
        } catch (RuntimeException e) {
            return Double.POSITIVE_INFINITY;
        }
    }

    /**
     * Whether a block the core does not know by class stands in the way although vanilla's {@code isPathfindable} lets it
     * pass: its default is "not a full cube", so a mod's table or machine would count as free ground. Ladders and
     * scaffolding are climbed.
     */
    public static boolean tall(BlockState state) {
        if (state.getBlock() instanceof LadderBlock || state.getBlock() instanceof ScaffoldingBlock) return false;
        return top(state) > STEP;
    }
}
