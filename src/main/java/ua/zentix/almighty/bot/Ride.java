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
    private final Set<Controls.Key> pressed = EnumSet.noneOf(Controls.Key.class);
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
        if (p.level() != level) return end(bot, p, out, "the bot is in another dimension", left);
        if (left <= order.within()) return end(bot, p, out, null, left);
        if (p.isDeadOrDying()) return end(bot, p, out, "the bot died", left);
        if (ticks >= order.maxTicks()) return end(bot, p, out, "did not arrive within " + ticks + " ticks", left);
        if (sinceBetter >= STUCK) return end(bot, p, out, "stuck" + WalkTo.against(p), left);
        ticks++;
        if (left < best - 0.1) {
            best = left;
            sinceBetter = 0;
        } else if (!bot.loading()) sinceBetter++;
        Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
        key(bot, p, Controls.Key.FORWARD, true);
        key(bot, p, Controls.Key.SPRINT, order.sprint());
        key(bot, p, Controls.Key.JUMP, p.isInWater() || p.isInLava() || p.horizontalCollision && p.onGround());
        return false;
    }

    /** Only what it pressed itself is let go. */
    private void key(Bot bot, ServerPlayer p, Controls.Key key, boolean down) {
        if (!down) {
            if (pressed.remove(key)) bot.controls.release(p, key);
        } else if (!bot.controls.held().contains(key)) {
            pressed.add(key);
            bot.controls.press(p, key, null);
        }
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, String reason, double left) {
        cancel(bot, p);
        return WalkTo.end(p, out, reason, left, ticks);
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        for (Controls.Key key : pressed) bot.controls.release(p, key);
        pressed.clear();
    }
}
