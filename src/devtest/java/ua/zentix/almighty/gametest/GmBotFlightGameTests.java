package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** {@code walk_to} in creative flight (#689): where the bot comes to rest, measured leg by leg, and what it says when it cannot. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotFlightGameTests {
    private GmBotFlightGameTests() {}

    /** The promise: at most half of what one key press moves it (0.27 across, 0.19 up or down) and a little of vanilla's rounding. */
    private static final double FLAT = 0.3, HEIGHT = 0.25, LINE = 1;

    /** One flight: steps before it, the goal as given ([x, z] or [x, y, z] in test coordinates), and where rest is wanted (y NaN: the height it had). */
    private record Leg(String name, String before, double[] to, boolean sprint, Vec3 rest) {
        static Leg of(String name, double x, double y, double z, boolean sprint) {
            return new Leg(name, "", new double[] {x, y, z}, sprint, new Vec3(x, y, z));
        }
    }

    private static final List<Leg> LEGS = List.of(
            Leg.of("up and across", 20.3, 9.4, 14.7, false),
            Leg.of("down and back", 6.8, 4.1, 8.2, false),
            Leg.of("long", 52.6, 7.7, 40.4, false),
            Leg.of("long, sprint", 8.2, 14.3, 12.9, true),
            Leg.of("straight down, sprint", 8.2, 3.6, 12.9, true),
            Leg.of("straight up", 8.2, 11.9, 12.9, false),
            Leg.of("steep, sprint", 14.2, 40.3, 20.9, true),
            Leg.of("half and half down, sprint", 34.7, 11.9, 40.1, true),
            Leg.of("back", 8.2, 11.9, 12.9, false),
            Leg.of("one block", 9.2, 11.9, 12.9, true),
            Leg.of("long and down, sprint", 55.1, 5.2, 30.6, true),
            new Leg("[x, z] keeps the height, sprint", "", new double[] {10.4, 50.7}, true, new Vec3(10.4, Double.NaN, 50.7)),
            // At speed the other way with keys left held: the step takes the keys over and brings it back.
            new Leg("drifting", "{\"look\":[180,0]},{\"hold\":[\"forward\",\"sprint\",\"jump\"]},{\"wait\":12},", new double[] {14.6, 8.3, 44.2}, false, new Vec3(14.6, 8.3, 44.2)),
            // Whole numbers name a block: its middle, feet on the floor below.
            new Leg("onto the floor, whole numbers", "", new double[] {30, 2, 30}, true, new Vec3(30.5, 2, 30.5)));

    @GameTest(template = "floor", batch = "gm_bot_flight", timeoutTicks = 4000, skyAccess = true)
    public static void flightEndsAtRestWhereTold(GameTestHelper h) {
        Bot bot = spawn(h, "GmFlyExact");
        GmBotHandsGameTests.noStrays(h, List.of()); // A mob would push the bot.
        CompletableFuture<JsonElement> up = act(h, "GmFlyExact", "{\"fly\":true},{\"hold\":\"jump\",\"ticks\":8},{\"wait\":30}");
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> results(up));
        double[] worst = new double[4];
        for (Leg leg : LEGS) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
            Vec3[] at = new Vec3[3];
            double[] aside = {0};
            seq = seq.thenExecute(() -> {
                at[0] = bot.player().position();
                f[0] = act(h, "GmFlyExact", leg.before + walkTo(h, leg.to, ",\"sprint\":" + leg.sprint));
                Vec3 to = h.absoluteVec(new Vec3(leg.rest.x, Double.isNaN(leg.rest.y) ? 0 : leg.rest.y, leg.rest.z));
                at[2] = Double.isNaN(leg.rest.y) ? new Vec3(to.x, at[0].y, to.z) : to;
            }).thenWaitUntil(() -> {
                // Checked every tick: how far from the straight line the bot is.
                Vec3 way = at[2].subtract(at[0]).normalize(), from = bot.player().position().subtract(at[0]);
                if (leg.before.isEmpty()) aside[0] = Math.max(aside[0], from.subtract(way.scale(from.dot(way))).length());
                results(f[0]);
                at[1] = bot.player().position();
            }).thenIdle(20).thenExecute(() -> {
                JsonArray all = results(f[0]);
                JsonObject r = all.get(all.size() - 1).getAsJsonObject();
                Vec3 off = bot.player().position().subtract(at[2]);
                double flat = off.horizontalDistance(), height = Math.abs(off.y), after = bot.player().position().distanceTo(at[1]);
                String line = String.format(Locale.ROOT, "%s: %.2f off flat, %.2f in height, moved %.3f after the step, %.2f aside of the line; %s", leg.name, flat, height, after, aside[0], r);
                LogUtils.getLogger().info("Almighty #689 flight: {}", line);
                int i = leg.sprint ? 2 : 0;
                worst[i] = Math.max(worst[i], flat);
                worst[i + 1] = Math.max(worst[i + 1], height);
                check(flat <= FLAT && height <= HEIGHT, line);
                check(aside[0] <= LINE, "it flies straight: " + line);
                check(after < 0.01, "the step ends at rest: " + line);
                check(r.get("reached").getAsBoolean() && !r.has("reason"), line);
                check(Math.abs(r.get("distance_left").getAsDouble() - off.length()) < 0.02, "distance_left is taken at rest: " + line);
                check(bot.player().getAbilities().flying, "it still flies: " + line);
            });
        }
        seq.thenExecute(() -> {
            LogUtils.getLogger().info(String.format(Locale.ROOT, "Almighty #689 flight: worst of %d legs: no sprint %.2f flat, %.2f height; sprint %.2f flat, %.2f height",
                    LEGS.size(), worst[0], worst[1], worst[2], worst[3]));
            leave(h, "GmFlyExact");
        }).thenSucceed();
    }

    /** A wall in the way ends in {@code stuck}, a short time limit says so; both are read at rest, and nothing stays held. */
    @GameTest(template = "floor", batch = "gm_bot_flight_ends", timeoutTicks = 2000, skyAccess = true)
    public static void flightThatCannotArriveSaysWhy(GameTestHelper h) {
        for (int y = 2; y <= 11; y++) for (int z = 2; z <= 18; z++) h.setBlock(new BlockPos(20, y, z), Blocks.STONE);
        Bot bot = spawn(h, "GmFlyStuck");
        GmBotHandsGameTests.noStrays(h, List.of()); // A mob would push the bot.
        CompletableFuture<JsonElement> wall = act(h, "GmFlyStuck", "{\"fly\":true}," + walkTo(h, new double[] {30.5, 4.5, 10.5}, ""));
        @SuppressWarnings({"unchecked", "rawtypes"})
        CompletableFuture<JsonElement>[] f = new CompletableFuture[2];
        Vec3[] at = new Vec3[1];
        h.startSequence().thenWaitUntil(() -> results(wall)).thenExecute(() -> {
            JsonObject r = results(wall).get(1).getAsJsonObject();
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().equals("stuck"), "a wall: " + r);
            check(r.get("distance_left").getAsDouble() > 10, "a wall: " + r);
            f[0] = act(h, "GmFlyStuck", walkTo(h, new double[] {5.5, 6.5, 50.5}, ",\"sprint\":true,\"max_ticks\":25"));
        }).thenWaitUntil(() -> {
            results(f[0]);
            at[0] = bot.player().position();
        }).thenIdle(20).thenExecute(() -> {
            JsonObject r = results(f[0]).get(0).getAsJsonObject();
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().equals("did not arrive within 25 ticks"), "a time limit: " + r);
            check(bot.player().position().distanceTo(at[0]) < 0.01, "a time limit ends at rest too: " + r);
            check(held(h).equals("[]"), "nothing stays held: " + held(h));
            // Replaced in the middle of the way: the new program finds no key down.
            f[0] = act(h, "GmFlyStuck", walkTo(h, new double[] {50.5, 8.5, 50.5}, ""));
        }).thenIdle(10).thenExecute(() -> {
            check(held(h).contains("forward"), "on its way: " + held(h));
            f[1] = call(h, "bot.act", params("{\"name\":\"GmFlyStuck\",\"actions\":[{\"wait\":1}],\"replace\":true,\"wait\":50}"));
            check(held(h).equals("[]"), "a replaced flight lets its keys go: " + held(h));
        }).thenWaitUntil(() -> results(f[1])).thenIdle(60).thenExecute(() -> {
            // Moved by something else, further off than it was: it goes on from there, and that is not being stuck.
            f[0] = act(h, "GmFlyStuck", walkTo(h, new double[] {5.5, 8.5, 50.5}, ""));
        }).thenIdle(30).thenExecute(() -> {
            Vec3 v = h.absoluteVec(new Vec3(58.5, 8.5, 50.5));
            bot.player().teleportTo(v.x, v.y, v.z);
        }).thenWaitUntil(() -> results(f[0])).thenExecute(() -> {
            JsonObject r = results(f[0]).get(0).getAsJsonObject();
            check(r.get("reached").getAsBoolean(), "after a teleport: " + r);
            // No longer flying in the middle of the way: said, and the way is not walked on.
            f[1] = act(h, "GmFlyStuck", walkTo(h, new double[] {50.5, 8.5, 50.5}, ""));
        }).thenIdle(10).thenExecute(() -> bot.player().setGameMode(net.minecraft.world.level.GameType.SURVIVAL)).thenWaitUntil(() -> results(f[1])).thenExecute(() -> {
            JsonObject r = results(f[1]).get(0).getAsJsonObject();
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().equals("the bot no longer flies"), "flight taken away: " + r);
            leave(h, "GmFlyStuck");
        }).thenSucceed();
    }

    private static Bot spawn(GameTestHelper h, String name) {
        Vec3 v = h.absoluteVec(new Vec3(5.5, 2, 10.5));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":[%s,%s,%s],\"yaw\":-90,\"gamemode\":\"creative\"}", name, v.x, v.y, v.z)));
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    private static String held(GameTestHelper h) {
        return gm(h).bots().find("GmFlyStuck").describe(0).get("keys").toString();
    }

    private static void leave(GameTestHelper h, String name) {
        now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    /** The step for a goal in test coordinates; whole numbers stay whole. */
    private static String walkTo(GameTestHelper h, double[] to, String more) {
        BlockPos o = h.absolutePos(BlockPos.ZERO);
        String x = number(o.getX() + to[0]), z = number(o.getZ() + to[to.length - 1]);
        return "{\"walk_to\":[" + x + "," + (to.length == 3 ? number(o.getY() + to[1]) + "," : "") + z + "]" + more + "}";
    }

    private static String number(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : String.format(Locale.ROOT, "%.3f", v);
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String steps) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":[%s],\"wait\":50}", name, steps));
    }

    private static JsonArray results(CompletableFuture<JsonElement> f) {
        if (!f.isDone()) throw new GameTestAssertException("still flying");
        JsonObject r = f.join().getAsJsonObject();
        check(r.get("state").getAsString().equals("done"), "program: " + r);
        return r.getAsJsonArray("results");
    }
}
