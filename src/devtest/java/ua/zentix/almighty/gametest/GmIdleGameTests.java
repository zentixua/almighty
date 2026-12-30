package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.work.Job;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.pace;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * World calls and jobs in the time the server would sleep ({@code work/Ticks.idle}). The GameTest server never sleeps, so
 * these tests ask as {@code mixin/MinecraftServerMixin} does, many times within one tick. That an empty 26.x server does not
 * pause itself meanwhile needs a real one (the GameTest server never pauses).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public class GmIdleGameTests {
    /** The build's box in the test's floor: 32×8×32 positions. */
    private static final int WIDE = 32, HIGH = 8, TOTAL = WIDE * HIGH * WIDE;

    /** An agent of its own: a pause of it stops nobody else's work (the server's own, {@code internal}, is never paused). */
    private static final Caller IDLER = new Caller(Agents.of(Map.of("idler", "i".repeat(32))).get("idler"), "test");

    private static CompletableFuture<JsonElement> build(GameTestHelper h, Caller by, BlockPos from, int wait) {
        for (int x = (from.getX() >> 4) - 1; x <= (from.getX() + WIDE - 1 >> 4) + 1; x++) {
            for (int z = (from.getZ() >> 4) - 1; z <= (from.getZ() + WIDE - 1 >> 4) + 1; z++) h.getLevel().getChunk(x, z);
        }
        try {
            return gm(h).dispatch().invoke(by, "build", params("{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":%d}",
                    from.getX(), from.getY(), from.getZ(), from.getX() + WIDE - 1, from.getY() + HIGH - 1, from.getZ() + WIDE - 1, wait));
        } catch (RpcException e) {
            throw new GameTestAssertException("build: " + e.getMessage());
        }
    }

    /** The GameTest server ticks without pauses and so runs ahead of its schedule; behind it (a slow start) it has no idle time. */
    private static void ahead(GmServer gm) {
        inRealTime(gm.server().getNextTickTime() - ua.zentix.almighty.platform.Mc.nanos() > 5_000_000_000L, "the server has time to spare");
    }

    /** One turn, as {@code GmServer.idle} gives it between ticks. */
    private static boolean idle(GmServer gm) {
        return gm.ticks().idle(gm.jobs());
    }

    private static Job newest(GmServer gm) {
        return gm.jobs().active().getLast();
    }

    /** Between two ticks calls are answered and a build is finished: no tick is needed for either. */
    @GameTest(template = "field", batch = "gm_idle_between", timeoutTicks = 6000, skyAccess = true)
    public static void callsAndABuildEndWithoutATick(GameTestHelper h) {
        h.startSequence().thenWaitUntil(() -> ahead(gm(h))).thenExecute(() -> withoutATick(h)).thenSucceed();
    }

    private static void withoutATick(GameTestHelper h) {
        GmServer gm = gm(h);
        int tick = gm.server().getTickCount();
        BlockPos from = h.absolutePos(new BlockPos(0, 2, 0));
        CompletableFuture<JsonElement> build = build(h, Caller.INTERNAL, from, 50);
        // As from the bridge: calls of another thread, one after another.
        CompletableFuture<Integer> calls = CompletableFuture.supplyAsync(() -> {
            int answered = 0;
            for (int i = 0; i < 50; i++) answered += gm.onMain(() -> 1).join();
            return answered;
        });
        long until = System.nanoTime() + 4_000_000_000L;
        while (!(calls.isDone() && build.isDone()) && System.nanoTime() < until) if (!idle(gm)) Thread.onSpinWait();
        check(calls.isDone() && calls.join() == 50, "calls are answered");
        check(build.isDone(), "the build ends: " + gm.jobs().describe());
        check(build.join().getAsJsonObject().get("state").getAsString().equals("done"), "the build: " + build.join());
        check(gm.server().getTickCount() == tick, "all within one tick");
        h.assertBlockPresent(Blocks.STONE, new BlockPos(WIDE - 1, 1 + HIGH, WIDE - 1));
    }

    /** Undo after a crash: whenever a turn ends, every block it wrote is in the journal's file, before any tick can save the world. */
    @GameTest(template = "field", batch = "gm_idle_journal", timeoutTicks = 6000, skyAccess = true)
    public static void everyBlockIsInTheJournalFileAfterEachTurn(GameTestHelper h) {
        BlockPos from = h.absolutePos(new BlockPos(0, 2, 0));
        Job[] job = {null};
        int[] turns = {0};
        // Kept, since a check that fails while the test waits is only tried again.
        String[] lost = {null};
        h.startSequence().thenWaitUntil(() -> ahead(gm(h))).thenExecute(() -> {
            build(h, Caller.INTERNAL, from, 0);
            job[0] = newest(gm(h));
        }).thenWaitUntil(() -> {
            if (lost[0] == null) lost[0] = inTheFileAfterEachTurn(h, job[0], from, turns);
            // Reading the file on a slow machine may use up the time to spare: then on after the next tick.
            check(lost[0] != null || job[0].state().finished(), "the build runs: " + job[0].describe());
        }).thenExecute(() -> {
            check(lost[0] == null, lost[0]);
            check(job[0].state() == Job.State.DONE && turns[0] > 1, "the build took several turns: " + turns[0] + ", " + job[0].describe());
        }).thenSucceed();
    }

    /** What is missing after one of the turns this tick has time for, or null. */
    private static String inTheFileAfterEachTurn(GameTestHelper h, Job job, BlockPos from, int[] turns) {
        GmServer gm = gm(h);
        java.nio.file.Path dir = gm.server().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("almighty").resolve("changes");
        var blocks = h.getLevel().registryAccess().lookupOrThrow(Registries.BLOCK);
        while (!job.state().finished() && idle(gm)) {
            long written = 0;
            for (BlockPos p : BlockPos.betweenClosed(from, from.offset(WIDE - 1, HIGH - 1, WIDE - 1))) if (h.getLevel().getBlockState(p).is(Blocks.STONE)) written++;
            // A journal opened afresh on the directory, as after a crash now.
            long known;
            try {
                known = written == 0 ? 0 : new Journal(dir).read(job.changeId(), tag -> NbtUtils.readBlockState(blocks, tag)).size();
            } catch (java.io.IOException e) {
                return "turn " + turns[0] + ": " + e;
            }
            if (known != written) return "turn " + turns[0] + ": " + written + " blocks written, " + known + " in the journal's file";
            turns[0]++;
        }
        return null;
    }

    /** A build in chunks that are not there yet: thousands of turns between ticks do not use up its limit, which counts ticks. */
    @GameTest(template = "floor", batch = "gm_idle_chunks", timeoutTicks = 6000)
    public static void aBuildWaitsForItsChunksInTicks(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos far = h.absolutePos(new BlockPos(0, 2, 0)).offset(6000, 0, 6000);
        check(h.getLevel().getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null, "the place is not loaded");
        call(h, "build", params("{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0}",
                far.getX(), far.getY(), far.getZ(), far.getX() + 20, far.getY() + 2, far.getZ() + 20));
        Job job = newest(gm);
        // More turns than the 2400 ticks a build waits.
        for (int i = 0; i < 5000; i++) idle(gm);
        check(!job.state().finished(), "it still waits: " + job.describe());
        h.succeedWhen(() -> {
            pace(5);
            check(job.state() != Job.State.FAILED, "the build: " + job.describe());
            inRealTime(job.state() == Job.State.DONE, "its chunks load");
        });
    }

    /**
     * What keeps an empty 26.x server from pausing ({@code GmServer.awake}) lasts until the work's chunks are let go: they
     * unload with their blocks saved, and then nothing is left to keep it awake. A call that only reads never does.
     */
    @GameTest(template = "floor", batch = "gm_idle_awake", timeoutTicks = 12000)
    public static void theServerStaysAwakeUntilTheChunksAreGone(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos far = h.absolutePos(new BlockPos(0, 2, 0)).offset(-6000, 0, 6000);
        java.util.function.BooleanSupplier loaded = () -> h.getLevel().getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) != null;
        Job[] job = {null};
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(!gm.awake(), "earlier work is over"))
                .thenExecute(() -> {
                    call(h, "status", params("{}"));
                    // Another thread's, still in the queue as the server asks.
                    CompletableFuture<Integer> queued = CompletableFuture.supplyAsync(() -> gm.onMain(() -> 1)).join();
                    check(!queued.isDone(), "it waits for the tick to end");
                    check(!gm.awake(), "a question wakes nothing");
                    call(h, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:gold_block\"}],\"wait\":0}",
                            far.getX(), far.getY(), far.getZ()));
                    job[0] = newest(gm);
                    check(gm.awake(), "a build does");
                })
                .thenWaitUntil(() -> {
                    pace(2);
                    boolean let = gm.areas().ticketed() == 0;
                    check(gm.awake() || job[0].state() == Job.State.DONE && let, "awake while the work or its chunks are there");
                    check(job[0].state() == Job.State.DONE && let && !loaded.getAsBoolean(), "the chunks unload");
                })
                .thenWaitUntil(() -> inRealTime(!gm.awake(), "nothing keeps it awake"))
                .thenExecute(() -> check(h.getLevel().getChunk(far.getX() >> 4, far.getZ() >> 4).getBlockState(far).is(Blocks.GOLD_BLOCK), "the block was saved"))
                .thenSucceed();
    }

    /**
     * A sleeping script and a paused build leave the server to its sleep: asked again and again, there is nothing to do.
     * (Any job with work anywhere makes the answer true, so one false proves it for these two.)
     */
    @GameTest(template = "floor", batch = "gm_idle_quiet", timeoutTicks = 6000)
    public static void aSleepingScriptAndAPausedBuildAreNoWork(GameTestHelper h) {
        GmServer gm = gm(h);
        call(h, "script", params("{\"code\":\"gm.sleep(60000)\",\"wait\":0}"));
        Job script = newest(gm);
        build(h, IDLER, h.absolutePos(new BlockPos(0, 2, 0)), 0);
        Job build = newest(gm);
        String agent = build.agent();
        gm.pause().pause(agent);
        boolean[] checked = {false};
        h.onEachTick(() -> {
            if (checked[0] || script.state() != Job.State.RUNNING) return;
            checked[0] = !idle(gm);
        });
        h.runAtTickTime(5900, () -> {
            gm.pause().resume(agent);
            gm.jobs().cancel(script.id());
        });
        h.succeedWhen(() -> {
            inRealTime(checked[0], "the script starts, and nothing else runs");
            check(gm.awake(), "the script goes on, so the server is not empty");
            check(build.progress() == 0, "the paused build stood still: " + build.describe());
            gm.pause().resume(agent);
            gm.jobs().cancel(script.id());
            gm.jobs().cancel(build.id());
        });
    }

    /** A script starts and ends within a few ticks while a job before it takes all of every tick's budget, as a large build does. */
    @GameTest(template = "floor", batch = "gm_idle_script", timeoutTicks = 6000)
    public static void aScriptStartsAndEndsBesideABuild(GameTestHelper h) {
        GmServer gm = gm(h);
        Job busy = gm.jobs().submit(new Job("test") {
            @Override
            protected void step(ua.zentix.almighty.work.Budget budget) {
                while (budget.left()) Thread.onSpinWait();
            }

            @Override
            protected void release() {}

            @Override
            protected void details(JsonObject out) {}
        });
        // Compiled and linked once before it is timed.
        CompletableFuture<JsonElement> first = call(h, "script", params("{\"code\":\"1 + 1\",\"wait\":50}"));
        int[] began = {-1};
        java.util.concurrent.atomic.AtomicReference<CompletableFuture<JsonElement>> timed = new java.util.concurrent.atomic.AtomicReference<>();
        h.runAtTickTime(5900, () -> gm.jobs().cancel(busy.id()));
        h.succeedWhen(() -> {
            pace(10);
            inRealTime(first.isDone(), "the first script ends");
            if (timed.get() == null) {
                began[0] = gm.server().getTickCount();
                timed.set(call(h, "script", params("{\"code\":\"2 + 2\",\"wait\":50}")));
            }
            inRealTime(timed.get().isDone(), "the script ends");
            int took = gm.server().getTickCount() - began[0];
            check(timed.get().join().getAsJsonObject().get("state").getAsString().equals("done"), "the script: " + timed.get().join());
            gm.jobs().cancel(busy.id());
            check(took <= 60, "it took " + took + " ticks beside a busy job");
        });
    }

    //? if <26.1 {
    /**
     * An unload that puts itself back, as one does whose chunk came back and is needed by a neighbour's generation, has one turn a tick, so
     * the server thread gets on with that generation ({@code mixin/ChunkMapMixin}): a stopping server, which always has time,
     * never ended otherwise.
     */
    @GameTest(template = "floor", batch = "gm_idle_unload")
    public static void anUnloadThatWaitsDoesNotHoldTheServer(GameTestHelper h) throws ReflectiveOperationException {
        var map = h.getLevel().getChunkSource().chunkMap;
        @SuppressWarnings("unchecked") var unloads = (java.util.Queue<Runnable>) ua.zentix.almighty.platform.Reflect.field(net.minecraft.server.level.ChunkMap.class, "unloadQueue").get(map);
        int[] turns = {0};
        boolean[] needed = {true};
        unloads.add(new Runnable() {
            @Override
            public void run() {
                turns[0]++;
                if (needed[0] && turns[0] < 1000) unloads.add(this);
            }
        });
        var unload = ua.zentix.almighty.platform.Reflect.method(net.minecraft.server.level.ChunkMap.class, "processUnloads", java.util.function.BooleanSupplier.class);
        unload.invoke(map, (java.util.function.BooleanSupplier) () -> true);
        int once = turns[0];
        needed[0] = false;
        unload.invoke(map, (java.util.function.BooleanSupplier) () -> true);
        check(once == 1, "turns in one tick: " + once);
        check(turns[0] == 2, "it ends once it is needed no more: " + turns[0]);
        h.succeed();
    }
    //?}
}
