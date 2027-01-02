package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.engine.pathing.calc.AirSearch;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Body;
import ua.zentix.almighty.engine.utils.Room;
import ua.zentix.almighty.engine.utils.Sight;
import ua.zentix.almighty.platform.Mc;

import java.util.List;
import java.util.Set;

/**
 * Where a flying bot goes next ({@link FlyTo} flies it there): straight on while the way is free, which costs no search; else from corner
 * to corner of a way {@link AirSearch} found off the tick. What lies right ahead is looked at in the live world each tick, so a block set
 * since the search is seen before the bot is at it. Unloaded ground is never loaded: a way ends at its edge, and is looked for again there.
 */
final class Airway {
    enum Go { STRAIGHT, CORNER, WAIT, FAILED }

    /** Blocks of a straight way looked at in one go, and ticks between two such looks. */
    private static final double FAR = 64, FAR_LEAST = 16;
    private static final int LOOK = 10;
    /** Up to this far off, a copy of 25 columns is tried first. */
    private static final double CLOSE = 24;
    /** Ticks a column copied for another bot may be old: what stands right ahead is asked of the world. */
    private static final int AGE = 20;
    /** Times it may be held up on one step before it gives up; from the second on it flies from cell to cell round there. */
    private static final int LOST = 8;
    /** Ways to the edge of the known in a row without coming this much nearer, blocks. */
    private static final int EDGES = 8;
    private static final double NEARER = 4;
    /** Ticks between two searches for somebody who goes on, and two looks at ground that does not load. */
    private static final int AGAIN = 20;
    /** Looks at ground that does not load before it gives up: half a minute, for a busy server makes chunks slowly. */
    private static final int WAITS = 30;
    /** Held up this many blocks further on, somebody who follows starts counting anew. */
    private static final double ELSEWHERE = 8;
    /** At rest this near to a corner it is there, blocks. */
    private static final double THERE = 0.08;
    /** Or this near and slow, where the next leg is free from there with a little to spare to each side. */
    private static final double NEAR = 0.4, SPARE = 0.03;
    /** Ticks between two clicks on a door. */
    private static final int CLICK = 10;
    /** Clicks on one door that did not open it, or could not be made: somebody stands before it. */
    private static final int CLICKS = 5;
    /** A shut door this near is opened, blocks. */
    private static final double DOOR = 2.5;

    private final Lookout<AirSearch.Way> lookout = new Lookout<>();
    private List<AirSearch.Corner> corners;
    private int next, ticks, since, lost, edges, waits, click, clicks, pause;
    private boolean small, whole, wide, last, straight = true, lifts, tight;
    private double nearest = Double.MAX_VALUE;
    private Vec3 aimed, lostAt;
    /** The straight way was shut: until the bot is this near to the goal it is past nothing yet, however free it is so far as one sees. */
    private double past = Double.MAX_VALUE;
    /** What hurts and it is in already, or is sent into. */
    private final LongSet spared = new LongOpenHashSet();
    private BlockPos door;
    private Vec3 end;
    private String why;

    /** The corner to fly to now. */
    AirSearch.Corner corner() {
        return corners.get(next);
    }

    /** Where to rest in place of the point: beside a portal, not in it; null: at the point. */
    Vec3 end() {
        return end;
    }

    String why() {
        return why;
    }

    /**
     * One tick.
     *
     * @param v its speed as the tick begins
     * @param aim where it comes to rest when it can go straight
     * @param goal the point asked for, or somebody
     * @param within how near to {@code goal} is there
     */
    Go next(Bot bot, ServerPlayer p, Flight flight, Vec3 v, Vec3 aim, Vec3 goal, double within) {
        // It hangs in the air meanwhile, as a client does.
        if (!Controls.ready(p)) return corners != null ? Go.CORNER : last || lookout.idle() ? Go.STRAIGHT : Go.WAIT;
        ticks++;
        lifts = tight = false;
        ServerLevel level = Mc.level(p);
        Vec3 here = p.position();
        Room room = room(p, new BlockStateInterface(level, null));
        if (ticks == 1) into(room, here, goal);
        room.spare(room.hurting(here, true)).spare(spared).beside(here);
        // Right beside a portal it stops a little off the point.
        end = room.brushes(aim) ? room.aside(aim, goal, within) : null;
        if (end != null) aim = end;
        double far = Math.max(FAR_LEAST, FAR / Math.max(1, room.bulk() / 5)), left = here.distanceTo(goal);
        if (aimed != null && aimed.distanceTo(goal) > 1 && (last || !lookout.searching())) {
            // They went on: what was found or did not work was for where they were.
            last = false;
            past = Double.MAX_VALUE;
            if (lostAt == null || lostAt.distanceTo(here) > ELSEWHERE) lost = 0;
            if (lost == 0) straight = true;
            if (ticks - since >= AGAIN && corners != null && !lookout.copying()) begin(goal);
        }
        double ahead = Math.min(far, 1.5 + v.lengthSqr() / (2 * flight.push()));
        if (corners == null && lookout.idle()) {
            if (last) return door(bot, p, room, here, aim, v);
            if (pause > 0 && --pause > 0) return Go.WAIT;
            if (straight && opens(left, far)) {
                if (free(room, here, aim, goal, within, (ticks - 1) % LOOK == 0 ? far : ahead, 0, 0)) return door(bot, p, room, here, aim, v);
                double shut = 1;
                while (shut < far && free(room, here, aim, goal, within, shut, 0, 0)) shut *= 2;
                past = left - shut;
            }
            begin(goal);
        }
        if (!lookout.idle() || since == ticks) {
            Go found = look(p, level, flight, here, goal, within);
            if (found != null) return found;
        }
        if (corners == null) return Go.WAIT;
        // Off a way that works only with room to spare: free by a hair it would soon be back to searching.
        if (straight && ticks % LOOK == 0 && opens(left, far) && free(room, here, aim, goal, within, far, AirSearch.ASIDE, AirSearch.SLANT)) {
            corners = null;
            lookout.forget();
            return Go.STRAIGHT;
        }
        room.sameElsewhere();
        while (next < corners.size() && reached(room, here, v, flight, corners.get(next), next + 1 < corners.size() ? corners.get(next + 1).at() : null)) next++;
        if (next == corners.size()) {
            corners = null;
            // To the point itself from here, whatever it lies in; or on from the edge of what was known.
            last = whole;
            return last ? Go.STRAIGHT : Go.WAIT;
        }
        Vec3 to = corners.get(next).at();
        if (!room.line(here, toward(here, to, ahead), 0, 0) && !squeezes(room, here, to)) {
            heldUp(here);
            return why == null ? Go.WAIT : Go.FAILED;
        }
        Go door = door(bot, p, room, here, to, v);
        return door == Go.STRAIGHT ? Go.CORNER : door;
    }

    /** Whether to look for a straight way at all: it can be seen to its end, or what shut it lies behind. */
    private boolean opens(double left, double far) {
        return left <= far || left < past;
    }

    private void into(Room room, Vec3 here, Vec3 goal) {
        spared.clear();
        spared.addAll(room.hurting(here, true));
        spared.addAll(room.hurting(goal, false));
    }

    /** The bot gets no further on the way it is on: another one is looked for, and none it has tried. */
    void heldUp(Vec3 here) {
        lostAt = here;
        straight = last = false;
        corners = null;
        lookout.forget();
        if (++lost >= LOST) why = "stuck";
    }

    /** A way found already ({@link #towards}), whose last corner is where the bot is sent. */
    void follow(AirSearch.Way way) {
        corners = way.corners();
        whole = true;
        next = 0;
        aimed = corners.getLast().at();
    }

    /** The search for the nearest place from which something can be clicked. */
    static AirSearch towards(ServerPlayer p, BlockStateInterface.Copy copy, Vec3 point, Sight sight) {
        ServerLevel level = Mc.level(p);
        BlockStateInterface blocks = new BlockStateInterface(level, copy);
        Room room = room(p, blocks);
        return new AirSearch(room.spare(room.hurting(p.position(), true)).beside(p.position()), p.position(), point, sight.within(), at -> sight.from(blocks, at), wings(Flight.of(p)), null, Mc.minBuildHeight(level), Mc.maxBuildHeight(level));
    }

    private static AirSearch.Wings wings(Flight flight) {
        return new AirSearch.Wings(1 / flight.tap(), 1 / flight.tapUp(), flight.pushUp(), flight.tapUp());
    }

    void forget() {
        lookout.forget();
    }

    private void begin(Vec3 goal) {
        aimed = goal;
        since = ticks;
    }

    private static Room room(ServerPlayer p, BlockStateInterface blocks) {
        var size = p.getDimensions(Pose.STANDING);
        return new Room(blocks, new Body(size.width(), size.height(), 0, 0, 0, 0), Set.of(), null, List.of());
    }

    /** The copy, the search, what it found; null when there is a way to fly meanwhile. */
    private Go look(ServerPlayer p, ServerLevel level, Flight flight, Vec3 here, Vec3 goal, double within) {
        if (!lookout.searching()) {
            if (!lookout.copying()) small = !wide && here.distanceTo(goal) <= CLOSE;
            BlockStateInterface.Copy copy = lookout.copy(level, p.getBlockX() >> 4, p.getBlockZ() >> 4, small ? 2 : BlockStateInterface.RADIUS, lost > 0 ? 0 : AGE);
            if (copy != null) {
                aimed = goal;
                Room there = room(p, new BlockStateInterface(level, copy));
                into(there, here, goal);
                AirSearch search = new AirSearch(there.spare(spared).beside(here), here, goal, within, wings(flight), lost > 1 ? lostAt : null, Mc.minBuildHeight(level), Mc.maxBuildHeight(level));
                lookout.search(search::find, search::cancel);
            }
            return null;
        }
        if (!lookout.done()) return null;
        AirSearch.Way way = lookout.take();
        if (way == null) return failed("the search for a way failed");
        if (small && !way.whole() && !way.none()) {
            // Perhaps the way is longer than the small copy.
            wide = true;
            begin(goal);
            return null;
        }
        if (way.corners() == null || !way.whole() && way.corners().isEmpty()) {
            if (way.none()) return failed("no way found" + body(p) + (way.gated() ? " that keeps out of the portal" : ""));
            if (way.corners() == null) return failed("no way found in " + way.cells() + " places looked at" + body(p));
            // At the edge of what is loaded: it waits for the rest.
            if (++waits >= WAITS) return failed("no way found: the ground further on does not load");
            pause = AGAIN;
            return Go.WAIT;
        }
        if (!way.whole()) {
            double left = here.distanceTo(goal);
            if (left < nearest - NEARER) {
                nearest = left;
                edges = 0;
            } else if (++edges >= EDGES) return failed("no way found" + body(p));
        }
        waits = 0;
        corners = way.corners();
        whole = way.whole();
        next = 0;
        return null;
    }

    private Go failed(String reason) {
        why = reason;
        return Go.FAILED;
    }

    static String body(ServerPlayer p) {
        var size = p.getDimensions(Pose.STANDING);
        return Math.abs(size.width() - 0.6) < 0.01 && Math.abs(size.height() - 1.8) < 0.01 ? "" : " for " + new Body(size.width(), size.height(), 0.6, 1.252, 3, 0);
    }

    /** Whether the straight way is free, as far as it is looked at; where the point lies in a block, up to where the body fits. */
    private static boolean free(Room room, Vec3 here, Vec3 aim, Vec3 goal, double within, double far, double aside, double level) {
        Vec3 end = aim;
        if (!room.between(aim, aim, 0, 0, 0)) {
            Vec3 place = room.air(Mth.floor(aim.x), Mth.floor(aim.y), Mth.floor(aim.z));
            double way = here.distanceTo(aim);
            end = place != null && place.distanceTo(goal) <= within ? place : way <= within ? here : here.lerp(aim, 1 - within / way);
        }
        return room.line(here, toward(here, end, far), aside, level, end.y);
    }

    private static Vec3 toward(Vec3 from, Vec3 to, double far) {
        double way = from.distanceTo(to);
        return way <= far ? to : from.lerp(to, far / way);
    }

    private boolean reached(Room room, Vec3 here, Vec3 v, Flight flight, AirSearch.Corner corner, Vec3 then) {
        double dx = corner.at().x - here.x, dy = corner.at().y - here.y, dz = corner.at().z - here.z, off = Math.hypot(dx, dz);
        boolean level = Math.abs(dy) <= flight.tapUp() / 2 + 0.02;
        if (corner.run() > 0) {
            // Cut short only where that does not lead into the edge the way goes round.
            return off <= Math.max(Math.min(0.5, corner.run()), v.horizontalDistance()) && Math.abs(dy) <= Math.max(0.5, Math.abs(v.y))
                    && (then == null || off <= THERE && level || room.line(here, then, 0, 0));
        }
        if (!level) return false;
        double glide = flight.glide(v.horizontalDistance());
        if (off > NEAR || glide > NEAR) return false;
        if (then == null) return off <= THERE && glide <= THERE;
        // Where the next leg begins it need not be to the hair, once that leg is free from where it is: others may hold it off the very spot.
        if (room.line(here, then, off <= THERE && glide <= THERE ? 0 : SPARE, 0)) return true;
        if (off > THERE || glide > THERE) return false;
        // Right below an edge or above one: a press lets it out, unless it slips in on the way.
        if (squeezes(room, here, then)) return true;
        // Or beside one: a wide body has to meet a narrow opening to the hair.
        tight = room.line(new Vec3(corner.at().x, here.y, corner.at().z), then, 0, 0);
        lifts = !tight;
        return false;
    }

    /** It is at a corner and has to be a press higher or lower for the next leg. */
    boolean lifts() {
        return lifts;
    }

    /** It is at a corner and has to be on the very point. */
    boolean tight() {
        return tight;
    }

    /** Level on into a gap it is not at the height of yet: it presses against what is above or below until it slips in. */
    private static boolean squeezes(Room room, Vec3 here, Vec3 to) {
        return Math.abs(here.y - to.y) < 1 && room.line(new Vec3(here.x, to.y, here.z), to, 0, 0);
    }

    /** Opens a door or a gate right ahead, as a hand does; it stops for that. */
    private Go door(Bot bot, ServerPlayer p, Room room, Vec3 here, Vec3 to, Vec3 v) {
        if (click > 0) click--;
        BlockPos shut = room.shut(here, toward(here, to, DOOR));
        if (shut == null) return Go.STRAIGHT;
        if (!shut.equals(door)) clicks = 0;
        door = shut;
        if (click > 0 || v.horizontalDistance() > 0.1) return Go.WAIT;
        click = CLICK;
        JsonObject aim = new JsonObject();
        String refused = Walk.open(bot, p, shut, aim);
        if (refused == null && ++clicks < CLICKS) return Go.WAIT;
        if (refused != null) return failed(refused);
        String at = "the door at " + shut.getX() + " " + shut.getY() + " " + shut.getZ();
        return failed(aim.has("ignored") ? at + " cannot be clicked: " + aim.get("ignored").getAsString() : at + " does not stay open");
    }
}
