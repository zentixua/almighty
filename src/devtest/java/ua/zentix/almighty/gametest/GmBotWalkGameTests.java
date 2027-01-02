package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.stats.Stats;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.pathing.goals.Goal;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.pathing.precompute.Ternary;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.Claims;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * {@code walk_to} on foot (#740): the way a player would take, and an honest reason where there is none. Every walk here
 * also checks that nothing hurt the bot and that no chunk was loaded inside a call of the engine or a bot's tick
 * ({@link ChunkLoads}; its own check is {@link #farGoalLoadsNothing}). Times are logged, never asserted.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotWalkGameTests {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();

    private GmBotWalkGameTests() {}

    static void box(GameTestHelper h, Block b, int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) h.setBlock(new BlockPos(x, y, z), b);
    }

    static void door(GameTestHelper h, Block door, int x, int y, int z, Direction facing) {
        BlockState s = door.defaultBlockState().setValue(DoorBlock.FACING, facing);
        h.setBlock(new BlockPos(x, y, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
        h.setBlock(new BlockPos(x, y + 1, z), s.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
    }

    /** A 7x7 house, one closed door in the west wall. */
    static void house(GameTestHelper h, Block door, int x, int z) {
        box(h, Blocks.OAK_PLANKS, x, 2, z, x + 6, 5, z + 6);
        box(h, Blocks.AIR, x + 1, 2, z + 1, x + 5, 4, z + 5);
        door(h, door, x, 2, z + 3, Direction.EAST);
    }

    /** A hill of one-block steps, eight high at its middle (28, 10). */
    static void hill(GameTestHelper h) {
        for (int i = 0; i < 6; i++) box(h, Blocks.DIRT, 22 + i, 2, 6, 34 - i, 2 + i, 14);
    }

    /** A bot whose ways are searched for on a thread of their own: every tick waits for them, as empty ticks would not. */
    static Bot spawn(GameTestHelper h, String name, double x, double y, double z, String mode) {
        h.onEachTick(Lookout::awaitSearches);
        Vec3 v = h.absoluteVec(new Vec3(x, y, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"%s\"}", name, pos(v), mode)));
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    static void leave(GameTestHelper h, String name) {
        now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    static String pos(Vec3 v) {
        return String.format(Locale.ROOT, "[%.3f,%.3f,%.3f]", v.x, v.y, v.z);
    }

    static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String actions) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":[%s],\"wait\":50}", name, actions));
    }

    /** The step for a block, by whole numbers. */
    static String to(GameTestHelper h, int x, int y, int z, String more) {
        BlockPos p = h.absolutePos(new BlockPos(x, y, z));
        return "{\"walk_to\":[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]" + more + "}";
    }

    /** The step for a point. */
    static String at(GameTestHelper h, double x, double y, double z, String more) {
        return "{\"walk_to\":" + pos(h.absoluteVec(new Vec3(x, y, z))) + more + "}";
    }

    static JsonArray results(CompletableFuture<JsonElement> f, Bot bot) {
        if (!f.isDone()) throw new GameTestAssertException("still walking, at " + (bot.online() ? bot.player().position() : "left"));
        return GmGameTests.steps(f.join().getAsJsonObject());
    }

    static JsonObject last(JsonArray results) {
        return results.get(results.size() - 1).getAsJsonObject();
    }

    static void arrived(JsonArray results) {
        for (JsonElement e : results) if (e.getAsJsonObject().has("reached")) check(e.getAsJsonObject().get("reached").getAsBoolean(), "arrives: " + results);
    }

    static void ended(JsonArray results, String reason) {
        JsonObject r = last(results);
        check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().contains(reason), "says \"" + reason + "\": " + results);
    }

    /** Wait for the program, remove the bot, then check it: unhurt, nothing loaded, and {@code then}. */
    static GameTestSequence walked(GameTestHelper h, GameTestSequence seq, String what, Bot bot, CompletableFuture<JsonElement> f, Consumer<JsonArray> then) {
        ChunkLoads.reset();
        float[] low = {20};
        h.onEachTick(() -> {
            if (bot.online()) low[0] = Math.min(low[0], bot.player().getHealth());
        });
        return seq.thenWaitUntil(() -> results(f, bot)).thenExecute(() -> {
            JsonArray r = results(f, bot);
            LOG.info("Almighty #740 {}: lowest health {}, at {}: {}", what, low[0], bot.player().position(), r);
            try {
                then.accept(r);
            } finally {
                leave(h, bot.name());
            }
            check(low[0] >= 20, "nothing hurts it: " + low[0]);
            ChunkLoads.none();
        });
    }

    static void walk(GameTestHelper h, String what, Bot bot, String actions, Consumer<JsonArray> then) {
        walked(h, h.startSequence(), what, bot, act(h, bot.name(), actions), then).thenSucceed();
    }

    /** Round a wall three high, up a hill, through a closed door into a house, out again; walking and sprinting. */
    @GameTest(template = "field", batch = "gm_bot_walk_course", timeoutTicks = 6000, skyAccess = true)
    public static void roundAWallOverAHillThroughADoor(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 15, 2, 4, 15, 4, 16);
        hill(h);
        house(h, Blocks.OAK_DOOR, 42, 6);
        Bot bot = spawn(h, "GmWalkCourse", 10.5, 2, 10.5, "survival");
        String steps = to(h, 20, 2, 10, "") + "," + to(h, 28, 8, 10, "") + "," + to(h, 45, 2, 9, "") + "," + to(h, 40, 2, 20, "");
        String run = ",\"sprint\":true";
        // A key an earlier step left down does not get in the way.
        walk(h, "course", bot, "{\"hold\":\"sneak\"}," + steps + "," + to(h, 45, 2, 9, run) + "," + to(h, 28, 8, 10, run) + "," + to(h, 10, 2, 10, run), GmBotWalkGameTests::arrived);
    }

    /**
     * {@code follow}: after someone round the wall, over the hill and into the house, beside them until {@code max_ticks};
     * and one {@code walk_to} them without it ends once they are reached, though they walked on meanwhile.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_follow", timeoutTicks = 6000, skyAccess = true)
    public static void followsAndCatchesUp(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 15, 2, 4, 15, 4, 16);
        hill(h);
        house(h, Blocks.OAK_DOOR, 42, 6);
        Bot lead = spawn(h, "GmWalkLead", 12.5, 2, 10.5, "survival"), friend = spawn(h, "GmWalkFriend", 8.5, 2, 10.5, "survival"), late = spawn(h, "GmWalkLate", 8.5, 2, 14.5, "survival");
        act(h, "GmWalkLead", "{\"wait\":10}," + to(h, 20, 2, 10, "") + "," + to(h, 28, 8, 10, "") + "," + to(h, 45, 2, 9, "") + ",{\"wait\":600}");
        CompletableFuture<JsonElement> met = act(h, "GmWalkLate", "{\"walk_to\":\"GmWalkLead\",\"sprint\":true}");
        double[] most = {0};
        int[] ticks = {0};
        h.onEachTick(() -> {
            if (ticks[0]++ > 60 && lead.online() && friend.online()) most[0] = Math.max(most[0], lead.player().distanceTo(friend.player()));
        });
        walk(h, "follow", friend, "{\"walk_to\":\"GmWalkLead\",\"follow\":true,\"sprint\":true,\"max_ticks\":700}", r -> {
            arrived(r);
            check(last(r).get("ticks").getAsInt() == 700, "stays until max_ticks: " + r);
            LOG.info("Almighty #740 follow: farthest behind {}", most[0]);
            check(most[0] < 12, "keeps up: " + most[0]);
            Vec3 door = h.absoluteVec(new Vec3(42, 2, 6));
            check(lead.player().getX() > door.x && friend.player().getX() > door.x - 2, "both came to the house: " + lead.player().position() + ", " + friend.player().position());
            JsonArray caught = results(met, late);
            arrived(caught);
            check(last(caught).get("ticks").getAsInt() < 600, "ends when it is there: " + caught);
            leave(h, "GmWalkLate");
            leave(h, "GmWalkLead");
        });
    }

    /**
     * Behind someone who walks 130 blocks without a stop: a sprinting bot catches up, and one that follows stays close and
     * on the move.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_chase", timeoutTicks = 6000, skyAccess = true)
    public static void afterSomeoneWhoNeverStops(GameTestHelper h) {
        box(h, Blocks.AIR, 64, 0, 0, 66, 14, 64);
        Bot lead = spawn(h, "GmWalkAhead", 20.5, 2, 10.5, "survival"), friend = spawn(h, "GmWalkBehind", 8.5, 2, 10.5, "survival"), late = spawn(h, "GmWalkCatch", 8.5, 2, 14.5, "survival");
        CompletableFuture<JsonElement> way = act(h, "GmWalkAhead", "{\"wait\":10},{\"walk_to\":[" + h.absolutePos(new BlockPos(150, 2, 10)).getX() + "," + h.absolutePos(new BlockPos(150, 2, 10)).getZ() + "]}");
        CompletableFuture<JsonElement> met = act(h, "GmWalkCatch", "{\"walk_to\":\"GmWalkAhead\",\"sprint\":true}");
        int[] n = {0, 0, 0, 0};
        double[] most = {0};
        Vec3[] was = {null};
        h.onEachTick(() -> {
            if (!lead.online() || !friend.online() || way.isDone()) return;
            if (met.isDone() && n[3] == 0) n[3] = n[0];
            Vec3 at = friend.player().position();
            if (++n[0] > 200) {
                n[1]++;
                most[0] = Math.max(most[0], at.distanceTo(lead.player().position()));
                if (at.distanceTo(was[0]) < 0.05) n[2]++;
            }
            was[0] = at;
        });
        walk(h, "chase", friend, "{\"walk_to\":\"GmWalkAhead\",\"follow\":true,\"sprint\":true,\"max_ticks\":900}", r -> {
            LOG.info("Almighty #740 chase: {} ticks, caught after {}, then at most {} behind, still in {} of {}; the other: {}", n[0], n[3], most[0], n[2], n[1], met.isDone() ? met.join() : late.player().position());
            arrived(r);
            arrived(results(way, lead));
            arrived(results(met, late));
            check(n[3] > 0 && n[1] > 200, "caught while they walked: " + n[3] + " of " + n[0]);
            check(most[0] < 8, "stays close: " + most[0]);
            leave(h, "GmWalkCatch");
            leave(h, "GmWalkAhead");
        });
    }

    /** A follower does not hold up whom it follows: in a passage one wide it stands where they must land, and steps back. */
    @GameTest(template = "field", batch = "gm_bot_walk_way", timeoutTicks = 3000, skyAccess = true)
    public static void makesWay(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 10, 2, 9, 44, 8, 11);
        box(h, Blocks.AIR, 11, 2, 10, 44, 8, 10);
        for (int i = 0; i < 3; i++) box(h, Blocks.STONE_BRICKS, 16 + 3 * i, 2, 10, 44, 2 + i, 10);
        Bot lead = spawn(h, "GmWalkFirst", 14.5, 2, 10.5, "survival"), friend = spawn(h, "GmWalkBefore", 16.6, 3, 10.5, "survival");
        act(h, "GmWalkBefore", "{\"walk_to\":\"GmWalkFirst\",\"follow\":true,\"max_ticks\":3000}");
        walk(h, "way", lead, "{\"wait\":30}," + to(h, 36, 5, 10, ""), r -> {
            leave(h, "GmWalkBefore");
            arrived(r);
            check(last(r).get("ticks").getAsInt() < 300, "not held up: " + r);
        });
    }

    /** Beside someone who swims, in shallow and in deep water, it stays afloat; a diver is met at the surface. */
    @GameTest(template = "field", batch = "gm_bot_walk_swim", timeoutTicks = 6000, skyAccess = true)
    public static void staysAfloatBesideASwimmer(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 46, 9, 24);
        box(h, Blocks.WATER, 16, 8, 6, 26, 9, 22);
        box(h, Blocks.WATER, 32, 3, 6, 42, 9, 22);
        Bot shallow = spawn(h, "GmWalkSwim1", 22.5, 9, 14.5, "survival"), deep = spawn(h, "GmWalkSwim2", 38.5, 9, 14.5, "survival"), diver = spawn(h, "GmWalkDiver", 38.5, 3, 20.5, "creative");
        for (String name : List.of("GmWalkSwim1", "GmWalkSwim2")) act(h, name, "{\"hold\":\"jump\"}");
        String steps = "{\"wait\":20},{\"walk_to\":\"GmWalkSwim1\",\"follow\":true,\"max_ticks\":700},{\"walk_to\":\"GmWalkSwim2\",\"follow\":true,\"max_ticks\":700},{\"walk_to\":\"GmWalkDiver\"}";
        walk(h, "swim", spawn(h, "GmWalkSwim", 13.5, 10, 14.5, "survival"), steps, r -> {
            for (int i = 1; i <= 2; i++) check(r.get(i).getAsJsonObject().get("reached").getAsBoolean(), "with the swimmer: " + r);
            ended(r, "right above them");
            check(shallow.online() && deep.online() && diver.online(), "all there");
            for (String name : List.of("GmWalkSwim1", "GmWalkSwim2", "GmWalkDiver")) leave(h, name);
        });
    }

    /**
     * "Bot, follow me" from a second player: a bot spawned for one person walks after another one the same agent talks to
     * (#577: driving is not owning), and may still be removed only by whom it is for; another agent does not send it anywhere.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_owner", timeoutTicks = 4000, skyAccess = true)
    public static void followsWhoeverAsks(GameTestHelper h) throws Exception {
        h.onEachTick(Lookout::awaitSearches);
        var gm = gm(h);
        var before = gm.policies().current();
        var server = h.getLevel().getServer();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\""));
        ServerPlayer ann = GmGameTests.player(h, "walk-ann", java.util.UUID.randomUUID()), ben = GmGameTests.player(h, "walk-ben", java.util.UUID.randomUUID());
        Vec3 at = h.absoluteVec(new Vec3(30.5, 2, 10.5)), away = h.absoluteVec(new Vec3(5.5, 2, 20.5));
        ben.teleportTo(at.x, at.y, at.z);
        ann.teleportTo(away.x, away.y, away.z);
        ua.zentix.almighty.policy.Nodes.refresh(server);
        String forAnn = GmDecideGameTests.ticket(h, gm, ann, "a bot please"), forBen = GmDecideGameTests.ticket(h, gm, ben, "bot, follow me");
        var agents = Agents.of(Map.of("gm", "g".repeat(32), "gm-other", "o".repeat(32)));
        Caller agent = new Caller(agents.get("gm"), "test"), other = new Caller(agents.get("gm-other"), "test");
        var spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"for\":\"%s\",\"name\":\"GmWalkAnns\",\"pos\":%s,\"gamemode\":\"survival\"}", forAnn, pos(h.absoluteVec(new Vec3(8.5, 2, 10.5)))));
        String follow = "\"name\":\"GmWalkAnns\",\"actions\":[{\"walk_to\":\"walk-ben\",\"follow\":true,\"max_ticks\":400}],\"wait\":50}";
        List<CompletableFuture<JsonElement>> run = new ArrayList<>();
        h.startSequence().thenWaitUntil(() -> check(spawned.isDone(), "spawned")).thenExecute(() -> {
            now(spawned);
            check(ann.getUUID().equals(gm.bots().find("GmWalkAnns").spawnedFor), "the bot is Ann's");
            try {
                run.add(gm.dispatch().invoke(agent, "bot.act", params("{\"for\":\"" + forBen + "\"," + follow)));
                check(refusal(gm.dispatch().invoke(other, "bot.act", params("{" + follow))).contains("bots.admin"), "another agent's bot");
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                check(e.getMessage().contains("bots.admin"), "another agent's bot: " + e.getMessage());
            }
        }).thenWaitUntil(() -> results(run.get(0), gm.bots().find("GmWalkAnns"))).thenExecute(() -> {
            try {
                arrived(results(run.get(0), gm.bots().find("GmWalkAnns")));
                check(gm.bots().find("GmWalkAnns").player().distanceTo(ben) < 5, "with Ben");
                var e = GmDecideGameTests.refused(gm, "bot.remove", params("{\"for\":\"%s\",\"name\":\"GmWalkAnns\"}", forBen));
                check(e.getMessage().contains("undo.any"), "still Ann's: " + e.getMessage());
            } finally {
                gm.policies().set(before);
                leave(h, "GmWalkAnns");
                for (ServerPlayer p : List.of(ann, ben)) server.getPlayerList().remove(p);
            }
        }).thenSucceed();
    }

    private static String refusal(CompletableFuture<JsonElement> f) {
        try {
            return "answered: " + f.join();
        } catch (java.util.concurrent.CompletionException e) {
            return String.valueOf(e.getCause().getMessage());
        }
    }

    /** Whoever is followed may leave the dimension or the server: the step ends with that. A creature is named by its UUID. */
    @GameTest(template = "field", batch = "gm_bot_walk_gone", timeoutTicks = 40000, skyAccess = true)
    public static void theyLeave(GameTestHelper h) {
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        for (int cx = -4; cx <= 4; cx++) for (int cz = -4; cz <= 4; cz++) nether.getChunk(cx, cz);
        Bot bot = spawn(h, "GmWalkStays", 10.5, 2, 10.5, "survival");
        spawn(h, "GmWalkGoes", 20.5, 2, 10.5, "creative");
        var stand = h.spawn(Gt.ARMOR_STAND, new BlockPos(14, 2, 14));
        String follow = "{\"walk_to\":\"GmWalkGoes\",\"follow\":true,\"max_ticks\":12000}";
        CompletableFuture<JsonElement> first = act(h, "GmWalkStays", "{\"walk_to\":\"" + stand.getStringUUID() + "\"}," + follow);
        List<CompletableFuture<JsonElement>> second = new ArrayList<>();
        var seq = h.startSequence().thenIdle(200).thenExecute(() -> now(call(h, "command", params("{\"commands\":[\"execute in minecraft:the_nether run tp GmWalkGoes 0 200 0\"]}"))))
                .thenWaitUntil(() -> results(first, bot)).thenExecute(() -> {
                    JsonArray r = results(first, bot);
                    check(r.get(0).getAsJsonObject().get("reached").getAsBoolean(), "at the armor stand: " + r);
                    ended(r, "another dimension");
                    leave(h, "GmWalkGoes");
                    spawn(h, "GmWalkGoes", 20.5, 2, 10.5, "creative");
                    second.add(act(h, "GmWalkStays", follow));
                }).thenIdle(100).thenExecute(() -> leave(h, "GmWalkGoes"))
                .thenWaitUntil(() -> results(second.get(0), bot)).thenExecute(() -> {
                    JsonArray r = results(second.get(0), bot);
                    leave(h, "GmWalkStays");
                    ended(r, "is online");
                });
        seq.thenSucceed();
    }

    /** Someone who is not there, the bot itself, someone in the air, someone behind walls: each ends with its reason. */
    @GameTest(template = "field", batch = "gm_bot_walk_whom", timeoutTicks = 4000, skyAccess = true)
    public static void sayWhyNobodyIsReached(GameTestHelper h) {
        Bot flier = spawn(h, "GmWalkFlier", 30.5, 9, 10.5, "creative"), inside = spawn(h, "GmWalkInside", 20.5, 2, 20.5, "survival");
        box(h, Blocks.STONE_BRICKS, 19, 2, 19, 21, 5, 21);
        box(h, Blocks.AIR, 20, 2, 20, 20, 4, 20);
        flier.player().getAbilities().flying = true;
        Bot bot = spawn(h, "GmWalkWhom", 10.5, 2, 10.5, "survival");
        String steps = "{\"walk_to\":\"GmNobody\"},{\"walk_to\":\"GmWalkWhom\"},{\"walk_to\":\"GmWalkFlier\"},{\"walk_to\":\"GmWalkInside\"},"
                + "{\"walk_to\":\"GmWalkInside\",\"follow\":true,\"max_ticks\":2000}";
        walk(h, "whom", bot, steps, r -> {
            String[] why = {"is online", "the bot itself", "right below them", "no way found", "no way found"};
            for (int i = 0; i < why.length; i++) {
                JsonObject step = r.get(i).getAsJsonObject();
                check(!step.get("reached").getAsBoolean() && step.get("reason").getAsString().contains(why[i]), why[i] + ": " + r);
            }
            check(inside.online(), "still inside");
            check(!r.get(0).getAsJsonObject().has("distance_left"), "no distance to nobody");
            leave(h, "GmWalkInside");
            leave(h, "GmWalkFlier");
        });
    }

    /** A bent tunnel two high, stairs, a channel of water three wide and two deep, and a ladder down. */
    @GameTest(template = "field", batch = "gm_bot_walk_cave", timeoutTicks = 4000, skyAccess = true)
    public static void stairsWaterAndALadder(GameTestHelper h) {
        box(h, Blocks.STONE, 14, 2, 4, 40, 9, 24);
        box(h, Blocks.AIR, 14, 2, 10, 20, 3, 10);
        box(h, Blocks.AIR, 20, 2, 10, 20, 3, 18);
        for (int i = 0; i < 4; i++) {
            box(h, Blocks.AIR, 21 + i, 2 + i, 18, 21 + i, 5 + i, 18);
            h.setBlock(new BlockPos(21 + i, 2 + i, 18), Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
        }
        box(h, Blocks.AIR, 25, 6, 18, 39, 7, 18);
        box(h, Blocks.WATER, 29, 4, 18, 31, 5, 18);
        for (int y = 2; y <= 9; y++) h.setBlock(new BlockPos(41, y, 18), Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        // The tunnel's mouth; the two rungs before it lose their wall and drop.
        box(h, Blocks.AIR, 40, 6, 18, 40, 7, 18);
        walk(h, "cave", spawn(h, "GmWalkCave", 10.5, 2, 10.5, "survival"), to(h, 38, 6, 18, "") + "," + to(h, 50, 2, 18, ""), GmBotWalkGameTests::arrived);
    }

    /** A lake 26 wide and 5 deep, level with its banks, there and back. */
    @GameTest(template = "field", batch = "gm_bot_walk_lake", timeoutTicks = 4000, skyAccess = true)
    public static void overALake(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 46, 7, 24);
        box(h, Blocks.WATER, 16, 3, 6, 41, 7, 22);
        walk(h, "lake", spawn(h, "GmWalkLake", 14.5, 8, 14.5, "survival"), to(h, 43, 8, 14, "") + "," + to(h, 13, 8, 10, ""), GmBotWalkGameTests::arrived);
    }

    /**
     * The goal is near, so a copy of the 25 columns around is searched first, but the only way there leads round the end of
     * a wall outside of them: it is searched for again with all 121 (#763).
     */
    @GameTest(template = "field", batch = "gm_bot_walk_outside", timeoutTicks = 6000, skyAccess = true)
    public static void aWayThatLeavesTheSmallCopy(GameTestHelper h) {
        // Its end lies more than two chunks and a part of one from the bot.
        box(h, Blocks.STONE_BRICKS, 15, 2, -2, 15, 4, 58);
        walk(h, "outside", spawn(h, "GmWalkOutside", 10.5, 2, 4.5, "survival"), to(h, 20, 2, 4, ",\"sprint\":true"), r -> {
            arrived(r);
            check(last(r).get("ticks").getAsInt() > 300, "round the end of the wall: " + r);
        });
    }

    /** No way in: a sealed box, and a house whose only door is iron (a hand does not open it). */
    @GameTest(template = "field", batch = "gm_bot_walk_sealed", timeoutTicks = 4000, skyAccess = true)
    public static void noWaySaysSo(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 8, 24, 6, 12);
        box(h, Blocks.AIR, 21, 2, 9, 23, 4, 11);
        house(h, Blocks.IRON_DOOR, 42, 6);
        walk(h, "sealed", spawn(h, "GmWalkSealed", 10.5, 2, 10.5, "survival"), to(h, 22, 2, 10, "") + "," + to(h, 45, 2, 9, ""), r -> {
            for (int i = 0; i < 2; i++) {
                JsonObject o = r.get(i).getAsJsonObject();
                check(!o.get("reached").getAsBoolean() && o.get("reason").getAsString().equals("no way found"), "goal " + i + ": " + r);
            }
        });
    }

    /** Something the engine takes for free but the body does not pass (rungs with no wall behind them): said, not tried for ever. */
    @GameTest(template = "field", batch = "gm_bot_walk_stuck", timeoutTicks = 4000, skyAccess = true)
    public static void stuckSaysSo(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 8, 24, 6, 12);
        box(h, Blocks.AIR, 21, 2, 9, 23, 4, 11);
        box(h, Blocks.AIR, 20, 2, 10, 20, 3, 10);
        for (int y = 2; y <= 3; y++) h.getLevel().setBlock(h.absolutePos(new BlockPos(20, y, 10)),
                Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        walk(h, "stuck", spawn(h, "GmWalkStuck", 10.5, 2, 10.5, "survival"), to(h, 22, 2, 10, ""), r -> ended(r, "stuck"));
    }

    /** From the bottom of water 16 deep the bot rises first, before its air is short. */
    @GameTest(template = "field", batch = "gm_bot_walk_deep", timeoutTicks = 4000, skyAccess = true)
    public static void upFromDeepWater(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 26, 18, 18);
        box(h, Blocks.WATER, 14, 3, 6, 24, 18, 16);
        walk(h, "deep", spawn(h, "GmWalkDeep", 19.5, 3, 11.5, "survival"), "{\"wait\":5}," + to(h, 25, 19, 11, ""), r -> {
            box(h, Blocks.AIR, 12, 2, 4, 26, 18, 18);
            arrived(r);
        });
    }

    /** Magma on the floor of a lake pulls a swimmer down faster than it rises: it swims out sideways. */
    @GameTest(template = "field", batch = "gm_bot_walk_pulled", timeoutTicks = 4000, skyAccess = true)
    public static void outOfAWhirlpool(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 36, 13, 24);
        box(h, Blocks.WATER, 16, 4, 6, 32, 13, 22);
        for (int x = 19; x <= 21; x++) for (int z = 13; z <= 15; z++) h.setBlock(new BlockPos(x, 3, z), Blocks.MAGMA_BLOCK);
        for (int x = 19; x <= 21; x++) for (int z = 13; z <= 15; z++) for (int y = 4; y <= 13; y++) {
            h.setBlock(new BlockPos(x, y, z), Blocks.BUBBLE_COLUMN.defaultBlockState().setValue(net.minecraft.world.level.block.BubbleColumnBlock.DRAG_DOWN, true));
        }
        walk(h, "whirlpool", spawn(h, "GmWalkPulled", 20.5, 11, 14.5, "survival"), to(h, 14, 14, 14, ""), GmBotWalkGameTests::arrived);
    }

    /** From under a ledge the bot comes up beside it. */
    @GameTest(template = "field", batch = "gm_bot_walk_ledge", timeoutTicks = 4000, skyAccess = true)
    public static void fromUnderALedge(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 36, 13, 24);
        box(h, Blocks.WATER, 16, 4, 6, 32, 13, 22);
        box(h, Blocks.STONE, 27, 11, 6, 32, 11, 22);
        walk(h, "ledge", spawn(h, "GmWalkLedge", 28.5, 9, 14.5, "survival"), "{\"wait\":5}," + to(h, 14, 14, 14, ""), GmBotWalkGameTests::arrived);
    }

    /** Under a roof there is no way up, and no paths under water: said while the bot still has air. */
    @GameTest(template = "field", batch = "gm_bot_walk_roof", timeoutTicks = 4000, skyAccess = true)
    public static void underARoofedWaterSaysSo(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 4, 30, 9, 14);
        box(h, Blocks.WATER, 14, 3, 6, 20, 7, 12);
        walk(h, "roofed", spawn(h, "GmWalkRoof", 17.5, 3, 9.5, "survival"), "{\"wait\":5}," + to(h, 29, 10, 9, ""), r -> {
            ended(r, "under water with no way up");
            check(last(r).get("ticks").getAsInt() <= 100, "soon: " + r);
        });
    }

    /** A paused scope lifts the keys; the walk goes on once it is resumed. Its ticks do not wait for the search: the way comes late here. */
    @GameTest(template = "field", batch = "gm_bot_walk_pause", timeoutTicks = 4000, skyAccess = true)
    public static void walksOnAfterAPause(GameTestHelper h) throws Exception {
        Caller who = new Caller(Agents.of(Map.of("gm-walk", "p".repeat(32), "gm", "g".repeat(32))).get("gm-walk"), "test");
        invoke(h, who, "scope.open", "{\"name\":\"walk\"}");
        invoke(h, who, "bot.spawn", params("{\"name\":\"GmWalkPause\",\"pos\":%s,\"gamemode\":\"survival\"}", pos(h.absoluteVec(new Vec3(5.5, 2, 10.5)))).toString());
        Bot bot = gm(h).bots().find("GmWalkPause");
        var f = gm(h).dispatch().invoke(who, "bot.act", params("{\"name\":\"GmWalkPause\",\"actions\":[%s],\"wait\":50}", to(h, 45, 2, 10, "")));
        double[] x = new double[3];
        // Its path is searched in real time, which a busy machine's ticks do not wait for.
        var seq = h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(bot.player().getX() > h.absoluteVec(new Vec3(7, 2, 10)).x, "it walks before the pause"))
                .thenExecute(() -> invoke(h, who, "scope.pause", "{\"name\":\"walk\"}")).thenIdle(20).thenExecute(() -> x[0] = bot.player().getX()).thenIdle(20).thenExecute(() -> {
            x[1] = bot.player().getX();
            invoke(h, who, "scope.resume", "{\"name\":\"walk\"}");
        }).thenIdle(10).thenExecute(() -> {
            x[2] = bot.player().getX();
            check(Math.abs(x[1] - x[0]) < 0.01, "it stands while paused");
            check(x[2] > x[1] + 0.3, "it walks within 10 ticks of the resume: " + x[1] + " -> " + x[2]);
        });
        walked(h, seq, "pause", bot, f, GmBotWalkGameTests::arrived).thenExecute(() -> invoke(h, who, "scope.stop", "{\"name\":\"walk\"}")).thenSucceed();
    }

    private static JsonElement invoke(GameTestHelper h, Caller who, String method, String json) {
        try {
            return now(gm(h).dispatch().invoke(who, method, params("%s", json)));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /**
     * A door in a claim where the subject may not build: one click, then the end with the claim's reason and the door's
     * place; it does not look for another way. The same door opens once the claim is gone.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_claimed", timeoutTicks = 4000, skyAccess = true)
    public static void aRefusedDoorEndsTheWalk(GameTestHelper h) throws Exception {
        h.onEachTick(Lookout::awaitSearches);
        house(h, Blocks.OAK_DOOR, 42, 6);
        int[] asked = {0};
        BlockPos door = h.absolutePos(new BlockPos(42, 2, 9));
        Claims.Source claim = new Claims.Source() {
            public String name() {
                return "test claims";
            }

            public boolean mayBuild(java.util.UUID player, ServerLevel level, int cx, int cz) {
                asked[0]++;
                return false;
            }
        };
        Policy before = gm(h).policies().current();
        Caller agent = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        gm(h).policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"));
        invoke(h, agent, "bot.spawn", params("{\"name\":\"GmWalkDoor\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}", pos(h.absoluteVec(new Vec3(35.5, 2, 9.5)))).toString());
        Claims.testSource(claim);
        Bot bot = gm(h).bots().find("GmWalkDoor");
        String step = to(h, 45, 2, 9, "");
        var f = gm(h).dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmWalkDoor\",\"actions\":[%s],\"wait\":50}", step));
        List<CompletableFuture<JsonElement>> again = new ArrayList<>();
        var seq = h.startSequence().thenWaitUntil(() -> results(f, bot)).thenExecute(() -> {
            Claims.testSource(null);
            JsonArray r = results(f, bot);
            LOG.info("Almighty #740 refused door: claim asked {} times: {}", asked[0], r);
            ended(r, "stays closed: ");
            ended(r, "test claims");
            String why = last(r).get("reason").getAsString();
            check(why.contains(door.getX() + " " + door.getY() + " " + door.getZ()) || why.contains(door.getX() + " " + (door.getY() + 1) + " " + door.getZ()), "names the door: " + why);
            check(asked[0] >= 1 && asked[0] <= 2, "at most two clicks: " + asked[0]);
            try {
                again.add(gm(h).dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmWalkDoor\",\"actions\":[%s],\"wait\":50}", step)));
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException(e.getMessage());
            }
        }).thenWaitUntil(() -> results(again.get(0), bot)).thenExecute(() -> {
            gm(h).policies().set(before);
            JsonArray r = results(again.get(0), bot);
            leave(h, "GmWalkDoor");
            arrived(r);
        });
        seq.thenSucceed();
    }

    /**
     * What the engine walks through is no higher than a step, whatever its class says; ladders and scaffolding are
     * climbed, doors and gates that a hand opens are opened.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_shapes", timeoutTicks = 100)
    public static void nothingSolidCountsAsFree(GameTestHelper h) {
        Map<String, Double> bad = new TreeMap<>();
        for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
            if (MovementHelper.canWalkThroughBlockState(state) != Ternary.YES) continue;
            if (state.getBlock() instanceof LadderBlock || state.getBlock() instanceof ScaffoldingBlock) continue;
            if (state.getBlock() instanceof FenceGateBlock || state.getBlock() instanceof DoorBlock d && d.type().canOpenByHand()) continue;
            double top = state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).max(Direction.Axis.Y);
            if (top > 0.6) bad.put(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), top);
        }
        check(bad.isEmpty(), "walked through although solid: " + bad);
        // The rule for blocks the engine does not know by class, on vanilla shapes.
        for (Block b : List.of(Blocks.CHEST, Blocks.OAK_FENCE, Blocks.STONE)) check(BlockStateInterface.tall(b.defaultBlockState()), b + " stands in the way");
        for (Block b : List.of(Blocks.AIR, Blocks.STONE_SLAB, Blocks.LADDER, Blocks.SCAFFOLDING)) check(!BlockStateInterface.tall(b.defaultBlockState()), b + " does not");
        // What is stood on: walked over like the floor, only in the middle, not at all.
        for (Block b : LOW.subList(0, 10)) check(MovementHelper.canWalkOnBlockState(b.defaultBlockState()) == Ternary.YES, b + " is ground");
        for (Block b : LOW.subList(13, LOW.size())) {
            check(MovementHelper.canWalkOnBlockState(b.defaultBlockState()) == Ternary.NO && BlockStateInterface.holds(b.defaultBlockState()), b + " holds a body in the middle");
        }
        for (Block b : List.of(Blocks.AIR, Blocks.CAMPFIRE, Blocks.CACTUS, Blocks.OAK_FENCE, Blocks.CAULDRON, Blocks.HONEY_BLOCK, Blocks.BIG_DRIPLEAF, Blocks.IRON_DOOR, Blocks.MOSS_CARPET, Blocks.LADDER)) {
            check(!BlockStateInterface.holds(b.defaultBlockState()), b + " is nothing to stand on");
        }
        check(MovementHelper.canWalkOnBlockState(Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true)) == Ternary.YES, "a slab with water in it is ground");
        check(MovementHelper.canWalkThroughBlockState(Blocks.AIR.defaultBlockState()) == Ternary.YES, "the scan saw free blocks");
        h.succeed();
    }

    /** 26.x has no constant for one colour. */
    private static final Block BED = BuiltInRegistries.BLOCK.stream().filter(BedBlock.class::isInstance).findFirst().orElseThrow();
    /** Not known to the walking core by name; it stands on their collision shape. The last five only hold a body in the middle. */
    private static final List<Block> LOW = List.of(BED, Blocks.STONECUTTER, Blocks.ENCHANTING_TABLE, Blocks.CAKE, Blocks.HOPPER, Blocks.LECTERN, Blocks.ANVIL,
            Blocks.GRINDSTONE, Blocks.SKELETON_SKULL, Blocks.OAK_TRAPDOOR, Blocks.DAYLIGHT_DETECTOR, Blocks.CHEST, Blocks.STONE_SLAB,
            Blocks.LANTERN, Blocks.IRON_BARS, Blocks.END_ROD, Blocks.FLOWER_POT, Blocks.BREWING_STAND);

    /**
     * One low block across a passage one wide, for each block a dead end of its own: the bot goes in over it and out again
     * (#773). What hurts, holds a jump back, is a pit or higher than a jump still closes it.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_low", timeoutTicks = 12000, skyAccess = true)
    public static void overALowBlockInAPassage(GameTestHelper h) {
        List<Block> all = new ArrayList<>(LOW), closed = List.of(Blocks.CAMPFIRE, Blocks.CACTUS, Blocks.OAK_FENCE, Blocks.CAULDRON, Blocks.HONEY_BLOCK);
        all.addAll(closed);
        box(h, Blocks.STONE_BRICKS, 20, 2, 3, 28, 4, 5 + 2 * all.size());
        StringBuilder steps = new StringBuilder("{\"wait\":1}");
        for (int i = 0; i <= all.size(); i++) {
            int z = 4 + 2 * i;
            box(h, Blocks.AIR, 20, 2, z, 27, 4, z);
            if (i < all.size()) h.setBlock(new BlockPos(23, 2, z), all.get(i));
            else {
                // Down on the first, whose top is a jump below the next block's: no step up.
                box(h, Blocks.OAK_TRAPDOOR, 22, 2, z, 23, 2, z);
                h.setBlock(new BlockPos(24, 2, z), Blocks.STONE);
            }
            steps.append(",").append(to(h, 26, 2, z, "")).append(",").append(to(h, 17, 2, z, ""));
        }
        walk(h, "low", spawn(h, "GmWalkLow", 10.5, 2, 10.5, "survival"), steps.toString(), r -> {
            for (int i = 0; i <= all.size(); i++) {
                JsonObject in = r.get(1 + 2 * i).getAsJsonObject(), out = r.get(2 + 2 * i).getAsJsonObject();
                boolean shut = i < all.size() && closed.contains(all.get(i));
                String what = i < all.size() ? all.get(i).toString() : "a dip";
                check(in.get("reached").getAsBoolean() != shut && (!shut || in.get("reason").getAsString().equals("no way found")), what + ": " + in);
                check(out.get("reached").getAsBoolean(), "back from " + what + ": " + out);
            }
        });
    }

    /**
     * A floor of slabs with water in them, level with the ground: walked over and up onto a dry slab like dry ones; a full
     * block there is a step and a half up, which nobody jumps.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_wet", timeoutTicks = 3000, skyAccess = true)
    public static void overSlabsWithWaterInThem(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 9, 28, 5, 13);
        for (int z = 10; z <= 12; z += 2) {
            box(h, Blocks.AIR, 20, 2, z, 27, 5, z);
            for (int x = 21; x <= 24; x++) h.setBlock(new BlockPos(x, 1, z), Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.WATERLOGGED, true));
            h.setBlock(new BlockPos(25, 2, z), z == 10 ? Blocks.STONE_SLAB : Blocks.STONE);
        }
        String steps = to(h, 27, 2, 10, "") + "," + to(h, 17, 2, 10, "") + "," + to(h, 27, 2, 12, "");
        walk(h, "wet", spawn(h, "GmWalkWet", 15.5, 2, 10.5, "survival"), steps, r -> {
            for (int i = 0; i < 2; i++) check(r.get(i).getAsJsonObject().get("reached").getAsBoolean() && r.get(i).getAsJsonObject().get("ticks").getAsInt() < 100, "over the slabs: " + r);
            ended(r, "no way found");
        });
    }

    /** A walled field whose whole floor is low blocks and full ones, at random: across it and back, walking and sprinting. */
    @GameTest(template = "field", batch = "gm_bot_walk_field", timeoutTicks = 8000, skyAccess = true)
    public static void overAFieldOfLowBlocks(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 16, 2, 4, 40, 5, 14);
        box(h, Blocks.AIR, 16, 2, 5, 40, 5, 13);
        var random = new java.util.Random(773);
        for (int x = 18; x <= 38; x++) for (int z = 5; z <= 13; z++) {
            h.setBlock(new BlockPos(x, 2, z), random.nextInt(4) == 0 ? Blocks.STONE : LOW.get(random.nextInt(LOW.size())));
        }
        String run = ",\"sprint\":true";
        String steps = to(h, 44, 2, 6, "") + "," + to(h, 12, 2, 12, "") + "," + to(h, 44, 2, 12, run) + "," + to(h, 12, 2, 6, run);
        walk(h, "field", spawn(h, "GmWalkField", 10.5, 2, 8.5, "survival"), steps, GmBotWalkGameTests::arrived);
    }

    /**
     * The copy a search reads is taken 24 columns a tick, so the search starts at the sixth; and one worker serves all bots:
     * a search cancelled while it waits for its turn never runs.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_worker", timeoutTicks = 2000, skyAccess = true)
    public static void copiesInPartsAndDropsCancelledSearches(GameTestHelper h) {
        Bot bot = spawn(h, "GmWalkWorker", 10.5, 2, 10.5, "survival");
        CountDownLatch free = new CountDownLatch(1);
        AtomicInteger first = new AtomicInteger(), dropped = new AtomicInteger(), last = new AtomicInteger();
        Baritone[] engines = {new Baritone(bot::player), new Baritone(bot::player), new Baritone(bot::player)};
        h.startSequence().thenWaitUntil(() -> check(bot.player().onGround(), "stands")).thenExecute(() -> {
            engines[0].getPathingBehavior().setGoal(new Asked(first, free), false);
            engines[1].getPathingBehavior().setGoal(new Asked(dropped, null), false);
            engines[2].getPathingBehavior().setGoal(new Asked(last, null), false);
            for (Baritone engine : engines) {
                int ticks = 0;
                while (engine.getPathingBehavior().searches() == 0 && ticks < 200) {
                    check(engine.getPathingBehavior().tick() == null, "still searching");
                    ticks++;
                }
                check(ticks == 6, "121 columns, 24 a tick: " + ticks);
            }
            engines[1].getPathingBehavior().cancel();
            free.countDown();
        }).thenWaitUntil(() -> check(last.get() > 0, "the last search runs")).thenExecute(() -> {
            for (Baritone engine : engines) engine.getPathingBehavior().cancel();
            leave(h, "GmWalkWorker");
            check(first.get() > 0 && dropped.get() == 0, "the cancelled one ran: " + dropped.get());
        }).thenSucceed();
    }

    /** A goal nobody reaches that counts how often a search asks it, and may hold the worker up. */
    private record Asked(AtomicInteger times, CountDownLatch hold) implements Goal {
        @Override
        public boolean isInGoal(int x, int y, int z) {
            return false;
        }

        @Override
        public double heuristic(int x, int y, int z) {
            if (!Thread.currentThread().getName().equals("Almighty bot paths")) return 0;
            times.incrementAndGet();
            try {
                if (hold != null) hold.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return 0;
        }
    }

    /** Standing on a block's edge with the middle over the drop: that block is reached, and such a point is walked to. */
    @GameTest(template = "field", batch = "gm_bot_walk_edge", timeoutTicks = 2000, skyAccess = true)
    public static void standsOnAnEdge(GameTestHelper h) {
        box(h, Blocks.STONE, 20, 2, 10, 25, 5, 10);
        Bot bot = spawn(h, "GmWalkEdge", 26.1, 6, 10.5, "survival");
        walk(h, "edge", bot, "{\"wait\":5}," + to(h, 25, 6, 10, "") + "," + to(h, 21, 6, 10, "") + "," + at(h, 26.1, 6, 10.5, ",\"within\":0.1") + ",{\"wait\":10}", r -> {
            arrived(r);
            check(Math.abs(bot.player().getY() - h.absoluteVec(new Vec3(0, 6, 0)).y) < 0.01, "still up there: " + bot.player().position());
        });
    }

    /** {@code within} from 1 up is the real distance, not whole blocks. */
    @GameTest(template = "field", batch = "gm_bot_walk_radius", timeoutTicks = 2000, skyAccess = true)
    public static void withinIsTheRealDistance(GameTestHelper h) {
        double[] radius = {1, 1.9, 4};
        StringBuilder steps = new StringBuilder();
        for (int i = 0; i < 3; i++) steps.append(i == 0 ? "" : ",").append(at(h, i % 2 == 0 ? 30.1 : 12.9, 2, 14.9, ",\"within\":" + radius[i]));
        walk(h, "radius", spawn(h, "GmWalkRadius", 10.5, 2, 10.5, "survival"), steps.toString(), r -> {
            arrived(r);
            for (int i = 0; i < 3; i++) check(r.get(i).getAsJsonObject().get("distance_left").getAsDouble() <= radius[i] + 0.01, "within " + radius[i] + ": " + r);
        });
    }

    /**
     * {@code within} below 1 ends on the exact point: on the floor, on a pillar one block wide and five high near its edge
     * (and it stays up there), in a corner of a block. A point the body cannot reach beside a wall ends in a reason.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_within", timeoutTicks = 6000, skyAccess = true)
    public static void endsOnTheExactPoint(GameTestHelper h) {
        for (int i = 0; i < 6; i++) box(h, Blocks.STONE, 25 + i, 2, 10, 25 + i, 1 + i, 10);
        box(h, Blocks.AIR, 25, 2, 10, 25, 2, 10);
        box(h, Blocks.STONE, 40, 2, 5, 40, 4, 15);
        Bot bot = spawn(h, "GmWalkWithin", 10.5, 2, 10.5, "survival");
        String near = ",\"within\":0.1";
        double[][] goals = {{20.5, 2, 10.5}, {30.5, 7, 10.5}, {30.85, 7, 10.2}, {15.1, 2, 16.9}, {39.95, 2, 10.5}};
        StringBuilder steps = new StringBuilder();
        for (double[] g : goals) steps.append(steps.isEmpty() ? "" : ",").append(at(h, g[0], g[1], g[2], near));
        // On the pillar: a pause, so that a slip off its edge would show.
        steps.append(",").append(at(h, 30.85, 7, 10.2, near)).append(",{\"wait\":20}");
        walk(h, "within", bot, steps.toString(), r -> {
            for (int i = 0; i < 6; i++) {
                JsonObject o = r.get(i).getAsJsonObject();
                double left = o.get("distance_left").getAsDouble();
                if (i == 4) {
                    check(!o.get("reached").getAsBoolean() && o.has("reason") && left > 0.1 && left < 1, "beside the wall: " + r);
                } else check(o.get("reached").getAsBoolean() && left <= 0.11, "goal " + i + ": " + r);
            }
            check(Math.abs(bot.player().getY() - h.absoluteVec(new Vec3(0, 7, 0)).y) < 0.01, "still on the pillar: " + bot.player().position());
        });
    }

    /**
     * The Nether under its roof: round lava, magma, fire and a sheet of portal, over soul sand, unhurt and in the same
     * dimension; and a goal without a height is found inside the cave, not by the way of the roof.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_nether", timeoutTicks = 6000, skyAccess = true)
    public static void throughTheNether(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        ServerLevel n = h.getLevel().getServer().getLevel(Level.NETHER);
        check(n != null, "the test server has a Nether");
        for (int cx = -2; cx <= 4; cx++) for (int cz = -2; cz <= 2; cz++) {
            n.getChunk(cx, cz);
            n.setChunkForced(cx, cz, true);
        }
        for (int x = -2; x <= 44; x++) for (int z = -10; z <= 10; z++) for (int y = 58; y <= 70; y++) {
            put(n, y < 60 || y > 64 || x < 0 || x > 42 || Math.abs(z) > 8 ? Blocks.NETHERRACK.defaultBlockState() : Blocks.AIR.defaultBlockState(), x, y, z);
        }
        for (int x = 8; x <= 12; x++) for (int z = -8; z <= 5; z++) put(n, Blocks.LAVA.defaultBlockState(), x, 59, z);
        for (int x = 18; x <= 20; x++) for (int z = -5; z <= 8; z++) put(n, Blocks.MAGMA_BLOCK.defaultBlockState(), x, 59, z);
        for (int z = -8; z <= 5; z++) put(n, Blocks.FIRE.defaultBlockState(), 26, 60, z);
        for (int z = -5; z <= 8; z++) for (int y = 60; y <= 64; y++) put(n, Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.Z), 32, y, z);
        for (int x = 35; x <= 37; x++) for (int z = -8; z <= 8; z++) put(n, Blocks.SOUL_SAND.defaultBlockState(), x, 59, z);
        now(call(h, "bot.spawn", params("{\"name\":\"GmWalkNether\",\"pos\":[2.5,60,0.5],\"dimension\":\"minecraft:the_nether\",\"gamemode\":\"survival\"}")));
        Bot bot = gm(h).bots().find("GmWalkNether");
        boolean[] portal = {false};
        h.onEachTick(() -> portal[0] |= bot.online() && bot.player().level().getBlockState(bot.player().blockPosition()).is(Blocks.NETHER_PORTAL));
        walk(h, "nether", bot, "{\"wait\":20},{\"walk_to\":[40,60,0]},{\"walk_to\":[4,3]}", r -> {
            for (int cx = -2; cx <= 4; cx++) for (int cz = -2; cz <= 2; cz++) n.setChunkForced(cx, cz, false);
            arrived(r);
            check(bot.player().level() == n, "in the same dimension");
            check(!portal[0], "never inside the portal");
            check(bot.player().getY() < 62, "not over the roof: " + bot.player().position());
        });
    }

    /** Without neighbor updates: a sheet of portal has no frame here. */
    private static void put(ServerLevel level, BlockState state, int x, int y, int z) {
        level.setBlock(new BlockPos(x, y, z), state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    /**
     * A bot in creative would be gone at the touch of a portal: it goes round one, and taken to another dimension in the
     * middle of a walk it says so instead of walking there, whether the place it came to is loaded yet or not.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_portal", timeoutTicks = 6000, skyAccess = true)
    public static void roundAPortalAndNotOnElsewhere(GameTestHelper h) {
        box(h, Blocks.STONE, 20, 2, 0, 20, 6, 22);
        for (int y = 2; y <= 5; y++) for (int z = 9; z <= 12; z++) {
            BlockPos p = h.absolutePos(new BlockPos(20, y, z));
            put(h.getLevel(), Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.Z), p.getX(), p.getY(), p.getZ());
        }
        Bot bot = spawn(h, "GmWalkPortal", 12.5, 2, 10.5, "creative");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(act(h, "GmWalkPortal", to(h, 28, 2, 10, "")));
        var seq = h.startSequence().thenWaitUntil(() -> results(f.get(0), bot)).thenExecute(() -> {
            arrived(results(f.get(0), bot));
            check(bot.player().level() == h.getLevel(), "still here");
            f.add(act(h, "GmWalkPortal", to(h, 60, 2, 10, "")));
        }).thenIdle(20).thenExecute(() -> now(call(h, "command", params("{\"commands\":[\"execute in minecraft:the_nether run tp GmWalkPortal 0 200 0\"]}"))))
                .thenWaitUntil(() -> results(f.get(1), bot)).thenExecute(() -> {
                    JsonArray r = results(f.get(1), bot);
                    leave(h, "GmWalkPortal");
                    ended(r, "another dimension");
                });
        seq.thenSucceed();
    }

    /**
     * Through a portal 8000 blocks out, which leads to 1000 in the Nether, and lower: the 7000 between are no move of the bot's. 26.4 looked at
     * every block of a way down for a portal and loaded their chunks, all in one tick; every version put them into the statistics.
     */
    @GameTest(template = "floor", batch = "gm_bot_walk_portal_far", timeoutTicks = 6000)
    public static void thePortalsWayIsNotWalked(GameTestHelper h) {
        ServerLevel over = h.getLevel(), n = over.getServer().getLevel(Level.NETHER);
        check(n != null, "the test server has a Nether");
        for (ServerLevel l : List.of(over, n)) {
            int x = l == n ? 1000 : 8000, c = x >> 4, low = l == n ? 60 : 100;
            // The place the portal leads to is looked for in the chunks around it: ready beforehand, or that would be in the tick too.
            for (int cx = c - 2; cx <= c + 2; cx++) for (int cz = -2; cz <= 2; cz++) {
                l.getChunk(cx, cz);
                l.setChunkForced(cx, cz, true);
            }
            for (int dx = -2; dx <= 3; dx++) for (int dz = -2; dz <= 2; dz++) for (int y = low - 1; y <= low + 4; y++) put(l, (y == low - 1 ? Blocks.OBSIDIAN : Blocks.AIR).defaultBlockState(), x + dx, y, dz);
            for (int dx = -1; dx <= 2; dx++) for (int y = low - 1; y <= low + 3; y++) if (dx < 0 || dx > 1 || y == low - 1 || y == low + 3) put(l, Blocks.OBSIDIAN.defaultBlockState(), x + dx, y, 0);
            for (int dx = 0; dx <= 1; dx++) for (int y = low; y <= low + 2; y++) put(l, Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X), x + dx, y, 0);
        }
        now(call(h, "bot.spawn", params("{\"name\":\"GmPortalFar\",\"pos\":[8000.5,100,2.3],\"dimension\":\"" + Mc.id(over.dimension()) + "\",\"gamemode\":\"creative\"}")));
        Bot bot = gm(h).bots().find("GmPortalFar");
        long[] last = {0, 0};
        h.onEachTick(() -> {
            long now = System.nanoTime();
            if (last[0] != 0) last[1] = Math.max(last[1], now - last[0]);
            last[0] = now;
        });
        h.startSequence().thenIdle(20).thenExecute(() -> {
            last[1] = 0;
            act(h, "GmPortalFar", "{\"look\":[180,0]},{\"hold\":\"forward\",\"ticks\":60}");
        }).thenWaitUntil(() -> check(bot.player().level() == n, "not through yet, at " + bot.player().position())).thenIdle(20).thenExecute(() -> {
            int walked = 0;
            for (var stat : List.of(Stats.WALK_ONE_CM, Stats.FLY_ONE_CM, Stats.SPRINT_ONE_CM, Stats.FALL_ONE_CM)) walked += bot.player().getStats().getValue(Stats.CUSTOM.get(stat));
            LogUtils.getLogger().info("Almighty portal far: longest tick {} ms, {} cm walked, now at {}", last[1] / 1_000_000, walked, bot.player().position());
            leave(h, "GmPortalFar");
            for (ServerLevel l : List.of(over, n)) for (int cx = (l == n ? 1000 : 8000) / 16 - 2, i = 0; i < 5; i++) for (int cz = -2; cz <= 2; cz++) l.setChunkForced(cx + i, cz, false);
            // The time is logged only: 3 s on 26.4.1 with the way counted, 0.14 s without, but a slow runner takes 2 s to bring up the Nether there.
            // What makes the server look at the way is the move it is handed, and that is the one the statistics count.
            check(walked < 5000, "the way through the portal counts as walked: " + walked + " cm");
        }).thenSucceed();
    }

    /** What a bot walks and flies counts once, as a player's: the statistics name the blocks it went, and it tires by them. */
    @GameTest(template = "field", batch = "gm_bot_walk_counted", timeoutTicks = 4000, skyAccess = true)
    public static void itsWayCountsOnce(GameTestHelper h) {
        Bot bot = spawn(h, "GmWalkCounted", 5.5, 2, 10.5, "creative");
        var f = act(h, "GmWalkCounted", to(h, 35, 2, 10, "") + ",{\"fly\":true}," + to(h, 5, 2, 10, ""));
        h.startSequence().thenWaitUntil(() -> results(f, bot)).thenExecute(() -> {
            int walked = bot.player().getStats().getValue(Stats.CUSTOM.get(Stats.WALK_ONE_CM)), flown = bot.player().getStats().getValue(Stats.CUSTOM.get(Stats.FLY_ONE_CM));
            LogUtils.getLogger().info("Almighty way counted: 30 blocks each: {} cm walked, {} cm flown", walked, flown);
            leave(h, "GmWalkCounted");
            check(walked > 2700 && walked < 3600, "walked 30 blocks: " + walked + " cm");
            check(flown > 2700 && flown < 3600, "flew 30 blocks: " + flown + " cm");
        }).thenSucceed();
    }

    /** In a saddle a key held before the step stays down after it; the way itself is the mount's ({@link GmBotBodyGameTests#ridesRound}). */
    @GameTest(template = "field", batch = "gm_bot_walk_ride", timeoutTicks = 2000, skyAccess = true)
    public static void keepsAKeyInTheSaddle(GameTestHelper h) {
        Bot bot = spawn(h, "GmWalkRide", 10.5, 2, 10.5, "survival");
        var horse = h.spawn(Gt.HORSE, new BlockPos(12, 2, 10));
        horse.setTamed(true);
        Gt.saddle(horse);
        check(Gt.ride(bot.player(), horse), "mounts");
        Entity mount = horse;
        walk(h, "ride", bot, "{\"hold\":\"sprint\"}," + to(h, 40, 2, 14, ",\"within\":2"), r -> {
            boolean riding = bot.player().getVehicle() == mount;
            String keys = bot.describe(0).get("keys").toString();
            bot.player().stopRiding();
            mount.discard();
            arrived(r);
            check(riding, "still in the saddle");
            check(keys.equals("[\"sprint\"]"), "keys after the ride: " + keys);
        });
    }

    /**
     * A goal 2000 blocks off over chunks that are not there: the bot walks towards it and loads none of them itself. First
     * the detector: a load made on purpose inside the engine's tick is seen. Then 1, 4 and 8 bots at once.
     */
    @GameTest(template = "field", batch = "gm_bot_walk_far", timeoutTicks = 20000, skyAccess = true)
    public static void farGoalLoadsNothing(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        BlockPos o = h.absolutePos(new BlockPos(0, 2, 0));
        // Eight bots fill bots.max: one left behind by a failed test would end the whole run here, not just that test.
        for (Bot left : gm(h).bots().all()) leave(h, left.name());
        Bot control = spawn(h, "GmWalkCtl", 10.5, 2, 5.5, "survival");
        GameTestSequence seq = h.startSequence().thenIdle(5).thenExecute(() -> {
            ChunkLoads.reset();
            int cx = (o.getX() >> 4) - 150, cz = o.getZ() >> 4;
            check(level.getChunkSource().getChunkNow(cx, cz) == null, "the chunk of the control is not loaded");
            Baritone engine = new Baritone(control::player);
            engine.getPathingBehavior().setGoal(new Goal() {
                @Override
                public boolean isInGoal(int x, int y, int z) {
                    level.getChunk(cx, cz);
                    return true;
                }

                @Override
                public double heuristic(int x, int y, int z) {
                    return 0;
                }
            }, false);
            engine.getPathingBehavior().tick();
            leave(h, "GmWalkCtl");
            check(ChunkLoads.inEngine() > 0, "the detector sees a load made on purpose");
        });
        double start = h.absoluteVec(new Vec3(10.5, 2, 0)).x;
        for (int count : new int[] {1, 4, 8}) {
            List<CompletableFuture<JsonElement>> runs = new ArrayList<>();
            List<Bot> bots = new ArrayList<>();
            int[] missing = {0};
            seq = seq.thenExecute(() -> {
                // The wall of barriers GameTest puts round the platform.
                box(h, Blocks.AIR, 64, 0, 0, 66, 14, 64);
                for (int i = 0; i < count; i++) bots.add(spawn(h, "GmWalkFar" + i, 10.5, 2, 4.5 + 6 * i, "survival"));
            }).thenIdle(60).thenExecute(() -> {
                ChunkLoads.reset();
                for (int x = 0; x <= 2000; x += 16) if (level.getChunkSource().getChunkNow(o.getX() + x >> 4, o.getZ() >> 4) == null) missing[0]++;
                for (int i = 0; i < count; i++) {
                    runs.add(act(h, "GmWalkFar" + i, "{\"walk_to\":[" + (o.getX() + 2000) + "," + (o.getZ() + 4 + 6 * i) + "],\"sprint\":true,\"max_ticks\":12000}"));
                }
            }).thenWaitUntil(() -> {
                // By way, not by ticks: GameTest ticks run as fast as they can, the search takes real time.
                for (int i = 0; i < count; i++) {
                    check(!runs.get(i).isDone(), "it goes on: " + runs.get(i));
                    if (bots.get(i).player().getX() < start + 100) throw new GameTestAssertException("on the way, at " + bots.get(i).player().position());
                }
            }).thenExecute(() -> {
                LOG.info("Almighty #740 far: {} bot(s), {} chunks missing on the line to the goal, 100 blocks walked by each", count, missing[0]);
                for (Bot bot : bots) leave(h, bot.name());
                check(missing[0] >= 50, "the goal lies across chunks that are not there: " + missing[0]);
                ChunkLoads.none();
            }).thenIdle(20);
        }
        seq.thenSucceed();
    }
}
