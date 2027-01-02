package ua.zentix.almighty.engine.utils;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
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
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.pathing.precompute.Ternary;
import ua.zentix.almighty.engine.utils.pathing.BetterWorldBorder;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * The only way the engine reads blocks (written for Almighty; {@code EngineSourceTest} holds it to that). On the server
 * thread it reads ready chunks ({@code getChunkNow}); a chunk that is not there counts as not loaded and is never loaded.
 * A search on the worker reads a {@link Copy} of the sections around the bot, made before, and never the world.
 */
public class BlockStateInterface {
    /** Chunks each way a copy holds: 121 columns, more than one search walks before the next one. */
    public static final int RADIUS = 5;
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    /** What a player walks up without a jump, and with one. */
    private static final double STEP = 0.6, JUMP = 1.25;
    /** What the core adds to a body's height to tell which cell its feet are in. */
    public static final double FEET = 0.1251;
    /** Half a player's width. */
    private static final double BODY = 0.3;
    /** The top of a block a body can stand on: its head still ends below the third cell. */
    private static final double HIGHEST = 1.2;
    /**
     * Every block state's collision shape and {@link Footing} by its registry id, worked out when first asked; a race
     * writes the same answer twice.
     */
    private static final VoxelShape[] SHAPES = new VoxelShape[Block.BLOCK_STATE_REGISTRY.size()];
    private static final VoxelShape[] OUTLINES = new VoxelShape[SHAPES.length];
    private static final Footing[] FOOTINGS = new Footing[SHAPES.length];
    /** Some body, no entity in particular: a mod may answer {@code CollisionContext.empty()} with another shape than bodies meet. */
    private static final CollisionContext SOMEBODY = new CollisionContext() {
        @Override
        public boolean isDescending() {
            return false;
        }

        @Override
        public boolean isAbove(VoxelShape shape, BlockPos pos, boolean canAscend) {
            return true;
        }

        @Override
        public boolean isHoldingItem(Item item) {
            return false;
        }

        @Override
        public boolean canStandOnFluid(FluidState above, FluidState fluid) {
            return false;
        }

        //? if >=26.1 {
        /*@Override
        public boolean alwaysCollideWithFluid() {
            return false;
        }

        @Override
        public VoxelShape getCollisionShape(BlockState state, net.minecraft.world.level.CollisionGetter level, BlockPos pos) {
            return state.getCollisionShape(level, pos, this);
        }
        *///?}
    };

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
        this(ctx.level(), forAnotherThread ? java.util.Objects.requireNonNull(ctx.copy, "no copy to search") : null);
    }

    /** @param copy what is read instead of the world, for another thread; null: the world */
    public BlockStateInterface(ServerLevel of, Copy copy) {
        level = of;
        world = level;
        worldBorder = new BetterWorldBorder(level.getWorldBorder());
        minY = level.dimensionType().minY();
        height = level.dimensionType().height();
        maxY = minY + height - 1;
        access = new BlockStateInterfaceAccessWrapper(this);
        this.copy = copy;
    }

    /**
     * The block sections around a point, copied a few columns a tick: one piece of 121 columns took up to 36 ms. The parts
     * may differ by some ticks; the path is checked against the live world while it is walked. Server thread.
     */
    public static final class Copy {
        private final Long2ObjectOpenHashMap<PalettedContainer<BlockState>[]> columns = new Long2ObjectOpenHashMap<>();
        /** Columns copied lately, for whoever is near: a hundred bots at one place would else hold a hundred copies of it. */
        private static final Map<ServerLevel, Long2ObjectOpenHashMap<Column>> LATELY = new WeakHashMap<>();
        private static final int LATELY_MOST = 1024;

        private record Column(PalettedContainer<BlockState>[] sections, long at) {}

        private final int cx, cz, radius, age;
        private int next;

        /** @param age ticks a column copied for another bot may be old to serve; 0: every one is copied now */
        public Copy(int cx, int cz, int radius, int age) {
            this.cx = cx;
            this.cz = cz;
            this.radius = radius;
            this.age = age;
        }

        public boolean around(int x, int z) {
            return x == cx && z == cz;
        }

        /** Copies up to {@code count} more columns; true when all are done. */
        public boolean step(ServerLevel level, int count) {
            int side = 2 * radius + 1;
            long now = level.getGameTime();
            var lately = age == 0 ? null : LATELY.computeIfAbsent(level, l -> new Long2ObjectOpenHashMap<>());
            if (lately != null && next == 0) {
                lately.values().removeIf(c -> now - c.at > age || now < c.at);
                if (lately.size() > LATELY_MOST) lately.clear();
            }
            for (; count > 0 && next < side * side; next++) {
                int x = cx - radius + next / side, z = cz - radius + next % side;
                Column there = lately == null ? null : lately.get(key(x, z));
                if (there != null && now - there.at <= age) {
                    columns.put(key(x, z), there.sections);
                    continue;
                }
                count--;
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                PalettedContainer<BlockState>[] sections = sections(chunk);
                columns.put(key(x, z), sections);
                if (lately != null) lately.put(key(x, z), new Column(sections, now));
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

    /**
     * What a block the core does not know by class offers a body, read from its collision shape.
     *
     * @param height where a body let down on the block's middle comes to stand; 0 where none can
     * @param ground it also holds a body over any of its corners, so one walks on from it to the next block, diagonally
     *         too; a lantern or a shaft holds one only in the middle: a player hops over it
     */
    public record Footing(double height, boolean ground) {
        static final Footing NONE = new Footing(0, false);
    }

    public static Footing footing(BlockState state) {
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        Footing known = FOOTINGS[id];
        return known != null ? known : (FOOTINGS[id] = measure(state));
    }

    private static Footing measure(BlockState state) {
        Block block = state.getBlock();
        // What is walked through is not stood on; nor is what hurts, holds a jump back (honey), changes its shape with its
        // place or gives way (a dripleaf). The core avoids every fluid, but water in a slab does not change where one stands.
        if (MovementHelper.canWalkThroughBlockState(state) != Ternary.NO || block.hasDynamicShape() || block.getJumpFactor() < 1 || block == Blocks.BIG_DRIPLEAF
                || state.getFluidState().isEmpty() && MovementHelper.avoidWalkingInto(state) || WalkNodeEvaluator.isBurningBlock(state)) return Footing.NONE;
        VoxelShape shape = shape(state);
        double middle = held(shape, 0.5, 0.5);
        if (middle <= 0 || middle > HIGHEST) return Footing.NONE;
        boolean ground = true;
        for (int corner = 0; corner < 4; corner++) {
            double at = held(shape, corner & 1, corner >> 1);
            // A pit (a cauldron), out of which a body does not walk.
            if (at > middle + STEP) return Footing.NONE;
            ground &= at > 0 && at >= middle - STEP;
        }
        return new Footing(middle, ground);
    }

    /** Where a body let down from above with its middle at this point stops, as vanilla's own movement works it out; 0: it falls past. */
    private static double held(VoxelShape shape, double x, double z) {
        return shape.isEmpty() ? 0 : 2 + shape.collide(Direction.Axis.Y, new AABB(x - BODY, 2, z - BODY, x + BODY, 3, z + BODY), -2);
    }

    /** How high above the floor of its cell a body stands on a block; 1 on whatever has no shape of its own to stand on. */
    private static double height(BlockState state) {
        double height = footing(state).height;
        return height > 0 ? height : 1;
    }

    /** From standing on one block to standing on another whose cell is {@code up} higher: more than a step, so a jump. */
    public static boolean needsJump(BlockState from, BlockState to, int up) {
        return up + height(to) - height(from) > STEP;
    }

    /** The same, more than a jump. */
    public static boolean tooHigh(BlockState from, BlockState to, int up) {
        return up + height(to) - height(from) > JUMP;
    }

    /** Standing on it, a body is so deep in its cell that the full blocks beside it are no step up. */
    public static boolean sunken(BlockState state) {
        return height(state) < 1 - STEP;
    }

    /** So low that the feet of a body on it are still in the block's own cell: the core counts them in the one above. */
    public static boolean low(BlockState state) {
        return height(state) + FEET < 1;
    }

    /** A body can stand on it, if only in the middle. */
    public static boolean holds(BlockState state) {
        return footing(state).height > 0;
    }

    /** A block's collision shape for a body; endless for a mod's that needs its place in the world. */
    public static VoxelShape shape(BlockState state) {
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        VoxelShape shape = SHAPES[id];
        if (shape != null) return shape;
        try {
            shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, SOMEBODY);
        } catch (RuntimeException e) {
            shape = Shapes.INFINITY;
        }
        return SHAPES[id] = shape;
    }

    /** What a crosshair meets of a block; a mod's that needs its place in the world counts as a whole one. */
    public static VoxelShape outline(BlockState state) {
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        VoxelShape shape = OUTLINES[id];
        if (shape != null) return shape;
        try {
            shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, SOMEBODY);
        } catch (RuntimeException e) {
            shape = Shapes.block();
        }
        return OUTLINES[id] = shape;
    }

    /** The top of a block's collision shape: below zero for none, infinite for a mod's shape that needs its place in the world. */
    public static double top(BlockState state) {
        return shape(state).max(Direction.Axis.Y);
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
