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
import net.minecraft.world.level.Level;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * Searches off the tick ({@code act/Searches}). The test world's overworld is flat (one biome), so they look in the
 * Nether and the End, whose biomes and structures generate as in any world.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSearchGameTests {
    private GmSearchGameTests() {}

    /** At least that many milliseconds (a GameTest tick waits one: {@code inRealTime}). */
    private static final int LONG = 100_000;
    /** The End's middle biome far from it: vanilla looks through its whole radius and finds nothing. */
    private static final String ABSENT = "execute in minecraft:the_end positioned 100000 64 100000 run locate biome minecraft:the_end";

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
        CompletableFuture<JsonElement> answer = commands(h, ABSENT,
                "execute in minecraft:the_nether positioned 3000 64 3000 run locate structure minecraft:fortress",
                "execute in minecraft:the_nether positioned 3000 64 3000 if entity @e[tag=gm_search_nobody] run locate biome minecraft:warped_forest",
                "execute in minecraft:the_nether positioned 3000 64 3000 run locate biome minecraft:warped_forest",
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
            ServerLevel nether = server.getLevel(Level.NETHER);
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
        check(line.get("ok").getAsBoolean() && line.get("result").getAsInt() > 0 && said.contains(at.getX() + ", ") && said.contains(", " + at.getZ() + "]"),
                "vanilla's own find, " + at + ": " + line);
    }

    /** A search the call does not wait for is a job like any other: cancelled, it says so and the call answers. */
    @GameTest(template = "floor", batch = "gm_search_job", timeoutTicks = LONG)
    public static void aSearchIsAJob(GameTestHelper h) {
        GmServer gm = gm(h);
        // The second waits behind the first on the one search thread, so it is still open when it is cancelled.
        CompletableFuture<JsonElement> first = commands(h, ABSENT), second = commands(h, ABSENT);
        var job = gm.jobs().active().stream().filter(j -> j.kind().equals("search")).reduce((a, b) -> b).orElseThrow();
        check(job.describe().getAsJsonArray("results").get(0).getAsJsonObject().get("job").getAsLong() == job.id(), "an open search names its job: " + job.describe());
        check(gm.jobs().cancel(job.id()), "cancelled");
        check(second.isDone() && !line(second.join(), 0).get("ok").getAsBoolean() && line(second.join(), 0).has("errors"), "a cancelled search never says found");
        h.succeedWhen(() -> inRealTime(first.isDone(), "the first goes on"));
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
     * Vanilla's two searches are safe off the server thread: four threads at once, while the server thread generates and
     * loads chunks of the same dimension, find exactly what the server thread then finds alone.
     */
    @GameTest(template = "floor", batch = "gm_search_threads", timeoutTicks = LONG)
    public static void offTheServerThreadTheySeeTheSameWorld(GameTestHelper h) {
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        List<BlockPos> origins = new ArrayList<>();
        for (int i = 0; i < 24; i++) origins.add(new BlockPos(-20_000 + i * 1_700, 64, 9_000 - i * 1_300));
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<CompletableFuture<List<BlockPos>>> found = new ArrayList<>();
        for (BlockPos o : origins) found.add(CompletableFuture.supplyAsync(() -> all(nether, o), pool));
        int[] step = {0};
        h.succeedWhen(() -> {
            try {
                if (!found.stream().allMatch(CompletableFuture::isDone)) {
                    // Each chunk that loads writes into the record the structure searches read.
                    BlockPos o = origins.get(step[0]++ % origins.size());
                    nether.getChunk((o.getX() >> 4) + step[0], o.getZ() >> 4, ChunkStatus.STRUCTURE_STARTS);
                    throw new GameTestAssertException("searching");
                }
                for (int i = 0; i < origins.size(); i++) {
                    List<BlockPos> here = all(nether, origins.get(i));
                    check(here.equals(found.get(i).join()), "from " + origins.get(i) + ": " + found.get(i).join() + ", on the server thread " + here);
                }
                check(step[0] > 0, "the server thread loaded chunks meanwhile");
            } finally {
                if (found.stream().allMatch(CompletableFuture::isDone)) pool.shutdown();
            }
        });
    }

    private static List<BlockPos> all(ServerLevel level, BlockPos from) {
        List<BlockPos> out = new ArrayList<>();
        for (var b : List.of(Biomes.WARPED_FOREST, Biomes.BASALT_DELTAS, Biomes.SOUL_SAND_VALLEY)) out.add(biome(level, b, from));
        out.add(fortress(level, from));
        return out;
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
}
