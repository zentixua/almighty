package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.pathing.goals.GoalBlock;
import ua.zentix.almighty.engine.api.pathing.goals.GoalXZ;
import ua.zentix.almighty.engine.api.utils.input.Input;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Observe;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** SPIKE: walk_to through the engine: it searches and says which keys to hold; the bot's own Controls hold them. */
final class PathWalk implements Steps.Step {
    private static final Map<Input, Controls.Key> KEYS = new EnumMap<>(Map.of(Input.MOVE_FORWARD, Controls.Key.FORWARD, Input.MOVE_BACK, Controls.Key.BACK,
            Input.MOVE_LEFT, Controls.Key.LEFT, Input.MOVE_RIGHT, Controls.Key.RIGHT, Input.JUMP, Controls.Key.JUMP, Input.SNEAK, Controls.Key.SNEAK,
            Input.CLICK_RIGHT, Controls.Key.USE));
    private static final java.lang.management.ThreadMXBean CPU = java.lang.management.ManagementFactory.getThreadMXBean();
    private final double[] to;
    private final boolean sprint;
    private final int maxTicks;
    private int ticks, unready;
    private Baritone engine;
    private final Steps.Target follow;
    private BlockPos chased;
    private int nearTicks, settle;
    private double farthest;
    private final Set<Controls.Key> pressed = EnumSet.noneOf(Controls.Key.class);

    PathWalk(double[] to, Steps.Target follow, boolean sprint, int maxTicks) {
        this.follow = follow;
        this.to = to;
        this.sprint = sprint;
        this.maxTicks = maxTicks;
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (engine == null) {
            Probe.listen();
            if (Boolean.getBoolean("engine.control")) Probe.loadOnPurpose(Mc.level(p), 5000, 5000);
            engine = new Baritone(bot::player);
            if (follow == null) engine.getPathingBehavior().goal = to.length == 3 ? new GoalBlock(BlockPos.containing(to[0], to[1], to[2]))
                    : new GoalXZ(BlockPos.containing(to[0], 0, to[1]).getX(), BlockPos.containing(to[0], 0, to[1]).getZ());
        }
        PathingBehavior e = engine.getPathingBehavior();
        if (follow != null) {
            net.minecraft.world.phys.Vec3 at = follow.resolve(p);
            BlockPos feet = BlockPos.containing(at.x, at.y - 0.9, at.z);
            if (chased == null || Math.sqrt(chased.distSqr(feet)) > Math.max(2, at.distanceTo(p.position()) / 3)) {
                chased = feet;
                e.moved(new ua.zentix.almighty.engine.api.pathing.goals.GoalNear(feet, 2));
            }
            double d = at.distanceTo(p.position());
            if (d < 5) nearTicks++;
            if (ticks > 60) farthest = Math.max(farthest, d);
        }
        String why = p.isDeadOrDying() ? "the bot died" : ++ticks > maxTicks ? "did not arrive within " + maxTicks + " ticks" : null;
        // Everything the engine reads around the bot is within reach: all of it ready, or the bot stands this tick.
        if (why == null && !near(p)) {
            unready++;
            keys(bot, p, Set.of(), false);
            return false;
        }
        long t0 = System.nanoTime(), c0 = CPU.getCurrentThreadCpuTime();
        if (why == null) why = e.tick();
        Probe.add("engine tick (server)", System.nanoTime() - t0);
        Probe.add("engine tick, CPU", CPU.getCurrentThreadCpuTime() - c0);
        if ("".equals(why) && to != null && to.length == 3 && !p.isInWater()) {
            double dx = to[0] - p.getX(), dz = to[2] - p.getZ(), d = Math.sqrt(dx * dx + dz * dz);
            if (d > 0.1 && ++settle <= 60) {
                Steps.rotate(p, (float) (net.minecraft.util.Mth.atan2(dz, dx) * net.minecraft.util.Mth.RAD_TO_DEG) - 90.0F, p.getXRot());
                keys(bot, p, Set.of(Input.MOVE_FORWARD, Input.SNEAK), false);
                return false;
            }
            out.addProperty("off", d); out.addProperty("settle", settle);
        }
        // Following goes on until max_ticks; standing at the player is not the end of it.
        if (follow != null && "".equals(why)) {
            keys(bot, p, Set.of(), false);
            return false;
        }
        if (why != null) {
            cancel(bot, p);
            if (follow != null) out.addProperty("followed", "within 5 blocks " + nearTicks + " of " + ticks + " ticks, farthest after 60 ticks " + farthest);
            out.addProperty("do", "walk_to");
            out.addProperty("reached", why.isEmpty());
            if (!why.isEmpty()) out.addProperty("reason", why);
            out.add("pos", Observe.vec(p.position()));
            out.addProperty("ticks", ticks);
            out.addProperty("engine", "searches " + e.searches + ", last " + e.state + ", search max " + e.searchNanosMax / 1000 + " us, tick avg "
                    + e.tickNanosSum / Math.max(1, e.ticks) / 1000 + " us, tick max " + e.tickNanosMax / 1000 + " us, unready " + unready);
            return true;
        }
        var look = engine.getLookBehavior().target;
        if (look != null) Steps.rotate(p, look.getYaw(), look.getPitch());
        keys(bot, p, engine.getInputOverrideHandler().down, sprint && e.getCurrent() != null && e.getCurrent().isSprinting());
        return false;
    }

    private void keys(Bot bot, ServerPlayer p, Set<Input> down, boolean run) {
        Set<Controls.Key> want = EnumSet.noneOf(Controls.Key.class);
        for (Input i : down) if (KEYS.get(i) != null) want.add(KEYS.get(i));
        if (run) want.add(Controls.Key.SPRINT);
        for (Controls.Key k : Controls.Key.values()) {
            if (want.contains(k)) {
                if (pressed.add(k)) bot.controls.press(p, k, new JsonObject());
            } else if (pressed.remove(k)) bot.controls.release(p, k);
        }
    }

    private static boolean near(ServerPlayer p) {
        AABB b = p.getBoundingBox().inflate(6);
        for (int x = (int) Math.floor(b.minX) >> 4; x <= (int) Math.floor(b.maxX) >> 4; x++) {
            for (int z = (int) Math.floor(b.minZ) >> 4; z <= (int) Math.floor(b.maxZ) >> 4; z++) {
                if (Mc.level(p).getChunkSource().getChunkNow(x, z) == null) return false;
            }
        }
        return true;
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        if (engine != null) engine.getPathingBehavior().cancel();
        for (Controls.Key k : pressed) bot.controls.release(p, k);
        pressed.clear();
    }
}
