package baritone.api.utils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
/** Upstream's rays, through ours: only ready chunks are read. */
public final class RayTraceUtils {
    public static ClipContext.Fluid fluidHandling = ClipContext.Fluid.NONE;
    public static HitResult rayTraceTowards(Entity e, Rotation r, double reach) { return rayTraceTowards(e, r, reach, false); }
    public static HitResult rayTraceTowards(Entity e, Rotation r, double reach, boolean sneaking) {
        Vec3 start = sneaking ? inferSneakingEyePosition(e) : e.getEyePosition(1.0F);
        Vec3 d = RotationUtils.calcLookDirectionFromRotation(r);
        return ua.zentix.almighty.world.Rays.clip((ServerLevel) e.level(), start, start.add(d.x * reach, d.y * reach, d.z * reach),
                ClipContext.Block.OUTLINE, fluidHandling, e).block();
    }
    public static Vec3 inferSneakingEyePosition(Entity e) {
        return new Vec3(e.getX(), e.getY() + e.getEyeHeight(net.minecraft.world.entity.Pose.CROUCHING), e.getZ());
    }
}
