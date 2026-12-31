package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.effect.Decide;

import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.xyz;

/**
 * Rights by effect: a request within the player's rights runs at
 * once at the role's level (no [Allow]), one beyond them is refused with the missing kind, an unclassified mod command
 * runs only at the player's own level, function lines are decided one by one, and what undo cannot restore asks the owner.
 * Each test sets the world to its profile and back to the tests' default.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmDecideGameTests {
    private GmDecideGameTests() {}

    static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The world on {@code profile} (world.toml), with friends, verified players and one owner. */
    static void byEffect(GameTestHelper h, GmServer gm, String profile, UUID owner) throws Exception {
        byEffect(h, gm, profile, owner, "");
    }

    /** As {@link #byEffect(GameTestHelper, GmServer, String, UUID)} with {@code extra} policy.toml lines (quotas). */
    static void byEffect(GameTestHelper h, GmServer gm, String profile, UUID owner, String extra) throws Exception {
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n" + extra));
        Files.createDirectories(gm.profiles().worldToml().getParent());
        Files.writeString(gm.profiles().worldToml(), "profile = \"" + profile + "\"\n");
        gm.profiles().refresh(h.getLevel().getServer().getResourceManager(), Long.MAX_VALUE / 2);
        check(gm.profile().name().equals(profile), "the world is on " + profile + ": " + gm.profile().name() + " " + gm.profiles().errors());
    }

    /** The world back on the tests' default profile ({@link GmGameTests#restoreProfile}) and {@code before}. */
    static void restore(GameTestHelper h, GmServer gm, Policy before) {
        GmGameTests.restoreProfile(h, gm);
        gm.policies().set(before);
    }

    static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.get("player").getAsString().equals(ua.zentix.almighty.platform.Mc.name(p.getGameProfile()))) {
                return o.get("ticket").getAsString();
            }
        }
        throw new GameTestAssertException("no /gm event of theirs for " + text);
    }

    static JsonObject commands(String ticket, String... commands) {
        JsonObject p = new JsonObject();
        JsonArray list = new JsonArray();
        for (String c : commands) list.add(c);
        p.add("commands", list);
        if (ticket != null) p.addProperty("for", ticket);
        return p;
    }

    /** The call's answer; a refusal or a question (202) is thrown as it would reach the agent. */
    static JsonElement run(GmServer gm, JsonObject p) throws RpcException {
        return run(gm, "command", p);
    }

    static JsonElement run(GmServer gm, String method, JsonObject p) throws RpcException {
        try {
            return gm.dispatch().invoke(GM, method, p).join();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
            throw e;
        }
    }

    static RpcException refused(GmServer gm, String method, JsonObject p) {
        try {
            JsonElement out = run(gm, method, p);
            throw new GameTestAssertException(method + " ran: " + p + " → " + out);
        } catch (RpcException e) {
            return e;
        }
    }

    static boolean allOk(JsonElement result) {
        for (JsonElement r : result.getAsJsonArray()) if (!r.getAsJsonObject().get("ok").getAsBoolean()) return false;
        return true;
    }

    private static void remove(GameTestHelper h, ServerPlayer... players) {
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    @GameTest(template = "floor", batch = "gm_decide_tp")
    public static void memberTpSelfAtOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex1", UUID.randomUUID());
        BlockPos to = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "take me there");
            // A member (level 0 by op): runs at the member's max_level 2 as their own source, no question.
            JsonElement out = run(gm, commands(t, "tp @s " + xyz(to)));
            check(allOk(out) && alex.blockPosition().equals(to), "teleported at once: " + out + " at " + alex.blockPosition());
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * #586: a command call's receipt facts and the memory's privacy label are kept by its change from the effects it was
     * decided on (EffectDecisions.record), and the memory's log reads the label: a gift to oneself is theirs alone.
     */
    @GameTest(template = "floor", batch = "gm_decide_facts")
    public static void aCallsFactsAndPrivacyAreKeptByItsChange(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-facts1", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "a shell please");
            JsonObject p = commands(t, "give @s minecraft:nautilus_shell 2");
            check(allOk(run(gm, p)), "ran");
            JsonObject latest = gm.journal().latestFor(alex.getUUID());
            check(latest != null, "a change for the player");
            long change = latest.get("id").getAsLong();
            var described = gm.effectDecisions().decided().facts(change);
            check(described != null, "facts kept by the change " + change);
            String facts = ua.zentix.almighty.policy.Facts.english(ua.zentix.almighty.policy.Facts.of("command", p, described));
            check(facts.equals("give 2 × minecraft:nautilus_shell to dc-facts1"), "the receipt's facts: " + facts);
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /** 29.11 R27/R41: data get asked twice; by effect it is a read and runs. */
    @GameTest(template = "floor", batch = "gm_decide_data")
    public static void dataGetUnasked(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex2", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "where did I die");
            JsonElement out = run(gm, commands(t, "data get entity @s Pos"));
            check(allOk(out), "read at once: " + out);
            // A block's data too (the floor is no block entity: the game says so, the call is not refused).
            check(run(gm, commands(t, "data get block " + xyz(h.absolutePos(new BlockPos(1, 1, 1))))).isJsonArray(), "data get block ran");
            // An effect on oneself runs at the member's level 2 on survival-friends.
            check(allOk(run(gm, commands(t, "effect give @s minecraft:speed 5"))), "by effect: level 2");
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /** 29.11 R28: spreadplayers on oneself was put to the player; by effect it is self.move. */
    @GameTest(template = "floor", batch = "gm_decide_spread")
    public static void spreadplayersSelfAtOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex3", UUID.randomUUID());
        BlockPos c = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "far from town");
            // Ran (not 202): whether vanilla finds a spot on the test floor is the game's answer.
            JsonElement out = run(gm, commands(t, "spreadplayers " + c.getX() + " " + c.getZ() + " 0 2 false dc-alex3"));
            check(out.isJsonArray(), "ran without a question: " + out);
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /** Builders and admins acting within their rights are never asked. */
    @GameTest(template = "floor", batch = "gm_decide_builder")
    public static void builderNotAskedForOwnRights(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID bid = UUID.randomUUID(), aid = UUID.randomUUID();
        ServerPlayer builder = player(h, "dc-builder", bid);
        ServerPlayer admin = player(h, "dc-admin", aid);
        ServerPlayer bob = player(h, "dc-bob4", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            gm.roles().set(bid, "dc-builder", Role.BUILDER, null, Role.OWNER, "test");
            gm.roles().set(aid, "dc-admin", Role.ADMIN, null, Role.OWNER, "test");
            String t = ticket(h, gm, builder, "speed and diamonds");
            check(allOk(run(gm, commands(t, "effect give @s minecraft:speed 30", "give @s minecraft:diamond 3", "gamemode creative @s"))),
                    "builder's own things at once");
            check(builder.getInventory().countItem(Items.DIAMOND) == 3, "diamonds given");
            String ta = ticket(h, gm, admin, "clear Bob's inventory");
            bob.getInventory().add(new net.minecraft.world.item.ItemStack(Items.DIRT, 5));
            check(allOk(run(gm, commands(ta, "clear dc-bob4"))) && bob.getInventory().countItem(Items.DIRT) == 0, "an admin's others.take at once");
        } finally {
            gm.roles().set(bid, "dc-builder", null, null, Role.OWNER, "test");
            gm.roles().set(aid, "dc-admin", null, null, Role.OWNER, "test");
            restore(h, gm, before);
            remove(h, builder, admin, bob);
        }
        h.succeed();
    }

    /** 29.11: "give Bob" asked the requester; by effect a gift to a friend is others.give, which friends hold. */
    @GameTest(template = "floor", batch = "gm_decide_gift")
    public static void giveBobRuns(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex5", UUID.randomUUID());
        ServerPlayer bob = player(h, "dc-bob5", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "give Bob bread");
            check(allOk(run(gm, commands(t, "give dc-bob5 minecraft:bread 2"))), "gift at once");
            check(bob.getInventory().countItem(Items.BREAD) == 2, "Bob has bread");
        } finally {
            restore(h, gm, before);
            remove(h, alex, bob);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_decide_kill")
    public static void killBobFollowsRights(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID aid = UUID.randomUUID();
        ServerPlayer alex = player(h, "dc-alex6", UUID.randomUUID());
        ServerPlayer admin = player(h, "dc-admin6", aid);
        ServerPlayer bob = player(h, "dc-bob6", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "kill Bob");
            RpcException no = refused(gm, "command", commands(t, "kill dc-bob6"));
            check(no.status() == 403 && no.getMessage().contains("others.harm"), "a member may not: " + no.getMessage());
            // F10's fields: what is missing in plain words, who could allow it, one sentence to relay.
            check(no.details().get("missing").getAsString().contains("hurt or kill") && no.details().has("who_can_allow")
                    && no.details().has("plain") && no.details().get("layer").getAsString().equals("allowance"), "refusal fields: " + no.details());
            check(bob.isAlive(), "Bob alive");
            gm.roles().set(aid, "dc-admin6", Role.ADMIN, null, Role.OWNER, "test");
            String ta = ticket(h, gm, admin, "kill Bob");
            // An admin holds the kind, but a kill undo cannot bring back is the owner's to decide first, and no owner is online.
            RpcException ask = refused(gm, "command", commands(ta, "kill dc-bob6"));
            check(ask.status() == 403 && ask.details().get("layer").getAsString().equals(Decide.UNRESTORABLE)
                    && ask.details().get("not_online").getAsBoolean(), "an admin's kill waits for the owner: " + ask.getMessage() + " " + ask.details());
            check(bob.isAlive(), "Bob alive");
        } finally {
            gm.roles().set(aid, "dc-admin6", null, null, Role.OWNER, "test");
            restore(h, gm, before);
            remove(h, alex, admin, bob);
        }
        h.succeed();
    }

    /** An unclassified mod command at level 2 is not raised for a member (level 0 by op): refused with the level. */
    @GameTest(template = "floor", batch = "gm_decide_mod")
    public static void modCommandNotRaised(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Gt.command(h.getLevel().getServer(), Commands.literal("zzdecidetestadmin")
                .requires(ua.zentix.almighty.platform.CommandTree.level(2)).executes(c -> 1));
        ServerPlayer alex = player(h, "dc-alex7", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "use the mod");
            RpcException e = refused(gm, "command", commands(t, "zzdecidetestadmin"));
            check(e.status() == 403 && e.getMessage().contains("own level"), "a mod command is not raised: " + e.getMessage());
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /** Decided and run in one server-thread task: nothing can change between the check and the run. */
    @GameTest(template = "floor", batch = "gm_decide_tick")
    public static void checkAndRunSameTick(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex8", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "speed please");
            int tick = h.getLevel().getServer().getTickCount();
            run(gm, commands(t, "effect give @s minecraft:speed 5"));
            check(gm.effectDecisions().decidedAt() == tick && h.getLevel().getServer().getTickCount() == tick, "decided at " + gm.effectDecisions().decidedAt() + ", ran at " + tick);
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /** Function lines below the owner are decided one by one: the first runs, the second is refused, the rest wait. */
    @GameTest(template = "floor", batch = "gm_decide_function")
    public static void functionLinesDecidedPerLine(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex9", UUID.randomUUID());
        ServerPlayer bob = player(h, "dc-bob9", UUID.randomUUID());
        BlockPos to = h.absolutePos(new BlockPos(2, 2, 4));
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            String t = ticket(h, gm, alex, "a little function");
            JsonObject p = new JsonObject();
            JsonArray lines = new JsonArray();
            lines.add("tp @s " + xyz(to));
            lines.add("kill dc-bob9");
            lines.add("give @s minecraft:diamond 1");
            p.add("lines", lines);
            p.addProperty("for", t);
            // Line 1 ran, line 2 is refused and stops the rest: the call answers with what ran (its receipt and [Undo]
            // cover line 1; a retry under the same key does not run it again).
            JsonObject out = run(gm, "function", p).getAsJsonObject();
            check(!out.get("ok").getAsBoolean() && out.getAsJsonObject("stopped").get("status").getAsInt() == 403
                    && out.getAsJsonObject("stopped").get("error").getAsString().contains("others.harm")
                    && out.getAsJsonObject("stopped").get("ran_lines").getAsInt() == 1, "line 2 refused: " + out);
            check(alex.blockPosition().equals(to), "line 1 ran: " + alex.blockPosition());
            check(bob.isAlive() && alex.getInventory().countItem(Items.DIAMOND) == 0, "lines 2 and 3 did not");
            // A refused first line is the call's refusal.
            JsonObject first = new JsonObject();
            JsonArray one = new JsonArray();
            one.add("kill dc-bob9");
            first.add("lines", one);
            first.addProperty("for", t);
            check(refused(gm, "function", first).status() == 403, "a refused first line refuses the call");
        } finally {
            restore(h, gm, before);
            remove(h, alex, bob);
        }
        h.succeed();
    }

    /**
     * {@code return} ends a function as in vanilla, the owner's and one below: what it returns is the answer's, a {@code
     * return} not reached ends nothing, and one that runs a command that finds nothing returns a failure. The owner's runs whole in its call and is read whole before.
     */
    @GameTest(template = "floor", batch = "gm_decide_function_return")
    public static void aReachedReturnEndsAFunction(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer art = player(h, "dc-ret-owner", owner), alex = player(h, "dc-ret", UUID.randomUUID());
        BlockPos moved = h.absolutePos(new BlockPos(7, 2, 7));
        try {
            byEffect(h, gm, "survival-friends", owner);
            for (ServerPlayer who : new ServerPlayer[] {art, alex}) {
                String t = ticket(h, gm, who, "a function that returns"), at = who.getName().getString() + ": ";
                String tp = "tp @s " + xyz(h.absolutePos(new BlockPos(2, 2, 2))), not = "tp @s " + xyz(h.absolutePos(new BlockPos(5, 2, 5)));
                JsonObject out = returns(gm, t, tp, "execute if entity @e[type=minecraft:wither,name=nobody] run return 3", "return 7", not);
                check(out.get("ok").getAsBoolean() && out.getAsJsonArray("results").size() == 3 && out.getAsJsonObject("returned").get("result").getAsInt() == 7
                        && out.getAsJsonObject("returned").get("ran_lines").getAsInt() == 3 && !out.has("stopped"), at + "return 7: " + out);
                check(who.blockPosition().equals(h.absolutePos(new BlockPos(2, 2, 2))), at + "the line after it did not run: " + who.blockPosition());
                out = returns(gm, t, "return run " + tp, not);
                check(out.getAsJsonObject("returned").get("result").getAsInt() == 1 && out.getAsJsonArray("results").size() == 1, at + "return run: " + out);
                out = returns(gm, t, "execute if entity @s run return run execute if entity @e[type=minecraft:wither,name=nobody]", not);
                check(!out.get("ok").getAsBoolean() && !out.getAsJsonObject("returned").get("ok").getAsBoolean(), at + "a return that finds nothing fails: " + out);
                out = returns(gm, t, "return fail", not);
                check(!out.get("ok").getAsBoolean() && out.getAsJsonArray("results").size() == 1, at + "return fail: " + out);
                check(!returns(gm, t, tp, tp).has("returned"), at + "no return, no such field");
            }
            String t = ticket(h, gm, art, "a long function");
            String[] many = new String[2000];
            java.util.Arrays.fill(many, "execute if entity @s");
            check(returns(gm, t, many).getAsJsonArray("results").size() == many.length, "the owner's runs whole in its call");
            JsonObject broken = GmGameTests.params("{\"lines\":[\"tp @s %s\",\"setblok ~ ~ ~ stone\"],\"for\":\"%s\"}", xyz(h.absolutePos(new BlockPos(6, 2, 6))), t);
            check(refused(gm, "function", broken).status() == 400 && !art.blockPosition().equals(h.absolutePos(new BlockPos(6, 2, 6))), "a line that does not parse: none runs");
            // A macro's value runs as it was checked.
            JsonObject macro = GmGameTests.params("{\"lines\":[\"$give @s minecraft:stone $(n)\"],\"args\":{\"n\":5.0},\"for\":\"%s\"}", t);
            check(run(gm, "function", macro).getAsJsonObject().get("ok").getAsBoolean() && art.getInventory().countItem(Items.STONE) == 5, "5.0 is 5");
            // A line that forks and fails in its last branch did what the others did: it says so, and its change is not wholly undoable.
            BlockPos one = h.absolutePos(new BlockPos(1, 2, 7)), two = h.absolutePos(new BlockPos(3, 2, 7));
            String cow = "{NoAI:1b,Tags:[\"dc-ret-cow\"]}";
            returns(gm, t, "summon cow " + xyz(one) + " " + cow, "summon cow " + xyz(two) + " " + cow.replace("NoAI", "Invulnerable:1b,NoAI"));
            String block = "setblock " + xyz(h.absolutePos(new BlockPos(1, 2, 5))) + " minecraft:";
            JsonObject forked = returns(gm, t, block + "stone", "execute positioned " + xyz(one) + " as @e[tag=dc-ret-cow,sort=nearest] run damage @s 1").getAsJsonArray("results").get(1).getAsJsonObject();
            check(!forked.get("ok").getAsBoolean() && forked.has("partly") && !forked.get("undoable").getAsString().equals("journal"), "one cow was hurt: " + forked);
            JsonObject change = gm.journal().list(1, e -> e.get("method").getAsString().equals("function")).get(0).getAsJsonObject();
            check(change.has("undo") && change.get("undo").getAsString().equals("partial"), "its undo is partial: " + change);
            // So did one that changed a setting for its first target, which the second found changed: the undo puts it back.
            var server = h.getLevel().getServer();
            String was = ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty"), other = was.equals("hard") ? "easy" : "hard";
            forked = returns(gm, t, "execute as @e[tag=dc-ret-cow] run difficulty " + other).getAsJsonArray("results").get(0).getAsJsonObject();
            check(forked.has("partly") && forked.has("global"), "the setting changed: " + forked);
            change = gm.journal().list(1, e -> e.get("method").getAsString().equals("function")).get(0).getAsJsonObject();
            gm.undo().revert(change.get("id").getAsLong(), null, new JsonObject(), 0);
            check(ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty").equals(was), "and is back: " + change);
            returns(gm, t, block + "dirt", "execute positioned " + xyz(one) + " summon minecraft:pig run return fail");
            change = gm.journal().list(1, e -> e.get("method").getAsString().equals("function")).get(0).getAsJsonObject();
            check(change.has("undo") && change.get("undo").getAsString().equals("partial"), "the pig stays, and its change says so: " + change);
            returns(gm, t, "kill @e[tag=dc-ret-cow]", "execute positioned " + xyz(one) + " run kill @e[type=minecraft:pig,distance=..3]");
            // A line moved by execute is recorded like any other.
            returns(gm, t, "tp @s " + xyz(moved), "execute at @s run setblock ~ ~3 ~ minecraft:gold_block");
            check(h.getLevel().getBlockState(moved.above(3)).is(net.minecraft.world.level.block.Blocks.GOLD_BLOCK), "it wrote");
            JsonObject wrote = gm.journal().list(1, e -> e.get("method").getAsString().equals("function")).get(0).getAsJsonObject();
            gm.undo().revert(wrote.get("id").getAsLong(), null, new JsonObject(), 0);
        } finally {
            restore(h, gm, before);
            remove(h, art, alex);
        }
        // The undo writes its blocks over the next ticks.
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(moved.above(3)).isAir(), "the line moved by execute is undone"))
                .thenSucceed();
    }

    private static JsonObject returns(GmServer gm, String ticket, String... lines) throws Exception {
        JsonObject p = new JsonObject();
        JsonArray list = new JsonArray();
        for (String line : lines) list.add(line);
        p.add("lines", list);
        p.addProperty("for", ticket);
        return run(gm, "function", p).getAsJsonObject();
    }

    /**
     * The owner's own {@code [safety] confirm_first} still asks the requester by effect: the only requester
     * question left, keyed by effect kinds or command names; and the gate's reading of the profile is the one the
     * call runs with.
     */
    @GameTest(template = "floor", batch = "gm_decide_confirm_first")
    public static void ownersConfirmFirstStillAsks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer alex = player(h, "dc-alex11", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", owner);
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner
                    + "\"]\n[safety]\nconfirm_first = [\"world.shared\", \"self.move\", \"blocks\"]"));
            String t = ticket(h, gm, alex, "make it day");
            RpcException asked = refused(gm, "command", commands(t, "time set day"));
            check(asked.status() == 202, "confirm_first asks the requester: " + asked.getMessage());
            // Keyed by effect kinds too: the requester's own teleport is self.move, wherever the command comes from.
            RpcException move = refused(gm, "command", commands(t, "tp @s ~ ~5 ~"));
            check(move.status() == 202, "a listed effect kind asks: " + move.getMessage());
            // A fill is blocks: the question says the requester can undo it (the effects say it is block writes only).
            BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
            RpcException fill = refused(gm, "command", commands(t, "fill " + xyz(at) + " " + xyz(at) + " stone"));
            check(fill.status() == 202, "blocks listed: asked: " + fill.getMessage());
            boolean revertible = false;
            for (var p : gm.decisions().confirmations().waiting()) {
                if (alex.getUUID().equals(p.requester) && p.text.contains("/fill ")) revertible = p.undo == ua.zentix.almighty.policy.Confirmations.Undo.REVERTIBLE;
            }
            check(revertible, "the fill's question says it can be undone");
            // Not listed: runs at once (an effect on oneself: self.state).
            check(allOk(run(gm, commands(t, "effect give @s minecraft:speed 5"))), "an effect on oneself runs at once");
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * {@code [safety] ask_admin} by effect kind on a profile, the one admin-ask outcome: a member's call of a listed
     * kind they lack waits for an admin (202); one of a kind not listed is refused as before.
     */
    @GameTest(template = "floor", batch = "gm_decide_ask_admin")
    public static void askAdminByKindOnAProfile(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex12", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[safety]\nask_admin = [\"world.rules\"]");
            String t = ticket(h, gm, alex, "make it hard");
            RpcException asked = refused(gm, "command", commands(t, "difficulty hard"));
            check(asked.status() == 202 && asked.getMessage().contains("admin"), "a listed kind waits for an admin: " + asked.getMessage());
            String t2 = ticket(h, gm, alex, "make me op");
            RpcException refused = refused(gm, "command", commands(t2, "op dc-alex12"));
            check(refused.status() == 403, "a kind not listed is refused: " + refused.getMessage());
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * Principle 5: a member's act undo cannot restore on another player (a spawn point set for them) asks
     * the owner online, once, and nothing runs; so does lava they pour (its flow is not undoable), and a build placing
     * lava is refused until an owner decides; the owner's own request runs; a cow killed (not brought back, but no one's)
     * runs without a question; with no owner online it is refused, saying who can allow it and that they are not online;
     * minigames lifts the row.
     */
    @GameTest(template = "floor", batch = "gm_decide_unrestorable")
    public static void whatUndoCannotRestoreAsksTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "dc-p5owner", owner);
        ServerPlayer alex = player(h, "dc-p5alex", UUID.randomUUID());
        ServerPlayer bob = player(h, "dc-p5bob", UUID.randomUUID());
        BlockPos cow = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            byEffect(h, gm, "survival-friends", owner);
            String t = ticket(h, gm, alex, "set bob's spawn here");
            RpcException asked = refused(gm, "command", commands(t, "spawnpoint dc-p5bob"));
            check(asked.status() == 202 && asked.getMessage().contains("dc-p5owner"), "the owner online is asked: " + asked.getMessage());
            // Lava a member pours flows on later ticks, outside the change: undo cannot take it back, so the owner is asked.
            RpcException lava = refused(gm, "command", commands(ticket(h, gm, alex, "pour lava"), "setblock " + xyz(cow.west(2)) + " minecraft:lava"));
            check(lava.status() == 202 && lava.getMessage().contains("dc-p5owner"), "poured lava asks the owner: " + lava.getMessage());
            // A build placing lava is the same act: an owner decides first (the event of a job cannot wait, so it is refused, saying so).
            if (!gm.claims().active()) {
                RpcException built = refused(gm, "build", build(ticket(h, gm, alex, "a lava pool"), cow.west(3), "minecraft:lava"));
                check(built.status() == 403 && built.getMessage().contains("an owner decides first"), "a lava build asks the owner: " + built.getMessage());
            }
            // A mob of the world's runs at once: a cow killed is not brought back (undoable none), but it is no one's.
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                    "summon minecraft:cow " + xyz(cow) + " {NoAI:1b,Tags:[\"p5cow\"]}");
            check(allOk(run(gm, commands(ticket(h, gm, alex, "kill the cow"), "kill @e[type=cow,tag=p5cow]"))), "a cow's kill runs without a question");
            // The owner's own request: the owner asking is the permission.
            check(allOk(run(gm, commands(ticket(h, gm, artem, "set bob's spawn"), "spawnpoint dc-p5bob"))), "the owner's own request runs");
            // Also through an agent whose ceiling is below the owner (the role is capped, the requester is still the owner).
            byEffect(h, gm, "survival-friends", owner, "[agents.gm]\nceiling = \"admin\"");
            check(allOk(run(gm, commands(ticket(h, gm, artem, "set bob's spawn"), "spawnpoint dc-p5bob"))), "the owner's own request through an admin-ceiling agent runs");
            byEffect(h, gm, "survival-friends", owner);
            // No owner online: refused, saying who can allow it and that they are not online.
            server.getPlayerList().remove(artem);
            ua.zentix.almighty.policy.Nodes.refresh(server);
            RpcException away = refused(gm, "command", commands(ticket(h, gm, alex, "set bob's spawn again"), "spawnpoint dc-p5bob ~ ~1 ~"));
            check(away.status() == 403 && away.details().has("who_can_allow") && away.details().get("not_online").getAsBoolean()
                    && away.details().get("plain").getAsString().contains("not online"), "no owner online: " + away.getMessage() + " " + away.details());
            // Minigames lifts the row.
            byEffect(h, gm, "minigames", owner);
            check(allOk(run(gm, commands(ticket(h, gm, alex, "set bob's spawn"), "spawnpoint dc-p5bob"))), "minigames lifts it");
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "kill @e[type=cow,tag=p5cow]");
            restore(h, gm, before);
            remove(h, artem, alex, bob);
        }
        h.succeed();
    }

    /**
     * What runs on while a setting stands is not undone with it: at another tick rate, or none, hunger, mobs and crops are everybody's, and
     * whoever first joins meanwhile keeps the default game mode. So below the owner these ask the owner, a rule may not hold them, and an
     * undo of the owner's own still sets the setting back.
     */
    @GameTest(template = "floor", batch = "gm_decide_runs_on")
    public static void whatRunsOnWhileASettingStandsAsksTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "dc-roowner", owner), alex = player(h, "dc-roalex", UUID.randomUUID());
        float rate = server.tickRateManager().tickrate();
        try {
            byEffect(h, gm, "survival-friends", owner);
            GmGameTests.call(h, "role", params("{\"player\":\"dc-roalex\",\"role\":\"admin\"}")).join();
            for (String c : java.util.List.of("tick rate 100", "tick freeze", "defaultgamemode creative")) {
                RpcException asked = refused(gm, "command", commands(ticket(h, gm, alex, c), c));
                check(asked.status() == 202 && asked.getMessage().contains("dc-roowner"), c + " asks the owner: " + asked.status() + " " + asked.getMessage());
                JsonObject rule = params("{\"on\":\"clock:every 1h\",\"name\":\"dc-ro\",\"for\":\"%s\"}", ticket(h, gm, alex, "each hour " + c));
                rule.add("then", com.google.gson.JsonParser.parseString("[{\"command\":\"" + c + "\"}]"));
                RpcException held = refused(gm, "rule.add", rule);
                check(held.status() == 403 && held.getMessage().contains("Not in a rule"), "nor does a rule without them: " + c + ": " + held.status() + " " + held.getMessage());
            }
            // What does come back asks nobody.
            check(allOk(run(gm, commands(ticket(h, gm, alex, "a warning"), "worldborder warning distance 7", "worldborder warning distance 5"))), "what comes back runs");
            check(server.tickRateManager().tickrate() == rate && !server.tickRateManager().isFrozen(), "nothing ran");
            check(allOk(run(gm, commands(ticket(h, gm, artem, "faster"), "tick rate 40"))), "the owner's own request runs");
            check(server.tickRateManager().tickrate() == 40, "at 40");
            long change = gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
            check(gm.journal().describe(change).has("undo"), "it says what an undo does not bring back: " + gm.journal().describe(change));
            GmGameTests.call(h, "undo", params("{\"change\":%d}", change)).join();
            check(server.tickRateManager().tickrate() == rate, "and is undone: " + server.tickRateManager().tickrate());
        } finally {
            server.tickRateManager().setTickRate(rate);
            server.tickRateManager().setFrozen(false);
            GmGameTests.call(h, "role", params("{\"player\":\"dc-roalex\",\"role\":\"none\"}")).handle((v, e) -> null).join();
            restore(h, gm, before);
            remove(h, artem, alex);
        }
        h.succeed();
    }

    /**
     * VISION P5 ("consequences that spread on their own are not undone. An action whose result undo cannot restore needs
     * the owner's yes by default"): the reader marks a TNT summon, fire, lava and a water fill not undoable and the
     * owner's to decide below the owner. With the owner online, a builder's TNT (explosions are a builder's kind on
     * survival-friends) is a question to the owner (202 naming them) and no TNT appears; a member's fire and water are
     * questions too, and a member's TNT is refused as beyond their rights. The owner's own TNT runs, its result saying
     * undo cannot bring it back ({@code undoable: none}).
     */
    @GameTest(template = "floor", batch = "gm_decide_tnt")
    public static void tntBelowTheOwnerAsksTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "dc-tntowner", owner);
        ServerPlayer alex = player(h, "dc-tntalex", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(5, 2, 5));
        net.minecraft.world.phys.AABB area = new net.minecraft.world.phys.AABB(at).inflate(8);
        String tnt = "summon minecraft:tnt " + xyz(at) + " {fuse:32000}";
        String fire = "setblock " + xyz(at.east(2)) + " minecraft:fire";
        String lava = "setblock " + xyz(at.west(2)) + " minecraft:lava";
        String water = "fill " + xyz(at.north(2)) + " " + xyz(at.north(2).east()) + " minecraft:water";
        try {
            byEffect(h, gm, "survival-friends", owner);
            var source = server.createCommandSourceStack().withLevel(h.getLevel());
            for (String c : java.util.List.of(tnt, fire, lava, water)) {
                var e = gm.effects().read(source, java.util.List.of(c), alex.getUUID()).get(0);
                check("none".equals(e.undoable()) && e.spreads() && e.unrestorable(), c + " → " + e.plain() + ": undoable " + e.undoable()
                        + ", spreads " + e.spreads() + ", owner decides " + e.unrestorable());
            }
            if (!gm.claims().active()) {
                RpcException member = refused(gm, "command", commands(ticket(h, gm, alex, "blow up the hill"), tnt));
                check(member.status() == 403 && member.getMessage().contains("world.explosive"), "a member's TNT is beyond their rights: " + member.getMessage());
                gm.roles().set(alex.getUUID(), "dc-tntalex", Role.BUILDER, null, Role.OWNER, "test");
                RpcException asked = refused(gm, "command", commands(ticket(h, gm, alex, "blow up the hill"), tnt));
                check(asked.status() == 202 && asked.getMessage().contains("dc-tntowner"), "the owner online is asked: " + asked.getMessage());
                gm.roles().set(alex.getUUID(), "dc-tntalex", null, null, Role.OWNER, "test");
                check(h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, area,
                        GmDecideGameTests::isTnt).isEmpty(), "no TNT before the owner's yes");
                for (String c : java.util.List.of(fire, water)) {
                    RpcException e = refused(gm, "command", commands(ticket(h, gm, alex, "light it up"), c));
                    check(e.status() == 202 && e.getMessage().contains("dc-tntowner"), c + " asks the owner: " + e.getMessage());
                }
                check(h.getLevel().getBlockState(at.east(2)).isAir() && h.getLevel().getBlockState(at.north(2)).isAir(), "no fire or water placed");
            }
            JsonElement own = run(gm, commands(ticket(h, gm, artem, "blow up the hill"), tnt));
            check(allOk(own), "the owner's own TNT runs: " + own);
            JsonObject r = own.getAsJsonArray().get(0).getAsJsonObject();
            check(r.has("undoable") && r.get("undoable").getAsString().equals("none"), "its result says undo cannot bring it back: " + r);
        } finally {
            for (var e : h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, area,
                    GmDecideGameTests::isTnt)) e.discard();
            gm.roles().set(alex.getUUID(), "dc-tntalex", null, null, Role.OWNER, "test");
            restore(h, gm, before);
            remove(h, artem, alex);
        }
        h.succeed();
    }

    /**
     * #574, #562 (VISION P5, "an action whose result undo cannot restore needs the owner's yes"): a clone copies what its
     * source holds, and a falling block lands as the block it carries, so a clone of a source holding lava or TNT and a
     * summoned falling block of lava, fire or TNT are read as that block placed: not undoable, the owner's to decide;
     * a clone of plain stone and a falling block of sand stay ordinary building. Every fork's source is read (an
     * {@code execute as} whose first entity stands over stone and a later one over lava), {@code clone from} reads its
     * dimension, a falling block turned into lava by {@code data modify} is read the same way, and a source box past the
     * per-call bound counts as spreading unread. A member's clone of lava asks the owner online and copies nothing
     * before the yes.
     */
    @GameTest(template = "floor", batch = "gm_decide_spreading_copies")
    public static void spreadingCopiesAskTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "dc-cpowner", owner);
        ServerPlayer alex = player(h, "dc-cpalex", UUID.randomUUID());
        BlockPos lava = h.absolutePos(new BlockPos(1, 2, 1)), tnt = h.absolutePos(new BlockPos(1, 2, 3)), stone = h.absolutePos(new BlockPos(1, 2, 5));
        BlockPos to = h.absolutePos(new BlockPos(6, 2, 6));
        h.getLevel().setBlock(lava, net.minecraft.world.level.block.Blocks.LAVA.defaultBlockState(), 2);
        h.getLevel().setBlock(tnt, net.minecraft.world.level.block.Blocks.TNT.defaultBlockState(), 2);
        h.getLevel().setBlock(stone, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 2);
        String cloneLava = "clone " + xyz(lava) + " " + xyz(lava) + " " + xyz(to);
        var run = server.createCommandSourceStack().withSuppressedOutput().withLevel(h.getLevel());
        for (BlockPos over : new BlockPos[] {stone.above(), lava.above()}) {
            server.getCommands().performPrefixedCommand(run, "summon minecraft:armor_stand " + xyz(over) + " {NoGravity:1b,Invulnerable:1b,Tags:[\"cpfork\"]}");
        }
        server.getCommands().performPrefixedCommand(run, "summon minecraft:falling_block " + xyz(to.above(3))
                + " {NoGravity:1b,Time:-2147483648,BlockState:{Name:\"minecraft:sand\"},Tags:[\"cpsand\"]}");
        try {
            byEffect(h, gm, "survival-friends", owner);
            var source = server.createCommandSourceStack().withLevel(h.getLevel());
            for (String c : java.util.List.of(cloneLava, "clone " + xyz(tnt) + " " + xyz(tnt) + " " + xyz(to),
                    // The nearest entity to the start stands over stone: only a later fork copies the lava.
                    "execute positioned " + xyz(stone.above()) + " as @e[tag=cpfork,sort=nearest] at @s run clone ~ ~-1 ~ ~ ~-1 ~ " + xyz(to),
                    "clone from minecraft:overworld " + xyz(lava) + " " + xyz(lava) + " to minecraft:overworld " + xyz(to),
                    "data modify entity @e[tag=cpsand,limit=1] BlockState.Name set value \"minecraft:lava\"",
                    "data modify entity @e[tag=cpsand,limit=1] BlockState set value {Name:\"minecraft:fire\"}",
                    "summon minecraft:falling_block " + xyz(to) + " {BlockState:{Name:\"minecraft:lava\"},Time:1}",
                    "summon minecraft:falling_block " + xyz(to) + " {BlockState:{Name:\"minecraft:fire\"},Time:1}",
                    "summon minecraft:falling_block " + xyz(to) + " {BlockState:{Name:\"minecraft:tnt\"},Time:1}",
                    "summon minecraft:armor_stand " + xyz(to) + " {Passengers:[{id:\"minecraft:falling_block\",BlockState:{Name:\"minecraft:water\"}}]}")) {
                var e = gm.effects().read(source, java.util.List.of(c), alex.getUUID()).get(0);
                check("none".equals(e.undoable()) && e.spreads() && e.unrestorable(), c + " → " + e.plain() + ": undoable " + e.undoable()
                        + ", spreads " + e.spreads() + ", owner decides " + e.unrestorable());
            }
            for (String c : java.util.List.of("clone " + xyz(stone) + " " + xyz(stone) + " " + xyz(to),
                    "summon minecraft:falling_block " + xyz(to) + " {BlockState:{Name:\"minecraft:sand\"},Time:1}")) {
                var e = gm.effects().read(source, java.util.List.of(c), alex.getUUID()).get(0);
                check(!e.spreads() && !e.unrestorable(), c + " stays ordinary building: spreads " + e.spreads() + ", owner decides " + e.unrestorable());
            }
            // The dimension it names is the one read: the same place in the Nether is not loaded, so the lava here is not found in it.
            var elsewhere = gm.effects().read(source, java.util.List.of("clone from minecraft:the_nether " + xyz(lava) + " " + xyz(lava)
                    + " to minecraft:overworld " + xyz(to)), alex.getUUID()).get(0);
            check(!elsewhere.spreads(), "clone from the Nether reads the Nether, not the lava here: " + elsewhere.plain());
            // The scan is bounded: a box past the per-call bound is not read and counts as spreading.
            check(ua.zentix.almighty.policy.CommandContent.scanSource(h.getLevel(), stone, stone.offset(1000, 100, 1000), null, new boolean[2])
                    == ua.zentix.almighty.policy.ContentLimits.COPIES_SPREADING, "a box past the bound counts as spreading");
            if (!gm.claims().active()) {
                RpcException asked = refused(gm, "command", commands(ticket(h, gm, alex, "copy the lava moat"), cloneLava));
                check(asked.status() == 202 && asked.getMessage().contains("dc-cpowner"), "a member's clone of lava asks the owner: " + asked.getMessage());
                check(h.getLevel().getBlockState(to).isAir(), "nothing copied before the owner's yes");
            }
        } finally {
            for (BlockPos p : new BlockPos[] {lava, tnt, stone, to}) h.getLevel().setBlock(p, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), 2);
            server.getCommands().performPrefixedCommand(run, "kill @e[tag=cpfork]");
            server.getCommands().performPrefixedCommand(run, "kill @e[tag=cpsand]");
            restore(h, gm, before);
            remove(h, artem, alex);
        }
        h.succeed();
    }

    /** A profile whose members hold only reading and replying: every other kind is refused by the allowance. */
    private static final String KINDS_PROFILE = """
            version = 2
            description = "Every kind decided"
            above_rights = "refuse"
            owner_decides_unrestorable = false
            norms_example = "test"

            [roles.guest]
            kinds = ["read"]
            max_level = 0

            [roles.member]
            kinds = ["read", "chat.reply"]
            max_level = 2
            """;

    /**
     * Kinds no vanilla command is read as, each with where its decision is pinned instead: {@link #everyKindIsDecided}
     * covers every other kind.
     */
    static final Map<String, String> KINDS_NOT_BY_COMMAND = Map.of(
            "code", "scripts and rules: the engine node, owner only (GateTest.refusalNamesWhoCanAllow)",
            "mods", "an unclassified mod command runs at the player's own level (modCommandNotRaised)",
            ua.zentix.almighty.policy.effect.Effect.RESET, "a map reset is named only by a mod's or datapack's table (RightsTableSwitchTest.starInAProfileReachesNoMethod)");

    /**
     * VISION H1 ("What code holds (rights …) is guaranteed by tests in CI"): every effect kind a table may name
     * ({@code EffectTable.KINDS}) has a decision pinned live. On a profile whose members hold only {@code read} and
     * {@code chat.reply}, a member's command of each kind is read as that kind by the effect reader; the two held kinds
     * run, every other is refused by the allowance (403) naming the kind, before anything runs. A new kind fails here
     * until it has a sample command or a named reason in {@link #KINDS_NOT_BY_COMMAND}.
     */
    @GameTest(template = "floor", batch = "gm_decide_every_kind")
    public static void everyKindIsDecided(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        ServerPlayer alex = player(h, "kc-alex", UUID.randomUUID());
        ServerPlayer bob = player(h, "kc-bob", UUID.randomUUID());
        java.nio.file.Path file = gm.profiles().ownerDir().resolve("kinds-test.toml");
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        Map<String, String> samples = new java.util.TreeMap<>();
        samples.put("read", "time query daytime");
        samples.put("chat.reply", "tellraw kc-alex {\"text\":\"hi\"}");
        samples.put("chat.all", "tellraw @a {\"text\":\"hi all\"}");
        samples.put("blocks", "setblock " + xyz(at) + " minecraft:stone");
        samples.put("self.move", "tp kc-alex " + xyz(at));
        samples.put("self.state", "effect give kc-alex minecraft:speed 5");
        samples.put("self.creative", "gamemode creative kc-alex");
        samples.put("self.items", "give kc-alex minecraft:bread");
        samples.put("spawn", "summon minecraft:pig " + xyz(at));
        samples.put("world.shared", "time set day");
        samples.put("world.explosive", "summon minecraft:tnt " + xyz(at) + " {fuse:32000}");
        samples.put("world.rules", "defaultgamemode creative");
        samples.put("others.give", "give kc-bob minecraft:bread");
        samples.put("others.move", "tp kc-bob " + xyz(at));
        samples.put("others.prank", "execute as kc-bob run msg kc-alex hi");
        samples.put("others.take", "clear kc-bob minecraft:bread");
        samples.put("others.harm", "kill kc-bob");
        samples.put("others.observe", "data get entity kc-bob Health");
        samples.put("server.admin", "whitelist add kc-bob");
        samples.put("server.restart", "stop");
        samples.put("server.op", "op kc-bob");
        java.util.Set<String> covered = new java.util.TreeSet<>(samples.keySet());
        covered.addAll(KINDS_NOT_BY_COMMAND.keySet());
        check(covered.equals(new java.util.TreeSet<>(ua.zentix.almighty.policy.effect.EffectTable.KINDS)),
                "every kind has a decided sample or a named reason: kinds " + new java.util.TreeSet<>(ua.zentix.almighty.policy.effect.EffectTable.KINDS)
                        + ", covered " + covered);
        try {
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, KINDS_PROFILE);
            byEffect(h, gm, "kinds-test", UUID.randomUUID());
            var source = server.createCommandSourceStack().withLevel(h.getLevel());
            for (var e : samples.entrySet()) {
                String kind = e.getKey(), command = e.getValue();
                var read = gm.effects().read(source, java.util.List.of(command), alex.getUUID()).get(0);
                check(read.kinds().contains(kind), command + " is read as " + read.kinds() + ", not " + kind);
                String t = ticket(h, gm, alex, "kind " + kind);
                if (kind.equals("read") || kind.equals("chat.reply")) {
                    check(allOk(run(gm, commands(t, command))), kind + ": a held kind runs (" + command + ")");
                } else {
                    RpcException no = refused(gm, "command", commands(t, command));
                    check(no.status() == 403 && no.details() != null && no.details().has("kinds") && no.details().get("kinds").toString().contains(kind),
                            kind + ": refused by the allowance naming it (" + command + "): " + no.getMessage() + " " + no.details());
                }
            }
            check(bob.isAlive() && h.getLevel().getBlockState(at).isAir(), "nothing refused ran");
        } finally {
            java.nio.file.Files.deleteIfExists(file);
            restore(h, gm, before);
            remove(h, alex, bob);
        }
        h.succeed();
    }

    private static boolean isTnt(net.minecraft.world.entity.Entity e) {
        return net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath().equals("tnt");
    }

    /**
     * {@code stop} alone runs through the restart wrapper, decided as any command: a member's request is refused by
     * kind ({@code server.restart}, the owner's by default); the owner's request passes the decision and reaches the
     * wrapper, which never stops a GameTest server (409).
     */
    @GameTest(template = "floor", batch = "gm_decide_stop")
    public static void stopIsTheOwnersThroughTheWrapper(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "dc-stopowner", owner);
        ServerPlayer alex = player(h, "dc-stopalex", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", owner);
            RpcException member = refused(gm, "command", commands(ticket(h, gm, alex, "restart the server"), "stop"));
            check(member.status() == 403 && member.details().get("kinds").toString().contains("server.restart"),
                    "a member may not stop the server: " + member.getMessage() + " " + member.details());
            // Any other spelling is not the wrapper's line: the deny list refuses it.
            for (String loose : new String[]{"STOP", " stop", "stop ", "//stop"}) {
                RpcException e = refused(gm, "command", commands(ticket(h, gm, alex, "restart"), loose));
                check(e.status() == 403, "\"" + loose + "\" is refused: " + e.getMessage());
            }
            RpcException own = refused(gm, "command", commands(ticket(h, gm, artem, "restart the server"), "stop"));
            check(own.status() == 409 && own.getMessage().contains("dedicated server"), "the owner reaches the wrapper, which keeps a GameTest server up: " + own.getMessage());
            check(!ua.zentix.almighty.work.Restart.scheduled(), "nothing counts down");
        } finally {
            restore(h, gm, before);
            remove(h, artem, alex);
        }
        h.succeed();
    }

    /**
     * {@code op} makes someone a vanilla operator for good, beyond any role (and a GM bot driven by anyone): its
     * own kind {@code server.op}, which no template gives, so an admin's request for themselves is refused.
     */
    @GameTest(template = "floor", batch = "gm_decide_op")
    public static void opIsTheOwnersOwnKind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID aid = UUID.randomUUID();
        ServerPlayer admin = player(h, "dc-opadmin", aid);
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            gm.roles().set(aid, "dc-opadmin", Role.ADMIN, null, Role.OWNER, "test");
            RpcException e = refused(gm, "command", commands(ticket(h, gm, admin, "op me"), "op dc-opadmin"));
            check(e.status() == 403 && e.details().get("kinds").toString().contains("server.op"), "an admin may not op themselves: " + e.getMessage() + " " + e.details());
        } finally {
            gm.roles().set(aid, "dc-opadmin", null, null, Role.OWNER, "test");
            restore(h, gm, before);
            remove(h, admin);
        }
        h.succeed();
    }

    /**
     * By effect, a member's level-2 commands (give, fill, summon) are charged to the hourly quotas as they run.
     * They were read at a probe level 0, where they cannot run, and charged nothing (130 items of 128 ran).
     */
    @GameTest(template = "floor", batch = "gm_decide_quotas")
    public static void memberQuotasChargedByEffect(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-quota", UUID.randomUUID());
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1));
        BlockPos pig = h.absolutePos(new BlockPos(4, 2, 4));
        String summon = "summon minecraft:pig " + xyz(pig) + " {NoAI:1b}";
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[quotas]\ngive_items = 128\nbuild_blocks = 30\nsummons = 2");
            String t = ticket(h, gm, alex, "supplies");
            // 64 + 64 = 128 of 128; the next item brings the hour over the quota.
            check(allOk(run(gm, commands(t, "give @s minecraft:bread 64"))), "first give");
            check(allOk(run(gm, commands(t, "give @s minecraft:bread 64"))), "second give, 128 of 128");
            RpcException items = refused(gm, "command", commands(t, "give @s minecraft:bread 2"));
            check(items.status() == 429 && items.code().equals("quota") && items.getMessage().contains("give.items"), "over give_items: " + items.getMessage());
            check(alex.getInventory().countItem(Items.BREAD) == 128, "nothing given over the quota: " + alex.getInventory().countItem(Items.BREAD));
            // 3 x 3 x 3 = 27 of 30 blocks; 2 x 1 x 2 more is over.
            check(allOk(run(gm, commands(t, "fill " + xyz(a) + " " + xyz(a.offset(2, 2, 2)) + " minecraft:stone"))), "27 blocks");
            RpcException blocks = refused(gm, "command", commands(t, "fill " + xyz(a.offset(0, 3, 0)) + " " + xyz(a.offset(1, 3, 1)) + " minecraft:dirt"));
            check(blocks.status() == 429 && blocks.code().equals("quota") && blocks.getMessage().contains("build.blocks"), "over build_blocks: " + blocks.getMessage());
            check(h.getLevel().getBlockState(a.offset(0, 3, 0)).isAir(), "nothing filled over the quota");
            // Two summons of 2; a third is over.
            check(allOk(run(gm, commands(t, summon, summon))), "two summons");
            RpcException summons = refused(gm, "command", commands(t, summon));
            check(summons.status() == 429 && summons.code().equals("quota") && summons.getMessage().contains("summons"), "over summons: " + summons.getMessage());
        } finally {
            for (net.minecraft.world.entity.Entity e : h.getLevel().getEntities((net.minecraft.world.entity.Entity) null,
                    new net.minecraft.world.phys.AABB(pig).inflate(8), e -> Mc.tags(e).stream().anyMatch(t -> t.startsWith("almighty.c")))) e.discard();
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * limits.md, Quotas: any effect kind may have an amount, by every path: commands (each run of an execute), speech to
     * others, the answer to whoever asked never counted; a kind without one is free, and what is refused counts nothing.
     */
    @GameTest(template = "floor", batch = "gm_decide_kind_amounts")
    public static void anyKindMayHaveAnAmount(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-often", UUID.randomUUID()), bea = player(h, "dc-often-b", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[quotas]\n\"self.state\" = 3\n\"chat.all\" = 1");
            String t = ticket(h, gm, alex, "faster");
            check(allOk(run(gm, commands(t, "effect give @s minecraft:speed 10", "effect give @s minecraft:haste 10"))), "two of three");
            RpcException over = refused(gm, "command", commands(t, "effect give @s minecraft:speed 10", "effect give @s minecraft:haste 10"));
            check(over.status() == 429 && over.code().equals("quota") && over.details().get("counter").getAsString().equals("self.state")
                    && over.details().get("used").getAsInt() == 2 && over.details().get("who_can_allow") != null, "over it: " + over.getMessage());
            check(allOk(run(gm, commands(t, "effect give @s minecraft:night_vision 10"))), "the refused call took nothing");
            check(allOk(run(gm, commands(t, "give @s minecraft:bread 1"))), "another kind is free");
            JsonObject all = params("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hear\"}],\"for\":\"%s\"}", t);
            JsonObject answer = params("{\"deliveries\":[{\"to\":\"to/dc-often\",\"text\":\"done\"}],\"for\":\"%s\"}", t);
            JsonObject bad = all.deepCopy();
            bad.getAsJsonArray("deliveries").get(0).getAsJsonObject().addProperty("as", "dc-often-b");
            check(refused(gm, "say", bad).status() == 403, "a refused line counts nothing");
            gm.dispatch().invoke(GM, "say", all.deepCopy()).join();
            check(refused(gm, "say", all.deepCopy()).details().get("counter").getAsString().equals("chat.all"), "said once");
            gm.dispatch().invoke(GM, "say", answer).join();
            answer.getAsJsonArray("deliveries").get(0).getAsJsonObject().addProperty("style", "title");
            gm.dispatch().invoke(GM, "say", answer).join();
            String b = ticket(h, gm, bea, "me too");
            check(allOk(run(gm, commands(b, "effect give @s minecraft:speed 10"))), "each player has their own");
        } finally {
            restore(h, gm, before);
            remove(h, alex);
            remove(h, bea);
        }
        h.succeed();
    }

    /** A later line over a quota, or in a place a zone closes, ends a function as any refused line does: the call says which lines ran. */
    @GameTest(template = "floor", batch = "gm_decide_function_later")
    public static void aLaterLineOverAQuotaOrInAZoneSaysWhatRan(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-later", UUID.randomUUID());
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[quotas]\ngive_items = 3");
            JsonObject quota = stoppedAtSecond(h, gm, alex, "give @s minecraft:bread 2", "give @s minecraft:bread 2");
            check(quota.get("status").getAsInt() == 429 && alex.getInventory().countItem(Items.BREAD) == 2, "the first gift only: " + quota);
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), String.format(java.util.Locale.ROOT,
                    "[zones.arena]\nfrom = [%d, %d, %d]\nto = [%d, %d, %d]\ndeny = [\"command\"]", in.getX(), in.getY(), in.getZ(), in.getX(), in.getY(), in.getZ()));
            JsonObject zone = stoppedAtSecond(h, gm, alex, "give @s minecraft:stick", "tp @s " + xyz(in));
            check(zone.get("status").getAsInt() == 403 && alex.getInventory().countItem(Items.STICK) == 1 && !alex.blockPosition().equals(in), "not into the zone: " + zone);
        } finally {
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    private static JsonObject stoppedAtSecond(GameTestHelper h, GmServer gm, ServerPlayer p, String first, String second) throws Exception {
        JsonObject call = commands(ticket(h, gm, p, "two things"));
        call.remove("commands");
        JsonArray lines = new JsonArray();
        lines.add(first);
        lines.add(second);
        call.add("lines", lines);
        JsonObject out = run(gm, "function", call).getAsJsonObject(), stopped = out.getAsJsonObject("stopped");
        check(!out.get("ok").getAsBoolean() && out.getAsJsonArray("results").size() == 1 && stopped.get("ran_lines").getAsInt() == 1
                && stopped.get("line").getAsString().equals(second), "one line ran, the second is named: " + out);
        return stopped;
    }

    /** #856: a plan the quota refuses is refused before anyone it would bury is looked for, a walk of the plan on the tick. */
    @GameTest(template = "floor", batch = "gm_decide_quota_first")
    public static void aBuildOverItsQuotaIsRefusedFirst(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-quotafirst", UUID.randomUUID());
        ServerPlayer bob = player(h, "dc-buried", UUID.randomUUID());
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[quotas]\nbuild_blocks = 2");
            // On 26.x a side-by-side test's claim source may refuse builds first; then nothing is checked.
            if (!gm.claims().active()) {
                BlockPos feet = bob.blockPosition();
                String fill = "{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"stone\"}],\"wait\":0,\"for\":\"%s\"}";
                String t = ticket(h, gm, alex, "a wall");
                RpcException over = refused(gm, "build", params(fill, feet.getX(), feet.getY(), feet.getZ(), feet.getX(), feet.getY() + 2, feet.getZ(), t));
                check(over.status() == 429 && over.code().equals("quota"), "three blocks of two: " + over.getMessage());
                RpcException buried = refused(gm, "build", params(fill, feet.getX(), feet.getY(), feet.getZ(), feet.getX(), feet.getY(), feet.getZ(), t));
                check(buried.status() == 403 && buried.getMessage().contains("bury"), "within it, whom it buries decides: " + buried.getMessage());
            }
        } finally {
            restore(h, gm, before);
            remove(h, alex, bob);
        }
        h.succeed();
    }

    /** The profile's {@code [limits] blocks} (an owner's copy with a small one) is charged by effect too. */
    @GameTest(template = "floor", batch = "gm_decide_limit_blocks")
    public static void memberProfileBlocksLimitChargedByEffect(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-limit", UUID.randomUUID());
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1));
        java.nio.file.Path file = gm.profiles().ownerDir().resolve("limits-test.toml");
        try {
            String shipped;
            var res = h.getLevel().getServer().getResourceManager().getResource(
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Almighty.ID, "almighty/profiles/survival-friends.toml"));
            check(res.isPresent(), "the shipped survival-friends profile");
            try (var in = res.get().open()) {
                shipped = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            check(shipped.contains("blocks = 100000"), "the shipped blocks limit");
            Files.createDirectories(file.getParent());
            Files.writeString(file, shipped.replace("blocks = 100000", "blocks = 10"));
            byEffect(h, gm, "limits-test", UUID.randomUUID());
            String t = ticket(h, gm, alex, "walls");
            // 3 x 1 x 3 = 9 of 10; 2 more is over the 10-minute limit.
            check(allOk(run(gm, commands(t, "fill " + xyz(a) + " " + xyz(a.offset(2, 0, 2)) + " minecraft:stone"))), "9 blocks");
            RpcException over = refused(gm, "command", commands(t, "fill " + xyz(a.offset(0, 1, 0)) + " " + xyz(a.offset(1, 1, 0)) + " minecraft:dirt"));
            check(over.status() == 429 && over.code().equals("limit") && over.getMessage().contains("10"), "over the blocks limit: " + over.getMessage());
            check(h.getLevel().getBlockState(a.offset(0, 1, 0)).isAir(), "nothing filled over the limit");
        } finally {
            Files.deleteIfExists(file);
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * The rights table decides a command call (the allowance by kind, the level) and {@code /almighty check} shows
     * its rows. A member's {@code execute} that forks 100 times runs; its kind is held by the profile's row, and a kind
     * the member lacks is refused by the table. The cost of the table's allowance per call and of the whole 100-fork call
     * is logged ("Almighty E2.2 rights cost").
     */
    @GameTest(template = "floor", batch = "gm_decide_table")
    public static void tableDecidesAHundredForkExecute(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-table", UUID.randomUUID());
        var server = h.getLevel().getServer();
        var console = server.createCommandSourceStack().withSuppressedOutput();
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        Runnable cleanup = () -> {
            server.getCommands().performPrefixedCommand(console, "kill @e[tag=rt100]");
            restore(h, gm, before);
            remove(h, alex);
        };
        String cmd = "execute as @e[type=minecraft:armor_stand,tag=rt100] run data get entity @s Pos";
        String t;
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID());
            for (int i = 0; i < 100; i++) {
                server.getCommands().performPrefixedCommand(console, "summon minecraft:armor_stand " + (at.getX() + i % 10 * 0.3) + " " + at.getY()
                        + " " + (at.getZ() + i / 10 * 0.3) + " {Tags:[\"rt100\"],NoGravity:1b,Invisible:1b}");
            }
            t = ticket(h, gm, alex, "where are my stands");
        } catch (Exception | Error e) {
            cleanup.run();
            throw e;
        }
        // A node with a claim mod (Common Protection API) refuses any execute as (CommandZones): a plain read is measured there.
        try {
            measure(h, gm, alex, t, gm.claims().active() ? "data get entity @s Pos" : cmd, at);
        } finally {
            cleanup.run();
        }
        h.succeed();
    }

    private static void measure(GameTestHelper h, GmServer gm, ServerPlayer alex, String t, String cmd, BlockPos at) throws Exception {
        var server = h.getLevel().getServer();
        JsonElement first = run(gm, commands(t, cmd));
        check(allOk(first), "a member's 100-fork read runs: " + first);
        long[] calls = new long[5];
        for (int i = 0; i < calls.length; i++) {
            long start = System.nanoTime();
            run(gm, commands(t, cmd));
            calls[i] = System.nanoTime() - start;
        }
        java.util.Arrays.sort(calls);
        var profile = gm.profile();
        int n = 2000;
        var subject = new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.MEMBER, alex.getUUID(), true, "gm", Role.OWNER, 0);
        var read = gm.effects().read(alex.createCommandSourceStack(), java.util.List.of(cmd), alex.getUUID());
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) gm.effectDecisions().allowance(profile, subject, read, 2);
        long perAllowance = (System.nanoTime() - start) / n;
        var a = gm.effectDecisions().allowance(profile, subject, read, 2);
        check(a.kinds().contains("read") && a.maxLevel() == 2, "the table gives a member read at level 2: " + a);
        com.mojang.logging.LogUtils.getLogger().info("Almighty E2.2 rights cost: the table's allowance {} ns per call; a member's {} {} µs per call (median of 5, decided and run)",
                perAllowance, cmd.startsWith("execute") ? "100-fork execute" : "read (claims active: no forks)", calls[2] / 1000);
        // A kind the member lacks in survival-friends is refused by the table, naming it.
        RpcException e = refused(gm, "command", commands(t, "op dc-table"));
        check(e.status() == 403 && e.details().has("missing"), "op refused by the table: " + e.getMessage() + " " + e.details());
        // /almighty check shows the table's deciding row per kind.
        java.util.List<String> lines = new java.util.concurrent.CopyOnWriteArrayList<>();
        net.minecraft.commands.CommandSource capture = new net.minecraft.commands.CommandSource() {
            @Override
            public void sendSystemMessage(net.minecraft.network.chat.Component c) {
                lines.add(c.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        var source = Mc.source(capture, net.minecraft.world.phys.Vec3.atCenterOf(at), net.minecraft.world.phys.Vec2.ZERO,
                h.getLevel(), 4, "Owner", net.minecraft.network.chat.Component.literal("Owner"), server, null);
        ua.zentix.almighty.command.AlmightyCommand.check(source, alex, cmd);
        check(lines.stream().anyMatch(l -> l.contains("rights: ") && l.contains("allowed by profile survival-friends")),
                "check shows the table's row: " + lines);
    }

    /**
     * A zone keyed by an effect kind. Zone {@code spawn} denying {@code world.explosive} refuses a member's TNT
     * summon inside it (layer {@code zone}); outside, on creative-friends where members may use explosives, the same
     * summon passes the zone and asks the owner (a blast is not undoable).
     */
    @GameTest(template = "floor", batch = "gm_decide_kind_zone")
    public static void zoneDeniesExplosivesAtSpawn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-zone", UUID.randomUUID());
        var server = h.getLevel().getServer();
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(8, 2, 8));
        String dim = ua.zentix.almighty.world.Dims.id(h.getLevel());
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[zones.spawn]\ndim = \"" + dim + "\"\nfrom = [" + (in.getX() - 2) + ", "
                    + (in.getY() - 2) + ", " + (in.getZ() - 2) + "]\nto = [" + (in.getX() + 2) + ", " + (in.getY() + 2) + ", " + (in.getZ() + 2)
                    + "]\ndeny = [\"world.explosive\"]\n");
            check(gm.policies().current().zones().get("spawn").deniedKinds().equals(java.util.Set.of("world.explosive")), "the zone keys a kind");
            // On 26.x a side-by-side test's claim source may refuse block-placing commands first; then only the refusal is checked.
            boolean claims = gm.claims().active();
            String t = ticket(h, gm, alex, "boom here");
            RpcException e = refused(gm, "command", commands(t, "summon minecraft:tnt " + xyz(in) + " {fuse:400}"));
            check(claims || e.details().has("layer") && e.details().get("layer").getAsString().equals("zone")
                    && e.getMessage().contains("zone spawn denies explosions"), "inside spawn: refused by the zone: " + e.getMessage() + " " + e.details());
            if (!claims) {
                // Outside the zone: past it, but a blast is not undoable, so the owner decides (undoable.none).
                RpcException outside = refused(gm, "command", commands(t, "summon minecraft:tnt " + xyz(out) + " {fuse:400}"));
                check(!(outside.details().has("layer") && outside.details().get("layer").getAsString().equals("zone"))
                        && outside.getMessage().contains("owner decides"), "outside spawn the owner decides: " + outside.getMessage() + " " + outside.details());
                // A box write is judged as its box, not its corners: a fill from outside across the zone is refused
                // where the zone denies its kind.
                gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"
                        + "[zones.spawn]\ndim = \"" + dim + "\"\nfrom = [" + (in.getX() - 1) + ", " + (in.getY() + 3) + ", " + (in.getZ() - 1) + "]\nto = ["
                        + (in.getX() + 1) + ", " + (in.getY() + 4) + ", " + (in.getZ() + 1) + "]\ndeny = [\"blocks\"]\n"));
                BlockPos a = in.offset(-4, 3, 0), b = in.offset(4, 3, 0);
                RpcException across = refused(gm, "command", commands(t, "fill " + xyz(a) + " " + xyz(b) + " minecraft:glass"));
                check(across.details().has("layer") && across.details().get("layer").getAsString().equals("zone"),
                        "a fill across the zone: " + across.getMessage() + " " + across.details());
            }
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "kill @e[type=minecraft:tnt]");
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * A build is decided by the kind {@code blocks} where it builds, as a command's fill is, and TNT placed
     * (by a setblock or a build) or set up in an entity's NBT (an explosive passenger, an ignited creeper) is an
     * explosion: a zone denying {@code world.explosive} refuses each; one denying {@code blocks} refuses the build.
     */
    @GameTest(template = "floor", batch = "gm_decide_build_kinds")
    public static void buildsAndPlacedExplosivesAreDecidedByKind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-bk", UUID.randomUUID());
        var server = h.getLevel().getServer();
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(8, 2, 8));
        String dim = ua.zentix.almighty.world.Dims.id(h.getLevel());
        String zone = "[zones.spawn]\ndim = \"" + dim + "\"\nfrom = [" + (in.getX() - 2) + ", " + (in.getY() - 2) + ", " + (in.getZ() - 2)
                + "]\nto = [" + (in.getX() + 2) + ", " + (in.getY() + 2) + ", " + (in.getZ() + 2) + "]\ndeny = ";
        // A bot placing TNT is decided as world.explosive at the placement event, as a setblock of it.
        check(ua.zentix.almighty.bot.BotActs.explosivePlacement(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TNT),
                net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()), "TNT in a bot's hand is an explosive placement");
        check(!ua.zentix.almighty.bot.BotActs.explosivePlacement(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE),
                net.minecraft.world.level.block.Blocks.STONE.defaultBlockState()), "stone is not");
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), zone + "[\"world.explosive\"]\n");
            // On 26.x a side-by-side test's claim source may refuse block-placing calls first; then nothing is checked.
            if (!gm.claims().active()) {
                String t = ticket(h, gm, alex, "boom here");
                for (String c : java.util.List.of("setblock " + xyz(in) + " minecraft:tnt",
                        "summon minecraft:zombie " + xyz(in) + " {Passengers:[{id:\"minecraft:tnt\",fuse:400}]}",
                        "summon minecraft:creeper " + xyz(in) + " {ignited:1b}")) {
                    RpcException e = refused(gm, "command", commands(t, c));
                    check(e.details().has("layer") && e.details().get("layer").getAsString().equals("zone"), c + ": refused by the zone: " + e.getMessage());
                }
                RpcException tnt = refused(gm, "build", build(t, in, "minecraft:tnt"));
                check(tnt.details().has("layer") && tnt.details().get("layer").getAsString().equals("zone"), "TNT built in the zone: " + tnt.getMessage());
                run(gm, "build", build(t, in, "minecraft:stone"));
                // A zone denying blocks refuses a build there, as it does a fill; outside it builds.
                gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n" + zone + "[\"blocks\"]\n"));
                RpcException stone = refused(gm, "build", build(t, in, "minecraft:glass"));
                check(stone.details().has("layer") && stone.details().get("layer").getAsString().equals("zone"), "a build in the zone: " + stone.getMessage());
                run(gm, "build", build(t, out, "minecraft:glass"));
            }
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                    "kill @e[type=!minecraft:player,distance=..16,x=" + in.getX() + ",y=" + in.getY() + ",z=" + in.getZ() + "]");
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    private static JsonObject build(String ticket, BlockPos at, String block) {
        return params("{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"%s\"}],\"wait\":0,\"for\":\"%s\"}",
                at.getX(), at.getY() + 1, at.getZ(), at.getX(), at.getY() + 1, at.getZ(), block, ticket);
    }

    /**
     * Each GM has its own rows. Agent "careful" refuses explosives in its [agents.careful] rows; the
     * same member's TNT summon is refused through careful and, through gm, reaches the owner's decision.
     */
    @GameTest(template = "floor", batch = "gm_decide_agent_rows")
    public static void agentRowsDecidePerGm(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-agents", UUID.randomUUID());
        var server = h.getLevel().getServer();
        BlockPos at = h.absolutePos(new BlockPos(6, 2, 6));
        Caller careful = new Caller(Agents.of(Map.of("careful", "c".repeat(32))).get("careful"), "test");
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.careful]\ndeny = [\"world.explosive\"]\n");
            String tnt = "summon minecraft:tnt " + xyz(at) + " {fuse:400}";
            boolean claims = gm.claims().active();
            String forCareful = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), alex.getUUID(), "dc-agents", "careful", 0, true).id();
            RpcException refusedThere;
            try {
                JsonElement out = gm.dispatch().invoke(careful, "command", commands(forCareful, tnt)).join();
                throw new GameTestAssertException("careful ran it: " + out);
            } catch (java.util.concurrent.CompletionException e) {
                if (!(e.getCause() instanceof RpcException r)) throw e;
                refusedThere = r;
            } catch (RpcException r) {
                refusedThere = r;
            }
            check(refusedThere.status() == 403 && refusedThere.details() != null && refusedThere.details().has("kinds")
                    && refusedThere.details().get("kinds").toString().contains("world.explosive"), "refused through careful: " + refusedThere.getMessage()
                    + " " + refusedThere.details());
            if (!claims) {
                // Through gm it passes the agent's rows and reaches the owner's decision (a blast is not undoable).
                String t = ticket(h, gm, alex, "boom please");
                RpcException asked = refused(gm, "command", commands(t, tnt));
                check(!(asked.details() != null && asked.details().has("kinds")) && asked.getMessage().contains("owner decides"),
                        "through gm the owner decides: " + asked.getMessage() + " " + asked.details());
            }
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "kill @e[type=minecraft:tnt]");
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * A rights-table section through one mind reaches decisions by effect. With {@code [agents.gm.minds.dc-calm]
     * deny = ["world.explosive"]} a TNT summon through that mind is refused by kind, while through another mind of the
     * same agent, for the same member, it reaches the owner's decision as the agent's own call does.
     */
    @GameTest(template = "floor", batch = "gm_decide_mind_rows")
    public static void mindRowsDecideCommands(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-minds", UUID.randomUUID());
        var server = h.getLevel().getServer();
        BlockPos at = h.absolutePos(new BlockPos(6, 2, 6));
        Caller host = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm.minds.dc-calm]\ndeny = [\"world.explosive\"]\n");
            for (String m : java.util.List.of("dc-calm", "dc-loud")) {
                gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening(m, "agent:gm", alex.getUUID(), "dc-minds", null,
                        java.util.List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
            }
            JsonObject tnt = commands(null, "summon minecraft:tnt " + xyz(at) + " {fuse:400}");
            RpcException calm = refusedAs(gm, host.withMind("dc-calm"), tnt.deepCopy());
            check(calm != null && calm.details() != null && calm.details().has("kinds") && calm.details().get("kinds").toString().contains("world.explosive"),
                    "refused through dc-calm by kind: " + (calm == null ? "ran" : calm.getMessage() + " " + calm.details()));
            if (!gm.claims().active()) {
                RpcException loud = refusedAs(gm, host.withMind("dc-loud"), tnt.deepCopy());
                check(loud != null && !(loud.details() != null && loud.details().has("kinds")) && loud.getMessage().contains("owner decides"),
                        "through dc-loud the owner decides: " + (loud == null ? "ran" : loud.getMessage() + " " + loud.details()));
            }
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "kill @e[type=minecraft:tnt]");
            for (String m : java.util.List.of("dc-calm", "dc-loud")) {
                if (gm.minds().close(m, "test") && gm.scopes().exists("mind:" + m)) gm.scopes().stop("mind:" + m, null, "test", false);
            }
            restore(h, gm, before);
            remove(h, alex);
        }
        h.succeed();
    }

    /**
     * Hard-limits proposal: the owner's kinds (world.rules, server.admin, code) act on a person's request, never on the
     * agent's initiative at an owner floor the preset gave (EffectDecisions.ownersLine); the owner's own call and an
     * agent whose floor the owner set to owner in the policy keep them, and a rule the agent adds unasked meets the same.
     */
    @GameTest(template = "floor", batch = "gm_decide_owners_line")
    public static void theOwnersKindsActOnlyOnAPersonsRequest(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        String rule = Gt.RULES[2];
        int now = ua.zentix.almighty.platform.CommandTree.of(server).execute("gamerule " + rule, server.createCommandSourceStack().withSuppressedOutput());
        JsonObject set = params("{\"commands\":[\"gamerule " + rule + " " + now + "\"]}");
        try {
            gm.policies().set(Policy.parse("preset = \"private\""));
            RpcException unasked = refusedAs(gm, GM, set);
            check(unasked != null && unasked.status() == 403 && unasked.getMessage().contains("owner's own request"),
                    "the GM unasked at the preset's owner floor: " + (unasked == null ? "ran" : unasked.getMessage()));
            RpcException added = null;
            try {
                gm.dispatch().invoke(GM, "rule.add", params("{\"on\":\"tick\",\"name\":\"owners-line\",\"every\":100,\"then\":"
                        + "[{\"command\":\"gamerule " + Gt.RULES[2] + " " + now + "\"}],\"ttl_hours\":0.1}")).join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RpcException r) added = r;
                else throw e;
            } catch (RpcException r) {
                added = r;
            }
            check(added != null && added.getMessage().contains("owner's own request"), "a rule the GM adds unasked: " + (added == null ? "added" : added.getMessage()));
            // Code meets the same line: a script runs as below the owner (no gm.sync), a rule gets no script.
            RpcException synced = refusedCall(gm, GM, "script", params("{\"code\":\"gm.sync { s -> 1 }\"}"));
            check(synced != null && synced.status() == 403 && synced.getMessage().contains("gm.sync is the owner's"),
                    "the GM's unasked script with gm.sync: " + (synced == null ? "ran" : synced.getMessage()));
            RpcException scripted = refusedCall(gm, GM, "rule.add", params("{\"on\":\"tick\",\"name\":\"owners-line-s\","
                    + "\"every\":100,\"then\":[{\"script\":\"1\"}],\"ttl_hours\":0.1}"));
            check(scripted != null && scripted.status() == 403 && scripted.getMessage().contains("is code"),
                    "a rule with a script the GM adds unasked: " + (scripted == null ? "added" : scripted.getMessage()));
            check(refusedAs(gm, Caller.INTERNAL, set) == null, "the owner's own call runs it");
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nfloor = \"owner\""));
            check(refusedAs(gm, GM, set) == null, "an agent whose floor the owner set runs it");
        } finally {
            gm.policies().set(before);
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"owners-line\"}")).join();
            } catch (RuntimeException | RpcException ignored) {
                // Not added: nothing to remove.
            }
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"owners-line-s\"}")).join();
            } catch (RuntimeException | RpcException ignored) {
                // Not added: nothing to remove.
            }
        }
        h.succeed();
    }

    /** The refusal {@code caller}'s command call met (a question too), or null when it ran. */
    private static RpcException refusedAs(GmServer gm, Caller caller, JsonObject p) {
        return refusedCall(gm, caller, "command", p);
    }

    /** The refusal {@code caller}'s call of {@code method} met (a question too), or null when it ran. */
    private static RpcException refusedCall(GmServer gm, Caller caller, String method, JsonObject p) {
        try {
            gm.dispatch().invoke(caller, method, p).join();
            return null;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        } catch (RpcException r) {
            return r;
        }
    }

    /**
     * A long function below the owner takes the GM's share of a tick, not the tick ({@code FunctionRun}): the rest of its
     * lines go on in the next ones, in order, as a job of the call's change, which a cancel ends between two lines.
     */
    @GameTest(template = "floor", batch = "gm_decide_long_function", timeoutTicks = 100_000)
    public static void aLongFunctionGoesOnOverTicks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex-long", UUID.randomUUID());
        byEffect(h, gm, "survival-friends", UUID.randomUUID());
        Runnable end = () -> {
            if (gm.policies().current() == before) return;
            restore(h, gm, before);
            remove(h, alex);
        };
        h.runAtTickTime(99_999, end);
        String t = ticket(h, gm, alex, "dance");
        BlockPos[] steps = {h.absolutePos(new BlockPos(1, 2, 1)), h.absolutePos(new BlockPos(2, 2, 1)), h.absolutePos(new BlockPos(3, 2, 1))};
        int all = 3000;
        JsonArray lines = new JsonArray();
        for (int i = 0; i < all; i++) lines.add("tp @s " + xyz(steps[i % 3]));
        JsonObject whole = commands(t), cut = commands(t);
        whole.remove("commands");
        cut.remove("commands");
        whole.add("lines", lines);
        cut.add("lines", lines);
        int asked = h.getLevel().getServer().getTickCount();
        var first = later(gm, whole);
        java.util.concurrent.CompletableFuture<?>[] second = {null};
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(first.isDone(), "running");
            try {
                JsonObject out = first.join().getAsJsonObject();
                if (second[0] == null) {
                    check(h.getLevel().getServer().getTickCount() > asked + 1, "over ticks");
                    check(out.get("ok").getAsBoolean() && !out.has("id") && out.getAsJsonArray("results").size() == all, "every line ran, answered as a function: " + out.keySet());
                    for (int i = 0; i < all; i += 997) {
                        check(out.getAsJsonArray("results").get(i).getAsJsonObject().get("command").equals(lines.get(i)), "in order: " + i);
                    }
                    check(alex.blockPosition().equals(steps[(all - 1) % 3]), "the last line's place");
                    second[0] = later(gm, cut);
                }
            } catch (RuntimeException | Error e) {
                end.run();
                throw e;
            }
            if (!second[0].isDone()) {
                for (var job : gm.jobs().active()) if (job.kind().equals("function")) gm.jobs().cancel(job.id());
            }
            GmGameTests.inRealTime(second[0].isDone(), "cancelling");
            JsonObject out = ((JsonElement) second[0].join()).getAsJsonObject();
            end.run();
            int ran = out.getAsJsonObject("stopped").get("ran_lines").getAsInt();
            check(out.getAsJsonObject("stopped").get("error").getAsString().equals("Cancelled") && !out.get("ok").getAsBoolean() && ran > 0 && ran < all
                    && out.getAsJsonArray("results").size() == ran, "cancelled between two lines, saying what ran: " + ran);
        });
    }

    /**
     * A line that breaks past the call's own tick (a mod's command that throws an error) ends the function, never the server,
     * and says what ran; one undo takes back the lines of the call's tick and those of the job.
     */
    @GameTest(template = "floor", batch = "gm_decide_long_function_breaks", timeoutTicks = 20_000)
    public static void aLongFunctionThatBreaksIsOneChange(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex-breaks", UUID.randomUUID());
        byEffect(h, gm, "survival-friends", UUID.randomUUID());
        Runnable end = () -> {
            if (gm.policies().current() == before) return;
            restore(h, gm, before);
            remove(h, alex);
        };
        h.runAtTickTime(19_999, end);
        Gt.command(h.getLevel().getServer(), net.minecraft.commands.Commands.literal("gm_test_breaks").executes(c -> {
            throw new NoSuchMethodError("gm_test_breaks");
        }));
        JsonArray lines = new JsonArray();
        lines.add("give @s minecraft:bread");
        for (int i = 0; i < 2000; i++) lines.add("time query daytime");
        lines.add("give @s minecraft:bread");
        lines.add("gm_test_breaks");
        lines.add("give @s minecraft:bread");
        JsonObject p = commands(ticket(h, gm, alex, "break it"));
        p.remove("commands");
        p.add("lines", lines);
        long mark = gm.journal().list(Integer.MAX_VALUE, e -> true).asList().stream().mapToLong(e -> e.getAsJsonObject().get("id").getAsLong()).max().orElse(0);
        var call = later(gm, p);
        boolean[] undone = {false};
        java.util.concurrent.CompletableFuture<?>[] undo = {null};
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(call.isDone(), "running");
            try {
                if (!undone[0]) {
                    JsonObject stopped = call.join().getAsJsonObject().getAsJsonObject("stopped");
                    check(stopped.get("ran_lines").getAsInt() == 2002 && stopped.get("line").getAsString().equals("gm_test_breaks"), "said what ran: " + stopped);
                    check(alex.getInventory().countItem(Items.BREAD) == 2, "both before it: " + alex.getInventory().countItem(Items.BREAD));
                    JsonArray made = gm.journal().list(Integer.MAX_VALUE, e -> e.get("id").getAsLong() > mark && e.get("method").getAsString().equals("function"));
                    check(made.size() == 1, "one change: " + made);
                    undo[0] = gm.dispatch().invoke(Caller.INTERNAL, "undo", params("{\"change\":%d,\"wait\":0}", made.get(0).getAsJsonObject().get("id").getAsLong()));
                    undone[0] = true;
                }
            } catch (Exception e) {
                throw e instanceof RuntimeException r ? r : new GameTestAssertException(e.toString());
            }
            GmGameTests.inRealTime(alex.getInventory().countItem(Items.BREAD) == 0, "one undo takes both back: " + undo[0].handle((v, e) -> e != null ? e : v).getNow(null));
            end.run();
        });
    }

    /** Who loses a right while their function runs loses it for the lines still to come (an admin by their op level, taken from them). */
    @GameTest(template = "floor", batch = "gm_decide_long_function_right", timeoutTicks = 100_000)
    public static void aRightLostHalfwayEndsALongFunction(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex-lost", UUID.randomUUID());
        byEffect(h, gm, "survival-friends", UUID.randomUUID());
        Gt.op(server, alex.getGameProfile(), 3);
        ua.zentix.almighty.policy.Nodes.refresh(server);
        Runnable end = () -> {
            if (gm.policies().current() == before) return;
            Gt.deop(server, alex.getGameProfile());
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "scoreboard objectives remove gmdc_lost");
            restore(h, gm, before);
            remove(h, alex);
        };
        h.runAtTickTime(99_999, end);
        int all = 9000;
        JsonArray lines = new JsonArray();
        for (int i = 0; i < all; i++) lines.add("scoreboard players set @s gmdc_lost " + (i + 1));
        JsonObject call = commands(ticket(h, gm, alex, "count for me"));
        call.remove("commands");
        call.add("lines", lines);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "scoreboard objectives add gmdc_lost dummy");
        var score = server.getScoreboard().getOrCreatePlayerScore(alex, server.getScoreboard().getObjective("gmdc_lost"));
        var answer = later(gm, call);
        boolean[] taken = {false};
        h.onEachTick(() -> {
            if (taken[0] || answer.isDone() || score.get() == 0) return;
            taken[0] = true;
            Gt.deop(server, alex.getGameProfile());
        });
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(answer.isDone(), "running");
            try {
                check(taken[0], "it ran over ticks: " + answer.handle((v, e) -> e != null ? e.toString() : v.toString().substring(0, 200)).join());
                JsonObject out = answer.join().getAsJsonObject();
                check(!out.get("ok").getAsBoolean() && out.has("stopped"), "the rest did not run");
                JsonObject stopped = out.getAsJsonObject("stopped");
                int ran = stopped.get("ran_lines").getAsInt();
                check(stopped.get("status").getAsInt() == 403 && ran == score.get() && ran < all, "refused for the right, naming what ran: " + stopped);
            } finally {
                end.run();
            }
        });
    }

    /**
     * The right to commands itself taken halfway, while each line alone would still be allowed by effect: the function ends
     * there. It is not held for someone to adopt, since its lines would go on as whoever asked.
     */
    @GameTest(template = "floor", timeoutTicks = 100_000, batch = "gm_decide_lost_command")
    public static void commandsTakenHalfwayEndALongFunction(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "dc-alex-taken", UUID.randomUUID());
        UUID owner = UUID.randomUUID();
        byEffect(h, gm, "survival-friends", owner);
        Runnable end = () -> {
            if (gm.policies().current() == before) return;
            restore(h, gm, before);
            remove(h, alex);
        };
        h.runAtTickTime(99_999, end);
        BlockPos[] steps = {h.absolutePos(new BlockPos(1, 2, 1)), h.absolutePos(new BlockPos(2, 2, 1))};
        int all = 9000;
        JsonArray lines = new JsonArray();
        for (int i = 0; i < all; i++) lines.add("tp @s " + xyz(steps[i % 2]));
        JsonObject call = commands(ticket(h, gm, alex, "dance"));
        call.remove("commands");
        call.add("lines", lines);
        var answer = later(gm, call);
        Policy without = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n[agents.gm]\ndeny = [\"command\"]\n");
        boolean[] taken = {false};
        h.onEachTick(() -> {
            if (taken[0] || answer.isDone() || gm.jobs().active().stream().noneMatch(j -> j.kind().equals("function"))) return;
            taken[0] = true;
            gm.policies().set(without);
        });
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(answer.isDone(), "running");
            try {
                check(taken[0], "it ran over ticks");
                JsonObject out = answer.join().getAsJsonObject(), stopped = out.getAsJsonObject("stopped");
                check(!out.get("ok").getAsBoolean() && stopped != null && stopped.get("status").getAsInt() == 403
                        && stopped.get("node").getAsString().equals(ua.zentix.almighty.policy.Node.COMMAND.key()), "it ends for the right: " + stopped);
                check(stopped.get("ran_lines").getAsInt() < all && gm.held().in(call.has("scope") ? call.get("scope").getAsString() : "agent:gm").isEmpty(), "nothing is held: " + stopped);
            } finally {
                end.run();
            }
        });
    }

    /** A function call as the bridge makes it, from a thread of its own. */
    private static java.util.concurrent.CompletableFuture<JsonElement> later(GmServer gm, JsonObject p) {
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return gm.dispatch().invoke(GM, "function", p);
            } catch (RpcException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).thenCompose(f -> f);
    }
}
