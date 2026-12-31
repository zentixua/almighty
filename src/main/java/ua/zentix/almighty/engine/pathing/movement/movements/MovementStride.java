package ua.zentix.almighty.engine.pathing.movement.movements;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.IBaritone;
import ua.zentix.almighty.engine.api.pathing.movement.IMovement;
import ua.zentix.almighty.engine.api.pathing.movement.MovementStatus;
import ua.zentix.almighty.engine.api.pathing.path.IPathExecutor;
import ua.zentix.almighty.engine.api.utils.BetterBlockPos;
import ua.zentix.almighty.engine.api.utils.Rotation;
import ua.zentix.almighty.engine.api.utils.RotationUtils;
import ua.zentix.almighty.engine.api.utils.input.Input;
import ua.zentix.almighty.engine.pathing.movement.CalculationContext;
import ua.zentix.almighty.engine.pathing.movement.Movement;
import ua.zentix.almighty.engine.pathing.movement.MovementState;
import ua.zentix.almighty.engine.pathing.movement.MovementState.MovementTarget;
import ua.zentix.almighty.engine.utils.Body;
import ua.zentix.almighty.engine.utils.Room;
import ua.zentix.almighty.engine.utils.Room.Hold;
import ua.zentix.almighty.engine.utils.Room.Place;
import ua.zentix.almighty.engine.utils.Tread;
import ua.zentix.almighty.engine.utils.pathing.MutableMoveResult;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The one move of a body that is not a player's (written for Almighty): from the place where it stands in a cell to the
 * place in a neighbouring one, whatever takes it there: a step, a jump, a fall, a swim, a ladder. What is open to it says
 * {@link Room}; how hard the keys are pressed says {@link Tread}, by the speed the body has. The core's other moves each
 * know a player's body by heart and are left to it.
 */
public final class MovementStride extends Movement {
    /** Which of the neighbouring column's places: the first at its own height or below, the lowest above, the highest above. */
    public enum Way { LEVEL, UP, HIGH }

    /** Vanilla's gravity in water is a sixteenth, and a fifth of the speed goes each tick: 0.025 blocks a tick, where nothing pushes. */
    private static final double SINK_ONE_BLOCK_COST = 40;
    /** This near to a place the body is there, if it does not go straight on. */
    private static final double THERE = 0.25;
    /** Straight on, blocks looked ahead for where it has to stop. */
    private static final int AHEAD = 24;

    /** Ticks pressed against something before it goes back for another try. */
    private static final int HELD = 10;

    /** Ticks without getting nearer to the place: the move does not work then, and another way is looked for. Slow is not stuck. */
    private static final int LONG = 50;
    /**
     * Ticks without getting nearer, somebody in the way, before the body looks for a way round them. Of two that meet the
     * one that came into the world later does so first and the other only after three times as long: both at once would step
     * to the same side.
     */
    private static final int GIVES_WAY = 12;
    /** What counts as nearer, blocks. */
    public static final double NEARER = 0.2;
    /** This much above or below a place is on it. */
    private static final double LEVEL = 0.6;

    private int pressed, ticks;
    private double nearest = Double.MAX_VALUE;
    private boolean back;

    private MovementStride(IBaritone baritone, BetterBlockPos src, BetterBlockPos dest) {
        super(baritone, src, dest, new BetterBlockPos[0]);
    }

    public static MovementStride of(CalculationContext context, BetterBlockPos src, int dx, int dz, Way way) {
        MutableMoveResult res = new MutableMoveResult();
        cost(context, src.x, src.y, src.z, dx, dz, way, res);
        return new MovementStride(context.getBaritone(), src, new BetterBlockPos(res.x, res.y, res.z));
    }

    /** Along or across a column of cells; {@code dx} and {@code dz} 0: up or down a ladder. */
    public static void cost(CalculationContext context, int x, int y, int z, int dx, int dz, Way way, MutableMoveResult res) {
        seek(context, x, y, z, dx, dz, way, res);
        if (res.cost < COST_INF && context.room.avoids(x, y, z, res.x, res.y, res.z)) res.reset();
    }

    private static void seek(CalculationContext context, int x, int y, int z, int dx, int dz, Way way, MutableMoveResult res) {
        Room room = context.room;
        Place from = room.place(x, y, z);
        if (from == null) return;
        boolean diagonal = dx != 0 && dz != 0;
        if (dx == 0 && dz == 0) {
            int to = way == Way.LEVEL ? y - 1 : y + 1;
            Place next = room.place(x, to, z);
            if (next != null && climbs(way == Way.LEVEL ? next : from) && room.goes(from, next, false)) found(context, res, x, to, z, from, next, false);
            return;
        }
        if (way != Way.LEVEL) {
            double most = from.hold() == Hold.GROUND ? Math.max(room.body.step(), room.body.jump()) : Math.max(1, room.body.step());
            int top = y + (int) Math.ceil(most);
            for (int i = y + 1; i <= top; i++) {
                int to = way == Way.UP ? i : top + y + 1 - i;
                Place next = room.place(x + dx, to, z + dz);
                if (next == null || !room.goes(from, next, diagonal)) continue;
                found(context, res, x + dx, to, z + dz, from, next, diagonal);
                return;
            }
            return;
        }
        for (int to = y; to >= context.minY; to--) {
            Place next = room.place(x + dx, to, z + dz);
            if (next != null) {
                if (room.goes(from, next, diagonal)) found(context, res, x + dx, to, z + dz, from, next, diagonal);
                return;
            }
            // Nothing holds it over the edge: on down, to the first that does; deep water does from any height.
            if (to == y && room.via(from.x(), from.z(), new Place(x + dx + 0.5, z + dz + 0.5, from.y(), Hold.GROUND), from.y()) == null && !room.open(x + dx, y, z + dz)) return;
            if (to < y && !room.empty(x + dx, to, z + dz)) return;
        }
    }

    private static boolean climbs(Place place) {
        return place.hold() != Hold.GROUND;
    }

    private static void found(CalculationContext context, MutableMoveResult res, int x, int y, int z, Place from, Place to, boolean diagonal) {
        res.x = x;
        res.y = y;
        res.z = z;
        double rise = to.y() - from.y();
        double cost = (from.hold() == Hold.WATER || to.hold() == Hold.WATER ? context.waterWalkSpeed : context.canSprint ? SPRINT_ONE_BLOCK_COST : WALK_ONE_BLOCK_COST) * (diagonal ? Math.sqrt(2) : 1);
        if (from.x() == to.x() && from.z() == to.z() && climbs(from)) cost = rise > 0 ? LADDER_UP_ONE_COST : LADDER_DOWN_ONE_COST;
        else if (rise > context.room.body.step()) cost += JUMP_ONE_BLOCK_COST * Math.max(1, rise) + context.jumpPenalty;
        else if (rise < -context.room.body.step()) cost += FALL_N_BLOCKS_COST[(int) Math.min(Math.ceil(-rise), FALL_N_BLOCKS_COST.length - 1)];
        res.cost = cost * context.room.body.slowness();
        // To a floor under water a body sinks, whatever its pace on land; the last of it counts as there. A swimmer stays at the surface.
        if (rise < 0 && to.hold() == Hold.GROUND) res.cost += SINK_ONE_BLOCK_COST * Math.max(0, context.room.water(x, to.y(), from.y(), z) - LEVEL);
    }

    @Override
    public double calculateCost(CalculationContext context) {
        // The body changed: the path is given up in this very tick (PathingBehavior).
        if (context.room == null) return COST_INF;
        Place from = context.room.place(src.x, src.y, src.z), to = context.room.place(dest.x, dest.y, dest.z);
        boolean diagonal = src.x != dest.x && src.z != dest.z;
        if (from == null || to == null || context.room.avoids(src.x, src.y, src.z, dest.x, dest.y, dest.z) || !context.room.goes(from, to, diagonal)) return COST_INF;
        MutableMoveResult res = new MutableMoveResult();
        found(context, res, dest.x, dest.y, dest.z, from, to, diagonal);
        return res.cost;
    }

    @Override
    protected Set<BetterBlockPos> calculateValidPositions() {
        Set<BetterBlockPos> cells = new HashSet<>();
        // A jump goes its full height, however low the ledge.
        int jump = dest.y > src.y ? (int) Math.ceil(ctx.body().jump()) : 0;
        for (int y = Math.min(src.y, dest.y); y <= Math.max(src.y + jump, Math.max(src.y, dest.y) + 1); y++) {
            for (int x : new int[] {src.x, dest.x}) for (int z : new int[] {src.z, dest.z}) cells.add(new BetterBlockPos(x, y, z));
        }
        Room room = ((Baritone) baritone).getPathingBehavior().secretInternalGetCalculationContext().room;
        if (room == null) return cells;
        // A place beside the border of its cell: the body's middle is now on this side of it, now on the other.
        for (BetterBlockPos cell : new BetterBlockPos[] {src, dest}) {
            Place place = room.place(cell.x, cell.y, cell.z);
            if (place != null) for (double x : new double[] {-THERE, THERE}) for (double z : new double[] {-THERE, THERE}) cells.add(new BetterBlockPos(Mth.floor(place.x() + x), cell.y, Mth.floor(place.z() + z)));
        }
        return cells;
    }

    @Override
    public void reset() {
        super.reset();
        pressed = ticks = 0;
        nearest = Double.MAX_VALUE;
        back = false;
    }

    @Override
    protected boolean safeToCancel(MovementState state) {
        LivingEntity body = ctx.mover();
        return body.onGround() || body.isInWater() || body.onClimbable();
    }

    @Override
    public MovementState updateState(MovementState state) {
        super.updateState(state);
        CalculationContext context = ((Baritone) baritone).getPathingBehavior().secretInternalGetCalculationContext();
        Room room = context.room;
        Place from = room == null ? null : room.place(src.x, src.y, src.z), to = room == null ? null : room.place(dest.x, dest.y, dest.z);
        if (from == null || to == null) return state.setStatus(MovementStatus.UNREACHABLE);
        LivingEntity body = ctx.mover();
        Vec3 p = body.position();
        double dx = to.x() - p.x, dz = to.z() - p.z, off = Math.hypot(dx, dz);
        int straight = straight();
        boolean held = body.onGround() || body.isInWater() || to.hold() == Hold.CLIMB, level = Math.abs(p.y - to.y()) < LEVEL;
        double there = Math.max(THERE, Tread.nearest(body, body == ctx.player()) + 0.01);
        // Past the place on a straight way is as good as on it.
        double wx = dest.x - src.x, wz = dest.z - src.z, past = -(dx * wx + dz * wz), aside = Math.abs(dx * wz - dz * wx) / Math.max(1, Math.hypot(wx, wz));
        if (held && level && goesOn() && (off <= there || straight > 0 && ctx.playerFeet().equals(dest) && aside <= there || straight > 0 && past > 0 && aside <= there)) {
            return state.setStatus(MovementStatus.SUCCESS);
        }
        if (held && further() && goesOn()) return state.setStatus(MovementStatus.SUCCESS);
        // Slipped off the way: another one from down here.
        boolean slipped = body.onGround() && p.y < Math.min(from.y(), to.y()) - Math.max(room.body.step(), 0.6);
        double left = Math.hypot(off, to.y() - p.y);
        if (left < nearest - NEARER) {
            nearest = left;
            ticks = 0;
        }
        if (ticks >= GIVES_WAY && blocked(body, dx, dz)) {
            ((Baritone) baritone).getPathingBehavior().goRound();
            return state.setStatus(MovementStatus.UNREACHABLE);
        }
        if (slipped || ++ticks > LONG * room.body.slowness()) {
            ctx.avoid(src, dest);
            return state.setStatus(MovementStatus.UNREACHABLE);
        }
        double half = room.body.half(), over = Math.max(p.y, to.y());
        BlockPos shut = room.shut(Math.min(p.x, to.x()) - half, over, Math.min(p.z, to.z()) - half, Math.max(p.x, to.x()) + half, over + room.body.height(), Math.max(p.z, to.z()) + half);
        if (shut != null) {
            Optional<Rotation> look = RotationUtils.reachable(ctx, shut);
            if (look.isPresent()) return state.setTarget(new MovementTarget(look.get(), true)).setInput(Input.CLICK_RIGHT, true);
        }
        if (from.x() == to.x() && from.z() == to.z() && climbs(from) && src.x == dest.x && src.z == dest.z) {
            state.setInput(Input.JUMP, to.y() > p.y);
            press(state, body, to.x(), to.z(), 0, false);
            return state;
        }
        if (to.y() - p.y > 0.01 && body.onClimbable()) state.setInput(Input.JUMP, true);
        if (back) {
            back = press(state, body, from.x(), from.z(), 0, differs(p.y, from));
            if (back) return state;
        }
        if (to.y() > p.y && body.onGround()) {
            // Under something low it goes back to where the way up is open.
            if (!room.clear(p.x - half, p.y + room.body.height(), p.z - half, p.x + half, to.y() + room.body.height(), p.z + half)) {
                back = press(state, body, from.x(), from.z(), 0, differs(p.y, from));
                if (back) return state;
            } else if (to.y() - p.y > room.body.step()) {
                // In line with it before the jump: in the air a body hardly gets aside.
                double[] line = src.x == dest.x ? new double[] {to.x(), p.z} : new double[] {p.x, to.z()};
                if (Math.hypot(line[0] - p.x, line[1] - p.z) > THERE / 2 && room.via(p.x, p.z, new Place(line[0], line[1], p.y, Hold.GROUND), p.y) != null
                        && press(state, body, line[0], line[1], 0, false)) return state;
                state.setInput(Input.JUMP, true);
            }
        }
        // Straight there where the body gets through from where it is, or round the corner; a hair off, as from where this began.
        double[] via = room.via(p.x, p.z, to, over);
        if (via == null) via = room.via(from.x(), from.z(), to, over);
        // Held there all the same: once more from the beginning.
        pressed = body.horizontalCollision && body.getDeltaMovement().horizontalDistance() < 0.01 ? pressed + 1 : 0;
        if (pressed > HELD) {
            pressed = 0;
            back = true;
        }
        // As near the corner as a press gets it: the rest is made up on the way on, along what is in the way.
        boolean corner = via != null && (via[0] != to.x() || via[1] != to.z());
        if (!corner || !press(state, body, via[0], via[1], 0, false)) {
            double[] leg = corner ? via : new double[] {from.x(), from.z()};
            press(state, body, to.x(), to.z(), to.x() - leg[0], to.z() - leg[1], straight, differs(p.y, to) || body.onGround() && !goesOn());
        }
        return state;
    }

    /** Not at the height of a place it is to stand on: the edge that holds it may be under the last bit of the way. */
    private static boolean differs(double y, Place place) {
        return place.hold() == Hold.GROUND && Math.abs(y - place.y()) > 0.01;
    }

    /** @return whether a key is held */
    private boolean press(MovementState state, LivingEntity body, double x, double z, double beyond, boolean exact) {
        return press(state, body, x, z, 0, 0, beyond, exact);
    }

    /** @param wx,wz the line it goes there on; both 0 for none */
    private boolean press(MovementState state, LivingEntity body, double x, double z, double wx, double wz, double beyond, boolean exact) {
        double way = Math.hypot(wx, wz);
        // Past the end of the line there is only the point.
        boolean on = way > 0 && (x - body.getX()) * wx + (z - body.getZ()) * wz > 0;
        Tread tread = Tread.towards(body, x, z, on ? wx / way : 0, on ? wz / way : 0, on ? beyond : 0, exact, body == ctx.player());
        state.setTarget(new MovementTarget(new Rotation(tread.yaw(), ctx.playerRotations().getPitch()), false));
        if (tread.forward()) state.setInput(Input.MOVE_FORWARD, true);
        if (tread.soft()) state.setInput(Input.SNEAK, true);
        if (tread.sprint()) state.setInput(Input.SPRINT, true);
        return tread.forward();
    }

    /** Whether a living body stands ahead and it is this one's turn to give way: touching, wide ones push each other off as hard as they walk. */
    private boolean blocked(LivingEntity body, double dx, double dz) {
        for (Entity other : body.level().getEntities(body, body.getBoundingBox().inflate(0.1), ctx::inTheWay)) {
            boolean ahead = (other.getX() - body.getX()) * dx + (other.getZ() - body.getZ()) * dz > 0;
            if (ahead && (body.getId() > other.getId() || ticks >= 3 * GIVES_WAY)) return true;
        }
        return false;
    }

    /**
     * Whether the next move of the path takes the body over where it is now. Only then may this one be done: the executor
     * else looks for an earlier move that knows the cell, which is done again, and so on without end within one tick.
     */
    private boolean goesOn() {
        IPathExecutor current = baritone.getPathingBehavior().getCurrent();
        if (current == null) return true;
        List<IMovement> moves = current.getPath().movements();
        int next = current.getPosition() + 1;
        return ((Movement) moves.get(Math.min(next, moves.size() - 1))).getValidPositions().contains(ctx.playerFeet());
    }

    /** Whether the body already stands on a later place of the path: a fast one, or one that slid along something. */
    private boolean further() {
        IPathExecutor current = baritone.getPathingBehavior().getCurrent();
        if (current == null) return false;
        List<BetterBlockPos> places = current.getPath().positions();
        int next = current.getPosition() + 2;
        return next < places.size() && places.subList(next, Math.min(next + 3, places.size())).contains(ctx.playerFeet());
    }

    /** How many further moves of the path go on the same way on the level: until there it need not slow down. */
    private int straight() {
        IPathExecutor current = baritone.getPathingBehavior().getCurrent();
        if (current == null) return 0;
        List<IMovement> moves = current.getPath().movements();
        int next = current.getPosition() + 1, n = 0;
        while (n < AHEAD && next + n < moves.size() && moves.get(next + n).getDirection().equals(getDirection()) && dest.y == src.y) n++;
        return n;
    }
}
