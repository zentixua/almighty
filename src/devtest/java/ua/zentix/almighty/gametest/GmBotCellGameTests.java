package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.Claims;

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

/** A bot's steps {@code cell} (this block, there) and {@code walk_to} with {@code reach} (to where that can be clicked), on foot and in flight. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotCellGameTests {
    private GmBotCellGameTests() {}

    /** A block beside the cell or in it before the step, by its place from the cell. */
    private record Set(int x, int y, int z, String block) {}

    /**
     * One step on a site of its own.
     *
     * @param block what is asked for
     * @param is what stands there afterwards
     * @param says what the answer holds: a part of its text, or nothing for a plain {@code done}
     */
    private record Case(String block, String is, String says, boolean survival, String hand, Set... around) {
        Case(String block, String is, String says, Set... around) {
            this(block, is, says, false, null, around);
        }
    }

    private static final Set FLOOR = new Set(0, -1, 0, "stone"), NORTH = new Set(0, 0, -1, "stone"), EAST = new Set(1, 0, 0, "stone");
    private static final String DONE = "\"done\":true";

    private static List<Case> cases() {
        List<Case> all = new ArrayList<>();
        all.add(new Case("stone", "stone", DONE));
        for (String facing : new String[] {"north", "east", "south", "west"}) {
            all.add(new Case("oak_stairs[facing=" + facing + "]", "oak_stairs[facing=" + facing + ",half=bottom]", DONE));
            // Nobody looks south at the south side of a block.
            boolean south = facing.equals("south");
            all.add(new Case("oak_stairs[facing=" + facing + ",half=top]", south ? "air" : "oak_stairs[facing=" + facing + ",half=top]", south ? "no click places it so" : DONE, NORTH));
        }
        all.add(new Case("stone_slab[type=top]", "stone_slab[type=top]", DONE, EAST));
        all.add(new Case("stone_slab[type=double]", "stone_slab[type=double]", DONE));
        all.add(new Case("stone_slab[type=double]", "stone_slab[type=double]", DONE, new Set(0, 0, 0, "stone_slab[type=top]")));
        all.add(new Case("candle[candles=3]", "candle[candles=3]", DONE));
        all.add(new Case("snow[layers=4]", "snow[layers=4]", DONE, new Set(0, 0, 0, "snow[layers=2]")));
        all.add(new Case("oak_log[axis=y]", "oak_log[axis=y]", DONE));
        all.add(new Case("oak_log[axis=x]", "oak_log[axis=x]", DONE, EAST));
        all.add(new Case("oak_log[axis=x]", "air", "no click places it so"));
        all.add(new Case("wall_torch[facing=west]", "wall_torch[facing=west]", DONE, EAST));
        all.add(new Case("wall_torch[facing=east]", "air", "does not hold there so"));
        all.add(new Case("torch", "torch", DONE, EAST));
        all.add(new Case("oak_door[facing=east,half=lower,hinge=right,open=false]", "oak_door[facing=east,half=lower,hinge=right]", DONE));
        all.add(new Case("oak_door[facing=east,half=upper]", "air", "name the cell below"));
        all.add(new Case("red_bed[facing=south,part=foot]", "red_bed[facing=south,part=foot]", DONE));
        all.add(new Case("chest[facing=north,type=left]", "chest[facing=north,type=left]", DONE, new Set(1, 0, 0, "chest[facing=north]")));
        all.add(new Case("chest[facing=north,type=single]", "chest[facing=north,type=single]", DONE, new Set(1, 0, 0, "chest[facing=north]")));
        all.add(new Case("oak_sign[rotation=5]", "oak_sign[rotation=5]", DONE));
        all.add(new Case("skeleton_skull[rotation=13]", "skeleton_skull[rotation=13]", DONE));
        all.add(new Case("oak_stairs[facing=east,half=top]", "air", "no click places it so"));
        all.add(new Case("redstone_lamp[lit=true]", "redstone_lamp[lit=false]", "\"differs\":[\"lit\"]"));
        // What has to carry it is not there: a click would leave it otherwise, and that is not what was asked.
        all.add(new Case("lever[face=ceiling,facing=east]", "air", "does not hold there so"));
        all.add(new Case("lever[face=wall,facing=west]", "air", "does not hold there so"));
        all.add(new Case("lantern[hanging=true]", "air", "does not hold there so"));
        all.add(new Case("ladder[facing=west]", "air", "does not hold there so", NORTH));
        all.add(new Case("bell[attachment=ceiling]", "air", "does not hold there so"));
        all.add(new Case("stone_button[face=wall,facing=north]", "air", "does not hold there so"));
        all.add(new Case("tripwire_hook[facing=west]", "air", "does not hold there so", NORTH));
        all.add(new Case("soul_wall_torch[facing=west]", "air", "does not hold there so", NORTH));
        // These ask for room first: a way without any is still the placer's choice.
        all.add(new Case("red_bed[facing=east]", "air", "no click places it so", EAST));
        all.add(new Case("red_bed[facing=north,part=foot]", "air", "no click places it so", NORTH));
        all.add(new Case("oak_wall_hanging_sign[facing=north]", "air", "\"done\":false", NORTH));
        all.add(new Case("oak_wall_hanging_sign[facing=north]", "oak_wall_hanging_sign[facing=north]", DONE, EAST));
        all.add(new Case("bell[attachment=ceiling,facing=north]", "air", "does not hold there so"));
        all.add(new Case("vine[north=true]", "air", "does not hold there so", EAST));
        all.add(new Case("pointed_dripstone[vertical_direction=down]", "air", "does not hold there so"));
        // A further side is a step of its own.
        all.add(new Case("vine[east=true]", "vine[east=true,north=true]", DONE, NORTH, EAST, new Set(0, 0, 0, "vine[north=true]")));
        all.add(new Case("glow_lichen[north=true]", "glow_lichen[north=true,down=true]", DONE, NORTH, new Set(0, 0, 0, "glow_lichen[down=true]")));
        all.add(new Case("amethyst_cluster[facing=down]", "air", "does not hold there so"));
        all.add(new Case("ladder[facing=west]", "ladder[facing=west]", DONE, NORTH, EAST));
        all.add(new Case("lever", "lever[face=floor]", DONE));
        all.add(new Case("sand", "air", "it would fall", new Set(0, -1, 0, "air"), EAST));
        all.add(new Case("suspicious_sand", "air", "it would fall", new Set(0, -1, 0, "air"), EAST));
        all.add(new Case("sand", "sand", DONE));
        // What the game itself makes of it once it stands.
        all.add(new Case("rail[shape=south_east]", "rail[shape=south_east]", DONE, new Set(1, 0, 0, "rail[shape=east_west]"), new Set(0, 0, 1, "rail[shape=north_south]")));
        all.add(new Case("rail[shape=ascending_east]", "rail[shape=ascending_east]", DONE, EAST, new Set(1, 1, 0, "rail[shape=east_west]")));
        all.add(new Case("rail[shape=south_east]", "rail", "\"differs\":[\"shape\"]"));
        all.add(new Case("repeater[delay=3,facing=north]", "repeater[facing=north,delay=1]", "\"differs\":[\"delay\"]"));
        all.add(new Case("oak_stairs[facing=east,half=top,shape=outer_left]", "air", "no click places it so"));
        all.add(new Case("chest[facing=north,type=left]", "chest[facing=north,type=single]", "\"differs\":[\"type\"]"));
        all.add(new Case("dispenser[facing=up]", "dispenser[facing=up]", DONE));
        // Whole states as `blocks` gives them.
        all.add(new Case("oak_fence[east=true,north=true,south=false,waterlogged=false,west=false]", "oak_fence[east=true,north=false]", "\"differs\":[\"north\"]", EAST));
        all.add(new Case("oak_stairs[facing=east,half=bottom,shape=inner_left,waterlogged=false]", "oak_stairs[facing=east,shape=straight]", "\"differs\":[\"shape\"]"));
        // What is on it opens when it is used.
        all.add(new Case("stone", "stone", DONE, new Set(0, -1, 0, "crafting_table")));
        all.add(new Case("stone", "stone", DONE, new Set(0, 0, 0, "short_grass"), new Set(0, -1, 0, "grass_block")));
        all.add(new Case("stone", "stone", DONE, new Set(0, 0, 0, "water")));
        all.add(new Case("stone", "stone", "already"));
        all.add(new Case("stone", "dirt", "\"is\":\"minecraft:dirt\"", new Set(0, 0, 0, "dirt")));
        all.add(new Case("oak_stairs[facing=east]", "oak_stairs[facing=west]", "facing=west", new Set(0, 0, 0, "oak_stairs[facing=west]")));
        all.add(new Case("water", "air", "use a bucket"));
        all.add(new Case("piston_head", "air", "no item places"));
        all.add(new Case("stone", "air", "nothing beside the cell", new Set(0, -1, 0, "air")));
        all.add(new Case("wheat", "air", "does not hold there so"));
        all.add(new Case("air", "air", DONE, new Set(0, 0, 0, "stone")));
        all.add(new Case("air", "air", "already"));
        all.add(new Case("air", "water", "\"is\":\"minecraft:water", new Set(0, 0, 0, "stone_slab[waterlogged=true]")));
        all.add(new Case("air", "water", "a fluid is not broken", new Set(0, 0, 0, "water")));
        all.add(new Case("air", "stone", "nothing breaks in creative", false, "diamond_sword", new Set(0, 0, 0, "stone")));
        all.add(new Case("air", "air", DONE, true, null, new Set(0, 0, 0, "dirt")));
        all.add(new Case("air", "bedrock", "outside creative", true, null, new Set(0, 0, 0, "bedrock")));
        all.add(new Case("stone", "air", "carries no minecraft:stone", true, null));
        all.add(new Case("dirt", "dirt", DONE, true, "dirt"));
        return all;
    }

    @GameTest(template = "field", batch = "gm_bot_cell", timeoutTicks = 60000, skyAccess = true)
    public static void placesAndBreaksOnFoot(GameTestHelper h) {
        run(h, "GmCellWalks", false);
    }

    @GameTest(template = "field", batch = "gm_bot_cell_flying", timeoutTicks = 60000, skyAccess = true)
    public static void placesAndBreaksInFlight(GameTestHelper h) {
        run(h, "GmCellFlies", true);
    }

    /** One block up, where eyes of somebody who sneaks are too low for some clicks (the second slab onto the first): those are made standing. */
    @GameTest(template = "field", batch = "gm_bot_cell_standing", timeoutTicks = 20000, skyAccess = true)
    public static void standsWhereSneakingEyesAreTooLow(GameTestHelper h) {
        run(h, "GmCellStands", false, 3, List.of(
                new Case("stone_slab[type=double]", "stone_slab[type=double]", DONE, FLOOR),
                new Case("white_banner[rotation=7]", "white_banner[rotation=7]", DONE, FLOOR),
                new Case("oak_door[facing=north,half=lower,hinge=left]", "oak_door[facing=north,hinge=left]", DONE, FLOOR),
                // It hangs, so nothing need be under it.
                new Case("pointed_dripstone[vertical_direction=down]", "pointed_dripstone[vertical_direction=down]", DONE, new Set(0, 1, 0, "stone"))));
    }

    private static void run(GameTestHelper h, String name, boolean flies) {
        run(h, name, flies, 2, cases());
    }

    private static void run(GameTestHelper h, String name, boolean flies, int y, List<Case> cases) {
        Bot bot = spawn(h, name, 2.5, 2.5, "creative");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence().thenIdle(1);
        for (int i = 0; i < cases.size(); i++) {
            Case c = cases.get(i);
            if (c.survival && flies) continue;
            BlockPos cell = new BlockPos(5 + i % 10 * 6, y, 5 + i / 10 * 6);
            CompletableFuture<JsonElement>[] f = one();
            int[] ticks = {0};
            seq = seq.thenExecute(() -> {
                for (Set s : c.around) place(h, cell.getX() + s.x, cell.getY() + s.y, cell.getZ() + s.z, s.block);
                if (c.says.equals("already") && !c.block.equals("air")) place(h, cell.getX(), y, cell.getZ(), c.block);
                bot.player().setGameMode(c.survival ? GameType.SURVIVAL : GameType.CREATIVE);
                bot.player().getInventory().clearContent();
                if (c.hand != null) command(h, "give " + name + " " + c.hand);
                bot.player().getAbilities().flying = flies;
                bot.player().setDeltaMovement(Vec3.ZERO);
                // From the same side each time: most of what is asked for wants another.
                Vec3 at = h.absoluteVec(new Vec3(cell.getX() - 2.2, flies ? 4 : 2, cell.getZ() - 1.3));
                bot.player().teleportTo(at.x, at.y, at.z);
            }).thenIdle(3).thenExecute(() -> f[0] = act(h, name, cell(h, cell, c.block, ",\"max_ticks\":600"))).thenWaitUntil(() -> {
                Lookout.awaitSearches();
                ticks[0]++;
                done(f[0]);
            }).thenExecute(() -> {
                JsonObject r = done(f[0]).get(0).getAsJsonObject();
                String is = BlockStateParser.serialize(h.getBlockState(cell)), line = c.block + " after " + ticks[0] + ": " + r + ", there is " + is;
                LogUtils.getLogger().info("Almighty cell {}: {}", flies ? "flying" : "on foot", line);
                if (!holds(is, c.is) || !r.toString().contains(c.says) || r.toString().length() > 400) wrong.add(line);
                if (!bot.describe(0).get("keys").toString().equals("[]")) wrong.add("keys held after " + line);
            });
        }
        seq.thenExecute(() -> {
            leave(h, name);
            check(wrong.isEmpty(), wrong.size() + " of " + cases.size() + ": " + wrong);
        }).thenSucceed();
    }

    /** Whether a full state is this block with these properties. */
    private static boolean holds(String is, String wanted) {
        String[] w = wanted.split("[\\[\\]]");
        if (!is.split("\\[")[0].equals("minecraft:" + w[0])) return false;
        if (w.length == 1) return true;
        for (String property : w[1].split(",")) if (!is.matches(".*[\\[,]" + property + "[],].*")) return false;
        return true;
    }

    /** Where it stands is no matter: in the cell itself, on the other side of a wall, below a roof, far off; and somebody else in the cell is named. */
    @GameTest(template = "field", batch = "gm_bot_cell_places", timeoutTicks = 20000, skyAccess = true)
    public static void goesWhereItCanBeDone(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        // A hut with a doorway to the south, its roof on.
        for (int x = 20; x <= 28; x++) for (int z = 20; z <= 28; z++) for (int y = 2; y <= 6; y++) {
            if ((y == 6 || x == 20 || z == 20 || x == 28 || z == 28) && !(x == 24 && z == 28 && y < 4)) place(h, x, y, z, "stone");
        }
        // Shut on all sides.
        for (int x = 40; x <= 44; x++) for (int z = 40; z <= 44; z++) for (int y = 2; y <= 6; y++) if (y == 6 || x == 40 || z == 40 || x == 44 || z == 44) place(h, x, y, z, "stone");
        // A pole, for what is done in the air.
        for (int y = 2; y <= 14; y++) place(h, 50, y, 10, "stone");
        Vec3 villager = h.absoluteVec(new Vec3(10.5, 2, 30.5));
        command(h, String.format(Locale.ROOT, "summon minecraft:villager %.2f %.2f %.2f {NoAI:1b,Tags:[\"cell_test\"]}", villager.x, villager.y, villager.z));
        record Try(boolean flies, Vec3 from, BlockPos cell, String block, String says) {}
        List<Try> all = List.of(new Try(false, new Vec3(10.5, 2, 10.5), new BlockPos(10, 2, 10), "stone", DONE),
                new Try(true, new Vec3(14.5, 2, 10.5), new BlockPos(14, 2, 10), "stone", DONE),
                new Try(false, new Vec3(24.5, 2, 16.5), new BlockPos(24, 2, 21), "oak_stairs[facing=west]", DONE),
                new Try(true, new Vec3(24.5, 9, 24.5), new BlockPos(24, 5, 23), "stone_slab[type=top]", DONE),
                new Try(false, new Vec3(24.5, 2, 16.5), new BlockPos(25, 5, 25), "lever[face=ceiling,facing=east]", DONE),
                new Try(false, new Vec3(24.5, 2, 24.5), new BlockPos(23, 5, 25), "lantern[hanging=true]", DONE),
                new Try(false, new Vec3(3.5, 2, 3.5), new BlockPos(58, 2, 58), "stone", DONE),
                new Try(true, new Vec3(3.5, 2, 3.5), new BlockPos(50, 14, 11), "oak_stairs[facing=north,half=top]", DONE),
                new Try(false, new Vec3(46.5, 2, 10.5), new BlockPos(49, 14, 10), "stone", "no way found to a place"),
                new Try(true, new Vec3(42.5, 9, 38.5), new BlockPos(42, 2, 42), "stone", "no way found to a place"),
                new Try(false, new Vec3(42.5, 2, 38.5), new BlockPos(42, 2, 42), "stone", "no way found to a place"),
                new Try(false, new Vec3(7.5, 2, 30.5), new BlockPos(10, 2, 30), "stone", "minecraft:villager"));
        Bot bot = spawn(h, "GmCellGoes", 3.5, 3.5, "creative");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence().thenIdle(1);
        for (Try t : all) {
            CompletableFuture<JsonElement>[] f = one();
            seq = seq.thenExecute(() -> {
                bot.player().getAbilities().flying = t.flies;
                bot.player().setDeltaMovement(Vec3.ZERO);
                Vec3 at = h.absoluteVec(t.from);
                bot.player().teleportTo(at.x, at.y, at.z);
            }).thenIdle(3).thenExecute(() -> f[0] = act(h, "GmCellGoes", cell(h, t.cell, t.block, ""))).thenWaitUntil(() -> done(f[0])).thenExecute(() -> {
                String line = t + ": " + done(f[0]).get(0);
                LogUtils.getLogger().info("Almighty cell goes: {}", line);
                if (!done(f[0]).get(0).toString().contains(t.says)) wrong.add(line);
                if (t.says.equals(DONE) && !holds(BlockStateParser.serialize(h.getBlockState(t.cell)), t.block)) wrong.add(line + ", there is " + h.getBlockState(t.cell));
            });
        }
        seq.thenExecute(() -> {
            command(h, "kill @e[tag=cell_test]");
            leave(h, "GmCellGoes");
            clearAbove(h, 51, 15, 12);
            check(wrong.isEmpty(), wrong.size() + " of " + all.size() + ": " + wrong);
        }).thenSucceed();
    }

    /** In a gap one high, where nobody can sneak; twenty broken, one a tick; and where the game lets nobody build. */
    @GameTest(template = "field", batch = "gm_bot_cell_odd", timeoutTicks = 6000, skyAccess = true)
    public static void inAGapAndOutsideTheBorder(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        for (int x = 8; x <= 20; x++) {
            place(h, x, 3, 20, "stone");
            place(h, x, 2, 19, "stone");
            place(h, x, 2, 21, "stone");
        }
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            place(h, 40 + i % 5, 2 + i / 5 % 2, 40 + i / 10, "stone");
            many.append(i == 0 ? "" : ",").append(cell(h, new BlockPos(40 + i % 5, 2 + i / 5 % 2, 40 + i / 10), "air", ""));
        }
        Bot bot = spawn(h, "GmCellOdd", 12.5, 20.5, "creative");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        long[] at = {0};
        var border = h.getLevel().getWorldBorder();
        double size = border.getSize(), x = border.getCenterX(), z = border.getCenterZ();
        h.startSequence().thenIdle(5).thenExecute(() -> f.add(act(h, "GmCellOdd", cell(h, new BlockPos(14, 2, 20), "stone", ",\"max_ticks\":100")))).thenWaitUntil(() -> done(f.get(0))).thenExecute(() -> {
            Vec3 to = h.absoluteVec(new Vec3(42.5, 2, 37.5));
            bot.player().teleportTo(to.x, to.y, to.z);
        }).thenIdle(5).thenExecute(() -> {
            at[0] = bot.ticks();
            f.add(act(h, "GmCellOdd", many.toString()));
        }).thenWaitUntil(() -> done(f.get(1))).thenExecute(() -> {
            at[0] = bot.ticks() - at[0];
            Vec3 v = h.absoluteVec(new Vec3(42.5, 2, 37.5));
            border.setCenter(v.x - 9, v.z);
            border.setSize(20);
            f.add(act(h, "GmCellOdd", cell(h, new BlockPos(45, 2, 37), "stone", "") + "," + cell(h, new BlockPos(45, 1, 37), "air", "")));
        }).thenWaitUntil(() -> done(f.get(2))).thenExecute(() -> {
            border.setCenter(x, z);
            border.setSize(size);
            leave(h, "GmCellOdd");
            LogUtils.getLogger().info("Almighty cell odd: {}; twenty in {} ticks; {}", done(f.get(0)), at[0], done(f.get(2)));
            check(done(f.get(0)).get(0).toString().contains(DONE), "in a gap one high: " + done(f.get(0)));
            for (JsonElement e : done(f.get(1))) check(e.toString().contains(DONE), "twenty broken: " + e);
            check(at[0] >= 19, "one click a tick: twenty in " + at[0]);
            for (JsonElement e : done(f.get(2))) check(e.toString().contains("outside the world border"), "beyond the border: " + e);
        }).thenSucceed();
    }

    /** One click asks the claim once: a refusal ends the step, and the next candidate is not tried. */
    @GameTest(template = "field", batch = "gm_bot_cell_claimed", timeoutTicks = 4000, skyAccess = true)
    public static void aRefusalEndsItAtTheFirstClick(GameTestHelper h) throws Exception {
        h.onEachTick(Lookout::awaitSearches);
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
        Vec3 v = h.absoluteVec(new Vec3(5.5, 2, 5.5));
        now(gm(h).dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmCellClaim\",\"pos\":[%s,%s,%s],\"gamemode\":\"survival\"}", v.x, v.y, v.z)));
        command(h, "give GmCellClaim dirt 4");
        place(h, 8, 2, 8, "dirt");
        // Bamboo below older bamboo ages by itself when it is asked what it makes of its neighbours: only asked, the world stays as it is.
        command(h, "give GmCellClaim bamboo 1");
        place(h, 11, 1, 8, "dirt");
        Claims.testSource(claim);
        var f = gm(h).dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmCellClaim\",\"actions\":[%s,%s,%s],\"wait\":50}", cell(h, new BlockPos(8, 2, 6), "dirt", ""), cell(h, new BlockPos(8, 2, 8), "air", ""), cell(h, new BlockPos(11, 2, 8), "bamboo[age=0]", "")));
        // With nothing below it it breaks a tick later.
        h.onEachTick(() -> {
            if (!f.isDone()) place(h, 11, 3, 8, "bamboo[age=1]");
        });
        h.startSequence().thenWaitUntil(() -> done(f)).thenExecute(() -> {
            Claims.testSource(null);
            gm(h).policies().set(before);
            JsonArray r = done(f);
            leave(h, "GmCellClaim");
            check(h.getBlockState(new BlockPos(11, 2, 8)).isAir(), "asking placed " + h.getBlockState(new BlockPos(11, 2, 8)));
            LogUtils.getLogger().info("Almighty cell claimed: asked {} times: {}", asked[0], r);
            for (JsonElement e : r) {
                JsonObject o = e.getAsJsonObject();
                check(!o.get("done").getAsBoolean() && o.has("refused") && o.get("refused").getAsString().contains("test claims"), "says whose it is: " + o);
            }
            check(asked[0] >= 3 && asked[0] <= 6, "a click each: " + asked[0]);
        }).thenSucceed();
    }

    /** {@code walk_to} with {@code reach}: the click in the next step lands; and why not. */
    @GameTest(template = "field", batch = "gm_bot_cell_reach", timeoutTicks = 12000, skyAccess = true)
    public static void goesToWhereItCanBeClicked(GameTestHelper h) {
        h.onEachTick(Lookout::awaitSearches);
        for (int x = 20; x <= 28; x++) for (int z = 20; z <= 28; z++) for (int y = 2; y <= 6; y++) {
            if ((y == 6 || x == 20 || z == 20 || x == 28 || z == 28) && !(x == 24 && z == 28 && y < 4)) place(h, x, y, z, "stone");
        }
        place(h, 24, 3, 21, "lever[face=wall,facing=south]");
        place(h, 40, 2, 10, "stone");
        for (int x = 40; x <= 44; x++) for (int z = 40; z <= 44; z++) for (int y = 2; y <= 6; y++) place(h, x, y, z, "stone");
        record Try(boolean flies, Vec3 from, String to, Vec3 point, String says) {}
        List<Try> all = new ArrayList<>();
        for (boolean flies : new boolean[] {false, true}) {
            all.add(new Try(flies, new Vec3(24.5, flies ? 9 : 2, 17.5), "a lever in a hut", new Vec3(24, 3, 21), "\"reached\":true"));
            // The far face of a block, seen only from behind it.
            all.add(new Try(flies, new Vec3(37.5, 2, 10.5), "the east face", new Vec3(41, 2.5, 10.5), "\"reached\":true"));
            all.add(new Try(flies, new Vec3(42.5, 2, 37.5), "the inside of a cube", new Vec3(42, 4, 42), "no way found to a place"));
            all.add(new Try(flies, new Vec3(12.5, 2, 12.5), "the air", new Vec3(14, 5, 12), "nothing to click"));
            all.add(new Try(flies, new Vec3(38.5, 2, 10.5), "one it can click already", new Vec3(40, 2, 10), "\"ticks\":1"));
        }
        Bot bot = spawn(h, "GmReach", 3.5, 3.5, "creative");
        List<String> wrong = new ArrayList<>();
        GameTestSequence seq = h.startSequence().thenIdle(1);
        for (Try t : all) {
            CompletableFuture<JsonElement>[] f = one();
            seq = seq.thenExecute(() -> {
                bot.player().getAbilities().flying = t.flies;
                bot.player().setDeltaMovement(Vec3.ZERO);
                Vec3 at = h.absoluteVec(t.from);
                bot.player().teleportTo(at.x, at.y, at.z);
            }).thenIdle(3).thenExecute(() -> {
                Vec3 to = h.absoluteVec(t.point);
                String at = String.format(Locale.ROOT, t.point.equals(new Vec3(41, 2.5, 10.5)) ? "[%.1f,%.1f,%.1f]" : "[%.0f,%.0f,%.0f]", to.x, to.y, to.z);
                f[0] = act(h, "GmReach", "{\"walk_to\":{\"reach\":" + at + "}},{\"click\":\"use\",\"at\":" + at + "}");
            }).thenWaitUntil(() -> done(f[0])).thenExecute(() -> {
                String line = (t.flies ? "flying to " : "to ") + t.to + ": " + done(f[0]);
                LogUtils.getLogger().info("Almighty reach: {}", line);
                if (!done(f[0]).get(0).toString().contains(t.says)) wrong.add(line);
                if (done(f[0]).get(0).toString().contains("\"reached\":true") && done(f[0]).get(1).getAsJsonObject().has("ignored")) wrong.add("the click after it, " + line);
            });
        }
        seq.thenExecute(() -> {
            leave(h, "GmReach");
            check(wrong.isEmpty(), wrong.size() + " of " + all.size() + ": " + wrong);
        }).thenSucceed();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CompletableFuture<JsonElement>[] one() {
        return new CompletableFuture[1];
    }

    private static void place(GameTestHelper h, int x, int y, int z, String block) {
        BlockPos at = h.absolutePos(new BlockPos(x, y, z));
        command(h, "setblock " + at.getX() + " " + at.getY() + " " + at.getZ() + " minecraft:" + block);
    }

    private static void command(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), command);
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double z, String mode) {
        Vec3 v = h.absoluteVec(new Vec3(x, 2, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":[%s,%s,%s],\"yaw\":-90,\"gamemode\":\"%s\"}", name, v.x, v.y, v.z, mode)));
        return gm(h).bots().find(name);
    }

    private static void leave(GameTestHelper h, String name) {
        now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    private static String cell(GameTestHelper h, BlockPos cell, String block, String more) {
        BlockPos at = h.absolutePos(cell);
        return "{\"cell\":[" + at.getX() + "," + at.getY() + "," + at.getZ() + "],\"block\":\"" + block + "\"" + more + "}";
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String steps) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":[%s],\"wait\":50}", name, steps));
    }

    private static JsonArray done(CompletableFuture<JsonElement> f) {
        if (!f.isDone()) throw new GameTestAssertException("still at it");
        return GmGameTests.steps(f.join().getAsJsonObject());
    }
}
