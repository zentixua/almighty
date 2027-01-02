package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.world.Claims;
import ua.zentix.almighty.policy.Policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.clearAbove;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** {@code walk_to} in creative flight where the straight way is shut (#1111): round, over, in by a door, a hole or a window, and why not. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotFlightWayGameTests {
    private GmBotFlightWayGameTests() {}

    /** One flight in test coordinates; {@code why}: what the reason begins with where there is no way, else null. */
    private record Trip(String name, Vec3 from, Vec3 to, double size, float speed, boolean sprint, String why) {
        Trip(String name, Vec3 from, Vec3 to, String why) {
            this(name, from, to, 1, 0.05F, false, why);
        }
    }

    /** Four walls and a roof, 11 by 11, its inside 5 high. */
    private static void house(GameTestHelper h, int x, int z) {
        for (int dx = 0; dx <= 10; dx++) for (int dz = 0; dz <= 10; dz++) for (int y = 2; y <= 7; y++) {
            if (y == 7 || dx == 0 || dz == 0 || dx == 10 || dz == 10) h.setBlock(new BlockPos(x + dx, y, z + dz), Blocks.STONE);
        }
    }

    private static void place(GameTestHelper h, int x, int y, int z, String block) {
        BlockPos at = h.absolutePos(new BlockPos(x, y, z));
        run(h, "setblock " + at.getX() + " " + at.getY() + " " + at.getZ() + " " + block);
    }

    private static void run(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
    }

    @GameTest(template = "field", batch = "gm_bot_flight_way", timeoutTicks = 30000, skyAccess = true)
    public static void fliesRoundWhatIsInTheWay(GameTestHelper h) {
        Block air = Blocks.AIR;
        for (int y = 2; y <= 11; y++) for (int z = 2; z <= 18; z++) h.setBlock(new BlockPos(20, y, z), Blocks.STONE);
        // Open doorway; a hole in the roof; a window two high in mid-air; a shut door; closed.
        house(h, 30, 30);
        h.setBlock(new BlockPos(35, 2, 30), air);
        h.setBlock(new BlockPos(35, 3, 30), air);
        house(h, 45, 30);
        h.setBlock(new BlockPos(50, 7, 35), air);
        house(h, 12, 30);
        h.setBlock(new BlockPos(17, 4, 30), air);
        h.setBlock(new BlockPos(17, 5, 30), air);
        house(h, 30, 48);
        place(h, 35, 2, 48, "minecraft:oak_door[half=lower,facing=south]");
        place(h, 35, 3, 48, "minecraft:oak_door[half=upper,facing=south]");
        house(h, 12, 48);
        // A gentle rise over half blocks.
        for (int x = 30; x < 40; x++) for (int z = 8; z < 14; z++) place(h, x, 3, z, "minecraft:stone_slab");
        List<Trip> trips = new ArrayList<>();
        for (boolean sprint : new boolean[] {false, true}) trips.add(new Trip("round a wall", new Vec3(10.5, 4.5, 10.5), new Vec3(30.5, 4.5, 6.5), 1, 0.05F, sprint, null));
        trips.add(new Trip("over a house", new Vec3(35.5, 3, 25.5), new Vec3(35.5, 3, 44.5), null));
        trips.add(new Trip("in by the doorway", new Vec3(44, 12, 24), new Vec3(37.5, 2, 37.5), null));
        trips.add(new Trip("out by the doorway", new Vec3(37.5, 2, 37.5), new Vec3(35.5, 12, 44.5), null));
        trips.add(new Trip("in by the hole in the roof", new Vec3(44.5, 3, 26.5), new Vec3(48.5, 2, 33.5), null));
        trips.add(new Trip("out by the hole in the roof", new Vec3(48.5, 2, 33.5), new Vec3(44.5, 3, 26.5), null));
        for (int i = 0; i < 8; i++) {
            trips.add(new Trip("in by the window", new Vec3(14 + i, 2.1 + 0.83 * i, 25.2), new Vec3(15.5, 2.05 + 0.4 * i, 36.5), null));
            trips.add(new Trip("out by the window", new Vec3(15.5, 2.05 + 0.4 * i, 36.5), new Vec3(14 + i, 2.1 + 0.83 * i, 25.2), null));
        }
        trips.add(new Trip("in by a shut door", new Vec3(36.5, 3, 44.5), new Vec3(35.5, 2, 53.5), null));
        trips.add(new Trip("into a closed house", new Vec3(16.5, 3, 44.5), new Vec3(17.5, 3, 53.5), "no way found"));
        trips.add(new Trip("out of a closed house", new Vec3(17.5, 3, 53.5), new Vec3(16.5, 3, 44.5), "no way found"));
        for (int i = 0; i < 6; i++) trips.add(new Trip("a gentle rise over slabs", new Vec3(24.5 + 0.21 * i, 2.6, 10.5), new Vec3(45.5, 4.3, 11.5), null));
        trips.add(new Trip("a big one round a wall", new Vec3(8.5, 3, 10.5), new Vec3(27.5, 3, 10.5), 3, 0.05F, false, null));
        trips.add(new Trip("a big one in by the doorway", new Vec3(35.5, 3, 24.5), new Vec3(35.5, 2, 35.5), 3, 0.05F, false, "no way found for a body 1.8 wide"));
        trips.add(new Trip("a small one in by the window", new Vec3(16, 3, 25), new Vec3(15.5, 2, 36.5), 0.4, 0.05F, false, null));
        trips.add(new Trip("a fast one round a wall", new Vec3(10.5, 4.5, 10.5), new Vec3(30.5, 4.5, 6.5), 1, 0.15F, true, null));
        trips.add(new Trip("a fast one in by the doorway", new Vec3(44, 12, 24), new Vec3(37.5, 2, 37.5), 1, 0.15F, false, null));
        trips.add(new Trip("a fast one in by the window", new Vec3(16, 3, 25), new Vec3(15.5, 2, 36.5), 1, 0.15F, false, "no way found"));
        fly(h, "GmFlyWays", trips);
    }

    /** Every trip in turn, by one bot; which came out otherwise is named at the end. */
    private static void fly(GameTestHelper h, String name, List<Trip> trips) {
        Bot bot = spawn(h, name, 5.5, 5.5);
        CompletableFuture<JsonElement> up = act(h, name, "{\"fly\":true}");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence().thenWaitUntil(() -> done(up));
        for (Trip t : trips) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
            seq = seq.thenExecute(() -> {
                Vec3 at = h.absoluteVec(t.from);
                bot.player().getAttribute(Attributes.SCALE).setBaseValue(t.size);
                bot.player().refreshDimensions();
                bot.player().setPortalCooldown(t.name.startsWith("PORTAL") ? 0 : 300);
                bot.player().setDeltaMovement(Vec3.ZERO);
                bot.player().teleportTo(at.x, at.y, at.z);
                bot.player().getAbilities().setFlyingSpeed(t.speed);
            }).thenIdle(2).thenExecute(() -> f[0] = act(h, name, walkTo(h, t.to, ",\"max_ticks\":600,\"sprint\":" + t.sprint))).thenWaitUntil(() -> {
                Lookout.awaitSearches();
                done(f[0]);
            }).thenExecute(() -> {
                JsonObject r = done(f[0]).get(0).getAsJsonObject();
                String line = t.name + (t.sprint ? ", sprint" : "") + " from " + t.from + ": " + r;
                LogUtils.getLogger().info("Almighty flight way: {}", line);
                boolean right = t.why == null ? r.get("reached").getAsBoolean() : !r.get("reached").getAsBoolean() && r.get("reason").getAsString().startsWith(t.why);
                if (!right) wrong.add(line);
            });
        }
        seq.thenExecute(() -> {
            leave(h, name);
            clearAbove(h, 62, 24, 62);
            check(wrong.isEmpty(), wrong.size() + " of " + trips.size() + ": " + wrong);
        }).thenSucceed();
    }

    /** Grass and flowers are air to a body; what hurts is kept off, but for what the bot is in already or is sent into: every change of dimension ends in a portal. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_harm", timeoutTicks = 12000, skyAccess = true)
    public static void outOfAndIntoWhatIsNoWall(GameTestHelper h) {
        for (int x = 28; x < 42; x++) for (int z = 2; z < 16; z++) {
            place(h, x, 1, z, "minecraft:grass_block");
            place(h, x, 2, z, "minecraft:short_grass");
        }
        place(h, 8, 1, 14, "minecraft:grass_block");
        place(h, 8, 2, 14, "minecraft:poppy");
        for (int y = 1; y < 7; y++) for (int x = 10; x < 14; x++) if (x == 10 || x == 13 || y == 1 || y == 6) place(h, x, y, 5, "minecraft:obsidian");
        for (int y = 2; y < 6; y++) for (int x = 11; x < 13; x++) place(h, x, y, 5, "minecraft:nether_portal[axis=x]");
        place(h, 18, 2, 5, "minecraft:cobweb");
        place(h, 21, 1, 5, "minecraft:grass_block");
        place(h, 21, 2, 5, "minecraft:sweet_berry_bush[age=3]");
        place(h, 24, 2, 5, "minecraft:campfire");
        List<Trip> trips = new ArrayList<>();
        Vec3 off = new Vec3(5.5, 8, 5.5);
        trips.add(new Trip("into a meadow", off, new Vec3(35.5, 2, 9.5), null));
        trips.add(new Trip("up from a meadow", new Vec3(35.5, 2, 9.5), off, null));
        trips.add(new Trip("onto a poppy", off, new Vec3(8.5, 2, 14.5), null));
        for (double x : new double[] {12, 11.4, 12.6}) trips.add(new Trip("out of a portal", new Vec3(x, 2, 5.5), new Vec3(12, 6, 14.5), null));
        trips.add(new Trip("out of a portal and over it", new Vec3(12, 2, 5.5), new Vec3(12, 9, 5.5), null));
        for (double x : new double[] {18.5, 21.5}) {
            trips.add(new Trip("up out of what hurts", new Vec3(x, 2, 5.5), new Vec3(x, 9, 9.5), null));
            trips.add(new Trip("down into what hurts", new Vec3(x, 9, 9.5), new Vec3(x, 2, 5.5), null));
        }
        trips.add(new Trip("up off a campfire", new Vec3(24.5, 2.4375, 5.5), new Vec3(24.5, 9, 9.5), null));
        // Deep in it: more than the body touches is the same.
        for (int x = 40; x <= 48; x++) for (int z = 40; z <= 48; z++) for (int y = 2; y <= 9; y++) {
            boolean rim = x == 40 || z == 40 || x == 48 || z == 48 || y == 2;
            place(h, x, y, z, rim ? "minecraft:glass" : "minecraft:lava");
            place(h, x + 10, y, z, rim ? "minecraft:glass" : "minecraft:cobweb");
        }
        for (double x : new double[] {44.5, 54.5}) {
            trips.add(new Trip("up from the depth of what hurts", new Vec3(x, 3, 44.5), new Vec3(x, 14, 44.5), null));
            trips.add(new Trip("down to the depth of what hurts", new Vec3(x, 14, 44.5), new Vec3(x, 3, 44.5), null));
            trips.add(new Trip("out over the rim of what hurts", new Vec3(x, 3, 44.5), new Vec3(x, 4, 36.5), null));
        }
        // Past a portal and beside it, not through it; into it where that is what was asked. (A tenth of a block off: coming to rest it may sway by half of that.)
        trips.add(new Trip("PORTAL to where one stands in the line", new Vec3(12, 2, 1.5), new Vec3(12, 2.2, 9.5), null));
        trips.add(new Trip("PORTAL to right beside it from behind it", new Vec3(12, 2, 1.5), new Vec3(12, 2, 6.3), null));
        trips.add(new Trip("PORTAL from right beside it to behind it", new Vec3(12, 2, 6.42), new Vec3(12, 2, 1.5), null));
        trips.add(new Trip("PORTAL a big one to the block before it from behind it", new Vec3(12, 2, 2.6), new Vec3(12, 2, 6.5), 2, 0.05F, false, null));
        trips.add(new Trip("PORTAL into it", new Vec3(12, 2, 9.5), new Vec3(12.5, 2, 5.5), "the bot is in another dimension"));
        fly(h, "GmFlyHarm", trips);
    }

    /** Somebody who stands right beside a portal is followed as anybody: with room between, so nobody is pushed through it. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_beside", timeoutTicks = 4000, skyAccess = true)
    public static void keepsItsDistanceBesideAPortal(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        for (int y = 1; y < 7; y++) for (int x = 10; x < 14; x++) if (x == 10 || x == 13 || y == 1 || y == 6) place(h, x, y, 12, "minecraft:obsidian");
        for (int y = 2; y < 6; y++) for (int x = 11; x < 13; x++) place(h, x, y, 12, "minecraft:nether_portal[axis=x]");
        Bot whom = spawn(h, "GmFlyBeside", 12, 13.35), bot = spawn(h, "GmFlyFollows", 12, 24.5);
        double[] least = {99, 0};
        h.onEachTick(() -> {
            if (bot.player().level() == whom.player().level()) least[0] = Math.min(least[0], bot.player().distanceTo(whom.player()));
        });
        // From before the portal, then from behind it.
        CompletableFuture<JsonElement> f = act(h, "GmFlyFollows", "{\"fly\":true},{\"walk_to\":\"GmFlyBeside\",\"follow\":true,\"max_ticks\":200}," + walkTo(h, new Vec3(12, 2, 4.5), "")
                + ",{\"walk_to\":\"GmFlyBeside\",\"follow\":true,\"max_ticks\":300}");
        h.startSequence().thenWaitUntil(() -> done(f)).thenExecute(() -> {
            String line = String.format(Locale.ROOT, "nearest %.2f; %s", least[0], done(f));
            boolean here = whom.player().level() == h.getLevel() && bot.player().level() == h.getLevel();
            LogUtils.getLogger().info("Almighty flight way beside a portal: {}", line);
            leave(h, "GmFlyBeside");
            leave(h, "GmFlyFollows");
            check(here, "somebody went through the portal: " + line);
            check(least[0] > 1.2, "it came too near: " + line);
            check(done(f).get(1).getAsJsonObject().get("reached").getAsBoolean() && done(f).get(3).getAsJsonObject().get("reached").getAsBoolean(), "it stays with them: " + line);
        }).thenSucceed();
    }

    /** Two bots and eight, half of them in a hut and half outside, change places three times through its one doorway, in flight, on foot and mixed: nobody hangs in it. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_doorway", timeoutTicks = 8000, skyAccess = true)
    public static void fromBothSidesThroughOneDoorway(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        house(h, 20, 20);
        place(h, 25, 2, 20, "minecraft:air");
        place(h, 25, 3, 20, "minecraft:air");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence();
        for (String how : new String[] {"fly", "walk", "mixed"}) for (int n : new int[] {2, 8}) {
            List<Vec3[]> ways = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                double y = flies(how, i) ? 3 : 2;
                Vec3 in = new Vec3(22.2 + i / 2 * 1.8, y, 26), out = new Vec3(20.5 + i / 2 * 3, y, 14);
                ways.add(i % 2 == 0 ? new Vec3[] {in, out} : new Vec3[] {out, in});
            }
            // Two need about 240, which is as good as alone.
            seq = changePlaces(h, seq, how, ways, 350, wrong);
        }
        seq.thenExecute(() -> check(wrong.isEmpty(), wrong.toString())).thenSucceed();
    }

    /** Four on the floor and four on a roof change places three times by its one ladder. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_ladder", timeoutTicks = 8000, skyAccess = true)
    public static void upAndDownOneLadder(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        GmBotWalkGameTests.box(h, Blocks.STONE, 25, 2, 15, 40, 7, 40);
        for (int y = 2; y <= 7; y++) place(h, 24, y, 27, "minecraft:ladder[facing=west]");
        List<Vec3[]> ways = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Vec3 low = new Vec3(17.5, 2, 22.5 + i / 2 * 3), high = new Vec3(31.5, 8, 22.5 + i / 2 * 3);
            ways.add(i % 2 == 0 ? new Vec3[] {low, high} : new Vec3[] {high, low});
        }
        List<String> wrong = new ArrayList<>();
        changePlaces(h, h.startSequence(), "ladder", ways, 600, wrong).thenExecute(() -> check(wrong.isEmpty(), wrong.toString())).thenSucceed();
    }

    /**
     * Eight swimmers, half on each side of a wall in a pool, change places three times through its one gap. Sent to one point they then
     * make room for each other: too many in one place would be crushed ({@code maxEntityCramming}).
     */
    @GameTest(template = "field", batch = "gm_bot_flight_way_pool", timeoutTicks = 8000, skyAccess = true)
    public static void fromBothSidesOfAPool(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        GmBotWalkGameTests.box(h, Blocks.STONE, 10, 2, 20, 40, 5, 34);
        GmBotWalkGameTests.box(h, Blocks.WATER, 11, 2, 21, 39, 4, 33);
        GmBotWalkGameTests.box(h, Blocks.AIR, 11, 5, 21, 39, 5, 33);
        GmBotWalkGameTests.box(h, Blocks.STONE, 25, 2, 21, 25, 7, 33);
        GmBotWalkGameTests.box(h, Blocks.WATER, 25, 2, 27, 25, 4, 27);
        GmBotWalkGameTests.box(h, Blocks.AIR, 25, 5, 27, 25, 7, 27);
        List<Vec3[]> ways = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Vec3 west = new Vec3(17.5, 4, 22.5 + i / 2 * 3), east = new Vec3(33.5, 4, 22.5 + i / 2 * 3);
            ways.add(i % 2 == 0 ? new Vec3[] {west, east} : new Vec3[] {east, west});
        }
        List<String> wrong = new ArrayList<>();
        List<Bot> crowd = new ArrayList<>();
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        changePlaces(h, h.startSequence().thenIdle(20), "swim", ways, 900, wrong).thenExecute(() -> {
            for (int i = 0; i < 8; i++) {
                Vec3 at = h.absoluteVec(new Vec3(12.5 + i, 4, 22.5));
                Bot bot = spawn(h, "GmMeetCrowd" + i, 5.5, 5.5 + i);
                bot.player().teleportTo(at.x, at.y, at.z);
                crowd.add(bot);
                f.add(act(h, bot.name(), walkTo(h, new Vec3(17.5, 4, 28.5), "")));
            }
        }).thenWaitUntil(() -> f.forEach(GmBotFlightWayGameTests::done)).thenIdle(60).thenExecute(() -> {
            double least = 99;
            for (Bot a : crowd) for (Bot b : crowd) if (a != b) least = Math.min(least, a.player().distanceTo(b.player()));
            LogUtils.getLogger().info("Almighty bots meet: 8 swimmers at one point, nearest {}", least);
            crowd.forEach(bot -> leave(h, bot.name()));
            check(least > 0.3, "swimmers stay in one place: " + least);
            check(wrong.isEmpty(), wrong.toString());
        }).thenSucceed();
    }

    private static boolean flies(String how, int i) {
        return how.equals("fly") || how.equals("mixed") && i / 2 % 2 == 0;
    }

    /** Each bot goes its way there, back and there again, all at once; what does not arrive or takes longer than {@code most} ticks goes into {@code wrong}. */
    private static GameTestSequence changePlaces(GameTestHelper h, GameTestSequence seq, String how, List<Vec3[]> ways, int most, List<String> wrong) {
        int n = ways.size();
        // A name of its own each time: who comes back flies on if they flew when they left.
        String name = "GmMeet" + how + n + "_";
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        int[] ticks = {0};
        return seq.thenExecute(() -> {
            for (int i = 0; i < n; i++) {
                Vec3 from = ways.get(i)[0], to = ways.get(i)[1], at = h.absoluteVec(from);
                Bot bot = spawn(h, name + i, 5.5, 5.5 + i);
                bot.player().teleportTo(at.x, at.y, at.z);
                f.add(act(h, name + i, (flies(how, i) ? "{\"fly\":true}," : "{\"wait\":3},") + walkTo(h, to, "") + "," + walkTo(h, from, "") + "," + walkTo(h, to, "")));
            }
        }).thenWaitUntil(() -> {
            ticks[0]++;
            f.forEach(GmBotFlightWayGameTests::done);
        }).thenExecute(() -> {
            LogUtils.getLogger().info("Almighty bots meet: {} {}, 3 trips each, in {} ticks", n, how, ticks[0]);
            for (int i = 0; i < n; i++) {
                for (JsonElement step : done(f.get(i))) if (step.toString().contains("\"reached\":false")) wrong.add(n + " " + how + ": " + step);
                leave(h, name + i);
            }
            if (ticks[0] > most) wrong.add(n + " " + how + " took " + ticks[0] + " ticks");
        }).thenIdle(5);
    }

    /** Two bots push each other only while both rest; anybody else is pushed as ever, and a team's rule against it still holds. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_pushes", timeoutTicks = 2000, skyAccess = true)
    public static void botsPushEachOtherOnlyWhileBothRest(GameTestHelper h) {
        record Pair(String what, boolean flies, boolean otherFlies, String other, String rule, boolean pushed) {}
        List<Pair> all = List.of(new Pair("two bots in flight", true, true, "bot", null, false), new Pair("one in flight, one on foot", true, false, "bot", null, false),
                new Pair("two bots that stand", false, false, "bot", null, true), new Pair("one that stands and one on its way", false, false, "walker", null, false), new Pair("one in flight and a villager", true, false, "villager", null, true),
                new Pair("one on foot and a villager", false, false, "villager", null, true), new Pair("one in flight and a player", true, false, "player", null, true),
                new Pair("two that stand whose team does not push", false, false, "bot", "never", false), new Pair("one in flight and a villager, in a team that does not push", true, false, "villager", "never", false));
        run(h, "team add fly_push");
        run(h, "team modify fly_push collisionRule never");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence();
        for (Pair pair : all) {
            Bot[] bot = new Bot[1];
            seq = seq.thenExecute(() -> {
                bot[0] = spawn(h, "GmFlyPush", 10.5, 10.5);
                bot[0].player().getAbilities().flying = pair.flies;
                Vec3 at = h.absoluteVec(new Vec3(10.8, 2, 10.5));
                if (pair.other.equals("bot")) spawn(h, "GmFlyPushed", 10.8, 10.5).player().getAbilities().flying = pair.otherFlies;
                // Against its side and on past it: a push would take the one that stands along.
                if (pair.other.equals("walker")) {
                    spawn(h, "GmFlyPushed", 8.5, 10.7);
                    act(h, "GmFlyPushed", "{\"hold\":\"forward\",\"ticks\":18}");
                }
                if (pair.other.equals("villager")) run(h, String.format(Locale.ROOT, "summon minecraft:villager %.2f %.2f %.2f {NoAI:1b,Tags:[\"fly_push\"]}", at.x, at.y, at.z));
                if (pair.rule != null) {
                    run(h, "team join fly_push GmFlyPush");
                    run(h, "team join fly_push " + (pair.other.equals("bot") ? "GmFlyPushed" : "@e[tag=fly_push]"));
                }
            }).thenIdle(20).thenExecute(() -> {
                double off = bot[0].player().position().subtract(h.absoluteVec(new Vec3(10.5, 2, 10.5))).horizontalDistance();
                if (pair.other.equals("player")) {
                    // The server moves no body of a person's: what is asked is the push itself.
                    var somebody = h.makeMockPlayer(GameType.SURVIVAL);
                    Vec3 at = bot[0].player().position();
                    somebody.setPos(at.x + 0.3, at.y, at.z);
                    bot[0].player().push(somebody);
                    off = Math.min(bot[0].player().getDeltaMovement().horizontalDistance(), somebody.getDeltaMovement().horizontalDistance()) * 10;
                }
                String line = String.format(Locale.ROOT, "%s: %.2f off", pair.what, off);
                LogUtils.getLogger().info("Almighty flight way pushed: {}", line);
                if (off > 0.05 != pair.pushed) wrong.add(line);
                leave(h, "GmFlyPush");
                if (pair.other.equals("walker")) {
                    double past = gm(h).bots().find("GmFlyPushed").player().getX() - bot[0].player().getX();
                    if (past < 0.7) wrong.add(pair.what + ": it did not get past, " + past);
                }
                if (pair.other.equals("bot") || pair.other.equals("walker")) leave(h, "GmFlyPushed");
                run(h, "kill @e[tag=fly_push]");
            }).thenIdle(2);
        }
        seq.thenExecute(() -> {
            run(h, "team remove fly_push");
            check(wrong.isEmpty(), wrong.toString());
        }).thenSucceed();
    }

    /** A wide body meets an opening hardly wider than itself in line with it, wherever it comes from. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_big", timeoutTicks = 12000, skyAccess = true)
    public static void aBigBodyByANarrowGate(GameTestHelper h) {
        for (int x = 1; x < 63; x++) for (int y = 2; y <= 24; y++) if (!((x == 30 || x == 31) && y <= 8)) h.setBlock(new BlockPos(x, y, 30), Blocks.STONE);
        List<Trip> trips = new ArrayList<>();
        for (double size : new double[] {1.6, 2, 3, 3.3}) for (double x : new double[] {31, 24.1, 26.5, 36.7, 38}) {
            trips.add(new Trip("size " + size + " by a gate 2 wide", new Vec3(x, 3, 22.5), new Vec3(34.5, 3, 40.5), size, 0.05F, false, null));
        }
        // From other heights: it has to come down before the gate, and a corner a little too high would hold it at the lintel for good.
        for (double x : new double[] {22, 29, 35.65, 39.5}) for (double y : new double[] {2.4, 4.2}) {
            trips.add(new Trip("size 3.3 from " + y + " up by a gate 2 wide", new Vec3(x, y, 22), new Vec3(34.5, 3, 40.5), 3.3, 0.05F, false, null));
        }
        // The same gate the only way out of a room: a way that is missed would be "proven" to be none.
        for (int x = 20; x <= 42; x++) for (int z = 14; z <= 30; z++) for (int y = 2; y <= 12; y++) {
            if (x == 20 || x == 42 || z == 14 || y == 12) h.setBlock(new BlockPos(x, y, z), Blocks.STONE);
        }
        trips.add(new Trip("size 3 out of a room", new Vec3(26.5, 3, 20.5), new Vec3(34.5, 3, 40.5), 3, 0.05F, false, null));
        fly(h, "GmFlyBig", trips);
    }

    /** What shuts the straight way lies further off than it looks ahead: once seen it stays in the bot's mind, and it does not go back and forth. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_hall", timeoutTicks = 6000, skyAccess = true)
    public static void outOfALongHall(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        ServerLevel level = h.getLevel();
        BlockPos o = h.absolutePos(new BlockPos(0, 60, 0));
        for (int cx = -8; cx <= 16; cx++) for (int cz = -6; cz <= 6; cz++) level.getChunk((o.getX() >> 4) + cx, (o.getZ() >> 4) + cz);
        for (int x = 0; x <= 90; x++) for (int y = 0; y <= 6; y++) for (int z = 0; z <= 6; z++) {
            if (y == 0 || y == 6 || z == 0 || z == 6 || x == 90) level.setBlock(o.offset(x, y, z), Blocks.STONE.defaultBlockState(), 2);
        }
        Bot bot = spawn(h, "GmFlyHall", 5.5, 5.5);
        CompletableFuture<JsonElement> up = act(h, "GmFlyHall", "{\"fly\":true}");
        @SuppressWarnings({"unchecked", "rawtypes"})
        CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
        h.startSequence().thenWaitUntil(() -> done(up)).thenExecute(() -> bot.player().teleportTo(o.getX() + 2.5, o.getY() + 2.1, o.getZ() + 3.5)).thenIdle(5)
                .thenExecute(() -> f[0] = act(h, "GmFlyHall", walkTo(h, new Vec3(102.5, 62.1, 3.5), ",\"max_ticks\":2000"))).thenWaitUntil(() -> done(f[0])).thenExecute(() -> {
                    JsonObject r = done(f[0]).get(0).getAsJsonObject();
                    LogUtils.getLogger().info("Almighty flight way hall: {}", r);
                    leave(h, "GmFlyHall");
                    clearAbove(h, 90, 66, 6);
                    // In to where the end is seen and out again, 30 blocks each way, then 120 along the outside.
                    check(r.get("reached").getAsBoolean() && r.get("ticks").getAsInt() < 900, "a hall 90 long: " + r);
                }).thenSucceed();
    }

    /** A door that cannot be clicked for somebody before it ends the flight with that reason; a gate beside the way is left alone. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_door", timeoutTicks = 4000, skyAccess = true)
    public static void aDoorBehindSomebody(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        house(h, 10, 40);
        place(h, 15, 2, 40, "minecraft:oak_door[half=lower,facing=south]");
        place(h, 15, 3, 40, "minecraft:oak_door[half=upper,facing=south]");
        place(h, 40, 2, 50, "minecraft:oak_fence_gate[facing=south]");
        Vec3 before = h.absoluteVec(new Vec3(15.5, 2, 39.4));
        run(h, String.format(Locale.ROOT, "summon minecraft:villager %.2f %.2f %.2f {NoAI:1b,Tags:[\"fly_door\"]}", before.x, before.y, before.z));
        Bot bot = spawn(h, "GmFlyDoor", 15.5, 36);
        CompletableFuture<JsonElement> f = act(h, "GmFlyDoor", "{\"fly\":true}," + walkTo(h, new Vec3(15.5, 2, 44.5), ",\"max_ticks\":600"));
        @SuppressWarnings({"unchecked", "rawtypes"})
        CompletableFuture<JsonElement>[] past = new CompletableFuture[1];
        h.startSequence().thenWaitUntil(() -> done(f)).thenExecute(() -> {
            JsonObject r = done(f).get(1).getAsJsonObject();
            LogUtils.getLogger().info("Almighty flight way somebody: {}", r);
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().contains("cannot be clicked: ") && r.get("reason").getAsString().contains("villager") && r.get("ticks").getAsInt() < 300, "somebody before the door: " + r);
            run(h, "kill @e[tag=fly_door]");
            Vec3 at = h.absoluteVec(new Vec3(38.3, 2.1, 50.5));
            bot.player().setDeltaMovement(Vec3.ZERO);
            bot.player().teleportTo(at.x, at.y, at.z);
            past[0] = act(h, "GmFlyDoor", walkTo(h, new Vec3(43.5, 7.5, 50.5), ""));
        }).thenWaitUntil(() -> done(past[0])).thenExecute(() -> {
            leave(h, "GmFlyDoor");
            check(done(past[0]).get(0).getAsJsonObject().get("reached").getAsBoolean(), "past the gate: " + past[0]);
            check(!h.getBlockState(new BlockPos(40, 2, 50)).getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN), "the gate beside the way was opened");
        }).thenSucceed();
    }

    /** A block set on the way after the search is seen before the bot is at it: another way is flown, and it touches nothing hard. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_changes", timeoutTicks = 4000, skyAccess = true)
    public static void aWayShutMeanwhileIsNotFlown(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        // Two gates in a wall over the whole field; the nearer one is shut while the bot is on its way.
        for (int z = 1; z < 63; z++) for (int y = 2; y <= 30; y++) h.setBlock(new BlockPos(30, y, z), Blocks.STONE);
        for (int y = 2; y <= 4; y++) for (int z = 0; z < 3; z++) {
            h.setBlock(new BlockPos(30, y, 20 + z), Blocks.AIR);
            h.setBlock(new BlockPos(30, y, 40 + z), Blocks.AIR);
        }
        Bot bot = spawn(h, "GmFlyShut", 5.5, 25.5);
        CompletableFuture<JsonElement> f = act(h, "GmFlyShut", "{\"fly\":true}," + walkTo(h, new Vec3(50.5, 3, 25.5), ""));
        double edge = h.absoluteVec(new Vec3(22, 0, 0)).x;
        h.startSequence().thenWaitUntil(() -> check(bot.player().getX() > edge, "on its way")).thenExecute(() -> {
            for (int y = 2; y <= 4; y++) for (int z = 0; z < 3; z++) h.setBlock(new BlockPos(30, y, 20 + z), Blocks.STONE);
        }).thenWaitUntil(() -> done(f)).thenExecute(() -> {
            JsonObject r = done(f).get(1).getAsJsonObject();
            leave(h, "GmFlyShut");
            clearAbove(h, 30, 30, 62);
            LogUtils.getLogger().info("Almighty flight way shut: {}", r);
            check(r.get("reached").getAsBoolean(), "by the other gate: " + r);
        }).thenSucceed();
    }

    /** To somebody in a house: in by its doorway, and along with them out again. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_whom", timeoutTicks = 4000, skyAccess = true)
    public static void fliesInToSomebody(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        house(h, 30, 30);
        h.setBlock(new BlockPos(35, 2, 30), Blocks.AIR);
        h.setBlock(new BlockPos(35, 3, 30), Blocks.AIR);
        var whom = h.spawn(Gt.ARMOR_STAND, new BlockPos(33, 2, 37));
        whom.setNoGravity(true);
        Bot bot = spawn(h, "GmFlyInTo", 35.5, 55.5);
        CompletableFuture<JsonElement> f = act(h, "GmFlyInTo", "{\"fly\":true},{\"walk_to\":\"" + whom.getStringUUID() + "\"},{\"walk_to\":\"" + whom.getStringUUID() + "\",\"follow\":true,\"max_ticks\":500}");
        h.startSequence().thenWaitUntil(() -> check(gm(h).bots().find("GmFlyInTo").describe(0).toString().contains("\"steps_done\":2"), "not with them yet")).thenExecute(() -> {
            check(bot.player().distanceTo(whom) <= 2.1, "with them: " + bot.player().distanceTo(whom));
            Vec3 out = h.absoluteVec(new Vec3(45.5, 9, 45.5));
            whom.setPos(out.x, out.y, out.z);
        }).thenWaitUntil(() -> done(f)).thenExecute(() -> {
            var r = done(f);
            leave(h, "GmFlyInTo");
            whom.discard();
            LogUtils.getLogger().info("Almighty flight way whom: {}", r);
            check(r.get(1).getAsJsonObject().get("reached").getAsBoolean() && r.get(2).getAsJsonObject().get("reached").getAsBoolean(), "in to them, and out after them: " + r);
        }).thenSucceed();
    }

    /** From over the world's height down round a roof, where the core's own search would see no cells. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_high", timeoutTicks = 6000, skyAccess = true)
    public static void comesDownFromOverTheWorld(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        for (int x = 20; x < 41; x++) for (int z = 20; z < 41; z++) h.setBlock(new BlockPos(x, 12, z), Blocks.STONE);
        Bot bot = spawn(h, "GmFlyHigh", 5.5, 5.5);
        CompletableFuture<JsonElement> up = act(h, "GmFlyHigh", "{\"fly\":true}");
        @SuppressWarnings({"unchecked", "rawtypes"})
        CompletableFuture<JsonElement>[] f = new CompletableFuture[1];
        h.startSequence().thenWaitUntil(() -> done(up)).thenExecute(() -> {
            Vec3 at = h.absoluteVec(new Vec3(30.5, 0, 30.5));
            bot.player().teleportTo(at.x, ua.zentix.almighty.platform.Mc.maxBuildHeight(h.getLevel()) + 12, at.z);
        }).thenIdle(2).thenExecute(() -> f[0] = act(h, "GmFlyHigh", walkTo(h, new Vec3(30.5, 4, 30.5), ",\"max_ticks\":2400"))).thenWaitUntil(() -> done(f[0])).thenExecute(() -> {
            JsonObject r = done(f[0]).get(0).getAsJsonObject();
            leave(h, "GmFlyHigh");
            clearAbove(h, 40, 12, 40);
            LogUtils.getLogger().info("Almighty flight way high: {}", r);
            check(r.get("reached").getAsBoolean(), "under the roof from over the world: " + r);
        }).thenSucceed();
    }

    /** A door in a claim where the subject may not build: one click, then the end with the claim's reason, as on foot. */
    @GameTest(template = "field", batch = "gm_bot_flight_way_claimed", timeoutTicks = 4000, skyAccess = true)
    public static void aRefusedDoorEndsTheFlight(GameTestHelper h) throws Exception {
        h.onEachTick(Lookout::awaitSearches);
        house(h, 30, 30);
        place(h, 35, 2, 30, "minecraft:oak_door[half=lower,facing=south]");
        place(h, 35, 3, 30, "minecraft:oak_door[half=upper,facing=south]");
        int[] asked = {0};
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
        Vec3 v = h.absoluteVec(new Vec3(35.5, 2, 25.5));
        now(gm(h).dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmFlyDoor\",\"pos\":[%s,%s,%s],\"gamemode\":\"survival\"}", v.x, v.y, v.z)));
        // Not by the agent, who may not make a creative bot here.
        gm(h).bots().find("GmFlyDoor").player().setGameMode(GameType.CREATIVE);
        Claims.testSource(claim);
        var f = gm(h).dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmFlyDoor\",\"actions\":[{\"fly\":true},%s],\"wait\":50}", walkTo(h, new Vec3(35.5, 2, 36.5), "")));
        h.startSequence().thenWaitUntil(() -> done(f)).thenExecute(() -> {
            Claims.testSource(null);
            gm(h).policies().set(before);
            JsonObject r = done(f).get(1).getAsJsonObject();
            leave(h, "GmFlyDoor");
            LogUtils.getLogger().info("Almighty flight way claimed: asked {} times: {}", asked[0], r);
            check(!r.get("reached").getAsBoolean() && r.get("reason").getAsString().contains("stays closed: ") && r.get("reason").getAsString().contains("test claims"), "says whose it is: " + r);
            check(asked[0] >= 1 && asked[0] <= 2, "at most two clicks: " + asked[0]);
        }).thenSucceed();
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double z) {
        Vec3 v = h.absoluteVec(new Vec3(x, 2, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":[%s,%s,%s],\"yaw\":-90,\"gamemode\":\"creative\"}", name, v.x, v.y, v.z)));
        return gm(h).bots().find(name);
    }

    private static void leave(GameTestHelper h, String name) {
        now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    private static String walkTo(GameTestHelper h, Vec3 to, String more) {
        Vec3 v = h.absoluteVec(to);
        return String.format(Locale.ROOT, "{\"walk_to\":[%.4f,%.4f,%.4f]%s}", v.x, v.y, v.z, more);
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String steps) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":[%s],\"wait\":50}", name, steps));
    }

    private static com.google.gson.JsonArray done(CompletableFuture<JsonElement> f) {
        if (!f.isDone()) throw new GameTestAssertException("still flying");
        return GmGameTests.steps(f.join().getAsJsonObject());
    }
}
