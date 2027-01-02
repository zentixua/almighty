package ua.zentix.almighty.engine.utils;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.utils.BetterBlockPos;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Where a body of any size and ability stands and what it gets through (written for Almighty): the one place that says so
 * for a body that is not a player's. It lays the {@link Body}'s own box against the blocks' own collision shapes, as the
 * game does when the body moves, so there is no rule here for a size, a kind of block or a move.
 *
 * <p>A cell of the search is the one the middle of the feet is in, as the core counts it ({@link #cell}). In it the body has
 * one {@link Place}: the middle of the cell, or, where it does not fit there, the nearest spot flush with what is in its way
 * (a body wider than a block walks a passage two wide between two cells' middles).
 */
public final class Room {
    /** How far a body on its way gets off its line: what hurts is given this berth. */
    private static final double BERTH = 0.1;
    /** Touching is not overlapping. */
    private static final double TOUCH = 1.0E-5;
    /** How deep a body floats in the surface it swims at, jump held: vanilla's own threshold. */
    private static final double AFLOAT = 0.4;
    /** A jump clears an edge with this much to spare, or it slips off. */
    private static final double SPARE = 0.05;
    /** How much of the body has to be over what holds it, on each axis. */
    private static final double GRIP = 0.06;
    /** Spots tried on each axis of a cell besides its middle. */
    private static final int SPOTS = 4;
    /** Cells of one lake that are flown through at most. */
    private static final int SPREAD = 30_000;
    private static final Place NOWHERE = new Place(0, 0, Double.NaN, Hold.GROUND);
    private static final Vec3 NO_AIR = new Vec3(0, Double.NaN, 0);
    private static final Kind[] KINDS = new Kind[Block.BLOCK_STATE_REGISTRY.size()];

    /** What keeps the body where it is. */
    public enum Hold { GROUND, WATER, CLIMB }

    /** Where the body stands in a cell: the middle of its feet. */
    public record Place(double x, double z, double y, Hold hold) {}

    /**
     * What a block is to a body.
     *
     * @param boxes its collision shape, a door or a gate that a hand opens being open
     * @param full that shape is the whole cell
     * @param hurts not to be touched
     * @param stood may be stood on
     * @param gate a portal, which takes the body elsewhere
     */
    private record Kind(List<AABB> boxes, boolean full, boolean hurts, boolean stood, boolean water, boolean climbed, boolean gate) {}

    /** One move from cell to cell that was tried on this walk and did not work, whatever the reason. */
    public record Step(BetterBlockPos from, BetterBlockPos to) {}

    /** A cell and the spot in it a way began at. */
    public record Start(BetterBlockPos cell, Place place) {}

    private final BlockStateInterface bsi;
    public final Body body;
    private final double half;
    private final Set<Step> avoided;
    private final Start from;
    private final List<AABB> others;
    private final Long2ObjectOpenHashMap<Place> places = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Vec3> airs = new Long2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
    private final Set<Block> harmless = new HashSet<>();
    private boolean gated;
    private final LongOpenHashSet brushed = new LongOpenHashSet();
    /** Cells whose harm is no reason to keep off ({@link #spare}). */
    private final LongOpenHashSet spared = new LongOpenHashSet();

    /**
     * @param avoided the moves of this walk that did not work
     * @param from where this way began, when that is no cell's own place; null
     * @param others bodies that are in the way now: no place of this one's is where they stand
     */
    public Room(BlockStateInterface bsi, Body body, Set<Step> avoided, Start from, List<AABB> others) {
        this.others = others;
        this.bsi = bsi;
        this.avoided = avoided;
        this.from = from;
        this.body = body;
        half = body.half();
    }

    private Kind kind(int x, int y, int z) {
        return kind(bsi.get0(x, y, z));
    }

    private static Kind kind(BlockState state) {
        int id = Block.BLOCK_STATE_REGISTRY.getId(state);
        Kind known = KINDS[id];
        return known != null ? known : (KINDS[id] = measure(state));
    }

    /** Works out ahead what the block is to a body ({@code Warm}). */
    public static void warm(BlockState state) {
        kind(state);
    }

    private static Kind measure(BlockState state) {
        Block block = state.getBlock();
        boolean water = MovementHelper.isWater(state), climbed = MovementHelper.isClimbable(block);
        BlockState open = opens(state) ? state.setValue(BlockStateProperties.OPEN, true) : state;
        var shape = BlockStateInterface.shape(open);
        // One whose shape hangs on its place (bamboo's offset, a shulker box) is taken for the whole cell; grass and flowers have none to move.
        boolean moves = block.hasDynamicShape() || state.hasOffsetFunction() && !shape.isEmpty();
        boolean endless = moves || shape.max(Direction.Axis.Y) > 16;
        List<AABB> boxes = endless ? List.of(new AABB(0, 0, 0, 1, 1, 1)) : List.copyOf(shape.toAabbs());
        // Snow gives way under a body without the right boots.
        boolean hurts = block instanceof Portal || WalkNodeEvaluator.isBurningBlock(state) || block == Blocks.POWDER_SNOW || Baritone.settings().blocksToAvoid.value.contains(block)
                || (state.getFluidState().isEmpty() ? MovementHelper.avoidWalkingInto(state) : !water || block == Blocks.BUBBLE_COLUMN);
        boolean stood = !hurts && !moves && block.getJumpFactor() >= 1 && block != Blocks.BIG_DRIPLEAF;
        return new Kind(boxes, !endless && Block.isShapeFullBlock(shape), hurts, stood, water, climbed, block instanceof Portal);
    }

    /** A door or a gate that a click of the hand opens. */
    public static boolean opens(BlockState state) {
        return state.getBlock() instanceof FenceGateBlock || state.getBlock() instanceof DoorBlock && DoorBlock.isWoodenDoor(state);
    }

    /** The cell the core counts a body's feet in, its middle at this point. */
    public BetterBlockPos cell(double x, double y, double z) {
        int cx = Mth.floor(x), cy = Mth.floor(y + BlockStateInterface.FEET), cz = Mth.floor(z);
        return new BetterBlockPos(cx, y > cy + 0.01 && BlockStateInterface.low(bsi.get0(cx, cy, cz)) ? cy + 1 : cy, cz);
    }

    /** Where the body stands in a cell; null where it cannot. */
    public Place place(int x, int y, int z) {
        long key = BetterBlockPos.longHash(x, y, z);
        Place place = places.get(key);
        if (place == null) places.put(key, place = taken(find(x, y, z)));
        if (place != NOWHERE) return place;
        return from != null && from.cell.x == x && from.cell.y == y && from.cell.z == z ? from.place : null;
    }

    /** A place where another body stands is none; a touch of it only brushes past. */
    private Place taken(Place place) {
        if (place == NOWHERE || others.isEmpty()) return place;
        double by = half - BERTH;
        for (AABB other : others) if (other.intersects(place.x - by, place.y, place.z - by, place.x + by, place.y + body.height(), place.z + by)) return NOWHERE;
        return place;
    }

    private Place find(int x, int y, int z) {
        // Most cells of a world are inside its blocks or in the air: nothing to stand on under any spot in them.
        if (!holds(x, y, z)) return NOWHERE;
        Place middle = stand(x + 0.5, y, z + 0.5);
        if (middle != null) return middle;
        double[] xs = spots(x, y, z, true), zs = spots(x, y, z, false);
        Place best = NOWHERE;
        double nearest = Double.MAX_VALUE;
        for (double px : xs) for (double pz : zs) {
            double off = Math.hypot(px - x - 0.5, pz - z - 0.5);
            if (off == 0 || off >= nearest) continue;
            Place place = stand(px, y, pz);
            if (place == null) continue;
            best = place;
            nearest = off;
        }
        return best == NOWHERE ? best : away(best, x + 0.5, y, z + 0.5);
    }

    /** The same place a little off what it is flush with, where there is room: nobody walks a line to the hair. */
    private Place away(Place flush, double x, int y, double z) {
        for (double off : new double[] {BERTH, BERTH / 2, BERTH / 12}) {
            double dx = Math.signum(flush.x - x) * off, dz = Math.signum(flush.z - z) * off;
            for (double[] by : new double[][] {{dx, dz}, {dx, 0}, {0, dz}}) {
                double px = flush.x + by[0], pz = flush.z + by[1];
                if (by[0] == 0 && by[1] == 0 || Math.floor(px) != Math.floor(x) || Math.floor(pz) != Math.floor(z)) continue;
                Place place = stand(px, y, pz);
                if (place != null && place.y == flush.y) return place;
            }
        }
        return flush;
    }

    /** Whether anything within the body's reach could hold it at this height. */
    private boolean holds(int x, int y, int z) {
        int reach = Mth.ceil(half);
        for (int cx = x - reach; cx <= x + reach; cx++) for (int cz = z - reach; cz <= z + reach; cz++) for (int cy = y; cy >= y - 2; cy--) {
            Kind kind = kind(cx, cy, cz);
            if (!kind.boxes.isEmpty() || cx == x && cz == z && cy == y && (kind.water || kind.climbed)) return true;
        }
        return false;
    }

    /** The middle, and flush with each side of what stands around there. */
    private double[] spots(int x, int y, int z, boolean alongX) {
        double from = alongX ? x : z, middle = from + 0.5;
        List<Double> out = new ArrayList<>();
        out.add(middle);
        each(x + 0.5 - half, y - 0.5, z + 0.5 - half, x + 0.5 + half, y + body.height(), z + 0.5 + half, (box, kind) -> {
            double after = (alongX ? box.maxX : box.maxZ) + half, before = (alongX ? box.minX : box.minZ) - half;
            for (double at : new double[] {after, before}) if (at >= from && at < from + 1 && !out.contains(at)) out.add(at);
            return true;
        });
        out.sort(java.util.Comparator.comparingDouble(at -> Math.abs(at - middle)));
        return out.stream().limit(SPOTS + 1).mapToDouble(Double::doubleValue).toArray();
    }

    /** Where the body rests with its middle here and its feet in this cell; null for nowhere. */
    private Place stand(double x, int y, double z) {
        int cx = Mth.floor(x), cz = Mth.floor(z);
        Kind feet = kind(cx, y, cz);
        if (feet.water && !feet.hurts && !MovementHelper.possiblyFlowing(bsi.get0(cx, y, cz)) && !kind(cx, y + 1, cz).water) {
            return free(x, y + AFLOAT, z) ? new Place(x, z, y + AFLOAT, Hold.WATER) : null;
        }
        double top = top(x, z, y - 1, y + 1, y, true);
        if (!Double.isNaN(top)) return new Place(x, z, top, feet.climbed ? Hold.CLIMB : Hold.GROUND);
        // Its middle has to stay in the cell, or it lets go of the rungs.
        boolean hangs = Math.abs(x - cx - 0.5) <= 0.5 - BERTH && Math.abs(z - cz - 0.5) <= 0.5 - BERTH;
        return feet.climbed && !feet.hurts && hangs && free(x, y, z) ? new Place(x, z, y, Hold.CLIMB) : null;
    }

    /**
     * The highest top under the body between two heights on which it stands clear; NaN without one.
     *
     * @param cell only one that puts its feet in the cell at this height, unless {@code own} is false
     */
    private double top(double x, double z, double from, double to, int cell, boolean own) {
        double[] best = {Double.NaN};
        double[] bad = {Double.NEGATIVE_INFINITY};
        List<Double> tops = new ArrayList<>();
        each(x - half, from - 1, z - half, x + half, to, z + half, (box, kind) -> {
            // Held by a hair it would slip off.
            if (box.maxY < from || box.maxY > to || !under(box, x, z, kind.stood ? half - Math.min(GRIP, half / 2) : half)) return true;
            if (!kind.stood) bad[0] = Math.max(bad[0], box.maxY);
            else if (!tops.contains(box.maxY) && (!own || cell(x, box.maxY, z).y == cell)) tops.add(box.maxY);
            return true;
        });
        tops.sort(java.util.Comparator.reverseOrder());
        for (double top : tops) {
            if (top <= bad[0] + TOUCH || !free(x, top, z)) continue;
            best[0] = top;
            break;
        }
        return best[0];
    }

    private static boolean under(AABB box, double x, double z, double half) {
        return box.maxX > x - half && box.minX < x + half && box.maxZ > z - half && box.minZ < z + half;
    }

    private boolean free(double x, double y, double z) {
        return clear(x - half, y, z - half, x + half, y + body.height(), z + half);
    }

    /** Whether this move was tried on this walk and did not work: another way is looked for then, not the same one again. */
    public boolean avoids(int x, int y, int z, int toX, int toY, int toZ) {
        return !avoided.isEmpty() && avoided.contains(new Step(new BetterBlockPos(x, y, z), new BetterBlockPos(toX, toY, toZ)));
    }

    /** Whether the body gets from one place to the next, by its step, its jump, a fall, swimming or climbing. */
    public boolean goes(Place a, Place b, boolean diagonal) {
        double rise = b.y - a.y;
        boolean jump = false;
        if (rise > body.step() + TOUCH) {
            if (diagonal) return false;
            if (a.hold == Hold.GROUND) {
                if (rise > body.jump() - SPARE) return false;
                jump = true;
            } else if (rise > 1 + TOUCH) return false;
        } else if (rise < -body.step() - TOUCH && (diagonal || !falls(b, -rise))) return false;
        double over = Math.max(a.y, b.y);
        if (over > a.y && !clear(a.x - half, a.y + body.height(), a.z - half, a.x + half, over + body.height(), a.z + half)) return false;
        // A jump goes as high as it goes: what it comes down from may be more than the body falls unhurt.
        if (jump && body.jump() - rise > body.fall() && headroom(a) - rise > body.fall()) return false;
        if (over > b.y && !clear(b.x - half, b.y + TOUCH, b.z - half, b.x + half, over + body.height(), b.z + half)) return false;
        return via(a.x, a.z, b, over) != null && (Math.abs(rise) > body.step() || a.hold != Hold.GROUND || b.hold != Hold.GROUND || carries(a, b));
    }

    /** Into water of two blocks or more from any height. */
    private boolean falls(Place b, double down) {
        return down <= body.fall() + TOUCH || b.hold == Hold.WATER && kind(Mth.floor(b.x), Mth.floor(b.y) - 1, Mth.floor(b.z)).water;
    }

    private double headroom(Place a) {
        double up = 0;
        while (up < body.jump() && clear(a.x - half, a.y + body.height() + up, a.z - half, a.x + half, a.y + body.height() + up + 1, a.z + half)) up++;
        return Math.min(up + 1, body.jump());
    }

    /** From here to a place at a height: straight ({the place}), or first along one axis (the corner); null when neither is open. */
    public double[] via(double x, double z, Place b, double y) {
        if (sweep(x, z, b.x, b.z, y)) return new double[] {b.x, b.z};
        if (Math.abs(x - b.x) < TOUCH || Math.abs(z - b.z) < TOUCH) return null;
        // First onto the line of the longer way, then along it: what is narrow is met in line with it.
        boolean alongX = Math.abs(x - b.x) >= Math.abs(z - b.z);
        for (boolean first : new boolean[] {!alongX, alongX}) {
            double cx = first ? b.x : x, cz = first ? z : b.z;
            if (sweep(x, z, cx, cz, y) && sweep(cx, cz, b.x, b.z, y)) return new double[] {cx, cz};
        }
        return null;
    }

    private boolean sweep(double x0, double z0, double x1, double z1, double y) {
        return clear(Math.min(x0, x1) - half, y, Math.min(z0, z1) - half, Math.max(x0, x1) + half, y + body.height(), Math.max(z0, z1) + half);
    }

    /** Whether the ground between two places holds the body all the way: a narrow one falls between two posts. */
    private boolean carries(Place a, Place b) {
        double way = Math.hypot(b.x - a.x, b.z - a.z), low = Math.min(a.y, b.y) - body.step(), high = Math.max(a.y, b.y);
        int parts = Mth.ceil(way / Math.max(body.width(), 1.0 / 32));
        for (int i = 1; i < parts; i++) {
            double part = (double) i / parts;
            if (Double.isNaN(top(Mth.lerp(part, a.x, b.x), Mth.lerp(part, a.z, b.z), low, high + TOUCH, 0, false))) return false;
        }
        return true;
    }

    /**
     * The cells of what hurts that a body in flight is in already, or is sent into: they are no reason to keep off. A cobweb, a fire or lava
     * counts by a touch; a portal only when the body is in it ({@code start}), or its point is.
     */
    public LongSet hurting(Vec3 feet, boolean start) {
        LongSet out = new LongOpenHashSet();
        double by = half + BERTH, in = half - TOUCH;
        boolean gate = kind(Mth.floor(feet.x), Mth.floor(feet.y + TOUCH), Mth.floor(feet.z)).gate || start && within(feet, in, true);
        for (BlockPos p : BlockPos.betweenClosed(Mth.floor(feet.x - by), Mth.floor(feet.y), Mth.floor(feet.z - by), Mth.floor(feet.x + by), Mth.floor(feet.y + body.height()), Mth.floor(feet.z + by))) {
            Kind kind = kind(p.getX(), p.getY(), p.getZ());
            if (kind.hurts && (!kind.gate || gate)) out.add(p.asLong());
        }
        return out;
    }

    /** Whether a body at this point would be in a portal, or, not only {@code in} it, within a hair of one. */
    private boolean within(Vec3 feet, double by, boolean in) {
        double up = in ? TOUCH : 0;
        for (BlockPos p : BlockPos.betweenClosed(Mth.floor(feet.x - by), Mth.floor(feet.y + up), Mth.floor(feet.z - by), Mth.floor(feet.x + by), Mth.floor(feet.y + body.height() - up), Mth.floor(feet.z + by))) {
            if (kind(p.getX(), p.getY(), p.getZ()).gate) return true;
        }
        return false;
    }

    /** Whether a portal that is to be kept out of is so near to this point that a body there would brush it. */
    public boolean brushes(Vec3 feet) {
        return within(feet, half + BERTH, false) && !clear(feet.x - half, feet.y, feet.z - half, feet.x + half, feet.y + body.height(), feet.z + half);
    }

    /** The nearest point straight to a side of this one where the body is clear and still within so much of the goal; null for none. */
    public Vec3 aside(Vec3 feet, Vec3 goal, double within) {
        for (double off = BERTH / 2; off < within; off += BERTH / 2) for (Direction side : Direction.Plane.HORIZONTAL) {
            Vec3 at = feet.add(side.getStepX() * off, 0, side.getStepZ() * off);
            if (at.distanceTo(goal) <= within && between(at, at, 0, 0, 0)) return at;
        }
        return null;
    }

    /** The body is so near to a portal now, not in it: from here it may go by without the berth. */
    public Room beside(Vec3 feet) {
        if (!within(feet, half + BERTH, false) || within(feet, half - TOUCH, true)) return this;
        double by = half + BERTH;
        for (BlockPos p : BlockPos.betweenClosed(Mth.floor(feet.x - by), Mth.floor(feet.y), Mth.floor(feet.z - by), Mth.floor(feet.x + by), Mth.floor(feet.y + body.height()), Mth.floor(feet.z + by))) {
            if (kind(p.getX(), p.getY(), p.getZ()).gate) brushed.add(p.asLong());
        }
        return this;
    }

    /** These may be flown through. Before anything else is asked. */
    public Room spare(LongSet cells) {
        spared.addAll(cells);
        return this;
    }

    /** All that hangs together with the cells spared and is the same: out of the depth of a lava lake each next cell is lava too. Not on a server tick. */
    public void spread() {
        LongArrayFIFOQueue open = new LongArrayFIFOQueue();
        for (long cell : spared) if (!kind(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)).gate) open.enqueue(cell);
        while (!open.isEmpty() && spared.size() < SPREAD) {
            long cell = open.dequeueLong();
            Block of = bsi.get0(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)).getBlock();
            for (Direction side : Direction.values()) {
                long next = BlockPos.offset(cell, side);
                if (!spared.contains(next) && bsi.get0(BlockPos.getX(next), BlockPos.getY(next), BlockPos.getZ(next)).is(of)) {
                    spared.add(next);
                    open.enqueue(next);
                }
            }
        }
    }

    /** What the cells spared hold may be flown through wherever it is, for a way that was searched already: only what was set since is looked for. */
    public void sameElsewhere() {
        for (long cell : spared) {
            Block of = bsi.get0(BlockPos.getX(cell), BlockPos.getY(cell), BlockPos.getZ(cell)).getBlock();
            if (!(of instanceof Portal)) harmless.add(of);
        }
    }

    /** Whether a portal was in the way of anything asked. */
    public boolean gated() {
        return gated;
    }

    private boolean hurts(Kind kind, int x, int y, int z) {
        if (!kind.hurts || !spared.isEmpty() && spared.contains(BlockPos.asLong(x, y, z)) || !harmless.isEmpty() && harmless.contains(bsi.get0(x, y, z).getBlock())) return false;
        gated |= kind.gate;
        return true;
    }

    /** Where a body in flight fits in a cell, its feet in it and as low as they go: its middle, else the nearest spot flush with what is in the way; null for nowhere. */
    public Vec3 air(int x, int y, int z) {
        long key = BetterBlockPos.longHash(x, y, z);
        Vec3 place = airs.get(key);
        if (place == null) airs.put(key, place = hang(x, y, z));
        return place == NO_AIR ? null : place;
    }

    private Vec3 hang(int x, int y, int z) {
        Kind own = kind(x, y, z);
        if (own.full || hurts(own, x, y, z)) return NO_AIR;
        double cx = x + 0.5, cz = z + 0.5;
        if (free(cx, y, cz)) return berth(new Vec3(cx, y, cz));
        // On top of what is low in the cell: a slab, a carpet.
        List<Double> tops = new ArrayList<>();
        tops.add((double) y);
        each(cx - half, y, cz - half, cx + half, y + 1 - TOUCH, cz + half, (box, kind) -> {
            if (box.maxY > y && box.maxY < y + 1 && !tops.contains(box.maxY)) tops.add(box.maxY);
            return true;
        });
        tops.sort(null);
        for (double top : tops) if (free(cx, top, cz)) return berth(new Vec3(cx, top, cz));
        Vec3 best = NO_AIR;
        double nearest = Double.MAX_VALUE;
        for (double px : clear(x, y, z, true)) for (double pz : clear(x, y, z, false)) for (double top : tops) {
            double off = Math.hypot(px - cx, pz - cz);
            if (off >= nearest || !free(px, top, pz)) continue;
            best = new Vec3(px, top, pz);
            nearest = off;
        }
        return best == NO_AIR || between(best, best, BERTH / 4, 0, 0) ? best : off(best, cx, cz);
    }

    /** The same spots, and those a berth off what hurts. */
    private double[] clear(int x, int y, int z, boolean alongX) {
        double[] flush = spots(x, y, z, alongX);
        int from = alongX ? x : z, reach = Mth.ceil(half);
        List<Double> out = new ArrayList<>();
        for (double at : flush) out.add(at);
        for (int off = -reach; off <= reach; off++) {
            boolean harm = false;
            for (int by = -reach; by <= reach && !harm; by++) for (int up = 0; up <= body.height() && !harm; up++) {
                int cx = alongX ? x + off : x + by, cz = alongX ? z + by : z + off;
                harm = hurts(kind(cx, y + up, cz), cx, y + up, cz);
            }
            if (!harm) continue;
            for (double at : new double[] {from + off + 1 + half + BERTH + SPARE, from + off - half - BERTH - SPARE}) if (at >= from && at < from + 1 && !out.contains(at)) out.add(at);
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /** As {@link #away}, in the air: pressed flush along a wall, a hair too near it would hang on its edge. */
    private Vec3 off(Vec3 flush, double x, double z) {
        for (double off : new double[] {BERTH, BERTH / 2, BERTH / 12}) {
            double dx = Math.signum(flush.x - x) * off, dz = Math.signum(flush.z - z) * off;
            for (double[] by : new double[][] {{dx, dz}, {dx, 0}, {0, dz}}) {
                double px = flush.x + by[0], pz = flush.z + by[1];
                if (by[0] == 0 && by[1] == 0 || Math.floor(px) != Math.floor(x) || Math.floor(pz) != Math.floor(z)) continue;
                if (free(px, flush.y, pz)) return new Vec3(px, flush.y, pz);
            }
        }
        return flush;
    }

    /** The middle of a cell, or a little beside it where something thin is close by (an open door), so that nobody has to fly by to the hair. */
    private Vec3 berth(Vec3 middle) {
        if (between(middle, middle, BERTH, 0, 0)) return middle;
        for (double dx : new double[] {0, BERTH, -BERTH}) for (double dz : new double[] {0, BERTH, -BERTH}) {
            Vec3 beside = middle.add(dx, 0, dz);
            if (between(beside, beside, BERTH, 0, 0)) return beside;
        }
        return middle;
    }

    /** Whether the column is there to be read: what is not there reads as air. */
    public boolean known(int x, int z) {
        return bsi.isLoaded(x, z);
    }

    /**
     * Whether the body gets from one point to another in any order of the axes, all the room between the two being free.
     *
     * @param aside,down,up that much more to each side, below and above
     */
    public boolean between(Vec3 a, Vec3 b, double aside, double down, double up) {
        double by = half + aside;
        return clear(Math.min(a.x, b.x) - by, Math.min(a.y, b.y) - down, Math.min(a.z, b.z) - by, Math.max(a.x, b.x) + by, Math.max(a.y, b.y) + body.height() + up, Math.max(a.z, b.z) + by);
    }

    /**
     * Whether the straight line from one point to another is free, looked at in pieces of half a block.
     *
     * @param aside,level room to each side, and above and below, a quarter of a block more for each block from the nearer end: a flight leaves
     *         its line only on the way
     */
    public boolean line(Vec3 a, Vec3 b, double aside, double level) {
        return line(a, b, aside, level, Double.NEGATIVE_INFINITY);
    }

    /** The same, with no room asked for below this height: a floor the way comes down to is not in it. */
    public boolean line(Vec3 a, Vec3 b, double aside, double level, double low) {
        int parts = Math.max(1, Mth.ceil(a.distanceTo(b) * 2));
        Vec3 from = a;
        for (int i = 1; i <= parts; i++) {
            Vec3 to = i == parts ? b : a.lerp(b, (double) i / parts);
            double off = Math.min(Math.max(from.distanceTo(a), to.distanceTo(a)), Math.max(from.distanceTo(b), to.distanceTo(b))) / 4;
            double down = Math.clamp(Math.min(from.y, to.y) - low, 0, Math.min(level, off));
            if (!between(from, to, Math.min(aside, off), down, Math.min(level, off))) return false;
            from = to;
        }
        return true;
    }

    /** How many times the blocks an ordinary body is laid against this one is: that much dearer is every question about it. */
    public double bulk() {
        double wide = Mth.ceil(body.width()) + 1;
        return Math.max(1, wide * wide * (Mth.ceil(body.height()) + 1) / 12);
    }

    /** Whether something right under the body holds it at this point. */
    public boolean floor(Vec3 at) {
        return !clear(at.x - half, at.y - 0.05, at.z - half, at.x + half, at.y, at.z + half);
    }

    /** Whether nothing solid is in this box and nothing that hurts beside it. */
    public boolean clear(double x0, double y0, double z0, double x1, double y1, double z1) {
        return each(x0 - BERTH, y0 + TOUCH, z0 - BERTH, x1 + BERTH, y1 - TOUCH, z1 + BERTH, (box, kind) ->
                box.maxX <= x0 + TOUCH || box.minX >= x1 - TOUCH || box.maxZ <= z0 + TOUCH || box.minZ >= z1 - TOUCH || box.maxY <= y0 + TOUCH || box.minY >= y1 - TOUCH, true);
    }

    private interface Seen {
        /** @return false to look no further */
        boolean box(AABB box, Kind kind);
    }

    private boolean each(double x0, double y0, double z0, double x1, double y1, double z1, Seen seen) {
        return each(x0, y0, z0, x1, y1, z1, seen, false);
    }

    /** Every solid box of the cells this region touches, and of those a block below: a fence is higher than its cell. */
    private boolean each(double x0, double y0, double z0, double x1, double y1, double z1, Seen seen, boolean unhurt) {
        int bottom = Mth.floor(y0), top = Mth.floor(y1);
        for (int x = Mth.floor(x0); x <= Mth.floor(x1); x++) for (int z = Mth.floor(z0); z <= Mth.floor(z1); z++) for (int y = bottom - 1; y <= top; y++) {
            Kind kind = kind(x, y, z);
            if (unhurt && y >= bottom && hurts(kind, x, y, z)) {
                boolean beside = brushed.contains(BlockPos.asLong(x, y, z)) && (x + 1 <= x0 + BERTH + TOUCH || x >= x1 - BERTH - TOUCH || z + 1 <= z0 + BERTH + TOUCH || z >= z1 - BERTH - TOUCH);
                if (!beside) return false;
            }
            for (AABB box : kind.boxes) {
                if (y < bottom && box.maxY <= 1) continue;
                if (!seen.box(box.move(x, y, z), kind)) return false;
            }
        }
        return true;
    }

    /** Whether some spot of a cell at this height is free for the body, held there or not. */
    public boolean open(int x, int y, int z) {
        for (double px : spots(x, y, z, true)) for (double pz : spots(x, y, z, false)) if (free(px, y, pz)) return true;
        return false;
    }

    /** How many cells of a column between two heights hold water. */
    public int water(int x, double from, double to, int z) {
        int n = 0;
        for (int y = Mth.floor(from + TOUCH); y < to; y++) if (kind(x, y, z).water) n++;
        return n;
    }

    /** Nothing solid and nothing that hurts. */
    public boolean empty(int x, int y, int z) {
        Kind kind = kind(x, y, z);
        return kind.boxes.isEmpty() && !kind.hurts;
    }

    /** The first door or gate, still shut, that the body meets on the straight line from one point to another; null for none. */
    public BlockPos shut(Vec3 a, Vec3 b) {
        int parts = Math.max(1, Mth.ceil(a.distanceTo(b) * 2));
        Vec3 from = a;
        for (int i = 1; i <= parts; i++) {
            Vec3 to = a.lerp(b, (double) i / parts);
            BlockPos shut = shut(Math.min(from.x, to.x) - half, Math.min(from.y, to.y), Math.min(from.z, to.z) - half, Math.max(from.x, to.x) + half, Math.max(from.y, to.y) + body.height(), Math.max(from.z, to.z) + half);
            if (shut != null) return shut;
            from = to;
        }
        return null;
    }

    public BlockPos shut(double x0, double y0, double z0, double x1, double y1, double z1) {
        for (BlockPos p : BlockPos.betweenClosed(Mth.floor(x0), Mth.floor(y0), Mth.floor(z0), Mth.floor(x1), Mth.floor(y1), Mth.floor(z1))) {
            BlockState state = bsi.get0(p);
            if (!opens(state) || state.getValue(BlockStateProperties.OPEN)) continue;
            for (AABB box : BlockStateInterface.shape(state).toAabbs()) if (box.move(p.getX(), p.getY(), p.getZ()).intersects(x0, y0, z0, x1, y1, z1)) return p.immutable();
        }
        return null;
    }

    /**
     * The spot a body stands on now, when it is not its cell's own place: over an edge, or beside what hurts. A way may
     * begin there. Null when something solid is in the body: it does not fit where it is.
     */
    public Place here(double x, double y, double z, Hold hold) {
        boolean fits = each(x - half, y + TOUCH, z - half, x + half, y + body.height() - TOUCH, z + half, (box, kind) ->
                !under(box, x, z, half - TOUCH) || box.maxY <= y + TOUCH || box.minY >= y + body.height() - TOUCH);
        return fits ? new Place(x, z, y, hold) : null;
    }
}
