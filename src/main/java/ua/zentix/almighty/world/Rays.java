package ua.zentix.almighty.world;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import ua.zentix.almighty.platform.Mc;

/**
 * Block rays without chunk loading: like {@code BlockGetter.clip} (block shape, interaction shape, fluid;
 * nearest hit), but only ready chunks are read ({@code getChunkNow}). An unloaded chunk is a wall:
 * the ray ends at its entrance, {@link Hit#unloaded()}. Server thread.
 */
public final class Rays {
    private Rays() {}

    /** Ray result: a hit or a miss at the end; {@code unloaded} means an unloaded chunk blocked the ray. */
    public record Hit(BlockHitResult block, boolean unloaded) {
        public boolean hit() {
            return !unloaded && block.getType() != BlockHitResult.Type.MISS;
        }
    }

    public static Hit clip(ServerLevel level, Vec3 from, Vec3 to, ClipContext.Block block, ClipContext.Fluid fluid, Entity entity) {
        CollisionContext collision = entity == null ? CollisionContext.empty() : CollisionContext.of(entity);
        ClipContext ctx = new ClipContext(from, to, block, fluid, collision);
        Chunks chunks = new Chunks(level);
        boolean[] unloaded = {false};
        BlockHitResult result = BlockGetter.traverseBlocks(from, to, ctx, (c, pos) -> {
            LevelChunk chunk = chunks.at(pos.getX(), pos.getZ());
            if (chunk == null) {
                unloaded[0] = true;
                Vec3 entry = new AABB(pos).clip(from, to).orElse(Vec3.atCenterOf(pos));
                return BlockHitResult.miss(entry, Mc.nearest(from.x - to.x, from.y - to.y, from.z - to.z), pos);
            }
            BlockState state = chunk.getBlockState(pos);
            FluidState fluidState = state.getFluidState();
            VoxelShape shape = c.getBlockShape(state, chunk, pos);
            BlockHitResult solid = shape.clip(from, to, pos);
            if (solid != null) {
                BlockHitResult face = state.getInteractionShape(chunk, pos).clip(from, to, pos);
                if (face != null && face.getLocation().distanceToSqr(from) < solid.getLocation().distanceToSqr(from)) {
                    solid = solid.withDirection(face.getDirection());
                }
            }
            BlockHitResult wet = c.getFluidShape(fluidState, chunk, pos).clip(from, to, pos);
            double ds = solid == null ? Double.MAX_VALUE : from.distanceToSqr(solid.getLocation());
            double dw = wet == null ? Double.MAX_VALUE : from.distanceToSqr(wet.getLocation());
            return ds <= dw ? solid : wet;
        }, c -> {
            Vec3 back = from.subtract(to);
            return BlockHitResult.miss(to, Mc.nearest(back.x, back.y, back.z), BlockPos.containing(to));
        });
        return new Hit(result, unloaded[0]);
    }

    /** What the client crosshair can pick ({@code GameRenderer.pick}): nonspectators that are pickable by a ray. */
    public static final java.util.function.Predicate<Entity> PICKABLE = e -> !e.isSpectator() && e.isPickable();

    /** The nearest entity a crosshair picks between the points, or null; {@code viewer} is whose eyes they are (null: a free camera). */
    public static EntityHitResult entity(ServerLevel level, Entity viewer, Vec3 from, Vec3 to) {
        AABB box = new AABB(from, to).inflate(1.0);
        return viewer != null ? ProjectileUtil.getEntityHitResult(viewer, from, to, box, PICKABLE, from.distanceToSqr(to))
                : ProjectileUtil.getEntityHitResult(level, null, from, to, box, PICKABLE, 0.0F);
    }

    /** Nothing between the points blocks vision (visual block shape; glass and other blocks without one are transparent). */
    public static boolean clear(ServerLevel level, Vec3 from, Vec3 to) {
        Hit hit = clip(level, from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, null);
        return !hit.unloaded() && hit.block().getType() == BlockHitResult.Type.MISS;
    }

    /** Chunks for consecutive points: reuse the same chunk without lookup; ready chunks only. */
    public static final class Chunks {
        private final ServerLevel level;
        private int cx = Integer.MIN_VALUE, cz = Integer.MIN_VALUE;
        private LevelChunk chunk;

        public Chunks(ServerLevel level) {
            this.level = level;
        }

        public LevelChunk at(int x, int z) {
            if (x >> 4 != cx || z >> 4 != cz) {
                cx = x >> 4;
                cz = z >> 4;
                chunk = level.getChunkSource().getChunkNow(cx, cz);
            }
            return chunk;
        }
    }
}
