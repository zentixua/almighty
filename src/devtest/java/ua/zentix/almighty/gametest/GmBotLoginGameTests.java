package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bridge.RpcException;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * A bot's login as another mod sees it (#760): the loader's step before the player is in the world, where a permission
 * mod loads their data or refuses them, and the join itself. {@link Gt#PRE_LOGIN} and {@link Gt#JOIN_REFUSAL} are that
 * other mod. LuckPerms itself is checked on real servers (it is not in the GameTest run).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotLoginGameTests {
    private GmBotLoginGameTests() {}

    private static CompletableFuture<JsonElement> spawn(GameTestHelper h, String name) {
        return call(h, "bot.spawn", params("{\"name\":\"%s\"}", name));
    }

    private static boolean listed(GameTestHelper h, String name) {
        return h.getLevel().getServer().getPlayerList().getPlayerByName(name) != null || gm(h).bots().find(name) != null;
    }

    /** The spawn succeeded and the bot is a player on the server; fails the test with the spawn's error otherwise. */
    private static void joined(GameTestHelper h, String name, CompletableFuture<JsonElement> spawn) {
        try {
            spawn.join();
        } catch (CompletionException e) {
            throw new GameTestAssertException("the spawn failed: " + e.getCause());
        }
        var player = h.getLevel().getServer().getPlayerList().getPlayerByName(name);
        check(player != null && gm(h).bots().find(name) != null && !player.hasDisconnected(), "the bot is not on the server");
    }

    /** The spawn's error; fails the test while it runs or when it succeeded. */
    private static RpcException refusal(CompletableFuture<JsonElement> spawn) {
        if (!spawn.isDone()) throw new GameTestAssertException("the spawn is still running");
        try {
            throw new GameTestAssertException("the bot joined: " + spawn.join());
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException("the spawn failed otherwise: " + e.getCause());
        }
    }

    private static void leave(GameTestHelper h, String name) {
        Gt.PRE_LOGIN.remove(name);
        Gt.JOIN_REFUSAL.remove(name);
        if (gm(h).bots().find(name) != null) gm(h).bots().remove(gm(h).bots().find(name), "test over");
    }

    /**
     * A listener on the loader's pre-login step gets the bot's name and UUID before the bot is a player, and the bot
     * joins only once the work it attached is done, on another thread and without the server thread waiting for it.
     */
    @GameTest(template = "floor", batch = "gm_bot_pre_login", timeoutTicks = 400)
    public static void aBotJoinsOnceItsPreLoginWorkIsDone(GameTestHelper h) {
        String name = "GmTestPreLogin";
        CompletableFuture<Void> work = new CompletableFuture<>();
        AtomicReference<String> seen = new AtomicReference<>();
        Gt.PRE_LOGIN.put(name, (id, refuse) -> {
            seen.set(id + " " + listed(h, name));
            return work;
        });
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        h.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    check((Bots.uuid(name) + " false").equals(seen.get()), "seen at pre-login: " + seen.get());
                    check(!spawn.isDone() && !listed(h, name), "the bot joined before its data was loaded");
                    Thread.ofVirtual().start(() -> work.complete(null));
                })
                .thenWaitUntil(() -> check(spawn.isDone(), "the spawn is still running"))
                .thenExecute(() -> {
                    try {
                        joined(h, name, spawn);
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A mod that disconnects the bot there, and never finishes its work, fails the spawn with its reason; the name stays free. */
    @GameTest(template = "floor", batch = "gm_bot_pre_login_refused", timeoutTicks = 400)
    public static void aRefusalAtPreLoginFailsTheSpawn(GameTestHelper h) {
        String name = "GmTestRefused";
        Gt.PRE_LOGIN.put(name, (id, refuse) -> {
            Thread.ofVirtual().start(() -> refuse.accept(Component.literal("no data for you")));
            return new CompletableFuture<>();
        });
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        AtomicReference<CompletableFuture<JsonElement>> again = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(spawn.isDone(), "the spawn is still running"))
                .thenExecute(() -> {
                    RpcException e = refusal(spawn);
                    check(e.status() == 409 && e.getMessage().contains("no data for you"), "refusal: " + e.getMessage());
                    check(!listed(h, name), "a refused bot is on the server");
                    Gt.PRE_LOGIN.remove(name);
                    again.set(spawn(h, name));
                })
                .thenWaitUntil(() -> check(again.get().isDone(), "the second spawn is still running"))
                .thenExecute(() -> {
                    try {
                        joined(h, name, again.get());
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A mod that disconnects the bot as it joins fails the spawn with its reason and leaves no player behind on the list. */
    @GameTest(template = "floor", batch = "gm_bot_join_refused", timeoutTicks = 400)
    public static void aRefusalAtJoinLeavesNoGhost(GameTestHelper h) {
        String name = "GmTestJoinNo";
        Gt.JOIN_REFUSAL.put(name, "not today");
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        h.startSequence()
                .thenWaitUntil(() -> check(spawn.isDone(), "the spawn is still running"))
                .thenExecute(() -> {
                    try {
                        RpcException e = refusal(spawn);
                        check(e.status() == 409 && e.getMessage().contains("not today"), "refusal: " + e.getMessage());
                        check(!listed(h, name), "the kicked bot is still in the player list");
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    //? if neoforge {
    /** A task that asks the client something, which a bot never answers, holds the login about a second, not for good. */
    @GameTest(template = "floor", batch = "gm_bot_client_question", timeoutTicks = 12000)
    public static void aQuestionToTheClientDoesNotHoldABot(GameTestHelper h) {
        String name = "GmTestAsked";
        Gt.PRE_LOGIN.put(name, Gt.ASKS_CLIENT);
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        check(!spawn.isDone(), "the task was not waited for at all");
        h.startSequence()
                .thenWaitUntil(() -> check(spawn.isDone(), "the spawn is still running"))
                .thenExecute(() -> {
                    try {
                        joined(h, name, spawn);
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }
    //?}
}
