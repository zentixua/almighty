package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.util.UndashedUuid;
//? if ia {
import immersive_aircraft.entity.EngineVehicle;
import immersive_aircraft.network.c2s.CommandMessage;
//?}
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import com.mojang.logging.LogUtils;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
//? if >=26.1 {
/*import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.vehicle.boat.Boat;
*///?} else {
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.entity.vehicle.Boat;
//?}
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.BotPlayer;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.script.ScriptApi;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.settled;
import static ua.zentix.almighty.gametest.GmGameTests.at;

/**
 * GM bots in the world: login, walking, mining and building, chest, chat and whisper, death and respawn,
 * dimension change, vehicles (horse, boat, IA aircraft), vision, player name protection. Remove the bot at each
 * test's end ({@code finally}/last step): bots are shared server-wide. Each test has its own batch.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBotGameTests {
    private GmBotGameTests() {}

    private static String vec(GameTestHelper h, double x, double y, double z) {
        Vec3 v = h.absoluteVec(new Vec3(x, y, z));
        return String.format(Locale.ROOT, "[%.3f,%.3f,%.3f]", v.x, v.y, v.z);
    }

    /**
     * Standing height on the platform: the GameTest structure block is below it, and {@code absolutePos} counts
     * from that block, so the stone floor is at 1 and standing height at 2.
     */
    private static final int GROUND = 2;

    /** Bot at a platform point; yaw -90 faces east (+x). */
    private static Bot spawn(GameTestHelper h, String name, double x, double z, String extra) {
        JsonObject r = now(call(h, "bot.spawn", params("{\"name\":\"%s\",\"pos\":%s,\"yaw\":-90%s}", name, vec(h, x, GROUND, z), extra))).getAsJsonObject();
        check(r.get("bot").getAsBoolean(), "bot.spawn: " + r);
        Bot bot = gm(h).bots().find(name);
        check(bot != null && bot.online(), "bot is missing from the list");
        return bot;
    }

    private static void leave(GameTestHelper h, String name) {
        if (gm(h).bots().find(name) != null) now(call(h, "bot.remove", params("{\"name\":\"%s\"}", name)));
    }

    private static CompletableFuture<JsonElement> act(GameTestHelper h, String name, String actions) {
        return call(h, "bot.act", params("{\"name\":\"%s\",\"actions\":%s,\"wait\":50}", name, actions));
    }

    private static JsonObject finished(CompletableFuture<JsonElement> f) {
        // null means the step starting it failed (the test already failed, but the sequence continues).
        if (f == null || !f.isDone()) throw new GameTestAssertException("bot program is still running");
        JsonObject r = f.join().getAsJsonObject();
        check(r.get("state").getAsString().equals("done"), "program: " + r);
        return r;
    }

    /**
     * Every event after {@code after}, all pages: the feed answers at most 1000 a call.
     */
    private static JsonObject events(GameTestHelper h, long after) {
        try {
            com.google.gson.JsonArray all = new com.google.gson.JsonArray();
            JsonObject page = gm(h).streams().read(after, 1000, 0);
            while (true) {
                com.google.gson.JsonArray got = page.getAsJsonArray("events");
                all.addAll(got);
                long next = page.get("next").getAsLong();
                // A short page is the last (read at the end, the feed starts over from its oldest event).
                if (got.size() < 1000 || next <= after) break;
                after = next;
                page = gm(h).streams().read(after, 1000, 0);
            }
            page.add("events", all);
            return page;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GameTestAssertException("feed interrupted");
        }
    }

    private static long feedEnd(GameTestHelper h) {
        return events(h, 0).get("next").getAsLong();
    }

    private static boolean hasEvent(GameTestHelper h, long after, String type, String key, String value) {
        for (JsonElement e : events(h, after).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals(type) && o.has(key) && o.get(key).getAsString().equals(value)) return true;
        }
        return false;
    }

    /**
     * Login with tab and chat markers, sprint east using server physics, logout: feed join/leave events carry
     * the bot flag; the player list no longer contains the bot.
     */
    @GameTest(template = "floor", batch = "gm_bot_walk", timeoutTicks = 200, skyAccess = true)
    public static void botWalksAndLeaves(GameTestHelper h) {
        long after = feedEnd(h);
        Bot bot = spawn(h, "GmTestWalker", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        ServerPlayer p = bot.player();
        check(p.getTabListDisplayName() != null && p.getTabListDisplayName().getString().equals("[bot] GmTestWalker"), "tab: " + p.getTabListDisplayName());
        check(p.getDisplayName().getString().contains("[bot]"), "chat name: " + p.getDisplayName().getString());
        // The nametag over its head carries the marker too (the team prefix clients draw), never twice in chat.
        check(p.getTeam() != null && p.getTeam().getName().equals("almighty_bots")
                && p.getTeam() instanceof net.minecraft.world.scores.PlayerTeam team && team.getPlayerPrefix().getString().equals("[bot] "), "nametag team: " + p.getTeam());
        check(p.getDisplayName().getString().indexOf("[bot]") == p.getDisplayName().getString().lastIndexOf("[bot]"), "marked once: " + p.getDisplayName().getString());
        check(p.getUUID().equals(Bots.uuid("GmTestWalker")) && !p.getUUID().equals(UUIDUtil.createOfflinePlayerUUID("GmTestWalker")), "bot UUID: " + p.getUUID());
        Vec3 start = p.position();
        CompletableFuture<JsonElement> walk = act(h, "GmTestWalker", "[{\"hold\":[\"forward\",\"sprint\"]},{\"wait\":20},{\"release\":\"all\"}]");
        h.startSequence()
                .thenWaitUntil(() -> finished(walk))
                .thenExecute(() -> {
                    Vec3 end = bot.player().position();
                    ServerPlayer q = bot.player();
                    check(end.x - start.x > 3.0 && Math.abs(end.z - start.z) < 0.5 && Math.abs(end.y - start.y) < 0.1,
                            "sprinting east for 20 ticks: " + start + " → " + end + ", on ground " + q.onGround() + ", mode " + q.gameMode.getGameModeForPlayer()
                                    + ", underfoot at start " + q.level().getBlockState(BlockPos.containing(start).below()) + ", at end " + q.level().getBlockState(BlockPos.containing(end))
                                    + ", sprint " + q.isSprinting() + ", program " + walk.join());
                    check(Gt.exhaustion(bot.player()) > 0, "sprinting does not consume food");
                    leave(h, "GmTestWalker");
                    check(h.getLevel().getServer().getPlayerList().getPlayerByName("GmTestWalker") == null, "bot remains in the player list");
                    check(hasEvent(h, after, "join", "player", "GmTestWalker") && hasEvent(h, after, "leave", "player", "GmTestWalker"), "join and leave in the feed");
                    check(hasEvent(h, after, "bot", "bot", "GmTestWalker"), "bot event on leave");
                    for (JsonElement e : events(h, after).getAsJsonArray("events")) {
                        JsonObject o = e.getAsJsonObject();
                        // This bot's own join: the feed is server-wide, and other tests' players join while this runs (26.x).
                        if (o.get("type").getAsString().equals("join") && o.has("player") && o.get("player").getAsString().equals("GmTestWalker")) {
                            check(o.has("bot"), "join without bot flag: " + o);
                        }
                    }
                })
                // Lease release removes tickets at tick end.
                .thenExecuteAfter(1, () -> check(GmTickets.count(h.getLevel()) == 0, "login lease after bot logout: tickets " + GmTickets.count(h.getLevel())))
                .thenSucceed();
    }

    /**
     * Dead man's switch: a timed key ({@code ticks}) releases itself; when a rule controlling the bot
     * ({@code act} from a script) turns off, the bot stops: running program removed, keys released,
     * {@code bot_stopped} in the feed and {@code bots_stopped} in {@code rule.off}. Otherwise a disabled autopilot's
     * nose-down control would remain pressed and send the aircraft into the sea.
     */
    @GameTest(template = "floor", batch = "gm_bot_deadman", timeoutTicks = 200, skyAccess = true)
    public static void botKeysDieWithTheirRule(GameTestHelper h) {
        long after = feedEnd(h);
        Bot bot = spawn(h, "GmTestPilot", 3.5, 10.5, "");
        CompletableFuture<JsonElement> lease = act(h, "GmTestPilot", "[{\"hold\":[\"forward\",\"sneak\"],\"ticks\":5}]");
        AtomicReference<Vec3> start = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(lease))
                .thenExecute(() -> {
                    JsonObject d = bot.describe(0);
                    check(d.getAsJsonArray("keys").size() == 2 && d.getAsJsonObject("keys_ticks_left").get("forward").getAsInt() > 0,
                            "timed keys: " + d.get("keys") + " " + d.get("keys_ticks_left"));
                    start.set(bot.player().position());
                })
                .thenExecuteAfter(6, () -> {
                    JsonObject d = bot.describe(0);
                    check(d.getAsJsonArray("keys").isEmpty() && !d.has("keys_ticks_left"), "timed keys did not release: " + d.get("keys"));
                    check(bot.player().position().x - start.get().x > 0.1, "bot did not walk with a timed key: " + start.get() + " → " + bot.player().position());
                    // The rule holds a control indefinitely and a long program; from the second run it exceeds budget and disables itself.
                    now(call(h, "rule.add", params("{\"on\":\"tick\",\"name\":\"gm-test-autopilot\",\"budget_ms\":0.5,\"then\":[{\"script\":"
                            + "\"gm.bot('GmTestPilot').act([[hold: 'forward'], [wait: 100]], true); long t = System.nanoTime(); "
                            + "while (System.nanoTime() - t < 15_000_000L) {}\"}]}")));
                })
                .thenWaitUntil(() -> check(rule(h, "gm-test-autopilot").get("state").getAsString().equals("off"), "rule is still running"))
                .thenExecuteAfter(2, () -> {
                    try {
                        JsonObject d = bot.describe(0);
                        check(d.getAsJsonArray("keys").isEmpty(), "rule disabled but bot still holds " + d.get("keys"));
                        check(!d.has("program") && d.get("programs_queued").getAsInt() == 0, "rule programs were not removed: " + d.get("program"));
                        check(d.getAsJsonObject("last_program").get("state").getAsString().equals("cancelled"), "last program: " + d.get("last_program"));
                        check(hasEvent(h, after, "bot_stopped", "bot", "GmTestPilot"), "bot_stopped is missing from the feed");
                        boolean listed = false;
                        for (JsonElement e : events(h, after).getAsJsonArray("events")) {
                            JsonObject o = e.getAsJsonObject();
                            if (o.get("type").getAsString().equals("rule.off") && o.has("bots_stopped")) listed |= o.get("bots_stopped").toString().contains("GmTestPilot");
                        }
                        check(listed, "rule.off is missing bots_stopped");
                    } finally {
                        now(call(h, "rule.remove", params("{\"name\":\"gm-test-autopilot\"}")));
                        leave(h, "GmTestPilot");
                    }
                })
                .thenSucceed();
    }

    private static JsonObject rule(GameTestHelper h, String name) {
        for (JsonElement e : gm(h).rules().describe()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("name") && o.get("name").getAsString().equals(name)) return o;
        }
        throw new GameTestAssertException("missing rule " + name);
    }

    /**
     * Mine stone at eye level with a diamond pickaxe by holding attack (nothing else within hand reach behind it,
     * so only one block breaks), and place dirt by a use click on the floor.
     */
    @GameTest(template = "floor", batch = "gm_bot_hands", timeoutTicks = 300, skyAccess = true)
    public static void botMinesAndPlaces(GameTestHelper h) {
        BlockPos stone = new BlockPos(12, GROUND + 1, 10), dirt = new BlockPos(12, GROUND, 10);
        h.setBlock(stone, Blocks.STONE);
        Bot bot = spawn(h, "GmTestMiner", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        CompletableFuture<JsonElement> mine = act(h, "GmTestMiner",
                "[{\"look_at\":" + at(h, 12, GROUND + 1, 10) + "},{\"hold\":\"attack\"},{\"wait\":20},{\"release\":\"attack\"}]");
        AtomicReference<CompletableFuture<JsonElement>> place = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(mine))
                .thenExecute(() -> {
                    JsonObject r = mine.join().getAsJsonObject();
                    h.assertBlockPresent(Blocks.AIR, stone);
                    check(GmGameTests.steps(r).get(3).getAsJsonObject().get("blocks_broken").getAsInt() == 1, "broken: " + r);
                    // The release names the block actually broken (the aim can move while attack is held).
                    BlockPos abs = h.absolutePos(stone);
                    check(GmGameTests.steps(r).get(3).getAsJsonObject().getAsJsonArray("broken_at").get(0).toString()
                            .equals("[" + abs.getX() + "," + abs.getY() + "," + abs.getZ() + "]"), "broken_at: " + r);
                    check(bot.player().getMainHandItem().getDamageValue() == 1, "pickaxe did not wear: " + bot.player().getMainHandItem());
                    bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 4));
                    place.set(act(h, "GmTestMiner", "[{\"look_at\":" + at(h, 12, GROUND - 1, 10) + "},{\"click\":\"use\"}]"));
                })
                .thenWaitUntil(() -> finished(place.get()))
                .thenExecute(() -> {
                    JsonObject click = GmGameTests.steps(place.get().join().getAsJsonObject()).get(1).getAsJsonObject();
                    h.assertBlockPresent(Blocks.DIRT, dirt);
                    check(click.get("result").getAsString().equals("consume") || click.get("result").getAsString().equals("success"), "click: " + click);
                    check(bot.player().getMainHandItem().getCount() == 3, "dirt in hand: " + bot.player().getMainHandItem());
                    leave(h, "GmTestMiner");
                })
                .thenSucceed();
    }

    /**
     * A GM bot's world acts are decided at the loader's events with the driving subject's rights. The gm
     * agent unasked on a friends server (floor member) may not break stone in a chunk a claim mod keeps strangers out
     * of (the break is cancelled and the bot's inbox says why), may outside a claim, and the owner's bot may in the
     * claim. Also times the decision per event (logged for the PR).
     */
    @GameTest(template = "floor", batch = "gm_bot_world_events", timeoutTicks = 600, skyAccess = true)
    public static void botActsAreDecidedAtWorldEvents(GameTestHelper h) {
        BlockPos stone = new BlockPos(12, GROUND + 1, 10);
        BlockPos abs = h.absolutePos(stone);
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        int[] claimed = {abs.getX() >> 4, abs.getZ() >> 4};
        ua.zentix.almighty.world.Claims.Source claim = new ua.zentix.almighty.world.Claims.Source() {
            public String name() {
                return "test claims";
            }

            public boolean mayBuild(java.util.UUID player, ServerLevel level, int cx, int cz) {
                return cx != claimed[0] || cz != claimed[1];
            }
        };
        java.util.function.Function<String, CompletableFuture<JsonElement>> as = actions -> {
            try {
                return gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestClaimed\",\"actions\":%s,\"wait\":50}", actions));
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException("bot.act: " + e.getMessage());
            }
        };
        String dig = "[{\"look_at\":" + at(h, 12, GROUND + 1, 10) + "},{\"hold\":\"attack\"},{\"wait\":20},{\"release\":\"attack\"}]";
        AtomicReference<CompletableFuture<JsonElement>> step = new AtomicReference<>();
        Bot[] bot = new Bot[1];
        h.setBlock(stone, Blocks.STONE);
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"));
            JsonObject spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestClaimed\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}",
                    vec(h, 10.5, GROUND, 10.5))).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            bot[0] = gm.bots().find("GmTestClaimed");
            bot[0].player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
            ua.zentix.almighty.world.Claims.testSource(claim);
            step.set(as.apply(dig));
        } catch (Exception e) {
            ua.zentix.almighty.world.Claims.testSource(null);
            gm.policies().set(before);
            throw new GameTestAssertException("setup: " + e);
        }
        h.startSequence()
                .thenWaitUntil(() -> finished(step.get()))
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.STONE, stone);
                    JsonObject state = now(call(h, "bot", params("{\"name\":\"GmTestClaimed\"}"))).getAsJsonObject();
                    check(state.toString().contains("\"kind\":\"refused\"") && state.toString().contains("test claims"), "the inbox says why: " + state);
                    // So does the answer itself, which counts nothing that did not break.
                    String said = step.get().join().getAsJsonObject().get("results").toString();
                    check(said.contains("\"refused\"") && said.contains("test claims") && !said.contains("blocks_broken"), "the program's answer: " + said);
                    // Outside any claim (the claim moved away), the same subject may.
                    claimed[0] += 1000;
                    step.set(as.apply(dig));
                })
                .thenWaitUntil(() -> finished(step.get()))
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.AIR, stone);
                    // The owner's bot may in the claim.
                    claimed[0] -= 1000;
                    h.setBlock(stone, Blocks.STONE);
                    try {
                        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
                    } catch (ua.zentix.almighty.policy.Policy.Invalid e) {
                        throw new GameTestAssertException(e.toString());
                    }
                    step.set(as.apply(dig));
                })
                .thenWaitUntil(() -> finished(step.get()))
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.AIR, stone);
                    // The decision's cost per event, with a claim source and the table (logged for the PR).
                    try {
                        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"));
                    } catch (ua.zentix.almighty.policy.Policy.Invalid e) {
                        throw new GameTestAssertException(e.toString());
                    }
                    int n = 20_000;
                    long t0 = System.nanoTime();
                    for (int i = 0; i < n; i++) gm.bots().acts().refusal(bot[0].player(), ua.zentix.almighty.bot.BotActs.Act.BREAK, h.getLevel(), abs.offset(1000, 0, 0), null);
                    LogUtils.getLogger().info("Almighty E2.12: bot world-event decision {} µs per event", String.format(java.util.Locale.ROOT, "%.2f", (System.nanoTime() - t0) / 1000.0 / n));
                    ua.zentix.almighty.world.Claims.testSource(null);
                    gm.policies().set(before);
                    leave(h, "GmTestClaimed");
                })
                .thenSucceed();
    }

    /**
     * A GM bot hitting another player is harm undo cannot bring back, so
     * below the owner an owner decides first: an admin-floor agent's bot, which holds others.harm on survival-friends,
     * is refused (the inbox says why); minigames lifts the row and the same hit is allowed.
     */
    @GameTest(template = "floor", batch = "gm_bot_unrestorable", timeoutTicks = 200, skyAccess = true)
    public static void aBotsHitOnAPlayerAsksTheOwnerFirst(GameTestHelper h) throws Exception {
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        net.minecraft.server.level.ServerPlayer victim = GmGameTests.player(h, "g5-victim", java.util.UUID.randomUUID());
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"admin\"\n"));
            JsonObject spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestG5\",\"pos\":%s,\"gamemode\":\"survival\"}",
                    vec(h, 10.5, GROUND, 10.5))).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            Bot bot = gm.bots().find("GmTestG5");
            // A hit always comes from a program the agent gave (its agent and requester drive the decision).
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestG5\",\"actions\":[{\"wait\":150}],\"wait\":0}"));
            BlockPos at = victim.blockPosition();
            String why = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, h.getLevel(), at, victim);
            check(why != null && why.contains("owner decides first"), "an admin's bot hitting a player waits for the owner: " + why);
            JsonObject state = now(call(h, "bot", params("{\"name\":\"GmTestG5\"}"))).getAsJsonObject();
            check(state.toString().contains("\"kind\":\"refused\"") && state.toString().contains("cannot be undone"), "the inbox says why: " + state);
            GmGameTests.useProfile(h, gm, "minigames");
            check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, h.getLevel(), at, victim) == null, "minigames lifts the row");
            // One blow is one hurt, though the game asks about the swing and then about the damage; what a bot says counts too.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"admin\"\n"
                    + "[quotas]\n\"others.harm\" = 2\n\"chat.all\" = 1\n"));
            gm.charges().forget();
            var blow = h.getLevel().damageSources().playerAttack(bot.player());
            for (int hit = 1; hit <= 2; hit++) {
                check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, h.getLevel(), at, victim) == null, "swing " + hit);
                check(gm.bots().acts().damageRefusal(victim, blow) == null, "blow " + hit + " of 2");
            }
            String third = gm.bots().acts().damageRefusal(victim, blow);
            check(third != null && third.contains("others.harm"), "the third is over: " + third);
            check(gm.effectDecisions().botSpeech(new ua.zentix.almighty.policy.Doer("gm", null)) == null, "said once");
            String again = gm.effectDecisions().botSpeech(new ua.zentix.almighty.policy.Doer("gm", null));
            check(again != null && again.contains("chat.all"), "a bot's words are the game master's: " + again);
        } finally {
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(victim);
            leave(h, "GmTestG5");
        }
        h.succeed();
    }

    /**
     * A bot's attack or use of an entity reads whose it is as the effect reader reads a command's
     * targets: a named mob is someone's, so hitting it is others.harm (as {@code damage}) and using it others.move (as
     * {@code ride}), each refused where the subject lacks the kind; an unnamed mob is play.
     */
    @GameTest(template = "floor", batch = "gm_bot_whose", timeoutTicks = 200, skyAccess = true)
    public static void aBotReadsWhoseAMobIs(GameTestHelper h) throws Exception {
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\n"
                    + "floor = \"builder\"\ndeny = [\"others.move\"]\n"));
            JsonObject spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestG33\",\"pos\":%s,\"gamemode\":\"survival\"}",
                    vec(h, 10.5, GROUND, 10.5))).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            Bot bot = gm.bots().find("GmTestG33");
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestG33\",\"actions\":[{\"wait\":150}],\"wait\":0}"));
            var named = h.spawn(Gt.PIG, new Vec3(12.5, GROUND, 10.5));
            named.setCustomName(net.minecraft.network.chat.Component.literal("Babe"));
            var plain = h.spawn(Gt.PIG, new Vec3(8.5, GROUND, 10.5));
            String hit = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, h.getLevel(), named.blockPosition(), named);
            check(hit != null && hit.contains("others.harm"), "hitting a named mob is harm to its keeper: " + hit);
            String use = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_ENTITY, h.getLevel(), named.blockPosition(), named);
            check(use != null && use.contains("others.move"), "using it is what ride does to others: " + use);
            check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, h.getLevel(), plain.blockPosition(), plain) == null,
                    "an unnamed mob is play");
            check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_ENTITY, h.getLevel(), plain.blockPosition(), plain) == null,
                    "riding an unnamed mob is play");
            // With others.move held: mounting someone's mob empty-handed is a visit, but a lead (or a bucket, shears, a
            // name tag) may take or change it for good, which undo cannot bring back: below the owner, the owner decides.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\n"
                    + "floor = \"builder\"\n"));
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY);
            check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_ENTITY, h.getLevel(), named.blockPosition(), named) == null,
                    "mounting someone's mob empty-handed is a visit");
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEAD));
            String lead = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_ENTITY, h.getLevel(), named.blockPosition(), named);
            check(lead != null && lead.toLowerCase(java.util.Locale.ROOT).contains("owner"), "a lead on someone's mob asks the owner: " + lead);
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.item.ItemStack.EMPTY);
        } finally {
            gm.policies().set(before);
            leave(h, "GmTestG33");
        }
        h.succeed();
    }

    /**
     * Using an item is decided by what it does (flint and steel on TNT is an explosion, on stone fire the owner
     * decides first, an axe a block change), damage the bot deals
     * by any means is decided as its blow would be, and a refusal names who can allow it in the bot's inbox.
     */
    @GameTest(template = "floor", batch = "gm_bot_items", timeoutTicks = 200, skyAccess = true)
    public static void aBotsItemUseAndDamageAreDecided(GameTestHelper h) throws Exception {
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\n"
                    + "floor = \"builder\"\ndeny = [\"world.explosive\"]\n"));
            JsonObject spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestG62\",\"pos\":%s,\"gamemode\":\"survival\"}",
                    vec(h, 10.5, GROUND, 10.5))).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            Bot bot = gm.bots().find("GmTestG62");
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestG62\",\"actions\":[{\"wait\":150}],\"wait\":0}"));
            net.minecraft.core.BlockPos tnt = h.absolutePos(new net.minecraft.core.BlockPos(11, 2, 11));
            h.getLevel().setBlockAndUpdate(tnt, net.minecraft.world.level.block.Blocks.TNT.defaultBlockState());
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FLINT_AND_STEEL));
            String lit = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_BLOCK, h.getLevel(), tnt, null);
            check(lit != null && lit.contains("world.explosive"), "lighting TNT is an explosion this agent is denied: " + lit);
            check(bot.describe(0).toString().contains("can allow it"), "the inbox says who can allow it: " + bot.describe(0));
            // Fire set on stone spreads on its own, which undo cannot take back: an owner decides first (BotActs.useSpreads).
            String fire = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_BLOCK, h.getLevel(), tnt.below(), null);
            check(fire != null && fire.contains("an owner decides first"), "flint and steel on stone asks the owner: " + fire);
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_AXE));
            check(gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.USE_BLOCK, h.getLevel(), tnt.below(), null) == null,
                    "an axe on stone is a block change the builder holds");
            var named = h.spawn(Gt.PIG, new Vec3(12.5, GROUND, 10.5));
            named.setCustomName(net.minecraft.network.chat.Component.literal("Babe"));
            String shot = gm.bots().acts().damageRefusal(named, h.getLevel().damageSources().playerAttack(bot.player()));
            check(shot != null && shot.contains("others.harm"), "damage the bot deals to someone's mob is harm: " + shot);
            var plain = h.spawn(Gt.PIG, new Vec3(8.5, GROUND, 10.5));
            check(gm.bots().acts().damageRefusal(plain, h.getLevel().damageSources().playerAttack(bot.player())) == null, "an unnamed mob is play");
        } finally {
            gm.policies().set(before);
            leave(h, "GmTestG62");
        }
        h.succeed();
    }

    /**
     * A bot acts as a player does (undo reverts only what the GM's own operations recorded): the stone it mines and the
     * dirt it places through an agent's program open no change, so no undo takes them back, and its act's own call
     * change records nothing.
     */
    @GameTest(template = "floor", batch = "gm_bot_unjournaled", timeoutTicks = 400, skyAccess = true)
    public static void aBotsWorkIsNotJournaled(GameTestHelper h) {
        String name = "GmTestPlain";
        BlockPos stone = new BlockPos(12, GROUND + 1, 10), dirt = new BlockPos(12, GROUND, 10);
        h.setBlock(stone, Blocks.STONE);
        h.setBlock(dirt, Blocks.AIR);
        Bot bot = spawn(h, name, 10.5, 10.5, ",\"gamemode\":\"survival\"");
        bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        ua.zentix.almighty.GmServer gm = gm(h);
        CompletableFuture<JsonElement> mine = act(h, name,
                "[{\"look_at\":" + at(h, 12, GROUND + 1, 10) + "},{\"hold\":\"attack\"},{\"wait\":20},{\"release\":\"attack\"}]");
        AtomicReference<CompletableFuture<JsonElement>> place = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(mine))
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.AIR, stone);
                    bot.player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 4));
                    place.set(act(h, name, "[{\"look_at\":" + at(h, 12, GROUND - 1, 10) + "},{\"click\":\"use\"}]"));
                })
                .thenWaitUntil(() -> finished(place.get()))
                .thenExecute(() -> {
                    h.assertBlockPresent(Blocks.DIRT, dirt);
                    gm.ruleChanges().close();
                    var botChanges = gm.journal().list(1000, c -> c.get("method").getAsString().startsWith("bot "));
                    check(botChanges.isEmpty(), "a bot's work opens no change: " + botChanges);
                    // Nothing in the journal covers the mined or placed block: no undo can put the stone back or take
                    // the dirt away.
                    java.util.Set<Long> at = java.util.Set.of(h.absolutePos(stone).asLong(), h.absolutePos(dirt).asLong());
                    for (JsonElement c : gm.journal().list(1000, c -> true)) {
                        long id = c.getAsJsonObject().get("id").getAsLong();
                        ua.zentix.almighty.audit.JournalFiles.Records r;
                        try {
                            var blocks = h.getLevel().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
                            r = gm.journal().read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
                        } catch (java.io.IOException e) {
                            continue;
                        }
                        for (int i = 0; i < r.size(); i++) check(!at.contains(r.pos()[i]), "change " + id + " recorded the bot's block: " + c);
                    }
                })
                .thenExecute(() -> leave(h, name))
                .thenSucceed();
    }

    /**
     * A bot's placement is charged as a command placing that block is: with no blocks left in the hour's quota
     * (below the owner), the placement is refused and the inbox says why.
     */
    @GameTest(template = "floor", batch = "gm_bot_quota", timeoutTicks = 400)
    public static void aBotsPlacementIsChargedToTheQuota(GameTestHelper h) {
        BlockPos at = new BlockPos(12, GROUND, 10);
        h.setBlock(at, Blocks.AIR);
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        AtomicReference<CompletableFuture<JsonElement>> place = new AtomicReference<>();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[quotas]\nbuild_blocks = 0\n"));
            JsonObject spawned = gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestQuota\",\"pos\":%s,\"yaw\":-90,\"gamemode\":\"survival\"}",
                    vec(h, 10.5, GROUND, 10.5))).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            gm.bots().find("GmTestQuota").player().setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 1));
            place.set(gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestQuota\",\"actions\":%s,\"wait\":50}",
                    "[{\"look_at\":" + at(h, 12, GROUND - 1, 10) + "},{\"click\":\"use\"}]")));
        } catch (Exception e) {
            gm.policies().set(before);
            throw new GameTestAssertException("setup: " + e);
        }
        h.startSequence()
                .thenWaitUntil(() -> finished(place.get()))
                .thenExecute(() -> {
                    gm.policies().set(before);
                    h.assertBlockPresent(Blocks.AIR, at);
                    JsonObject state = now(call(h, "bot", params("{\"name\":\"GmTestQuota\"}"))).getAsJsonObject();
                    check(state.toString().contains("\"kind\":\"refused\""), "the inbox says why: " + state);
                })
                .thenExecute(() -> leave(h, "GmTestQuota"))
                .thenSucceed();
    }

    /**
     * One request's replace never cancels another player's program: Ann's long wait goes on, and Bob's replacing
     * program queues after it; Bob's replace does take back Bob's own earlier program.
     */
    @GameTest(template = "floor", batch = "gm_bot_replace_scope", timeoutTicks = 400)
    public static void aReplaceTakesBackOnlyItsOwnRequestersPrograms(GameTestHelper h) throws Exception {
        Bot bot = spawn(h, "GmTestShared", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        ua.zentix.almighty.GmServer gm = gm(h);
        ServerPlayer ann = GmGameTests.player(h, "g88-ann", java.util.UUID.randomUUID()), bob = GmGameTests.player(h, "g88-bob", java.util.UUID.randomUUID());
        var before = gm.policies().current();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ann.getUUID() + "\", \"" + bob.getUUID() + "\"]\n"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        try {
            String ta = GmDecideGameTests.ticket(h, gm, ann, "follow me"), tb = GmDecideGameTests.ticket(h, gm, bob, "come here");
            // As an agent with each player's ticket (the in-process caller has no requester).
            var agent = new ua.zentix.almighty.bridge.Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestShared\",\"actions\":[{\"wait\":300}],\"wait\":0,\"for\":\"%s\"}", ta));
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestShared\",\"actions\":[{\"wait\":300}],\"wait\":0,\"for\":\"%s\"}", tb));
            int both = now(call(h, "bot", params("{\"name\":\"GmTestShared\"}"))).getAsJsonObject().get("programs_queued").getAsInt();
            check(both == 2, "two programs before the replace: " + both);
            gm.dispatch().invoke(agent, "bot.act", params("{\"name\":\"GmTestShared\",\"actions\":[{\"wait\":5}],\"replace\":true,\"wait\":0,\"for\":\"%s\"}", tb));
            JsonObject state = now(call(h, "bot", params("{\"name\":\"GmTestShared\"}"))).getAsJsonObject();
            check(state.get("programs_queued").getAsInt() == 2, "Ann's program goes on, Bob's replaces only his own: " + state.get("last_program"));
        } finally {
            leave(h, "GmTestShared");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(ann);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /** The bot label is a default only the disguise row lifts: an emptied prefix of the marker team is back within a second. */
    @GameTest(template = "floor", batch = "gm_bot_label_kept", timeoutTicks = 200)
    public static void aBotsLabelComesBackAfterACommandStripsIt(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestLabel", 10.5, 10.5, "");
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "team modify almighty_bots prefix \"\"");
        h.startSequence()
                .thenExecuteAfter(25, () -> {
                    check(bot.player().getTeam() instanceof net.minecraft.world.scores.PlayerTeam marker && marker.getName().equals("almighty_bots")
                            && marker.getPlayerPrefix().getString().equals("[bot] "), "the marker is back: " + bot.player().getTeam());
                    check(bot.player().getDisplayName().getString().contains("[bot]"), "chat marks it again: " + bot.player().getDisplayName().getString());
                })
                .thenExecute(() -> leave(h, "GmTestLabel"))
                .thenSucceed();
    }

    /**
     * A marked bot keeps the team it was put in, also when it leaves and comes back; chat still marks it, once, and shows
     * the team's colour, and so does the tab list mark it. Out of that team it is back in the marker team within a second.
     */
    @GameTest(template = "floor", batch = "gm_bot_team_kept", timeoutTicks = 300)
    public static void aBotKeepsTheTeamItWasPutIn(GameTestHelper h) {
        Bot first = spawn(h, "GmTestTeam", 10.5, 10.5, "");
        var server = h.getLevel().getServer();
        var src = server.createCommandSourceStack().withSuppressedOutput();
        // Read before the change: a name cached at login must not lose the marker with the marker team.
        check(first.player().getDisplayName().getString().equals("[bot] GmTestTeam"), "marked at login: " + first.player().getDisplayName().getString());
        for (String c : new String[]{"team add gmbotred", "team modify gmbotred color red", "team join gmbotred GmTestTeam"}) {
            server.getCommands().performPrefixedCommand(src, c);
        }
        Runnable kept = () -> {
            ServerPlayer p = gm(h).bots().find("GmTestTeam").player();
            check(p.getTeam() != null && p.getTeam().getName().equals("gmbotred"), "still in the owner's team: " + p.getTeam());
            check(p.getDisplayName().getString().equals("[bot] GmTestTeam"), "chat marks it once: " + p.getDisplayName().getString());
            StringBuilder red = new StringBuilder();
            p.getDisplayName().getVisualOrderText().accept((i, style, c) -> {
                if (style.getColor() != null && style.getColor().serialize().equals("red")) red.appendCodePoint(c);
                return true;
            });
            check(red.toString().equals("GmTestTeam"), "the name, and only it, in the team's colour: " + red + " in " + p.getDisplayName());
            check(p.getTabListDisplayName() != null && p.getTabListDisplayName().getString().equals("[bot] GmTestTeam"), "tab: " + p.getTabListDisplayName());
        };
        h.startSequence()
                .thenExecuteAfter(25, kept)
                .thenExecute(() -> {
                    leave(h, "GmTestTeam");
                    spawn(h, "GmTestTeam", 10.5, 10.5, "");
                })
                .thenExecuteAfter(25, kept)
                .thenExecute(() -> server.getCommands().performPrefixedCommand(src, "team remove gmbotred"))
                .thenExecuteAfter(25, () -> {
                    ServerPlayer p = gm(h).bots().find("GmTestTeam").player();
                    check(p.getTeam() != null && p.getTeam().getName().equals("almighty_bots"), "no other team, so the marker's: " + p.getTeam());
                    check(p.getDisplayName().getString().equals("[bot] GmTestTeam"), "marked once again: " + p.getDisplayName().getString());
                })
                .thenExecute(() -> leave(h, "GmTestTeam"))
                .thenSucceed();
    }

    /** Chest: click opens the menu, Shift-transfer a slot to inventory, close; the inbox sees the screen. */
    @GameTest(template = "floor", batch = "gm_bot_menu", timeoutTicks = 200, skyAccess = true)
    public static void botUsesChest(GameTestHelper h) {
        BlockPos chest = new BlockPos(12, GROUND, 10);
        h.setBlock(chest, Blocks.CHEST);
        ChestBlockEntity be = Gt.blockEntity(h, chest, ChestBlockEntity.class);
        be.setItem(0, new ItemStack(Items.DIAMOND, 3));
        // A menu of items, as plugins and datapacks make them: what each does is written on it.
        ItemStack button = new ItemStack(Items.PAPER);
        button.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Warp home"));
        button.set(net.minecraft.core.component.DataComponents.LORE, new net.minecraft.world.item.component.ItemLore(
                java.util.List.of(net.minecraft.network.chat.Component.literal("costs 5 levels"))));
        be.setItem(1, button);
        Bot bot = spawn(h, "GmTestLooter", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        CompletableFuture<JsonElement> open = act(h, "GmTestLooter", "[{\"click\":\"use\",\"at\":" + at(h, 12, GROUND, 10) + "}]");
        AtomicReference<CompletableFuture<JsonElement>> take = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(open))
                .thenExecute(() -> {
                    check(bot.player().containerMenu instanceof ChestMenu, "opened: " + bot.player().containerMenu);
                    JsonObject state = bot.describe(0);
                    check(state.getAsJsonObject("menu").get("type").getAsString().equals("minecraft:generic_9x3"), "menu: " + state.get("menu"));
                    String paper = state.getAsJsonObject("menu").getAsJsonArray("items").get(1).toString();
                    check(paper.contains("\"name\":\"Warp home\"") && paper.contains("\"lore\":[\"costs 5 levels\"]") && paper.contains("\"untrusted\":[\"name\",\"lore\"]"), "a button's words: " + paper);
                    boolean screen = false;
                    for (JsonElement m : state.getAsJsonArray("inbox")) screen |= m.getAsJsonObject().get("kind").getAsString().equals("screen");
                    check(screen, "inbox missing screen: " + state.get("inbox"));
                    take.set(act(h, "GmTestLooter", "[{\"menu\":0,\"mode\":\"quick_move\"},{\"close\":true}]"));
                })
                .thenWaitUntil(() -> finished(take.get()))
                .thenExecute(() -> {
                    check(be.getItem(0).isEmpty(), "remaining in chest: " + be.getItem(0));
                    check(bot.player().getInventory().countItem(Items.DIAMOND) == 3, "bot diamonds: " + bot.player().getInventory().countItem(Items.DIAMOND));
                    check(bot.player().containerMenu == bot.player().inventoryMenu, "menu did not close");
                    leave(h, "GmTestLooter");
                })
                .thenSucceed();
    }

    /**
     * Chat as the bot (player chat in the feed), {@code /gm}, whisper to the bot in its inbox and as a GM event.
     * Cyrillic chat fixtures check Unicode delivery. One line a second does not add up to spam: 14 messages and 12 commands leave the bot online (vanilla disconnects at 11 at once).
     */
    @GameTest(template = "floor", batch = "gm_bot_chat", timeoutTicks = 900, skyAccess = true)
    public static void botChatsAndHearsWhispers(GameTestHelper h) {
        long after = feedEnd(h);
        Bot bot = spawn(h, "GmTestTalker", 10.5, 10.5, "");
        StringBuilder steps = new StringBuilder("[{\"chat\":\"привет всем\"},{\"chat\":\"/gm вижу пещеру\"}");
        for (int i = 1; i <= 12; i++) steps.append(",{\"wait\":20},{\"chat\":\"раз ").append(i).append("\"},{\"wait\":20},{\"chat\":\"/list\"}");
        CompletableFuture<JsonElement> talk = act(h, "GmTestTalker", steps.append("]").toString());
        h.startSequence()
                .thenWaitUntil(() -> finished(talk))
                .thenExecute(() -> new ScriptApi(h.getLevel().getServer(), true, d -> {}, () -> null).command("msg GmTestTalker тайное слово"))
                .thenIdle(2)
                .thenExecute(() -> {
                    check(hasEvent(h, after, "chat", "text", "привет всем"), "bot chat in the feed: " + events(h, after));
                    check(hasEvent(h, after, "gm", "text", "вижу пещеру"), "bot /gm in the feed: " + events(h, after));
                    // An agent's bot mints no ticket with its /gm (rights audit m9): no requester made by spawning bots.
                    boolean ownGm = false;
                    for (JsonElement e : events(h, after).getAsJsonArray("events")) {
                        JsonObject o = e.getAsJsonObject();
                        // This bot's own /gm: other tests' players' /gm lines carry tickets, rightly, while this runs (26.x).
                        boolean mine = o.has("player") && o.get("player").getAsString().equals("GmTestTalker");
                        if (mine && o.get("type").getAsString().equals("gm")) ownGm = true;
                        check(!(mine && o.get("type").getAsString().equals("gm") && o.has("ticket")), "a bot's /gm carries a ticket: " + o);
                    }
                    check(ownGm, "the bot's own /gm is in the feed: " + events(h, after));
                    check(hasEvent(h, after, "bot_chat", "text", "тайное слово"), "whisper to bot in the feed: " + events(h, after));
                    boolean whisper = false;
                    for (JsonElement m : bot.describe(0).getAsJsonArray("inbox")) {
                        JsonObject o = m.getAsJsonObject();
                        whisper |= o.get("kind").getAsString().equals("whisper") && o.get("text").getAsString().equals("тайное слово");
                    }
                    check(whisper, "bot inbox: " + bot.describe(0).get("inbox"));
                    check(bot.online() && hasEvent(h, after, "chat", "text", "раз 12"), "bot disconnected for spam: " + bot.describe(0).get("inbox"));
                    //? if >=26.3 {
                    /*// This server has no command limit: read what a dedicated one would compare with its own.
                    try {
                        Object counter = ua.zentix.almighty.platform.Reflect.field(net.minecraft.server.network.ServerGamePacketListenerImpl.class, "commandSpamThrottler").get(bot.player().connection);
                        int count = ua.zentix.almighty.platform.Reflect.field(net.minecraft.util.TickThrottler.class, "count").getInt(counter);
                        check(count <= 20, "commands a second apart add up: " + count);
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                    *///?}
                    leave(h, "GmTestTalker");
                })
                .thenSucceed();
    }

    /**
     * A bot is back after a start by a rule alone, no mind awake: on the server's start it spawns it where it left, with what it
     * carried, and hands it what the rule says to do.
     */
    @GameTest(template = "floor", batch = "gm_bot_back", timeoutTicks = 10_000, skyAccess = true)
    public static void aRuleBringsABotBackAfterAStart(GameTestHelper h) {
        ua.zentix.almighty.GmServer gm = gm(h);
        Bot first = spawn(h, "GmTestBack", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        first.player().getInventory().setItem(2, new ItemStack(Items.DIAMOND, 7));
        now(call(h, "rule.add", params("{\"name\":\"bots-back-test\",\"on\":\"server/restart\",\"then\":[{\"call\":{\"tool\":\"bot\",\"args\":{\"action\":\"spawn\",\"name\":\"GmTestBack\"}}},"
                + "{\"call\":{\"tool\":\"bot\",\"args\":{\"action\":\"act\",\"name\":\"GmTestBack\",\"actions\":[{\"slot\":2}],\"wait\":0}}}]}")));
        BlockPos stood = first.player().blockPosition();
        leave(h, "GmTestBack");
        // As the server says it has started.
        gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.GmServer.typed("start", new JsonObject()));
        h.startSequence()
                .thenWaitUntil(() -> {
                    Bot bot = gm.bots().find("GmTestBack");
                    // A rule's calls start on a thread of their own.
                    GmGameTests.inRealTime(bot != null && bot != first && bot.online(), "not back yet");
                    GmGameTests.inRealTime(bot.player().getMainHandItem().getCount() == 7, "has not begun yet");
                })
                .thenExecute(() -> {
                    ServerPlayer p = gm.bots().find("GmTestBack").player();
                    BlockPos at = p.blockPosition();
                    int diamonds = p.getInventory().getItem(2).getCount();
                    now(call(h, "rule.remove", params("{\"name\":\"bots-back-test\"}")));
                    leave(h, "GmTestBack");
                    check(at.equals(stood) && diamonds == 7, "back where it stood with what it had: " + at + " " + diamonds);
                })
                .thenSucceed();
    }

    /** Nobody waits for a bot to go to bed: one that is up is not among those who must sleep, one in a bed counts. */
    @GameTest(template = "floor", batch = "gm_bot_sleep", timeoutTicks = 100, skyAccess = true)
    public static void theNightDoesNotWaitForABot(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestAwake", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        ServerPlayer ann = GmGameTests.player(h, "sleeper", java.util.UUID.randomUUID());
        try {
            ann.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
            var night = new net.minecraft.server.players.SleepStatus();
            ann.setSleepingPos(ann.blockPosition());
            night.update(java.util.List.of(ann, bot.player()));
            check(night.sleepersNeeded(100) == 1 && night.areEnoughSleeping(100), "only she must sleep: " + night.sleepersNeeded(100));
            night.update(java.util.List.of(bot.player()));
            check(!night.areEnoughSleeping(0) && !night.areEnoughSleeping(100), "bots alone, all up, skip no night");
            bot.player().setSleepingPos(bot.player().blockPosition());
            night.update(java.util.List.of(ann, bot.player()));
            check(night.sleepersNeeded(100) == 2 && night.amountSleeping() == 2, "a bot in a bed counts: " + night.amountSleeping());
        } finally {
            h.getLevel().getServer().getPlayerList().remove(ann);
            leave(h, "GmTestAwake");
        }
        h.succeed();
    }

    /** Death: the bot respawns automatically (new entity in the same connection), then walks again. */
    @GameTest(template = "floor", batch = "gm_bot_life", timeoutTicks = 300, skyAccess = true)
    public static void botDiesAndRespawns(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestPhoenix", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        // Respawn on this test's floor, facing east along it: without a spawn point a player respawns at a random spot
        // in the world spawn's radius, outside the test, where whatever stands in front of it can stop the walk below.
        BlockPos home = h.absolutePos(new BlockPos(10, GROUND, 10));
        // 1.21.1 takes an angle; 26.x a rotation (yaw and pitch).
        //? if >=26.1 {
        /*String facing = "-90 0";
        *///?} else
        String facing = "-90";
        String spawnpoint = String.format(java.util.Locale.ROOT, "spawnpoint GmTestPhoenix %d %d %d %s", home.getX(), home.getY(), home.getZ(), facing);
        com.google.gson.JsonArray set = ua.zentix.almighty.act.CommandRunner.run(h.getLevel().getServer(), h.getLevel(), Vec3.atBottomCenterOf(home),
                null, java.util.List.of(spawnpoint), true).getAsJsonArray();
        check(set.get(0).getAsJsonObject().get("ok").getAsBoolean(), "/" + spawnpoint + ": " + set);
        ServerPlayer first = bot.player();
        Gt.hurt(first, first.damageSources().genericKill(), Float.MAX_VALUE);
        AtomicReference<CompletableFuture<JsonElement>> walk = new AtomicReference<>();
        AtomicReference<Vec3> start = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(bot.player() != first && bot.player().isAlive(), "not respawned yet"))
                .thenExecute(() -> {
                    check(bot.online(), "bot left after death");
                    // The bot's class controls vehicles; respawn (a new entity) must retain that class.
                    check(first instanceof BotPlayer && bot.player() instanceof BotPlayer, "bot class after respawn: " + bot.player().getClass().getName());
                    check(bot.player().blockPosition().closerThan(home, 2), "respawned away from its spawn point " + home + ": " + bot.player().position());
                    start.set(bot.player().position());
                    walk.set(act(h, "GmTestPhoenix", "[{\"hold\":\"forward\"},{\"wait\":10},{\"release\":\"forward\"}]"));
                })
                .thenWaitUntil(() -> finished(walk.get()))
                .thenExecute(() -> {
                    check(bot.player().position().distanceTo(start.get()) > 1.0, "not walking after respawn: from " + start.get()
                            + " to " + bot.player().position() + ", on ground " + bot.player().onGround() + ", " + bot.describe(0));
                    leave(h, "GmTestPhoenix");
                })
                .thenSucceed();
    }

    /**
     * Enter the Nether by command: the bot acknowledges the teleport like a client; otherwise the server would
     * keep it "changing dimension" (invulnerable) until acknowledgment.
     */
    @GameTest(template = "floor", batch = "gm_bot_dim", timeoutTicks = 200, skyAccess = true)
    public static void botFollowsDimensionChange(GameTestHelper h) {
        MinecraftServer server = h.getLevel().getServer();
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null) {
            h.succeed();
            return;
        }
        Bot bot = spawn(h, "GmTestTraveler", 10.5, 10.5, ",\"gamemode\":\"creative\"");
        new ScriptApi(server, true, d -> {}, () -> null).command("execute in minecraft:the_nether run tp GmTestTraveler 0 120 0");
        // The bot acknowledges teleport once the destination chunk is ready; background loading cannot keep up with GameTest ticks.
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) nether.getChunk(i, j);
        h.startSequence()
                .thenWaitUntil(() -> check(bot.player().level() == nether && !bot.player().isChangingDimension(), "still changing dimension"))
                .thenExecute(() -> leave(h, "GmTestTraveler"))
                .thenSucceed();
    }

    /**
     * Someone comes to the Nether and is gone again before the worker threads have written down the first of it: the next
     * one to come to that place still gets its chunks ({@code PlayerTicketTrackerMixin}), and lands on the roof. The block
     * it stood on in the Overworld, a chunk nobody has loaded here, is not read in its tick (#778), nor a neighbour of the
     * chunk it arrives in before that one is there.
     */
    @GameTest(template = "floor", batch = "gm_bot_next_there", timeoutTicks = 40000, skyAccess = true)
    public static void chunksComeForTheNextOneToo(GameTestHelper h) {
        ServerLevel nether = h.getLevel().getServer().getLevel(Level.NETHER);
        // The corner of a chunk: what the server reads round the one who arrives lies in four of them.
        BlockPos near = h.absolutePos(new BlockPos(8, 0, 8)).offset(0, 0, 4000);
        BlockPos at = new BlockPos(near.getX() & ~15, 0, near.getZ() & ~15);
        int cx = at.getX() >> 4, cz = at.getZ() >> 4, roof = 128;
        String go = "execute in minecraft:the_nether run tp %s " + at.getX() + " " + (roof + 20) + " " + at.getZ();
        Bot next = spawn(h, "GmTestNext", 10.5, 10.5, ",\"gamemode\":\"creative\"");
        spawn(h, "GmTestBrief", 12.5, 10.5, ",\"gamemode\":\"creative\"");
        ScriptApi console = new ScriptApi(nether.getServer(), true, d -> {}, () -> null);
        int[] waited = {0};
        h.startSequence().thenWaitUntil(() -> check(next.player().onGround() && next.player().mainSupportingBlockPos.isPresent(), "stands"))
                .thenExecute(() -> {
                    ServerChunkCache chunks = nether.getChunkSource();
                    for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) nether.getChunk(cx + x, cz + z);
                    whileWorkersAreBusy(() -> {
                        console.command(String.format(Locale.ROOT, go, "GmTestBrief"));
                        chunks.tick(() -> true, false);
                        leave(h, "GmTestBrief");
                        chunks.tick(() -> true, false);
                    });
                })
                // The workers write it down now. Too short a wait would only miss the fault, never fail the test.
                .thenWaitUntil(() -> GmGameTests.inRealTime(++waited[0] > 200 && nether.getChunkSource().getChunkNow(cx, cz) == null, "the place is still loaded"))
                .thenExecute(() -> {
                    ChunkLoads.reset();
                    console.command(String.format(Locale.ROOT, go, "GmTestNext"));
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(next.player().level() == nether && next.player().getY() < roof + 0.01, "no ground under it, at " + next.player().position()))
                .thenExecute(() -> {
                    leave(h, "GmTestNext");
                    ChunkLoads.none();
                })
                .thenSucceed();
    }

    /** Runs {@code work} on the server thread while every worker thread of the game is held. */
    private static void whileWorkersAreBusy(Runnable work) {
        CountDownLatch done = new CountDownLatch(1);
        try {
            holdWorkers(done);
            work.run();
        } finally {
            done.countDown();
        }
    }

    /** Every worker thread of the game is held from now until {@code done}: no chunk is loaded or made. */
    static void holdWorkers(CountDownLatch done) {
        int workers = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        CountDownLatch held = new CountDownLatch(workers);
        for (int i = 0; i < workers; i++) CompletableFuture.runAsync(() -> {
            held.countDown();
            try {
                // A test that fails meanwhile must not hold up the ones after it for good.
                done.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, Gt.workers());
        try {
            check(held.await(10, TimeUnit.SECONDS), "the workers are not free");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Riding: the bot gallops east on a horse (the server computes horse movement as the rider's client would)
     * and jumps: holding jump charges power; releasing jumps.
     */
    @GameTest(template = "floor", batch = "gm_bot_horse", timeoutTicks = 300, skyAccess = true)
    public static void botRidesHorse(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestRider", 10.5, 10.5, ",\"gamemode\":\"survival\"");
        Horse horse = h.spawn(Gt.HORSE, new Vec3(10.5, GROUND, 10.5));
        horse.setTamed(true);
        Gt.saddle(horse);
        horse.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.3);
        horse.getAttribute(Attributes.JUMP_STRENGTH).setBaseValue(0.7);
        horse.setYRot(-90);
        // 26.x: mounting turns the rider to the horse's view (AbstractHorse.addPassenger): its head as of last tick,
        // which a horse spawned this tick has not turned yet.
        //? if >=26.1
        /*horse.yHeadRotO = horse.yHeadRot = horse.getYRot();*/
        check(Gt.ride(bot.player(), horse), "did not mount the horse");
        Vec3 start = horse.position();
        CompletableFuture<JsonElement> ride = act(h, "GmTestRider", "[{\"hold\":\"forward\"},{\"wait\":20},{\"release\":\"all\"}]");
        AtomicReference<CompletableFuture<JsonElement>> jump = new AtomicReference<>();
        AtomicReference<Double> ground = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(ride))
                .thenExecute(() -> {
                    Vec3 d = horse.position().subtract(start);
                    check(d.x > 2.0 && Math.abs(d.z) < 1.0, "horse after 20 ticks: " + d);
                    check(bot.player().getVehicle() == horse, "bot dismounted");
                    JsonObject vehicle = bot.describe(0).getAsJsonObject("vehicle");
                    check(vehicle != null && vehicle.get("type").getAsString().equals("minecraft:horse") && vehicle.get("driver").getAsBoolean(),
                            "vehicle in bot state: " + vehicle);
                })
                .thenWaitUntil(() -> check(horse.onGround(), "horse is not on the ground"))
                .thenExecute(() -> {
                    ground.set(horse.getY());
                    jump.set(act(h, "GmTestRider", "[{\"hold\":\"jump\"},{\"wait\":10},{\"release\":\"jump\"}]"));
                })
                .thenWaitUntil(() -> check(horse.getY() - ground.get() > 1.0, "horse did not jump: height above ground " + (horse.getY() - ground.get())))
                .thenExecute(() -> {
                    check(bot.player().getVehicle() == horse, "bot dismounted during jump");
                    leave(h, "GmTestRider");
                })
                .thenSucceed();
    }

    /**
     * Boat: the bot rows east, reaching client speed after 60 ticks (0.4·(1 − 0.9⁶⁰) blocks per tick;
     * steering after the boat tick without drag correction would give 0.36), then turns left.
     */
    @GameTest(template = "field", batch = "gm_bot_boat", timeoutTicks = 400, skyAccess = true)
    public static void botRowsBoat(GameTestHelper h) {
        for (int x = 3; x <= 56; x++) {
            for (int z = 6; z <= 14; z++) {
                boolean shore = x == 3 || x == 56 || z == 6 || z == 14;
                h.setBlock(new BlockPos(x, GROUND, z), shore ? Blocks.STONE : Blocks.WATER);
            }
        }
        Bot bot = spawn(h, "GmTestRower", 8.5, 10.5, ",\"gamemode\":\"survival\"");
        Boat boat = h.spawn(Gt.BOAT, new Vec3(8.5, GROUND + 0.5, 10.5));
        boat.setYRot(-90);
        check(Gt.ride(bot.player(), boat), "did not board the boat");
        CompletableFuture<JsonElement> row = act(h, "GmTestRower", "[{\"hold\":\"forward\"},{\"wait\":60}]");
        AtomicReference<Vec3> at = new AtomicReference<>();
        AtomicReference<Float> yaw = new AtomicReference<>();
        AtomicReference<CompletableFuture<JsonElement>> turn = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(row))
                .thenExecute(() -> at.set(boat.position()))
                .thenExecuteAfter(1, () -> {
                    Vec3 d = boat.position().subtract(at.get());
                    double speed = d.horizontalDistance();
                    check(speed > 0.395 && speed < 0.401 && Math.abs(d.z) < 0.01, "boat per tick: " + d + ", speed " + speed + " (client: 0.3993)");
                    // Who asks what moves is told so, of the boat and of the bot in it.
                    JsonObject seen = now(call(h, "entities", params("{\"center\":[%d,%d,%d],\"radius\":4,\"where\":{\"speed\":{\"gt\":7}},\"fields\":[\"type\",\"speed\"]}",
                            boat.getBlockX(), boat.getBlockY(), boat.getBlockZ()))).getAsJsonObject();
                    check(seen.get("total").getAsInt() == 2, "boat and rower at eight blocks a second: " + seen);
                    yaw.set(boat.getYRot());
                    turn.set(act(h, "GmTestRower", "[{\"release\":\"forward\"},{\"hold\":\"left\"},{\"wait\":20},{\"release\":\"all\"}]"));
                })
                .thenWaitUntil(() -> finished(turn.get()))
                .thenExecute(() -> {
                    float turned = boat.getYRot() - yaw.get();
                    check(turned < -95 && turned > -140, "left turn over 20 ticks: " + turned + "° (client: about −121°)");
                    check(bot.player().getVehicle() == boat, "bot left the boat");
                    leave(h, "GmTestRower");
                })
                .thenSucceed();
    }

    // Immersive Aircraft (a node with its build, compat_ia): planes, airship, its client packet.
    //? if ia {
    /**
     * A bot that leaves while riding comes back in its vehicle (saved with its player data), as a player does: the
     * vehicle leaves with the bot and returns with it; it is never lost.
     */
    @GameTest(template = "floor", batch = "gm_bot_return", timeoutTicks = 200, skyAccess = true)
    public static void botReturnsInItsBoat(GameTestHelper h) {
        Bot bot = spawn(h, "GmTestReturner", 8.5, 10.5, ",\"gamemode\":\"survival\"");
        Boat boat = h.spawn(Gt.BOAT, new Vec3(8.5, GROUND + 0.5, 10.5));
        check(Gt.ride(bot.player(), boat), "did not board the boat");
        java.util.UUID first = boat.getUUID();
        h.startSequence()
                .thenExecuteAfter(2, () -> {
                    leave(h, "GmTestReturner");
                    check(boat.isRemoved(), "the boat stayed when its rider left");
                    // Without a position: the bot comes back where it was saved (a teleport would dismount it).
                    JsonObject r = now(call(h, "bot.spawn", params("{\"name\":\"GmTestReturner\",\"gamemode\":\"survival\"}"))).getAsJsonObject();
                    check(r.get("bot").getAsBoolean(), "bot.spawn: " + r);
                })
                .thenWaitUntil(() -> {
                    Bot back = gm(h).bots().find("GmTestReturner");
                    check(back != null && back.online(), "bot did not come back");
                    check(back.player().getVehicle() instanceof Boat b && b.getUUID().equals(first),
                            "came back without its boat: " + back.player().getVehicle());
                })
                .thenExecute(() -> leave(h, "GmTestReturner"))
                .thenSucceed();
    }

    /**
     * Immersive Aircraft plane: a creative bot (no fuel needed) raises throttle with jump, and the plane rolls
     * east; sneak lowers throttle and brakes; the IA dismount key dismounts on the ground.
     */
    @GameTest(template = "floor", batch = "gm_bot_plane", timeoutTicks = 400, skyAccess = true)
    public static void botFliesPlane(GameTestHelper h) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("immersive_aircraft", "biplane")).orElse(null);
        check(type != null, "GameTest run is missing Immersive Aircraft");
        Bot bot = spawn(h, "GmTestPilot", 8.5, 10.5, ",\"gamemode\":\"creative\"");
        Entity plane = h.spawn(type, new Vec3(8.5, GROUND, 10.5));
        plane.setYRot(-90);
        check(Gt.ride(bot.player(), plane) && plane.getControllingPassenger() == bot.player(), "did not board the plane as pilot");
        JsonObject vehicle = bot.describe(0).getAsJsonObject("vehicle");
        check(vehicle != null && vehicle.get("type").getAsString().equals("immersive_aircraft:biplane") && vehicle.get("driver").getAsBoolean()
                && vehicle.getAsJsonArray("keys").toString().contains("key.immersive_aircraft.dismount"), "vehicle in bot state: " + vehicle);
        Vec3 start = plane.position();
        CompletableFuture<JsonElement> fly = act(h, "GmTestPilot", "[{\"hold\":\"jump\"},{\"wait\":12},{\"release\":\"jump\"},{\"wait\":40}]");
        AtomicReference<CompletableFuture<JsonElement>> brake = new AtomicReference<>(), out = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(fly))
                .thenExecute(() -> {
                    Vec3 d = plane.position().subtract(start);
                    check(((EngineVehicle) plane).getEngineTarget() == 1.0F, "throttle: " + ((EngineVehicle) plane).getEngineTarget());
                    check(d.x > 4.0 && Math.abs(d.z) < 1.0, "plane takeoff roll: " + d + ", speed " + plane.getDeltaMovement());
                    brake.set(act(h, "GmTestPilot", "[{\"hold\":\"sneak\"},{\"wait\":12},{\"release\":\"all\"}]"));
                })
                .thenWaitUntil(() -> finished(brake.get()))
                .thenExecute(() -> check(((EngineVehicle) plane).getEngineTarget() == 0.0F && bot.player().getVehicle() == plane,
                        "after sneak: throttle " + ((EngineVehicle) plane).getEngineTarget() + ", in plane " + (bot.player().getVehicle() == plane)))
                .thenWaitUntil(() -> check(plane.onGround() && plane.getDeltaMovement().horizontalDistance() < 0.05, "plane is still rolling: " + plane.getDeltaMovement()))
                .thenExecute(() -> out.set(act(h, "GmTestPilot", "[{\"press\":\"key.immersive_aircraft.dismount\"}]")))
                .thenWaitUntil(() -> finished(out.get()))
                .thenExecute(() -> {
                    JsonObject r = GmGameTests.steps(out.get().join().getAsJsonObject()).get(0).getAsJsonObject();
                    check(r.get("result").getAsString().equals("dismounted") && !bot.player().isPassenger(), "dismount: " + r + ", in plane " + bot.player().isPassenger());
                    leave(h, "GmTestPilot");
                })
                .thenSucceed();
    }

    /**
     * Airborne dismount from an IA plane, like the client: the first press warns, the second dismounts; another
     * aircraft starts with a warning again (it is an aircraft property, not a bot property).
     */
    @GameTest(template = "field", batch = "gm_bot_plane_air", timeoutTicks = 100, skyAccess = true)
    public static void botLeavesPlaneInAir(GameTestHelper h) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("immersive_aircraft", "biplane")).orElse(null);
        check(type != null, "GameTest run is missing Immersive Aircraft");
        Bot bot = spawn(h, "GmTestJumper", 8.5, 10.5, ",\"gamemode\":\"creative\"");
        Entity first = h.spawn(type, new Vec3(8.5, GROUND + 8, 10.5));
        check(Gt.ride(bot.player(), first) && !first.onGround(), "did not board the airborne plane");
        CompletableFuture<JsonElement> twice = act(h, "GmTestJumper",
                "[{\"press\":\"key.immersive_aircraft.dismount\"},{\"press\":\"key.immersive_aircraft.dismount\"}]");
        AtomicReference<Entity> second = new AtomicReference<>();
        AtomicReference<CompletableFuture<JsonElement>> once = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> finished(twice))
                .thenExecute(() -> {
                    JsonArray results = GmGameTests.steps(twice.join().getAsJsonObject());
                    check(results.get(0).getAsJsonObject().get("result").getAsString().startsWith("in the air")
                            && results.get(1).getAsJsonObject().get("result").getAsString().equals("dismounted") && !bot.player().isPassenger(),
                            "two airborne presses: " + results + ", in plane " + bot.player().isPassenger());
                    second.set(h.spawn(type, new Vec3(20.5, GROUND + 8, 10.5)));
                    check(Gt.ride(bot.player(), second.get()) && !second.get().onGround(), "did not board the second airborne plane");
                    once.set(act(h, "GmTestJumper", "[{\"press\":\"key.immersive_aircraft.dismount\"}]"));
                })
                .thenWaitUntil(() -> finished(once.get()))
                .thenExecute(() -> {
                    JsonObject r = GmGameTests.steps(once.get().join().getAsJsonObject()).get(0).getAsJsonObject();
                    check(r.get("result").getAsString().startsWith("in the air") && bot.player().getVehicle() == second.get(),
                            "first press in another plane: " + r + ", in plane " + (bot.player().getVehicle() == second.get()));
                    leave(h, "GmTestJumper");
                })
                .thenSucceed();
    }

    /**
     * Long flight: the bot flies an IA airship 500 blocks west toward the platform. The world ticks entities only
     * in the bot's chunk (GameTest simulation distance is 0) and platform chunks retained by GameTest itself;
     * the airship starts 600 blocks east, and the bot remotely boards as pilot, like {@code ride}. Every tick the
     * bot stays seated, its chunks follow the airship, and the world ticks the airship in more than half the ticks.
     * Without seating after the pilot step, only the world airship tick would seat the bot, at the airship's
     * pre-step position in the previous chunk: on the first chunk crossing, the world would stop ticking the
     * airship, the bot would fall out of place, and the airship would fly away without it. Fly west: eastbound,
     * IA's float-computed rider position at large GameTest coordinates rounds across a chunk border before the
     * airship, so the test would pass accidentally even without seating.
     */
    @GameTest(template = "field", batch = "gm_bot_flight", timeoutTicks = 12000, skyAccess = true)
    public static void botStaysOnFlyingVehicle(GameTestHelper h) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("immersive_aircraft", "airship")).orElse(null);
        check(type != null, "GameTest run is missing Immersive Aircraft");
        ServerLevel level = h.getLevel();
        Bot bot = spawn(h, "GmTestCaptain", 8.5, 10.5, ",\"gamemode\":\"creative\"");
        // The test generates the airship path and surrounding bot chunks itself (GameTest view distance 2; entity ticking
        // needs two more ready chunks around it): background generation cannot keep up with GameTest ticks, so the world
        // would not tick the airship for a long time, and IA's engine spins up in the world tick. Platform x is 0..63, its chunks end at most at 79;
        // no platforms farther east yet (placed eastward and southward in order).
        ChunkPos path = Gt.chunk(h.absolutePos(new BlockPos(80, GROUND, 10)));
        int px = Mc.chunkX(path), pz = Mc.chunkZ(path);
        for (int x = px; x <= px + 40; x++) for (int z = pz - 4; z <= pz + 4; z++) level.getChunk(x, z);
        // The airship is centered in a chunk: IA seats the pilot half a block to the side; if the bot were in a neighboring chunk,
        // it would never world-tick the airship (and the engine would not spin up); climb first, then fly straight west.
        BlockPos base = h.absolutePos(BlockPos.ZERO), at = h.absolutePos(new BlockPos(680, GROUND, 10));
        Entity ship = h.spawn(type, new Vec3((at.getX() & ~15) + 8.5 - base.getX(), GROUND + 14, (at.getZ() & ~15) + 8.5 - base.getZ()));
        ship.setYRot(90);
        check(Gt.ride(bot.player(), ship) && ship.getControllingPassenger() == bot.player(), "did not board the airship as pilot");
        Vec3 start = ship.position();
        act(h, "GmTestCaptain", "[{\"hold\":\"jump\"},{\"hold\":\"forward\"},{\"wait\":300},{\"release\":\"jump\"},{\"wait\":6000}]");
        AtomicReference<String> broken = new AtomicReference<>();
        int[] outside = {0}, ticked = {0}, lastTick = {ship.tickCount}, ringMissing = {0};
        h.startSequence()
                // The bot is seated at tick end (pilot step).
                .thenIdle(1)
                .thenWaitUntil(() -> {
                    if (broken.get() == null) broken.set(offSeat(bot.player(), ship));
                    if (!Gt.forced(level, ship.chunkPosition())) {
                        outside[0]++;
                        if (ship.tickCount != lastTick[0]) ticked[0]++;
                    }
                    // Generated is not kept: nothing holds the path chunks generated above, so some unload during the
                    // ~2000-tick flight, and the world ticks the airship only with every chunk within 2 of it loaded. Their
                    // reload from disk runs in wall time while GameTest ticks run back to back (26.1.2 CI: 1575 ticks with a
                    // chunk within 2 missing, the airship ticked in under half). A real server's 50 ms ticks give the
                    // reload its time; here the test loads them again itself, as it generated them. Entity ticking still
                    // comes only from the bot's player ticket following the airship, which is what this tests.
                    int cx = Mc.chunkX(ship.chunkPosition()), cz = Mc.chunkZ(ship.chunkPosition());
                    for (int dx = -2; dx <= 2; dx++) {
                        for (int dz = -2; dz <= 2; dz++) {
                            if (level.getChunkSource().getChunkNow(cx + dx, cz + dz) == null) {
                                ringMissing[0]++;
                                level.getChunk(cx + dx, cz + dz);
                            }
                        }
                    }
                    lastTick[0] = ship.tickCount;
                    if (broken.get() == null) check(start.x - ship.getX() > 500, "airship traveled " + Math.round(start.x - ship.getX()) + " blocks");
                })
                .thenExecute(() -> {
                    check(broken.get() == null, broken.get());
                    LogUtils.getLogger().info("Almighty test: the world ticked the airship in {} of {} ticks outside the platforms; the test reloaded {} unloaded chunks within 2 of it",
                            ticked[0], outside[0], ringMissing[0]);
                    check(ticked[0] * 2 > outside[0], "world ticked the airship for " + ticked[0] + " ticks out of " + outside[0]);
                    leave(h, "GmTestCaptain");
                    ship.discard();
                })
                .thenSucceed();
    }

    /** Why the rider is misplaced: not riding, over 2 blocks from the vehicle, or its player-ticket chunks are not nearby; null means seated. */
    private static String offSeat(ServerPlayer p, Entity vehicle) {
        if (p.getVehicle() != vehicle) return "bot is not riding";
        double d = p.position().distanceTo(vehicle.position());
        if (d > 2.0) return String.format(Locale.ROOT, "bot is %.1f blocks from vehicle: %s, vehicle %s", d, p.position(), vehicle.position());
        ChunkPos tickets = p.getLastSectionPos().chunk(), at = vehicle.chunkPosition();
        if (tickets.getChessboardDistance(at) > 1) return "bot chunks " + tickets + " lagged behind vehicle " + at;
        return null;
    }

    /**
     * Client mod packet: the bot sends Immersive Aircraft dismount bytes like the IA client; the mod dismounts it
     * through its own handler. Unknown packets and trailing bytes are step errors.
     */
    @GameTest(template = "floor", batch = "gm_bot_payload", timeoutTicks = 200, skyAccess = true)
    public static void botSendsModPayload(GameTestHelper h) {
        EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(ResourceLocation.fromNamespaceAndPath("immersive_aircraft", "biplane")).orElse(null);
        check(type != null, "GameTest run is missing Immersive Aircraft");
        // Bytes as written by the IA client: serverbound packet codec, id supplied separately.
        RegistryFriendlyByteBuf buf = ua.zentix.almighty.platform.Platform.get().registryBuffer(Unpooled.buffer(), h.getLevel().registryAccess());
        ServerboundCustomPayloadPacket.STREAM_CODEC.encode(buf, new ServerboundCustomPayloadPacket(iaDismount()));
        String id = buf.readResourceLocation().toString();
        byte[] body = new byte[buf.readableBytes()];
        buf.readBytes(body);
        buf.release();
        String data = Base64.getEncoder().encodeToString(body);
        byte[] longer = Arrays.copyOf(body, body.length + 1);
        Bot bot = spawn(h, "GmTestCourier", 8.5, 10.5, ",\"gamemode\":\"creative\"");
        Entity plane = h.spawn(type, new Vec3(8.5, GROUND, 10.5));
        check(Gt.ride(bot.player(), plane), "did not board the plane");
        CompletableFuture<JsonElement> unknown = act(h, "GmTestCourier", "[{\"payload\":\"almighty:no_such_payload\",\"data\":\"\"}]");
        AtomicReference<CompletableFuture<JsonElement>> extra = new AtomicReference<>(), send = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(unknown.isDone(), "program is still running"))
                .thenExecute(() -> {
                    JsonObject r = unknown.join().getAsJsonObject();
                    check(r.get("state").getAsString().equals("failed") && r.get("error").getAsString().contains("no client packet"), "unknown packet: " + r);
                    extra.set(act(h, "GmTestCourier", "[{\"payload\":\"" + id + "\",\"data\":\"" + Base64.getEncoder().encodeToString(longer) + "\"}]"));
                })
                .thenWaitUntil(() -> check(extra.get().isDone(), "program is still running"))
                .thenExecute(() -> {
                    JsonObject r = extra.get().join().getAsJsonObject();
                    check(r.get("state").getAsString().equals("failed") && r.get("error").getAsString().contains("extra bytes"), "trailing byte: " + r);
                    check(bot.player().getVehicle() == plane, "packet with a trailing byte reached the mod");
                    send.set(act(h, "GmTestCourier", "[{\"payload\":\"" + id + "\",\"data\":\"" + data + "\"}]"));
                })
                .thenWaitUntil(() -> finished(send.get()))
                .thenWaitUntil(() -> check(!bot.player().isPassenger(), "mod did not dismount the bot from packet " + id))
                .thenExecute(() -> leave(h, "GmTestCourier"))
                .thenSucceed();
    }
    //?}

    //? if ia && >=26.1 {
    /*// IA 26.x messages are not payloads themselves: its NeoForge network handler wraps each one (createPayload), as its client does.
    private static net.minecraft.network.protocol.common.custom.CustomPacketPayload iaDismount() {
        Object message = new CommandMessage(CommandMessage.Key.DISMOUNT, Vec3.ZERO);
        try {
            Object handler = ua.zentix.almighty.platform.Reflect.field(immersive_aircraft.cobalt.network.NetworkHandler.class, "INSTANCE").get(null);
            return (net.minecraft.network.protocol.common.custom.CustomPacketPayload) ua.zentix.almighty.platform.Reflect
                    .method(handler.getClass(), "createPayload", immersive_aircraft.cobalt.network.Message.class).invoke(handler, message);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Immersive Aircraft payload: " + e, e);
        }
    }
    *///?} else if ia {
    private static net.minecraft.network.protocol.common.custom.CustomPacketPayload iaDismount() {
        return new CommandMessage(CommandMessage.Key.DISMOUNT, Vec3.ZERO);
    }
    //?}

    /**
     * Vision: distant crosshair hits a gold wall, zombie to the right in front of the wall is visible and in
     * frame, pig behind the wall is hidden; image center is gold, with a zombie box to the right.
     */
    @GameTest(template = "field", batch = "gm_see", timeoutTicks = 200, skyAccess = true)
    public static void botSeesWallAndMobs(GameTestHelper h) {
        // The picture is lit by the time of day and the weather, and both run through the whole GameTest run (26.x batch
        // order varies from run to run): take it at clear noon, sky brightness updated at once (rain and thunder fade
        // out over ticks, so their levels are cleared too).
        MinecraftServer server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "time set 6000");
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "weather clear");
        h.getLevel().setRainLevel(0);
        h.getLevel().setThunderLevel(0);
        h.getLevel().updateSkyBrightness();
        check(h.getLevel().getSkyDarken() == 0, "noon: sky darkening " + h.getLevel().getSkyDarken());
        for (int y = GROUND; y <= GROUND + 4; y++) for (int z = 4; z <= 16; z++) h.setBlock(new BlockPos(16, y, z), Blocks.GOLD_BLOCK);
        Zombie zombie = h.spawn(Gt.ZOMBIE, new Vec3(13.5, GROUND, 12.5));
        zombie.setNoAi(true);
        Pig pig = h.spawn(Gt.PIG, new Vec3(19.5, GROUND, 10.5));
        pig.setNoAi(true);
        spawn(h, "GmTestWatcher", 10.5, 10.5, ",\"gamemode\":\"creative\"");
        JsonObject quick = now(call(h, "see", params("{\"who\":\"GmTestWatcher\",\"image\":false}"))).getAsJsonObject();
        check(quick.getAsJsonObject("aim_far").get("block").getAsString().equals("minecraft:gold_block"), "far crosshair target: " + quick.get("aim_far"));
        boolean zombieSeen = false, pigHidden = false;
        for (JsonElement e : quick.getAsJsonArray("entities")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("uuid").getAsString().equals(zombie.getUUID().toString())) zombieSeen = o.get("visible").getAsBoolean() && o.get("in_view").getAsBoolean() && o.has("hostile");
            if (o.get("uuid").getAsString().equals(pig.getUUID().toString())) pigHidden = !o.get("visible").getAsBoolean();
        }
        check(zombieSeen, "zombie in front of wall is hidden: " + quick.get("entities"));
        check(pigHidden, "pig behind wall is visible: " + quick.get("entities"));
        // The picture is lit by the world's light: wait until the light engine has lit the air in front of the wall (26.x
        // places tests in freshly generated chunks, where light can lag the structure by a few ticks).
        BlockPos face = h.absolutePos(new BlockPos(15, GROUND + 2, 10));
        AtomicReference<CompletableFuture<JsonElement>> shot = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBrightness(net.minecraft.world.level.LightLayer.SKY, face) == 15,
                        "sky light in front of the wall: " + h.getLevel().getBrightness(net.minecraft.world.level.LightLayer.SKY, face)))
                .thenExecute(() -> shot.set(call(h, "see", params("{\"who\":\"GmTestWatcher\",\"width\":64,\"height\":36}"))))
                .thenWaitUntil(() -> eyeEnded(h))
                .thenExecute(() -> {
                    JsonObject r = settled(shot.get());
                    check(r.get("state").getAsString().equals("done"), "snapshot: " + r);
                    BufferedImage img = decode(r.get("png_base64").getAsString());
                    int k = r.getAsJsonObject("legend").get("pixels_per_cell").getAsInt();
                    int centre = img.getRGB(32 * k + k / 2, 18 * k + k / 2) & 0xFFFFFF;
                    check(yellow(centre), "center is not gold: " + Integer.toHexString(centre));
                    // Zombie three blocks ahead and two to the right: purple box in the frame's right half.
                    boolean purple = false;
                    for (int x = 36; x < 64 && !purple; x++) {
                        for (int y = 10; y < 36 && !purple; y++) {
                            int c = img.getRGB(x * k + k / 2, y * k + k / 2) & 0xFFFFFF;
                            purple = (c >> 16 & 255) > (c >> 8 & 255) + 30 && (c & 255) > (c >> 8 & 255) + 30;
                        }
                    }
                    check(purple, "missing zombie box on the right");
                    check(r.getAsJsonObject("legend").getAsJsonObject("seen").has("sounds"), "response is missing bot hearing");
                    leave(h, "GmTestWatcher");
                })
                .thenSucceed();
    }

    /** Eye snapshot in the job queue has finished. */
    private static void eyeEnded(GameTestHelper h) {
        for (JsonElement e : gm(h).jobs().describe()) {
            JsonObject job = e.getAsJsonObject();
            String state = job.get("state").getAsString();
            check(!job.get("kind").getAsString().equals("eye") || !(state.equals("waiting") || state.equals("running")), "snapshot is still running: " + job);
        }
    }

    private static boolean yellow(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        return r > b + 40 && g > b + 40;
    }

    private static BufferedImage decode(String base64) {
        try {
            return ImageIO.read(new ByteArrayInputStream(Base64.getDecoder().decode(base64)));
        } catch (IOException e) {
            throw new GameTestAssertException("cannot read PNG: " + e);
        }
    }

    /**
     * Login far from everyone: load the destination in the background before login (NeoForge teleportation would
     * load the destination chunk immediately); respond once the bot is there. A returning bot without {@code pos}
     * logs in at its saved position: acknowledge its login teleport only once the chunk is ready (acknowledgment
     * moves the player and would also load it immediately).
     */
    @GameTest(template = "floor", batch = "gm_bot_far", timeoutTicks = 6000, skyAccess = true)
    public static void botWaitsForFarChunks(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        Vec3 base = h.absoluteVec(new Vec3(10.5, GROUND + 20, 10.5));
        double x = base.x + 4000.5, y = base.y, z = base.z;
        int cx = Mth.floor(x) >> 4, cz = Mth.floor(z) >> 4;
        check(level.getChunkSource().getChunkNow(cx, cz) == null, "chunk was already loaded before the test");
        CompletableFuture<JsonElement> spawn = call(h, "bot.spawn", params("{\"name\":\"GmTestFar\",\"pos\":[%.1f,%.1f,%.1f],\"gamemode\":\"creative\"}", x, y, z));
        check(!spawn.isDone() && level.getChunkSource().getChunkNow(cx, cz) == null, "bot login loaded the chunk synchronously");
        // Background loading cannot keep up with GameTest (hundreds of ticks per second): the test loads chunks and ring immediately.
        h.startSequence()
                .thenIdle(5)
                .thenExecute(() -> {
                    check(!spawn.isDone(), "bot logged in before destination loading: " + (spawn.isDone() ? spawn.getNow(null) : ""));
                    for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) level.getChunk(cx + i, cz + j);
                })
                .thenWaitUntil(() -> check(spawn.isDone(), "login destination is loading"))
                .thenExecute(() -> {
                    JsonObject r = settled(spawn);
                    check(r.get("bot").getAsBoolean(), "login: " + r);
                    Bot bot = gm(h).bots().find("GmTestFar");
                    check(bot != null && bot.player().position().distanceTo(new Vec3(x, y, z)) < 0.01, "bot is not at login destination: " + (bot == null ? null : bot.player().position()));
                    leave(h, "GmTestFar");
                })
                // Login lease and player ticket removed: the chunk unloads.
                .thenWaitUntil(() -> check(level.getChunkSource().getChunkNow(cx, cz) == null, "chunk is still loaded"))
                .thenExecute(() -> {
                    JsonObject back = now(call(h, "bot.spawn", params("{\"name\":\"GmTestFar\"}"))).getAsJsonObject();
                    check(level.getChunkSource().getChunkNow(cx, cz) == null, "login at saved position loaded the chunk synchronously");
                    check(back.has("loading"), "bot is not awaiting destination loading: " + back);
                    for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) level.getChunk(cx + i, cz + j);
                })
                .thenWaitUntil(() -> check(!gm(h).bots().find("GmTestFar").describe(0).has("loading"), "login teleport was not acknowledged"))
                .thenExecute(() -> {
                    Bot bot = gm(h).bots().find("GmTestFar");
                    check(Math.abs(bot.player().getX() - x) < 0.01 && Math.abs(bot.player().getZ() - z) < 0.01, "returned to the wrong position: " + bot.player().position());
                    leave(h, "GmTestFar");
                })
                .thenSucceed();
    }

    /**
     * Player protection (principle 7: bots are labelled): a disguise is the row {@code almighty.bots.disguise},
     * the owner's alone by default. Below the owner (friends: the agent unasked is a member), a bot cannot take a
     * whitelisted player's name or skin or log in unmarked, and no join line speaks of it. The owner lifts the row in
     * {@code config/almighty/rights/}: the same spawn works, the bot keeps its own UUID, joining players are told, and a
     * real player with the bot's name logs in while the bot yields the name.
     */
    @GameTest(template = "floor", batch = "gm_bot_guard", timeoutTicks = 100, skyAccess = true)
    public static void disguiseIsARowSeenAtJoin(GameTestHelper h) throws Exception {
        MinecraftServer server = h.getLevel().getServer();
        ua.zentix.almighty.GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        java.nio.file.Path file = gm.rightsDir().resolve("gametest-disguise.json");
        GameProfile friend = new GameProfile(UUID.randomUUID(), "GmTestFriend");
        Gt.whitelist(server, friend, true);
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        ServerPlayer real = null, joiner = null;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\n"));
            ua.zentix.almighty.policy.Nodes.refresh(server);
            joiner = GmGameTests.player(h, "GmTestJoiner", UUID.randomUUID());
            check(ua.zentix.almighty.feed.LiftedNotices.line(gm, joiner) == null
                    || !ua.zentix.almighty.feed.LiftedNotices.line(gm, joiner).getString().contains("look like players"),
                    "no disguise line while the default holds");
            check(refusedAs(gm, agent, "{\"name\":\"GmTestFriend\"}"), "bot took a whitelisted player name");
            check(refusedAs(gm, agent, "{\"name\":\"GmTestGhost\",\"marker\":false}"), "bot logged in unmarked");
            // A server player skin's textures property (as Mojang services provide it): owner in profileName/profileId.
            String skin = Base64.getEncoder().encodeToString(("{\"profileId\":\"" + UndashedUuid.toString(Mc.id(friend))
                    + "\",\"profileName\":\"Someone\",\"textures\":{}}").getBytes(StandardCharsets.UTF_8));
            check(refusedAs(gm, agent, "{\"name\":\"GmTestGhost\",\"skin\":{\"value\":\"" + skin + "\"}}"), "bot took a whitelisted player skin");
            check(refused(h, "{\"name\":\"GmTestGhost\",\"skin\":{\"value\":\"не base64\"}}"), "unreadable skin property accepted");
            // The owner lifts the row for members.
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, "{\"defaults\": {\"bots.disguise\": \"member\"}}");
            ua.zentix.almighty.policy.rights.MethodDefaults.load(server.getResourceManager(), gm.rightsDir());
            net.minecraft.network.chat.Component line = ua.zentix.almighty.feed.LiftedNotices.line(gm, joiner);
            check(line != null && line.getString().contains("bots that look like players (member and up)"), "joining players are told: " + line);
            JsonObject r = now(gm.dispatch().invoke(agent, "bot.spawn", params("{\"name\":\"GmTestFriend\",\"pos\":%s,\"yaw\":-90}",
                    vec(h, 10.5, GROUND, 10.5)))).getAsJsonObject();
            check(r.get("bot").getAsBoolean(), "the lifted row lets a member's agent take the name: " + r);
            Bot bot = gm.bots().find("GmTestFriend");
            check(bot != null && bot.online(), "bot is missing from the list");
            check(!bot.player().getUUID().equals(Mc.id(friend)), "bot took a player UUID");
            // A real player with the same name logs in: the bot leaves.
            GameProfile profile = new GameProfile(UUID.randomUUID(), "GmTestFriend");
            CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
            real = new ServerPlayer(server, h.getLevel(), profile, cookie.clientInformation());
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            new EmbeddedChannel(connection);
            // Client with all server mods: mods send their packets on login (Immersive Aircraft).
            ua.zentix.almighty.platform.Platform.get().configureMockConnection(connection);
            server.getPlayerList().placeNewPlayer(connection, real, cookie);
            // 26.x: as the client's ServerboundPlayerLoadedPacket.
            //? if >=26.1
            /*real.connection.handleAcceptPlayerLoad(new net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket());*/
            check(gm.bots().find("GmTestFriend") == null && !bot.online(), "bot did not yield the name to a player");
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            ua.zentix.almighty.policy.rights.MethodDefaults.load(server.getResourceManager(), gm.rightsDir());
            gm.policies().set(before);
            Gt.whitelist(server, friend, false);
            if (real != null) server.getPlayerList().remove(real);
            if (joiner != null) server.getPlayerList().remove(joiner);
            leave(h, "GmTestFriend");
            leave(h, "GmTestGhost");
        }
        h.succeed();
    }

    /** Checks with one bot and one person on the server, in one tick. */
    private interface BotAndPerson {
        void check(MinecraftServer server, Bot bot, ServerPlayer person) throws Exception;
    }

    /**
     * Runs {@code beforeJoin} (person null) with a bot alone on the server, then {@code after} once a person has joined.
     * It waits for a tick with nobody else's mock player online: GameTest's server has exactly one player slot.
     */
    private static void withBotAndPerson(GameTestHelper h, String name, BotAndPerson beforeJoin, BotAndPerson after) {
        MinecraftServer server = h.getLevel().getServer();
        h.startSequence()
                .thenWaitUntil(() -> {
                    var others = BotPlayer.people(server.getPlayerList().getPlayers());
                    if (!others.isEmpty()) throw new GameTestAssertException("another test's player is online: " + others);
                })
                .thenExecute(() -> {
                    ServerPlayer person = null;
                    try {
                        Bot bot = spawn(h, name, 5.5, 5.5, "");
                        beforeJoin.check(server, bot, null);
                        person = GmGameTests.player(h, "GmTestPerson", UUID.randomUUID());
                        after.check(server, bot, person);
                    } catch (RuntimeException e) {
                        // A failed check fails this test; wrapped, it would stop the server.
                        throw e;
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    } finally {
                        if (person != null && server.getPlayerList().getPlayer(person.getUUID()) == person) server.getPlayerList().remove(person);
                        leave(h, name);
                    }
                })
                .thenSucceed();
    }

    /** A bot takes no player slot (docs/features/bots.md): a newcomer gets the only one, and a person in it still fills the server. */
    @GameTest(template = "floor", batch = "gm_bot_slots", timeoutTicks = 400, skyAccess = true)
    public static void aBotTakesNoPlayerSlot(GameTestHelper h) {
        GameProfile newcomer = new GameProfile(UUID.randomUUID(), "GmTestNewcomer");
        withBotAndPerson(h, "GmTestSlot", (server, bot, person) -> {
            check(server.getPlayerList().getMaxPlayers() == 1, "the test counts on one slot");
            check(Gt.loginRefusal(server, newcomer) == null, "a bot filled the server: " + Gt.loginRefusal(server, newcomer));
        }, (server, bot, person) -> check(Gt.loginRefusal(server, newcomer) != null, "a person must still fill the slot"));
    }

    /** A whitelist reload kicks unlisted people and no bot (docs/features/bots.md). */
    @GameTest(template = "floor", batch = "gm_bot_whitelist", timeoutTicks = 400, skyAccess = true)
    public static void aWhitelistReloadKeepsBots(GameTestHelper h) {
        withBotAndPerson(h, "GmTestListed", (server, bot, person) -> {}, (server, bot, person) -> {
            try {
                Gt.enforceWhitelist(server, true);
                Gt.kickUnlisted(server);
            } finally {
                Gt.enforceWhitelist(server, false);
            }
            check(bot.online(), "the whitelist kicked a bot");
            // The connection, not the player list: on 26.4 a kicked player leaves the list on the connection's next tick.
            check(!person.connection.isAcceptingMessages(), "an unlisted person must still be kicked");
        });
    }

    /** The server list counts and names people only (docs/features/bots.md). */
    @GameTest(template = "floor", batch = "gm_bot_server_list", timeoutTicks = 400, skyAccess = true)
    public static void theServerListShowsPeople(GameTestHelper h) {
        withBotAndPerson(h, "GmTestShown", (server, bot, person) -> {
            var listed = Gt.listed(server);
            check(listed.online() == 0 && listed.sample().isEmpty(), "a bot in the server list: " + listed);
        }, (server, bot, person) -> {
            var listed = Gt.listed(server);
            check(listed.online() == 1 && listed.sample().size() == 1, "one person in the server list: " + listed);
        });
    }

    /**
     * #654 (100 moving bots held the server thread until the watchdog stopped it): bot ticks stay within
     * {@code bots.ms_per_tick} whatever the bots do, and the ones left out take their turn on the next ticks. Each of
     * this test's four bots counts as 6 ms (a heavy bot without a heavy world; only these bots, so tests beside it keep
     * their bots' pace): the 10 ms budget then lets at most two of them tick per server
     * tick, and every one of them still gets its turns.
     */
    @GameTest(template = "floor", batch = "gm_bot_budget", timeoutTicks = 200, skyAccess = true)
    public static void botTicksStayWithinTheirBudget(GameTestHelper h) {
        String[] names = {"GmTestTurnA", "GmTestTurnB", "GmTestTurnC", "GmTestTurnD"};
        Bot[] bots = new Bot[names.length];
        for (int i = 0; i < names.length; i++) bots[i] = spawn(h, names[i], 4.5 + 2 * i, 4.5, "");
        java.util.Set<Bot> heavy = java.util.Set.of(bots);
        long[] start = new long[names.length];
        long[] last = {0};
        int ticks = 16;
        h.startSequence()
                .thenExecute(() -> {
                    gm(h).bots().testCost(b -> heavy.contains(b) ? 6_000_000L : 0);
                    for (int i = 0; i < bots.length; i++) start[i] = bots[i].ticks();
                    last[0] = Arrays.stream(bots).mapToLong(Bot::ticks).sum();
                })
                // One server tick (its bot turns at tick end) between each of these checks.
                .thenExecuteFor(ticks, () -> {
                    long sum = Arrays.stream(bots).mapToLong(Bot::ticks).sum();
                    check(sum - last[0] <= 2, "heavy bots ticked in one server tick: " + (sum - last[0]));
                    last[0] = sum;
                })
                .thenExecute(() -> {
                    gm(h).bots().testCost(null);
                    long sum = 0;
                    for (int i = 0; i < bots.length; i++) {
                        long got = bots[i].ticks() - start[i];
                        check(got >= 1, names[i] + " never got its turn in " + ticks + " ticks");
                        sum += got;
                    }
                    check(sum < 4L * ticks, "four heavy bots ran " + sum + " ticks in " + ticks + " server ticks");
                    for (String n : names) leave(h, n);
                })
                .thenSucceed();
    }

    /** Whether the agent's spawn is refused (at the gate or at the disguise row). */
    private static boolean refusedAs(ua.zentix.almighty.GmServer gm, ua.zentix.almighty.bridge.Caller caller, String json) {
        CompletableFuture<JsonElement> f;
        try {
            f = gm.dispatch().invoke(caller, "bot.spawn", params(json));
        } catch (RpcException e) {
            return e.status() == 403;
        }
        if (!f.isCompletedExceptionally()) return false;
        try {
            f.join();
        } catch (java.util.concurrent.CompletionException e) {
            return e.getCause() instanceof RpcException r && r.status() == 403;
        }
        return false;
    }

    private static boolean refused(GameTestHelper h, String json) {
        CompletableFuture<JsonElement> f;
        try {
            f = gm(h).dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "bot.spawn", params(json));
        } catch (RpcException e) {
            return true;
        }
        return f.isCompletedExceptionally();
    }
}
