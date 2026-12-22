package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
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
 * ({@link Bots#refusal}); a refused one ends the step at the first click.
 */
final class Walk implements Steps.Step {
    private static final Map<Input, Controls.Key> KEYS = new EnumMap<>(Map.of(Input.MOVE_FORWARD, Controls.Key.FORWARD,
            Input.MOVE_BACK, Controls.Key.BACK, Input.MOVE_LEFT, Controls.Key.LEFT, Input.MOVE_RIGHT, Controls.Key.RIGHT,
            Input.JUMP, Controls.Key.JUMP, Input.SNEAK, Controls.Key.SNEAK));
    /** Blocks around the bot the engine reads in one tick: all of them ready, or the bot waits. */
    private static final double READS = 6;
    /** Ticks of the last straight press onto the exact point. */
    private static final int SETTLE = 60;
    /** A client's delay between two use clicks. */
    private static final int CLICK_DELAY = 4;

    private final double x, z, within;
    /** NaN: any height. */
    private final double y;
    private final boolean sprint;
    private final int maxTicks;
    private final Set<Controls.Key> pressed = EnumSet.noneOf(Controls.Key.class);
    private Baritone engine;
    private Level level;
    private int ticks, settling = -1, clickDelay;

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
        if (++ticks > maxTicks) return end(bot, p, out, "did not arrive within " + maxTicks + " ticks");
        if (settling >= 0) return settle(bot, p, out);
        if (!near(p)) {
            keys(bot, p, Set.of(), false);
            return false;
        }
        PathingBehavior path = engine.getPathingBehavior();
        if (path.idle()) path.setGoal(goal(p));
        String why = path.tick();
        if (why != null && why.isEmpty()) {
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

    /** What to search for, asked anew at each search: the block may only be there once its chunk is. */
    private Goal goal(ServerPlayer p) {
        return new Near(x, z, Double.isNaN(y) ? null : feet(p.level(), x, y, z), within);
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
        boolean stands = MovementHelper.canWalkOnBlockState(at) == Ternary.YES && MovementHelper.canWalkThroughBlockState(at) == Ternary.NO;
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
     * {@link #settle} goes on. {@code feet} null: any height.
     */
    private record Near(double x, double z, BlockPos feet, double within) implements Goal {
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
        double dy = Double.isNaN(y) ? 0 : y - p.getY();
        out.addProperty("do", "walk_to");
        out.addProperty("reached", reason == null);
        if (reason != null) out.addProperty("reason", reason);
        out.addProperty("distance_left", Math.round(new Vec3(x - p.getX(), dy, z - p.getZ()).length() * 100) / 100.0);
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
