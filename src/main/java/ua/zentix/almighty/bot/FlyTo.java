package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.world.Observe;

import java.util.EnumSet;
import java.util.Set;

/**
 * {@code walk_to} in creative flight (#689): straight to a point, or to someone and along with them (#770), height
 * included, ending at rest there. A key goes up as soon as the glide left in the bot covers the rest of the way, and the
 * result is read once the glide is over.
 * Across and up or down are separate keys with their own speeds: the height follows the straight line at the bot's
 * place, and the bot goes across no faster than its climb can follow, so it stays within about a block of the line.
 * One press moves a bot 0.54 blocks across and 0.375 up or down, so it comes to rest up to half of that off.
 * Someone on the move is caught up with by taking their speed into the glide: at rest towards them, not the ground.
 * No way round obstacles: less than 0.1 blocks closer in 60 ticks (after someone: not half a block moved) means stuck.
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

    /** To someone: this much nearer than {@code within}, for the half presses it comes to rest off. */
    private static final double INSIDE = 0.4;
    /** How much of what they moved in the last tick goes into {@link #pace}: a client's packets do not come evenly. */
    private static final double FRESH = 0.3;
    /** Further than this in one tick is a teleport, blocks. */
    private static final double LEAP = 4;

    /** The point; to someone, the place beside them, on the bot's side. */
    private double x, z;
    private final double within;
    /** NaN: the height it has when the step starts. */
    private double y;
    private final boolean sprint;
    private final int maxTicks;
    private int ticks, sinceBetter, coasted, coastedReady;
    /** The way as it was at the start: across, and up (negative: down); the line the bot keeps to. */
    private double across, up;
    private Vec3 last;
    /** Null: the goal is a point. */
    private final Steps.Target whom;
    /** Stay with them until {@code maxTicks}. */
    private final boolean follow;
    /** Where they are, what they move in a tick, and where they were when the line was drawn and the bot when it last got on. */
    private Vec3 them, pace = Vec3.ZERO, drawn, from;
    private double best = Double.MAX_VALUE;
    private Level level;
    /** Why it gave up, empty once it is with them; the keys are up and it waits for the glide to end. */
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
        this.whom = null;
        this.follow = false;
    }

    /** To a player or an entity, wherever they go meanwhile. */
    FlyTo(Steps.Target whom, boolean follow, boolean sprint, double within, int maxTicks) {
        this.whom = whom;
        this.follow = follow;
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
        Entity target = null;
        if (whom != null && gaveUp == null) {
            try {
                target = whom.find(p);
                if (target == p) throw new Steps.Failed("that is the bot itself");
                beside(p, target);
            } catch (Steps.Failed gone) {
                // The place they are in may not be loaded yet.
                if (bot.loading() && ++ticks <= maxTicks) return false;
                if (them == null) return end(bot, p, out, 0, gone.getMessage());
                gaveUp = gone.getMessage();
            }
        }
        Vec3 v = p.getDeltaMovement();
        // At the start, and after something else moved the bot (a teleport, a glide while its scope was paused): the line from here.
        boolean anew = last == null || last.distanceTo(p.position()) > 4 + 2 * v.length();
        if (anew) {
            best = Double.MAX_VALUE;
            sinceBetter = 0;
        }
        // Also once they went on; that gets the bot no further, so it may still be stuck.
        if (anew || them != null && them.distanceTo(drawn) > 1) {
            drawn = them;
            across = Math.hypot(x - p.getX(), z - p.getZ());
            up = y - p.getY();
        }
        last = p.position();
        double left = p.position().distanceTo(them != null ? them : new Vec3(x, y, z));
        if (p.isDeadOrDying()) return end(bot, p, out, left, "the bot died");
        if (p.level() != level) return end(bot, p, out, left, "the bot is in another dimension");
        if (!flying(p)) return end(bot, p, out, left, "the bot no longer flies");
        boolean rest = v.horizontalDistance() < STILL && Math.abs(v.y) < STILL;
        if (gaveUp == null && ticks >= maxTicks) gaveUp = follow && left <= within + Walk.SLACK ? "" : "did not arrive within " + maxTicks + " ticks";
        if (gaveUp == null && whom != null && !follow && left <= within) gaveUp = "";
        ticks++;
        if (gaveUp != null) {
            cancel(bot, p);
            // A bot waiting for chunks keeps its speed: it is not at rest yet.
            if (Controls.ready(p)) coastedReady++;
            return (rest || coastedReady > COAST || ++coasted > COAST_MOST) && end(bot, p, out, left, gaveUp.isEmpty() || whom == null && left <= within ? null : gaveUp);
        }
        // What is left of the way once the glide is over: speeds v, v*k, v*k*k... add up to v / (1 - k). Their pace is no glide.
        double dx = x - p.getX() - (v.x - pace.x) / (1 - KEPT_FLAT), dz = z - p.getZ() - (v.z - pace.z) / (1 - KEPT_FLAT);
        double flat = Math.sqrt(dx * dx + dz * dz), restY = p.getY() + v.y / (1 - KEPT_UP);
        // What one tick of a key adds to the speed (0.98: vanilla's damping of a key's impulse) and how far that carries it, glide included.
        double push = p.getAbilities().getFlyingSpeed() * 0.98, tap = push / (1 - KEPT_FLAT), tapUp = p.getAbilities().getFlyingSpeed() * 3 / (1 - KEPT_UP);
        boolean there = flat <= tap / 2;
        if (whom == null && rest && there && Math.abs(y - restY) <= tapUp / 2) {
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
            // Sprinting doubles the push: near the end it would carry the bot past. After someone about as fast as flight
            // without it (tap is that speed too), the bot would only fall behind: there it sprints from six presses off. Not nearer: a late
            // packet of theirs counts elevenfold in what seems left of the way.
            if (sprint && (flat > tap * 10 || flat > tap * 6 && pace.horizontalDistance() > 0.9 * tap) && speed + 2 * push <= most) want.add(Controls.Key.SPRINT);
        }
        if (target != null && !want.contains(Controls.Key.FORWARD)) Steps.lookAt(p, target.getEyePosition());
        double part = slope ? Math.clamp((Math.hypot(x - p.getX(), z - p.getZ()) - LEAD) / across, 0, 1) : 0;
        double dy = y - up * part - restY;
        if (dy > tapUp / 2) want.add(Controls.Key.JUMP);
        else if (dy < -tapUp / 2) want.add(Controls.Key.SNEAK);
        // Chunks ahead not ready: the bot waits for them (Controls.move), which is not being stuck.
        // After someone it is the bot that has to get on, however far off they are by then.
        boolean better = whom == null ? left < best - 0.1 : left <= within + Walk.SLACK || from == null || from.distanceTo(p.position()) > 0.5;
        if (better) {
            best = left;
            from = p.position();
            sinceBetter = 0;
        } else if (Controls.ready(p) && ++sinceBetter >= STUCK) gaveUp = "stuck";
        for (Controls.Key key : KEYS) {
            if (want.contains(key)) bot.controls.press(p, key, new JsonObject());
            else bot.controls.release(p, key);
        }
        return false;
    }

    /** Names the place beside them anew: at their height, on the side the bot comes from, so that it does not fly into them. */
    private void beside(ServerPlayer p, Entity target) {
        Vec3 at = target.position(), moved = them == null ? Vec3.ZERO : at.subtract(them);
        pace = moved.length() > LEAP ? Vec3.ZERO : pace.lerp(new Vec3(moved.x, 0, moved.z), FRESH);
        them = at;
        double ax = p.getX() - at.x, az = p.getZ() - at.z, off = Math.hypot(ax, az);
        double yaw = Math.toRadians(p.getYRot());
        x = at.x + (within - INSIDE) * (off > 0.01 ? ax / off : Math.sin(yaw));
        y = at.y;
        z = at.z + (within - INSIDE) * (off > 0.01 ? az / off : -Math.cos(yaw));
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, double left, String reason) {
        cancel(bot, p);
        out.addProperty("do", "walk_to");
        out.addProperty("reached", reason == null);
        if (reason != null) out.addProperty("reason", reason);
        // Nobody found from the start: no distance to speak of.
        if (whom == null || them != null) out.addProperty("distance_left", Math.round(left * 100) / 100.0);
        out.add("pos", Observe.vec(p.position()));
        out.addProperty("ticks", ticks);
        return true;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        for (Controls.Key key : KEYS) bot.controls.release(p, key);
    }
}
