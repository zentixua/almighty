package ua.zentix.almighty.engine.api.utils;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.world.Rays;

/** Written for Almighty: upstream's rays through {@link Rays}, which reads only ready chunks. Server thread. */
public final class RayTraceUtils {
    private RayTraceUtils() {}

    public static HitResult rayTraceTowards(Entity entity, Rotation rotation, double reach) {
        return rayTraceTowards(entity, rotation, reach, false);
    }

    public static HitResult rayTraceTowards(Entity entity, Rotation rotation, double reach, boolean sneaking) {
        Vec3 start = sneaking ? inferSneakingEyePosition(entity) : entity.getEyePosition();
        Vec3 look = RotationUtils.calcLookDirectionFromRotation(rotation);
        return Rays.clip((ServerLevel) entity.level(), start, start.add(look.scale(reach)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, entity).block();
    }

    public static Vec3 inferSneakingEyePosition(Entity entity) {
        return new Vec3(entity.getX(), entity.getY() + entity.getEyeHeight(Pose.CROUCHING), entity.getZ());
    }
}
