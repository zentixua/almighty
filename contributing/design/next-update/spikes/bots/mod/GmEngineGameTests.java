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
@GameTestHolder("enginespike")
@PrefixGameTestTemplate(false)
public final class GmEngineGameTests {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();

    private GmEngineGameTests() {}

    private static void box(GameTestHelper h, Block b, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) h.setBlock(new BlockPos(x, y, z), b);
    }

    private static void door(GameTestHelper h, int x, int y, int z, Direction facing) {
        var s = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing);
        h.setBlock(new BlockPos(x, y, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        h.setBlock(new BlockPos(x, y + 1, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double y, double z, String mode) {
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
            LOG.info("[spike] {} health {} at {}: {}", name, bot.player().getHealth(), h.relativePos(bot.player().blockPosition()), r.get("results"));
            now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
            for (int i = 0; i < goals.length; i++) {
                check(r.getAsJsonArray("results").get(i).getAsJsonObject().get("reached").getAsBoolean() == expect[i], "goal " + i + ": " + r);
            }
        }).thenSucceed();
    }

    /** Around a wall three high, up a hill of one-block steps, through a closed door into a house, and back out. */
    @GameTest(template = "floor", batch = "engine_course", timeoutTicks = 4000, skyAccess = true)
    public static void wallHillDoor(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 15, 2, 4, 15, 4, 16);
        for (int i = 0; i < 6; i++) box(h, Blocks.DIRT, 22 + i, 2, 6, 34 - i, 2 + i, 14);
        house(h, 42, 6);
        walk(h, "GmEngCourse", new int[][] {{20, 2, 10}, {28, 8, 10}, {45, 2, 9}, {40, 2, 20}}, new boolean[] {true, true, true, true});
    }

    /** 7x7 house, one closed oak door in the west wall. */
    private static void house(GameTestHelper h, int x, int z) {
        box(h, Blocks.OAK_PLANKS, x, 2, z, x + 6, 5, z + 6);
        box(h, Blocks.AIR, x + 1, 2, z + 1, x + 5, 4, z + 5);
        door(h, x, 2, z + 3, Direction.EAST);
    }

    /** A bent tunnel two high with real stairs, then a channel of water three wide and two deep, and a ladder. */
    @GameTest(template = "floor", batch = "engine_cave", timeoutTicks = 4000, skyAccess = true)
    public static void caveStairsWater(GameTestHelper h) {
        box(h, Blocks.STONE, 14, 2, 4, 40, 9, 24);
        box(h, Blocks.AIR, 14, 2, 10, 20, 3, 10);
        box(h, Blocks.AIR, 20, 2, 10, 20, 3, 18);
        for (int i = 0; i < 4; i++) {
            box(h, Blocks.AIR, 21 + i, 2 + i, 18, 21 + i, 5 + i, 18);
            h.setBlock(new BlockPos(21 + i, 2 + i, 18), Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.EAST));
        }
        box(h, Blocks.AIR, 25, 6, 18, 39, 7, 18);
        box(h, Blocks.WATER, 29, 4, 18, 31, 5, 18);
        for (int y = 2; y <= 9; y++) h.setBlock(new BlockPos(41, y, 18), Blocks.LADDER.defaultBlockState().setValue(net.minecraft.world.level.block.LadderBlock.FACING, Direction.EAST));
        box(h, Blocks.AIR, 40, 6, 18, 40, 7, 18);
        walk(h, "GmEngCave", new int[][] {{38, 6, 18}, {50, 2, 18}}, new boolean[] {true, true});
    }

    /** No way in: an honest report, in bounded time. */
    @GameTest(template = "floor", batch = "engine_sealed", timeoutTicks = 4000, skyAccess = true)
    public static void sealed(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 8, 24, 6, 12);
        box(h, Blocks.AIR, 21, 2, 9, 23, 4, 11);
        walk(h, "GmEngSealed", new int[][] {{22, 2, 10}}, new boolean[] {false});
    }

    /** #689: the present walk_to in flight against the exact one. */
    @GameTest(template = "floor", batch = "engine_fly", timeoutTicks = 4000, skyAccess = true)
    public static void flight(GameTestHelper h) {
        Bot bot = spawn(h, "GmEngFly", 5.5, 2, 5.5, "creative");
        StringBuilder s = new StringBuilder("[{\"fly\":true}");
        double[][] goals = {{30.5, 6, 20.5}, {8.5, 9, 40.5}, {30.5, 3, 40.5}, {31.5, 8, 41.5}, {55.5, 5, 6.5}};
        List<Vec3> want = new ArrayList<>();
        for (boolean sprint : new boolean[] {false, true}) for (boolean exact : new boolean[] {false, true}) for (double[] g : goals) {
            Vec3 v = h.absoluteVec(new Vec3(g[0], g[1], g[2]));
            want.add(v);
            s.append(String.format(Locale.ROOT, ",{\"walk_to\":[%.2f,%.2f,%.2f],\"sprint\":%b%s},{\"wait\":60},{\"look\":[0,0]}", v.x, v.y, v.z, sprint, exact ? ",\"fly_exact\":true" : ""));
        }
        CompletableFuture<JsonElement> f = act(h, "GmEngFly", s.append("]").toString());
        List<Vec3> rest = new ArrayList<>();
        int[] seen = {0};
        h.onEachTick(() -> {
            if (!bot.online()) return;
            int done = bot.describe(0).toString().split("\"do\":\"wait\"", -1).length - 1;
            if (done > seen[0]) { seen[0] = done; rest.add(bot.player().position()); }
        });
        h.startSequence().thenWaitUntil(() -> {
            if (!f.isDone()) throw new GameTestAssertException("flying");
        }).thenExecute(() -> {
            JsonObject r = f.join().getAsJsonObject();
            LOG.info("[spike] flight results {}", r.get("results"));
            LOG.info("[spike] flight wanted {} rested {}", want, rest);
            now(call(h, "bot.remove", params("{\"name\":\"GmEngFly\"}")));
        }).thenSucceed();
    }

    /** #689: where a placing click goes, by kind of aim. Same bot, same reach, one click per tick. */
    @GameTest(template = "floor", batch = "engine_click", timeoutTicks = 8000, skyAccess = true)
    public static void clicks(GameTestHelper h) {
        String[] kinds = {"far first", "near first", "drifting", "whole numbers", "beyond reach", "own cell"};
        var seq = h.startSequence();
        for (String kind : kinds) {
            CompletableFuture<?>[] f = {null};
            List<BlockPos> cells = new ArrayList<>();
            seq = seq.thenExecute(() -> {
                box(h, Blocks.AIR, 20, 2, 20, 44, 6, 44);
                Bot bot = spawn(h, "GmEngClick", 32.5, 2, 32.5, "creative");
                bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE));
                for (int x = 26; x <= 38; x++) for (int z = 26; z <= 38; z++) {
                    double d = Math.hypot(x - 32, z - 32);
                    boolean in = switch (kind) {
                        case "beyond reach" -> d > 4.9 && d < 7;
                        case "own cell" -> d < 0.5;
                        default -> d > 1.2 && d < 4.2;
                    };
                    if (in) cells.add(new BlockPos(x, 2, z));
                }
                cells.sort(java.util.Comparator.comparingDouble(c -> (kind.equals("near first") ? 1 : -1) * Math.hypot(c.getX() - 32, c.getZ() - 32)));
                StringBuilder s = new StringBuilder("[{\"wait\":5}");
                if (kind.equals("drifting")) s.append(",{\"fly\":true},{\"hold\":[\"forward\",\"sprint\"],\"ticks\":14},{\"wait\":15}");
                java.util.Random r = new java.util.Random(7);
                for (BlockPos c : cells) {
                    Vec3 v = h.absoluteVec(new Vec3(c.getX() + 0.1 + 0.8 * r.nextDouble(), 2, c.getZ() + 0.1 + 0.8 * r.nextDouble()));
                    if (kind.equals("whole numbers")) { BlockPos b = h.absolutePos(c); v = new Vec3(b.getX(), b.getY(), b.getZ()); }
                    s.append(String.format(Locale.ROOT, ",{\"click\":\"use\",\"at\":[%.4f,%.4f,%.4f]},{\"wait\":1}", v.x, v.y, v.z));
                }
                f[0] = act(h, "GmEngClick", s.append("]").toString());
            }).thenWaitUntil(() -> {
                if (f[0] == null || !f[0].isDone()) throw new GameTestAssertException("clicking");
            }).thenExecute(() -> {
                JsonObject r = ((JsonElement) f[0].join()).getAsJsonObject();
                int asked = 0, there = 0;
                java.util.Map<String, Integer> why = new java.util.TreeMap<>();
                for (JsonElement e : r.getAsJsonArray("results")) {
                    JsonObject o = e.getAsJsonObject();
                    if (!o.get("do").getAsString().equals("click_use")) continue;
                    BlockPos want = h.absolutePos(cells.get(asked++));
                    String got;
                    if (!o.get("target").isJsonObject()) got = o.get("target").getAsString();
                    else {
                        JsonObject t = o.getAsJsonObject("target");
                        var a = t.getAsJsonArray("pos");
                        BlockPos hit = new BlockPos(a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt());
                        boolean aimed = hit.equals(want.below()) && t.get("face").getAsString().equals("up");
                        String res = o.has("result") ? o.get("result").getAsString() : "?";
                        got = (aimed ? "aimed face" : hit.equals(want.below()) ? "other face of the block" : "another block in the way") + " " + res.toLowerCase(Locale.ROOT);
                        if (aimed && !res.equalsIgnoreCase("pass") && !res.equalsIgnoreCase("fail")) there++;
                    }
                    why.merge(got, 1, Integer::sum);
                }
                LOG.info("[spike] click {}: {}/{} placed where aimed; {}", kind, there, asked, why);
                now(call(h, "bot.remove", params("{\"name\":\"GmEngClick\"}")));
            }).thenIdle(5);
        }
        seq.thenSucceed();
    }

    /**
     * Chunks: a goal 2000 blocks off, far over chunks that are not loaded, walked for a while, then the cost of 1, 4 and 8 bots. No chunk
     * may load inside a call of the engine or a bot's tick; the detector itself is checked first by a load made on purpose.
     */
    @GameTest(template = "floor", batch = "engine_far", timeoutTicks = 20000, skyAccess = true)
    public static void farGoalLoadsNothing(GameTestHelper h) {
        ua.zentix.almighty.bot.Probe.listen();
        var level = h.getLevel();
        BlockPos o = h.absolutePos(new BlockPos(0, 2, 0));
        ua.zentix.almighty.bot.Probe.reset();
        System.setProperty("engine.control", "true");
        Bot control = spawn(h, "GmEngCtl", 10.5, 2, 5.5, "survival");
        var c = act(h, "GmEngCtl", "[" + to(h, 14, 2, 5, "") + "]");
        var seq = h.startSequence().thenWaitUntil(() -> {
            if (!c.isDone()) throw new GameTestAssertException("control");
        }).thenExecute(() -> {
            System.clearProperty("engine.control");
            LOG.info("[spike] detector control: {}", ua.zentix.almighty.bot.Probe.report());
            check(ua.zentix.almighty.bot.Probe.loadsInEngine > 0, "the detector sees a synchronous load made on purpose");
            now(call(h, "bot.remove", params("{\"name\":\"GmEngCtl\"}")));
        });
        for (int count : new int[] {1, 1, 4, 8}) for (boolean engine : new boolean[] {false, true}) {
            List<CompletableFuture<JsonElement>> runs = new ArrayList<>();
            int[] full = {0, 0};
            seq = seq.thenExecute(() -> {
                for (int i = 0; i < count; i++) spawn(h, "GmEngFar" + i, 10.5, 2, 4.5 + 6 * i, "survival");
            }).thenIdle(60).thenExecute(() -> {
                ua.zentix.almighty.bot.Probe.reset();
                full[0] = unloadedAhead(level, o);
                for (int i = 0; i < count; i++) {
                    String step = "{\"walk_to\":[" + (o.getX() + 2000) + "," + (o.getZ() + 4 + 6 * i) + "],\"sprint\":true,\"max_ticks\":600" + (engine ? ",\"path\":true}" : "}");
                    runs.add(act(h, "GmEngFar" + i, "[" + step + "]"));
                }
            }).thenWaitUntil(() -> {
                for (var f : runs) if (!f.isDone()) throw new GameTestAssertException("walking far");
            }).thenExecute(() -> {
                LOG.info("[spike] far: {} bot(s), {}; unloaded chunks on the line to the goal before {}: {}\n    first bot: {}", count, engine ? "engine" : "straight line (today)", full[0],
                        ua.zentix.almighty.bot.Probe.report(), runs.get(0).join().getAsJsonObject().get("results"));
                check(ua.zentix.almighty.bot.Probe.loadsInEngine == 0 && ua.zentix.almighty.bot.Probe.loadsInBotTick == 0, "loaded in our call: " + ua.zentix.almighty.bot.Probe.lastStack);
                check(full[0] > 50, "the goal lies across unloaded chunks: " + full[0]);
                for (int i = 0; i < count; i++) now(call(h, "bot.remove", params("{\"name\":\"GmEngFar" + i + "\"}")));
            }).thenIdle(20);
        }
        seq.thenSucceed();
    }

    private static int unloadedAhead(net.minecraft.server.level.ServerLevel level, BlockPos o) {
        int n = 0;
        for (int x = 0; x <= 2000; x += 16) if (level.getChunkSource().getChunkNow(o.getX() + x >> 4, o.getZ() >> 4) == null) n++;
        return n;
    }

    /** A bot follows another "player" (here a second bot) round a wall, over the hill and into the house. */
    @GameTest(template = "floor", batch = "engine_follow", timeoutTicks = 4000, skyAccess = true)
    public static void follows(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 15, 2, 4, 15, 4, 16);
        for (int i = 0; i < 6; i++) box(h, Blocks.DIRT, 22 + i, 2, 6, 34 - i, 2 + i, 14);
        house(h, 42, 6);
        spawn(h, "GmEngLead", 10.5, 2, 10.5, "survival");
        spawn(h, "GmEngTail", 6.5, 2, 10.5, "survival");
        String lead = to(h, 20, 2, 10, "") + ",{\"wait\":20}," + to(h, 28, 8, 10, "") + "," + to(h, 45, 2, 9, "") + ",{\"wait\":60}," + to(h, 40, 2, 20, "") + ",{\"wait\":60}";
        act(h, "GmEngLead", "[" + lead + "]");
        var f = act(h, "GmEngTail", "[{\"walk_to\":\"GmEngLead\",\"max_ticks\":440}]");
        h.startSequence().thenWaitUntil(() -> {
            if (!f.isDone()) throw new GameTestAssertException("following");
        }).thenExecute(() -> {
            LOG.info("[spike] follow: {}", f.join().getAsJsonObject().get("results"));
            double d = gm(h).bots().find("GmEngTail").player().distanceTo(gm(h).bots().find("GmEngLead").player());
            for (String n : new String[] {"GmEngLead", "GmEngTail"}) now(call(h, "bot.remove", params("{\"name\":\"" + n + "\"}")));
            check(d < 5, "ends beside the one it follows: " + d);
        }).thenSucceed();
    }

    /** A lake 26 wide and 5 deep, level with its banks. */
    @GameTest(template = "floor", batch = "engine_lake", timeoutTicks = 4000, skyAccess = true)
    public static void lake(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 46, 7, 24);
        box(h, Blocks.WATER, 16, 3, 6, 41, 7, 22);
        walk(h, "GmEngLake", new int[][] {{43, 8, 14}, {13, 8, 10}}, new boolean[] {true, true}, 14.5, 8, 14.5);
    }
}
