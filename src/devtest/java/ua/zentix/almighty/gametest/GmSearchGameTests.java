package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * Searches off the tick ({@code act/Searches}). The test world's overworld is flat (one biome), so they look in the
 * Nether, whose biomes generate as in any world; from 26.3 vanilla's test world is flat in every dimension, and the test
 * data's {@code flat_all_dimensions} preset adds one like it ({@link Gt#SEARCHED}). A test plants the structure it looks for
 * ({@link #plant}).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSearchGameTests {
    private GmSearchGameTests() {}

    /** At least that many milliseconds (a GameTest tick waits one: {@code inRealTime}). */
    private static final int LONG = 100_000;
    private static final String ABSENT = "execute in " + Gt.SEARCHED + " run locate biome minecraft:plains";

    private static JsonObject line(JsonElement out, int i) {
        return out.getAsJsonArray().get(i).getAsJsonObject();
    }

    private static CompletableFuture<JsonElement> commands(GameTestHelper h, String... lines) {
        JsonArray list = new JsonArray();
        for (String l : lines) list.add(l);
        JsonObject p = new JsonObject();
        p.add("commands", list);
        return call(h, "command", p);
    }

    /**
     * A command call's searches never run in its tick: the call, made on the server thread, comes back unanswered (vanilla's
     * way it came back with the whole search done), and answers later with what vanilla's own search finds. The rest of
     * its lines and the {@code execute} around a search run as vanilla runs them.
     */
    @GameTest(template = "floor", batch = "gm_search", timeoutTicks = LONG)
    public static void aCallsSearchesLeaveTheTick(GameTestHelper h) {
        var server = h.getLevel().getServer();
        plant(searched(server), new BlockPos(3000, 64, 3000));
        CompletableFuture<JsonElement> answer = commands(h, ABSENT,
                "execute in " + Gt.SEARCHED + " positioned 3000 64 3000 run locate structure minecraft:fortress",
                "execute in " + Gt.SEARCHED + " positioned 3000 64 3000 if entity @e[tag=gm_search_nobody] run locate biome minecraft:warped_forest",
                "execute in " + Gt.SEARCHED + " positioned 3000 64 3000 run locate biome minecraft:warped_forest",
                "time query gametime");
        check(!answer.isDone(), "the searches did not run inside the call's tick");
        int asked = server.getTickCount();
        h.succeedWhen(() -> {
            inRealTime(answer.isDone(), "searching");
            check(server.getTickCount() > asked, "ticks went by meanwhile");
            JsonElement out = answer.join();
            check(out.getAsJsonArray().size() == 5, "one result a line: " + out);
            JsonObject absent = line(out, 0), fortress = line(out, 1), nobody = line(out, 2), biome = line(out, 3);
            check(absent.get("command").getAsString().equals(ABSENT) && !absent.get("ok").getAsBoolean() && absent.has("errors"),
                    "nothing found is vanilla's own error: " + absent);
            ServerLevel nether = searched(server);
            BlockPos from = new BlockPos(3000, 64, 3000);
            found(fortress, fortress(nether, from));
            check(nobody.get("ran") != null && !nobody.has("output"), "execute's condition still decides: " + nobody);
            found(biome, biome(nether, Biomes.WARPED_FOREST, from));
            check(line(out, 4).get("ok").getAsBoolean() && line(out, 4).has("output"), "the other lines answer as ever: " + out);
        });
    }

    /** The line says the place vanilla's search on the server thread finds. */
    private static void found(JsonObject line, BlockPos at) {
        String said = line.has("output") ? line.get("output").toString() : "";
        check(line.get("ok").getAsBoolean() && at != null && said.contains(at.getX() + ", ") && said.contains(", " + at.getZ() + "]"),
                "vanilla's own find, " + at + ": " + line);
    }

    /** A search is a job like any other: an open one names its job, and a cancelled one says so to the call that waits. */
    @GameTest(template = "field", batch = "gm_search_job", timeoutTicks = LONG)
    public static void aSearchIsAJob(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos far = new BlockPos(60_000, 64, 60_000);
        plant(searched(h.getLevel().getServer()), far);
        // The first needs the planted chunk, so the server thread, which is here; the second waits behind it.
        CompletableFuture<JsonElement> first = commands(h, "execute in " + Gt.SEARCHED + " positioned 60000 64 60000 run locate structure minecraft:fortress"),
                second = commands(h, ABSENT);
        var job = searching(gm);
        check(job.describe().getAsJsonArray("results").get(0).getAsJsonObject().get("job").getAsLong() == job.id(), "an open search names its job: " + job.describe());
        check(gm.jobs().cancel(job.id()), "cancelled");
        check(second.isDone() && !line(second.join(), 0).get("ok").getAsBoolean() && line(second.join(), 0).has("errors"), "a cancelled search never says found");
        h.succeedWhen(() -> {
            inRealTime(first.isDone(), "the first goes on");
            check(line(first.join(), 0).get("ok").getAsBoolean(), "and finds: " + first.join());
        });
    }

    //? if <26.3 {
    /**
     * A world without structures: vanilla's search loads every candidate chunk of its radius (from 26.3 it asks the world
     * first). Off the tick the server goes on meanwhile, and a cancel ends it, so the next search has its turn.
     */
    @GameTest(template = "floor", batch = "gm_search_endless", timeoutTicks = LONG)
    public static void aCancelEndsAStructureSearch(GameTestHelper h) {
        GmServer gm = gm(h);
        CompletableFuture<JsonElement> endless = commands(h, "execute in " + Gt.SEARCHED + " positioned 90000 64 90000 run locate structure minecraft:fortress");
        var job = searching(gm);
        int asked = gm.server().getTickCount();
        var chunks = searched(h.getLevel().getServer()).getChunkSource();
        int[] before = {-1};
        List<CompletableFuture<JsonElement>> after = new ArrayList<>();
        h.succeedWhen(() -> {
            if (after.isEmpty()) {
                if (before[0] < 0) before[0] = chunks.chunkMap.size();
                // One chunk a candidate, never the hundreds around a full one.
                int held = chunks.chunkMap.size() - before[0], ticks = gm.server().getTickCount() - asked;
                check(ticks < 200 || held < 500, held + " chunks held after " + ticks + " ticks");
                inRealTime(ticks > 1_000, "well under way");
                check(!endless.isDone() && gm.jobs().cancel(job.id()), "it was still searching");
                after.add(commands(h, ABSENT));
            }
            inRealTime(after.get(0).isDone(), "the next one's turn");
            check(!line(after.get(0).join(), 0).has("job"), "and its answer: " + after.get(0).join());
        });
    }
    //?}

    private static ServerLevel searched(net.minecraft.server.MinecraftServer server) {
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, net.minecraft.resources.ResourceLocation.parse(Gt.SEARCHED)));
    }

    /** The search asked for last. */
    private static ua.zentix.almighty.work.Job searching(GmServer gm) {
        return gm.jobs().active().stream().filter(j -> j.kind().equals("search")).reduce((a, b) -> b).orElseThrow();
    }

    /** Where the caller cannot wait, the search is refused before anything runs, and the refusal names the way that works. */
    @GameTest(template = "floor", batch = "gm_search")
    public static void aSearchThatCannotWaitIsRefused(GameTestHelper h) {
        GmServer gm = gm(h);
        for (String[] c : new String[][]{
                {"function", "{\"lines\":[\"locate biome minecraft:plains\"]}"},
                {"command", "{\"commands\":[\"execute store result score a b run locate biome minecraft:plains\"]}"},
                {"bot.act", "{\"name\":\"b\",\"actions\":[{\"chat\":\"/locate structure minecraft:fortress\"}]}"}}) {
            String why = ua.zentix.almighty.policy.DenyList.commandsReason(ua.zentix.almighty.platform.CommandTree.of(gm.server()),
                    gm.server().createCommandSourceStack(), c[0], params(c[1]));
            check(why != null && why.contains("line of a command call"), c[0] + ": " + why);
        }
        for (String waits : List.of("command", "function", "blocks", "script")) {
            check(ua.zentix.almighty.policy.Methods.LANES.of(waits) == ua.zentix.almighty.bridge.Lanes.Lane.WAIT, waits + " waits beside the calls that answer at once");
        }
        // A rule's and gm.sync's commands run here, on the server thread.
        try {
            ua.zentix.almighty.act.CommandRunner.run(gm.server(), h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null, List.of("locate biome minecraft:plains"), true);
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("line of a command call"), e.getMessage());
            h.succeed();
            return;
        }
        throw new GameTestAssertException("a search ran inside the tick");
    }

    /**
     * Vanilla's two searches are safe off the server thread: from ten places, while the server thread generates and loads
     * chunks of the same dimension (each writes into the level's record of structures), they find exactly what the server
     * thread then finds itself. The chunks they need take many of the test's short ticks, so they are held, not given up.
     */
    @GameTest(template = "field", batch = "gm_search_threads", timeoutTicks = LONG)
    public static void offTheServerThreadTheySeeTheSameWorld(GameTestHelper h) {
        ServerLevel nether = searched(h.getLevel().getServer());
        List<BlockPos> origins = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            BlockPos o = new BlockPos(-20_000 + i * 4_100, 64, 9_000 - i * 3_100);
            origins.add(o);
            plant(nether, o);
            for (String what : List.of("biome minecraft:warped_forest", "biome minecraft:basalt_deltas", "structure minecraft:fortress")) {
                lines.add("execute in " + Gt.SEARCHED + " positioned " + o.getX() + " 64 " + o.getZ() + " run locate " + what);
            }
        }
        CompletableFuture<JsonElement> answer = commands(h, lines.toArray(String[]::new));
        int[] loaded = {0}, checked = {0};
        h.succeedWhen(() -> {
            if (!answer.isDone()) {
                BlockPos o = origins.get(loaded[0]++ % origins.size());
                nether.getChunk((o.getX() >> 4) + loaded[0], o.getZ() >> 4, ChunkStatus.STRUCTURE_STARTS);
                throw new GameTestAssertException("searching");
            }
            check(loaded[0] > 0, "the server thread loaded chunks meanwhile");
            // One place a tick.
            int i = checked[0];
            BlockPos o = origins.get(i);
            found(line(answer.join(), 3 * i), biome(nether, Biomes.WARPED_FOREST, o));
            found(line(answer.join(), 3 * i + 1), biome(nether, Biomes.BASALT_DELTAS, o));
            found(line(answer.join(), 3 * i + 2), fortress(nether, o));
            if (++checked[0] < origins.size()) throw new GameTestAssertException("comparing");
        });
    }

    /** A finished search answers its call even while a job before it takes all of every tick's budget. */
    @GameTest(template = "floor", batch = "gm_search_budget", timeoutTicks = LONG)
    public static void aBusyBudgetDoesNotHoldTheAnswer(GameTestHelper h) {
        GmServer gm = gm(h);
        var busy = gm.jobs().submit(new ua.zentix.almighty.work.Job("test") {
            @Override
            protected void step(ua.zentix.almighty.work.Budget budget) {
                while (budget.left()) Thread.onSpinWait();
            }

            @Override
            protected void release() {}

            @Override
            protected void details(JsonObject out) {}
        });
        CompletableFuture<JsonElement> answer = commands(h, ABSENT);
        int until = gm.server().getTickCount() + LONG - 1_000;
        h.succeedWhen(() -> {
            boolean late = gm.server().getTickCount() > until;
            if (answer.isDone() || late) gm.jobs().cancel(busy.id());
            inRealTime(answer.isDone(), "searching");
            check(!line(answer.join(), 0).has("job"), "found, not given up waiting: " + answer.join());
        });
    }

    /** A fortress start in the first chunk vanilla's search looks at from {@code from}, as world generation leaves one. */
    private static void plant(ServerLevel level, BlockPos from) {
        Gt.structures(level.getServer());
        Holder<Structure> fortress = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS);
        var state = level.getChunkSource().getGeneratorState();
        var placement = (net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement) state.getPlacementsForStructure(fortress).get(0);
        var at = placement.getPotentialStructureChunk(state.getLevelSeed(), from.getX() >> 4, from.getZ() >> 4);
        var piece = new net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces.BuriedTreasurePiece(at.getWorldPosition());
        // At this status, before the server thread notes the new chunk's structures in the level's record: its next task does.
        BlockPos corner = at.getWorldPosition();
        level.getChunk(corner.getX() >> 4, corner.getZ() >> 4, ChunkStatus.STRUCTURE_STARTS).setStartForStructure(fortress.value(), new net.minecraft.world.level.levelgen.structure.StructureStart(
                fortress.value(), at, 0, new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(List.of(piece))));
    }

    private static BlockPos biome(ServerLevel level, ResourceKey<Biome> biome, BlockPos from) {
        Pair<BlockPos, Holder<Biome>> p = level.findClosestBiome3d(b -> b.is(biome), from, 6400, 32, 64);
        return p == null ? null : p.getFirst();
    }

    private static BlockPos fortress(ServerLevel level, BlockPos from) {
        Holder<Structure> fortress = level.registryAccess().lookupOrThrow(Registries.STRUCTURE).getOrThrow(BuiltinStructures.FORTRESS);
        Pair<BlockPos, Holder<Structure>> p = level.getChunkSource().getGenerator().findNearestMapStructure(level, HolderSet.direct(fortress), from, 100, false);
        return p == null ? null : p.getFirst();
    }

    /**
     * A call that teleports somewhere nobody has been waits for the place while the server ticks on ({@code act/Landings}):
     * NeoForge would generate the chunk inside the command, 1 to 3.5 s of the server thread. The lines after it still run after it
     * (as absolute places: where a node has a claims mod, a relative one after a move is refused).
     */
    @GameTest(template = "floor", batch = "gm_landing", timeoutTicks = LONG)
    public static void aTeleportWaitsForItsPlaceOffTheTick(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        var before = gm.policies().current();
        var alex = GmGameTests.player(h, "landing-alex", java.util.UUID.randomUUID());
        GmDecideGameTests.byEffect(h, gm, "survival-friends", java.util.UUID.randomUUID());
        h.runAtTickTime(LONG - 1, () -> landed(h, gm, before, alex));
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "execute in " + Gt.SEARCHED + " run tp landing-alex 3000 100 3000");
        ServerLevel nether = searched(server);
        check(alex.level() == nether && nether.getChunkSource().getChunkNow(60_000 >> 4, 60_000 >> 4) == null, "a place nobody has been, in the player's own dimension");
        String t = GmDecideGameTests.ticket(h, gm, alex, "far away, please");
        var answer = gm.dispatch().invoke(GmDecideGameTests.GM, "command", GmDecideGameTests.commands(t, "tp @s 60000 100 60000", "tp @s 60000 101 60000"));
        check(!answer.isDone() && alex.getX() < 4000, "nothing ran in the call's tick");
        check(gm.areas().describe().toString().contains("\"owner\":\"teleport\""), "held as a counted lease, so letting go never takes another's chunk: " + gm.areas().describe());
        int asked = server.getTickCount();
        h.succeedWhen(() -> {
            inRealTime(answer.isDone(), "loading");
            try {
                check(server.getTickCount() > asked, "ticks went by meanwhile");
                check(alex.blockPosition().equals(new BlockPos(60_000, 101, 60_000)), "there, each line in its turn: " + alex.blockPosition() + " " + answer.join());
            } finally {
                landed(h, gm, before, alex);
            }
        });
    }

    private static void landed(GameTestHelper h, GmServer gm, ua.zentix.almighty.policy.Policy before, net.minecraft.server.level.ServerPlayer alex) {
        if (gm.policies().current() == before) return;
        GmDecideGameTests.restore(h, gm, before);
        gm.server().getPlayerList().remove(alex);
    }
}
