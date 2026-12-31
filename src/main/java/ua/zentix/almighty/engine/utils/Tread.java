package ua.zentix.almighty.engine.utils;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * How to hold the forward key so that a body of any speed on any ground comes to rest at a point (written for Almighty).
 * Vanilla keeps a part of a body's speed each tick, so it glides on after the key is up: the key goes up when the glide
 * covers the rest. A body so fast that one press would carry it past goes softly, sneaking.
 *
 * @param yaw where to look: against the drift, so that the glide ends at the point
 */
public record Tread(float yaw, boolean forward, boolean soft, boolean sprint) {
    /** The part of its speed a body keeps in the air, and the push of a key there; in water. */
    private static final double AIR = 0.91, AIR_PUSH = 0.02, WATER = 0.8;
    /** A press longer than this is worth making softer. */
    private static final double LONG = 0.35, SOFT = 0.3;
    /** The least one press moves a body sideways, and how near counts as on the point itself. */
    private static final double LEAST = 0.002, NEAR = 0.01;

    /**
     * @param wx,wz the way it goes there, of length 1: it is kept on that line, since a gap may be hardly wider than the
     *         body; both 0 for none
     * @param exact to the point itself, past it rather than short of it: the edge the body still stands on, or has to step
     *         onto, may be under the last bit of it
     * @param beyond blocks past the point it may still run on before it has to stop
     * @param sneaks whether sneaking slows it: a rider's sneak key means getting off
     */
    public static Tread towards(LivingEntity body, double x, double z, double wx, double wz, double beyond, boolean exact, boolean sneaks) {
        Ground ground = Ground.under(body);
        double kept = ground.kept, push = ground.push;
        Vec3 v = body.getDeltaMovement();
        double dx = x - body.getX(), dz = z - body.getZ();
        double gx = v.x / (1 - kept), gz = v.z / (1 - kept), press = ground.press();
        // What is left once the glide is over; on the line, how much of it along and how much across.
        double ex = dx - gx, ez = dz - gz, along = ex * wx + ez * wz + beyond, rest = Math.hypot(ex, ez);
        double ax = ex, az = ez;
        if (along > press / 2) {
            // As much sideways as brings it onto the line with this press, the rest onward.
            double off = ez * wx - ex * wz, across = Math.clamp(off / press, -0.9, 0.9);
            // Held by an edge a hair off the line: vanilla drops a movement as small as that.
            if (body.horizontalCollision && Math.abs(off) > 1.0E-6) across = Math.copySign(Math.max(Math.abs(across), LEAST / push), off);
            double on = Math.sqrt(1 - across * across);
            ax = wx * on - wz * across;
            az = wz * on + wx * across;
            rest = along;
        }
        float yaw = (float) (Mth.atan2(az, ax) * Mth.RAD_TO_DEG) - 90.0F;
        // To the hair: on until the glide carries it past, and back only from rest, or it would never leave the edge.
        boolean forward = exact ? rest > NEAR && ex * dx + ez * dz > 0 : rest > press / 2, soft = false;
        if (!exact && sneaks && body.onGround() && press > LONG && rest < press) {
            forward = rest > press * SOFT / 2;
            soft = forward;
        }
        return new Tread(yaw, forward, soft, forward && !soft && rest > press * 3);
    }

    /**
     * What a tick of the key does where the body is.
     *
     * @param kept the part of its speed the body keeps each tick
     * @param push the speed the key adds
     */
    private record Ground(double kept, double push) {
        static Ground under(LivingEntity body) {
            if (body.isInWater()) return new Ground(WATER, AIR_PUSH);
            if (!body.onGround()) return new Ground(AIR, AIR_PUSH);
            BlockPos under = BlockPos.containing(body.getX(), body.getY() - 0.500001, body.getZ());
            double slip = BlockStateInterface.ready(body.level(), under).getBlock().getFriction();
            return new Ground(slip * AIR, Body.speed(body) * 0.21600002 / (slip * slip * slip));
        }

        /** How far one press carries the body, its glide included. */
        double press() {
            return push / (1 - kept);
        }
    }

    /** How near to a point the body comes for certain: a mount has no softer press than a whole one. */
    public static double nearest(LivingEntity body, boolean sneaks) {
        return Ground.under(body).press() * (sneaks ? SOFT : 1) / 2;
    }
}
