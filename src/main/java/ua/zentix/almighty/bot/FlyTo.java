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
 * Across and up or down are separate keys with their own speeds: the height follows the straight line at the bot's
 * place, and the bot goes across no faster than its climb can follow, so it stays within about a block of the line.
 * One press moves a bot 0.54 blocks across and 0.375 up or down, so it comes to rest up to half of that off.
 * No way round obstacles: less than 0.1 blocks closer in 60 ticks means stuck.
 */
final class FlyTo implements Steps.Walking {
    /**
     * Vanilla's flight ({@code LivingEntity.travel}, {@code Player.travel}): the speed kept each tick, across and up or down.
     * 26.4 scales the first by the attribute {@code air_drag_modifier}, which nothing in vanilla gives a player.
     */
    private static final double KEPT_FLAT = 0.91, KEPT_UP = 0.6;
    /** Slower than this on an axis is zero to vanilla ({@code LivingEntity.aiStep}): the bot moves no more. */
    private static final double STILL = 0.003;
    private static final int STUCK = 60, COAST = 100, COAST_MOST = 600;
    /** How far ahead on the line (blocks across) the height is taken, so that on a steep way it leads and the bot follows. */
    private static final double LEAD = 0.5;
    private static final Set<Controls.Key> KEYS = EnumSet.of(Controls.Key.FORWARD, Controls.Key.BACK, Controls.Key.LEFT, Controls.Key.RIGHT,
            Controls.Key.JUMP, Controls.Key.SNEAK, Controls.Key.SPRINT);

    private final double x, z, within;
    /** NaN: the height it has when the step starts. */
    private double y;
    private final boolean sprint;
    private final int maxTicks;
    private int ticks, sinceBetter, coasted, coastedReady;
    /** The way as it was at the start: across, and up (negative: down); the line the bot keeps to. */
    private double across, up;
    private Vec3 last;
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
        return new Steps.Walking() {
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
        // At the start, and after something else moved the bot (a teleport, a glide while its scope was paused): the line from here.
        if (last == null || last.distanceTo(p.position()) > 4 + 2 * v.length()) {
            across = Math.hypot(x - p.getX(), z - p.getZ());
            up = y - p.getY();
            best = Double.MAX_VALUE;
            sinceBetter = 0;
        }
        last = p.position();
        double left = p.position().distanceTo(new Vec3(x, y, z));
        if (p.isDeadOrDying()) return end(bot, p, out, left, "the bot died");
        if (p.level() != level) return end(bot, p, out, left, "the bot is in another dimension");
        if (!flying(p)) return end(bot, p, out, left, "the bot no longer flies");
        boolean rest = v.horizontalDistance() < STILL && Math.abs(v.y) < STILL;
        if (gaveUp == null && ticks >= maxTicks) gaveUp = "did not arrive within " + maxTicks + " ticks";
        ticks++;
        if (gaveUp != null) {
            cancel(bot, p);
            // A bot waiting for chunks keeps its speed: it is not at rest yet.
            if (Controls.ready(p)) coastedReady++;
            return (rest || coastedReady > COAST || ++coasted > COAST_MOST) && end(bot, p, out, left, left <= within ? null : gaveUp);
        }
        // What is left of the way once the glide is over: speeds v, v*k, v*k*k... add up to v / (1 - k).
        double dx = x - p.getX() - v.x / (1 - KEPT_FLAT), dz = z - p.getZ() - v.z / (1 - KEPT_FLAT);
        double flat = Math.sqrt(dx * dx + dz * dz), restY = p.getY() + v.y / (1 - KEPT_UP);
        // What one tick of a key adds to the speed (0.98: vanilla's damping of a key's impulse) and how far that carries it, glide included.
        double push = p.getAbilities().getFlyingSpeed() * 0.98, tap = push / (1 - KEPT_FLAT), tapUp = p.getAbilities().getFlyingSpeed() * 3 / (1 - KEPT_UP);
        boolean there = flat <= tap / 2;
        if (rest && there && Math.abs(y - restY) <= tapUp / 2) {
            return end(bot, p, out, left, left <= within ? null : "this is as near as flight stops: name a larger within");
        }
        Set<Controls.Key> want = EnumSet.noneOf(Controls.Key.class);
        boolean slope = across > tap && Math.abs(up) > tapUp / 2;
        if (!there) {
            Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
            // The speed across at which the height, at nine tenths of its own full speed (tapUp a tick), still follows the line.
            double most = slope ? 0.9 * tapUp * across / Math.abs(up) : Double.MAX_VALUE;
            double speed = (v.x * dx + v.z * dz) / flat;
            // On a way too steep for that: one press whenever the height has got as far as the bot will be across.
            boolean behind = !slope || flat >= across * Math.abs(y - p.getY()) / Math.abs(up);
            if (speed + push <= most || behind) want.add(Controls.Key.FORWARD);
            // Sprinting doubles the push: near the end it would carry the bot past.
            if (sprint && flat > tap * 10 && speed + 2 * push <= most) want.add(Controls.Key.SPRINT);
        }
        double part = slope ? Math.clamp((Math.hypot(x - p.getX(), z - p.getZ()) - LEAD) / across, 0, 1) : 0;
        double dy = y - up * part - restY;
        if (dy > tapUp / 2) want.add(Controls.Key.JUMP);
        else if (dy < -tapUp / 2) want.add(Controls.Key.SNEAK);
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
