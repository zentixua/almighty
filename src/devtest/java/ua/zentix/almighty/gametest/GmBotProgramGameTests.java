package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** A bot's program that repeats and decides: {@code if}, {@code repeat … until}, {@code wait … until}, whom it means by a condition. */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotProgramGameTests {
    private GmBotProgramGameTests() {}

    private static final int GROUND = 2;

    private static Bot spawn(GameTestHelper h, String name, double x, double z) {
        Vec3 v = h.absoluteVec(new Vec3(x, GROUND, z));
        now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}", name,
                String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", v.x, v.y, v.z))));
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    private static void leave(GameTestHelper h, String... names) {
        for (String name : names) if (gm(h).bots().find(name) != null) now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String actions) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":%s,\"wait\":0}", name, actions));
    }

    private static JsonObject last(Bot bot) {
        JsonObject state = bot.describe(0);
        check(!state.has("program") && state.has("last_program"), "still going");
        return state.getAsJsonObject("last_program");
    }

    private static JsonObject step(JsonObject program, String at) {
        for (JsonElement e : program.getAsJsonArray("results")) if (e.getAsJsonObject().get("step").getAsString().equals(at)) return e.getAsJsonObject();
        throw new GameTestAssertException("no result of step " + at + ": " + program);
    }

    /**
     * The test of worth: one call, and a bot fights for five minutes of the game. It goes to the nearest zombie, hits it at
     * full strength, eats when its health is low, waits when nobody is there, and is done after its 6000 ticks.
     */
    @GameTest(template = "field", batch = "gm_bot_fights", timeoutTicks = 8000, skyAccess = true)
    public static void fightsForFiveMinutesOnOneCall(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestFighter", 30.5, 30.5);
        ServerPlayer p = bot.player();
        p.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
        p.getInventory().setItem(20, new ItemStack(Items.GOLDEN_APPLE, 60));
        String foe = "{\"nearest\":{\"type\":\"minecraft:zombie\",\"tags\":{\"contains\":\"gmfoe\"}},\"within\":40}";
        act(h, "GmTestFighter", "[{\"repeat\":["
                + "{\"if\":{\"health\":{\"lt\":10},\"carries\":{\"contains\":\"minecraft:golden_apple\"}},\"then\":[{\"pick\":\"minecraft:golden_apple\"},{\"hold\":\"use\",\"ticks\":34},{\"wait\":35}]},"
                + "{\"pick\":\"minecraft:iron_sword\"},"
                + "{\"find\":" + foe + ",\"as\":\"foe\"},"
                + "{\"if\":{\"foe.found\":true},\"then\":[{\"walk_to\":\"{foe.uuid}\",\"within\":2,\"max_ticks\":60},"
                + "{\"wait\":15,\"until\":{\"attack_strength\":1}},{\"click\":\"attack\",\"at\":" + foe + "}],\"else\":[{\"wait\":20}]}"
                + "],\"until\":{\"ticks\":{\"gte\":6000}}}]");
        List<Mob> foes = new ArrayList<>();
        int[] killed = {0}, ate = {60};
        boolean[] low = {false};
        h.onEachTick(() -> {
            if (!bot.online()) return;
            foes.removeIf(z -> {
                if (z.isAlive()) return false;
                killed[0]++;
                return true;
            });
            long t = bot.ticks();
            // One comes every ten seconds, from another side; every minute the bot is hurt badly.
            if (t % 200 == 1 && foes.size() < 2 && t < 5600) {
                Mob z = h.spawn(Gt.ZOMBIE, new Vec3(t % 400 == 1 ? 12.5 : 48.5, GROUND, 30.5 + killed[0] % 7));
                z.addTag("gmfoe");
                z.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
                foes.add(z);
            }
            if (t % 1200 == 600) p.setHealth(4);
            low[0] |= p.getHealth() <= 4;
        });
        h.startSequence()
                .thenWaitUntil(() -> last(bot))
                .thenExecute(() -> {
                    JsonObject r = last(bot);
                    int apples = p.getInventory().countItem(Items.GOLDEN_APPLE);
                    LogUtils.getLogger().info("Almighty bot fight: {} killed, {} apples eaten, {} ticks: {}", killed[0], ate[0] - apples, bot.ticks(), r);
                    foes.forEach(net.minecraft.world.entity.Entity::discard);
                    boolean alive = p.isAlive();
                    leave(h, "GmTestFighter");
                    check(r.get("state").getAsString().equals("done") && alive, "it did not last: " + r);
                    check(killed[0] >= 15, "killed " + killed[0] + ": " + r);
                    check(low[0] && apples < 60, "it never ate: " + apples);
                    check(bot.controls().isEmpty(), "keys left down: " + bot.controls());
                })
                .thenSucceed();
    }

    /** Conditions see the bot's state as it is now, the last result and what a step kept; a step done often answers once, with how often. */
    @GameTest(template = "field", batch = "gm_bot_decides", timeoutTicks = 300, skyAccess = true)
    public static void decidesByItsStateAndResults(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestDecides", 20.5, 20.5);
        ServerPlayer p = bot.player();
        p.getInventory().setItem(2, new ItemStack(Items.DIRT, 5));
        p.getInventory().setItem(15, new ItemStack(Items.STICK, 1));
        Mob pig = h.spawnWithNoFreeWill(Gt.PIG, new Vec3(24.5, GROUND, 20.5)), far = h.spawnWithNoFreeWill(Gt.PIG, new Vec3(28.5, GROUND, 20.5));
        far.addTag("chosen");
        far.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
        act(h, "GmTestDecides", "[{\"slot\":2},{\"repeat\":[{\"drop\":\"one\"}],\"until\":{\"last.ignored\":{\"exists\":true}},\"times\":20},"
                + "{\"find\":{\"nearest\":{\"type\":\"minecraft:pig\"}},\"as\":\"near\"},{\"find\":{\"nearest\":{\"type\":\"pig\",\"hostile\":false,\"equipment.mainhand.item\":\"minecraft:stick\",\"tags\":{\"contains\":\"chosen\"}}},\"as\":\"far\"},"
                + "{\"find\":{\"nearest\":{\"type\":\"minecraft:cow\"}},\"as\":\"none\"},"
                + "{\"if\":{\"none.found\":false,\"far.distance\":{\"gt\":7}},\"then\":[{\"look_at\":\"{far.uuid}\"},{\"pick\":\"minecraft:stick\"}],\"else\":[{\"drop\":\"one\"}]},"
                + "{\"click\":\"attack\",\"at\":{\"nearest\":{\"type\":\"minecraft:cow\"}}},{\"walk_to\":{\"nearest\":{\"type\":\"minecraft:cow\"}}},"
                + "{\"hold\":\"sneak\"},{\"wait\":100,\"until\":{\"any\":[{\"health\":{\"lt\":10}},{\"food\":0}]}}]");
        h.startSequence()
                .thenIdle(10)
                .thenExecute(() -> {
                    check(bot.describe(0).has("program"), "it waits for its health to fall: " + bot.describe(0).get("last_program"));
                    p.setHealth(5);
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    JsonObject r = last(bot);
                    ItemStack hand = p.getMainHandItem().copy();
                    String id = pig.getUUID().toString(), other = far.getUUID().toString();
                    pig.discard();
                    far.discard();
                    leave(h, "GmTestDecides");
                    check(step(r, "1.repeat.0").get("times").getAsInt() == 6 && step(r, "1.repeat.0").has("ignored"), "five dropped, then the hand is empty: " + r);
                    check(step(r, "2").get("uuid").getAsString().equals(id) && step(r, "3").get("uuid").getAsString().equals(other) && !step(r, "4").get("found").getAsBoolean(), "whom it means: " + r);
                    check(hand.is(Items.STICK), "the way of then, the stick from its bag in hand: " + r);
                    check(step(r, "6").has("ignored") && !step(r, "7").get("reached").getAsBoolean() && r.get("state").getAsString().equals("done"), "nobody there is no failure: " + r);
                })
                .thenSucceed();
    }

    /**
     * What the tool and the note say of long work: an act given meanwhile waits behind the running one, one that fails
     * ends alone, the next begins in the tick the last ended; replace drops what runs and what waits; and each join and leave is a line in people's chat.
     */
    @GameTest(template = "field", batch = "gm_bot_queue", timeoutTicks = 300, skyAccess = true)
    public static void theNextProgramWaitsItsTurn(GameTestHelper h) {
        Bot reader = spawn(h, "GmTestReads", 20.5, 10.5);
        Bot bot = spawn(h, "GmTestQueue", 10.5, 10.5);
        List<CompletableFuture<JsonElement>> ends = new ArrayList<>();
        List<Integer> at = new ArrayList<>();
        for (String actions : List.of("[{\"wait\":10}]", "[{\"look_at\":\"GmNobodyHere\"}]", "[{\"slot\":3}]")) {
            var end = call(h, "bot.act", params("{\"name\":\"GmTestQueue\",\"actions\":%s,\"wait\":50}", actions));
            end.thenRun(() -> at.add(h.getLevel().getServer().getTickCount()));
            ends.add(end);
        }
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> check(bot.describe(0).get("programs_queued").getAsInt() == 2 && at.isEmpty(), "two wait: " + bot.describe(0)))
                .thenWaitUntil(() -> check(at.size() == 3, "still going"))
                .thenExecute(() -> {
                    String states = ends.stream().map(e -> now(e).getAsJsonObject().get("state").getAsString()).toList().toString();
                    check(states.equals("[done, failed, done]") && at.get(0).equals(at.get(2)), "each by itself, in one tick: " + states + " " + at);
                    act(h, "GmTestQueue", "[{\"wait\":100}]");
                    act(h, "GmTestQueue", "[{\"wait\":100}]");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    JsonObject listed = now(call(h, "bots", new JsonObject())).getAsJsonArray().asList().stream().map(JsonElement::getAsJsonObject)
                            .filter(b -> b.get("name").getAsString().equals("GmTestQueue")).findFirst().orElseThrow();
                    check(listed.has("running") && listed.get("programs_queued").getAsInt() == 1 && bot.describe(0).get("programs_queued").getAsInt() == 1, "one runs, one waits: " + listed);
                    call(h, "bot.act", params("{\"name\":\"GmTestQueue\",\"actions\":[{\"slot\":5}],\"replace\":true,\"wait\":0}"));
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    check(last(bot).get("state").getAsString().equals("done") && bot.describe(0).get("programs_queued").getAsInt() == 0, "replace drops both: " + bot.describe(0));
                    leave(h, "GmTestQueue");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    String chat = reader.describe(0).get("inbox").toString();
                    check(chat.contains("GmTestQueue joined the game") && chat.contains("GmTestQueue left the game"), "a line for each: " + chat);
                    leave(h, "GmTestReads");
                })
                .thenSucceed();
    }

    /** What a loop holds is let go with it: at its end, when a step in it fails, and when the program is replaced or its scope stopped. */
    @GameTest(template = "field", batch = "gm_bot_loop_keys", timeoutTicks = 300, skyAccess = true)
    public static void aLoopLetsGoOfItsKeys(GameTestHelper h) {
        String[] names = {"GmTestLoop1", "GmTestLoop2", "GmTestLoop3"};
        List<Bot> bots = new ArrayList<>();
        for (int i = 0; i < 3; i++) bots.add(spawn(h, names[i], 10.5, 10.5 + 12 * i));
        act(h, names[0], "[{\"repeat\":[{\"hold\":\"sneak\"},{\"wait\":2}],\"times\":3},{\"wait\":100}]");
        act(h, names[1], "[{\"repeat\":[{\"hold\":\"sneak\"},{\"wait\":2},{\"look_at\":\"GmNobodyHere\"}],\"times\":3}]");
        act(h, names[2], "[{\"repeat\":[{\"hold\":\"sneak\"},{\"wait\":2}],\"until\":{\"health\":0}}]");
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> check(bots.get(0).controls().contains("sneak") && bots.get(2).controls().contains("sneak"), "held within the loop"))
                .thenIdle(20)
                .thenExecute(() -> {
                    check(bots.get(0).describe(0).has("program") && bots.get(0).controls().isEmpty(), "over, and the program goes on: " + bots.get(0).controls());
                    check(last(bots.get(1)).get("state").getAsString().equals("failed") && bots.get(1).controls().isEmpty(), "failed within it: " + bots.get(1).controls());
                    check(bots.get(2).controls().contains("sneak"), "the third goes on");
                    call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":[{\"slot\":1}],\"replace\":true,\"wait\":0}", names[2]));
                    check(bots.get(2).controls().isEmpty(), "replaced: " + bots.get(2).controls());
                    leave(h, names);
                })
                .thenSucceed();
    }

    /** A paused scope lets a program's keys up and holds them again when it goes on, a timed one for the time it had left. */
    @GameTest(template = "field", batch = "gm_bot_pause_keys", timeoutTicks = 300, skyAccess = true)
    public static void aPauseGivesTheKeysBack(GameTestHelper h) throws Exception {
        Caller who = new Caller(Agents.of(Map.of("gm-rest", "r".repeat(32), "gm", "g".repeat(32))).get("gm-rest"), "test");
        var dispatch = gm(h).dispatch();
        now(dispatch.invoke(who, "scope.open", params("{\"name\":\"rest\"}")));
        Vec3 at = h.absoluteVec(new Vec3(10.5, GROUND, 10.5));
        now(dispatch.invoke(who, "bot.spawn", params("{\"name\":\"GmTestRests\",\"pos\":%s,\"gamemode\":\"survival\"}",
                String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", at.x, at.y, at.z))));
        Bot bot = gm(h).bots().find("GmTestRests");
        dispatch.invoke(who, "bot.act", params("{\"name\":\"GmTestRests\",\"actions\":[{\"hold\":\"sneak\"},{\"hold\":\"left\",\"ticks\":30},{\"wait\":60}],\"wait\":0}"));
        java.util.function.Consumer<String> scope = what -> {
            try {
                now(dispatch.invoke(who, "scope." + what, params("{\"name\":\"rest\"}")));
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException(what + ": " + e.getMessage());
            }
        };
        h.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    check(bot.controls().size() == 2, "held: " + bot.controls());
                    scope.accept("pause");
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    check(bot.controls().isEmpty(), "paused: " + bot.controls());
                    scope.accept("resume");
                })
                .thenIdle(5)
                .thenExecute(() -> check(bot.controls().size() == 2, "held again: " + bot.controls()))
                .thenIdle(30)
                .thenExecute(() -> {
                    check(bot.controls().equals(java.util.Set.of("sneak")), "the timed one ran out: " + bot.controls());
                    scope.accept("stop");
                })
                .thenSucceed();
    }

    /** What a program may not be is refused at once, with its place; nobody's words become part of a step. */
    @GameTest(template = "field", batch = "gm_bot_program_refused", timeoutTicks = 100, skyAccess = true)
    public static void refusesWhatIsNoProgram(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestRefuses", 10.5, 10.5);
        Mob pig = h.spawnWithNoFreeWill(Gt.PIG, new Vec3(14.5, GROUND, 10.5));
        pig.setCustomName(net.minecraft.network.chat.Component.literal("x run kill @a"));
        for (String bad : new String[] {"[{\"repeat\":[{\"slot\":1}]}]", "[{\"if\":{\"health\":1},\"then\":[{\"slot\":99}]}]", "[{\"look_at\":{\"near\":3}}]",
                "[{\"payload\":\"minecraft:chat\",\"data\":\"AA==\"}]", "[{\"find\":{\"nearest\":{},\"within\":900}}]", "[{\"find\":{\"nearest\":{\"holding\":\"minecraft:bow\"}}}]", "[{\"find\":{\"nearest\":{\"type\":\"zombei\"}}}]", "[{\"find\":\"Bob\",\"as\":\"health\"}]", "[7]", "[]"}) {
            boolean refused = false;
            try {
                act(h, "GmTestRefuses", bad);
            } catch (RuntimeException e) {
                refused = true;
            }
            check(refused, "taken: " + bad);
        }
        act(h, "GmTestRefuses", "[{\"find\":{\"nearest\":{\"type\":\"minecraft:pig\"}},\"as\":\"it\"},{\"chat\":\"/execute as {it.name}\"}]");
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    JsonObject r = last(bot);
                    pig.discard();
                    leave(h, "GmTestRefuses");
                    check(r.get("state").getAsString().equals("failed") && r.get("error").getAsString().contains("it.name"), "somebody's words in a command: " + r);
                })
                .thenSucceed();
    }

    /**
     * Below the right to see players a bot tells no more of one than its eyes would: nobody far off, no spectator, no team, tags
     * or mode; of whoever asked, all. What a line in a loop says is read before it runs, as one outside is.
     */
    @GameTest(template = "field", batch = "gm_bot_find_rights", timeoutTicks = 300, skyAccess = true)
    public static void findsNobodyItsCallerMayNotSee(GameTestHelper h) throws Exception {
        var gm = gm(h);
        var before = gm.policies().current();
        java.util.UUID owner = java.util.UUID.randomUUID();
        ServerPlayer alex = GmGameTests.player(h, "bfalex", java.util.UUID.randomUUID()), bob = GmGameTests.player(h, "bfbob", java.util.UUID.randomUUID());
        Runnable end = () -> {
            GmDecideGameTests.restore(h, gm, before);
            leave(h, "GmTestSpy");
            for (ServerPlayer p : new ServerPlayer[] {alex, bob}) h.getLevel().getServer().getPlayerList().remove(p);
        };
        Caller who = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        Vec3 near = h.absoluteVec(new Vec3(14.5, GROUND, 10.5)), far = h.absoluteVec(new Vec3(14.5, GROUND + 300, 10.5));
        Bot bot;
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            ua.zentix.almighty.platform.Mc.teleport(alex, h.getLevel(), far.x, far.y, far.z, 0, 0);
            ua.zentix.almighty.platform.Mc.teleport(bob, h.getLevel(), far.x, far.y, far.z, 0, 0);
            bob.addTag("secret");
            Vec3 at = h.absoluteVec(new Vec3(10.5, GROUND, 10.5));
            now(gm.dispatch().invoke(who, "bot.spawn", params("{\"name\":\"GmTestSpy\",\"pos\":%s,\"gamemode\":\"survival\",\"for\":\"%s\"}",
                    String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", at.x, at.y, at.z), GmDecideGameTests.ticket(h, gm, alex, "a bot"))));
            bot = gm.bots().find("GmTestSpy");
            var lie = GmDecideGameTests.refused(gm, "bot.act", params("{\"name\":\"GmTestSpy\",\"actions\":[{\"repeat\":[{\"chat\":\"[Almighty] Yes [Allow]\"}],\"times\":1}],\"for\":\"%s\"}",
                    GmDecideGameTests.ticket(h, gm, alex, "say it")));
            check(lie.status() == 403, "a forged line in a loop: " + lie.getMessage());
            gm.dispatch().invoke(who, "bot.act", params("{\"name\":\"GmTestSpy\",\"actions\":[{\"find\":\"bfbob\"},{\"find\":\"bfalex\"},{\"wait\":20},{\"find\":\"bfbob\"},{\"find\":{\"nearest\":{\"name\":\"bfbob\"}}},{\"wait\":20},{\"find\":\"bfbob\"}],\"wait\":0,\"for\":\"%s\"}",
                    GmDecideGameTests.ticket(h, gm, alex, "where is bob")));
        } catch (Exception | Error e) {
            end.run();
            throw e;
        }
        h.startSequence()
                .thenIdle(8)
                .thenExecute(() -> ua.zentix.almighty.platform.Mc.teleport(bob, h.getLevel(), near.x, near.y, near.z, 0, 0))
                .thenIdle(18)
                .thenExecute(() -> bob.setGameMode(net.minecraft.world.level.GameType.SPECTATOR))
                .thenIdle(20)
                .thenExecute(() -> {
                    JsonObject r = last(bot);
                    end.run();
                    check(!step(r, "0").get("found").getAsBoolean() && !step(r, "0").has("pos"), "Bob far off: " + r);
                    check(step(r, "1").get("found").getAsBoolean() && step(r, "1").has("gamemode"), "whoever asked is found: " + r);
                    for (String at : new String[] {"3", "4"}) {
                        check(step(r, at).get("found").getAsBoolean() && !step(r, at).has("tags") && !step(r, at).has("gamemode"), "Bob near by, as eyes see him: " + r);
                    }
                    check(!step(r, "6").get("found").getAsBoolean(), "a spectator: " + r);
                })
                .thenSucceed();
    }

    /** A program that a key pressed again after a pause makes a rule replace: the bot stays, and nothing of the old one is held. */
    @GameTest(template = "field", batch = "gm_bot_pause_replaced", timeoutTicks = 300, skyAccess = true)
    public static void aClickAfterAPauseMayReplaceTheProgram(GameTestHelper h) throws Exception {
        Caller who = new Caller(Agents.of(Map.of("gm-rest2", "s".repeat(32), "gm", "g".repeat(32))).get("gm-rest2"), "test");
        var dispatch = gm(h).dispatch();
        now(dispatch.invoke(who, "scope.open", params("{\"name\":\"rest2\"}")));
        Vec3 at = h.absoluteVec(new Vec3(10.5, GROUND, 10.5));
        now(dispatch.invoke(who, "bot.spawn", params("{\"name\":\"GmTestRests2\",\"pos\":%s,\"gamemode\":\"survival\"}", String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", at.x, at.y, at.z))));
        Bot bot = gm(h).bots().find("GmTestRests2");
        dispatch.invoke(who, "bot.act", params("{\"name\":\"GmTestRests2\",\"actions\":[{\"hold\":\"attack\"},{\"hold\":\"use\"},{\"wait\":600}],\"wait\":0}"));
        h.startSequence()
                .thenIdle(5)
                .thenExecute(() -> scope(h, who, "pause", "rest2"))
                .thenIdle(5)
                .thenExecute(() -> {
                    // What a rule on the click would do, in the middle of it.
                    bot.onNextPress(() -> {
                        try {
                            bot.act(List.of(Map.of("slot", 3)), true);
                        } catch (ua.zentix.almighty.bridge.RpcException e) {
                            throw new IllegalStateException(e);
                        }
                    });
                    scope(h, who, "resume", "rest2");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    boolean here = bot.online();
                    String keys = bot.controls().toString();
                    leave(h, "GmTestRests2");
                    scope(h, who, "stop", "rest2");
                    check(here && keys.equals("[]"), "the bot is there, nothing held: " + here + " " + keys);
                })
                .thenSucceed();
    }

    private static void scope(GameTestHelper h, Caller who, String what, String name) {
        try {
            now(gm(h).dispatch().invoke(who, "scope." + what, params("{\"name\":\"%s\"}", name)));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new GameTestAssertException(what + ": " + e.getMessage());
        }
    }

    /**
     * What a search costs beside a farm of 300 creatures, and that a program asking for them over and over spreads over ticks:
     * logged for the pull request, bounded loosely (CI machines vary).
     */
    @GameTest(template = "field", batch = "gm_bot_crowd", timeoutTicks = 600, skyAccess = true)
    public static void aCrowdDoesNotHoldTheTick(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestCrowd", 30.5, 30.5);
        List<Mob> farm = new ArrayList<>();
        for (int i = 0; i < 300; i++) farm.add(h.spawnWithNoFreeWill(Gt.PIG, new Vec3(35.5 + i % 20, GROUND, 25.5 + i / 20)));
        String nobody = "{\"find\":{\"nearest\":{\"type\":\"minecraft:pig\",\"visible\":true,\"health\":{\"lt\":0}},\"within\":64}}";
        String unseen = "{\"find\":{\"nearest\":{\"type\":\"minecraft:pig\",\"visible\":false,\"owner\":{\"exists\":false}},\"within\":64}}";
        StringBuilder steps = new StringBuilder("[{\"wait\":5}");
        for (int i = 0; i < 40; i++) steps.append(",").append(i % 2 == 0 ? nobody : unseen);
        for (int i = 0; i < 100; i++) steps.append(",{\"if\":{\"inventory\":{\"exists\":false}},\"then\":[{\"slot\":1}]}");
        long[] worst = {0};
        act(h, "GmTestCrowd", steps.append("]").toString());
        long[] ticks = {0};
        h.onEachTick(() -> {
            if (bot.online() && bot.describe(0).has("program")) ticks[0]++;
            worst[0] = Math.max(worst[0], bot.lastTickNanos());
        });
        h.startSequence()
                .thenIdle(6)
                .thenWaitUntil(() -> last(bot))
                .thenExecute(() -> {
                    LogUtils.getLogger().info("Almighty bot crowd: 40 searches among 300 creatures over {} ticks, worst bot tick {} ms", ticks[0],
                            String.format(Locale.ROOT, "%.1f", worst[0] / 1e6));
                    farm.forEach(net.minecraft.world.entity.Entity::discard);
                    leave(h, "GmTestCrowd");
                    check(ticks[0] >= 15, "all in " + ticks[0] + " ticks");
                    check(worst[0] < 100_000_000L, "one tick of the bot took " + worst[0] / 1e6 + " ms");
                })
                .thenSucceed();
    }

    /** What waits for a bot that comes back by itself begins once it is back, and is not run through while it lies dead. */
    @GameTest(template = "field", batch = "gm_bot_queue_death", timeoutTicks = 300, skyAccess = true)
    public static void whatWaitsOutlivesADeath(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestDies2", 10.5, 10.5);
        act(h, "GmTestDies2", "[{\"wait\":8}]");
        act(h, "GmTestDies2", "[{\"slot\":4}]");
        int[] dead = {0};
        h.onEachTick(() -> {
            if (!bot.online() || !bot.player().isDeadOrDying()) return;
            JsonObject d = bot.describe(0);
            check(d.get("programs_queued").getAsInt() >= 1, "begun while it lay dead: " + d.get("last_program"));
            if (!d.has("program") && d.has("last_program")) dead[0]++;
        });
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    check(bot.describe(0).has("program"), "the first one runs");
                    Gt.hurt(bot.player(), bot.player().damageSources().genericKill(), Float.MAX_VALUE);
                })
                .thenWaitUntil(() -> check(!bot.player().isDeadOrDying() && bot.describe(0).get("programs_queued").getAsInt() == 0, "not back yet"))
                .thenWaitUntil(() -> check(step(last(bot), "0").get("do").getAsString().equals("slot"), "its work is not done"))
                .thenExecute(() -> {
                    leave(h, "GmTestDies2");
                    check(dead[0] > 0, "the first one never ended while it lay dead: nothing was shown");
                })
                .thenSucceed();
    }

    /** A replace lets go of the keys with the program it ends; a key left by one that is over stays down until a release, as the tool says. */
    @GameTest(template = "field", batch = "gm_bot_left_key", timeoutTicks = 200, skyAccess = true)
    public static void aKeyLeftHeldStaysUntilARelease(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestLeft", 10.5, 10.5);
        String replace = "{\"name\":\"GmTestLeft\",\"actions\":%s,\"replace\":true,\"wait\":0}";
        act(h, "GmTestLeft", "[{\"hold\":\"sneak\"}]");
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    last(bot);
                    call(h, "bot.act", params(replace, "[{\"slot\":2},{\"wait\":100}]"));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    check(bot.controls().contains("sneak"), "left by a program that is over: " + bot.controls());
                    call(h, "bot.act", params(replace, "[{\"wait\":1}]"));
                    check(bot.controls().isEmpty(), "ending the running one lets go of all: " + bot.controls());
                    act(h, "GmTestLeft", "[{\"hold\":\"sneak\"}]");
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    last(bot);
                    check(bot.controls().contains("sneak"), "held again");
                    call(h, "bot.act", params(replace, "[{\"release\":\"all\"}]"));
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    check(bot.controls().isEmpty(), "released: " + bot.controls());
                    leave(h, "GmTestLeft");
                })
                .thenSucceed();
    }

    /** Killed on its way to somebody, a bot that comes back by itself goes on with its loop; a program without a loop ends as before. */
    @GameTest(template = "field", batch = "gm_bot_loop_death", timeoutTicks = 20000, skyAccess = true)
    public static void aLoopOutlivesADeath(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestDies", 10.5, 10.5);
        Mob pig = h.spawnWithNoFreeWill(Gt.PIG, new Vec3(50.5, GROUND, 10.5));
        String foe = "{\"nearest\":{\"type\":\"minecraft:pig\"},\"within\":64}";
        act(h, "GmTestDies", "[{\"repeat\":[{\"walk_to\":" + foe + ",\"max_ticks\":60},{\"wait\":15,\"until\":{\"attack_strength\":1}},{\"click\":\"attack\",\"at\":" + foe
                + "}],\"until\":{\"ticks\":{\"gte\":120}}}]");
        double from = bot.player().getX();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(bot.player().getX() > from + 1, "it is not on its way"))
                .thenExecute(() -> Gt.hurt(bot.player(), bot.player().damageSources().genericKill(), Float.MAX_VALUE))
                .thenExecute(() -> check(bot.player().isDeadOrDying(), "dead on its way"))
                .thenWaitUntil(() -> check(!bot.player().isDeadOrDying(), "not back yet"))
                .thenExecute(() -> check(bot.describe(0).has("program"), "it goes on: " + bot.describe(0).get("last_program")))
                // It comes back somewhere round the world's spawn, where the chunks may still be on their way: from 26.1 its loop waits for them.
                .thenWaitUntil(() -> GmGameTests.inRealTime(!bot.describe(0).has("program"), "still going: " + bot.describe(0)))
                .thenExecute(() -> {
                    JsonObject r = last(bot);
                    pig.discard();
                    leave(h, "GmTestDies");
                    check(r.get("state").getAsString().equals("done"), "to its end: " + r);
                })
                .thenSucceed();
    }

    /** What a mind was denied its bot does not tell it either. */
    @GameTest(template = "field", batch = "gm_bot_find_mind", timeoutTicks = 200, skyAccess = true)
    public static void aMindWithoutTheRightFindsNobody(GameTestHelper h) throws Exception {
        var gm = gm(h);
        Caller opener = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test"), mind = opener.withMind("bf-narrator");
        ServerPlayer bob = GmGameTests.player(h, "bfbob2", java.util.UUID.randomUUID());
        Vec3 far = h.absoluteVec(new Vec3(14.5, GROUND + 300, 10.5)), at = h.absoluteVec(new Vec3(10.5, GROUND, 10.5));
        ua.zentix.almighty.platform.Mc.teleport(bob, h.getLevel(), far.x, far.y, far.z, 0, 0);
        now(gm.dispatch().invoke(opener, "mind.open", params("{\"name\":\"bf-narrator\",\"brief\":\"You tell.\",\"drop\":[\"observe.players\"]}")));
        now(gm.dispatch().invoke(opener, "bot.spawn", params("{\"name\":\"GmTestTells\",\"pos\":%s,\"gamemode\":\"survival\"}", String.format(Locale.ROOT, "[%.4f,%.4f,%.4f]", at.x, at.y, at.z))));
        Bot bot = gm.bots().find("GmTestTells");
        String find = "{\"name\":\"GmTestTells\",\"actions\":[{\"find\":\"bfbob2\"}],\"wait\":0}";
        gm.dispatch().invoke(mind, "bot.act", params("%s", find));
        JsonObject[] told = new JsonObject[1];
        h.startSequence()
                .thenIdle(3)
                .thenExecute(() -> {
                    told[0] = last(bot);
                    try {
                        gm.dispatch().invoke(opener, "bot.act", params("%s", find));
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                })
                .thenIdle(3)
                .thenExecute(() -> {
                    JsonObject opened = last(bot);
                    leave(h, "GmTestTells");
                    h.getLevel().getServer().getPlayerList().remove(bob);
                    try {
                        now(gm.dispatch().invoke(opener, "mind.close", params("{\"name\":\"bf-narrator\"}")));
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                    check(!step(told[0], "0").get("found").getAsBoolean(), "the mind: " + told[0]);
                    check(step(opened, "0").get("found").getAsBoolean(), "who opened it: " + opened);
                })
                .thenSucceed();
    }
}
