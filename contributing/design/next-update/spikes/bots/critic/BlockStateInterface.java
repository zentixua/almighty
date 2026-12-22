package ua.zentix.almighty.engine.utils;
import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.utils.pathing.BetterWorldBorder;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
/**
 * Blocks for the engine. On the server thread it reads ready chunks (getChunkNow). For a search on the worker it takes a
 * copy of the sections around the bot first, so the worker never touches the world. A chunk that is not there is unloaded.
 */
public class BlockStateInterface {
    public static int RADIUS = 5;
    public static volatile long lastCopyNanos, lastCopySections;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    protected final Level world;
    private final ServerLevel level;
    public final BlockPos.MutableBlockPos isPassableBlockPos = new BlockPos.MutableBlockPos();
    public final BlockGetter access;
    public final BetterWorldBorder worldBorder;
    public final int minY, maxY;
    private final int height;
    private final Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> copy;
    private long prevKey = Long.MIN_VALUE;
    private PalettedContainer<BlockState>[] prev;
    private LevelChunk prevChunk;
    public BlockStateInterface(IPlayerContext ctx) { this(ctx, false); }
    public BlockStateInterface(IPlayerContext ctx, boolean copyLoadedChunks) {
        level = ctx.level();
        world = level;
        worldBorder = new BetterWorldBorder(level.getWorldBorder());
        minY = level.dimensionType().minY();
        height = level.dimensionType().height();
        maxY = minY + height - 1;
        access = new BlockStateInterfaceAccessWrapper(this);
        copy = copyLoadedChunks && ready != null ? ready.out : copyLoadedChunks ? copyAround(ctx.player().getBlockX() >> 4, ctx.player().getBlockZ() >> 4) : null;
    }
    @SuppressWarnings({"unchecked", "rawtypes"})
    private Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> copyAround(int cx, int cz) {
        long t = System.nanoTime();
        long n = 0;
        Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> out = new Long2ObjectOpenHashMap<>();
        for (int x = cx - RADIUS; x <= cx + RADIUS; x++) for (int z = cz - RADIUS; z <= cz + RADIUS; z++) {
            LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
            if (chunk == null) continue;
            LevelChunkSection[] s = chunk.getSections();
            PalettedContainer<BlockState>[] c = new PalettedContainer[s.length];
            for (int i = 0; i < s.length; i++) if (!s[i].hasOnlyAir()) { c[i] = s[i].getStates().copy(); n++; }
            out.put(key(x, z), c);
        }
        lastCopyNanos = System.nanoTime() - t;
        lastCopySections = n;
        return out;
    }
    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xFFFFFFFFL); }
    private boolean at(int x, int z) {
        if (copy == null) {
            if (prevChunk == null || prevChunk.getPos().x != x || prevChunk.getPos().z != z) prevChunk = level.getChunkSource().getChunkNow(x, z);
            return prevChunk != null;
        }
        long k = key(x, z);
        if (k != prevKey) { prevKey = k; prev = copy.get(k); }
        return prev != null;
    }
    public static Copy ready;
    public static final class Copy {
        final Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> out = new Long2ObjectOpenHashMap<>();
        final int cx, cz; int i;
        public Copy(int cx, int cz) { this.cx = cx; this.cz = cz; }
        @SuppressWarnings({"unchecked", "rawtypes"})
        public boolean step(ServerLevel level, int columns) {
            int side = 2 * RADIUS + 1;
            for (int end = Math.min(side * side, i + columns); i < end; i++) {
                int x = cx - RADIUS + i / side, z = cz - RADIUS + i % side;
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                LevelChunkSection[] s = chunk.getSections();
                PalettedContainer<BlockState>[] c = new PalettedContainer[s.length];
                for (int k = 0; k < s.length; k++) if (!s[k].hasOnlyAir()) c[k] = s[k].getStates().copy();
                out.put(key(x, z), c);
            }
            return i == side * side;
        }
    }
    public void claimCache() {}
    public void releaseCache() {}
    public boolean worldContainsLoadedChunk(int x, int z) { return at(x >> 4, z >> 4); }
    public boolean isLoaded(int x, int z) { return at(x >> 4, z >> 4); }
    public static Block getBlock(IPlayerContext ctx, BlockPos pos) { return get(ctx, pos).getBlock(); }
    public static BlockState get(IPlayerContext ctx, BlockPos pos) { return new BlockStateInterface(ctx).get0(pos.getX(), pos.getY(), pos.getZ()); }
    /** A block of a ready chunk, air elsewhere; server thread. */
    public static BlockState ready(Level world, BlockPos pos) {
        LevelChunk c = ((ServerLevel) world).getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return c == null ? AIR : c.getBlockState(pos);
    }
    public BlockState get0(BlockPos pos) { return get0(pos.getX(), pos.getY(), pos.getZ()); }
    public BlockState get0(int x, int y, int z) {
        y -= minY;
        if (y < 0 || y >= height || !at(x >> 4, z >> 4)) return AIR;
        if (copy == null) {
            LevelChunkSection s = prevChunk.getSections()[y >> 4];
            return s.hasOnlyAir() ? AIR : s.getBlockState(x & 15, y & 15, z & 15);
        }
        PalettedContainer<BlockState> s = prev[y >> 4];
        return s == null ? AIR : s.get(x & 15, y & 15, z & 15);
    }
}
