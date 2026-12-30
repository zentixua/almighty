package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.pathing.goals.Goal;
import ua.zentix.almighty.engine.api.pathing.goals.GoalBlock;
import ua.zentix.almighty.engine.api.pathing.goals.GoalXZ;
import ua.zentix.almighty.engine.api.utils.BetterBlockPos;
import ua.zentix.almighty.engine.api.utils.Rotation;
import ua.zentix.almighty.engine.api.utils.input.Input;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.pathing.precompute.Ternary;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Observe;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * {@code walk_to} on foot (#740): the way there is found by the vendored core of Baritone ({@code engine/}), which each
 * tick says where to look and which keys to hold; {@link Controls} holds them, so the bot moves as any player does. It
 * breaks and places nothing. Doors and gates it opens with its own use click, decided by its rights like any other
 * ({@link Bots#refusal}); a refused one ends the step at the first click. Someone it walks to or follows may move on:
 * the way is searched again as they do.
 */
final class Walk implements Steps.Walking {
    private static final Map<Input, Controls.Key> KEYS = new EnumMap<>(Map.of(Input.MOVE_FORWARD, Controls.Key.FORWARD,
            Input.MOVE_BACK, Controls.Key.BACK, Input.MOVE_LEFT, Controls.Key.LEFT, Input.MOVE_RIGHT, Controls.Key.RIGHT,
            Input.JUMP, Controls.Key.JUMP, Input.SNEAK, Controls.Key.SNEAK));
    /** Blocks around the bot the engine reads in one tick: all of them ready, or the bot waits. */
    private static final double READS = 6;
    /** Ticks of the last straight press onto the exact point. */
    private static final int SETTLE = 60;
    /** A client's delay between two use clicks. */
    private static final int CLICK_DELAY = 4;

    /** Following: a way that is not there now is looked for again this often, and given up after this many times. */
    private static final int RETRY = 40, RETRIES = 5;
    /** Ticks between two searches for a target on the move, and when the way is about to end, so the bot need not stop there. */
    private static final int CHASE = 20, CHASE_ENDING = 8;
    /** Closer than this the follower stands in their way: a body in the cell they jump to pushes them back down. */
    private static final double ROOM = 1.5;
    /** Ticks from naming the goal to walking the way there. */
    private static final int AHEAD = 15;
    /** Closer than this a small copy of the blocks around is enough. */
    private static final double CLOSE = 24;
    /** Following, this much further off than {@code within} still counts as staying with them. */
    static final double SLACK = 3;
    /** Standing beside them, it goes on once they are this much further off than {@code within}. */
    private static final double EASE = 1;

    /** The point, or where {@link #whom} stands now. */
    private double x, z;
    /** NaN: any height. */
    private double y;
    private final double within;
    /** Null: the goal is a point. */
    private final Steps.Target whom;
    /** Stay with them until {@code maxTicks}. */
    private final boolean follow;
    private final boolean sprint;
    private final int maxTicks;
    private final Set<Controls.Key> pressed = EnumSet.noneOf(Controls.Key.class);
    private Baritone engine;
    private Level level;
    private int ticks, settling = -1, clickDelay, chase, wait, retries;
    /** Where no way was found last; further on, the count of retries starts anew. */
    private Vec3 failedAt;
    /** Following: it stands with them. */
    private boolean beside;
    private boolean whomSeen;
    /** What they moved in the last tick. */
    private Vec3 step = Vec3.ZERO;
    /** What they stand on, or hang over: the feet of somebody there. */
    private BlockPos under;

    /** {@code to}: [x, z] or [x, y, z]; all whole numbers name a block, its middle is meant, as in the other steps. */
    Walk(double[] to, boolean sprint, double within, int maxTicks) {
        boolean block = true;
        for (double v : to) block &= v == Math.rint(v);
        double half = block ? 0.5 : 0;
        this.x = to[0] + half;
        this.y = to.length == 3 ? to[1] : Double.NaN;
        this.z = to[to.length - 1] + half;
        this.sprint = sprint;
        this.within = within;
        this.maxTicks = maxTicks;
        this.whom = null;
        this.follow = false;
    }

    /** To a player or an entity, wherever they go meanwhile. */
    Walk(Steps.Target whom, boolean follow, boolean sprint, double within, int maxTicks) {
        this.whom = whom;
        this.follow = follow;
        this.sprint = sprint;
        this.within = within;
        this.maxTicks = maxTicks;
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (engine == null) {
            engine = new Baritone(bot::player);
            level = p.level();
            // It steers: a key left down by an earlier step would carry it off or keep doors shut to it.
            for (Controls.Key key : KEYS.values()) bot.controls.release(p, key);
            bot.controls.release(p, Controls.Key.SPRINT);
        }
        if (p.isDeadOrDying()) return end(bot, p, out, "the bot died");
        if (p.level() != level) return end(bot, p, out, "the bot is in another dimension");
        Entity target = null;
        if (whom != null) {
            if (p.isPassenger()) return end(bot, p, out, "the bot goes to someone on foot or flying, not riding");
            if (p.getAbilities().flying) return end(bot, p, out, "the bot took off on the way");
            try {
                target = whom.find(p);
            } catch (Steps.Failed gone) {
                // The place they are in may not be loaded yet.
                if (bot.loading() && ++ticks <= maxTicks) return false;
                return end(bot, p, out, gone.getMessage());
            }
            if (target == p) return end(bot, p, out, "that is the bot itself");
            step = whomSeen ? target.position().subtract(x, y, z) : Vec3.ZERO;
            x = target.getX();
            y = target.getY();
            whomSeen = true;
            z = target.getZ();
        }
        if (++ticks > maxTicks) return end(bot, p, out, follow && left(p) <= within + SLACK ? null : "did not arrive within " + maxTicks + " ticks");
        // They went on while the bot was coming to a stop: after them again.
        if (target != null && settling >= 0 && left(p) > within + EASE) settling = -1;
        if (settling >= 0) return settle(bot, p, out);
        if (!near(p) || wait > 0 && --wait > 0) {
            keys(bot, p, afloat(p), false);
            return false;
        }
        if (beside && left(p) <= within + EASE) return stand(bot, p, target);
        beside = false;
        PathingBehavior path = engine.getPathingBehavior();
        if (target != null && path.getCurrent() != null && left(p) <= within && (p.onGround() || p.isInWater())) {
            // Caught on the way, which may lead to where they were.
            path.cancel();
            if (!follow) return end(bot, p, out, null);
            retries = 0;
            beside = true;
            return stand(bot, p, target);
        }
        aim(p, path, target);
        String why = path.tick();
        if (follow && why != null) {
            if (why.isEmpty()) {
                retries = 0;
                beside = true;
                return stand(bot, p, target);
            }
            if (failedAt != null && failedAt.distanceTo(p.position()) > SLACK) retries = 0;
            failedAt = p.position();
            if (++retries >= RETRIES) return end(bot, p, out, why);
            // They may be in a place without a way for a moment only.
            path.cancel();
            wait = RETRY;
            keys(bot, p, afloat(p), false);
            return false;
        }
        if (why != null && why.isEmpty()) {
            double up = target == null ? 0 : y - under.getY();
            if (up > within + 1) return end(bot, p, out, "right below them: they are " + Math.round(up) + " blocks up in the air");
            if (-up > within + 1) return end(bot, p, out, "right above them: they are " + Math.round(-up) + " blocks under water");
            settling = 0;
            return settle(bot, p, out);
        }
        if (why != null) return end(bot, p, out, why);
        Rotation look = engine.getLookBehavior().target;
        if (look != null) Steps.rotate(p, look.getYaw(), look.getPitch());
        Set<Input> down = engine.getInputOverrideHandler().down();
        keys(bot, p, down, sprint && path.getCurrent() != null && path.getCurrent().isSprinting());
        if (clickDelay > 0) clickDelay--;
        else if (down.contains(Input.CLICK_RIGHT)) {
            String refused = door(bot, p);
            if (refused != null) return end(bot, p, out, refused);
        }
        return false;
    }

    /** Beside them, as company stands: facing them, and a step back from where they are about to go. */
    private boolean stand(Bot bot, ServerPlayer p, Entity target) {
        Vec3 to = target.getEyePosition().subtract(p.getEyePosition());
        Steps.rotate(p, (float) (Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG) - 90.0F, (float) -(Mth.atan2(to.y, to.horizontalDistance()) * Mth.RAD_TO_DEG));
        keys(bot, p, p.onGround() && to.horizontalDistance() < ROOM ? back(p, to) : afloat(p), false);
        return false;
    }

    /** A step back, up a block if need be; none down a drop, into a wall or onto what hurts. */
    private static Set<Input> back(ServerPlayer p, Vec3 to) {
        Vec3 away = new Vec3(-to.x, 0, -to.z).normalize();
        BlockPos cell = feet(p.level(), p.getX(), p.getY(), p.getZ());
        BlockPos next = new BlockPos(Mth.floor(p.getX() + away.x), cell.getY(), Mth.floor(p.getZ() + away.z));
        if (holds(p.level(), next)) return Set.of(Input.MOVE_BACK);
        return holds(p.level(), next.above()) && free(block(p.level(), cell.above(2))) ? Set.of(Input.MOVE_BACK, Input.JUMP) : Set.of();
    }

    /** Whether a body can stand in the cell. */
    private static boolean holds(Level level, BlockPos cell) {
        return free(block(level, cell)) && free(block(level, cell.above())) && MovementHelper.canWalkOnBlockState(block(level, cell.below())) == Ternary.YES;
    }

    /** The keys of standing still: in water a body without a key sinks, and drowns. */
    private static Set<Input> afloat(ServerPlayer p) {
        return p.isInWater() ? Set.of(Input.JUMP) : Set.of();
    }

    /** Names the goal anew before each search, and for a target that went on since the last one. */
    private void aim(ServerPlayer p, PathingBehavior path, Entity target) {
        if (target != null) under = under(target);
        double left = left(p);
        chase++;
        boolean standing = path.getCurrent() == null;
        if (target == null) {
            if (path.idle()) path.setGoal(goal(p), left < CLOSE);
            return;
        }
        double moved = path.searched() instanceof Near to ? to.asked.distanceTo(target.position()) : 0;
        boolean ending = path.ending();
        if (standing) {
            // A search under way keeps the goal it began with, and is followed by one for where they are by then.
            if (moved > 0.5) path.moveGoal(goal(p), left < CLOSE, moved > 2);
            else path.setGoal(goal(p), left < CLOSE);
        } else if (chase >= (ending ? CHASE_ENDING : CHASE) && moved > (ending ? 1 : Math.max(2, left / 3))) {
            path.moveGoal(goal(p), left < CLOSE, true);
            chase = 0;
        }
    }

    /**
     * The cell to stand in to be with them: under someone in the air (a jump, a flight) the ground or water below, over a
     * diver the surface, since a bot on foot gets no nearer.
     */
    private static BlockPos under(Entity target) {
        Level level = target.level();
        BlockPos cell = feet(level, target.getX(), target.getY(), target.getZ());
        while (!block(level, cell).getFluidState().isEmpty() && !block(level, cell.above()).getFluidState().isEmpty()) cell = cell.above();
        if (target.onGround()) return cell;
        while (cell.getY() > Mc.minBuildHeight(level) && free(block(level, cell))) {
            BlockPos below = cell.below();
            BlockState next = block(level, below);
            if (!free(next) && next.getFluidState().isEmpty()) return feet(level, target.getX(), cell.getY(), target.getZ());
            cell = below;
        }
        return cell;
    }

    /** Air, grass, a torch: a body falls through. */
    private static boolean free(BlockState state) {
        return state.isAir() || state.getFluidState().isEmpty() && MovementHelper.canWalkThroughBlockState(state) == Ternary.YES;
    }

    /** Blocks to the point, or to where they stand. */
    private double left(ServerPlayer p) {
        return new Vec3(x - p.getX(), Double.isNaN(y) ? 0 : y - p.getY(), z - p.getZ()).length();
    }

    /** In the right block: straight on to the exact point, sneaking so as not to step off an edge, and down to the ground. */
    private boolean settle(Bot bot, ServerPlayer p, JsonObject out) {
        double dx = x - p.getX(), dz = z - p.getZ();
        boolean there = Math.sqrt(dx * dx + dz * dz) <= within, water = p.isInWater();
        if (there && (p.onGround() || water || p.onClimbable())) return end(bot, p, out, null);
        if (++settling > SETTLE) return end(bot, p, out, "in the right block, but no nearer to the point: something is in the way");
        Steps.rotate(p, (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
        // In water sneaking would sink it: it floats on.
        keys(bot, p, there ? Set.of(Input.SNEAK) : Set.of(Input.MOVE_FORWARD, water ? Input.JUMP : Input.SNEAK), false);
        return false;
    }

    /** Click the door or gate the engine turned to; why it stays closed, or null. Nothing else is ever clicked. */
    private String door(Bot bot, ServerPlayer p) {
        if (p.isShiftKeyDown() || !(Controls.pick(p) instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;
        BlockPos pos = hit.getBlockPos();
        BlockState before = BlockStateInterface.ready(level, pos);
        if (!(before.getBlock() instanceof DoorBlock || before.getBlock() instanceof FenceGateBlock)) return null;
        bot.takeRefusal();
        JsonObject click = bot.controls.use(p, false);
        clickDelay = CLICK_DELAY;
        BlockState after = BlockStateInterface.ready(level, pos);
        // An ignored click was not made (an item is in use).
        if (click.has("ignored") || !after.equals(before)) return null;
        String why = bot.takeRefusal();
        return "the door at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + (why == null ? " does not open for the bot" : " stays closed: " + why);
    }

    /**
     * What to search for, asked anew at each search: the block may only be there once its chunk is. For someone on the move
     * the cell they will be in once the way is found: one that ends where they were never catches up.
     */
    private Goal goal(ServerPlayer p) {
        Vec3 now = new Vec3(x, y, z);
        if (under == null) return new Near(x, z, Double.isNaN(y) ? null : feet(p.level(), x, y, z), within, now);
        double pace = step.horizontalDistance();
        // Faster than any walk: a teleport.
        if (pace > 0.05 && pace < 1) {
            double ax = x + step.x * AHEAD, az = z + step.z * AHEAD;
            BlockPos ahead = new BlockPos(Mth.floor(ax), under.getY(), Mth.floor(az));
            if (holds(p.level(), ahead)) return new Near(ax, az, ahead, 1, now);
        }
        return new Near(x, z, under, within, now);
    }

    /**
     * The cell someone standing at a point has their feet in, as the engine counts it: over a block lower than a full one
     * (a slab, stairs, a chest) the cell above it, although their own y still lies in the block.
     */
    static BlockPos feet(Level level, double x, double y, double z) {
        BetterBlockPos cell = new BetterBlockPos(x, y + 0.1251, z);
        BlockState at = BlockStateInterface.ready(level, cell);
        if (at.isAir()) return edge(level, cell, x, z);
        double top = BlockStateInterface.top(at);
        boolean stands = (MovementHelper.canWalkOnBlockState(at) == Ternary.YES || BlockStateInterface.holds(at)) && MovementHelper.canWalkThroughBlockState(at) == Ternary.NO;
        return stands && (top < 1 || top == 1 && y > cell.y) ? cell.above() : cell;
    }

    /** Someone may stand with their middle over a drop, held by a neighbour's edge: the neighbour's cell then. */
    private static BlockPos edge(Level level, BlockPos cell, double x, double z) {
        if (!block(level, cell.below()).isAir()) return cell;
        BlockPos best = cell;
        double nearest = Double.MAX_VALUE;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
            BlockPos next = cell.offset(dx, 0, dz);
            double ox = Math.abs(next.getX() + 0.5 - x), oz = Math.abs(next.getZ() + 0.5 - z);
            // Half a block and half a body.
            if (ox >= 0.8 || oz >= 0.8 || ox * ox + oz * oz >= nearest || !block(level, next).isAir()) continue;
            if (MovementHelper.canWalkOnBlockState(block(level, next.below())) != Ternary.YES) continue;
            nearest = ox * ox + oz * oz;
            best = next;
        }
        return best;
    }

    private static BlockState block(Level level, BlockPos pos) {
        return BlockStateInterface.ready(level, pos);
    }

    /**
     * The cells in which any point is within the distance of the exact one, and always the point's own cell, from which
     * {@link #settle} goes on. {@code feet} null: any height; {@code asked}: the point, or where they stood when it was named.
     */
    private record Near(double x, double z, BlockPos feet, double within, Vec3 asked) implements Goal {
        @Override
        public boolean isInGoal(int px, int py, int pz) {
            int bx = feet == null ? Mth.floor(x) : feet.getX(), bz = feet == null ? Mth.floor(z) : feet.getZ();
            if (px == bx && pz == bz && (feet == null || py == feet.getY())) return true;
            double dx = Math.abs(px + 0.5 - x) + 0.5, dz = Math.abs(pz + 0.5 - z) + 0.5, dy = feet == null ? 0 : py - feet.getY();
            return dx * dx + dy * dy + dz * dz <= within * within;
        }

        @Override
        public double heuristic(int px, int py, int pz) {
            if (feet == null) return GoalXZ.calculate(px - Mth.floor(x), pz - Mth.floor(z));
            return GoalBlock.calculate(px - feet.getX(), py - feet.getY(), pz - feet.getZ());
        }
    }

    /**
     * Compared with the keys the bot holds, not with those pressed here: a paused scope releases them all, and the bot must
     * walk on when it resumes.
     */
    private void keys(Bot bot, ServerPlayer p, Set<Input> down, boolean run) {
        Set<Controls.Key> want = EnumSet.noneOf(Controls.Key.class);
        for (Input input : down) if (KEYS.containsKey(input)) want.add(KEYS.get(input));
        if (run) want.add(Controls.Key.SPRINT);
        for (Controls.Key key : Controls.Key.values()) {
            if (want.contains(key)) {
                if (bot.controls.held().contains(key)) continue;
                pressed.add(key);
                bot.controls.press(p, key, new JsonObject());
            } else if (pressed.remove(key)) bot.controls.release(p, key);
        }
    }

    private static boolean near(ServerPlayer p) {
        AABB box = p.getBoundingBox().inflate(READS);
        var chunks = Mc.level(p).getChunkSource();
        for (int cx = Mth.floor(box.minX) >> 4; cx <= Mth.floor(box.maxX) >> 4; cx++) {
            for (int cz = Mth.floor(box.minZ) >> 4; cz <= Mth.floor(box.maxZ) >> 4; cz++) {
                if (chunks.getChunkNow(cx, cz) == null) return false;
            }
        }
        return true;
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, String reason) {
        cancel(bot, p);
        out.addProperty("do", "walk_to");
        out.addProperty("reached", reason == null);
        if (reason != null) out.addProperty("reason", reason);
        // Nobody found from the start: no distance to speak of.
        if (whom == null || whomSeen) out.addProperty("distance_left", Math.round(left(p) * 100) / 100.0);
        out.add("pos", Observe.vec(p.position()));
        out.addProperty("ticks", Math.min(ticks, maxTicks));
        return true;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        if (engine != null) engine.getPathingBehavior().cancel();
        for (Controls.Key key : pressed) bot.controls.release(p, key);
        pressed.clear();
    }
}
