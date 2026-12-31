package ua.zentix.almighty.engine.utils;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityAttachment;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;

/**
 * The body a way is planned for (written for Almighty), as the game has it at this moment: its box and what its attributes
 * and effects let it do, whoever changed them. An {@link #ordinary} one, a player's, walks by the core's own moves, which
 * have that body built into them; any other by {@link Room} and {@code MovementStride}, which measure this one.
 *
 * @param step what it walks up without a jump, blocks
 * @param jump how high its feet get in a jump
 * @param fall how far it falls unhurt
 * @param speed its walking speed (the attribute, without sprinting); 0 for any that a player has with the usual effects
 */
public record Body(double width, double height, double step, double jump, double fall, double speed) {
    /** A player's walking speed, and between which speeds the core's own moves steer well and their time limits hold. */
    private static final double WALK = 0.1, SLOWEST = 0.03, FASTEST = 0.2;
    /** A jump ends below this many blocks: no body jumps higher than a world is high. */
    private static final double HIGHEST = 512;
    private static final ResourceLocation SPRINTING = ResourceLocation.withDefaultNamespace("sprinting");
    private static final Body PLAYER = new Body(0.6F, 1.8F, 0.6F, jump(0.42F, 0.08), 3, 0);

    /**
     * To a thousandth, the box up and the rest to the nearest: a body is another one when somebody changed it, not when the
     * last digit of a float does.
     */
    public Body {
        width = Math.ceil(width * 1000 - 0.01) / 1000;
        height = Math.ceil(height * 1000 - 0.01) / 1000;
        step = Math.round(step * 1000) / 1000.0;
        jump = Math.round(jump * 1000) / 1000.0;
        fall = Math.round(fall * 1000) / 1000.0;
        speed = Math.round(speed * 100000) / 100000.0;
    }

    /** Whether the core's own moves are right for it. */
    public boolean ordinary() {
        return equals(PLAYER);
    }

    /** Half its width. */
    public double half() {
        return width / 2;
    }

    /** How many times longer than a player it needs for a block, at least once. */
    public double slowness() {
        return speed == 0 ? 1 : Math.max(1, WALK / speed);
    }

    /**
     * Measures one bot's body, or the mount's it steers, every tick: what the game says is read, and the body worked out
     * again only when something of it is another than a tick ago.
     */
    public static final class Gauge {
        private LivingEntity mover;
        private AttributeInstance step, strength, gravity, safe, damage, speed;
        /** What was read last, in the order of {@link #read}. */
        private final double[] last = new double[10], now = new double[10];
        private Body body;

        public Body measure(ServerPlayer player, LivingEntity mover) {
            if (mover != this.mover) {
                this.mover = mover;
                step = mover.getAttribute(Attributes.STEP_HEIGHT);
                strength = mover.getAttribute(Attributes.JUMP_STRENGTH);
                gravity = mover.getAttribute(Attributes.GRAVITY);
                safe = mover.getAttribute(Attributes.SAFE_FALL_DISTANCE);
                damage = mover.getAttribute(Attributes.FALL_DAMAGE_MULTIPLIER);
                speed = mover.getAttribute(Attributes.MOVEMENT_SPEED);
                body = null;
            }
            read(player);
            if (body == null || !Arrays.equals(now, last)) {
                System.arraycopy(now, 0, last, 0, now.length);
                // A mount jumps by a charge of the rider's key, not by the key.
                double jump = mover != player ? 0 : jump(now[3] + now[8], now[4]);
                double fall = now[6] <= 0 || now[9] > 0 ? Integer.MAX_VALUE : now[5] + Math.round(now[8] * 10);
                double pace = Body.speed(mover);
                body = new Body(now[0], now[1], now[2], jump, fall, mover == player && pace >= SLOWEST && pace <= FASTEST ? 0 : pace);
            }
            return body;
        }

        private void read(ServerPlayer player) {
            double width = mover.getBbWidth(), height = mover.getBbHeight();
            if (mover != player) {
                // Up to the rider's head, as they sit when the mount stands still: a rearing horse is no other body.
                var seat = mover.getDimensions(Pose.STANDING).attachments().get(EntityAttachment.PASSENGER, 0, 0);
                height = Math.max(height, seat.y - player.getVehicleAttachmentPoint(mover).y + player.getBbHeight());
            } else if (player.getPose() != Pose.STANDING && !lies(player)) {
                // Sneaking or swimming now, it stands up as it walks on.
                var standing = player.getDimensions(Pose.STANDING);
                width = standing.width();
                height = standing.height();
            }
            now[0] = width;
            now[1] = height;
            // With a rider in the saddle vanilla lets a mount step up a whole block at least.
            now[2] = mover != player ? mover.maxUpStep() : value(step, 0.6);
            now[3] = value(strength, 0.42);
            now[4] = mover.isNoGravity() ? 0 : value(gravity, 0.08);
            now[5] = value(safe, 3);
            now[6] = value(damage, 1);
            now[7] = value(speed, 0);
            boolean effects = !mover.getActiveEffectsMap().isEmpty();
            // A tenth for each level of jump boost, and a block more to fall.
            now[8] = effects ? mover.getJumpBoostPower() : 0;
            now[9] = effects && mover.hasEffect(MobEffects.SLOW_FALLING) ? 1 : 0;
        }

        private static double value(AttributeInstance attribute, double without) {
            return attribute == null ? without : attribute.getValue();
        }

        /** Why no way can be planned for it at all, whatever the ground; null when one can. After {@link #measure}. */
        public String unable(ServerPlayer player) {
            if (player.isSleeping()) return "the bot lies asleep: it has to leave the bed first";
            if (last[7] < 0.0005) return "the bot cannot walk: its movement speed is 0 (the attribute movement_speed, or an effect)";
            if (last[4] <= 0) return "the bot cannot walk: without gravity it has no hold on the ground";
            return null;
        }
    }

    /** Under a roof too low to stand under, a player's body crawls or crouches without a key: that is the one it has. */
    private static boolean lies(ServerPlayer p) {
        return !p.isInWater() && !p.isShiftKeyDown() && (p.getPose() == Pose.SWIMMING || p.getPose() == Pose.CROUCHING);
    }

    /** Its walking speed now, sprinting left out. */
    public static double speed(LivingEntity mover) {
        AttributeInstance speed = mover.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) return 0;
        AttributeModifier sprint = speed.getModifier(SPRINTING);
        return speed.getValue() / (sprint == null ? 1 : 1 + sprint.amount());
    }

    /** The top of a jump, by vanilla's own steps: up by the speed, then gravity and drag. */
    private static double jump(double speed, double gravity) {
        double height = 0;
        for (double v = speed; v > 0.003 && height < HIGHEST; v = (v - gravity) * 0.98F) height += v;
        return Math.min(height, HIGHEST);
    }

    /** For a reason an agent reads: the size when it is not a player's, and what else was changed. */
    @Override
    public String toString() {
        if (ordinary()) return "a player's body";
        StringBuilder out = new StringBuilder("a body ").append(round(width)).append(" wide and ").append(round(height)).append(" high");
        if (Math.abs(step - PLAYER.step) > 0.01) out.append(", stepping up ").append(round(step));
        if (Math.abs(jump - PLAYER.jump) > 0.01) out.append(jump == 0 ? ", without a jump" : ", jumping " + round(jump));
        if (fall != PLAYER.fall) out.append(fall > HIGHEST ? ", unhurt by any fall" : ", falling " + round(fall) + " unhurt");
        return out.toString();
    }

    private static String round(double value) {
        return new java.math.BigDecimal(value).setScale(2, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    /** Whether it still falls or floats rather than stands: what a reason says of a body that does not come down. */
    public static String floats(LivingEntity mover) {
        Vec3 v = mover.getDeltaMovement();
        return mover.hasEffect(MobEffects.LEVITATION) ? "it floats up by the effect levitation" : v.y > 0 ? "something carries it up" : "it hangs in the air";
    }
}
