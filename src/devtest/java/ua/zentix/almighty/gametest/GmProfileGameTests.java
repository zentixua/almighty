package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import slowmod.SlowMod;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.diagnose.Profile;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * {@link Profile} names a planted slow mod (src/slowmod, a mod of its own) however it is slow. On the server's thread: a
 * client's differs only in the thread and in what a lap is.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public class GmProfileGameTests {
    /** Two freezes of {@link SlowMod.How#FREEZE} and more than a second of the rest. */
    private static final int TICKS = 100;

    private static void whileSlow(GameTestHelper h, SlowMod.How how, Consumer<Map<String, Object>> then) {
        Profile[] p = {null};
        h.startSequence().thenExecute(() -> {
            p[0] = Profile.start(Profile.SERVER);
            SlowMod.how = how;
        }).thenIdle(TICKS).thenExecute(() -> {
            SlowMod.how = SlowMod.How.OFF;
            then.accept(p[0].stop());
        }).thenSucceed();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object of) {
        return (List<Map<String, Object>>) of;
    }

    private static void first(Object rows, String method, Object all) {
        check(!rows(rows).isEmpty() && rows(rows).getFirst().get("mod").equals("slowmod")
                && rows(rows).getFirst().get("methods").toString().contains(method), "slowmod first, by " + method + ": " + all);
    }

    @GameTest(template = "floor", batch = "gm_profile_own", timeoutTicks = 1200)
    public static void aSlowModIsNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.OWN_CODE, r -> first(r.get("time"), "slowmod.SlowMod.work", r));
    }

    /** No sample is lost over a class the server cannot read whole. */
    @GameTest(template = "floor", batch = "gm_profile_client", timeoutTicks = 1200)
    public static void aSlowModWhoseClassNamesTheClientIsNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.NAMES_CLIENT, r -> first(r.get("time"), "slowmod.SlowMod.work", r));
    }

    /** The mixin's code runs as a method of the game's class, with no class of the mod on the stack. */
    @GameTest(template = "floor", batch = "gm_profile_mixin", timeoutTicks = 1200)
    public static void aSlowModInAMixinIsNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.IN_MIXIN, r -> first(r.get("time"), "net.minecraft.server.MinecraftServer.handler$", r));
    }

    @GameTest(template = "floor", batch = "gm_profile_garbage", timeoutTicks = 1200)
    public static void whoMakesTheGarbageIsNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.GARBAGE, r -> first(r.get("garbage"), "slowmod.SlowMod.turn", r));
    }

    /** A freeze now and then is small in the whole and first in the slow ticks. */
    @GameTest(template = "floor", batch = "gm_profile_freeze", timeoutTicks = 1200)
    public static void whoFreezesTheGameIsNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.FREEZE, r -> {
            Map<?, ?> slow = (Map<?, ?>) r.get("slow");
            check(((Number) slow.get("count")).intValue() >= 2, "both freezes are slow ticks: " + r);
            first(slow.get("time"), "slowmod.SlowMod.work", r);
        });
    }

    /** As the note {@code diagnose} says it: from an owner's script, on the script's own thread. */
    @GameTest(template = "floor", batch = "gm_profile_script", timeoutTicks = 1200)
    public static void aScriptAsksAboutTheServer(GameTestHelper h) {
        List<CompletableFuture<JsonElement>> answer = new ArrayList<>();
        h.startSequence().thenExecute(() -> {
            SlowMod.how = SlowMod.How.IN_MIXIN;
            answer.add(call(h, "script", params("{\"code\":\"ua.zentix.almighty.diagnose.Profile.record('Server thread', 1)\"}")));
        }).thenWaitUntil(() -> check(answer.getFirst().isDone(), "the script has not answered yet")).thenExecute(() -> {
            SlowMod.how = SlowMod.How.OFF;
            JsonObject r = now(answer.getFirst()).getAsJsonObject();
            JsonObject first = r.getAsJsonObject("value").getAsJsonArray("time").get(0).getAsJsonObject();
            check(first.get("mod").getAsString().equals("slowmod"), "slowmod first: " + r);
        }).thenSucceed();
    }

    @GameTest(template = "floor", batch = "gm_profile_off", timeoutTicks = 1200)
    public static void aModThatDoesNothingIsNotNamed(GameTestHelper h) {
        whileSlow(h, SlowMod.How.OFF, r -> {
            check(((Number) ((Map<?, ?>) r.get("laps")).get("count")).intValue() >= TICKS - 1, "every tick is a lap: " + r);
            check(rows(r.get("time")).stream().noneMatch(row -> row.get("mod").equals("slowmod")), "slowmod did nothing: " + r);
        });
    }
}
