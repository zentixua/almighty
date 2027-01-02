package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.pools.JigsawPlacement;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.world.Areas;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;

/**
 * Structures put down off the tick ({@code act/Searches}): vanilla's {@code place jigsaw} and {@code place structure} find their pieces
 * on a thread of their own and write them step by step within the tick budget. Each test builds where no other looks.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmPlaceGameTests {
    private GmPlaceGameTests() {}

    /** At least that many milliseconds (a GameTest tick waits one: {@code inRealTime}). */
    private static final int LONG = 100_000;
    /** The ground of 1.21.1's flat test world, its top block at -61; a structure finds the ground itself on the others. */
    private static final int GROUND = -60;
    /** What an ancient city is built of, where its pieces put it: sculk alone grows over it by lot. */
    private static final Set<Block> BUILT = Set.of(Blocks.DEEPSLATE_BRICKS, Blocks.DEEPSLATE_TILES, Blocks.POLISHED_DEEPSLATE, Blocks.DEEPSLATE_TILE_STAIRS,
            Blocks.DEEPSLATE_BRICK_STAIRS, Blocks.DARK_OAK_PLANKS);

    /** What the running test holds (one test a batch), let go of at its end: other tests count the chunks held. */
    private static final List<Areas.Lease> HELD = new ArrayList<>();

    private static void letGo() {
        HELD.forEach(Areas.Lease::release);
        HELD.clear();
    }

    private static CompletableFuture<JsonElement> lines(GameTestHelper h, String method, String... lines) {
        JsonArray list = new JsonArray();
        for (String l : lines) list.add(l);
        JsonObject p = new JsonObject();
        p.add(method.equals("command") ? "commands" : "lines", list);
        return call(h, method, p);
    }

    private static JsonObject line(JsonArray out, int i) {
        return out.get(i).getAsJsonObject();
    }

    /** At a place whose chunks are loaded and held for {@code size} blocks: vanilla asks it of a jigsaw's start and of a structure's whole box. */
    private static String at(GameTestHelper h, int x, int z, int size) {
        try {
            HELD.add(gm(h).areas().acquire(h.getLevel(), "test", x, z, x + size, z + size, 0));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new IllegalStateException(e);
        }
        for (int cx = x >> 4; cx <= x + size >> 4; cx++) for (int cz = z >> 4; cz <= z + size >> 4; cz++) h.getLevel().getChunk(cx, cz);
        return "execute positioned " + x + " " + GROUND + " " + z + " run ";
    }

    private static Job placing(GmServer gm) {
        return gm.jobs().active().stream().filter(j -> j.kind().equals("place")).reduce((a, b) -> b).orElseThrow();
    }

    /**
     * The promise: a large structure stands whole, block for block where vanilla's own command builds, and no tick passes the
     * budget by more than one step of vanilla's (one piece). None of it runs in the call's tick, and the chunks its pieces reach, of which
     * only the first is loaded, are loaded by the job. On the jobs' test clock every step takes a millisecond of the budget's 3.
     */
    @GameTest(template = "floor", batch = "gm_place_city", timeoutTicks = LONG)
    public static void aCityStandsWholeWithinTheBudget(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        GmServer gm = gm(h);
        BlockPos at = new BlockPos(150_000, 20, 150_000);
        var answer = lines(h, "command", at(h, at.getX(), at.getZ(), 0) + "place jigsaw minecraft:ancient_city/city_center minecraft:city_anchor 7 ~ " + at.getY() + " ~");
        check(!answer.isDone(), "nothing of it runs in the call's tick");
        Job job = placing(gm);
        Ticks.testClock(true);
        double[] before = {0}, most = {0};
        int[] ticks = {0};
        // Not succeedWhen, which would compare the whole city again every tick until the timeout.
        boolean[] over = {false};
        h.onEachTick(() -> {
            if (over[0]) return;
            double now = Math.max(0, job.progress());
            if (now > before[0]) ticks[0]++;
            most[0] = Math.max(most[0], now - before[0]);
            before[0] = now;
            if (!answer.isDone()) {
                GmGameTests.pace(1);
                return;
            }
            over[0] = true;
            Ticks.testClock(false);
            letGo();
            String wrong = verdict(level, at, answer.join(), most[0], ticks[0]);
            check(wrong.isEmpty(), wrong);
            h.succeed();
        });
    }

    /** What is wrong with the city that {@code answer} tells of, whose largest tick took {@code most} of its steps; empty: nothing. */
    private static String verdict(ServerLevel level, BlockPos at, JsonElement answer, double most, int ticks) {
        JsonObject said = line(answer.getAsJsonArray(), 0);
        if (!said.get("ok").getAsBoolean() || !said.get("output").toString().contains("150000")) return "vanilla's own answer: " + said;
        int pieces = said.get("pieces").getAsInt();
        if (pieces <= 60) return "a large one: " + said;
        long steps = Math.round(most * pieces);
        if (steps > 5 || ticks < pieces / 5) return steps + " pieces in one tick, " + pieces + " in " + ticks;
        Map<BlockPos, BlockState> ours = built(level, said);
        var pool = level.registryAccess().lookupOrThrow(Registries.TEMPLATE_POOL)
                .getOrThrow(ResourceKey.create(Registries.TEMPLATE_POOL, ResourceLocation.parse("minecraft:ancient_city/city_center")));
        if (!JigsawPlacement.generateJigsaw(level, pool, ResourceLocation.parse("minecraft:city_anchor"), 7, at, false)) return "vanilla built nothing";
        Map<BlockPos, BlockState> vanilla = built(level, said);
        if (vanilla.size() < 5_000) return "too little to compare: " + vanilla.size();
        List<String> off = new ArrayList<>();
        vanilla.forEach((p, s) -> {
            BlockState o = ours.get(p);
            if (!s.is(Blocks.SCULK) && !s.equals(o) && (o == null || !o.is(Blocks.SCULK))) off.add(p.toShortString() + ": " + o + ", vanilla " + s);
        });
        return off.isEmpty() ? "" : off.size() + " of " + vanilla.size() + " blocks differ: " + off.subList(0, Math.min(5, off.size()));
    }

    private static Map<BlockPos, BlockState> built(ServerLevel level, JsonObject said) {
        JsonArray from = said.getAsJsonArray("from"), to = said.getAsJsonArray("to");
        Map<BlockPos, BlockState> out = new HashMap<>();
        for (BlockPos p : BlockPos.betweenClosed(from.get(0).getAsInt(), from.get(1).getAsInt(), from.get(2).getAsInt(),
                to.get(0).getAsInt(), to.get(1).getAsInt(), to.get(2).getAsInt())) {
            BlockState s = level.getBlockState(p);
            if (BUILT.contains(s.getBlock()) || s.is(Blocks.SCULK)) out.put(p.immutable(), s);
        }
        return out;
    }

    /** The lines after a structure find it standing, in a call and in a function; the answer has every line in its order. */
    @GameTest(template = "floor", batch = "gm_place_order", timeoutTicks = LONG)
    public static void theLinesAfterItWaitForIt(GameTestHelper h) {
        String a = at(h, 160_000, 160_000, 32), b = at(h, 160_992, 160_000, 32);
        // Nothing of sandstone to replace: vanilla's own error.
        String gild = "fill ~ ~1 ~ ~20 ~1 ~20 minecraft:gold_block replace minecraft:sandstone";
        var command = lines(h, "command", "time query gametime", a + "place structure minecraft:desert_pyramid ~ ~ ~", a + gild, "locate biome minecraft:plains",
                "no such command");
        var function = lines(h, "function", b + "place structure minecraft:desert_pyramid ~ ~ ~", b + gild);
        check(!command.isDone() && !function.isDone(), "both wait");
        h.succeedWhen(() -> {
            inRealTime(command.isDone() && function.isDone(), "building");
            letGo();
            JsonArray out = command.join().getAsJsonArray();
            check(out.size() == 5, "one result a line: " + out);
            check(line(out, 1).get("ok").getAsBoolean() && line(out, 1).has("pieces"), "the pyramid: " + out);
            check(line(out, 1).getAsJsonArray("from").get(1).getAsInt() < 60, "on its ground, not at 64 where vanilla plans it: " + out);
            check(line(out, 2).get("ok").getAsBoolean(), "stood before the next line ran: " + out);
            check(line(out, 3).get("command").getAsString().startsWith("locate") && (line(out, 3).has("output") || line(out, 3).has("errors")) && !line(out, 3).has("job"), "a search after it: " + line(out, 3));
            check(!line(out, 4).get("ok").getAsBoolean(), "a line that fails says so itself: " + out);
            JsonObject f = function.join().getAsJsonObject();
            check(f.get("ok").getAsBoolean() && f.getAsJsonArray("results").size() == 2, "a function: " + f);
            check(line(f.getAsJsonArray("results"), 0).has("pieces"), "with its answer: " + f);
        });
    }

    /** A rule's line and {@code gm.sync}'s run on the server thread and cannot wait: they are answered with the job, which builds it. */
    @GameTest(template = "floor", batch = "gm_place_job", timeoutTicks = LONG)
    public static void whoCannotWaitIsAnsweredWithTheJob(GameTestHelper h) {
        GmServer gm = gm(h);
        String a = at(h, 170_000, 170_000, 32);
        JsonObject said = line(CommandRunner.run(gm.server(), h.getLevel(), Vec3.ZERO, null, List.of(a + "place structure minecraft:desert_pyramid ~ ~ ~"), true), 0);
        check(said.get("ok").getAsBoolean() && said.get("output").toString().contains("job {id"), "begun: " + said);
        Job job = gm.jobs().get(said.get("job").getAsLong());
        // What needs its number at once is vanilla's whole command, here and now.
        JsonObject now = line(CommandRunner.run(gm.server(), h.getLevel(), Vec3.ZERO, null,
                List.of("execute positioned 170000 " + GROUND + " 170000 store success storage almighty:test placed int 1 run place structure minecraft:desert_pyramid ~ ~ ~"), true), 0);
        check(now.get("ok").getAsBoolean() && !now.has("job"), "as vanilla runs it: " + now);
        h.succeedWhen(() -> {
            inRealTime(job.state().finished(), "building");
            letGo();
            check(line(job.describe().getAsJsonArray("results"), 0).has("pieces"), "its job has the answer: " + job.describe());
        });
    }

    /** A cancelled one ends while its pieces are still looked for, and the lines after it say they did not run. */
    @GameTest(template = "floor", batch = "gm_place_cancel", timeoutTicks = LONG)
    public static void aCancelEndsIt(GameTestHelper h) {
        GmServer gm = gm(h);
        String a = at(h, 180_000, 180_000, 0), b = at(h, 180_992, 180_000, 32);
        var endless = lines(h, "command", a + "place jigsaw minecraft:village/plains/town_centers minecraft:bottom 20 ~ ~ ~", a + "setblock ~ ~50 ~ minecraft:gold_block");
        check(gm.jobs().cancel(placing(gm).id()), "cancelled");
        JsonArray out = endless.join().getAsJsonArray();
        check(out.size() == 2 && !line(out, 0).get("ok").getAsBoolean() && !line(out, 1).get("ok").getAsBoolean(), "neither says it was done: " + out);
        check(!h.getLevel().getBlockState(new BlockPos(180_000, GROUND + 50, 180_000)).is(Blocks.GOLD_BLOCK), "the line after it did not run");
        var next = lines(h, "command", b + "place structure minecraft:desert_pyramid ~ ~ ~");
        h.succeedWhen(() -> {
            inRealTime(next.isDone(), "the next one's turn");
            letGo();
            check(line(next.join().getAsJsonArray(), 0).has("pieces"), "and its answer: " + next.join());
        });
    }

    /**
     * The lines after it run later, so each is decided then: here whoever asked was the owner when the call began and is nobody's owner once the
     * structure stands. The line before it did its part.
     */
    @GameTest(template = "floor", batch = "gm_place_rights", timeoutTicks = LONG)
    public static void theLinesAfterItAreDecidedAtTheirTurn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        var before = gm.policies().current();
        var alex = GmGameTests.player(h, "place-alex", java.util.UUID.randomUUID());
        String a = at(h, 190_000, 190_000, 32), b = at(h, 190_992, 190_000, 32);
        GmDecideGameTests.byEffect(h, gm, "survival-friends", alex.getUUID());
        String t = GmDecideGameTests.ticket(h, gm, alex, "a pyramid, please");
        var answer = gm.dispatch().invoke(GmDecideGameTests.GM, "command", GmDecideGameTests.commands(t, a + "place structure minecraft:desert_pyramid ~ ~ ~",
                "execute positioned 190000 " + GROUND + " 190000 run setblock ~ ~50 ~ minecraft:command_block"));
        // An owner's function is decided as a whole before its first line, and no less at its later lines' turn.
        JsonObject f = new JsonObject();
        JsonArray of = new JsonArray();
        of.add(b + "place structure minecraft:desert_pyramid ~ ~ ~");
        of.add("execute positioned 190992 " + GROUND + " 190000 run setblock ~ ~50 ~ minecraft:command_block");
        f.add("lines", of);
        f.addProperty("for", t);
        var function = gm.dispatch().invoke(GmDecideGameTests.GM, "function", f);
        check(!answer.isDone() && !function.isDone(), "under way");
        GmDecideGameTests.byEffect(h, gm, "survival-friends", java.util.UUID.randomUUID());
        h.succeedWhen(() -> {
            inRealTime(answer.isDone() && function.isDone(), "building");
            letGo();
            if (gm.policies().current() != before) {
                GmDecideGameTests.restore(h, gm, before);
                gm.server().getPlayerList().remove(alex);
            }
            JsonArray out = answer.join().getAsJsonArray();
            check(out.size() == 2 && !line(out, 1).get("ok").getAsBoolean() && line(out, 1).has("error"), "refused at its turn: " + out);
            check(line(out, 1).has("who_can_allow"), "and says who can allow it: " + out);
            JsonObject stopped = function.join().getAsJsonObject().getAsJsonObject("stopped");
            check(stopped != null && stopped.get("ran_lines").getAsInt() == 1 && stopped.has("who_can_allow"), "a function too: " + function.join());
            check(!level.getBlockState(new BlockPos(190_992, GROUND + 50, 190_000)).is(Blocks.COMMAND_BLOCK), "nor did its line run");
            check(!level.getBlockState(new BlockPos(190_000, GROUND + 50, 190_000)).is(Blocks.COMMAND_BLOCK), "and did not run");
        });
    }

    /** At server stop every job is cancelled, and a function ends the structure it waits for while the jobs are gone through. */
    @GameTest(template = "floor", batch = "gm_place_stop", timeoutTicks = LONG)
    public static void aStopEndsAFunctionThatWaitsForIt(GameTestHelper h) {
        GmServer gm = gm(h);
        String a = at(h, 200_000, 200_000, 0);
        var waits = lines(h, "function", a + "place jigsaw minecraft:village/plains/town_centers minecraft:bottom 20 ~ ~ ~", "time query day");
        check(!waits.isDone() && gm.jobs().running() >= 2, "the function and its structure");
        gm.jobs().cancelAll();
        check(waits.isDone() && !waits.join().getAsJsonObject().get("ok").getAsBoolean() && gm.jobs().running() == 0, "both ended: " + waits.join());
        letGo();
        h.succeed();
    }

    /** What a command held the server for is said of it, a mod's too, by whatever way it came; of one that took less than a tick nothing is said. */
    @GameTest(template = "floor", batch = "gm_place_cost")
    public static void aCommandSaysWhatItHeld(GameTestHelper h) {
        GmServer gm = gm(h);
        Gt.command(gm.server(), net.minecraft.commands.Commands.literal("gm_test_slow").executes(c -> {
            GmGameTests.pace(80);
            return 1;
        }));
        String[] both = {"gm_test_slow", "time query day"};
        JsonArray command = lines(h, "command", both).join().getAsJsonArray();
        JsonArray function = lines(h, "function", both).join().getAsJsonObject().getAsJsonArray("results");
        // A rule's script and gm.sync.
        JsonArray script = CommandRunner.run(gm.server(), h.getLevel(), Vec3.ZERO, null, List.of(both), true);
        for (JsonArray out : List.of(command, function, script)) {
            check(line(out, 0).has("held_server_ms") && line(out, 0).get("held_server_ms").getAsLong() >= 80, "the slow one: " + out);
            // A busy machine may make any command slow.
            check(!line(out, 1).has("held_server_ms") || line(out, 1).get("held_server_ms").getAsLong() >= 50, "no word of a quick one: " + out);
        }
        h.succeed();
    }

    /** The player's receipt counts each line of a call once, those after a structure too: it says the same before they ran and after. */
    @GameTest(template = "floor", batch = "gm_place_receipt", timeoutTicks = LONG)
    public static void theReceiptCountsEachLineOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var alex = GmGameTests.player(h, "place-bob", java.util.UUID.randomUUID());
        List<String> call = new ArrayList<>(List.of(at(h, 210_000, 190_000, 32) + "place structure minecraft:desert_pyramid ~ ~ ~"));
        for (int i = 0; i < 9; i++) call.add("setblock " + (210_000 + i) + " 100 190000 minecraft:gold_block");
        GmDecideGameTests.byEffect(h, gm, "survival-friends", alex.getUUID());
        JsonObject p = GmDecideGameTests.commands(GmDecideGameTests.ticket(h, gm, alex, "a pyramid and a line of gold"), call.toArray(String[]::new));
        var answer = gm.dispatch().invoke(GmDecideGameTests.GM, "command", p);
        long change = placing(gm).changeId();
        String said = facts(gm, p, change);
        check(!answer.isDone() && said.contains("more"), "more lines than it names: " + said);
        h.succeedWhen(() -> {
            inRealTime(answer.isDone(), "building");
            letGo();
            if (gm.policies().current() != before) {
                GmDecideGameTests.restore(h, gm, before);
                gm.server().getPlayerList().remove(alex);
            }
            check(GmDecideGameTests.allOk(answer.join()), "all ran: " + answer.join());
            check(facts(gm, p, change).equals(said), "before: " + said + "; after: " + facts(gm, p, change));
        });
    }

    private static String facts(GmServer gm, JsonObject call, long change) {
        return ua.zentix.almighty.policy.Facts.english(ua.zentix.almighty.policy.Facts.of("command", call, gm.effectDecisions().decided().facts(change)));
    }
}
