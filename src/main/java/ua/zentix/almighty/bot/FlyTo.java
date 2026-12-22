package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.world.Observe;

import java.util.EnumSet;
import java.util.Set;

/**
 * {@code walk_to} in creative flight (#689): straight to a point, height included, ending at rest there. A key goes up
 * as soon as the glide left in the bot covers the rest of the way, and the result is read once the glide is over.
 * One press moves a bot 0.54 blocks across and 0.375 up or down, so it comes to rest up to half of that off.
 * No way round obstacles: less than 0.1 blocks closer in 60 ticks means stuck.
 */
final class FlyTo implements Steps.Step {
    /** Vanilla's flight ({@code LivingEntity.travel}, {@code Player.travel}): the speed kept each tick, across and up or down. */
    private static final double KEPT_FLAT = 0.91, KEPT_UP = 0.6;
    /** Slower than this on an axis is zero to vanilla ({@code LivingEntity.aiStep}): the bot moves no more. */
    private static final double STILL = 0.003;
    private static final int STUCK = 60, COAST = 100;
    private static final Set<Controls.Key> KEYS = EnumSet.of(Controls.Key.FORWARD, Controls.Key.BACK, Controls.Key.LEFT, Controls.Key.RIGHT,
            Controls.Key.JUMP, Controls.Key.SNEAK, Controls.Key.SPRINT);

    private final double x, z, within;
    /** NaN: the height it has when the step starts. */
    private double y;
    private final boolean sprint;
    private final int maxTicks;
    private int ticks, sinceBetter, coasted;
    private double best = Double.MAX_VALUE;
    private Level level;
    /** Why it gave up; the keys are up and it waits for the glide to end. */
    private String gaveUp;

    /** {@code to}: [x, z] or [x, y, z]; whole x and z name a block, its middle is meant, as in the other steps. */
    FlyTo(double[] to, boolean sprint, double within, int maxTicks) {
        double tx = to[0], tz = to[to.length - 1];
        boolean block = tx == Math.rint(tx) && tz == Math.rint(tz) && (to.length == 2 || to[1] == Math.rint(to[1]));
        this.x = block ? tx + 0.5 : tx;
        this.y = to.length == 3 ? to[1] : Double.NaN;
        this.z = block ? tz + 0.5 : tz;
        this.sprint = sprint;
        this.within = within;
        this.maxTicks = maxTicks;
    }

    /** {@code walk_to}: this in flight, {@code walk} otherwise, chosen when the step starts. */
    Steps.Step orWalk(Steps.Step walk) {
        return new Steps.Step() {
            private Steps.Step chosen;

            @Override
            public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
                if (chosen == null) chosen = flying(p) ? FlyTo.this : walk;
                return chosen.tick(bot, p, out);
            }

            @Override
            public void cancel(Bot bot, ServerPlayer p) {
                if (chosen != null) chosen.cancel(bot, p);
            }
        };
    }

    private static boolean flying(ServerPlayer p) {
        return p.getAbilities().flying && !p.isPassenger();
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (level == null) {
            level = p.level();
            if (Double.isNaN(y)) y = p.getY();
        }
        Vec3 v = p.getDeltaMovement();
        double left = p.position().distanceTo(new Vec3(x, y, z));
        if (p.isDeadOrDying()) return end(bot, p, out, left, "the bot died");
        if (p.level() != level) return end(bot, p, out, left, "the bot is in another dimension");
        if (!flying(p)) return end(bot, p, out, left, "the bot no longer flies");
        boolean rest = v.horizontalDistance() < STILL && Math.abs(v.y) < STILL;
        if (gaveUp == null && ticks >= maxTicks) gaveUp = "did not arrive within " + maxTicks + " ticks";
        ticks++;
        if (gaveUp != null) {
            cancel(bot, p);
            return (rest || ++coasted > COAST) && end(bot, p, out, left, left <= within ? null : gaveUp);
        }
        // What is left of the way once the glide is over: speeds v, v*k, v*k*k... add up to v / (1 - k).
        double dx = x - p.getX() - v.x / (1 - KEPT_FLAT), dz = z - p.getZ() - v.z / (1 - KEPT_FLAT);
        double dy = y - p.getY() - v.y / (1 - KEPT_UP);
        double flat = Math.sqrt(dx * dx + dz * dz);
        // How far one tick of a key carries it, glide included (0.98: vanilla's damping of a key's impulse).
        double tap = p.getAbilities().getFlyingSpeed() * 0.98 / (1 - KEPT_FLAT), tapUp = p.getAbilities().getFlyingSpeed() * 3 / (1 - KEPT_UP);
        Set<Controls.Key> want = EnumSet.noneOf(Controls.Key.class);
        if (flat > tap / 2) {
            Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
            want.add(Controls.Key.FORWARD);
            // Sprinting doubles the speed: near the end it would carry the bot past.
            if (sprint && flat > tap * 10) want.add(Controls.Key.SPRINT);
        }
        if (dy > tapUp / 2) want.add(Controls.Key.JUMP);
        else if (dy < -tapUp / 2) want.add(Controls.Key.SNEAK);
        if (rest && want.isEmpty()) {
            return end(bot, p, out, left, left <= within ? null : "this is as near as flight stops: name a larger within");
        }
        // Chunks ahead not ready: the bot waits for them (Controls.move), which is not being stuck.
        if (left < best - 0.1) {
            best = left;
            sinceBetter = 0;
        } else if (Controls.ready(p) && ++sinceBetter >= STUCK) gaveUp = "stuck";
        for (Controls.Key key : KEYS) {
            if (want.contains(key)) bot.controls.press(p, key, new JsonObject());
            else bot.controls.release(p, key);
        }
        return false;
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, double left, String reason) {
        cancel(bot, p);
        out.addProperty("do", "walk_to");
        out.addProperty("reached", reason == null);
        if (reason != null) out.addProperty("reason", reason);
        out.addProperty("distance_left", Math.round(left * 100) / 100.0);
        out.add("pos", Observe.vec(p.position()));
        out.addProperty("ticks", ticks);
        return true;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        for (Controls.Key key : KEYS) bot.controls.release(p, key);
    }
}
