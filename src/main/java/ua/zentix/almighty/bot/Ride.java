package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

import java.util.EnumSet;
import java.util.Set;

/**
 * {@code walk_to} on a mount or a vehicle: straight to the point, the mount keeping its own height: face it, forward (and
 * sprint), jump against a block when grounded, upward in water. No way round obstacles: {@link Walk} knows only a body on
 * foot. Less than 0.1 blocks closer in 60 ticks means stuck.
 */
final class Ride implements Steps.Walking {
    private static final int STUCK = 60;

    private final WalkTo.Order order;
    private Level level;
    private int ticks, sinceBetter;
    private double best = Double.MAX_VALUE;

    Ride(WalkTo.Order order) {
        this.order = order;
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        double dx = order.point().x - p.getX(), dz = order.point().z - p.getZ();
        double left = Math.sqrt(dx * dx + dz * dz);
        if (level == null) level = p.level();
        if (p.level() != level) return WalkTo.end(bot, p, out, "the bot is in another dimension", left, ticks);
        if (left <= order.within()) return WalkTo.end(bot, p, out, null, left, ticks);
        if (p.isDeadOrDying()) return WalkTo.end(bot, p, out, "the bot died", left, ticks);
        if (ticks >= order.maxTicks()) return WalkTo.end(bot, p, out, "did not arrive within " + ticks + " ticks", left, ticks);
        if (sinceBetter >= STUCK) return WalkTo.end(bot, p, out, "stuck", left, ticks);
        ticks++;
        if (left < best - 0.1) {
            best = left;
            sinceBetter = 0;
        } else if (!bot.loading()) sinceBetter++;
        Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
        Set<Controls.Key> want = EnumSet.of(Controls.Key.FORWARD);
        if (order.sprint()) want.add(Controls.Key.SPRINT);
        if (p.isInWater() || p.isInLava() || p.horizontalCollision && p.onGround()) want.add(Controls.Key.JUMP);
        bot.controls.steer(p, want);
        return false;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        bot.controls.steer(p, Set.of());
    }
}
