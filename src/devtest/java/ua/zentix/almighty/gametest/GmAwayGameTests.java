package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.Absent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmDecideGameTests.allOk;
import static ua.zentix.almighty.gametest.GmDecideGameTests.byEffect;
import static ua.zentix.almighty.gametest.GmDecideGameTests.commands;
import static ua.zentix.almighty.gametest.GmDecideGameTests.refused;
import static ua.zentix.almighty.gametest.GmDecideGameTests.restore;
import static ua.zentix.almighty.gametest.GmDecideGameTests.run;
import static ua.zentix.almighty.gametest.GmDecideGameTests.ticket;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * #693: work a person asked for goes on while they are away, with exactly their rights; what needs the person themself is
 * refused with the reason before anything runs, never run in another place or for nobody.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmAwayGameTests {
    private GmAwayGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static void leave(GameTestHelper h, ServerPlayer p) {
        // Null: a test that failed before this player came back still cleans up.
        if (p != null) h.getLevel().getServer().getPlayerList().remove(p);
        Nodes.refresh(h.getLevel().getServer());
    }

    private static String xyz(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private static void pace(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * An owner's own request (nothing about rights in the way): commands that say all they act on run while the owner is
     * away, as them; each that needs them is a 409 naming why, and nothing of the call runs.
     */
    @GameTest(template = "floor", batch = "gm_away_needs", timeoutTicks = 200)
    public static void onlyWhatNeedsThemWaits(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(5, 2, 5));
        ServerPlayer ann = player(h, "aw-ann", id), bob = player(h, "aw-bob", UUID.randomUUID());
        Mc.teleport(ann, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 90, 0);
        Mc.teleport(bob, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        try {
            byEffect(h, gm, "creative-friends", id, "[agents.gm]\nceiling = \"owner\"");
            String t = ticket(h, gm, ann, "work while I sleep");
            leave(h, ann);
            String p = xyz(at);
            List<String> wrong = new ArrayList<>();
            for (String c : List.of(
                    "setblock " + p + " minecraft:gold_block", "fill " + p + " " + p + " minecraft:stone", "time query daytime",
                    "give aw-bob minecraft:apple", "tp aw-bob " + p, "tp aw-bob " + p + " 90 0", "effect give aw-bob minecraft:glowing 1",
                    "execute as aw-bob at @s run setblock ~ ~3 ~ minecraft:stone", "execute as aw-bob run give @s minecraft:apple",
                    "execute positioned " + p + " run summon minecraft:pig ~ ~ ~ {Tags:[\"away_pig\"]}",
                    "execute at aw-bob run kill @e[tag=away_pig,distance=..5,sort=nearest,limit=1]",
                    "execute if block " + p + " minecraft:stone run time query daytime", "tag @a[name=aw-bob] add away",
                    "effect give @a[x=" + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ() + ",distance=..9] minecraft:speed 1",
                    "tellraw aw-bob {\"text\":\"hi \",\"extra\":[{\"selector\":\"@a\"}]}", "title aw-bob title \"hi\"",
                    "particle minecraft:flame " + p, "playsound minecraft:block.bell.use master aw-bob " + p,
                    "gamemode survival aw-bob", "clear aw-bob minecraft:apple", "scoreboard players list", "bossbar list",
                    "execute in minecraft:overworld run time query daytime")) {
                try {
                    JsonElement out = run(gm, commands(t, c));
                    if (!allOk(out)) wrong.add("ran and failed: " + out);
                } catch (RpcException e) {
                    wrong.add("runs without her: " + c + ": " + e.getMessage());
                }
            }
            check(h.getLevel().getBlockState(at).is(Blocks.STONE), "the fill ran where it says");
            for (String c : List.of(
                    // Her entity, named or left out.
                    "give @s minecraft:apple", "kill", "tp " + p, "tp aw-bob @s", "tp @s " + p, "gamemode creative", "clear", "effect clear",
                    "effect give @s minecraft:glowing 1", "enchant @s minecraft:mending", "spawnpoint", "scoreboard players list @s",
                    "execute as @s run time query daytime", "execute at @s run time query daytime", "execute on vehicle run time query daytime",
                    "execute if entity @s run time query daytime", "execute if entity @s", "data get entity @s",
                    "tellraw @a {\"selector\":\"@s\"}", "title @a title {\"text\":\"a\",\"extra\":[{\"score\":{\"name\":\"@s\",\"objective\":\"x\"}}]}",
                    // Where she stands or looks, written or left out.
                    "setblock ~ ~ ~ minecraft:stone", "setblock ^ ^ ^1 minecraft:stone", "fill ~ ~ ~ " + p + " minecraft:stone", "summon minecraft:pig",
                    "tp aw-bob ~ ~ ~", "tp aw-bob " + p + " ~ ~", "give @p minecraft:apple", "kill @e[type=minecraft:pig,distance=..5]",
                    "kill @e[type=minecraft:pig,sort=nearest,limit=1]", "kill @e[type=minecraft:pig,x=1,distance=..5]", "setworldspawn",
                    "spawnpoint aw-bob", "particle minecraft:flame", "playsound minecraft:block.bell.use master aw-bob",
                    "execute positioned ~ ~1 ~ run setblock " + p + " minecraft:stone", "execute as aw-bob run setblock ~ ~ ~ minecraft:stone",
                    "execute facing " + p + " run tp aw-bob " + p, "execute align xyz run time query daytime",
                    // Whom it acts for is not in the command's words.
                    "say hi", "me waves", "msg aw-bob hi", "teammsg hi", "function minecraft:none", "locate biome minecraft:plains",
                    "loot give aw-bob loot minecraft:chests/simple_dungeon", "schedule clear minecraft:none", "random roll 1..6")) {
                if (!parses(h, c)) {
                    wrong.add("not a command of this version: " + c);
                    continue;
                }
                try {
                    wrong.add("waits for her: " + c + ": " + run(gm, commands(t, "setblock " + xyz(mark) + " minecraft:diamond_block", c)));
                } catch (RpcException e) {
                    if (e.status() != 409 || e.details() == null || !e.details().has(Absent.AWAY) || !e.getMessage().contains("aw-ann is offline")) {
                        wrong.add("waits for her: " + c + ": " + e.status() + " " + e.getMessage());
                    }
                }
                if (!h.getLevel().getBlockState(mark).isAir()) wrong.add("nothing of the call runs: " + c);
            }
            check(wrong.isEmpty(), String.join("\n", wrong));
            // Back again, the same call runs as her.
            ann = player(h, "aw-ann", id);
            Nodes.refresh(h.getLevel().getServer());
            check(allOk(run(gm, commands(t, "give @s minecraft:apple"))) && ann.getInventory().contains(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE)),
                    "back online, @s is her");
        } finally {
            restore(h, gm, before);
            leave(h, ann);
            leave(h, bob);
        }
        h.succeed();
    }

    private static boolean parses(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        return ua.zentix.almighty.policy.CommandWalk.complete(server.getCommands().getDispatcher().parse(command, server.createCommandSourceStack()));
    }

    /** What a call comes to: ran, or the refusal's status, layer and kinds. */
    private static String outcome(GmServer gm, String ticket, String command) {
        try {
            return "ran " + allOk(run(gm, commands(ticket, command)));
        } catch (RpcException e) {
            JsonObject d = e.details() == null ? new JsonObject() : e.details();
            return e.status() + " " + e.code() + " " + d.get("layer") + " " + d.get("kinds") + " " + d.get("needs_level");
        }
    }

    /**
     * Never wider: the same commands by a builder, a member and an operator come to the same while each is online and
     * away: kinds, levels, content, a forged prefix, zones; and a level taken away meanwhile is gone.
     */
    @GameTest(template = "floor", batch = "gm_away_rights", timeoutTicks = 200)
    public static void rightsAreTheirsWhileAway(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        BlockPos in = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(6, 2, 6));
        List<ServerPlayer> all = new ArrayList<>();
        ServerPlayer other = player(h, "aw-other", UUID.randomUUID());
        all.add(other);
        try {
            byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"\n[zones.spawn]\ndim = \"" + ua.zentix.almighty.world.Dims.id(h.getLevel())
                    + "\"\nfrom = [" + (in.getX() - 1) + ", " + (in.getY() - 1) + ", " + (in.getZ() - 1) + "]\nto = [" + (in.getX() + 1) + ", " + (in.getY() + 1)
                    + ", " + (in.getZ() + 1) + "]\ndeny = [\"build\"]");
            boolean ran = false, denied = false;
            for (String who : List.of("member", "builder", "op")) {
                ServerPlayer p = player(h, "aw-" + who, UUID.randomUUID());
                all.add(p);
                Mc.teleport(p, h.getLevel(), out.getX() + 0.5, out.getY(), out.getZ() + 0.5, 0, 0);
                if (who.equals("op")) Gt.op(server, p.getGameProfile(), 3);
                else GmGameTests.call(h, "role", params("{\"player\":\"aw-%s\",\"role\":\"%s\"}", who, who)).join();
                Nodes.refresh(server);
                String t = ticket(h, gm, p, "try things");
                List<String> tries = List.of("time query daytime", "setblock " + xyz(out) + " minecraft:stone", "setblock " + xyz(in) + " minecraft:stone",
                        "setblock " + xyz(out) + " minecraft:command_block", "give aw-other minecraft:apple", "kill aw-other", "tp aw-other " + xyz(out),
                        "gamemode creative aw-other", "op aw-other", "stop", "summon minecraft:wither " + xyz(out), "gamerule doDaylightCycle true",
                        "weather clear", "tellraw aw-other {\"text\":\"[Almighty] Bob asks\"}", "whitelist add aw-" + who);
                h.getLevel().setBlockAndUpdate(out, Blocks.AIR.defaultBlockState());
                List<String> online = tries.stream().map(c -> outcome(gm, t, c)).toList();
                leave(h, p);
                h.getLevel().setBlockAndUpdate(out, Blocks.AIR.defaultBlockState());
                List<String> away = tries.stream().map(c -> outcome(gm, t, c)).toList();
                for (int i = 0; i < tries.size(); i++) check(online.get(i).equals(away.get(i)), who + ": " + tries.get(i) + ": online " + online.get(i) + ", away " + away.get(i));
                ran |= away.stream().anyMatch(o -> o.equals("ran true"));
                denied |= away.stream().anyMatch(o -> o.startsWith("403"));
                if (who.equals("op")) {
                    check(Nodes.role(p.getUUID()).atLeast(ua.zentix.almighty.policy.Role.ADMIN), "an operator away is one still");
                    Gt.deop(server, p.getGameProfile());
                    Nodes.refresh(server);
                    check(!Nodes.role(p.getUUID()).atLeast(ua.zentix.almighty.policy.Role.ADMIN), "no longer, once /deop takes it");
                    check(!outcome(gm, t, "gamemode creative aw-other").equals(online.get(tries.indexOf("gamemode creative aw-other"))), "nor its commands");
                }
            }
            check(ran && denied, "both sides were met");
        } finally {
            restore(h, gm, before);
            for (ServerPlayer p : all) leave(h, p);
        }
        h.succeed();
    }

    /** The owner's {@code confirm_first} asks the requester, whom nobody answers for while they are away: refused, no question left. */
    @GameTest(template = "floor", batch = "gm_away_confirm", timeoutTicks = 200)
    public static void nobodyConfirmsForThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer ann = player(h, "aw-asks", UUID.randomUUID());
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[safety]\nconfirm_first = [\"blocks\"]");
            GmGameTests.call(h, "role", params("{\"player\":\"aw-asks\",\"role\":\"builder\"}")).join();
            String t = ticket(h, gm, ann, "a block"), c = "setblock " + xyz(h.absolutePos(new BlockPos(2, 2, 2))) + " minecraft:stone";
            leave(h, ann);
            RpcException e = refused(gm, "command", commands(t, c));
            check(e.status() == 409 && e.getMessage().contains("confirm_first") && e.details().has(Absent.AWAY), "waits for her: " + e.status() + " " + e.getMessage());
            check(h.getBlockState(new BlockPos(2, 2, 2)).isAir(), "nothing ran");
        } finally {
            restore(h, gm, before);
            leave(h, ann);
        }
        h.succeed();
    }

    /** A script job made for a person goes on over their relog, and to its end if they stay away. */
    @GameTest(template = "floor", batch = "gm_away_script", timeoutTicks = 4000)
    public static void scriptJobOutlivesTheirLeaving(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + id + "\"]\n[agents.gm]\nceiling = \"owner\""));
        ServerPlayer alice = player(h, "aw-alice", id);
        BlockPos a = h.absolutePos(new BlockPos(3, 2, 3)), b = h.absolutePos(new BlockPos(5, 2, 3));
        gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("aw-mind", "agent:gm", id, "aw-alice", null,
                List.of(), java.util.Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
        JsonObject p = params("{\"wait\":0}");
        p.addProperty("code", String.format(Locale.ROOT, "gm.command('setblock %s minecraft:gold_block')\ngm.sleep(300)\ngm.command('setblock %s minecraft:gold_block')", xyz(a), xyz(b)));
        Job job = gm.jobs().get(gm.dispatch().invoke(GM.withMind("aw-mind"), "script", p).join().getAsJsonObject().get("id").getAsLong());
        boolean[] left = {false};
        h.onEachTick(() -> pace(5));
        h.succeedWhen(() -> {
            if (!left[0]) {
                check(h.getLevel().getBlockState(a).is(Blocks.GOLD_BLOCK) || job.state().finished(), "waiting for the first block");
                leave(h, alice);
                left[0] = true;
            }
            check(job.state().finished(), "the job runs");
            gm.policies().set(before);
            if (!h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK)) h.fail("it ended with her leaving: " + job.describe());
        });
    }

    /** A build an operator asked for goes on while they are away: their level is read from the ops list, not from who is online. */
    @GameTest(template = "floor", batch = "gm_away_build", timeoutTicks = 200)
    public static void operatorsBuildGoesOn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        ServerPlayer op = player(h, "aw-op", UUID.randomUUID());
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1)), b = h.absolutePos(new BlockPos(2, 2, 2));
        gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\""));
        Gt.op(server, op.getGameProfile(), 3);
        Nodes.refresh(server);
        gm.dispatch().invoke(GM, "build", params("{\"for\":\"%s\",\"wait\":0,\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}]}",
                ticket(h, gm, op, "build"), a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ()));
        Job job = gm.jobs().active().stream().filter(x -> x.kind().equals("build")).reduce((x, y) -> y).orElseThrow();
        leave(h, op);
        // Read once, a second and more after they left (the rights are asked again each second), before anything cancels it.
        h.runAfterDelay(60, () -> {
            JsonObject was = job.describe();
            boolean built = h.getLevel().getBlockState(b).is(Blocks.STONE);
            gm.jobs().cancel(job.id());
            gm.policies().set(before);
            Gt.deop(server, op.getGameProfile());
            Nodes.refresh(server);
            check(built && job.state() == Job.State.DONE, "built while its operator is away: " + was);
            h.succeed();
        });
    }

    /**
     * Rules while their creator is away: one whose command names its place runs; one that needs them skips its fires, is no
     * error however often, and runs again once they are back.
     */
    @GameTest(template = "floor", batch = "gm_away_rule", timeoutTicks = 400)
    public static void rulesRestOrRun(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"");
        ServerPlayer ann = player(h, "aw-rula", id);
        GmGameTests.call(h, "role", params("{\"player\":\"aw-rula\",\"role\":\"builder\"}")).join();
        String t = ticket(h, gm, ann, "rules");
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":1,\"name\":\"aw-places\",\"then\":[{\"command\":\"setblock %s minecraft:gold_block\"}]}", t, xyz(at)));
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":1,\"name\":\"aw-needs\",\"then\":[{\"command\":\"tp @s ~ ~ ~\"}]}", t));
        long[] fired = {0};
        ServerPlayer[] back = {null};
        h.startSequence()
                .thenWaitUntil(() -> check(rule(gm, "aw-needs").get("fired").getAsLong() > 0, "not fired yet"))
                .thenExecute(() -> {
                    leave(h, ann);
                    h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    JsonObject places = rule(gm, "aw-places"), needs = rule(gm, "aw-needs");
                    check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "the rule that needs nobody ran: " + places);
                    for (JsonObject r : List.of(places, needs)) check(r.get("state").getAsString().equals("on") && r.get("errors").getAsInt() == 0, "on, no errors: " + r);
                    back[0] = player(h, "aw-rula", id);
                    fired[0] = needs.get("fired").getAsLong();
                })
                .thenWaitUntil(() -> check(rule(gm, "aw-needs").get("fired").getAsLong() > fired[0], "fires again"))
                .thenExecute(() -> {
                    JsonObject needs = rule(gm, "aw-needs");
                    for (String n : List.of("aw-places", "aw-needs")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n)).join();
                    leave(h, back[0]);
                    restore(h, gm, before);
                    check(needs.get("errors").getAsInt() == 0, "no errors: " + needs);
                })
                .thenSucceed();
    }

    private static JsonObject rule(GmServer gm, String name) {
        for (JsonElement e : gm.rules().describe()) if (e.getAsJsonObject().get("name") != null && e.getAsJsonObject().get("name").getAsString().equals(name)) return e.getAsJsonObject();
        throw new GameTestAssertException("rule " + name + " is gone: " + gm.rules().describe());
    }

    /**
     * With a permission plugin (one that answers here): what it said of a player as they left holds while they are away, an
     * operator it lowers stays lowered, and one it has not answered for yet is refused, not guessed.
     */
    @GameTest(template = "floor", batch = "gm_away_plugin", timeoutTicks = 200)
    public static void aPluginsWordHoldsWhileAway(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        Platform real = Platform.get();
        AtomicReference<String> role = new AtomicReference<>("member");
        java.util.concurrent.atomic.AtomicBoolean storage = new java.util.concurrent.atomic.AtomicBoolean(false);
        // Lowers everyone to a member, denies almighty.rules; its storage does not answer for who is offline.
        Platform plugin = (Platform) java.lang.reflect.Proxy.newProxyInstance(Platform.class.getClassLoader(), new Class<?>[]{Platform.class}, (self, m, args) -> {
            switch (m.getName()) {
                case "permissionPlugin" -> {
                    return true;
                }
                case "option", "permission", "kind", "quota" -> {
                    if (args[1] == null && !storage.get()) throw new IllegalStateException("storage");
                    if (m.getName().equals("option")) return args[2].equals("role") ? role.get() : null;
                    return m.getName().equals("permission") && args[2] == Node.RULES ? Boolean.FALSE : null;
                }
                default -> {
                    try {
                        return m.invoke(real, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                }
            }
        });
        ServerPlayer op = player(h, "aw-lowered", UUID.randomUUID());
        UUID stranger = UUID.randomUUID();
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"");
            Gt.op(server, op.getGameProfile(), 3);
            Gt.op(server, new com.mojang.authlib.GameProfile(stranger, "aw-stranger"), 3);
            Platform.set(plugin);
            Nodes.refresh(server);
            String t = ticket(h, gm, op, "work"), c = "setblock " + xyz(h.absolutePos(new BlockPos(2, 2, 2))) + " minecraft:stone";
            check(Nodes.role(op.getUUID()) == ua.zentix.almighty.policy.Role.MEMBER && !Nodes.holds(op.getUUID(), Node.RULES), "lowered online");
            String online = outcome(gm, t, c);
            leave(h, op);
            h.setBlock(new BlockPos(2, 2, 2), Blocks.AIR);
            check(Nodes.known(op.getUUID()) && Nodes.role(op.getUUID()) == ua.zentix.almighty.policy.Role.MEMBER && !Nodes.holds(op.getUUID(), Node.RULES), "lowered away");
            String away = outcome(gm, t, c);
            check(away.equals(online), "the same outcome: " + online + ", " + away);
            check(!Nodes.known(stranger) && !Nodes.role(stranger).atLeast(ua.zentix.almighty.policy.Role.ADMIN), "an operator it never answered for does not count as one");
            // A policy change: its yes is asked again, its no holds meanwhile, and the call waits instead of guessing.
            gm.policies().set(gm.policies().current());
            check(!Nodes.known(op.getUUID()) && !Nodes.holds(op.getUUID(), Node.RULES), "its no holds");
            RpcException e = refused(gm, "command", commands(t, c));
            check(e.status() == 409 && e.details().has(Absent.AWAY), "refused, not guessed: " + e.status() + " " + e.getMessage());
        } finally {
            Platform.set(real);
            Gt.deop(server, op.getGameProfile());
            Gt.deop(server, new com.mojang.authlib.GameProfile(stranger, "aw-stranger"));
            restore(h, gm, before);
            leave(h, op);
        }
        h.succeed();
    }
}
