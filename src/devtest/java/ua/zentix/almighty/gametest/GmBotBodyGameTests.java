package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmBotWalkGameTests.act;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.arrived;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.box;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.ended;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.hill;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.house;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.last;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.spawn;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.to;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.walk;
import static ua.zentix.almighty.gametest.GmBotWalkGameTests.walked;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * {@code walk_to} with a body that is not a player's (#986): its way is planned for its own size, step, jump, fall and
 * speed, as they are at that moment, and where there is none the answer names the body. Every walk also checks that
 * nothing hurt the bot and that no chunk was loaded ({@link GmBotWalkGameTests#walked}).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotBodyGameTests {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();

    private GmBotBodyGameTests() {}

    static void set(Bot bot, Holder<Attribute> attribute, double value) {
        bot.player().getAttribute(attribute).setBaseValue(value);
    }

    private static Bot sized(GameTestHelper h, String name, double x, double z, double scale) {
        Bot bot = spawn(h, name, x, 2, z, "survival");
        set(bot, Attributes.SCALE, scale);
        return bot;
    }

    private static boolean reached(JsonArray r, int step) {
        return r.get(step).getAsJsonObject().get("reached").getAsBoolean();
    }

    /** A wall across the whole field with gaps: a player's (1 x 2), a high one (1 x 3), a wide one (2 x 4), a low one (1 x 1). */
    private static void gaps(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 0, 20, 8, 63);
        box(h, Blocks.AIR, 20, 2, 10, 20, 3, 10);
        box(h, Blocks.AIR, 20, 2, 20, 20, 4, 20);
        box(h, Blocks.AIR, 20, 2, 30, 20, 5, 31);
        box(h, Blocks.AIR, 20, 2, 5, 20, 2, 5);
    }

    /** Each body takes the nearest gap it fits, and no other; the small one the lowest. */
    @GameTest(template = "field", batch = "gm_bot_body_gaps", timeoutTicks = 4000, skyAccess = true)
    public static void eachTakesTheGapItFits(GameTestHelper h) {
        gaps(h);
        double[] scales = {1, 1.5, 2, 0.5};
        int[] gap = {10, 20, 30, 5};
        double[] crossed = new double[scales.length];
        List<Bot> bots = new java.util.ArrayList<>();
        List<CompletableFuture<JsonElement>> runs = new java.util.ArrayList<>();
        for (int i = 0; i < scales.length; i++) {
            Bot bot = sized(h, "GmBodyGap" + i, 12.5, i == 3 ? 5.5 : 8.5, scales[i]);
            bots.add(bot);
            runs.add(act(h, bot.name(), "{\"wait\":3}," + to(h, 28, 2, 8, "")));
        }
        double wall = h.absoluteVec(new Vec3(20.5, 2, 0)).x, zero = h.absoluteVec(new Vec3(0, 0, 0)).z;
        h.onEachTick(() -> {
            for (int i = 0; i < scales.length; i++) if (crossed[i] == 0 && bots.get(i).online() && bots.get(i).player().getX() > wall) crossed[i] = bots.get(i).player().getZ() - zero;
        });
        var seq = h.startSequence();
        for (int i = 1; i < scales.length; i++) seq = walked(h, seq, "gap of " + scales[i], bots.get(i), runs.get(i), GmBotWalkGameTests::arrived);
        walked(h, seq, "gap of a player", bots.get(0), runs.get(0), r -> {
            arrived(r);
            for (int i = 0; i < scales.length; i++) check(crossed[i] > gap[i] && crossed[i] < gap[i] + (i == 2 ? 2 : 1), "scale " + scales[i] + " went through at " + crossed[i] + ", not " + gap[i]);
        }).thenSucceed();
    }

    /** Where only a player gets in, the answer names the body; made small on the way, the bot goes in. */
    @GameTest(template = "field", batch = "gm_bot_body_changes", timeoutTicks = 6000, skyAccess = true)
    public static void theBodyChangesOnTheWay(GameTestHelper h) {
        gaps(h);
        box(h, Blocks.STONE_BRICKS, 40, 2, 8, 46, 6, 14);
        box(h, Blocks.AIR, 41, 2, 9, 45, 5, 13);
        box(h, Blocks.AIR, 40, 2, 11, 40, 3, 11);
        Bot bot = spawn(h, "GmBodyGrows", 6.5, 2, 10.5, "survival");
        double from = h.absoluteVec(new Vec3(14, 0, 0)).x, wall = h.absoluteVec(new Vec3(20.5, 2, 0)).x, zero = h.absoluteVec(new Vec3(0, 0, 0)).z;
        double[] z = {0};
        h.onEachTick(() -> {
            if (!bot.online()) return;
            // Right in front of the gap it was going through.
            if (z[0] == 0 && bot.player().getX() > from) set(bot, Attributes.SCALE, 1.5);
            if (z[0] == 0 && bot.player().getX() > wall) z[0] = bot.player().getZ() - zero;
        });
        walk(h, "grows", bot, to(h, 32, 2, 10, "") + "," + to(h, 43, 2, 11, ""), r -> {
            check(reached(r, 0) && z[0] > 20 && z[0] < 21, "went on by the gap it fits by then: " + z[0] + ", " + r);
            ended(r, "no way found for a body 0.9 wide and 2.7 high");
        });
    }

    /** Up what it steps and jumps, down what it falls unhurt, and not where a player's abilities end. */
    @GameTest(template = "field", batch = "gm_bot_body_abilities", timeoutTicks = 8000, skyAccess = true)
    public static void stepsJumpsAndFallsAsItCan(GameTestHelper h) {
        // Terraces two blocks high up to eight, and a sheer drop at the far side.
        for (int i = 0; i < 4; i++) box(h, Blocks.STONE, 20 + 4 * i, 2, 8, 35, 3 + 2 * i, 14);
        String up = to(h, 34, 10, 11, ""), down = to(h, 44, 2, 11, "");
        Bot player = spawn(h, "GmBodyPlain", 12.5, 2, 9.5, "survival"), jumps = spawn(h, "GmBodyJumps", 12.5, 2, 11.5, "survival"), steps = spawn(h, "GmBodySteps", 12.5, 2, 13.5, "survival");
        set(jumps, Attributes.JUMP_STRENGTH, 0.62);
        set(jumps, Attributes.SAFE_FALL_DISTANCE, 9);
        set(steps, Attributes.STEP_HEIGHT, 2.1);
        var no = act(h, player.name(), "{\"wait\":3}," + up);
        var jump = act(h, jumps.name(), "{\"wait\":3}," + up + "," + down);
        var step = act(h, steps.name(), "{\"wait\":3}," + up + "," + down);
        var seq = walked(h, h.startSequence(), "a player at two blocks", player, no, r -> ended(r, "no way found"));
        seq = walked(h, seq, "jumps two, falls eight", jumps, jump, GmBotWalkGameTests::arrived);
        walked(h, seq, "steps two", steps, step, r -> {
            arrived(r);
            check(last(r).get("ticks").getAsInt() > 60, "it does not drop eight blocks, it goes back down the terraces: " + r);
        }).thenSucceed();
    }

    /** Too fast for one press a block, and ten times slower than a player: round corners, up a hill, back. */
    @GameTest(template = "field", batch = "gm_bot_body_speed", timeoutTicks = 14000, skyAccess = true)
    public static void fastAndSlow(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 15, 2, 4, 15, 4, 16);
        box(h, Blocks.STONE_BRICKS, 19, 2, 0, 19, 4, 12);
        hill(h);
        double[] speeds = {0.4, 0.8, 0.01};
        var seq = h.startSequence();
        for (int i = 0; i < speeds.length; i++) {
            Bot bot = spawn(h, "GmBodySpeed" + i, 10.5, 2, 8.5 + i, "survival");
            set(bot, Attributes.MOVEMENT_SPEED, speeds[i]);
            String steps = speeds[i] < 0.1 ? to(h, 17, 2, 10, ",\"max_ticks\":6000") : to(h, 17, 2, 6, "") + "," + to(h, 28, 8, 10, ",\"sprint\":true") + "," + to(h, 10, 2, 10, "");
            seq = walked(h, seq, "speed " + speeds[i], bot, act(h, bot.name(), "{\"wait\":3}," + steps), GmBotWalkGameTests::arrived);
        }
        seq.thenSucceed();
    }

    /** What no plan helps against is said at once. */
    @GameTest(template = "field", batch = "gm_bot_body_unable", timeoutTicks = 2000, skyAccess = true)
    public static void saysWhyItCannotWalkAtAll(GameTestHelper h) {
        Bot still = spawn(h, "GmBodyStill", 10.5, 2, 10.5, "survival"), light = spawn(h, "GmBodyLight", 10.5, 2, 14.5, "survival"), big = spawn(h, "GmBodyInside", 30.5, 2, 10.5, "survival");
        set(still, Attributes.MOVEMENT_SPEED, 0);
        set(light, Attributes.GRAVITY, 0);
        box(h, Blocks.STONE_BRICKS, 28, 2, 8, 32, 5, 12);
        box(h, Blocks.AIR, 30, 2, 10, 30, 3, 10);
        set(big, Attributes.SCALE, 3);
        String there = "{\"wait\":3}," + to(h, 40, 2, 20, "");
        var seq = walked(h, h.startSequence(), "speed 0", still, act(h, still.name(), there), r -> ended(r, "movement speed is 0"));
        seq = walked(h, seq, "gravity 0", light, act(h, light.name(), there), r -> ended(r, "without gravity"));
        var f = act(h, big.name(), there);
        seq.thenWaitUntil(() -> GmBotWalkGameTests.results(f, big)).thenExecute(() -> {
            JsonArray r = GmBotWalkGameTests.results(f, big);
            GmBotWalkGameTests.leave(h, big.name());
            ended(r, "does not fit where it stands: it has a body 1.8 wide and 5.4 high");
        }).thenSucceed();
    }

    /** Whatever holds a bot, a player's body or not: it says after some seconds that it gets nowhere, and against what. */
    @GameTest(template = "field", batch = "gm_bot_body_held", timeoutTicks = 3000, skyAccess = true)
    public static void heldBySomethingItSaysSo(GameTestHelper h) {
        var seq = h.startSequence();
        for (double scale : new double[] {1, 1.5}) {
            Bot bot = sized(h, "GmBodyHeld" + (int) (scale * 10), 10.5, 10 + 4 * scale, scale);
            Vec3 at = bot.player().position();
            h.onEachTick(() -> {
                if (bot.online() && bot.player().position().distanceTo(at) > 0.5) bot.player().setPos(at);
            });
            seq = walked(h, seq, "held", bot, act(h, bot.name(), "{\"wait\":3}," + to(h, 40, 2, 20, "")), r -> {
                ended(r, "stuck: no headway for 8 seconds");
                check(last(r).get("ticks").getAsInt() < 250, "soon: " + r);
            });
        }
        seq.thenSucceed();
    }

    /** A smaller and a bigger body do what a player's does: stairs, water, a ladder, a door, a hill. */
    @GameTest(template = "field", batch = "gm_bot_body_course", timeoutTicks = 9000, skyAccess = true)
    public static void theSameCourse(GameTestHelper h) {
        box(h, Blocks.STONE, 14, 2, 24, 40, 5, 44);
        box(h, Blocks.WATER, 24, 3, 24, 30, 5, 44);
        for (int i = 0; i < 4; i++) for (int z = 26; z <= 42; z++) {
            box(h, Blocks.AIR, 14 + i, 2 + i, z, 14 + i, 5, z);
            h.setBlock(new BlockPos(14 + i, 2 + i, z), Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
        }
        for (int y = 2; y <= 5; y++) for (int z = 26; z <= 42; z++) h.setBlock(new BlockPos(41, y, z), Blocks.LADDER.defaultBlockState().setValue(LadderBlock.FACING, Direction.EAST));
        house(h, Blocks.OAK_DOOR, 42, 6);
        hill(h);
        var seq = h.startSequence();
        double[] scales = {0.5, 0.9, 1.1, 1.5, 2.5};
        for (int i = 0; i < scales.length; i++) {
            Bot bot = sized(h, "GmBodyCourse" + i, 10.5, 28.5 + 3 * i, scales[i]);
            String door = scales[i] < 1.3 ? "," + to(h, 45, 2, 9, "") + "," + to(h, 40, 2, 12, "") : "";
            // Each its own lane there: two who meet on one ladder block each other.
            int z = 28 + 3 * i;
            String steps = "{\"wait\":3}," + to(h, 20, 6, z, "") + "," + to(h, 36, 6, z, "") + "," + to(h, 48, 2, z, "") + "," + to(h, 36, 6, z, "") + door + "," + to(h, 28, 8, 10, "") + "," + to(h, 12, 2, 12, "");
            seq = walked(h, seq, "course of " + scales[i], bot, act(h, bot.name(), steps), GmBotWalkGameTests::arrived);
        }
        seq.thenSucceed();
    }

    /** On a horse: round a wall and not through a gap where only the rider would fit, up steps of one block; and a wide mount's no. */
    @GameTest(template = "field", batch = "gm_bot_body_ride", timeoutTicks = 5000, skyAccess = true)
    public static void ridesRound(GameTestHelper h) {
        gaps(h);
        box(h, Blocks.AIR, 20, 5, 20, 20, 5, 20);
        hill(h);
        box(h, Blocks.STONE_BRICKS, 40, 2, 20, 46, 6, 26);
        box(h, Blocks.AIR, 41, 2, 21, 45, 6, 25);
        box(h, Blocks.AIR, 40, 2, 23, 40, 6, 23);
        Bot bot = spawn(h, "GmBodyRides", 10.5, 2, 10.5, "survival");
        var horse = h.spawn(Gt.HORSE, new BlockPos(11, 2, 10));
        horse.setTamed(true);
        Gt.saddle(horse);
        check(Gt.ride(bot.player(), horse), "mounts");
        double[] z = {0};
        double wall = h.absoluteVec(new Vec3(20.5, 2, 0)).x, zero = h.absoluteVec(new Vec3(0, 0, 0)).z;
        h.onEachTick(() -> {
            if (z[0] == 0 && horse.getX() > wall) z[0] = horse.getZ() - zero;
        });
        walk(h, "rides", bot, to(h, 28, 8, 10, "") + "," + to(h, 36, 2, 30, "") + "," + to(h, 43, 2, 23, ""), r -> {
            boolean riding = bot.player().getVehicle() == horse;
            bot.player().stopRiding();
            horse.discard();
            check(reached(r, 0) && reached(r, 1) && riding, "over the hill in the saddle: " + r);
            check(z[0] > 30 && z[0] < 32, "through the gap the horse fits: " + z[0]);
            ended(r, "no way found for a body 1.4 wide");
        });
    }

    /** After someone over a hill: a small one and a big one keep with them as a player's body does. */
    @GameTest(template = "field", batch = "gm_bot_body_follow", timeoutTicks = 4000, skyAccess = true)
    public static void followsInAnyBody(GameTestHelper h) {
        hill(h);
        Bot lead = spawn(h, "GmBodyLead", 14.5, 2, 10.5, "survival"), small = sized(h, "GmBodyShort", 10.5, 9.5, 0.5), big = sized(h, "GmBodyTall", 8.5, 12.5, 2);
        act(h, lead.name(), "{\"wait\":20}," + to(h, 28, 8, 10, "") + "," + to(h, 46, 2, 20, "") + ",{\"wait\":2000}");
        String follow = "{\"wait\":3},{\"walk_to\":\"GmBodyLead\",\"follow\":true,\"sprint\":true,\"max_ticks\":500}";
        var f = act(h, small.name(), follow);
        var g = act(h, big.name(), follow);
        var seq = walked(h, h.startSequence(), "follows small", small, f, GmBotWalkGameTests::arrived);
        walked(h, seq, "follows big", big, g, r -> {
            arrived(r);
            GmBotWalkGameTests.leave(h, lead.name());
        }).thenSucceed();
    }

    /** In a hole one block high a player's body crawls: from there it gets out, and stands up. */
    @GameTest(template = "field", batch = "gm_bot_body_crawl", timeoutTicks = 3000, skyAccess = true)
    public static void crawlsOutOfAHole(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 10, 2, 8, 20, 5, 12);
        box(h, Blocks.AIR, 12, 2, 10, 20, 2, 10);
        // It is set down standing, its head in the roof: glass does not choke it before it lies down.
        box(h, Blocks.GLASS, 12, 3, 10, 20, 3, 10);
        Bot bot = spawn(h, "GmBodyCrawls", 12.5, 2, 10.5, "survival");
        walk(h, "crawls", bot, "{\"wait\":5}," + to(h, 28, 2, 10, "") + "," + to(h, 14, 2, 10, ""), r -> {
            check(reached(r, 1), "out of the hole: " + r);
            check(bot.player().getBbHeight() > 1.7, "it stands: " + bot.player().getBbHeight());
            ended(r, "no way found");
        });
    }

    /** Running does not make another body of it: fast and with {@code sprint}, forty blocks straight are one search and one run. */
    @GameTest(template = "field", batch = "gm_bot_body_run", timeoutTicks = 2000, skyAccess = true)
    public static void runsWithoutStarts(GameTestHelper h) {
        Bot bot = spawn(h, "GmBodyRuns", 6.5, 2, 10.5, "survival");
        set(bot, Attributes.MOVEMENT_SPEED, 0.4);
        walk(h, "runs", bot, "{\"wait\":3}," + to(h, 50, 2, 10, ",\"sprint\":true"), r -> {
            arrived(r);
            check(last(r).get("ticks").getAsInt() < 90, "in one go: " + r);
        });
    }

    /** One that jumps six blocks high goes up steps of one: in the air it is still on its way. */
    @GameTest(template = "field", batch = "gm_bot_body_high", timeoutTicks = 3000, skyAccess = true)
    public static void jumpsHighOntoLowSteps(GameTestHelper h) {
        hill(h);
        Bot bot = spawn(h, "GmBodyHigh", 14.5, 2, 10.5, "survival");
        set(bot, Attributes.JUMP_STRENGTH, 1.02);
        set(bot, Attributes.SAFE_FALL_DISTANCE, 12);
        walk(h, "jumps high", bot, "{\"wait\":3}," + to(h, 28, 8, 10, ""), GmBotWalkGameTests::arrived);
    }

    /** Held for ten seconds a follower does not give up: once it is free it goes on after them. */
    @GameTest(template = "field", batch = "gm_bot_body_freed", timeoutTicks = 4000, skyAccess = true)
    public static void followsOnOnceFree(GameTestHelper h) {
        Bot lead = spawn(h, "GmBodyWaits", 30.5, 2, 10.5, "survival"), bot = spawn(h, "GmBodyFreed", 10.5, 2, 10.5, "survival");
        Vec3 at = bot.player().position();
        int[] ticks = {0};
        h.onEachTick(() -> {
            if (bot.online() && ticks[0]++ < 200 && bot.player().position().distanceTo(at) > 0.5) bot.player().setPos(at);
        });
        walk(h, "freed", bot, "{\"walk_to\":\"GmBodyWaits\",\"follow\":true,\"max_ticks\":700}", r -> {
            arrived(r);
            GmBotWalkGameTests.leave(h, lead.name());
        });
    }

    /** Among posts and stones at random, one after another: where a body wider than a block stands off the middle of nearly every cell. */
    @GameTest(template = "field", batch = "gm_bot_body_posts", timeoutTicks = 20000, skyAccess = true)
    public static void amongPosts(GameTestHelper h) {
        Random random = new Random(5);
        for (int x = 14; x <= 44; x++) for (int z = 24; z <= 60; z++) if (random.nextInt(4) == 0) box(h, Blocks.STONE, x, 2, z, x, 1 + random.nextInt(3), z);
        for (int x = 0; x < 64; x++) for (int z = 0; z < 64; z++) if (random.nextInt(14) == 0) box(h, Blocks.OAK_LOG, x, 2, z, x, 6, z);
        box(h, Blocks.AIR, 4, 2, 16, 12, 8, 24);
        var seq = h.startSequence();
        for (double scale : new double[] {1.7, 2.2, 3, 3.3, 4.5}) {
            List<Bot> bot = new java.util.ArrayList<>();
            List<CompletableFuture<JsonElement>> run = new java.util.ArrayList<>();
            seq = seq.thenExecute(() -> {
                bot.add(sized(h, "GmBodyPosts", 8.5, 20.5, scale));
                run.add(act(h, "GmBodyPosts", "{\"wait\":3}," + to(h, 50, 2, 20, "") + "," + to(h, 50, 2, 40, "") + "," + to(h, 9, 2, 40, "") + "," + to(h, 9, 2, 20, "")));
            }).thenWaitUntil(() -> GmBotWalkGameTests.results(run.get(0), bot.get(0))).thenExecute(() -> {
                JsonArray r = GmBotWalkGameTests.results(run.get(0), bot.get(0));
                LOG.info("Almighty #986 posts at {}: {}", scale, r);
                GmBotWalkGameTests.leave(h, "GmBodyPosts");
                for (int n = 1; n <= 4; n++) check(reached(r, n) || r.get(n).getAsJsonObject().get("reason").getAsString().startsWith("no way found for a body"), "scale " + scale + " knows its way: " + r);
            });
        }
        seq.thenSucceed();
    }

    /** The only way down a ledge leads through falling water, which takes longer than a fall: slow is not stuck. */
    @GameTest(template = "field", batch = "gm_bot_body_sinks", timeoutTicks = 3000, skyAccess = true)
    public static void downThroughFallingWater(GameTestHelper h) {
        box(h, Blocks.STONE, 14, 2, 8, 20, 7, 12);
        box(h, Blocks.STONE_BRICKS, 14, 8, 8, 20, 10, 12);
        box(h, Blocks.AIR, 15, 8, 9, 20, 10, 11);
        h.setBlock(new BlockPos(19, 8, 10), Blocks.WATER);
        Bot bot = spawn(h, "GmBodySinks", 16.5, 8, 10.5, "survival");
        set(bot, Attributes.SCALE, 1.5);
        set(bot, Attributes.SAFE_FALL_DISTANCE, 8);
        walk(h, "sinks", bot, "{\"wait\":40}," + to(h, 32, 2, 10, ""), r -> {
            arrived(r);
            check(last(r).get("ticks").getAsInt() < 210, "no move given up on the way down: " + r);
        });
    }

    /** Across a pool three deep rather than the longer dry way round: a swimmer stays at the surface and is not charged for sinking. */
    @GameTest(template = "field", batch = "gm_bot_body_deep", timeoutTicks = 4000, skyAccess = true)
    public static void acrossAPool(GameTestHelper h) {
        box(h, Blocks.STONE, 12, 2, 0, 30, 5, 20);
        box(h, Blocks.WATER, 19, 3, 1, 22, 5, 19);
        // Round by the bank at 20 it is 14 blocks more: dearer than the swim, cheaper than one with 40 ticks for sinking a block.
        Bot bot = spawn(h, "GmBodyDeep", 14.5, 6, 13.5, "survival");
        set(bot, Attributes.SCALE, 1.5);
        boolean[] wet = {false};
        double floor = h.absoluteVec(new Vec3(0, 4, 0)).y;
        double[] low = {Double.MAX_VALUE};
        h.onEachTick(() -> {
            if (!bot.online()) return;
            wet[0] |= bot.player().isInWater();
            low[0] = Math.min(low[0], bot.player().getY());
        });
        walk(h, "pool", bot, "{\"wait\":3}," + to(h, 27, 6, 13, ""), r -> {
            arrived(r);
            check(wet[0] && low[0] > floor, "swam across, at the surface: " + wet[0] + ", " + (low[0] - floor));
        });
    }

    /** In a passage one of them wide there is no way round: they squeeze past, and looking for one does not hold them up. */
    @GameTest(template = "field", batch = "gm_bot_body_lane", timeoutTicks = 6000, skyAccess = true)
    public static void twoThatMeetInAPassage(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 0, 28, 8, 63);
        box(h, Blocks.AIR, 20, 2, 20, 28, 7, 21);
        Bot a = sized(h, "GmBodyLaneA", 12.5, 21, 2.5), b = sized(h, "GmBodyLaneB", 36.5, 21, 2.5);
        var f = act(h, a.name(), "{\"wait\":3}," + to(h, 36, 2, 26, ""));
        var g = act(h, b.name(), "{\"wait\":3}," + to(h, 12, 2, 26, ""));
        walked(h, walked(h, h.startSequence(), "lane one", a, f, GmBotWalkGameTests::arrived), "lane two", b, g, GmBotWalkGameTests::arrived).thenSucceed();
    }

    /** Touching, a wide body and a mob push each other off as hard as it walks: it goes round one that stands in its line. */
    @GameTest(template = "field", batch = "gm_bot_body_mob", timeoutTicks = 4000, skyAccess = true)
    public static void goesRoundAMobInItsWay(GameTestHelper h) {
        Vec3 at = h.absoluteVec(new Vec3(20.5, 2, 20.5));
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), String.format(java.util.Locale.ROOT, "summon minecraft:iron_golem %.2f %.2f %.2f {NoAI:1b,Tags:[\"body_mob\"]}", at.x, at.y, at.z));
        Bot bot = sized(h, "GmBodyMob", 10.5, 20.5, 2.5);
        walk(h, "round a mob", bot, "{\"wait\":3}," + to(h, 30, 2, 20, ""), r -> {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "kill @e[tag=body_mob]");
            GmBotWalkGameTests.arrived(r);
        });
    }

    /** What the blocks say is open and still does not let the body through is left alone after a while: it takes the next gap. */
    @GameTest(template = "field", batch = "gm_bot_body_other", timeoutTicks = 4000, skyAccess = true)
    public static void heldInOneGapItTakesTheNext(GameTestHelper h) {
        box(h, Blocks.STONE_BRICKS, 20, 2, 0, 20, 8, 63);
        box(h, Blocks.AIR, 20, 2, 10, 20, 5, 10);
        box(h, Blocks.AIR, 20, 2, 18, 20, 5, 18);
        Bot bot = sized(h, "GmBodyOther", 12.5, 10.5, 1.5);
        Vec3 before = h.absoluteVec(new Vec3(19.5, 2, 10.5)), gap = h.absoluteVec(new Vec3(19.8, 2, 11));
        h.onEachTick(() -> {
            if (bot.online() && bot.player().getX() > gap.x && bot.player().getX() < gap.x + 1.5 && bot.player().getZ() < gap.z) bot.player().setPos(before);
        });
        walk(h, "the other gap", bot, "{\"wait\":3}," + to(h, 28, 2, 10, ""), GmBotWalkGameTests::arrived);
    }

    /**
     * Two bodies sent at each other: on one line in the open and round the corner of a wall. Neither holds the other up.
     */
    @GameTest(template = "field", batch = "gm_bot_body_meet", timeoutTicks = 12000, skyAccess = true)
    public static void twoThatMeetGetPast(GameTestHelper h) {
        box(h, Blocks.STONE, 20, 2, 30, 40, 5, 40);
        double[][] sizes = {{2.5, 1.5}, {1.5, 1.5}, {2.5, 1}, {3, 2.5}};
        var seq = h.startSequence();
        for (int round = 0; round < sizes.length; round++) {
            double[] size = sizes[round];
            for (double late : new double[] {0, 0.7}) {
                // In the open; round the corner at (40, 30).
                double[][] ways = {{10, 10, 34, 10}, {34, 27, 43, 38}};
                for (double[] w : ways) {
                    List<Bot> bots = new java.util.ArrayList<>();
                    List<CompletableFuture<JsonElement>> runs = new java.util.ArrayList<>();
                    seq = seq.thenExecute(() -> {
                        bots.add(sized(h, "GmBodyMeetA", w[0] + 0.5, w[1] + 0.5, size[0]));
                        bots.add(sized(h, "GmBodyMeetB", w[2] + 0.5, w[3] + 0.5 + late, size[1]));
                        runs.add(act(h, "GmBodyMeetA", "{\"wait\":3}," + to(h, (int) w[2], 2, (int) w[3], "")));
                        runs.add(act(h, "GmBodyMeetB", "{\"wait\":3}," + to(h, (int) w[0], 2, (int) w[1], "")));
                    }).thenWaitUntil(() -> {
                        GmBotWalkGameTests.results(runs.get(0), bots.get(0));
                        GmBotWalkGameTests.results(runs.get(1), bots.get(1));
                    }).thenExecute(() -> {
                        JsonArray a = GmBotWalkGameTests.results(runs.get(0), bots.get(0)), b = GmBotWalkGameTests.results(runs.get(1), bots.get(1));
                        LOG.info("Almighty #986 meet {} {} late {} at {}: {} | {}", size[0], size[1], late, w[0], a, b);
                        for (Bot bot : bots) GmBotWalkGameTests.leave(h, bot.name());
                        arrived(a);
                        arrived(b);
                    });
                }
            }
        }
        seq.thenSucceed();
    }

    private static final List<Block> RUBBLE = List.of(Blocks.STONE, Blocks.STONE, Blocks.STONE_SLAB, Blocks.OAK_FENCE, Blocks.COBBLESTONE_STAIRS, Blocks.LANTERN, Blocks.IRON_BARS, Blocks.CHEST);

    /**
     * The rubble of a house, at random: a body of any size gets across it or says at once that there is no way; it never
     * walks on the spot.
     */
    @GameTest(template = "field", batch = "gm_bot_body_rubble", timeoutTicks = 20000, skyAccess = true)
    public static void throughRubble(GameTestHelper h) {
        Random random = new Random(986);
        for (int x = 14; x <= 44; x++) for (int z = 2; z <= 60; z++) {
            int high = Math.max(0, random.nextInt(7) - 3);
            for (int y = 2; y < 2 + high; y++) h.setBlock(new BlockPos(x, y, z), RUBBLE.get(random.nextInt(RUBBLE.size())));
            // What is left of a floor above.
            if (random.nextInt(6) == 0) h.setBlock(new BlockPos(x, 4 + random.nextInt(2), z), Blocks.OAK_PLANKS);
        }
        var seq = h.startSequence();
        double[] scales = {0.2, 0.5, 0.8, 1.3, 1.5, 1.8, 2.4};
        int[] arrived = {0};
        for (int i = 0; i < scales.length; i++) {
            int z = 6 + 8 * i;
            Bot bot = sized(h, "GmBodyRubble" + i, 10.5, z + 0.5, scales[i]);
            double scale = scales[i];
            String steps = "{\"wait\":3}," + to(h, 48, 2, z, "") + "," + to(h, 10, 2, z, "");
            seq = walked(h, seq, "rubble at " + scale, bot, act(h, bot.name(), steps), r -> {
                for (int n = 0; n < 2; n++) {
                    JsonObject step = r.get(n + 1).getAsJsonObject();
                    if (step.get("reached").getAsBoolean()) arrived[0]++;
                    else check(step.get("reason").getAsString().startsWith("no way found for a body"), "scale " + scale + " knows its way: " + r);
                }
            });
        }
        seq.thenExecute(() -> {
            LOG.info("Almighty #986 rubble: {} of {} ways", arrived[0], 2 * scales.length);
            check(arrived[0] >= 11, "most get across: " + arrived[0]);
        }).thenSucceed();
    }
}
