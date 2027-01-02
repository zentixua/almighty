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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.world.Areas;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    @GameTest(template = "field", batch = "gm_bot_flight", timeoutTicks = 4000, skyAccess = true)
    public static void flightEndsAtRestWhereTold(GameTestHelper h) {
        Bot bot = spawn(h, "GmFlyExact");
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
                check(after < 0.9, "the step ends when it is as good as at rest: " + line);
                check(r.get("reached").getAsBoolean() && !r.has("reason"), line);
                double told = r.get("distance_left").getAsDouble();
                check(told < 0.61 && Math.abs(told - at[1].distanceTo(at[2])) < 0.4, "distance_left is that of the end, within reach: " + line);
                check(bot.player().getAbilities().flying, "it still flies: " + line);
            });
        }
        seq.thenExecute(() -> {
            LogUtils.getLogger().info(String.format(Locale.ROOT, "Almighty #689 flight: worst of %d legs: no sprint %.2f flat, %.2f height; sprint %.2f flat, %.2f height",
                    LEGS.size(), worst[0], worst[1], worst[2], worst[3]));
            leave(h, "GmFlyExact");
        }).thenSucceed();
    }

    /** One hop of {@link #flightArrivesAndIsDone}: how far it goes from where it hovers, by whom, and what is measured. */
    private static final class Hop {
        final String name;
        final float speed;
        final Vec3 way;
        final boolean sprint, wall;
        /** The distance asked for, and the size of the body. */
        double within = 0.6, size = 1;
        Vec3 from, to;
        CompletableFuture<JsonElement> done;
        /** Ticks until the bot is first within the distance asked for, and until the step is over; how far it went past; what it touched. */
        int there, ticks;
        double past;
        boolean touched;

        Hop(String name, float speed, double x, double y, double z, boolean sprint, boolean wall) {
            this.name = String.format(Locale.ROOT, "speed %.2f, %s%s%s", speed, name, sprint ? ", sprint" : "", wall ? ", beside a wall" : "");
            this.speed = speed;
            this.way = new Vec3(x, y, z);
            this.sprint = sprint;
            this.wall = wall;
        }

        Hop with(double within, double size) {
            this.within = within;
            this.size = size;
            return this;
        }
    }

    /** An ordinary body's speed in flight, a slow and a fast one. */
    private static final float[] SPEEDS = {0.05F, 0.02F, 0.15F};
    /** The promise: once the bot is where it was sent, the step is over within half a second, however fast the bot flies. */
    private static final int BRAKES = 10;

    /**
     * A hop is over when the bot is there, not when the last of its glide has died away; it does not go past the point, touches
     * no wall right behind it, and stays within reach with its keys up. For a body of any speed and size, over any distance.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_hops", timeoutTicks = 12000, skyAccess = true)
    public static void flightArrivesAndIsDone(GameTestHelper h) {
        List<Hop> hops = new java.util.ArrayList<>();
        for (float speed : SPEEDS) {
            for (double n : new double[] {1, 2, 5, 10, 40}) {
                hops.add(new Hop(n + " across", speed, n, 0, 0, false, false));
                hops.add(new Hop(n + " across", speed, n, 0, 0, true, false));
            }
            hops.add(new Hop("5 sideways", speed, 0, 0, 5, false, false));
            hops.add(new Hop("10 aslant", speed, -7, 3, 7, false, false));
            for (double n : new double[] {1, 2, 5, 10, -1, -2, -5, -10}) hops.add(new Hop(n + " up", speed, 0, n, 0, false, false));
            hops.add(new Hop("5 across", speed, 5, 0, 0, false, true));
            hops.add(new Hop("5 across", speed, 5, 0, 0, true, true));
            hops.add(new Hop("20 across", speed, 20, 0, 0, true, true));
            hops.add(new Hop("20 across", speed, 20, 0, 0, true, false).with(3, 1));
            hops.add(new Hop("10 aslant", speed, -7, 3, 7, false, false).with(3, 1));
            hops.add(new Hop("2 across", speed, 2, 0, 0, false, false).with(3, 1));
            hops.add(new Hop("5 across", speed, 5, 0, 0, false, false).with(0.1, 1));
            hops.add(new Hop("5 across", speed, 5, 0, 0, true, false).with(0.6, 3));
        }
        Bot bot = spawn(h, "GmFlyHops");
        CompletableFuture<JsonElement> up = act(h, "GmFlyHops", "{\"fly\":true}");
        int[] at = {-1, 0};
        List<String> wrong = new java.util.ArrayList<>();
        // The hop is watched from here and begun by the sequence, in ticks of the game.
        h.onEachTick(() -> {
            if (at[0] < 0 || at[0] >= hops.size() || !bot.online()) return;
            Hop hop = hops.get(at[0]);
            if (hop.done == null) return;
            Vec3 pos = bot.player().position();
            if (!hop.done.isDone()) hop.ticks++;
            if (hop.there == 0 && pos.distanceTo(hop.to) <= hop.within) hop.there = Math.max(1, hop.ticks);
            hop.past = Math.max(hop.past, pos.subtract(hop.to).dot(hop.way.normalize()));
            hop.touched |= bot.player().horizontalCollision;
        });
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> results(up));
        for (int i = 0; i < hops.size(); i++) {
            Hop hop = hops.get(i);
            int n = i;
            seq = seq.thenExecute(() -> {
                Vec3 from = h.absoluteVec(new Vec3(10.5, 20, 20.5));
                for (int y = 18; y < 24; y++) for (int z = 18; z < 24; z++) {
                    // The near face half a block behind the point: an ordinary body, 0.6 wide, has 0.2 blocks to spare.
                    if (hop.wall) h.setBlock(new BlockPos((int) (10 + hop.way.x) + 1, y, z), Blocks.STONE);
                }
                bot.player().setDeltaMovement(Vec3.ZERO);
                bot.player().teleportTo(from.x, from.y, from.z);
                bot.player().getAbilities().setFlyingSpeed(hop.speed);
                bot.player().getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.SCALE).setBaseValue(hop.size);
            }).thenIdle(2).thenExecute(() -> {
                hop.from = bot.player().position();
                hop.to = hop.from.add(hop.way);
                BlockPos o = h.absolutePos(BlockPos.ZERO);
                hop.done = act(h, "GmFlyHops", walkTo(h, new double[] {hop.to.x - o.getX(), hop.to.y - o.getY(), hop.to.z - o.getZ()}, ",\"within\":" + hop.within + ",\"sprint\":" + hop.sprint));
                at[0] = n;
            }).thenWaitUntil(() -> results(hop.done)).thenIdle(40).thenExecute(() -> {
                JsonObject r = results(hop.done).get(0).getAsJsonObject();
                double rest = bot.player().position().distanceTo(hop.to);
                int ticks = r.get("ticks").getAsInt();
                String line = String.format(Locale.ROOT, "%s, within %.1f, size %.0f: %d ticks, there after %d, %.2f past, at rest %.2f off%s; %s", hop.name, hop.within, hop.size, ticks, hop.there, hop.past, rest, hop.touched ? ", touched" : "", r);
                LogUtils.getLogger().info("Almighty flight hop: {}", line);
                if (!r.get("reached").getAsBoolean() || ticks - hop.there > BRAKES || hop.past > FLAT || hop.wall && hop.touched || rest > hop.within) wrong.add(line);
                if (hop.wall) for (int y = 18; y < 24; y++) for (int z = 18; z < 24; z++) h.setBlock(new BlockPos((int) (10 + hop.way.x) + 1, y, z), Blocks.AIR);
            });
        }
        seq.thenExecute(() -> {
            leave(h, "GmFlyHops");
            check(wrong.isEmpty(), wrong.size() + " of " + hops.size() + " hops: " + wrong);
        }).thenSucceed();
    }

    /** One flight to a point the body cannot quite touch, all in test coordinates. */
    private record Held(String name, Vec3 from, double[] to, boolean sprint) {}

    /**
     * A point inside a block the bot stands on or against, as whole numbers name it over a slab: what the block keeps from the
     * bot is not waited for, and the bot does not slide out of reach while it touches the floor.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_held_off", timeoutTicks = 8000, skyAccess = true)
    public static void aFloorHigherThanAskedIsArrivedAt(GameTestHelper h) {
        for (int x = 8; x < 42; x++) for (int z = 43; z < 48; z++) h.setBlock(new BlockPos(x, 2, z), Blocks.STONE_SLAB);
        for (int y = 4; y < 9; y++) for (int z = 18; z < 24; z++) h.setBlock(new BlockPos(26, y, z), Blocks.STONE);
        List<Held> all = new java.util.ArrayList<>();
        for (int i = 0; i < 14; i++) for (double y : new double[] {2.5, 3, 5, 7}) {
            // Every start a little further off, so that the glide meets the slab at another place of its way.
            all.add(new Held("a slab", new Vec3(9.13 + 0.57 * i, y, 45.5), new double[] {18 + i, 2, 45}, i % 2 == 0));
        }
        for (boolean sprint : new boolean[] {false, true}) for (double x : new double[] {25.8, 25.95, 26}) {
            all.add(new Held("a wall's face", new Vec3(10.5, 5, 20.5), new double[] {x, 5.25, 20.5}, sprint));
        }
        Bot bot = spawn(h, "GmFlyHeldOff");
        CompletableFuture<JsonElement> up = act(h, "GmFlyHeldOff", "{\"fly\":true}");
        List<String> wrong = new java.util.ArrayList<>();
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> results(up));
        for (Held one : all) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
            int[] ticks = {0, 0};
            double half = one.to[0] == Math.rint(one.to[0]) && one.to[1] == 2 ? 0.5 : 0;
            Vec3 to = h.absoluteVec(new Vec3(one.to[0] + half, one.to[1], one.to[2] + half));
            seq = seq.thenExecute(() -> {
                Vec3 from = h.absoluteVec(one.from);
                bot.player().setDeltaMovement(Vec3.ZERO);
                bot.player().teleportTo(from.x, from.y, from.z);
                f[0] = act(h, "GmFlyHeldOff", walkTo(h, one.to, ",\"sprint\":" + one.sprint));
            }).thenWaitUntil(() -> {
                ticks[0]++;
                if (ticks[1] == 0 && bot.player().position().distanceTo(to) <= 0.6) ticks[1] = ticks[0];
                results(f[0]);
            }).thenIdle(30).thenExecute(() -> {
                JsonObject r = results(f[0]).get(0).getAsJsonObject();
                double rest = bot.player().position().distanceTo(to);
                String line = String.format(Locale.ROOT, "%s from %s: there after %d, at rest %.2f off; %s", one.name, one.from, ticks[1], rest, r);
                LogUtils.getLogger().info("Almighty flight held off: {}", line);
                if (!r.get("reached").getAsBoolean() || r.get("ticks").getAsInt() - ticks[1] > BRAKES || rest > 0.6) wrong.add(line);
            });
        }
        seq.thenExecute(() -> {
            leave(h, "GmFlyHeldOff");
            check(wrong.isEmpty(), wrong.size() + " of " + all.size() + ": " + wrong);
        }).thenSucceed();
    }

    /** Down off a roof the straight line leads through: the bot slides along it to the edge and goes down there, without hopping. */
    @GameTest(template = "field", batch = "gm_bot_flight_roof", timeoutTicks = 3000, skyAccess = true)
    public static void offARoofWithoutHopping(GameTestHelper h) {
        for (int x = 8; x < 28; x++) for (int z = 18; z < 24; z++) h.setBlock(new BlockPos(x, 12, z), Blocks.STONE);
        Bot bot = spawn(h, "GmFlyRoof");
        CompletableFuture<JsonElement> up = act(h, "GmFlyRoof", "{\"fly\":true}");
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> results(up));
        for (double from : new double[] {13, 14.2}) for (double to : new double[] {4, 8}) for (boolean sprint : new boolean[] {false, true}) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
            double[] last = {0, 0};
            int[] turns = {0};
            seq = seq.thenExecute(() -> {
                Vec3 at = h.absoluteVec(new Vec3(9.5, from, 20.5));
                bot.player().setDeltaMovement(Vec3.ZERO);
                bot.player().teleportTo(at.x, at.y, at.z);
                last[0] = at.y;
                f[0] = act(h, "GmFlyRoof", walkTo(h, new double[] {34.5, to, 20.5}, ",\"sprint\":" + sprint));
            }).thenWaitUntil(() -> {
                double moved = bot.player().getY() - last[0];
                last[0] += moved;
                if (Math.abs(moved) > 0.01) {
                    if (last[1] * moved < 0) turns[0]++;
                    last[1] = moved;
                }
                results(f[0]);
            }).thenExecute(() -> {
                String line = String.format(Locale.ROOT, "from %.1f to %.1f%s: %d turns up or down; %s", from, to, sprint ? ", sprint" : "", turns[0], results(f[0]));
                LogUtils.getLogger().info("Almighty flight roof: {}", line);
                check(results(f[0]).get(0).getAsJsonObject().get("reached").getAsBoolean(), line);
                // Up again once at the most, should it come down a little below the line.
                check(turns[0] <= 2, "it hops: " + line);
            });
        }
        seq.thenExecute(() -> leave(h, "GmFlyRoof")).thenSucceed();
    }

    /** Somebody who only fidgets is come to within {@code within}, also by a body whose single press carries it further than that. */
    @GameTest(template = "field", batch = "gm_bot_flight_fidgets", timeoutTicks = 2000, skyAccess = true)
    public static void somebodyWhoFidgetsIsComeTo(GameTestHelper h) {
        Bot bot = spawn(h, "GmFlyFidgets");
        CompletableFuture<JsonElement> up = act(h, "GmFlyFidgets", "{\"fly\":true}");
        var whom = h.spawn(Gt.ARMOR_STAND, new BlockPos(45, 20, 32));
        whom.setNoGravity(true);
        int[] tick = {0};
        h.onEachTick(() -> whom.setPos(whom.getX() + (++tick[0] % 2 == 0 ? 0.05 : -0.05), whom.getY(), whom.getZ()));
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> results(up));
        for (float speed : SPEEDS) for (int within : new int[] {1, 2}) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
            seq = seq.thenExecute(() -> {
                Vec3 from = h.absoluteVec(new Vec3(12.5, 20, 32.5));
                bot.player().setDeltaMovement(Vec3.ZERO);
                bot.player().teleportTo(from.x, from.y, from.z);
                bot.player().getAbilities().setFlyingSpeed(speed);
                f[0] = act(h, "GmFlyFidgets", "{\"walk_to\":\"" + whom.getStringUUID() + "\",\"within\":" + within + ",\"max_ticks\":260}");
            }).thenWaitUntil(() -> results(f[0])).thenExecute(() -> {
                LogUtils.getLogger().info("Almighty flight fidgets: speed {}, within {}: {}", speed, within, results(f[0]));
                check(results(f[0]).get(0).getAsJsonObject().get("reached").getAsBoolean(), "speed " + speed + ", within " + within + ": " + results(f[0]));
            });
        }
        seq.thenExecute(() -> {
            leave(h, "GmFlyFidgets");
            whom.discard();
        }).thenSucceed();
    }

    /** Ten hops in one program, a click after each, as a builder works: every click lands, and the bot is never long without one. */
    @GameTest(template = "field", batch = "gm_bot_flight_chain", timeoutTicks = 3000, skyAccess = true)
    public static void aBuilderFliesAndClicksWithoutHanging(GameTestHelper h) {
        int count = 10;
        StringBuilder steps = new StringBuilder("{\"fly\":true},{\"hold\":\"jump\",\"ticks\":6},{\"wait\":30}");
        BlockPos[] blocks = new BlockPos[count];
        for (int i = 0; i < count; i++) {
            blocks[i] = new BlockPos(9 + 5 * i, 3, i % 2 == 0 ? 14 : 18);
            h.setBlock(blocks[i], Blocks.STONE);
            BlockPos b = h.absolutePos(blocks[i]);
            steps.append(',').append(walkTo(h, new double[] {blocks[i].getX() + 0.5, 4.2, 16.5}, "")).append(",{\"click\":\"attack\",\"at\":[" + b.getX() + "," + b.getY() + "," + b.getZ() + "]}");
        }
        spawn(h, "GmFlyChain", 5.5, 16.5);
        CompletableFuture<JsonElement> f = act(h, "GmFlyChain", steps.toString());
        int[] ticks = {0, 0, 0, 0};
        h.onEachTick(() -> {
            ticks[0]++;
            int gone = 0;
            for (BlockPos b : blocks) if (h.getBlockState(b).isAir()) gone++;
            if (gone > ticks[1]) {
                // The first is the way there.
                if (ticks[1] > 0) ticks[3] = Math.max(ticks[3], ticks[0] - ticks[2]);
                ticks[1] = gone;
                ticks[2] = ticks[0];
            }
        });
        h.startSequence().thenWaitUntil(() -> results(f)).thenExecute(() -> {
            JsonArray all = results(f);
            int flown = 0;
            for (JsonElement e : all) if (e.getAsJsonObject().has("reached")) flown += e.getAsJsonObject().get("ticks").getAsInt();
            LogUtils.getLogger().info("Almighty flight chain: {} hops in {} ticks, {} between two clicks at most; {}", count, flown, ticks[3], all);
            leave(h, "GmFlyChain");
            check(ticks[1] == count, "every click lands: " + ticks[1] + ", " + all);
            // Even a player who never lets go of the key flies half a block a tick.
            check(ticks[3] <= 40, "a hop of 5 blocks and its click in two seconds: " + ticks[3]);
        }).thenSucceed();
    }

    /** A point walled in ends in {@code no way found}, a short time limit says so; both are read at rest, and nothing stays held. */
    @GameTest(template = "field", batch = "gm_bot_flight_ends", timeoutTicks = 2000, skyAccess = true)
    public static void flightThatCannotArriveSaysWhy(GameTestHelper h) {
        box(h, 27, 34);
        Bot bot = spawn(h, "GmFlyStuck");
        CompletableFuture<JsonElement> wall = act(h, "GmFlyStuck", "{\"fly\":true}," + walkTo(h, new double[] {30.5, 4.5, 10.5}, ""));
        @SuppressWarnings({"unchecked", "rawtypes"})
        CompletableFuture<JsonElement>[] f = new CompletableFuture[2];
        Vec3[] at = new Vec3[1];
        h.startSequence().thenWaitUntil(() -> results(wall)).thenExecute(() -> {
            JsonObject r = results(wall).get(1).getAsJsonObject();
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().equals("no way found"), "walled in: " + r);
            check(r.get("distance_left").getAsDouble() > 10, "walled in: " + r);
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

    /**
     * To someone in flight (#770), who flies, turns, walks and stops: one who follows stays close and does not fly into
     * them, one plain {@code walk_to} ends once it is there though they move on, and both come to rest beside them.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_follow", timeoutTicks = 6000, skyAccess = true)
    public static void fliesAlongWithSomeone(GameTestHelper h) {
        Bot lead = spawn(h, "GmFlyLead", 12.5, 10.5), friend = spawn(h, "GmFlyFriend", 5.5, 10.5), late = spawn(h, "GmFlyLate", 5.5, 14.5);
        String up = "{\"fly\":true},{\"hold\":\"jump\",\"ticks\":4},{\"wait\":20},";
        CompletableFuture<JsonElement> way = act(h, "GmFlyLead", up + walkTo(h, new double[] {50.5, 9.5, 12.5}, "") + "," + walkTo(h, new double[] {50.5, 5.5, 50.5}, ",\"sprint\":true")
                + "," + walkTo(h, new double[] {20.5, 14.5, 30.5}, "") + "," + walkTo(h, new double[] {20, 2, 20}, "") + ",{\"fly\":false}," + walkTo(h, new double[] {50.5, 2, 12.5}, ""));
        CompletableFuture<JsonElement> met = act(h, "GmFlyLate", up + "{\"walk_to\":\"GmFlyLead\",\"sprint\":true}");
        CompletableFuture<JsonElement> along = act(h, "GmFlyFriend", up + "{\"walk_to\":\"GmFlyLead\",\"follow\":true,\"sprint\":true,\"max_ticks\":1200}");
        double[] range = {Double.MAX_VALUE, 0};
        int[] ticks = {0, 0};
        h.onEachTick(() -> {
            if (!lead.online() || !friend.online() || way.isDone()) return;
            double off = friend.player().position().distanceTo(lead.player().position());
            if (++ticks[0] > 80) range[1] = Math.max(range[1], off);
            range[0] = Math.min(range[0], off);
            if (met.isDone() && ticks[1] == 0) ticks[1] = ticks[0];
        });
        h.startSequence().thenWaitUntil(() -> results(way)).thenIdle(60).thenExecute(() -> {
            double off = friend.player().position().distanceTo(lead.player().position());
            LogUtils.getLogger().info("Almighty #770 flight: {} ticks, between {} and {} off, caught after {}, at the end {} off; {}", ticks[0], range[0], range[1], ticks[1], off, results(met));
            // As fast as each other, two that sprint never close the gap they had at the start.
            // Where the leader brakes hard the one behind comes nearest; two bodies are 0.6 wide, so they do not touch.
            check(range[0] > 0.6 && range[1] < 7, "stays close, not in them: " + range[0] + " to " + range[1]);
            check(off <= 2 && friend.player().getDeltaMovement().horizontalDistance() < 0.01, "at rest beside them: " + off + ", " + friend.player().getDeltaMovement());
            check(ticks[1] > 0, "caught while they moved");
            JsonArray caught = results(met);
            check(caught.get(caught.size() - 1).getAsJsonObject().get("reached").getAsBoolean(), "caught: " + caught);
        }).thenWaitUntil(() -> results(along)).thenExecute(() -> {
            JsonObject r = results(along).get(3).getAsJsonObject();
            for (String name : List.of("GmFlyLead", "GmFlyFriend", "GmFlyLate")) leave(h, name);
            check(r.get("reached").getAsBoolean() && r.get("distance_left").getAsDouble() <= 2, "with them until max_ticks: " + r);
        }).thenSucceed();
    }

    /**
     * After someone as fast as flight without sprint whose moves come unevenly, as a client's packets do: now and then none
     * in a tick and two in the next. The bot stays close and never flies into them, even {@code within} 1.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_uneven", timeoutTicks = 1500, skyAccess = true)
    public static void alongWithSomeoneWhoMovesUnevenly(GameTestHelper h) {
        Bot bot = spawn(h, "GmFlyUneven", 45.5, 32.5);
        var lead = h.spawn(Gt.ARMOR_STAND, new BlockPos(52, 8, 32));
        lead.setNoGravity(true);
        CompletableFuture<JsonElement> f = act(h, "GmFlyUneven", "{\"fly\":true},{\"hold\":\"jump\",\"ticks\":8},{\"wait\":20},{\"walk_to\":\"" + lead.getStringUUID()
                + "\",\"follow\":true,\"sprint\":true,\"within\":1,\"max_ticks\":900}");
        double[] range = {Double.MAX_VALUE, 0};
        int[] ticks = {0};
        h.onEachTick(() -> {
            if (f.isDone() || !bot.online()) return;
            // Round a circle 20 blocks wide each way, 0.54 blocks a tick; for two seconds in three every fourth packet is late.
            int n = ++ticks[0];
            if (n % 60 >= 40 || n % 4 != 1) {
                double turn = n * 0.54 / 20;
                Vec3 at = h.absoluteVec(new Vec3(32.5 + 20 * Math.cos(turn), 8, 32.5 + 20 * Math.sin(turn)));
                lead.setPos(at.x, at.y, at.z);
            }
            double off = bot.player().position().distanceTo(lead.position());
            // Once it has caught up, and before it lets go.
            if (n > 200 && n < 850) {
                range[0] = Math.min(range[0], off);
                range[1] = Math.max(range[1], off);
            }
        });
        h.startSequence().thenWaitUntil(() -> results(f)).thenExecute(() -> {
            LogUtils.getLogger().info("Almighty #770 uneven: between {} and {} off; {}", range[0], range[1], results(f));
            leave(h, "GmFlyUneven");
            lead.discard();
            check(range[0] > 0.8 && range[1] < 5, "close, never in them: " + range[0] + " to " + range[1]);
        }).thenSucceed();
    }

    /** Someone walled in, the bot itself, nobody, someone who leaves: each ends with its reason, at rest. */
    @GameTest(template = "field", batch = "gm_bot_flight_whom", timeoutTicks = 3000, skyAccess = true)
    public static void flightToNobodySaysWhy(GameTestHelper h) {
        box(h, 27, 34);
        Bot bot = spawn(h, "GmFlyWhom", 5.5, 10.5);
        spawn(h, "GmFlyGoes", 30.5, 10.5);
        CompletableFuture<JsonElement> f = act(h, "GmFlyWhom", "{\"fly\":true},{\"walk_to\":\"GmNobody\"},{\"walk_to\":\"GmFlyWhom\"},{\"walk_to\":\"GmFlyGoes\"},"
                + "{\"walk_to\":\"GmFlyGoes\",\"follow\":true}," + walkTo(h, new double[] {5.5, 5.5, 10.5}, "") + ",{\"walk_to\":\"GmFlyGoes\",\"follow\":true}");
        h.startSequence().thenWaitUntil(() -> check(gm(h).bots().find("GmFlyWhom").describe(0).toString().contains("\"steps_done\":6"), "at the last step"))
                .thenIdle(8).thenExecute(() -> leave(h, "GmFlyGoes")).thenWaitUntil(() -> results(f)).thenExecute(() -> {
                    JsonArray r = results(f);
                    Vec3 v = bot.player().getDeltaMovement();
                    leave(h, "GmFlyWhom");
                    String[] why = {"is online", "the bot itself", "no way found", "no way found", null, "is online"};
                    for (int i = 0; i < why.length; i++) {
                        JsonObject step = r.get(i + 1).getAsJsonObject();
                        if (why[i] == null) continue;
                        check(!step.get("reached").getAsBoolean() && step.get("reason").getAsString().contains(why[i]), why[i] + ": " + r);
                        check(step.has("distance_left") == (i > 1), "a distance only to somebody: " + r);
                    }
                    check(v.length() < 0.01, "at rest: " + v);
                }).thenSucceed();
    }

    /** Someone who keeps moving, walled in: the bot tries again for a while and says so, though the goal is a new one each tick. */
    @GameTest(template = "field", batch = "gm_bot_flight_held", timeoutTicks = 3000, skyAccess = true)
    public static void heldBackFromSomeoneOnTheMove(GameTestHelper h) {
        box(h, 27, 54);
        spawn(h, "GmFlyHeld", 5.5, 10.5);
        spawn(h, "GmFlyPaces", 30.5, 10.5);
        StringBuilder paces = new StringBuilder("{\"wait\":1}");
        for (int i = 0; i < 10; i++) paces.append(",").append(walkTo(h, new double[] {i % 2 == 0 ? 50.5 : 30.5, 2, 10.5}, ""));
        act(h, "GmFlyPaces", paces.toString());
        CompletableFuture<JsonElement> f = act(h, "GmFlyHeld", "{\"fly\":true},{\"walk_to\":\"GmFlyPaces\",\"follow\":true,\"max_ticks\":800}");
        // Ticks run without pauses here and would outrun its searches, and the count of ticks below with them.
        h.onEachTick(Lookout::awaitSearches);
        h.startSequence().thenWaitUntil(() -> results(f)).thenExecute(() -> {
            JsonObject r = results(f).get(1).getAsJsonObject();
            leave(h, "GmFlyHeld");
            leave(h, "GmFlyPaces");
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().equals("no way found") && r.get("ticks").getAsInt() < 300, "they are walled in: " + r);
        }).thenSucceed();
    }

    /** Longer than being stuck takes, in ticks. */
    private static final int LONG = 100;

    /**
     * What stops a flight and is not being stuck (#757): its scope paused, when the keys go up and it glides out, and
     * chunks ahead that are not ready, when it hangs in the air as a client does. It flies on after both and arrives.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_waits", timeoutTicks = 40000, skyAccess = true)
    public static void flightWaitsOutAPauseAndMissingChunks(GameTestHelper h) throws Exception {
        Caller who = new Caller(Agents.of(Map.of("gm-fly", "p".repeat(32), "gm", "g".repeat(32))).get("gm-fly"), "test");
        invoke(h, who, "scope.open", "{\"name\":\"fly\"}");
        Vec3 v = h.absoluteVec(new Vec3(5.5, 2, 10.5));
        invoke(h, who, "bot.spawn", params("{\"name\":\"GmFlyWaits\",\"pos\":[%s,%s,%s],\"gamemode\":\"creative\"}", v.x, v.y, v.z).toString());
        Bot bot = gm(h).bots().find("GmFlyWaits");
        ChunkLoads.reset();
        // Up over the wall GameTest puts round the platform, then out over ground nobody has loaded.
        double[] to = {5.5, 60.5, -1200.5};
        var f = gm(h).dispatch().invoke(who, "bot.act", params("{\"name\":\"GmFlyWaits\",\"actions\":[{\"fly\":true},%s,%s],\"wait\":50}", walkTo(h, new double[] {5.5, 60.5, 10.5}, ""), walkTo(h, to, ",\"sprint\":true,\"max_ticks\":12000")));
        Vec3[] at = new Vec3[2];
        CountDownLatch free = new CountDownLatch(1);
        int[] hung = {0};
        // Ticks run faster here than chunks are made, so the bot waits for them on its own too.
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(bot.player().position().distanceTo(v) > 100, "on its way, at " + bot.player().position())).thenExecute(() -> {
            invoke(h, who, "scope.pause", "{\"name\":\"fly\"}");
        }).thenIdle(LONG).thenExecute(() -> at[0] = bot.player().position()).thenIdle(LONG).thenExecute(() -> {
            check(bot.player().position().distanceTo(at[0]) < 0.01 && bot.describe(0).get("keys").toString().equals("[]"), "it hangs still while paused");
            invoke(h, who, "scope.resume", "{\"name\":\"fly\"}");
        }).thenWaitUntil(() -> GmGameTests.inRealTime(bot.player().position().distanceTo(at[0]) > 5, "it flies on after the pause")).thenExecute(() -> {
            GmBotGameTests.holdWorkers(free);
        }).thenWaitUntil(() -> {
            // No chunk is made any more: soon the bot comes to where there is none.
            Vec3 now = bot.player().position();
            hung[0] = now.equals(at[1]) ? hung[0] + 1 : 0;
            at[1] = now;
            if (f.isDone()) free.countDown();
            check(!f.isDone(), "it goes on waiting: " + f);
            check(hung[0] > LONG, "still on ready ground, at " + now);
        }).thenExecute(free::countDown).thenWaitUntil(() -> GmGameTests.inRealTime(f.isDone(), "still flying, at " + bot.player().position())).thenExecute(() -> {
            JsonObject r = results(f).get(2).getAsJsonObject();
            leave(h, "GmFlyWaits");
            invoke(h, who, "scope.stop", "{\"name\":\"fly\"}");
            check(r.get("reached").getAsBoolean(), "it arrives: " + r);
            ChunkLoads.none();
        }).thenSucceed();
    }

    /**
     * At rest a hair inside of where its physics would read the next chunk, which is still being made: the key pressed in
     * this very tick carries it over that line, and the bot waits instead of holding the server up for the chunk.
     */
    @GameTest(template = "field", batch = "gm_bot_flight_border", timeoutTicks = 20000, skyAccess = true)
    public static void startingAtABorderLoadsNothing(GameTestHelper h) {
        Bot bot = spawn(h, "GmFlyBorder");
        ServerLevel level = h.getLevel();
        BlockPos far = h.absolutePos(new BlockPos(8, 60, 8)).offset(0, 0, -6000);
        int cx = far.getX() >> 4, cz = far.getZ() >> 4;
        CountDownLatch free = new CountDownLatch(1);
        CompletableFuture<JsonElement> up = act(h, "GmFlyBorder", "{\"fly\":true},{\"look\":[180,0]}");
        Areas.hold(level, cx, cz, ChunkStatus.FULL);
        Runnable tidy = () -> {
            free.countDown();
            if (gm(h).bots().find("GmFlyBorder") != null) leave(h, "GmFlyBorder");
            for (int z = cz - 1; z <= cz; z++) Areas.letGo(level, cx, z, ChunkStatus.FULL);
        };
        h.runAtTickTime(19990, tidy);
        Vec3 at = new Vec3((cx << 4) + 8.5, far.getY(), (cz << 4) + 1.03 + 0.3);
        h.startSequence().thenWaitUntil(() -> results(up)).thenWaitUntil(() -> GmGameTests.inRealTime(level.getChunkSource().getChunkNow(cx, cz) != null, "no ground yet")).thenExecute(() -> {
            GmBotGameTests.holdWorkers(free);
            // Should the bot make the server wait for the chunk, it gets it then, and the test fails by that.
            CompletableFuture.delayedExecutor(5, TimeUnit.SECONDS).execute(free::countDown);
            Areas.hold(level, cx, cz - 1, ChunkStatus.FULL);
        }).thenIdle(3).thenExecute(() -> {
            tidyUnless(tidy, level.getChunkSource().getChunkNow(cx, cz - 1) == null, "the next chunk is still being made");
            // The box, and one block more, is what the tick reads.
            bot.player().setDeltaMovement(Vec3.ZERO);
            bot.player().setPos(at.x, at.y, at.z);
            ChunkLoads.reset();
            act(h, "GmFlyBorder", "{\"hold\":\"forward\"}");
        }).thenIdle(5).thenExecute(() -> {
            tidyUnless(tidy, bot.describe(0).get("keys").toString().contains("forward") && bot.player().position().equals(at), "it waits, the key down: " + bot.player().position());
            free.countDown();
        }).thenWaitUntil(() -> GmGameTests.inRealTime(bot.player().getZ() < at.z - 2, "it flies on once the chunk is there")).thenExecute(() -> {
            tidy.run();
            ChunkLoads.none();
        }).thenSucceed();
    }

    /** A check in the middle of a sequence: a failed one ends the test there, so it cleans up first. */
    private static void tidyUnless(Runnable tidy, boolean ok, String message) {
        if (!ok) tidy.run();
        check(ok, message);
    }

    private static JsonElement invoke(GameTestHelper h, Caller who, String method, String json) {
        try {
            return now(gm(h).dispatch().invoke(who, method, params("%s", json)));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /** A closed room round z 10, from x to x, 6 high. */
    private static void box(GameTestHelper h, int from, int to) {
        for (int x = from; x <= to; x++) for (int y = 2; y <= 7; y++) for (int z = 7; z <= 14; z++) {
            if (x == from || x == to || y == 7 || z == 7 || z == 14) h.setBlock(new BlockPos(x, y, z), Blocks.STONE);
        }
    }

    private static Bot spawn(GameTestHelper h, String name) {
        return spawn(h, name, 5.5, 10.5);
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double z) {
        Vec3 v = h.absoluteVec(new Vec3(x, 2, z));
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
        return GmGameTests.steps(r);
    }
}
