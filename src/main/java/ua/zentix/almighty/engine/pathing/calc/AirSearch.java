package ua.zentix.almighty.engine.pathing.calc;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.api.pathing.goals.Goal;
import ua.zentix.almighty.engine.api.utils.BetterBlockPos;
import ua.zentix.almighty.engine.pathing.calc.openset.BinaryHeapOpenSet;
import ua.zentix.almighty.engine.utils.Room;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * The way of a body in flight, on the worker (written for Almighty). Of the core it takes the nodes, the open set and, by {@link Room},
 * the body and the blocks. The core's own loop does not do here: it ends by a clock and with a way to anywhere, and turns each step into a
 * movement of feet on the ground.
 *
 * <p>Two searches take turns, one from the body and one from the goal, a cell each. Where they meet is the way: out of a house and into
 * another, each has only its own to leave. One that has looked at all it can reach without meeting ground it does not know proves that there is none, and the smaller
 * room proves it soon: a closed one round the goal in a few hundred cells, where all the air outside it would take seconds.
 */
public final class AirSearch {
    /**
     * Cells looked at by both searches together before they give up: half a second for an ordinary body. A big one is laid against
     * many more blocks in each, and all bots share the one worker, so it gets as many fewer, down to {@link #FEWEST}: about 1 s, at size 16 up to 2 s.
     */
    public static final int MOST = 60_000;
    private static final int FEWEST = 1_200;
    /** The way left counts for more than the way made, as in vanilla's own path finder: some per cent longer ways for a fraction of the cells. */
    private static final double HASTE = 1.5;
    /** Room to each side a straightened leg has, and above and below: a slanting flight leaves its line by up to half a block, a level one rests half a press off. */
    public static final double ASIDE = 0.25, SLANT = 0.5;
    private static final double LEVEL = 0.2;
    /** Into a shaft the body is steered this near to its middle. */
    private static final double TRUE = 0.05;
    /** How far past a corner the body may run on, tried in turn, blocks. */
    private static final double[] RUNS = {2, 1, 0.5};
    private static final double ROUGH = 6;
    /** The least a corner in the open leaves. */
    private static final double SOME = 0.25;
    /** Ticks a cell costs more in which the body is close to something: a way with room round it is flown without stops. */
    private static final double CLOSE = 1;
    /** The start of the next leg that has to be free for a body still running on, blocks. */
    private static final double TURN = 3;

    /**
     * What flight costs the body and how it is steered.
     *
     * @param across,up ticks for a block to a side, and up or down
     * @param press blocks a key up or down moves it within one tick
     * @param step how far apart the heights are at which it can come to rest
     */
    public record Wings(double across, double up, double press, double step) {}

    /** A point to fly to, and how far past it the body may run on; 0: it has to come to rest there. */
    public record Corner(Vec3 at, double run) {}

    /**
     * What was found.
     *
     * @param corners the way; null for none
     * @param whole it leads to the goal, not only to the edge of what is known
     * @param none there is no way: proven, not given up
     * @param cells looked at
     * @param gated a portal was in the way of some
     */
    public record Way(List<Corner> corners, boolean whole, boolean none, int cells, boolean gated) {}

    private final Room room;
    private final Vec3 from, to;
    private final double within;
    private final Predicate<Vec3> fits;
    private final Wings wings;
    private final Vec3 rough;
    private final int bottom, top;
    /** Cells in which the body is at a point of its own: where it is now, and the goal. */
    private final Long2ObjectOpenHashMap<Vec3> own = new Long2ObjectOpenHashMap<>();
    private final Long2ByteOpenHashMap close = new Long2ByteOpenHashMap();
    private volatile boolean cancelled;

    /**
     * @param room over a copy of the blocks
     * @param within how near to {@code to} is there
     * @param rough where a straightened way did not work: round there it goes from cell to cell, coming to rest in each; null: nowhere
     */
    public AirSearch(Room room, Vec3 from, Vec3 to, double within, Wings wings, Vec3 rough, int minY, int maxY) {
        this(room, from, to, within, null, wings, rough, minY, maxY);
    }

    /** @param fits which of the places near enough will do, asked on the worker; null: all */
    public AirSearch(Room room, Vec3 from, Vec3 to, double within, Predicate<Vec3> fits, Wings wings, Vec3 rough, int minY, int maxY) {
        this.fits = fits;
        this.room = room;
        this.from = from;
        this.to = to;
        this.within = within;
        this.wings = wings;
        this.rough = rough;
        // Nothing is built over the world's height, but a body may fly there.
        bottom = Mth.floor(Math.min(minY, Math.min(from.y, to.y))) - 1;
        top = Mth.ceil(Math.max(maxY, Math.max(from.y, to.y))) + 1;
    }

    public void cancel() {
        cancelled = true;
    }

    /** One of the two: what it has looked at, and what it met that it does not know. */
    private final class Side implements Goal {
        final Vec3 target;
        final BinaryHeapOpenSet open = new BinaryHeapOpenSet();
        final Long2ObjectOpenHashMap<PathNode> nodes = new Long2ObjectOpenHashMap<>();
        boolean unknown;
        /** The nearest to the goal of those beside ground that is not known, and the nearest of all. */
        PathNode edge;
        double nearest = Double.MAX_VALUE;

        Side(Vec3 target) {
            this.target = target;
        }

        @Override
        public boolean isInGoal(int x, int y, int z) {
            return false;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            double dx = Math.abs(x + 0.5 - target.x), dy = Math.abs(y - target.y), dz = Math.abs(z + 0.5 - target.z);
            return HASTE * Math.max(Math.hypot(dx, dz) * wings.across, dy * wings.up);
        }

        void begin(int x, int y, int z) {
            PathNode node = node(x, y, z);
            if (node.isOpen()) return;
            node.cost = 0;
            node.combinedCost = node.estimatedCostToGoal;
            open.insert(node);
        }

        PathNode node(int x, int y, int z) {
            long key = BetterBlockPos.longHash(x, y, z);
            PathNode node = nodes.get(key);
            if (node == null) nodes.put(key, node = new PathNode(x, y, z, this));
            return node;
        }

        /** Whether it has looked at this cell: a way to it is known. */
        boolean closed(PathNode at) {
            PathNode here = nodes.get(BetterBlockPos.longHash(at.x, at.y, at.z));
            return here != null && here.previous != null && !here.isOpen();
        }

        /** Looks at its next cell and hands it back. */
        PathNode step() {
            PathNode at = open.removeLowest();
            Vec3 here = place(at.x, at.y, at.z);
            boolean beside = false;
            // With a block of room all round, every step is free: most of the air is, and is looked at once instead of twenty-six times.
            boolean airy = !own.containsKey(BetterBlockPos.longHash(at.x, at.y, at.z)) && here.x == at.x + 0.5 && here.y == at.y && here.z == at.z + 0.5 && room.between(here, here, 1, 1, 1);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int x = at.x + dx, z = at.z + dz;
                if ((x >> 4 != at.x >> 4 || z >> 4 != at.z >> 4) && !room.known(x, z)) {
                    beside = unknown = true;
                    continue;
                }
                for (int dy = -1; dy <= 1; dy++) {
                    int y = at.y + dy;
                    if (dx == 0 && dy == 0 && dz == 0 || y < bottom || y > top) continue;
                    Vec3 there = airy ? own.getOrDefault(BetterBlockPos.longHash(x, y, z), new Vec3(x + 0.5, y, z + 0.5)) : place(x, y, z);
                    if (there == null || (!airy || mine(there)) && !passes(here, there)) continue;
                    PathNode next = node(x, y, z);
                    // Both keys at once; a hair more for each step, so that of two equal ways the straighter one is taken.
                    double cost = at.cost + Math.max(Math.hypot(there.x - here.x, there.z - here.z) * wings.across, Math.abs(there.y - here.y) * wings.up) + (close(x, y, z, there) ? CLOSE : 0) + 0.01;
                    if (next.cost - cost <= 0.01) continue;
                    next.previous = at;
                    next.cost = cost;
                    next.combinedCost = cost + next.estimatedCostToGoal;
                    if (next.isOpen()) open.update(next);
                    else open.insert(next);
                }
            }
            if (beside && (edge == null || at.estimatedCostToGoal < edge.estimatedCostToGoal)) edge = at;
            nearest = Math.min(nearest, at.estimatedCostToGoal);
            return at;
        }
    }

    private Vec3 place(int x, int y, int z) {
        Vec3 mine = own.get(BetterBlockPos.longHash(x, y, z));
        return mine != null ? mine : room.air(x, y, z);
    }

    private boolean close(int x, int y, int z, Vec3 place) {
        long key = BetterBlockPos.longHash(x, y, z);
        byte known = close.get(key);
        if (known == 0) close.put(key, known = (byte) (room.between(place, place, SLANT, SLANT, SLANT) ? 1 : 2));
        return known == 2;
    }

    /** Whether the body gets from one place to the next as it is steered. */
    private boolean passes(Vec3 a, Vec3 b) {
        return steers(a, b) || !between(a, b).isEmpty();
    }

    private boolean steers(Vec3 a, Vec3 b) {
        if (a.x == b.x && a.z == b.z) return room.between(a, b, TRUE, 0, 0);
        if (!room.between(a, b, 0, 0, 0)) return false;
        // Into a low gap it slips while it passes the height: one tick of a key must not carry it past, unless a floor holds it there.
        return a.y != b.y || room.between(a, b, 0, 0, wings.press) || room.floor(a) && room.floor(b);
    }

    /**
     * From where the body is now, or to the very point asked for, which may be anywhere in their cells: what it passes on the way, the cell's own
     * place and one right above or below it; and an {@link #elbow}. Empty when it needs none or gets nowhere.
     */
    private List<Vec3> between(Vec3 a, Vec3 b) {
        boolean first = mine(a);
        if (!first && !mine(b)) return middle(a) && middle(b) ? List.of() : elbow(a, b);
        Vec3 own = first ? a : b, next = first ? b : a;
        Vec3 place = room.air(Mth.floor(own.x), Mth.floor(own.y + 0.001), Mth.floor(own.z));
        if (place == null || !steers(place, next)) return List.of();
        if (room.between(own, place, 0, 0, 0)) return List.of(place);
        Vec3 level = new Vec3(own.x, place.y, own.z);
        if (!room.between(own, level, 0, 0, 0) || !room.between(level, place, 0, 0, 0)) return List.of();
        return first ? List.of(level, place) : List.of(place, level);
    }

    /** A wide body beside a wall stands off its cell's middle: into an opening it goes along one axis first, then the other. Empty for no such way. */
    private List<Vec3> elbow(Vec3 a, Vec3 b) {
        for (Vec3 by : new Vec3[] {new Vec3(b.x, a.y, a.z), new Vec3(a.x, a.y, b.z), new Vec3(b.x, a.y, b.z), new Vec3(a.x, b.y, a.z), new Vec3(b.x, b.y, a.z), new Vec3(a.x, b.y, b.z)}) {
            if (!by.equals(a) && !by.equals(b) && steers(a, by) && steers(by, b)) return List.of(by);
        }
        return List.of();
    }

    private static boolean middle(Vec3 place) {
        return place.x - Math.floor(place.x) == 0.5 && place.z - Math.floor(place.z) == 0.5;
    }

    private boolean mine(Vec3 place) {
        return place == from || place == to;
    }

    public Way find() {
        room.spread();
        Side out = new Side(to), back = new Side(from);
        int fx = Mth.floor(from.x), fy = Mth.floor(from.y + 0.001), fz = Mth.floor(from.z);
        int tx = Mth.floor(to.x), ty = Mth.floor(to.y + 0.001), tz = Mth.floor(to.z);
        if (fits == null && room.known(tx, tz) && room.between(to, to, 0, 0, 0)) own.put(BetterBlockPos.longHash(tx, ty, tz), to);
        own.put(BetterBlockPos.longHash(fx, fy, fz), from);
        out.begin(fx, fy, fz);
        // All places that are near enough; ones that cannot be read are where the search from the goal knows nothing.
        int reach = Mth.ceil(within) + 1;
        for (int x = tx - reach; x <= tx + reach; x++) for (int z = tz - reach; z <= tz + reach; z++) {
            boolean known = room.known(x, z);
            for (int y = Math.max(bottom, ty - reach); y <= Math.min(top, ty + reach); y++) {
                if (new Vec3(x + 0.5, y, z + 0.5).distanceTo(to) > within + 1) continue;
                if (known ? there(place(x, y, z)) : new Vec3(x + 0.5, y, z + 0.5).distanceTo(to) <= within) {
                    if (known) back.begin(x, y, z);
                    else back.unknown = true;
                }
            }
        }
        int cells = 0, most = (int) Math.max(FEWEST, MOST / Math.max(1, room.bulk() / 5));
        while (cells < most && !cancelled) {
            if (out.open.isEmpty()) return end(out, cells, !out.unknown);
            PathNode at = out.step();
            cells++;
            if (there(place(at.x, at.y, at.z))) return new Way(corners(chain(at, true)), true, false, cells, room.gated());
            if (back.closed(at)) return new Way(corners(joined(out, back, at)), true, false, cells, room.gated());
            // Straight at ground that is not known: it is flown to and looked at from there.
            if (out.edge == at && at.estimatedCostToGoal <= out.nearest) return new Way(corners(chain(at, true)), false, false, cells, room.gated());
            if (back.open.isEmpty()) {
                if (!back.unknown) return new Way(null, false, true, cells, room.gated());
                continue;
            }
            at = back.step();
            cells++;
            if (at.x == fx && at.y == fy && at.z == fz) return new Way(corners(chain(at, false)), true, false, cells, room.gated());
            if (out.closed(at)) return new Way(corners(joined(out, back, at)), true, false, cells, room.gated());
        }
        return end(out, cells, false);
    }

    private Way end(Side out, int cells, boolean none) {
        return new Way(out.edge == null ? null : corners(chain(out.edge, true)), false, none, cells, room.gated());
    }

    private boolean there(Vec3 place) {
        return place != null && place.distanceTo(to) <= within && (fits == null || fits.test(place));
    }

    private List<Vec3> joined(Side out, Side back, PathNode at) {
        List<Vec3> places = places(out.node(at.x, at.y, at.z));
        Collections.reverse(places);
        List<Vec3> rest = places(back.node(at.x, at.y, at.z));
        places.addAll(rest.subList(1, rest.size()));
        return passed(places);
    }

    private List<Vec3> places(PathNode end) {
        List<Vec3> places = new ArrayList<>();
        for (PathNode node = end; node != null; node = node.previous) places.add(place(node.x, node.y, node.z));
        return places;
    }

    private List<Vec3> chain(PathNode end, boolean reversed) {
        List<Vec3> places = places(end);
        if (reversed) Collections.reverse(places);
        return passed(places);
    }

    /** All it passes: what is between two places added, and what stands a little beside the line moved onto it. */
    private List<Vec3> passed(List<Vec3> places) {
        for (int i = places.size() - 1; i > 0; i--) {
            if (!steers(places.get(i - 1), places.get(i))) places.addAll(i, between(places.get(i - 1), places.get(i)));
        }
        // What is a little off a cell's middle (an open door) is entered and left in line with it.
        for (int i = places.size() - 2; i > 0; i--) align(places, i, i + 1, i - 1);
        for (int i = 1; i < places.size() - 1; i++) align(places, i, i - 1, i + 1);
        return places;
    }

    private void align(List<Vec3> places, int i, int with, int other) {
        Vec3 at = places.get(i), to = places.get(with);
        double x = Math.abs(to.x - at.x) < 0.3 ? to.x : at.x, z = Math.abs(to.z - at.z) < 0.3 ? to.z : at.z;
        // Only one that stands in its cell's middle itself gives way.
        if (x == at.x && z == at.z || Math.abs(at.x - Math.floor(at.x) - 0.5) > 1.0E-6 || Math.abs(at.z - Math.floor(at.z) - 0.5) > 1.0E-6) return;
        Vec3 moved = new Vec3(x, at.y, z);
        if (room.between(moved, to, 0, 0, 0) && room.between(moved, places.get(other), 0, 0, 0)) places.set(i, moved);
    }

    /** Joins the steps a straight flight can replace. What is too narrow for that is flown step by step, straight ones as one, and entered from rest. */
    private List<Corner> corners(List<Vec3> way) {
        List<Integer> stops = new ArrayList<>();
        List<Boolean> wide = new ArrayList<>();
        int at = 0, last = way.size() - 1;
        while (at < last) {
            int to = at;
            if (rough == null || rough.distanceTo(way.get(at)) > ROUGH) {
                if (straight(way.get(at), way.get(last))) to = last;
                else while (to < last && straight(way.get(at), way.get(to + 1))) to++;
            }
            boolean joined = to > at;
            if (!joined) {
                to = at + 1;
                Vec3 step = way.get(to).subtract(way.get(at));
                while (to < last && (step.y == 0 || step.x == 0 && step.z == 0) && way.get(to + 1).subtract(way.get(to)).distanceToSqr(step) < 1.0E-6) to++;
            }
            stops.add(to);
            wide.add(joined);
            at = to;
        }
        List<Corner> corners = new ArrayList<>();
        Vec3 before = way.get(0);
        for (int i = 0; i < stops.size(); i++) {
            Vec3 here = way.get(stops.get(i)), next = i + 1 < stops.size() ? way.get(stops.get(i + 1)) : null;
            corners.add(new Corner(here.add(0, lift(wide.get(i) ? here : before, here, next == null || wide.get(i + 1) ? here : next), 0), next != null && wide.get(i) && wide.get(i + 1) ? run(before, here, next) : 0));
            before = here;
        }
        return corners;
    }

    private boolean straight(Vec3 a, Vec3 b) {
        return room.line(a, b, ASIDE, Math.abs(a.y - b.y) > wings.step / 2 ? SLANT : LEVEL);
    }

    /**
     * Resting anywhere within half a step of the point, the body should be over what is below it: that much higher, where there is room, and
     * only where it still gets on from there. Before an opening it slopes down into, a little too high is right against the lintel.
     */
    private double lift(Vec3 before, Vec3 here, Vec3 next) {
        for (double up : new double[] {wings.step / 2, wings.step / 4, 0.1}) {
            if (lifted(here, before, 2 * up) && lifted(here, next, 2 * up) && room.between(here, here, 0, 0, 2 * up)) return up;
        }
        return 0;
    }

    /** Whether the leg between the two is free as well for a body that is this much higher at the first. */
    private boolean lifted(Vec3 here, Vec3 other, double up) {
        return other.y == here.y ? room.between(here, other, 0, 0, up) : room.line(here.add(0, up, 0), other, 0, 0);
    }

    /** How far on past the corner the way is free, and from there beside the next leg. */
    private double run(Vec3 before, Vec3 here, Vec3 next) {
        Vec3 on = here.subtract(before).normalize(), then = next.subtract(here);
        Vec3 turned = then.length() <= TURN ? then : then.normalize().scale(TURN);
        for (double run : RUNS) {
            Vec3 past = here.add(on.scale(run));
            if (room.line(here, past, ASIDE, LEVEL) && room.line(past, here.add(turned), ASIDE, LEVEL)) return run;
        }
        return SOME;
    }
}
