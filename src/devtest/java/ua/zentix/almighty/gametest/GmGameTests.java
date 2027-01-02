package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.script.ScriptApi;
import ua.zentix.almighty.view.Png;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.policy.Policy;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * GM mod in the world: bridge methods as the bridge calls them (JSON parameters), but on the server thread
 * without HTTP. Each test has its own batch: job clocks and GM tickets are shared server-wide.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmGameTests {
    private GmGameTests() {}

    static GmServer gm(GameTestHelper h) {
        GmServer gm = GmServer.of(h.getLevel().getServer());
        if (gm == null) throw new GameTestAssertException("game master is not running");
        SharedState.own(h.getLevel().getServer(), gm);
        return gm;
    }

    /**
     * The profile every test runs on unless it picks another. A test that needs another profile writes it and
     * puts this one back with {@link #restoreProfile}.
     */
    static final String DEFAULT_PROFILE = "survival-friends";

    /** The world back on {@link #DEFAULT_PROFILE} (setup done), read at once. */
    static void restoreProfile(GameTestHelper h, GmServer gm) {
        useProfile(h, gm, DEFAULT_PROFILE);
    }

    /** The world on {@code profile} (world.toml, setup done), read at once. */
    static void useProfile(GameTestHelper h, GmServer gm, String profile) {
        useProfile(gm, profile);
    }

    static void useProfile(GmServer gm, String profile) {
        try {
            // The tests' profile is the world's own; a test that chose one for the server leaves none behind.
            ua.zentix.almighty.policy.Setup.write(gm.profiles().serverToml(), new ua.zentix.almighty.policy.Setup.World(null, false, false));
            ua.zentix.almighty.policy.Setup.write(gm.profiles().worldToml(), new ua.zentix.almighty.policy.Setup.World(profile, false, false));
        } catch (IOException e) {
            throw new GameTestAssertException("world.toml: " + e);
        }
        gm.profiles().reread();
        gm.profiles().refresh(gm.server().getResourceManager(), System.currentTimeMillis());
        if (!gm.profiles().active().name().equals(profile)) {
            throw new GameTestAssertException("the world is not on " + profile + ": " + gm.profiles().active().name() + " " + gm.profiles().errors());
        }
    }

    static CompletableFuture<JsonElement> call(GameTestHelper h, String method, JsonObject params) {
        try {
            return gm(h).dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, method, params);
        } catch (RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /** A method called past the choke point (no deny list): for tests of the layers underneath it. */
    static CompletableFuture<JsonElement> direct(GameTestHelper h, String method, JsonObject params) {
        try {
            return Api.methods(gm(h)).get(method).call(new Args(params));
        } catch (RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /**
     * A live mind for a test, opened by the gm agent unless it is live already (only a live mind acts;
     * its rights are the host agent's).
     */
    static void mind(GmServer gm, String name) {
        if (gm.minds().isLive(name)) return;
        try {
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening(name, "agent:gm", null, null, null,
                    java.util.List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new GameTestAssertException("open mind " + name + ": " + e.getMessage());
        }
    }

    static JsonObject params(String json, Object... args) {
        return JsonParser.parseString(String.format(Locale.ROOT, json, args)).getAsJsonObject();
    }

    /** A file under media/, written as the bridge does it, on a thread of its own: never on the server's. */
    static CompletableFuture<JsonElement> media(GameTestHelper h, String path, byte[] file) {
        JsonObject p = params("{\"action\":\"write\",\"path\":\"%s\",\"text\":{\"base64\":\"%s\"}}", path, java.util.Base64.getEncoder().encodeToString(file));
        return CompletableFuture.supplyAsync(() -> call(h, "file", p).join());
    }

    /** A place as calls and answers write it. */
    static String json(BlockPos p) {
        return "[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]";
    }

    static String at(GameTestHelper h, int x, int y, int z) {
        return json(h.absolutePos(new BlockPos(x, y, z)));
    }

    private static void ready(CompletableFuture<JsonElement> f) {
        if (!f.isDone()) throw new GameTestAssertException("not ready yet");
    }

    /** A call that completed immediately (the server thread calls a method from a test, without the task queue). */
    static JsonElement now(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "server-thread call did not run immediately");
        return f.join();
    }

    /** A call finished off the server thread (catalog searches): it needs no further ticks, so a timed wait is safe. */
    static JsonElement soon(CompletableFuture<JsonElement> f) {
        try {
            return f.get(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new GameTestAssertException("call failed: " + e);
        }
    }

    private static JsonObject result(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "call has not finished yet");
        try {
            return f.join().getAsJsonObject();
        } catch (CompletionException e) {
            throw new GameTestAssertException("call failed: " + e.getCause());
        }
    }

    /**
     * A response appended by a thread outside the server (snapshot images use {@code thenApplyAsync}): GameTest
     * runs ticks without pauses, so the test tick timeout would expire before that thread finishes. Await the job
     * by ticks ({@link #viewsEnded}), then this tail here with a generous wall-clock timeout: it does not await the server thread.
     */
    static JsonObject settled(CompletableFuture<JsonElement> f) {
        try {
            return f.get(30, TimeUnit.SECONDS).getAsJsonObject();
        } catch (TimeoutException e) {
            throw new GameTestAssertException("no response 30 s after job completion");
        } catch (ExecutionException e) {
            throw new GameTestAssertException("call failed: " + e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GameTestAssertException("response wait interrupted");
        }
    }

    /** Snapshots ({@code map}, {@code look}) in the job queue have finished. */
    private static void viewsEnded(GameTestHelper h) {
        for (JsonElement e : gm(h).jobs().describe()) {
            JsonObject job = e.getAsJsonObject();
            String kind = job.get("kind").getAsString(), state = job.get("state").getAsString();
            boolean view = kind.equals("map") || kind.equals("look");
            check(!view || !(state.equals("waiting") || state.equals("running")), "snapshot is still running: " + job);
        }
    }

    /** The newest change: each test runs in its own batch, so no other test's change is newer. */
    static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    static int count(ServerPlayer p, net.minecraft.world.item.Item item) {
        int n = 0;
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            if (p.getInventory().getItem(i).is(item)) n += p.getInventory().getItem(i).getCount();
        }
        return n;
    }

    static String xyz(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    static Policy owners(UUID... ids) {
        StringBuilder s = new StringBuilder("preset = \"private\"\nidentity = \"proxy\"\nowners = [");
        for (int i = 0; i < ids.length; i++) s.append(i > 0 ? ", " : "").append('"').append(ids[i]).append('"');
        try {
            return Policy.parse(s.append("]").toString());
        } catch (Policy.Invalid e) {
            throw new GameTestAssertException("policy: " + e.getMessage());
        }
    }

    static void check(boolean ok, String message) {
        if (!ok) throw new GameTestAssertException(message);
    }

    /**
     * {@link #check} for {@code thenWaitUntil} on work done in real time (another thread, chunks): empty ticks run by the
     * thousand a second, so a tick that still waits takes a millisecond and a timeout in ticks is no shorter than that.
     */
    static void inRealTime(boolean ok, String message) {
        if (!ok) pace(1);
        check(ok, message);
    }

    /**
     * Takes away what a test built above its site, from its corner to there: the game clears only the site itself before the next test
     * (on 1.21.1 also 20 blocks above it), which may be a map read from above.
     */
    static void clearAbove(GameTestHelper h, int x, int y, int z) {
        for (BlockPos p : BlockPos.betweenClosed(h.absolutePos(new BlockPos(0, 12, 0)), h.absolutePos(new BlockPos(x, y, z)))) {
            if (!h.getLevel().getBlockState(p).isAir()) h.getLevel().setBlock(p, Blocks.AIR.defaultBlockState(), 2);
        }
    }

    /**
     * This tick takes {@code ms} at least: for work in real time measured in ticks (a follower's search while the one it
     * follows walks on), or a script's seconds. Other threads run meanwhile; only the test's ticks slow down.
     */
    static void pace(int ms) {
        try {
            // Not parkNanos: a task queued for the server thread meanwhile ends that at once.
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Runs commands as the server at the level's origin inside {@code change}, the way a GM call does: the journal
     * records what the commands record at the operation (a test's own {@code setBlock} is not recorded).
     */
    static void within(GameTestHelper h, ua.zentix.almighty.audit.Journal.Change change, String... commands) {
        ua.zentix.almighty.audit.Journal.with(change, () -> ua.zentix.almighty.act.CommandRunner.run(h.getLevel().getServer(), h.getLevel(),
                net.minecraft.world.phys.Vec3.ZERO, null, java.util.List.of(commands), true));
    }

    /** Make the box chunks and neighbor ring full immediately: background loading cannot keep up with GameTest ticks. */
    static void loadNow(GameTestHelper h, int x1, int z1, int x2, int z2) {
        BlockPos a = h.absolutePos(new BlockPos(x1, 0, z1)), b = h.absolutePos(new BlockPos(x2, 0, z2));
        for (int cx = (Math.min(a.getX(), b.getX()) >> 4) - 1; cx <= (Math.max(a.getX(), b.getX()) >> 4) + 1; cx++) {
            for (int cz = (Math.min(a.getZ(), b.getZ()) >> 4) - 1; cz <= (Math.max(a.getZ(), b.getZ()) >> 4) + 1; cz++) {
                h.getLevel().getChunk(cx, cz);
            }
        }
    }

    /**
     * {@code wait: 0} answers at once: called on the server thread, the build's answer (the job as it stands) is ready
     * before the call returns, with no timer hop through a shared pool (a GameTest tick is not 50 ms, and a busy pool
     * thread once kept the answer away for more than 11 ticks on CI: {@code barForTheRequesterAndOneReceiptAfterTheJob}).
     */
    @GameTest(template = "floor", batch = "gm_build_wait0", timeoutTicks = 200, skyAccess = true)
    public static void waitZeroAnswersAtOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        loadNow(h, 0, 0, 15, 15);
        java.util.concurrent.CompletableFuture<JsonElement> answer = gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "build", params(
                "{\"ops\":[{\"op\":\"fill\",\"from\":%s,\"to\":%s,\"block\":\"minecraft:stone\"}],\"wait\":0}", at(h, 0, 2, 0), at(h, 15, 5, 15)));
        check(answer.isDone() && !answer.isCompletedExceptionally(), "wait 0 answered in the same tick: " + answer);
        long id = answer.join().getAsJsonObject().get("id").getAsLong();
        h.succeedWhen(() -> check(gm.jobs().get(id).state().finished(), "build still running"));
    }

    /**
     * What a test leaves of the state every test shares does not reach the next batch ({@link SharedState}): once a failed
     * test's policy failed 37 others, its clock three, its difficulty two.
     */
    @GameTest(template = "floor", batch = "gm_shared_state")
    public static void whatATestLeavesIsPutBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        var policy = gm.policies().current();
        loadNow(h, 0, 0, 4, 4);
        ServerPlayer left = player(h, "left-behind", UUID.randomUUID());
        now(call(h, "bot.spawn", params("{\"name\":\"GmLeft\",\"pos\":%s}", at(h, 4, 2, 4))));
        now(call(h, "rule.add", params("{\"on\":\"tick\",\"name\":\"left-rule\",\"then\":[" + Gt.EMIT + "]}")));
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\""));
        useProfile(h, gm, "public");
        server.setDifficulty(net.minecraft.world.Difficulty.PEACEFUL, true);
        Ticks.testClock(true);
        long a = Ticks.jobNanos(), b = Ticks.jobNanos();
        check(b - a >= 1_000_000L, "the tests' clock: 1 ms per reading: " + (b - a));
        gm.pause().pause(null);
        call(h, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:stone\"}],\"wait\":0}", at(h, 2, 2, 2)));
        check(gm.jobs().running() == 1, "a build is left at work: " + gm.jobs().describe());

        // What the runner calls before each batch.
        SharedState.putBackNow();
        check(Ticks.jobNanos() >= b, "the clock never runs backwards");

        check(gm.policies().current() == policy && gm.profiles().active().name().equals(DEFAULT_PROFILE), "policy and profile: " + gm.profiles().active().name());
        check(server.getWorldData().getDifficulty() == SharedState.DIFFICULTY, "difficulty: " + server.getWorldData().getDifficulty());
        check(!gm.pause().all() && gm.jobs().running() == 0 && !gm.rules().describe().toString().contains("left-rule")
                && gm.rules().describe().toString().contains("default-route"), "at work: " + gm.jobs().active() + gm.rules().describe());
        check(server.getPlayerList().getPlayers().isEmpty() && gm.bots().all().isEmpty(), "online: " + server.getPlayerList().getPlayers());
        // The clock tells real time again: two readings differ by no more than what passed around them.
        long from = System.nanoTime();
        a = Ticks.jobNanos();
        b = Ticks.jobNanos();
        check(b >= a && b - a <= System.nanoTime() - from, "the clock runs on by itself: " + (b - a));
        h.succeed();
    }

    /**
     * A 16×4×16 build runs in portions across ticks (the clock advances 1 ms per call: 3 portions per tick),
     * placing positions as {@code /fill}: a chest is replaced without dropped items; undo restores blocks and chest
     * contents; a second undo of the same build is an error.
     */
    @GameTest(template = "field", batch = "gm_build", timeoutTicks = 400, skyAccess = true)
    public static void buildRunsAcrossTicksAndUndoRestores(GameTestHelper h) {
        // 1 ms per job clock reading.
        Ticks.testClock(true);
        BlockPos chest = new BlockPos(20, 2, 20), gold = new BlockPos(21, 2, 20);
        h.setBlock(chest, Blocks.CHEST);
        ChestBlockEntity be = Gt.blockEntity(h, chest, ChestBlockEntity.class);
        be.setItem(0, new ItemStack(Items.DIAMOND, 3));
        h.setBlock(gold, Blocks.GOLD_BLOCK);
        loadNow(h, 16, 16, 31, 31);
        CompletableFuture<JsonElement> build = call(h, "build", params(
                "{\"ops\":[{\"op\":\"fill\",\"from\":%s,\"to\":%s,\"block\":\"minecraft:stone\"}],\"wait\":50}",
                at(h, 16, 2, 16), at(h, 31, 5, 31)));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>(), redo = new AtomicReference<>();
        AtomicLong id = new AtomicLong();
        h.startSequence()
                .thenExecuteAfter(2, () -> {
                    JsonObject job = gm(h).jobs().describe().get(0).getAsJsonObject();
                    check(job.get("kind").getAsString().equals("build"), "first job is not a build: " + job);
                    long done = job.get("done").getAsLong();
                    check(job.get("state").getAsString().equals("running") && done > 0 && done < 1024,
                            "build is not sliced: " + job);
                })
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done"), "build: " + r);
                    check(r.get("changed").getAsLong() == 1024, "changed count is not 1024: " + r);
                    id.set(r.get("change").getAsLong());
                    // Offered by the change, which outlives the job.
                    check(r.get("undo").getAsString().equals("build {undo_change: " + id.get() + "}"), "how to undo it: " + r);
                    for (int x = 16; x <= 31; x++) for (int y = 2; y <= 5; y++) for (int z = 16; z <= 31; z++) h.assertBlockPresent(Blocks.STONE, x, y, z);
                    AABB box = new AABB(net.minecraft.world.phys.Vec3.atCenterOf(h.absolutePos(new BlockPos(15, 1, 15))), net.minecraft.world.phys.Vec3.atCenterOf(h.absolutePos(new BlockPos(32, 7, 32))));
                    check(h.getLevel().getEntitiesOfClass(ItemEntity.class, box).isEmpty(), "chest dropped items");
                    undo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", id.get())));
                })
                .thenWaitUntil(() -> ready(undo.get()))
                .thenExecute(() -> {
                    JsonObject r = result(undo.get()).getAsJsonObject("job");
                    check(r.get("state").getAsString().equals("done") && r.get("revert_of_change").getAsLong() == id.get()
                            && r.get("changed").getAsLong() > 0, "undo {change} reverts the build: " + r);
                    h.assertBlockPresent(Blocks.CHEST, chest);
                    ChestBlockEntity back = Gt.blockEntity(h, chest, ChestBlockEntity.class);
                    check(back.getItem(0).is(Items.DIAMOND) && back.getItem(0).getCount() == 3, "chest after undo: " + back.getItem(0));
                    h.assertBlockPresent(Blocks.GOLD_BLOCK, gold);
                    h.assertBlockPresent(Blocks.AIR, new BlockPos(16, 2, 16));
                    h.assertBlockPresent(Blocks.AIR, new BlockPos(31, 5, 31));
                    try {
                        gm(h).dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "undo", params("{\"change\":%d}", id.get()));
                        check(false, "second undo of the same build succeeded");
                    } catch (RpcException e) {
                        check(e.getMessage().contains("already undone"), "second undo: " + e);
                    }
                    // The undo brought the chest back full itself: undoing the undo (a redo) is no conflict there.
                    redo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> ready(redo.get()))
                .thenExecute(() -> {
                    JsonObject r = result(redo.get()).getAsJsonObject("job");
                    check(r.get("state").getAsString().equals("done") && !r.has("conflicts"), "redo: " + r);
                    h.assertBlockPresent(Blocks.STONE, chest);
                    Ticks.testClock(false);
                })
                .thenSucceed();
    }

    /**
     * One building is one call (docs/features/building.md, Limits): a plan of more than 10,000 operations, each its own
     * position and laid over by the next ones, builds as one job into one change, and one undo takes all of it back.
     */
    @GameTest(template = "field", batch = "gm_build_many_ops", timeoutTicks = 30_000, skyAccess = true)
    public static void aBuildOfManyOperationsIsOneUndo(GameTestHelper h) {
        BlockPos gold = new BlockPos(21, 2, 20);
        h.setBlock(gold, Blocks.GOLD_BLOCK);
        loadNow(h, 16, 16, 31, 31);
        StringBuilder ops = new StringBuilder();
        int count = 0;
        for (String block : new String[] {"dirt", "glass", "dirt", "glass", "dirt", "glass", "dirt", "glass", "dirt", "glass", "stone"}) {
            for (int x = 16; x <= 31; x++) for (int y = 2; y <= 5; y++) for (int z = 16; z <= 31; z++, count++) {
                ops.append(count == 0 ? "" : ",").append("{\"op\":\"set\",\"pos\":").append(at(h, x, y, z)).append(",\"block\":\"").append(block).append("\"}");
            }
        }
        check(count > 10_000, "operations: " + count);
        long total = count;
        CompletableFuture<JsonElement> build = call(h, "build", params("{\"ops\":[%s],\"wait\":50}", ops));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> inRealTime(build.isDone(), "the build is still running"))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done") && r.get("total").getAsLong() == total && !r.has("undo_partial"), "build: " + r);
                    for (int x = 16; x <= 31; x++) for (int y = 2; y <= 5; y++) for (int z = 16; z <= 31; z++) h.assertBlockPresent(Blocks.STONE, x, y, z);
                    undo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> inRealTime(undo.get().isDone(), "the undo is still running"))
                .thenExecute(() -> {
                    JsonObject r = result(undo.get()).getAsJsonObject("job");
                    check(r.get("state").getAsString().equals("done") && !r.has("conflicts"), "undo: " + r);
                    for (int x = 16; x <= 31; x++) for (int y = 2; y <= 5; y++) for (int z = 16; z <= 31; z++) {
                        BlockPos p = new BlockPos(x, y, z);
                        h.assertBlockPresent(p.equals(gold) ? Blocks.GOLD_BLOCK : Blocks.AIR, p);
                    }
                })
                .thenSucceed();
    }

    /** Undoing a build with a door leaves no door item (a door's other half broken by a write drops nothing). */
    @GameTest(template = "floor", batch = "gm_undo_door", timeoutTicks = 400, skyAccess = true)
    public static void undoOfADoorDropsNothing(GameTestHelper h) {
        loadNow(h, 0, 0, 8, 8);
        CompletableFuture<JsonElement> build = call(h, "build", params(
                "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:oak_door[half=lower,facing=north]\"},"
                        + "{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:oak_door[half=upper,facing=north]\"}],\"wait\":50}",
                at(h, 5, 2, 5), at(h, 5, 3, 5)));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done"), "build: " + r);
                    h.assertBlockPresent(Blocks.OAK_DOOR, new BlockPos(5, 3, 5));
                    undo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> ready(undo.get()))
                .thenIdle(2)
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.AIR, new BlockPos(5, 2, 5));
                    h.assertBlockPresent(Blocks.AIR, new BlockPos(5, 3, 5));
                    var items = h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(5, 2, 5))).inflate(3));
                    check(items.isEmpty(), "a free item after undo: " + items);
                })
                .thenSucceed();
    }

    /**
     * Undo never destroys what others did since (critique S3): a build's undo leaves a block a player put
     * there since, and a chest the build placed that someone filled since; the rest goes back.
     */
    @GameTest(template = "floor", batch = "gm_undo_conflicts", timeoutTicks = 400, skyAccess = true)
    public static void jobUndoLeavesLaterWork(GameTestHelper h) {
        BlockPos a = new BlockPos(2, 2, 2), b = new BlockPos(3, 2, 2), box = new BlockPos(4, 2, 2);
        loadNow(h, 0, 0, 8, 8);
        CompletableFuture<JsonElement> build = call(h, "build", params(
                "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:stone\"},{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:stone\"},"
                        + "{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:chest\"}],\"wait\":50}",
                at(h, 2, 2, 2), at(h, 3, 2, 2), at(h, 4, 2, 2)));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done"), "build: " + r);
                    // A player's work afterwards: a block replaced, the chest filled.
                    h.setBlock(b, Blocks.GOLD_BLOCK);
                    Gt.blockEntity(h, box, ChestBlockEntity.class).setItem(0, new ItemStack(Items.EMERALD, 2));
                    undo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> ready(undo.get()))
                .thenExecute(() -> {
                    JsonObject r = result(undo.get()).getAsJsonObject("job");
                    check(r.get("state").getAsString().equals("done") && r.has("conflicts") && r.get("conflicts").getAsLong() == 2, "undo: " + r);
                    h.assertBlockPresent(Blocks.AIR, a);
                    h.assertBlockPresent(Blocks.GOLD_BLOCK, b);
                    h.assertBlockPresent(Blocks.CHEST, box);
                    ItemStack kept = Gt.blockEntity(h, box, ChestBlockEntity.class).getItem(0);
                    check(kept.is(Items.EMERALD) && kept.getCount() == 2, "the filled chest stays: " + kept);
                })
                .thenSucceed();
    }

    /**
     * The journal keeps a chest's contents when a write empties it first (a build's own clear; /setblock on 1.21.1):
     * undoing the change brings the chest back full.
     */
    @GameTest(template = "floor", batch = "gm_undo_chest", timeoutTicks = 400, skyAccess = true)
    public static void changeUndoRestoresChestContents(GameTestHelper h) {
        BlockPos byBuild = new BlockPos(2, 2, 6), byCommand = new BlockPos(4, 2, 6);
        loadNow(h, 0, 0, 8, 8);
        for (BlockPos c : new BlockPos[] {byBuild, byCommand}) {
            h.setBlock(c, Blocks.CHEST);
            Gt.blockEntity(h, c, ChestBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, 4));
        }
        BlockPos cmd = h.absolutePos(byCommand);
        CompletableFuture<JsonElement> build = call(h, "build", params(
                "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:stone\"}],\"wait\":50}", at(h, 2, 2, 6)));
        long[] changes = new long[2];
        AtomicReference<CompletableFuture<JsonElement>> undoBuild = new AtomicReference<>(), undoCommand = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    check(result(build).has("change"), "the build is a change: " + result(build));
                    changes[0] = result(build).get("change").getAsLong();
                    call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}", cmd.getX(), cmd.getY(), cmd.getZ())).join();
                    changes[1] = gm(h).journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
                    h.assertBlockPresent(Blocks.STONE, byBuild);
                    h.assertBlockPresent(Blocks.STONE, byCommand);
                    undoBuild.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", changes[0])));
                    undoCommand.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", changes[1])));
                })
                .thenWaitUntil(() -> {
                    ready(undoBuild.get());
                    ready(undoCommand.get());
                })
                .thenWaitUntil(() -> {
                    for (BlockPos c : new BlockPos[] {byBuild, byCommand}) {
                        h.assertBlockPresent(Blocks.CHEST, c);
                        ItemStack back = Gt.blockEntity(h, c, ChestBlockEntity.class).getItem(0);
                        check(back.is(Items.DIAMOND) && back.getCount() == 4, "chest at " + c + " after undo: " + back);
                    }
                })
                .thenSucceed();
    }

    /**
     * #618 U5: a build's palette takes a block with its block entity's NBT, as {@code /setblock} does (a workspace's
     * converted schematic places chests with their contents through plain build ops); the undo removes it.
     */
    @GameTest(template = "floor", batch = "gm_build_nbt", timeoutTicks = 400, skyAccess = true)
    public static void aPaletteBlockCarriesItsNbtAndUndoRemovesIt(GameTestHelper h) {
        BlockPos chest = new BlockPos(3, 2, 3);
        loadNow(h, 0, 0, 8, 8);
        CompletableFuture<JsonElement> build = call(h, "build", params("{\"ops\":[{\"op\":\"layers\",\"origin\":%s,\"palette\":{\"c\":"
                + "\"minecraft:chest{Items:[{Slot:0b,id:\\\"minecraft:bread\\\",count:2}]}\"},\"layers\":[[\"c\"]]}],\"wait\":50}", at(h, 3, 2, 3)));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenWaitUntil(() -> h.assertBlockPresent(Blocks.CHEST, chest))
                .thenExecute(() -> {
                    ItemStack bread = Gt.blockEntity(h, chest, ChestBlockEntity.class).getItem(0);
                    check(bread.is(Items.BREAD) && bread.getCount() == 2, "the chest holds its items: " + bread);
                    check(result(build).has("change"), "the build is a change: " + result(build));
                    undo.set(call(h, "undo", params("{\"change\":%d,\"wait\":50}", result(build).get("change").getAsLong())));
                })
                .thenWaitUntil(() -> ready(undo.get()))
                .thenWaitUntil(() -> check(!h.getLevel().getBlockState(h.absolutePos(chest)).is(Blocks.CHEST), "the undo removed the chest"))
                .thenExecute(() -> {
                    var dropped = h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                            new net.minecraft.world.phys.AABB(h.absolutePos(chest)).inflate(4));
                    // What the chest and its undo could drop; another test may have left something of its own near by.
                    check(dropped.stream().noneMatch(i -> i.getItem().is(Items.BREAD) || i.getItem().is(Items.CHEST)), "the undo drops no bread, chest at " + h.absolutePos(chest) + ": "
                            + dropped.stream().map(i -> i.getItem() + " at " + i.position() + " age " + i.getAge()).toList());
                })
                .thenSucceed();
    }

    /** Unchanged positions (air over air) count toward a portion too: an empty 16×4×16 box cannot finish as one portion in one tick. */
    @GameTest(template = "field", batch = "gm_build_air", timeoutTicks = 400, skyAccess = true)
    public static void unchangedPlacesCountTowardUnits(GameTestHelper h) {
        // 1 ms per job clock reading.
        Ticks.testClock(true);
        loadNow(h, 16, 16, 31, 31);
        CompletableFuture<JsonElement> build = call(h, "build", params(
                "{\"ops\":[{\"op\":\"fill\",\"from\":%s,\"to\":%s,\"block\":\"minecraft:air\"}],\"wait\":50}",
                at(h, 16, 6, 16), at(h, 31, 9, 31)));
        h.startSequence()
                .thenExecuteAfter(2, () -> {
                    JsonObject job = gm(h).jobs().describe().get(0).getAsJsonObject();
                    long done = job.get("done").getAsLong();
                    check(job.get("kind").getAsString().equals("build") && done > 0 && done < 1024, "empty box is not sliced: " + job);
                })
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done") && r.get("unchanged").getAsLong() == 1024 && r.get("changed").getAsLong() == 0,
                            "air build: " + r);
                    Ticks.testClock(false);
                })
                .thenSucceed();
    }

    /** keep places only into air; hollow places a shell with air inside; outline leaves the interior unchanged. */
    @GameTest(template = "field", batch = "gm_modes", timeoutTicks = 200, skyAccess = true)
    public static void fillModes(GameTestHelper h) {
        h.setBlock(new BlockPos(10, 3, 10), Blocks.DIRT);
        h.setBlock(new BlockPos(32, 4, 32), Blocks.DIRT);
        loadNow(h, 8, 8, 34, 34);
        CompletableFuture<JsonElement> build = call(h, "build", params("""
                {"ops":[
                  {"op":"fill","from":%s,"to":%s,"block":"minecraft:stone","mode":"keep"},
                  {"op":"fill","from":%s,"to":%s,"block":"minecraft:glass","mode":"hollow"},
                  {"op":"fill","from":%s,"to":%s,"block":"minecraft:oak_planks","mode":"outline"}
                ],"wait":50}""",
                at(h, 8, 3, 8), at(h, 12, 3, 12), at(h, 20, 2, 20), at(h, 24, 6, 24), at(h, 30, 2, 30), at(h, 34, 6, 34)));
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    JsonObject r = result(build);
                    check(r.get("state").getAsString().equals("done") && r.get("kept").getAsLong() == 1, "build: " + r);
                    h.assertBlockPresent(Blocks.DIRT, new BlockPos(10, 3, 10));
                    h.assertBlockPresent(Blocks.STONE, new BlockPos(8, 3, 8));
                    h.assertBlockPresent(Blocks.GLASS, new BlockPos(20, 4, 22));
                    h.assertBlockPresent(Blocks.AIR, new BlockPos(22, 4, 22));
                    h.assertBlockPresent(Blocks.OAK_PLANKS, new BlockPos(34, 4, 32));
                    h.assertBlockPresent(Blocks.DIRT, new BlockPos(32, 4, 32));
                })
                .thenSucceed();
    }

    /** Blocks to text and back: {@code blocks} to a {@code layers} operation elsewhere yields the same text. */
    @GameTest(template = "field", batch = "gm_layers", timeoutTicks = 200, skyAccess = true)
    public static void blocksRoundTripThroughLayers(GameTestHelper h) {
        h.setBlock(new BlockPos(8, 2, 8), Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST));
        h.setBlock(new BlockPos(9, 2, 8), Blocks.STONE);
        h.setBlock(new BlockPos(10, 3, 10), Blocks.GLASS);
        h.setBlock(new BlockPos(9, 2, 10), Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.SOUTH));
        JsonObject source = result(call(h, "blocks", params("{\"from\":%s,\"to\":%s}", at(h, 8, 2, 8), at(h, 10, 3, 10))));
        check(source.getAsJsonObject("palette").size() == 4, "palette: " + source.get("palette"));
        JsonObject palette = source.getAsJsonObject("palette").deepCopy();
        palette.addProperty(".", "minecraft:air");
        JsonObject layers = new JsonObject();
        layers.addProperty("op", "layers");
        layers.add("origin", JsonParser.parseString(at(h, 40, 2, 40)));
        layers.add("palette", palette);
        layers.add("layers", source.get("layers"));
        JsonArray ops = new JsonArray();
        ops.add(layers);
        JsonObject buildParams = new JsonObject();
        buildParams.add("ops", ops);
        buildParams.addProperty("wait", 50);
        loadNow(h, 40, 40, 42, 42);
        CompletableFuture<JsonElement> build = call(h, "build", buildParams);
        h.startSequence()
                .thenWaitUntil(() -> ready(build))
                .thenExecute(() -> {
                    check(result(build).get("state").getAsString().equals("done"), "build: " + result(build));
                    JsonObject copy = result(call(h, "blocks", params("{\"from\":%s,\"to\":%s}", at(h, 40, 2, 40), at(h, 42, 3, 42))));
                    check(copy.get("palette").equals(source.get("palette")), "copy palette: " + copy.get("palette") + " ≠ " + source.get("palette"));
                    check(copy.get("layers").equals(source.get("layers")), "copy layers: " + copy.get("layers") + " ≠ " + source.get("layers"));
                })
                .thenSucceed();
    }

    /**
     * Commands with output (errors: {@code ok: false} and text), a function from lines without a file or
     * {@code /reload}, with a macro; parse errors identify the line. Cyrillic function lines remain Unicode input fixtures.
     */
    @GameTest(template = "floor", batch = "gm_commands", skyAccess = true)
    public static void commandsAndFunctions(GameTestHelper h) {
        JsonArray out = now(call(h, "command", params("{\"commands\":[\"time query daytime\",\"/setblock %s minecraft:emerald_block\",\"no_such_command\"]}",
                at(h, 4, 2, 4).replaceAll("[\\[\\],]", " ").strip()))).getAsJsonArray();
        JsonObject time = out.get(0).getAsJsonObject();
        check(time.get("ok").getAsBoolean() && time.has("output"), "time query: " + time);
        check(out.get(1).getAsJsonObject().get("ok").getAsBoolean(), "setblock: " + out.get(1));
        h.assertBlockPresent(Blocks.EMERALD_BLOCK, new BlockPos(4, 2, 4));
        JsonObject bad = out.get(2).getAsJsonObject();
        check(!bad.get("ok").getAsBoolean() && bad.has("errors"), "unknown command: " + bad);

        JsonObject fn = now(call(h, "function", params(
                "{\"lines\":[\"# комментарий\",\"setblock ~ ~ ~ minecraft:gold_block\",\"$setblock ~1 ~ ~ $(block)\"],\"pos\":%s,\"args\":{\"block\":\"minecraft:diamond_block\"}}",
                at(h, 6, 2, 6)))).getAsJsonObject();
        check(fn.get("ok").getAsBoolean(), "function: " + fn);
        h.assertBlockPresent(Blocks.GOLD_BLOCK, new BlockPos(6, 2, 6));
        h.assertBlockPresent(Blocks.DIAMOND_BLOCK, new BlockPos(7, 2, 6));

        CompletableFuture<JsonElement> broken = call(h, "function", params("{\"lines\":[\"say раз\",\"setblok ~ ~ ~ stone\"]}"));
        check(broken.isCompletedExceptionally(), "parse error was not detected");
        try {
            broken.join();
        } catch (CompletionException e) {
            check(e.getCause() instanceof RpcException rpc && rpc.getMessage().contains("line 2"), "parse error: " + e.getCause());
        }
        h.succeed();
    }

    private static BufferedImage image(JsonObject result) {
        try {
            return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(result.get("png_base64").getAsString())));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Color at the center of cell (i, j) in a snapshot image. */
    private static int cell(BufferedImage image, JsonObject result, int i, int j) {
        int k = result.getAsJsonObject("legend").get("pixels_per_cell").getAsInt();
        return image.getRGB(i * k + k / 2, j * k + k / 2) & 0xFFFFFF;
    }

    /**
     * Server data notes are the read-only manual under {@code notes/<namespace>/}: the listing shows the Unicode test
     * resource with its first line, an empty data file removes a note, and {@code file read} returns the whole text.
     * Keep the Russian fixture to verify UTF-8 data loading.
     */
    @GameTest(template = "floor", batch = "gm_notes", skyAccess = true)
    public static void notesFromServerData(GameTestHelper h) {
        JsonObject listed = soon(call(h, "file", params("{\"action\":\"list\",\"path\":\"notes/almighty/\"}"))).getAsJsonObject();
        check(!listed.toString().contains("notes/almighty/empty.md"), "empty note was not removed: " + listed);
        JsonObject note = null;
        for (JsonElement e : listed.getAsJsonArray("files")) {
            if (e.getAsJsonObject().get("path").getAsString().equals("notes/almighty/gametest.md")) note = e.getAsJsonObject();
        }
        check(note != null, "missing notes/almighty/gametest.md: " + listed);
        check(note.get("first").getAsString().startsWith("Памятка проверки:"), "first line: " + note);
        check(!note.has("text"), "the listing carries no text: " + note);
        JsonObject full = soon(call(h, "file", params("{\"action\":\"read\",\"path\":\"notes/almighty/gametest.md\"}"))).getAsJsonObject();
        check(full.get("text").getAsString().contains("Памятка проверки:"), "note text: " + full);
        h.succeed();
    }

    /**
     * Live catalog ({@code file search} under {@code catalog/<kind>}): block states, recipes, commands and mod config of
     * the running server, paged (secret-looking config keys: {@code CatalogTest}). A world file written through the
     * bridge records who wrote it and is removed by empty text.
     */
    @GameTest(template = "floor", batch = "gm_catalog", timeoutTicks = 200, skyAccess = true)
    public static void catalogAndWorldFiles(GameTestHelper h) {
        JsonObject stairs = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/blocks\",\"query\":\"minecraft:oak_stairs\"}"))).getAsJsonObject();
        JsonObject entry = stairs.getAsJsonArray("entries").get(0).getAsJsonObject();
        check(entry.get("id").getAsString().equals("minecraft:oak_stairs"), "first block: " + stairs);
        check(entry.get("states").getAsString().contains("facing=north|south|west|east"), "stairs states: " + entry);
        JsonObject recipes = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/recipes\",\"query\":\"oak_planks\"}"))).getAsJsonObject();
        check(recipes.get("total").getAsInt() >= 1 && recipes.getAsJsonArray("entries").size() <= ua.zentix.almighty.documents.FileTree.MAX_FOUND, "recipes: " + recipes);
        // Plan 5.1: loot tables, advancements and recipe types are in the catalog too.
        JsonObject loot = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/loot_tables\",\"query\":\"minecraft:chests/simple_dungeon\"}"))).getAsJsonObject();
        check(loot.toString().contains("\"id\":\"minecraft:chests/simple_dungeon\"") && loot.toString().contains("\"group\":\"chests\""), "loot tables: " + loot);
        JsonObject adv = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/advancements\",\"query\":\"minecraft:story/mine_stone\"}"))).getAsJsonObject();
        check(adv.toString().contains("\"parent\":\"minecraft:story/root\"") && adv.toString().contains("\"title\""), "advancements: " + adv);
        JsonObject types = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/recipe_types\",\"query\":\"minecraft:smelting\"}"))).getAsJsonObject();
        check(types.get("total").getAsInt() >= 1, "recipe types: " + types);
        // Every registry is a kind, the game's and data packs', and every one of them is named.
        for (String[] one : new String[][] {{"sound_event", "minecraft:entity.creeper.primed"}, {"worldgen/structure", "minecraft:village_plains"}, {"particle_type", "minecraft:flame"},
                {"damage_type", "minecraft:lava"}, {"entity_type", "minecraft:pig"}}) {
            JsonObject found = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/%s\",\"query\":\"%s\"}", one[0], one[1]))).getAsJsonObject();
            check(found.toString().contains("\"id\":\"" + one[1] + "\""), one[0] + ": " + found);
        }
        var known = new java.util.TreeMap<String, Integer>();
        for (int at = 0, more = 1; more > 0; ) {
            JsonObject page = soon(call(h, "file", params("{\"action\":\"list\",\"path\":\"catalog/registries\",\"offset\":%d}", at))).getAsJsonObject();
            for (JsonElement r : page.getAsJsonArray("entries")) known.put(r.getAsJsonObject().get("path").getAsString(), r.getAsJsonObject().get("size").getAsInt());
            more = page.has("next_offset") ? 1 : 0;
            if (more > 0) at = page.get("next_offset").getAsInt();
        }
        check(known.size() >= net.minecraft.core.registries.BuiltInRegistries.REGISTRY.size() && known.keySet().containsAll(List.of("catalog/blocks", "catalog/sound_event", "catalog/predicate", "catalog/loot_tables")), "all registries: " + known);
        for (var r : known.entrySet()) {
            JsonObject whole = soon(call(h, "file", params("{\"action\":\"list\",\"path\":\"%s\"}", r.getKey()))).getAsJsonObject();
            // The dimensions listed are the worlds there are, not their settings.
            check(whole.get("total").getAsInt() == r.getValue() || r.getKey().equals("catalog/dimensions"), r + ": " + whole.get("total"));
        }
        // One entry each, whatever the version keeps as a registry (recipes and advancements from 26.3 on).
        for (String once : List.of("minecraft:oak_planks", "minecraft:story/mine_stone")) {
            JsonObject found = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/\",\"query\":\"%s\"}", once))).getAsJsonObject();
            var kinds = new java.util.ArrayList<String>();
            for (JsonElement e : found.getAsJsonArray("entries")) if (e.getAsJsonObject().get("id").getAsString().equals(once)) kinds.add(e.getAsJsonObject().get("kind").getAsString());
            check(!kinds.isEmpty() && !kinds.contains("recipe") && !kinds.contains("advancement") && new java.util.HashSet<>(kinds).size() == kinds.size(), once + " once a kind: " + kinds);
        }
        CompletableFuture<JsonElement> none = call(h, "file", params("{\"action\":\"list\",\"path\":\"catalog/no_such_kind\"}"));
        try {
            soon(none);
            throw new GameTestAssertException("a kind nobody has");
        } catch (RuntimeException e) {
            check(String.valueOf(e).contains("catalog/registries"), "it says where the kinds are listed: " + e);
        }
        JsonObject everywhere = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/\",\"query\":\"entity.creeper.primed\"}"))).getAsJsonObject();
        check(everywhere.toString().contains("\"kind\":\"sound_event\""), "a search of everything: " + everywhere);
        JsonObject tags = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/tags\",\"query\":\"is_fire damage_type\"}"))).getAsJsonObject();
        check(tags.toString().contains("\"registry\":\"damage_type\""), "tags of any registry: " + tags);
        JsonObject commands = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/commands\",\"query\":\"gamerule\"}"))).getAsJsonObject();
        check(commands.toString().contains("\"id\":\"gamerule\""), "commands: " + commands);
        JsonObject config = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/config\",\"query\":\"almighty:bridge.port\"}"))).getAsJsonObject();
        check(config.getAsJsonArray("entries").get(0).getAsJsonObject().get("value").getAsString().equals(String.valueOf(GmConfig.BRIDGE_PORT.get())), "config: " + config);
        JsonObject all = soon(call(h, "file", params("{\"action\":\"search\",\"path\":\"catalog/\",\"query\":\"minecraft:\"}"))).getAsJsonObject();
        check(all.getAsJsonArray("entries").size() == ua.zentix.almighty.documents.FileTree.MAX_FOUND && all.get("next_offset").getAsInt() == ua.zentix.almighty.documents.FileTree.MAX_FOUND, "paging: " + all.get("total"));
        // Game 08.12: a kind's list pages too: its next_offset is taken back as offset.
        JsonObject page1 = soon(call(h, "file", params("{\"action\":\"list\",\"path\":\"catalog/blocks\"}"))).getAsJsonObject();
        int next = page1.get("next_offset").getAsInt();
        JsonObject page2 = soon(call(h, "file", params("{\"action\":\"list\",\"path\":\"catalog/blocks\",\"offset\":%d}", next))).getAsJsonObject();
        check(!page2.getAsJsonArray("entries").get(0).equals(page1.getAsJsonArray("entries").get(0)), "the next page of a list: " + page2.get("entries"));

        // A world file written by an agent on its own: read back with who wrote it, removed by empty text.
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        try {
            soon(gm(h).dispatch().invoke(agent, "file", params("{\"action\":\"write\",\"path\":\"world/gametest-arena.md\",\"text\":\"Arena at 0 64 0\"}")));
            JsonObject note = soon(gm(h).dispatch().invoke(agent, "file", params("{\"action\":\"read\",\"path\":\"world/gametest-arena.md\"}"))).getAsJsonObject();
            check(note.get("created_by").getAsString().equals("agent:gm") && note.get("text").getAsString().equals("Arena at 0 64 0"), "world file: " + note);
            soon(gm(h).dispatch().invoke(agent, "file", params("{\"action\":\"write\",\"path\":\"world/gametest-arena.md\",\"text\":\"\"}")));
            check(!soon(gm(h).dispatch().invoke(agent, "file", params("{\"action\":\"list\",\"path\":\"world/\"}"))).toString().contains("gametest-arena"),
                    "world file not removed");
        } catch (RpcException e) {
            throw new GameTestAssertException("file: " + e.getMessage());
        }
        h.succeed();
    }

    /**
     * Top map: stone-colored floor, gold column top (brighter, above the northern neighbor), shadow to its south;
     * unloaded chunks are a checkerboard. South-to-north view: column gold darkened by depth, empty ray sky-colored,
     * sky behind glass tinted. Deliver the image once; the job no longer retains it afterward.
     */
    @GameTest(template = "field", batch = "gm_view", timeoutTicks = 200, skyAccess = true)
    public static void mapAndLookViews(GameTestHelper h) {
        for (int y = 2; y <= 4; y++) h.setBlock(new BlockPos(32, y, 32), Blocks.GOLD_BLOCK);
        h.setBlock(new BlockPos(31, 3, 34), Blocks.GLASS);
        CompletableFuture<JsonElement> map = call(h, "map", params("{\"from\":[%d,%d],\"to\":[%d,%d]}",
                h.absolutePos(BlockPos.ZERO).getX(), h.absolutePos(BlockPos.ZERO).getZ(),
                h.absolutePos(new BlockPos(63, 0, 63)).getX(), h.absolutePos(new BlockPos(63, 0, 63)).getZ()));
        BlockPos far = h.absolutePos(new BlockPos(40_000, 0, 40_000));
        CompletableFuture<JsonElement> unloaded = call(h, "map", params("{\"center\":[%d,%d],\"size\":32}", far.getX(), far.getZ()));
        CompletableFuture<JsonElement> look = call(h, "look", params("{\"from\":%s,\"to\":%s,\"direction\":\"north\"}", at(h, 30, 2, 35), at(h, 34, 4, 32)));
        // image: false gives the legend only (found by the trial agent: map {image:false} still returned a picture).
        CompletableFuture<JsonElement> plain = call(h, "map", params("{\"center\":[%d,%d],\"size\":16,\"image\":false}",
                h.absolutePos(BlockPos.ZERO).getX(), h.absolutePos(BlockPos.ZERO).getZ()));
        h.startSequence()
                .thenWaitUntil(() -> viewsEnded(h))
                .thenExecute(() -> {
                    JsonObject m = settled(map);
                    BufferedImage top = image(m);
                    int stone = Png.shade(MapColor.STONE.col, MapColor.Brightness.NORMAL.modifier / 255.0);
                    check(cell(top, m, 10, 10) == stone, String.format(Locale.ROOT, "floor: #%06X, expected #%06X", cell(top, m, 10, 10), stone));
                    check(cell(top, m, 32, 32) == MapColor.GOLD.col, String.format(Locale.ROOT, "column top: #%06X", cell(top, m, 32, 32)));
                    int shadow = Png.shade(MapColor.STONE.col, MapColor.Brightness.LOW.modifier / 255.0);
                    check(cell(top, m, 32, 33) == shadow, String.format(Locale.ROOT, "south of column: #%06X", cell(top, m, 32, 33)));

                    JsonObject u = settled(unloaded);
                    BufferedImage none = image(u);
                    for (int i = 0; i < 32; i += 5) {
                        int c = cell(none, u, i, i);
                        check(c == 0x303030 || c == 0x484848, String.format(Locale.ROOT, "unloaded cell %d: #%06X", i, c));
                    }

                    JsonObject l = settled(look);
                    BufferedImage side = image(l);
                    // Column x = 32 is the third cell from the left; near face z = 35, column at depth 3 of 4.
                    check(cell(side, l, 2, 0) == Png.shade(MapColor.GOLD.col, 1.0 - 0.6 * 3 / 3), String.format(Locale.ROOT, "column from the side: #%06X", cell(side, l, 2, 0)));
                    check(cell(side, l, 0, 0) == 0x87AEDB, String.format(Locale.ROOT, "empty ray: #%06X", cell(side, l, 0, 0)));
                    int glass = cell(side, l, 1, 1);
                    check(glass != 0x87AEDB && (glass >> 16 & 255) > 0x87, String.format(Locale.ROOT, "sky behind glass lacks tint: #%06X", glass));
                    JsonObject r = settled(call(h, "job", params("{\"id\":%d}", m.get("id").getAsLong())));
                    check(r.get("state").getAsString().equals("done") && !r.has("png_base64"), "snapshot image delivered twice: " + r.keySet());
                    JsonObject p = settled(plain);
                    check(!p.has("png_base64") && p.has("legend"), "image false: legend only: " + p.keySet());
                    JsonObject pj = settled(call(h, "job", params("{\"id\":%d}", p.get("id").getAsLong())));
                    check(!pj.has("png_base64"), "image false: no picture later either: " + pj.keySet());
                })
                .thenSucceed();
    }

    /** A bot program's results by the place of each step; a wait, an {@code if} and a loop have none ({@code {}}). */
    static JsonArray steps(JsonObject answer) {
        JsonArray out = new JsonArray();
        for (JsonElement e : answer.getAsJsonArray("results")) {
            int at = e.getAsJsonObject().get("step").getAsInt();
            while (out.size() < at) out.add(new JsonObject());
            out.add(e);
        }
        return out;
    }

    /** Like GameTestHelper.makeMockServerPlayerInLevel (marked for removal in vanilla): a joined player with an embedded channel. */
    static ServerPlayer player(GameTestHelper h, String name, UUID id) {
        return player(h, name, id, null);
    }

    /** As {@link #player(GameTestHelper, String, UUID)}; {@code heard} gets every chat line the server sends the player. */
    static ServerPlayer player(GameTestHelper h, String name, UUID id, java.util.function.Consumer<net.minecraft.network.chat.Component> heard) {
        GameProfile profile = new GameProfile(id, name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        // An anonymous subclass, as vanilla's GameTestPlayer: NeoForge 26.3's ConfigSync checks every tick that each
        // plain ServerPlayer went through the configuration phase, which a mock player kept across ticks never did.
        ServerPlayer player = new ServerPlayer(h.getLevel().getServer(), h.getLevel(), profile, cookie.clientInformation()) {
            @Override
            public void sendSystemMessage(net.minecraft.network.chat.Component message) {
                if (heard != null) heard.accept(message);
                super.sendSystemMessage(message);
            }
        };
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        // Client with all server mods: mods send their packets on login (Immersive Aircraft).
        ua.zentix.almighty.platform.Platform.get().configureMockConnection(connection);
        h.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
        // 26.x: as the client's ServerboundPlayerLoadedPacket.
        //? if >=26.1
        /*player.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());*/
        return player;
    }

    /** A chat line written as the game sends it (its own packet codec): throws what would disconnect the player. */
    static void encode(GameTestHelper h, net.minecraft.network.chat.Component line) {
        var buf = ua.zentix.almighty.platform.Platform.get().registryBuffer(io.netty.buffer.Unpooled.buffer(), h.getLevel().registryAccess());
        try {
            net.minecraft.network.protocol.game.ClientboundSystemChatPacket.STREAM_CODEC.encode(buf,
                    new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(line, false));
        } finally {
            buf.release();
        }
    }

    /**
     * Feed: join, player command (not a GM command as the player), private GM message ({@code /gm}), death with
     * cause, and player leave.
     */
    @GameTest(template = "floor", batch = "gm_feed", skyAccess = true)
    public static void feedSeesJoinDeathLeave(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        // The whole ring: last event number.
        long after = gm.streams().last();
        ServerPlayer player = player(h, "gm-feed-player", UUID.randomUUID());
        // Public: everyone is heard (who may reach the agent is GmInboxGameTests.onlyPlayersAtTheFloorReachTheAgent).
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\""));
        // A GM command as the player is not theirs and stays out of the feed; one typed by the player enters it.
        new ScriptApi(h.getLevel().getServer(), true, data -> {}, () -> null).commandAs(player, "list");
        h.getLevel().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), "list");
        // Private GM channel: its own event, not a command. Keep Unicode text to check delivery.
        h.getLevel().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), "gm привет, ведущий");
        Gt.hurt(player, player.damageSources().genericKill(), Float.MAX_VALUE);
        h.getLevel().getServer().getPlayerList().remove(player);
        gm.policies().set(before);
        JsonArray events = gm.streams().read(after, 100, 0).getAsJsonArray("events");
        StringBuilder types = new StringBuilder();
        boolean death = false, toGm = false;
        for (JsonElement e : events) {
            JsonObject o = e.getAsJsonObject();
            if (!o.has("player") || !o.get("player").getAsString().equals("gm-feed-player")) continue;
            // The /gm line's copy on its mind's inbox (mind/<m>) is the mind's, not the feed's.
            if (o.get("stream").getAsString().startsWith("mind/")) continue;
            types.append(o.get("type").getAsString()).append(' ');
            if (o.get("type").getAsString().equals("death")) death = o.get("message").getAsString().contains("gm-feed-player");
            if (o.get("type").getAsString().equals("gm")) toGm = o.get("text").getAsString().equals("привет, ведущий") && o.has("dimension");
        }
        check(types.toString().equals("join command gm death leave "), "events: " + types + "in " + events);
        check(toGm, "message to GM: " + events);
        check(death, "death has no cause: " + events);
        h.succeed();
    }

    /**
     * GM tickets: an area retains chunks with a ring (1 chunk gives 9 tickets); release removes them next tick,
     * shutdown ({@code releaseAll}) immediately; a build releases its chunks on completion; exceeding the limit is an error;
     * a large release is spread at most 64 chunks per tick.
     */
    @GameTest(template = "field", batch = "gm_tickets", timeoutTicks = 200, skyAccess = true)
    public static void ticketsHeldAndReleased(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        h.startSequence()
                .thenWaitUntil(() -> check(GmTickets.count(level) == 0, "GM tickets before test: " + GmTickets.count(level)))
                // The rest is its own sequence, which succeeds the test.
                .thenExecute(() -> ticketsHeldAndReleased(h, gm, level));
    }

    /**
     * Prepared areas nobody uses give their chunks to work that finds too few left, the longest unused first and no more than it takes;
     * one in use, one just made and what a build holds do not, and what could not make room enough stays (30.12: one helper's area of
     * 1,156 chunks left the others none).
     */
    @GameTest(template = "floor", batch = "gm_areas_give_way", timeoutTicks = 100)
    public static void whatNobodyUsesGivesWay(GameTestHelper h) throws Exception {
        ServerLevel level = h.getLevel();
        Areas areas = new Areas(40);
        java.util.List<Long> gone = new java.util.ArrayList<>();
        areas.gaveWay(l -> gone.add(l.id()));
        long idle = 300 * 20;
        int x = 1_600_000, z = 1_600_000;
        try {
            areas.tick(1000);
            // One chunk with its ring each: 9.
            Areas.Lease build = areas.acquire(level, "build", x, z, x, z, 0);
            Areas.Lease first = areas.acquire(level, "area", x + 160, z, x + 160, z, 0), second = areas.acquire(level, "area", x + 320, z, x + 320, z, 0),
                    third = areas.acquire(level, "area", x + 480, z, x + 480, z, 0);
            for (Areas.Lease l : java.util.List.of(first, second, third)) l.agent("gm");
            areas.tick(1000 + idle - 1);
            refuses(areas, level, x + 640, z, x + 640, z);
            // Looked at: in use again.
            areas.used(level, x + 170, z + 5, x + 165, z);
            areas.tick(1000 + idle);
            refuses(areas, level, x + 640, z, x + 640 + 16 * 8, z);
            check(gone.isEmpty() && areas.held() == 36, "nothing is let go of for work it would not make room for: " + gone);
            Areas.Lease wanted = areas.acquire(level, "undo", x + 640, z, x + 640, z, 0);
            check(gone.equals(java.util.List.of(second.id())) && second.released() && !first.released() && !third.released() && !build.released(),
                    "one is enough, and it is not the one just used or the build's: " + gone);
            check(!wanted.released() && areas.held() == 36, "held: " + areas.held());
        } finally {
            areas.releaseAll();
        }
        h.succeed();
    }

    private static void refuses(Areas areas, ServerLevel level, int x1, int z1, int x2, int z2) {
        try {
            areas.acquire(level, "too much", x1, z1, x2, z2, 0).release();
        } catch (RpcException e) {
            check(e.status() == 409 && e.getMessage().contains("the limit is 40"), e.getMessage());
            return;
        }
        throw new GameTestAssertException("held more than its limit");
    }

    private static void ticketsHeldAndReleased(GameTestHelper h, GmServer gm, ServerLevel level) {
        BlockPos c = h.absolutePos(new BlockPos(24, 0, 24));
        int x0 = c.getX() & ~15, z0 = c.getZ() & ~15;
        // ttl_seconds 0: held until released (tools.json area ttl_seconds), so the answer has no expiry.
        JsonObject area = result(call(h, "area.prepare", params("{\"from\":[%d,%d],\"to\":[%d,%d],\"ttl_seconds\":0}", x0, z0, x0 + 15, z0 + 15)));
        check(area.get("chunks").getAsInt() == 9 && GmTickets.count(level) == 9, "one-chunk area: " + area + ", tickets " + GmTickets.count(level));
        check(!area.has("expires_in_ticks"), "an area held until released expires: " + area);
        result(call(h, "area.release", params("{\"id\":%d}", area.get("id").getAsLong())));
        check(GmTickets.count(level) == 9, "tickets removed before queued release");
        CompletableFuture<JsonElement> tooBig = call(h, "area.prepare", params("{\"from\":[0,0],\"to\":[%d,0]}", 16 * (GmConfig.maxChunks() / 3 + 1)));
        check(tooBig.isCompletedExceptionally(), "area above limit " + GmConfig.maxChunks() + " acquired");
        loadNow(h, 20, 20, 21, 21);
        AtomicReference<CompletableFuture<JsonElement>> build = new AtomicReference<>();
        h.startSequence()
                .thenExecuteAfter(1, () -> {
                    check(GmTickets.count(level) == 0, "released area retains tickets: " + GmTickets.count(level));
                    Areas areas = gm.areas();
                    try {
                        areas.acquire(level, "проверка", x0, z0, x0 + 40, z0 + 40, 0);
                    } catch (RpcException e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                    check(GmTickets.count(level) == 25, "3×3-chunk area with ring: " + GmTickets.count(level));
                    areas.releaseAll();
                    check(GmTickets.count(level) == 0, "releaseAll left tickets: " + GmTickets.count(level));
                    build.set(call(h, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:stone\"}],\"wait\":50}", at(h, 20, 2, 20))));
                })
                .thenWaitUntil(() -> ready(build.get()))
                .thenExecuteAfter(1, () -> {
                    check(result(build.get()).get("state").getAsString().equals("done"), "build: " + result(build.get()));
                    check(GmTickets.count(level) == 0, "completed build retains tickets: " + GmTickets.count(level));
                    // Release at most RELEASE_PER_TICK (64) chunks per tick: 10×10 chunks with the ring are 144 tickets.
                    try {
                        gm.areas().acquire(level, "release pace", x0, z0, x0 + 159, z0 + 159, 0).release();
                    } catch (RpcException e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                    check(GmTickets.count(level) == 144, "10×10-chunk area with ring: " + GmTickets.count(level));
                })
                .thenExecuteAfter(1, () -> check(GmTickets.count(level) == 80 && gm.areas().ticketed() == 80, "first tick released 64: " + GmTickets.count(level) + ", areas " + gm.areas().ticketed()))
                .thenExecuteAfter(1, () -> check(GmTickets.count(level) == 16 && gm.areas().ticketed() == 16, "second tick released 64: " + GmTickets.count(level) + ", areas " + gm.areas().ticketed()))
                .thenExecuteAfter(1, () -> check(GmTickets.count(level) == 0, "third tick released the rest: " + GmTickets.count(level)))
                .thenSucceed();
    }
}
