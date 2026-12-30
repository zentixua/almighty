package ua.zentix.almighty.gametest;

import com.mojang.logging.LogUtils;
import net.minecraft.gametest.framework.GameTestBatch;
import net.minecraft.gametest.framework.GameTestBatchListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.gametest.framework.GameTestTicker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Mob;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Reflect;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.world.Claims;

import java.util.ArrayList;
import java.util.List;

/**
 * The one owner of what every test of a GameTest server shares: the profile and policy, the difficulty and the quiet
 * world ({@link Gt#quietWorld}), the jobs' clock, the limits counted by the minute and the hour, pauses, stand-ins for
 * parts of the mod, and whatever is still at work, listening, online or alive. The runner starts a batch only once
 * every test of the one before has ended, on every version, and before each it is all put back here. So a test that
 * failed, timed out or left its work running passes none of that on, whatever its own clean-up missed; the log names
 * the work, players, mobs and settings left. What else a test does to the world (blocks, time, objectives) is its own
 * to put back. Tests of one batch run together and share what they set.
 */
final class SharedState implements GameTestBatchListener {
    private static final Logger LOG = LogUtils.getLogger();
    /** The GameTest world's own. */
    static final Difficulty DIFFICULTY = Difficulty.NORMAL;
    private static SharedState owner;

    private final MinecraftServer server;
    private final GmServer gm;
    private final Policy policy;

    private SharedState(MinecraftServer server, GmServer gm) {
        this.server = server;
        this.gm = gm;
        this.policy = gm.policies().current();
    }

    /** From the first test on, whose server is as it started. The runner has no other way in: the server keeps it to itself. */
    static synchronized void own(MinecraftServer server, GmServer gm) {
        if (owner != null && owner.server == server) return;
        try {
            // Norms live in the config folder, which outlasts the test world: none left by a run that was cut off.
            for (boolean world : new boolean[] {false, true}) java.nio.file.Files.deleteIfExists(gm.norms().file(world));
            GameTestRunner runner = (GameTestRunner) Reflect.field(GameTestTicker.class, "runner").get(GameTestTicker.SINGLETON);
            GmGameTests.useProfile(gm, GmGameTests.DEFAULT_PROFILE);
            owner = new SharedState(server, gm);
            Gt.quietWorld(server);
            runner.addListener(owner);
            // The runner's bar of all tests, every 20 ticks: tens of thousands of lines while a test waits in real time.
            ((org.apache.logging.log4j.core.Logger) org.apache.logging.log4j.LogManager.getLogger(net.minecraft.gametest.framework.GameTestServer.class))
                    .addFilter(org.apache.logging.log4j.core.filter.RegexFilter.createFilter("\\[[ +_xX]*\\]", null, false,
                            org.apache.logging.log4j.core.Filter.Result.DENY, org.apache.logging.log4j.core.Filter.Result.NEUTRAL));
            GmConfig.HOLD_SECONDS.set(0);
        } catch (java.io.IOException | IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void testBatchStarting(GameTestBatch batch) {
        List<String> left;
        try {
            left = putBack();
        } catch (RuntimeException | AssertionError e) {
            // Thrown here it would end the whole run, not one test.
            LOG.error("Almighty: what the tests before left could not be put back", e);
            return;
        }
        if (!left.isEmpty()) LOG.info("Almighty: left by the tests before, put back: {}", left);
    }

    static void putBackNow() {
        owner.putBack();
    }

    @Override
    public void testBatchFinished(GameTestBatch batch) {}

    /** Everything as the first test found it; what was not. */
    List<String> putBack() {
        List<String> left = new ArrayList<>();
        // What cannot fail first: one thing that will not end keeps none of it from the next tests. A paused job or rule ends like any other.
        if (gm.pause().all() || !gm.pause().agents().isEmpty()) left.add("paused " + (gm.pause().all() ? "all" : gm.pause().agents()));
        gm.pause().resume(null);
        if (gm.policies().current() != policy) left.add("policy");
        gm.policies().set(policy);
        Ticks.testClock(false);
        // Nearly every test calls as agent gm: on a fast machine they make more than its 1200 calls in one minute.
        gm.callRate().forget("gm");
        gm.decisions().confirmations().forgetHourForTests();
        // An owner is told of every open request soon after they join, whichever test they join in.
        for (var asked : gm.decisions().confirmations().expire(Long.MAX_VALUE)) left.add("request " + asked.id);
        // Stand-ins, each back to the mod's own.
        Claims.testSource(null);
        gm.undo().queuingForTests(null);
        // Tests share one agent and nearby places: work of one holds no box against the next, unless its test turns holds on.
        if (GmConfig.HOLD_SECONDS.get() != 0) GmConfig.HOLD_SECONDS.set(0);
        gm.consistency().holds().clear();
        gm.globalChanges().lane().clear();
        gm.globalChanges().testUnsettled = false;
        gm.grants().clock(null);
        gm.bots().testCost(null);
        ua.zentix.almighty.bot.BotLogin.testLoginWait(0);
        if (server.getWorldData().getDifficulty() != DIFFICULTY) left.add("difficulty " + server.getWorldData().getDifficulty());
        server.setDifficulty(DIFFICULTY, true);
        Gt.quietWorld(server);
        if (!gm.profiles().active().name().equals(GmGameTests.DEFAULT_PROFILE)) left.add("profile " + gm.profiles().active().name());
        GmGameTests.useProfile(gm, GmGameTests.DEFAULT_PROFILE);
        for (Job job : gm.jobs().active()) {
            left.add(job.kind() + " " + job.id());
            gm.jobs().cancel(job.id());
        }
        // The owner's own, from files (the default route), belong to no scope and stay.
        gm.rules().removeIn(scope -> scope != null, "its test ended").forEach(name -> left.add("rule " + name));
        gm.clients().removeIn(scope -> true).forEach(name -> left.add("client program " + name));
        gm.bots().removeIn(scope -> true, "its test ended").forEach(name -> left.add("bot " + name));
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            left.add("player " + ua.zentix.almighty.platform.Mc.name(player.getGameProfile()));
            server.getPlayerList().remove(player);
        }
        for (var mind : gm.minds().list(name -> true)) {
            String name = mind.getAsJsonObject().get("name").getAsString();
            // The list names closed ones too.
            if (gm.minds().close(name, "its test ended")) left.add("mind " + name);
        }
        List<Mob> mobs = new ArrayList<>();
        for (var level : server.getAllLevels()) for (var entity : level.getAllEntities()) if (entity instanceof Mob mob) mobs.add(mob);
        if (!mobs.isEmpty()) left.add(mobs.size() + " mobs");
        mobs.forEach(Mob::discard);
        return left;
    }
}
