package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.pathing.calc.AirSearch;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * {@code walk_to} in creative flight (#689): to a point, or to someone and along with them (#770), height
 * included, straight or from corner to corner ({@link Airway} says which). It arrives as a player does who steers well: at the speed the opposite key can still take off in time
 * ({@link Flight}), and it is over once the bot is within {@code within} and stays there with every key up.
 * Across and up or down are separate keys with their own speeds: the height follows the straight line at the bot's
 * place, and the bot goes across no faster than its climb can follow, so it stays within about a block of the line.
 * Across, two presses in directions of their own end at any point; up and down there are only whole ones, 0.375 blocks each
 * for an ordinary body, so the height it comes to is up to half of that off.
 * Someone on the move is caught up with by taking their speed into the glide: at rest towards them, not the ground.
 * Held up by something it touches for some ticks, or less than 0.1 blocks closer in 60 (after someone: not half a block moved), it looks
 * for another way.
 */
final class FlyTo implements Steps.Walking {
    /** Slower than this on an axis is zero to vanilla ({@code LivingEntity.aiStep}): the bot moves no more. */
    private static final double STILL = 0.003;
    private static final int STUCK = 60, COAST = 100, COAST_MOST = 600;
    /** Following: searches without a way before it gives up, and ticks between two. */
    private static final int RETRIES = 5, RETRY = 40;
    /** Ticks without getting nearer, pressed against something; into a gap it slips only as it passes its height. */
    private static final int HELD = 10, SQUEEZE = 40;
    /** How near its glide has to end to a corner it must not run past, blocks: narrow places begin there. */
    private static final double TRUE = 0.05;
    /** The same before an opening as wide as the body. */
    private static final double EXACT = 0.004;
    /** How far ahead on the line (blocks across) the height is taken, so that on a steep way it leads and the bot follows. */
    private static final double LEAD = 0.5;
    /** How near to the point the glide has to end for the keys to rest, blocks across: under {@link #LEAD}, or the height would wait for the rest of the way. */
    private static final double FINE = LEAD / 2;
    /** The part of a press that has to be wanted for a key to go on, and to go back: rather a little slow than past the point. */
    private static final double ON = 0.9, OFF = 0.1;
    /** So near is touching, blocks. */
    private static final double TOUCH = 0.01;
    /** Of {@code within}, blocks: up to here the bot goes to the point itself, with more it stops that much sooner. */
    private static final double USUAL = 0.6;
    /** To someone: this much nearer than {@code within}, for what it comes to rest off. */
    private static final double INSIDE = 0.4;
    /** How much of what they moved in the last tick goes into {@link #pace}: a client's packets do not come evenly. */
    private static final double FRESH = 0.3;
    /** Further than this in one tick is a teleport, blocks. */
    private static final double LEAP = 4;

    /** The keys across, each a quarter turn to the right of the one before. */
    private static final List<Controls.Key> ACROSS = List.of(Controls.Key.FORWARD, Controls.Key.RIGHT, Controls.Key.BACK, Controls.Key.LEFT);

    private final WalkTo.Order order;
    /** The point asked for; its height is the one the bot has when the step starts, where none was named. */
    private Vec3 goal;
    /** Where it comes to rest: the point, or short of it where that is near enough; to someone, the place beside them, on the bot's side. */
    private double x, y, z;
    /** How far short of the point that is. */
    private double spare;
    private int ticks, sinceBetter, coasted, coastedReady;
    /** The way as it was at the start: across, and up (negative: down); the line the bot keeps to. */
    private double across, up;
    private Vec3 last;
    /** Where they are, what they move in a tick, and where they were when the line was drawn and the bot when it last got on. */
    private Vec3 them, pace = Vec3.ZERO, drawn, from;
    private double best = Double.MAX_VALUE;
    private Level level;
    /** Why it gave up, empty once it is with them; it brakes and waits until it is at rest. */
    private String gaveUp;
    private Airway airway = new Airway();
    private int retries, pause;
    /** The corner it flies to; null: to the point itself. */
    private AirSearch.Corner corner;

    FlyTo(WalkTo.Order order) {
        this.order = order;
    }

    /** Along a way that was found already. */
    FlyTo(WalkTo.Order order, AirSearch.Way way) {
        this(order);
        airway.follow(way);
    }

    static boolean flying(ServerPlayer p) {
        return p.getAbilities().flying && !p.isPassenger();
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (level == null) {
            level = p.level();
            if (order.point() != null) goal = Double.isNaN(order.point().y) ? new Vec3(order.point().x, p.getY(), order.point().z) : order.point();
        }
        Entity target = null;
        if (order.whom() != null && gaveUp == null) {
            try {
                target = order.whom().find(bot, p);
                if (target == p) throw new Steps.Failed("that is the bot itself");
                beside(p, target);
            } catch (Steps.Failed gone) {
                // The place they are in may not be loaded yet.
                if (bot.loading() && ++ticks <= order.maxTicks()) return false;
                if (them == null) return end(bot, p, out, 0, gone.getMessage());
                gaveUp = gone.getMessage();
            }
        }
        // The speed the coming tick starts with: what vanilla takes for none is none.
        Vec3 was = p.getDeltaMovement(), v = new Vec3(Math.abs(was.x) < STILL ? 0 : was.x, Math.abs(was.y) < STILL ? 0 : was.y, Math.abs(was.z) < STILL ? 0 : was.z);
        // At the start, and after something else moved the bot (a teleport, a glide while its scope was paused): the line from here.
        boolean anew = last == null || last.distanceTo(p.position()) > 4 + 2 * v.length();
        if (anew) {
            best = Double.MAX_VALUE;
            sinceBetter = 0;
            if (goal != null) shortOf(p.position(), Flight.of(p).tapUp());
        }
        double left = p.position().distanceTo(them != null ? them : goal);
        if (p.isDeadOrDying()) return end(bot, p, out, left, "the bot died");
        if (p.level() != level) return end(bot, p, out, left, "the bot is in another dimension");
        if (!flying(p)) return end(bot, p, out, left, "the bot no longer flies");
        Flight flight = Flight.of(p);
        boolean waits = false;
        AirSearch.Corner to = null;
        if (gaveUp == null && left > order.within()) {
            Vec3 there = them != null ? them : goal;
            Airway.Go go = airway.next(bot, p, flight, v, corner != null && goal != null ? goal : new Vec3(x, y, z), there, them == null ? order.within() : order.within() - INSIDE / 2);
            if (go == Airway.Go.CORNER) to = airway.corner();
            waits = go == Airway.Go.WAIT;
            if (go == Airway.Go.FAILED) {
                // They may be in a place without a way for a moment only.
                if (order.follow() && ++retries < RETRIES) {
                    airway = new Airway();
                    pause = RETRY;
                } else gaveUp = airway.why();
            }
            if (pause > 0 && --pause > 0) waits = true;
        }
        if (to != corner || waits) {
            // Another leg: its own line, and nothing said yet about getting nearer.
            anew = true;
            best = Double.MAX_VALUE;
            sinceBetter = 0;
            if (to == null && goal != null) shortOf(p.position(), flight.tapUp());
        }
        if (to == null && airway.end() != null) {
            x = airway.end().x;
            y = airway.end().y;
            z = airway.end().z;
        }
        corner = to;
        if (corner != null) {
            x = corner.at().x;
            y = corner.at().y;
            z = corner.at().z;
        }
        // Also once they went on; that gets the bot no further, so it may still be stuck.
        if (anew || corner == null && them != null && them.distanceTo(drawn) > 1) {
            drawn = them;
            across = Math.hypot(x - p.getX(), z - p.getZ());
            up = y - p.getY();
        }
        last = p.position();
        boolean still = v.equals(Vec3.ZERO);
        // What the glide leaves of the way across and in height, should every key go up now.
        double ex = x - p.getX() - flight.glide(v.x), ez = z - p.getZ() - flight.glide(v.z), ey = y - p.getY() - Flight.glideUp(v.y);
        double high = ey;
        // Where the glide ends; and what a block keeps from it, a floor or a wall's face the point lies in, no key can bring.
        Vec3 rest = new Vec3(x - ex, y - ey, z - ez);
        boolean held = false;
        if (Math.abs(ey) > flight.tapUp() / 2 && touches(p, 0, ey, 0)) {
            held = true;
            rest = new Vec3(rest.x, p.getY(), rest.z);
            ey = 0;
        }
        if (left <= order.within() && Math.abs(ex) > FINE && touches(p, ex, 0, 0)) {
            held = true;
            rest = new Vec3(p.getX(), rest.y, rest.z);
            ex = 0;
        }
        if (left <= order.within() && Math.abs(ez) > FINE && touches(p, 0, 0, ez)) {
            held = true;
            rest = new Vec3(rest.x, rest.y, p.getZ());
            ez = 0;
        }
        boolean arrived = left <= order.within() && stays(v, ex, ey, ez, flight.tapUp(), rest);
        if (gaveUp == null && ticks >= order.maxTicks()) gaveUp = order.follow() && left <= order.within() + Walk.SLACK ? "" : "did not arrive within " + order.maxTicks() + " ticks";
        if (gaveUp == null && order.whom() != null && !order.follow() && left <= order.within()) gaveUp = "";
        ticks++;
        if (gaveUp != null) {
            // A bot waiting for chunks keeps its speed: it is not at rest yet.
            if (Controls.ready(p)) coastedReady++;
            if (still || gaveUp.isEmpty() && !order.follow() && arrived || coastedReady > COAST || ++coasted > COAST_MOST) {
                return end(bot, p, out, left, gaveUp.isEmpty() || order.whom() == null && left <= order.within() ? null : gaveUp);
            }
            brake(bot, p, flight, v);
            return false;
        }
        if (waits) {
            brake(bot, p, flight, v);
            return false;
        }
        double dx = x - p.getX(), dz = z - p.getZ(), way = Math.hypot(dx, dz);
        double run = corner == null ? 0 : corner.run(), near = corner == null ? order.within() : run > 0 ? 0 : USUAL, fine = corner == null ? Math.min(order.within() / 2, FINE) : airway.tight() ? EXACT : TRUE;
        // Someone whose pace is less than one press, or who only fidgets, is steered to like one who stands, along with that pace.
        boolean moving = corner == null && pace.horizontalDistance() > flight.push();
        double gx = corner != null ? ex : ex + flight.glide(pace.x), gz = corner != null ? ez : ez + flight.glide(pace.z);
        boolean there = Math.hypot(gx, gz) <= fine;
        if (corner == null && order.whom() == null && (arrived || still && !held && there && Math.abs(ey) <= flight.tapUp() / 2)) {
            return end(bot, p, out, left, left <= order.within() ? null : "this is as near as flight stops: name a larger within");
        }
        Set<Controls.Key> want = EnumSet.noneOf(Controls.Key.class);
        boolean slope = across > flight.tap() && Math.abs(up) > flight.tapUp() / 2;
        // Looking where it goes; on the last block the look stays, or it would swing round with every correction.
        float facing = way > 1 ? yaw(dx, dz) : p.getYRot();
        if (!moving && way <= Math.max(near, flight.push())) {
            if (!there) press(p, flight.settle(gx * flight.lost(), gz * flight.lost(), dx, dz, fine * flight.lost()), facing, false, want);
        } else if (!moving || Math.hypot(gx, gz) > flight.tap() / 2) {
            // How the speed should change. After someone on the move only what the glide leaves is counted, with their pace taken off: where
            // they are now would count nearly whole, and a late packet of theirs would throw the bot about.
            double fastest = moving ? 0 : Math.min(flight.fastest(way + run), flight.top(order.sprint()));
            Vec3 theirs = corner != null ? Vec3.ZERO : pace;
            double ax = moving ? gx * flight.lost() : fastest * dx / way + theirs.x - v.x, az = moving ? gz * flight.lost() : fastest * dz / way + theirs.z - v.z;
            double most = Math.hypot(ax, az), push = flight.push(), speed = (v.x * dx + v.z * dz) / way;
            if (ax * dx + az * dz <= 0) {
                if (moving || most > push * OFF) press(p, new Vec3(ax, 0, az), facing, false, want);
            } else if (moving || most > push * ON) {
                // The speed across at which the height, at nine tenths of its own full speed (tapUp a tick), still follows the line.
                double follows = slope ? 0.9 * flight.tapUp() * across / Math.abs(up) : Double.MAX_VALUE;
                // On a way too steep for that: one press whenever the height has got as far as the bot will be across.
                boolean behind = !slope || Math.hypot(ex, ez) >= across * Math.abs(y - p.getY()) / Math.abs(up);
                // Sprinting doubles the push. After someone about as fast as flight without it (tap is that speed too), the bot would only
                // fall behind: there it sprints from six presses off, else from ten. Not nearer: a late packet of theirs counts elevenfold in what
                // seems left of the way.
                boolean dash = order.sprint() && speed + 2 * push <= follows
                        && (moving ? most > push * (pace.horizontalDistance() > 0.9 * flight.tap() ? 6 : 10) : most > push * (1 + ON));
                if (speed + push <= follows || behind) press(p, new Vec3(ax, 0, az), facing, dash, want);
            }
        }
        if (target != null && Collections.disjoint(want, ACROSS)) Steps.lookAt(p, target.getEyePosition());
        double part = slope ? Math.clamp((way - LEAD) / across, 0, 1) : 0;
        // By the height really left: with what the floor keeps from it taken for none, a bot on a roof would hop to get back to the line.
        double dy = high - up * part;
        if (Math.abs(dy) > flight.tapUp() / 2 && touches(p, 0, dy, 0)) dy = 0;
        if (dy > flight.tapUp() / 2) want.add(Controls.Key.JUMP);
        else if (dy < -flight.tapUp() / 2) want.add(Controls.Key.SNEAK);
        // Held across at a height between two it can rest at: one press toward the way's, and it slips in as it passes.
        else if (corner != null && v.y == 0 && (airway.lifts() || p.horizontalCollision && Math.abs(dy) > TOUCH)) want.add(dy >= 0 ? Controls.Key.JUMP : Controls.Key.SNEAK);
        // Chunks ahead not ready: the bot waits for them (Controls.move), which is not being stuck.
        // After someone it is the bot that has to get on, however far off they are by then.
        double togo = corner == null ? left : p.position().distanceTo(corner.at());
        boolean better = order.whom() == null || corner != null ? togo < best - 0.1 : left <= order.within() + Walk.SLACK || from == null || from.distanceTo(p.position()) > 0.5;
        if (better) {
            best = togo;
            if (left <= order.within()) retries = 0;
            from = p.position();
            sinceBetter = 0;
        } else if (Controls.ready(p) && left > order.within() && ++sinceBetter >= (!p.horizontalCollision && !held ? STUCK : corner != null && run == 0 ? SQUEEZE : HELD)) {
            String against = WalkTo.against(p);
            airway.heldUp(p.position());
            if (airway.why() != null) gaveUp = airway.why() + against;
        }
        bot.controls.steer(p, want);
        return false;
    }

    /** Towards rest, for a bot that waits in the air. */
    static void brake(Bot bot, ServerPlayer p) {
        brake(bot, p, Flight.of(p), p.getDeltaMovement());
    }

    private static void brake(Bot bot, ServerPlayer p, Flight flight, Vec3 v) {
        Set<Controls.Key> brake = EnumSet.noneOf(Controls.Key.class);
        press(p, flight.stop(v), p.getYRot(), false, brake);
        if (Math.abs(v.y) > flight.pushUp() / 2) brake.add(v.y > 0 ? Controls.Key.SNEAK : Controls.Key.JUMP);
        bot.controls.steer(p, brake);
    }

    /** Whether something is right against the bot on this side. In chunks that are not ready yet nothing is asked. */
    private static boolean touches(ServerPlayer p, double dx, double dy, double dz) {
        return Controls.ready(p) && !p.level().noCollision(p, p.getBoundingBox().move(Math.signum(dx) * TOUCH, Math.signum(dy) * TOUCH, Math.signum(dz) * TOUCH));
    }

    /**
     * Whether the bot stays where it is wanted with every key up: the glide ends well within {@code within}, not past the point asked for,
     * where a wall may be, and as near to its height as whole presses bring it.
     */
    private boolean stays(Vec3 v, double ex, double ey, double ez, double tapUp, Vec3 rest) {
        double off = Math.hypot(ex, ez), past = -(ex * v.x + ez * v.z);
        Vec3 to = them != null ? them : goal;
        return off <= order.within() / 2 && past <= (FINE + spare) * v.horizontalDistance() && Math.abs(ey) <= tapUp / 2 && rest.distanceTo(to) <= order.within();
    }

    /**
     * Holds the one of the four keys that is nearest to this way for a bot facing {@code facing}, and turns it by the rest: braking is
     * the key back, not a turn round. Sprinting is forward only.
     */
    private static void press(ServerPlayer p, Vec3 push, float facing, boolean sprint, Set<Controls.Key> want) {
        if (push == null) return;
        float to = yaw(push.x, push.z);
        int side = sprint ? 0 : Math.floorMod(Math.round(Mth.wrapDegrees(to - facing) / 90), 4);
        Steps.rotate(p, to - 90 * side, p.getXRot());
        want.add(ACROSS.get(side));
        if (sprint) want.add(Controls.Key.SPRINT);
    }

    private static float yaw(double dx, double dz) {
        return (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F;
    }

    /** Names the place on the straight line from here where the bot is near enough; one that is there already stays. */
    private void shortOf(Vec3 from, double tapUp) {
        // Not so short that what it comes to rest off would leave it out of reach: a fast body's height comes in long steps.
        spare = Math.max(0, order.within() - Math.max(USUAL, FINE + tapUp / 2));
        Vec3 way = goal.subtract(from), to = way.length() <= spare ? from : goal.subtract(way.normalize().scale(spare));
        x = to.x;
        y = to.y;
        z = to.z;
    }

    /** Names the place beside them anew: at their height, on the side the bot comes from, so that it does not fly into them. */
    private void beside(ServerPlayer p, Entity target) {
        if (p instanceof BotPlayer bot) bot.company = target;
        Vec3 at = target.position(), moved = them == null ? Vec3.ZERO : at.subtract(them);
        pace = moved.length() > LEAP ? Vec3.ZERO : pace.lerp(new Vec3(moved.x, 0, moved.z), FRESH);
        them = at;
        double ax = p.getX() - at.x, az = p.getZ() - at.z, off = Math.hypot(ax, az);
        double yaw = Math.toRadians(p.getYRot());
        x = at.x + (order.within() - INSIDE) * (off > 0.01 ? ax / off : Math.sin(yaw));
        y = at.y;
        z = at.z + (order.within() - INSIDE) * (off > 0.01 ? az / off : -Math.cos(yaw));
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, double left, String reason) {
        cancel(bot, p);
        return WalkTo.end(p, out, reason, order.whom() != null && them == null ? Double.NaN : left, ticks);
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        airway.forget();
        if (p instanceof BotPlayer one) one.company = null;
        bot.controls.steer(p, Set.of());
    }
}
