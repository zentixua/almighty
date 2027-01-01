package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.BotLogin;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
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

    /** For {@code thenWaitUntil}: a login takes real time, while GameTest may run thousands of ticks in it, so each look waits 5 ms. */
    private static void finished(CompletableFuture<JsonElement> spawn) {
        java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
        check(spawn.isDone(), "the spawn is still running");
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
    @GameTest(template = "floor", batch = "gm_bot_pre_login", timeoutTicks = 2000)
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
                .thenWaitUntil(() -> finished(spawn))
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
    @GameTest(template = "floor", batch = "gm_bot_pre_login_refused", timeoutTicks = 2000)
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
                .thenWaitUntil(() -> finished(spawn))
                .thenExecute(() -> {
                    RpcException e = refusal(spawn);
                    check(e.status() == 409 && e.getMessage().contains("no data for you"), "refusal: " + e.getMessage());
                    check(!listed(h, name), "a refused bot is on the server");
                    Gt.PRE_LOGIN.remove(name);
                    again.set(spawn(h, name));
                })
                .thenWaitUntil(() -> finished(again.get()))
                .thenExecute(() -> {
                    try {
                        joined(h, name, again.get());
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A mod whose work fails (its database is down) fails the spawn, which names what failed. */
    @GameTest(template = "floor", batch = "gm_bot_pre_login_failed", timeoutTicks = 2000)
    public static void aModFailingAtPreLoginFailsTheSpawn(GameTestHelper h) {
        String name = "GmTestFailed";
        Gt.PRE_LOGIN.put(name, (id, refuse) -> CompletableFuture.failedFuture(new IllegalStateException("database down")));
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
                .thenExecute(() -> {
                    try {
                        RpcException e = refusal(spawn);
                        check(e.status() == 503 && e.getMessage().contains("database down"), "failure: " + e.getMessage());
                        check(!listed(h, name), "a bot whose login failed is on the server");
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A mod that never finishes holds the login only for so long; the spawn then says so, and the name stays free. */
    @GameTest(template = "floor", batch = "gm_bot_pre_login_late", timeoutTicks = 4000)
    public static void aModThatNeverFinishesEndsTheLogin(GameTestHelper h) {
        String name = "GmTestLate";
        Gt.PRE_LOGIN.put(name, (id, refuse) -> new CompletableFuture<>());
        Gt.listenToLogins();
        BotLogin.testLoginWait(1);
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        // The login under way keeps the wait it began with.
        BotLogin.testLoginWait(0);
        AtomicReference<CompletableFuture<JsonElement>> again = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
                .thenExecute(() -> {
                    RpcException e = refusal(spawn);
                    check(e.status() == 503 && e.getMessage().contains("held its login for over 1 s"), "late: " + e.getMessage());
                    check(!listed(h, name), "a bot whose login never ended is on the server");
                    Gt.PRE_LOGIN.remove(name);
                    again.set(spawn(h, name));
                })
                .thenWaitUntil(() -> finished(again.get()))
                .thenExecute(() -> {
                    try {
                        joined(h, name, again.get());
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** While a login runs, the same bot is not spawned twice, and a player who joins with its name keeps it. */
    @GameTest(template = "floor", batch = "gm_bot_pre_login_name", timeoutTicks = 2000)
    public static void aNameIsTakenOnceDuringALogin(GameTestHelper h) {
        String name = "GmTestTwice";
        CompletableFuture<Void> work = new CompletableFuture<>();
        Gt.PRE_LOGIN.put(name, (id, refuse) -> work);
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name), second = spawn(h, name);
        RpcException twice = refusal(second);
        check(twice.status() == 409 && twice.getMessage().contains("already joining"), "the second spawn: " + twice.getMessage());
        ServerPlayer player = GmGameTests.player(h, name, UUID.randomUUID());
        work.complete(null);
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
                .thenExecute(() -> {
                    try {
                        RpcException e = refusal(spawn);
                        check(e.status() == 409 && e.getMessage().contains("is online"), "refusal: " + e.getMessage());
                        check(gm(h).bots().find(name) == null && !player.hasDisconnected(), "the player lost their name to the bot");
                    } finally {
                        leave(h, name);
                        h.getLevel().getServer().getPlayerList().remove(player);
                    }
                })
                .thenSucceed();
    }

    /** A stop of the scope that spawned it reaches a bot still in its login: it never joins. */
    @GameTest(template = "floor", batch = "gm_bot_pre_login_stop", timeoutTicks = 2000)
    public static void aStopReachesABotStillLoggingIn(GameTestHelper h) throws Exception {
        String name = "GmTestStopped";
        CompletableFuture<Void> work = new CompletableFuture<>();
        Gt.PRE_LOGIN.put(name, (id, refuse) -> work);
        Gt.listenToLogins();
        Caller agent = new Caller(Agents.of(Map.of("login-a", "a".repeat(32), "gm", "g".repeat(32))).get("login-a"), "test");
        GmGameTests.now(gm(h).dispatch().invoke(agent, "scope.open", params("{\"name\":\"late\"}")));
        CompletableFuture<JsonElement> spawn = gm(h).dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"%s\"}", name));
        check(!spawn.isDone(), "the login did not wait for the mod");
        GmGameTests.now(gm(h).dispatch().invoke(agent, "scope.stop", params("{\"name\":\"late\"}")));
        work.complete(null);
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
                .thenExecute(() -> {
                    try {
                        RpcException e = refusal(spawn);
                        check(!listed(h, name), "a bot joined after the stop of its scope (" + e.getMessage() + ")");
                    } finally {
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A mod that disconnects the bot as it joins fails the spawn with its reason and leaves no player behind on the list. */
    @GameTest(template = "floor", batch = "gm_bot_join_refused", timeoutTicks = 2000)
    public static void aRefusalAtJoinLeavesNoGhost(GameTestHelper h) {
        String name = "GmTestJoinNo";
        Gt.JOIN_REFUSAL.put(name, "not today");
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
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
    @GameTest(template = "floor", batch = "gm_bot_client_question", timeoutTicks = 2000)
    public static void aQuestionToTheClientDoesNotHoldABot(GameTestHelper h) {
        String name = "GmTestAsked";
        Gt.PRE_LOGIN.put(name, Gt.ASKS_CLIENT);
        Gt.listenToLogins();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        check(!spawn.isDone(), "the task was not waited for at all");
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn))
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

    /** A login mod hears of a bot from the server, by the bot's own name and UUID, before the join it would refuse. */
    @GameTest(template = "floor", batch = "gm_bot_login_vouched", timeoutTicks = 4000)
    public static void theServerVouchesForABot(GameTestHelper h) {
        String name = "VouchBot";
        Gt.loginMod();
        CompletableFuture<JsonElement> spawn = spawn(h, name);
        h.startSequence().thenWaitUntil(() -> finished(spawn)).thenExecute(() -> {
            try {
                joined(h, name, spawn);
                check(Bots.uuid(name).equals(Gt.LOGIN_VOUCHED.get(name)), "vouched for: " + Gt.LOGIN_VOUCHED);
            } finally {
                leave(h, name);
            }
        }).thenSucceed();
    }

    private static CompletableFuture<JsonElement> spawnAt(GameTestHelper h, String name, Vec3 at, String more) {
        Vec3 v = h.absoluteVec(at);
        return call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":[%s,%s,%s]%s}", name, v.x, v.y, v.z, more));
    }

    private static final Vec3 PLACE = new Vec3(10.5, 2, 10.5), HIGH = new Vec3(20.5, 30, 20.5);

    /**
     * Placed by a spawn with {@code pos}, a bot that left in the middle of a fall, burning, freezing, out of breath and gliding is a
     * body standing there: nothing of that moment comes along, and what is its own (health, things) does.
     */
    @GameTest(template = "field", batch = "gm_bot_fall_placed", timeoutTicks = 4000, skyAccess = true)
    public static void aBotPlacedAnewLeavesItsFallBehind(GameTestHelper h) {
        String name = "GmTestFell";
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, HIGH, ",\"gamemode\":\"survival\""));
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    ServerPlayer p = player(h, name);
                    p.getInventory().add(new ItemStack(Items.STICK, 3));
                    p.setHealth(15);
                    p.fallDistance = 100;
                    p.setDeltaMovement(1, -2, 0);
                    p.setRemainingFireTicks(2000);
                    p.setTicksFrozen(1000);
                    p.setAirSupply(-10);
                    p.startFallFlying();
                    leave(h, name);
                    spawn.set(spawnAt(h, name, PLACE, ""));
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    ServerPlayer p = player(h, name);
                    check(p.fallDistance < 1 && p.getDeltaMovement().horizontalDistance() < 0.01 && !p.isOnFire() && p.getTicksFrozen() == 0 && p.getAirSupply() > 0 && !p.isFallFlying(),
                            "carried along: fall " + p.fallDistance + ", motion " + p.getDeltaMovement() + ", fire " + p.getRemainingFireTicks() + ", frozen " + p.getTicksFrozen()
                                    + ", air " + p.getAirSupply() + ", gliding " + p.isFallFlying());
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(player(h, name).onGround(), "not on the floor yet"))
                .thenIdle(40)
                .thenExecute(() -> {
                    ServerPlayer p = player(h, name);
                    float health = p.getHealth();
                    int sticks = p.getInventory().countItem(Items.STICK);
                    double off = p.position().distanceTo(h.absoluteVec(PLACE));
                    leave(h, name);
                    check(health >= 15 && sticks == 3 && off < 0.1, "health " + health + ", sticks " + sticks + ", " + off + " off");
                })
                .thenSucceed();
    }

    /** Without {@code pos} it comes back as it left, like a player who logs in in mid-air: a fall goes on, creative flight hangs, a glide glides. */
    @GameTest(template = "field", batch = "gm_bot_fall_goes_on", timeoutTicks = 8000, skyAccess = true)
    public static void aBotThatComesBackGoesOnFalling(GameTestHelper h) {
        String name = "GmTestFalls";
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, HIGH, ",\"gamemode\":\"creative\""));
        Runnable again = () -> {
            leave(h, name);
            spawn.set(spawn(h, name));
        };
        Vec3 at = h.absoluteVec(HIGH);
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    player(h, name).getAbilities().flying = true;
                    player(h, name).setDeltaMovement(Vec3.ZERO);
                    again.run();
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenIdle(40)
                .thenExecute(() -> {
                    ServerPlayer p = player(h, name);
                    check(p.getAbilities().flying && p.position().distanceTo(at) < 0.5, "creative flight hangs where it was: " + p.getAbilities().flying + ", " + p.position().distanceTo(at) + " off");
                    // The GameTest server puts who joins into survival but leaves them what creative allowed: only a change of mode takes that away.
                    p.setGameMode(GameType.CREATIVE);
                    p.setGameMode(GameType.SURVIVAL);
                    // NeoForge lets go of flight only in the next tick.
                    p.getAbilities().flying = false;
                    p.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
                    p.startFallFlying();
                    p.fallDistance = 5;
                    again.run();
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenIdle(3)
                .thenExecute(() -> {
                    ServerPlayer p = player(h, name);
                    check(p.isFallFlying(), "it glides on: " + p.position());
                    p.stopFallFlying();
                    p.setItemSlot(EquipmentSlot.CHEST, ItemStack.EMPTY);
                    p.fallDistance = 10;
                    p.setDeltaMovement(Vec3.ZERO);
                    again.run();
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    check(player(h, name).fallDistance >= 10, "the fall it was in is not forgotten: " + player(h, name).fallDistance);
                })
                // Not by its wounds: vanilla spares who has just joined for three seconds, a dedicated server not from falls.
                .thenWaitUntil(() -> GmGameTests.inRealTime(player(h, name).getY() < at.y - 5 && player(h, name).fallDistance > 14, "it does not fall on: " + player(h, name).position() + ", " + player(h, name).fallDistance))
                .thenExecute(() -> leave(h, name))
                .thenSucceed();
    }

    /** One that left in the saddle is on its own feet where it is placed, its mount stays behind; without {@code pos} it is in the saddle again. */
    @GameTest(template = "field", batch = "gm_bot_fall_rider", timeoutTicks = 4000, skyAccess = true)
    public static void aRiderPlacedAnewStandsOnItsFeet(GameTestHelper h) {
        String name = "GmTestRode";
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, new Vec3(30.5, 2, 30.5), ""));
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    var pig = h.spawnWithNoFreeWill(Gt.PIG, new Vec3(30.5, 2, 30.5));
                    pig.setPersistenceRequired();
                    Gt.ride(player(h, name), pig);
                    check(player(h, name).isPassenger(), "it rides");
                    leave(h, name);
                    spawn.set(spawn(h, name));
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    check(player(h, name).isPassenger(), "back in the saddle");
                    leave(h, name);
                    spawn.set(spawnAt(h, name, PLACE, ""));
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenIdle(20)
                .thenExecute(() -> {
                    boolean rides = player(h, name).isPassenger();
                    double off = player(h, name).position().distanceTo(h.absoluteVec(PLACE));
                    leave(h, name);
                    check(!rides && off < 0.1, "on its feet where it was placed: riding " + rides + ", " + off + " off");
                })
                .thenSucceed();
    }

    /** One saved asleep, as a crash leaves it (a bot that leaves wakes first), is placed awake and is not pulled back to its bed. */
    @GameTest(template = "field", batch = "gm_bot_fall_asleep", timeoutTicks = 4000, skyAccess = true)
    public static void aSleeperPlacedAnewIsAwake(GameTestHelper h) {
        String name = "GmTestSlept";
        MinecraftServer server = h.getLevel().getServer();
        Path data = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(Bots.uuid(name) + ".dat");
        // The game wakes a sleeper as it reads the data (ServerPlayer.readAdditionalSaveData): this holds that it does so before the bot is
        // placed, since waking puts the sleeper beside the bed, a real one here.
        for (int i = 0; i < 2; i++) {
            BlockPos half = h.absolutePos(new BlockPos(30, 2, 30 + i));
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(),
                    "setblock " + half.getX() + " " + half.getY() + " " + half.getZ() + " minecraft:red_bed[facing=north,part=" + (i == 0 ? "head" : "foot") + "]");
        }
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, new Vec3(30.5, 2, 30.5), ""));
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> written(() -> {
                    joined(h, name, spawn.get());
                    player(h, name).startSleeping(h.absolutePos(new BlockPos(30, 2, 30)));
                    server.getPlayerList().saveAll();
                    byte[] asleep = Files.readAllBytes(data);
                    leave(h, name);
                    Files.write(data, asleep);
                    spawn.set(spawnAt(h, name, PLACE, ""));
                }))
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> check(!player(h, name).isSleeping(), "it still sleeps"))
                .thenIdle(40)
                .thenExecute(() -> {
                    double off = player(h, name).position().distanceTo(h.absoluteVec(PLACE));
                    leave(h, name);
                    check(off < 0.1, "it stays where it was placed: " + off + " off");
                })
                .thenSucceed();
    }

    /** Another dimension without {@code pos} is another place too: the fall and the fire stay behind, creative flight does not. */
    @GameTest(template = "field", batch = "gm_bot_fall_dimension", timeoutTicks = 20000, skyAccess = true)
    public static void aBotSentToAnotherDimensionLeavesItsFallBehind(GameTestHelper h) {
        String name = "GmTestFellFar";
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, HIGH, ",\"gamemode\":\"creative\""));
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    ServerPlayer p = player(h, name);
                    p.getAbilities().flying = true;
                    p.fallDistance = 100;
                    p.setRemainingFireTicks(2000);
                    leave(h, name);
                    spawn.set(call(h, "bot.spawn", params("{\"name\":\"%s\",\"dimension\":\"minecraft:the_nether\"}", name)));
                })
                .thenWaitUntil(() -> {
                    // The place may take 600 ticks to load, half a minute in a game; here they pass in two seconds, too few for the Nether on a busy machine.
                    if (!spawn.get().isDone()) GmGameTests.pace(20);
                    finished(spawn.get());
                })
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    ServerPlayer p = player(h, name);
                    String is = p.level().dimension() + ", fall " + p.fallDistance + ", fire " + p.getRemainingFireTicks() + ", flying " + p.getAbilities().flying;
                    // Lava may be where it comes to, and lights it for 300 ticks.
                    boolean afresh = p.level().dimension() == Level.NETHER && p.fallDistance < 50 && p.getRemainingFireTicks() <= 300 && p.getAbilities().flying;
                    leave(h, name);
                    check(afresh, "in " + is);
                })
                .thenSucceed();
    }

    /** One that left dead is placed alive, also when it does not come back by itself: a body lies nowhere it is placed. */
    @GameTest(template = "field", batch = "gm_bot_fall_dead", timeoutTicks = 4000, skyAccess = true)
    public static void aDeadBotIsPlacedAlive(GameTestHelper h) {
        String name = "GmTestDied";
        AtomicReference<CompletableFuture<JsonElement>> spawn = new AtomicReference<>(spawnAt(h, name, PLACE, ",\"gamemode\":\"survival\",\"auto_respawn\":false"));
        h.startSequence()
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenWaitUntil(() -> {
                    // 26.x: nothing hurts it until its level is loaded.
                    ServerPlayer p = player(h, name);
                    if (p.isAlive()) Gt.hurt(p, p.damageSources().genericKill(), Float.MAX_VALUE);
                    GmGameTests.inRealTime(p.isDeadOrDying(), "still alive");
                })
                .thenExecute(() -> {
                    leave(h, name);
                    spawn.set(spawnAt(h, name, new Vec3(30.5, 2, 30.5), ",\"auto_respawn\":false"));
                })
                .thenWaitUntil(() -> finished(spawn.get()))
                .thenIdle(40)
                .thenExecute(() -> {
                    joined(h, name, spawn.get());
                    ServerPlayer p = player(h, name);
                    float health = p.getHealth();
                    double off = p.position().distanceTo(h.absoluteVec(new Vec3(30.5, 2, 30.5)));
                    leave(h, name);
                    check(health == p.getMaxHealth() && off < 0.1, "alive where it was placed: health " + health + ", " + off + " off");
                })
                .thenSucceed();
    }

    /**
     * A bot's advancements are written when it earned or lost something, never otherwise ({@code BotAdvancementsMixin}),
     * and nothing is lost by it: what it earned outlasts its death, a write that failed, a file that vanished, a reload's own reading and the bot's leaving,
     * and what was taken from it does not come back. A person's are written at every save, as vanilla does.
     */
    @GameTest(template = "floor", batch = "gm_bot_advancements", timeoutTicks = 4000)
    public static void whatABotEarnedIsThereWhenItComesBack(GameTestHelper h) throws java.io.IOException {
        String name = "GmTestEarner";
        MinecraftServer server = h.getLevel().getServer();
        PlayerList players = server.getPlayerList();
        Path folder = server.getWorldPath(LevelResource.PLAYER_ADVANCEMENTS_DIR);
        Path file = folder.resolve(Bots.uuid(name) + ".json");
        Files.deleteIfExists(file);
        ServerPlayer person = GmGameTests.player(h, "GmTestPerson", UUID.randomUUID());
        Path theirs = folder.resolve(person.getUUID() + ".json");
        CompletableFuture<JsonElement> first = spawn(h, name);
        AtomicReference<CompletableFuture<JsonElement>> second = new AtomicReference<>();
        AtomicReference<ServerPlayer> died = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(first))
                .thenExecute(() -> written(() -> {
                    joined(h, name, first);
                    // Every write fails, a folder being in its place, the server's own save as well, which may come at any time.
                    Files.deleteIfExists(file);
                    Files.createDirectories(file);
                    award(h, name, "story/mine_stone");
                    // It dies before the next save: the new body has to write what the old one earned.
                    died.set(player(h, name));
                }))
                .thenWaitUntil(() -> {
                    ServerPlayer body = died.get();
                    // 26.x: nothing hurts it until its level is loaded.
                    if (body.isAlive()) Gt.hurt(body, body.damageSources().genericKill(), Float.MAX_VALUE);
                    GmGameTests.inRealTime(player(h, name) != died.get() && player(h, name).isAlive(), "not respawned yet");
                })
                .thenExecute(() -> written(() -> {
                    // The next save has to make up for the one that failed.
                    players.saveAll();
                    Files.delete(file);
                    Files.writeString(file, "stale");
                    players.saveAll();
                    check(Files.readString(file).contains("story/mine_stone"), "not written after a failed write: " + Files.readString(file));
                    // Gone while the bot is online: written again, though nothing changed.
                    Files.delete(file);
                    players.saveAll();
                    check(Files.readString(file).contains("story/mine_stone"), "a missing file was not written again");
                    // Nothing new: neither file is as the game would write it, and only the person's is written over.
                    String mark = Files.readString(file) + "\n\n";
                    Files.writeString(file, mark);
                    Files.writeString(theirs, "mark");
                    players.saveAll();
                    check(Files.readString(file).equals(mark), "a bot's unchanged advancements were written");
                    check(!Files.readString(theirs).equals("mark"), "a person's advancements were not written");
                    // Two more, one taken back: written at the next save, which a reload does before it reads the files.
                    award(h, name, "story/smelt_iron");
                    award(h, name, "story/upgrade_tools");
                    players.saveAll();
                    check(Files.readString(file).contains("story/smelt_iron"), "what was earned since was not written");
                    AdvancementHolder taken = advancement(h, "story/upgrade_tools");
                    for (String c : taken.value().criteria().keySet()) player(h, name).getAdvancements().revoke(taken, c);
                    players.saveAll();
                    players.reloadResources();
                    has(h, name, "after a reload");
                    leave(h, name);
                    second.set(spawn(h, name));
                }))
                .thenWaitUntil(() -> finished(second.get()))
                .thenExecute(() -> {
                    joined(h, name, second.get());
                    has(h, name, "after it came back");
                    leave(h, name);
                    players.remove(person);
                })
                .thenSucceed();
    }

    private interface Written {
        void run() throws java.io.IOException;
    }

    private static void written(Written work) {
        try {
            work.run();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static ServerPlayer player(GameTestHelper h, String name) {
        return h.getLevel().getServer().getPlayerList().getPlayerByName(name);
    }

    private static AdvancementHolder advancement(GameTestHelper h, String path) {
        return h.getLevel().getServer().getAdvancements().get(ResourceLocation.withDefaultNamespace(path));
    }

    private static void award(GameTestHelper h, String name, String path) {
        AdvancementHolder holder = advancement(h, path);
        for (String c : holder.value().criteria().keySet()) check(player(h, name).getAdvancements().award(holder, c), "not awarded: " + path + " " + c);
    }

    /** The two it earned and kept, and not the one taken from it. */
    private static void has(GameTestHelper h, String name, String when) {
        var all = player(h, name).getAdvancements();
        for (String path : new String[] {"story/mine_stone", "story/smelt_iron"}) {
            check(all.getOrStartProgress(advancement(h, path)).isDone(), path + " is gone " + when);
        }
        check(!all.getOrStartProgress(advancement(h, "story/upgrade_tools")).hasProgress(), "what was taken from it is back " + when);
    }
}
