package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.bot.Bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** SPIKE: the engine moves a bot. */
@GameTestHolder("critic")
@PrefixGameTestTemplate(false)
public final class GmCriticGameTests {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();

    private GmCriticGameTests() {}

    private static void box(GameTestHelper h, Block b, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) h.setBlock(new BlockPos(x, y, z), b);
    }

    private static void door(GameTestHelper h, int x, int y, int z, Direction facing) {
        var s = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing);
        h.setBlock(new BlockPos(x, y, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        h.setBlock(new BlockPos(x, y + 1, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double y, double z, String mode) {
        if (Boolean.getBoolean("critic.warm") && !warmed) { warmed = true; warm(); }
        h.getLevel().getServer().setDifficulty(net.minecraft.world.Difficulty.PEACEFUL, true); // Slimes of the flat world kill bots.
        Vec3 v = h.absoluteVec(new Vec3(x, y, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"%s\"}", name, String.format(Locale.ROOT, "[%.3f,%.3f,%.3f]", v.x, v.y, v.z), mode)));
        return gm(h).bots().find(name);
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String actions) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":%s,\"wait\":50}", name, actions));
    }

    private static String to(GameTestHelper h, int x, int y, int z, String more) {
        BlockPos p = h.absolutePos(new BlockPos(x, y, z));
        return "{\"walk_to\":[" + p.getX() + "," + p.getY() + "," + p.getZ() + "],\"path\":true" + more + "}";
    }

    private static void walk(GameTestHelper h, String name, int[][] goals, boolean[] expect) {
        walk(h, name, goals, expect, 10.5, 2, 10.5);
    }

    private static void walk(GameTestHelper h, String name, int[][] goals, boolean[] expect, double sx, double sy, double sz) {
        Bot bot = spawn(h, name, sx, sy, sz, "survival");
        StringBuilder s = new StringBuilder("[");
        for (int[] g : goals) s.append(s.length() > 1 ? "," : "").append(to(h, g[0], g[1], g[2], ""));
        CompletableFuture<JsonElement> f = act(h, name, s.append("]").toString());
        h.startSequence().thenWaitUntil(() -> {
            if (!f.isDone()) throw new GameTestAssertException("walking, at " + (bot.online() ? h.relativePos(bot.player().blockPosition()) : "left"));
        }).thenExecute(() -> {
            JsonObject r = f.join().getAsJsonObject();
            LOG.info("[critic] {} health {} at {}: {}", name, bot.player().getHealth(), h.relativePos(bot.player().blockPosition()), r.get("results"));
            now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
            for (int i = 0; i < goals.length; i++) {
                check(r.getAsJsonArray("results").get(i).getAsJsonObject().get("reached").getAsBoolean() == expect[i], "goal " + i + ": " + r);
            }
        }).thenSucceed();
    }

    /** 7x7 house, one closed oak door in the west wall. */
    private static void house(GameTestHelper h, int x, int z) {
        box(h, Blocks.OAK_PLANKS, x, 2, z, x + 6, 5, z + 6);
        box(h, Blocks.AIR, x + 1, 2, z + 1, x + 5, 4, z + 5);
        door(h, x, 2, z + 3, Direction.EAST);
    }

    private static final String[] NAMES = {"ua.zentix.almighty.engine.Baritone","ua.zentix.almighty.engine.api.BaritoneAPI","ua.zentix.almighty.engine.api.IBaritone","ua.zentix.almighty.engine.api.Settings","ua.zentix.almighty.engine.api.pathing.calc.IPath","ua.zentix.almighty.engine.api.pathing.calc.IPathFinder","ua.zentix.almighty.engine.api.pathing.goals.Goal","ua.zentix.almighty.engine.api.pathing.goals.GoalBlock","ua.zentix.almighty.engine.api.pathing.goals.GoalNear","ua.zentix.almighty.engine.api.pathing.goals.GoalXZ","ua.zentix.almighty.engine.api.pathing.goals.GoalYLevel","ua.zentix.almighty.engine.api.pathing.movement.ActionCosts","ua.zentix.almighty.engine.api.pathing.movement.IMovement","ua.zentix.almighty.engine.api.pathing.movement.MovementStatus","ua.zentix.almighty.engine.api.pathing.path.IPathExecutor","ua.zentix.almighty.engine.api.utils.BetterBlockPos","ua.zentix.almighty.engine.api.utils.Helper","ua.zentix.almighty.engine.api.utils.IPlayerContext","ua.zentix.almighty.engine.api.utils.IPlayerController","ua.zentix.almighty.engine.api.utils.Pair","ua.zentix.almighty.engine.api.utils.PathCalculationResult","ua.zentix.almighty.engine.api.utils.RayTraceUtils","ua.zentix.almighty.engine.api.utils.Rotation","ua.zentix.almighty.engine.api.utils.RotationUtils","ua.zentix.almighty.engine.api.utils.SettingsUtil","ua.zentix.almighty.engine.api.utils.VecUtils","ua.zentix.almighty.engine.api.utils.input.Input","ua.zentix.almighty.engine.api.utils.interfaces.IGoalRenderPos","ua.zentix.almighty.engine.behavior.InventoryBehavior","ua.zentix.almighty.engine.behavior.LookBehavior","ua.zentix.almighty.engine.behavior.PathingBehavior","ua.zentix.almighty.engine.cache.WorldData","ua.zentix.almighty.engine.pathing.calc.AStarPathFinder","ua.zentix.almighty.engine.pathing.calc.AbstractNodeCostSearch","ua.zentix.almighty.engine.pathing.calc.Path","ua.zentix.almighty.engine.pathing.calc.PathNode","ua.zentix.almighty.engine.pathing.calc.openset.BinaryHeapOpenSet","ua.zentix.almighty.engine.pathing.calc.openset.IOpenSet","ua.zentix.almighty.engine.pathing.calc.openset.LinkedListOpenSet","ua.zentix.almighty.engine.pathing.movement.CalculationContext","ua.zentix.almighty.engine.pathing.movement.Movement","ua.zentix.almighty.engine.pathing.movement.MovementHelper","ua.zentix.almighty.engine.pathing.movement.MovementOption","ua.zentix.almighty.engine.pathing.movement.MovementState","ua.zentix.almighty.engine.pathing.movement.Moves","ua.zentix.almighty.engine.pathing.movement.movements.MovementAscend","ua.zentix.almighty.engine.pathing.movement.movements.MovementDescend","ua.zentix.almighty.engine.pathing.movement.movements.MovementDiagonal","ua.zentix.almighty.engine.pathing.movement.movements.MovementDownward","ua.zentix.almighty.engine.pathing.movement.movements.MovementFall","ua.zentix.almighty.engine.pathing.movement.movements.MovementParkour","ua.zentix.almighty.engine.pathing.movement.movements.MovementPillar","ua.zentix.almighty.engine.pathing.movement.movements.MovementTraverse","ua.zentix.almighty.engine.pathing.path.CutoffPath","ua.zentix.almighty.engine.pathing.path.PathExecutor","ua.zentix.almighty.engine.pathing.path.SplicedPath","ua.zentix.almighty.engine.pathing.path.SprintJump","ua.zentix.almighty.engine.pathing.precompute.PrecomputedData","ua.zentix.almighty.engine.pathing.precompute.Ternary","ua.zentix.almighty.engine.utils.BlockStateInterface","ua.zentix.almighty.engine.utils.BlockStateInterfaceAccessWrapper","ua.zentix.almighty.engine.utils.InputOverrideHandler","ua.zentix.almighty.engine.utils.ToolSet","ua.zentix.almighty.engine.utils.accessor.IBlockStateFlags","ua.zentix.almighty.engine.utils.pathing.Avoidance","ua.zentix.almighty.engine.utils.pathing.BetterWorldBorder","ua.zentix.almighty.engine.utils.pathing.Favoring","ua.zentix.almighty.engine.utils.pathing.MutableMoveResult","ua.zentix.almighty.engine.utils.pathing.PathBase","ua.zentix.almighty.engine.utils.pathing.PathingBlockType"};
    static boolean warmed;
    static void warm() {
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime(); int n = 0;
            for (String s : NAMES) try { Class.forName(s); n++; } catch (Throwable e) { LOG.info("[critic] warm {}", s, e); }
            for (var st : Block.BLOCK_STATE_REGISTRY) ua.zentix.almighty.engine.pathing.movement.MovementHelper.canWalkOnBlockState(st);
            LOG.info("[critic] warmed {} classes in {} ms", n, (System.nanoTime() - t0) / 1000000);
        }, "warm");
        t.setDaemon(true); t.start();
        try { t.join(); } catch (InterruptedException e) { throw new RuntimeException(e); }
    }
    static void report(GameTestHelper h, String what, Bot bot, CompletableFuture<JsonElement> f, Runnable end, boolean want) {
        h.startSequence().thenWaitUntil(() -> {
            if (!f.isDone()) throw new GameTestAssertException(what + " at " + (bot.online() ? h.relativePos(bot.player().blockPosition()) + " " + bot.player().position() + " air " + bot.player().getAirSupply() + " hp " + bot.player().getHealth() : "left"));
        }).thenExecute(() -> {
            end.run();
            LOG.info("[critic] {}: health {} at {}: {} {}", what, bot.player().getHealth(), bot.player().position(), f.join(), ua.zentix.almighty.bot.Probe.report());
            String n = bot.name(); now(call(h, "bot.remove", params("{\"name\":\"%s\"}", n)));
            var rs = f.join().getAsJsonObject().getAsJsonArray("results");
            check(rs.get(rs.size() - 1).getAsJsonObject().get("reached").getAsBoolean() == want, what + " " + f.join());
        }).thenSucceed();
    }
    @GameTest(template = "floor", batch = "a_first", timeoutTicks = 4000, skyAccess = true)
    public static void firstWalk(GameTestHelper h) {
        ua.zentix.almighty.bot.Probe.reset();
        Bot b = spawn(h, "CrFirst", 10.5, 2, 10.5, "survival");
        report(h, "first", b, act(h, "CrFirst", "[" + to(h, 30, 2, 10, "") + "]"), () -> {}, true);
    }
    @GameTest(template = "floor", batch = "b_pause", timeoutTicks = 4000, skyAccess = true)
    public static void pause(GameTestHelper h) {
        Bot b = spawn(h, "CrPause", 5.5, 2, 10.5, "survival");
        var agents = ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("critic-p", "p".repeat(32), "gm", "g".repeat(32)));
        var who = new ua.zentix.almighty.bridge.Caller(agents.get("critic-p"), "test");
        now(call(h, "bot.remove", params("{\"name\":\"CrPause\"}")));
        Vec3 v = h.absoluteVec(new Vec3(5.5, 2, 10.5));
        try {
            now(gm(h).dispatch().invoke(who, "scope.open", params("{\"name\":\"game\"}")));
            now(gm(h).dispatch().invoke(who, "bot.spawn", params("{\"name\":\"CrPause\",\"pos\":[%s,%s,%s],\"gamemode\":\"survival\"}", "" + v.x, "" + v.y, "" + v.z)));
            var f = gm(h).dispatch().invoke(who, "bot.act", params("{\"name\":\"CrPause\",\"actions\":[%s],\"wait\":50}", to(h, 45, 2, 10, "")));
            Bot bot = gm(h).bots().find("CrPause");
            double[] x = new double[4];
            h.startSequence().thenIdle(60).thenExecute(() -> { x[0] = bot.player().getX(); pauseOr(h, who, "scope.pause"); }).thenIdle(40)
              .thenExecute(() -> { x[1] = bot.player().getX(); pauseOr(h, who, "scope.resume"); }).thenIdle(40)
              .thenExecute(() -> { x[2] = bot.player().getX(); }).thenIdle(90).thenExecute(() -> { x[3] = bot.player().getX();
                LOG.info("[critic] pause: at pause {}, 40 ticks later {}, 40 ticks after resume {}, 130 after resume {}", x[0], x[1], x[2], x[3]); }).thenWaitUntil(() -> { if (!f.isDone()) throw new GameTestAssertException("x"); })
              .thenExecute(() -> { LOG.info("[critic] pause end {}", f.join()); now(call(h, "bot.remove", params("{\"name\":\"CrPause\"}"))); }).thenSucceed();
        } catch (Exception e) { throw new RuntimeException(e); }
    }
    static void pauseOr(GameTestHelper h, ua.zentix.almighty.bridge.Caller who, String m) {
        try { now(gm(h).dispatch().invoke(who, m, params("{\"name\":\"game\"}"))); } catch (Exception e) { throw new RuntimeException(e); }
    }
    @GameTest(template = "floor", batch = "c_door", timeoutTicks = 6000, skyAccess = true, required = false)
    public static void refusedDoor(GameTestHelper h) {
        house(h, 42, 6);
        int[] clicks = {0};
        java.util.function.Consumer<net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock> no = e -> { if (e.getLevel().isClientSide()) return; clicks[0]++; e.setCanceled(true); e.setCancellationResult(net.minecraft.world.InteractionResult.FAIL); };
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock.class, no);
        Bot b = spawn(h, "CrDoor", 35.5, 2, 9.5, "survival");
        report(h, "refused door", b, act(h, "CrDoor", "[" + to(h, 45, 2, 9, ",\"max_ticks\":3000") + "]"), () -> { net.neoforged.neoforge.common.NeoForge.EVENT_BUS.unregister(no); LOG.info("[critic] refused clicks {}", clicks[0]); }, false);
    }
    @GameTest(template = "floor", batch = "d_shapes", timeoutTicks = 100, skyAccess = true, required = false)
    public static void shapes(GameTestHelper h) {
        var bad = new java.util.TreeMap<String, String>();
        for (var st : Block.BLOCK_STATE_REGISTRY) {
            if (ua.zentix.almighty.engine.pathing.movement.MovementHelper.canWalkThroughBlockState(st).name().equals("YES")) {
                var sh = st.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                if (!sh.isEmpty()) bad.put(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()).toString(), sh.bounds().toString());
            }
        }
        LOG.info("[critic] passable yet solid: {}", bad);
        h.succeed();
    }
    @GameTest(template = "floor", batch = "e_walk", timeoutTicks = 6000, skyAccess = true)
    public static void noSprint(GameTestHelper h) {
        for (int i = 0; i < 6; i++) box(h, Blocks.DIRT, 22 + i, 2, 6, 34 - i, 2 + i, 14);
        house(h, 42, 6);
        Bot b = spawn(h, "CrSlow", 10.5, 2, 10.5, "survival");
        String m = ",\"sprint\":false";
        report(h, "no sprint", b, act(h, "CrSlow", "[" + to(h, 20, 2, 10, m) + "," + to(h, 28, 8, 10, m) + "," + to(h, 45, 2, 9, m) + "]"), () -> {}, true);
    }
    @GameTest(template = "floor", batch = "f_deep", timeoutTicks = 6000, skyAccess = true)
    public static void deep(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 26, 18, 18); box(h, Blocks.WATER, 14, 3, 6, 24, 18, 16);
        Bot b = spawn(h, "CrDeep", 19.5, 3, 11.5, "survival");
        report(h, "deep", b, act(h, "CrDeep", "[{\"wait\":5}," + to(h, 25, 19, 11, "") + "]"), () -> {}, true);
    }
    /** A flooded room under a roof; a flooded doorway at the bottom leads to a dry shaft with air. */
    @GameTest(template = "floor", batch = "g_roof", timeoutTicks = 6000, skyAccess = true, required = false)
    public static void roofed(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 30, 9, 14); box(h, Blocks.WATER, 14, 3, 6, 20, 7, 12); box(h, Blocks.WATER, 21, 3, 9, 23, 4, 9); box(h, Blocks.WATER, 24, 3, 8, 27, 9, 11);
        Bot b = spawn(h, "CrRoof", 17.5, 3, 9.5, "survival");
        report(h, "roofed", b, act(h, "CrRoof", "[{\"wait\":5}," + to(h, 29, 10, 9, "") + "]"), () -> {}, true);
    }
    @GameTest(template = "floor", batch = "h_nether", timeoutTicks = 6000, skyAccess = true)
    public static void nether(GameTestHelper h) {
        var n = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        LOG.info("[critic] nether level {}", n);
        if (n == null) { h.succeed(); return; }
        for (int cx = -2; cx <= 4; cx++) for (int cz = -2; cz <= 2; cz++) { n.getChunk(cx, cz); n.setChunkForced(cx, cz, true); }
        for (int x = -2; x <= 44; x++) for (int z = -10; z <= 10; z++) for (int y = 58; y <= 70; y++) n.setBlock(new BlockPos(x, y, z), (y < 60 || y > 64 || x < 0 || x > 42 || Math.abs(z) > 8 ? Blocks.NETHERRACK : Blocks.AIR).defaultBlockState(), 2);
        for (int x = 8; x <= 12; x++) for (int z = -8; z <= 5; z++) n.setBlock(new BlockPos(x, 59, z), Blocks.LAVA.defaultBlockState(), 2);
        for (int x = 18; x <= 20; x++) for (int z = -5; z <= 8; z++) n.setBlock(new BlockPos(x, 59, z), Blocks.MAGMA_BLOCK.defaultBlockState(), 2);
        for (int z = -8; z <= 5; z++) n.setBlock(new BlockPos(26, 60, z), Blocks.FIRE.defaultBlockState(), 2);
        for (int z = -5; z <= 8; z++) for (int y = 60; y <= 62; y++) n.setBlock(new BlockPos(32, y, z), Blocks.NETHER_PORTAL.defaultBlockState().setValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS, Direction.Axis.Z), 2 | 16);
        for (int x = 35; x <= 37; x++) for (int z = -8; z <= 8; z++) n.setBlock(new BlockPos(x, 59, z), Blocks.SOUL_SAND.defaultBlockState(), 2);
        now(call(h, "bot.spawn", params("{\"name\":\"CrNether\",\"pos\":[2.5,60,0.5],\"dimension\":\"minecraft:the_nether\",\"gamemode\":\"survival\"}")));
        Bot b = gm(h).bots().find("CrNether");
        float[] low = {99}; int[] portal = {0};
        h.onEachTick(() -> { if (b.online() && b.player() != null) { low[0] = Math.min(low[0], b.player().getHealth()); if (b.player().level().getBlockState(b.player().blockPosition()).is(Blocks.NETHER_PORTAL)) portal[0]++; } });
        report(h, "nether", b, act(h, "CrNether", "[{\"wait\":20},{\"walk_to\":[40,60,0],\"path\":true}]"), () -> LOG.info("[critic] nether lowest health {}, ticks in portal {}, dim {}", low[0], portal[0], b.player().level().dimension()), true);
    }

    @GameTest(template = "floor", batch = "i_within", timeoutTicks = 6000, skyAccess = true)
    public static void within(GameTestHelper h) {
        box(h, Blocks.STONE, 30, 2, 10, 30, 6, 10);
        for (int i = 0; i < 5; i++) box(h, Blocks.STONE, 25 + i, 2, 10, 25 + i, 2 + i, 10);
        Bot b = spawn(h, "CrWithin", 10.5, 2, 10.5, "survival");
        StringBuilder s = new StringBuilder("[");
        for (double[] g : new double[][] {{20.5, 2, 10.5}, {30.5, 7, 10.5}, {30.85, 7, 10.2}, {15.1, 2, 16.9}}) {
            Vec3 v = h.absoluteVec(new Vec3(g[0], g[1], g[2]));
            s.append(s.length() > 1 ? "," : "").append(String.format(Locale.ROOT, "{\"walk_to\":[%.3f,%.3f,%.3f],\"path\":true}", v.x, v.y, v.z));
        }
        report(h, "within", b, act(h, "CrWithin", s + "]"), () -> {}, true);
    }
    @GameTest(template = "floor", batch = "j_portal", timeoutTicks = 6000, skyAccess = true)
    public static void portalCreative(GameTestHelper h) {
        box(h, Blocks.OBSIDIAN, 20, 2, 8, 20, 6, 13); box(h, Blocks.STONE, 20, 2, 0, 20, 6, 7); box(h, Blocks.STONE, 20, 2, 14, 20, 6, 24);
        for (int y = 3; y <= 5; y++) for (int z = 9; z <= 12; z++) h.getLevel().setBlock(h.absolutePos(new BlockPos(20, y, z)), Blocks.NETHER_PORTAL.defaultBlockState().setValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS, Direction.Axis.Z), 2 | 16);
        Bot b = spawn(h, "CrPortal", 12.5, 2, 10.5, "creative");
        b.player().getAbilities().flying = false;
        var f = act(h, "CrPortal", "[" + to(h, 28, 2, 10, "") + "]");
        h.startSequence().thenWaitUntil(() -> { if (!f.isDone()) throw new GameTestAssertException("p " + b.player().level().dimension() + b.player().position()); }).thenExecute(() -> {
            LOG.info("[critic] creative portal: ends in {} {}", b.player().level().dimension(), f.join()); now(call(h, "bot.remove", params("{\"name\":\"CrPortal\"}"))); }).thenSucceed();
    }
}
