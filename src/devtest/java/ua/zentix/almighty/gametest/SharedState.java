package ua.zentix.almighty.gametest;

import com.mojang.logging.LogUtils;
import net.minecraft.gametest.framework.GameTestBatch;
import net.minecraft.gametest.framework.GameTestBatchListener;
import net.minecraft.gametest.framework.GameTestRunner;
import net.minecraft.gametest.framework.GameTestTicker;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Reflect;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.world.Claims;

import java.util.ArrayList;
import java.util.List;

/**
 * The one owner of what every test of a GameTest server shares: the profile and policy, the difficulty, the jobs' clock,
 * the limits counted by the minute and the hour, pauses, and whatever is still at work or online. The runner starts a
 * batch only once every test of the one before has ended, on every version, and before each it is all put back here. So
 * a test that failed, timed out or left its work running changes nothing for those after it, whatever its own
 * clean-up missed; the log names what was left. Tests of one batch run together and share what they set.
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
            runner.addListener(owner);
        } catch (java.io.IOException | IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void testBatchStarting(GameTestBatch batch) {
        List<String> left = putBack();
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
        // Pauses first: a frozen job or a paused rule ends like any other.
        if (gm.pause().all() || !gm.pause().agents().isEmpty()) left.add("paused " + (gm.pause().all() ? "all" : gm.pause().agents()));
        gm.pause().resume(null);
        for (Job job : gm.jobs().active()) {
            left.add(job.kind() + " " + job.id());
            gm.jobs().cancel(job.id());
        }
        // The owner's own, from files (the default route), belong to no scope and stay.
        gm.rules().removeIn(scope -> scope != null, "its test ended").forEach(name -> left.add("rule " + name));
        gm.bots().removeIn(scope -> true, "its test ended").forEach(name -> left.add("bot " + name));
        for (var player : List.copyOf(server.getPlayerList().getPlayers())) {
            left.add("player " + ua.zentix.almighty.platform.Mc.name(player.getGameProfile()));
            server.getPlayerList().remove(player);
        }
        if (gm.policies().current() != policy) left.add("policy");
        gm.policies().set(policy);
        if (!gm.profiles().active().name().equals(GmGameTests.DEFAULT_PROFILE)) left.add("profile " + gm.profiles().active().name());
        GmGameTests.useProfile(gm, GmGameTests.DEFAULT_PROFILE);
        Claims.testSource(null);
        if (server.getWorldData().getDifficulty() != DIFFICULTY) left.add("difficulty " + server.getWorldData().getDifficulty());
        server.setDifficulty(DIFFICULTY, true);
        Ticks.testClock(false);
        // Nearly every test calls as agent gm: on a fast machine they make more than its 1200 calls in one minute.
        gm.callRate().forget("gm");
        gm.decisions().confirmations().forgetHourForTests();
        return left;
    }
}
