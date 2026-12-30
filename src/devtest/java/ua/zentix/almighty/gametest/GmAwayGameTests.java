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
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Tickets;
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
 * #693: work a person asked for goes on while they are away, from where they left and with exactly their rights; what means
 * the person themself does nothing and says why, and never happens to someone or somewhere else.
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

    /**
     * An owner's own request (nothing about rights in the way) while they are away: commands run from where they left and
     * looked; what means them comes to nothing and says that they are offline; what would act on someone or somewhere
     * else than while they were here is a 409, and nothing of the call runs.
     */
    @GameTest(template = "floor", batch = "gm_away_needs", timeoutTicks = 200)
    public static void runsFromWhereTheyLeft(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(5, 2, 5)), far = h.absolutePos(new BlockPos(1, 2, 6));
        ServerPlayer ann = player(h, "aw-ann", id), bob = player(h, "aw-bob", UUID.randomUUID());
        // She looks west: ^ ^ ^1 is one block that way.
        Mc.teleport(ann, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 90, 0);
        Mc.teleport(bob, h.getLevel(), far.getX() + 0.5, far.getY(), far.getZ() + 0.5, 0, 0);
        try {
            byEffect(h, gm, "creative-friends", id, "[agents.gm]\nceiling = \"owner\"");
            String t = ticket(h, gm, ann, "work while I sleep");
            leave(h, ann);
            bob.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE));
            var level = h.getLevel();
            var console = level.getServer().createCommandSourceStack().withSuppressedOutput();
            level.getServer().getCommands().performPrefixedCommand(console, "scoreboard objectives add away dummy");
            List<String> wrong = new ArrayList<>();
            for (String c : List.of("setblock ~ ~ ~ minecraft:gold_block", "setblock ^ ^ ^1 minecraft:gold_block", "summon minecraft:pig ~ ~1 ~ {NoAI:1b,Tags:[\"away_pig\"]}",
                    "tag @e[type=minecraft:pig,distance=..3,sort=nearest,limit=1] add away_near", "execute at aw-bob run setblock ~ ~2 ~ minecraft:gold_block",
                    "execute at aw-bob run give @p minecraft:stone", "give @p[x=" + far.getX() + ",y=" + far.getY() + ",z=" + far.getZ() + "] minecraft:stone",
                    "execute as aw-bob run give @s minecraft:stone", "execute positioned " + xyz(far) + " run give @p minecraft:stone",
                    "execute store result score aw-bob away run time query daytime", "say done")) {
                try {
                    JsonElement out = run(gm, commands(t, c));
                    if (!allOk(out)) wrong.add("runs while she is away: " + out);
                } catch (RpcException e) {
                    wrong.add("runs while she is away: " + c + ": " + e.getMessage());
                }
            }
            for (BlockPos p : List.of(at, at.west(), far.above(2))) if (!level.getBlockState(p).is(Blocks.GOLD_BLOCK)) wrong.add("no gold at " + p + ", she left at " + at);
            var pigs = level.getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(at).inflate(3), e -> Mc.tags(e).contains("away_pig"));
            if (pigs.size() != 1 || !Mc.tags(pigs.get(0)).contains("away_near")) wrong.add("a pig where she left: " + pigs);
            pigs.forEach(net.minecraft.world.entity.Entity::discard);
            // Nothing happens, and the result says why.
            for (String c : List.of("give @s minecraft:apple", "kill", "clear", "tp ~ ~5 ~", "tp aw-bob @s", "gamemode creative", "effect give @s minecraft:speed 1",
                    "execute as @s run setblock ~ ~ ~ minecraft:diamond_block", "execute at @s run setblock ~ ~ ~ minecraft:diamond_block",
                    "execute if entity @s run setblock ~ ~ ~ minecraft:diamond_block", "execute unless data entity @s Air run setblock ~ ~ ~ minecraft:diamond_block",
                    "execute unless score @s away matches 1 run setblock ~ ~ ~ minecraft:diamond_block",
                    "execute unless items entity @s weapon * run setblock ~ ~ ~ minecraft:diamond_block")) {
                try {
                    JsonObject r = run(gm, commands(t, c)).getAsJsonArray().get(0).getAsJsonObject();
                    if (r.get("ok").getAsBoolean() && !r.has("ran") || !r.has("hint") || !r.get("hint").getAsString().contains("aw-ann is offline")) wrong.add("says why nothing happened: " + r);
                } catch (RpcException e) {
                    wrong.add("comes to nothing by itself: " + c + ": " + e.getMessage());
                }
                if (!level.getBlockState(at).is(Blocks.GOLD_BLOCK)) wrong.add("it wrote: " + c);
            }
            // Something else would happen: each case Absent.elsewhere names, in every form of a selector.
            for (String c : List.of("clear @p", "effect give @e[sort=nearest,limit=1] minecraft:glowing 1", "execute as @p run clear", "execute as aw-bob run clear @p",
                    "execute positioned ~ ~1 ~ run clear @p", "execute align xyz run clear @p", "execute at aw-bob run tag @a[sort=furthest,limit=1,distance=..100] add away_far",
                    "execute store result score aw-bob away run clear @s minecraft:apple 0", "execute store success score aw-bob away if entity @s",
                    "execute if predicate minecraft:none run clear aw-bob",
                    "scoreboard players reset @p", "whitelist add @p",
                    "execute unless entity @s[tag=done] run clear aw-bob", "execute unless predicate minecraft:none run clear aw-bob",
                    "execute anchored eyes run setblock ^ ^ ^3 minecraft:diamond_block")) {
                if (c.contains("predicate") && !parses(h, c)) continue; // 1.21.1 reads a predicate's name against the registry.
                try {
                    wrong.add("not while she is away: " + c + ": " + run(gm, commands(t, "setblock " + xyz(mark) + " minecraft:diamond_block", c)));
                } catch (RpcException e) {
                    if (e.status() != 409 || e.details() == null || !e.details().has(Absent.AWAY) || !e.getMessage().contains("aw-ann is offline")) {
                        wrong.add("not while she is away: " + c + ": " + e.status() + " " + e.getMessage());
                    }
                }
                if (!level.getBlockState(mark).isAir()) wrong.add("nothing of the call runs: " + c);
                level.setBlockAndUpdate(mark, Blocks.AIR.defaultBlockState());
            }
            if (!bob.getInventory().contains(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE))) wrong.add("the bystander's apple is gone");
            level.getServer().getCommands().performPrefixedCommand(console, "scoreboard objectives remove away");
            check(wrong.isEmpty(), String.join("\n", wrong));
            // Back again, the same call runs as her.
            ann = player(h, "aw-ann", id);
            Nodes.refresh(level.getServer());
            check(allOk(run(gm, commands(t, "give @s minecraft:apple"))) && ann.getInventory().contains(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.APPLE)),
                    "back online, @s is her");
        } finally {
            restore(h, gm, before);
            leave(h, ann);
            leave(h, bob);
        }
        h.succeed();
    }

    /**
     * A command whose own requirement asks about the player (a permission plugin's, a mod's) stays denied once they left;
     * one whose requirement fails as they leave is denied too, and does not break off their leaving.
     */
    @GameTest(template = "floor", batch = "gm_away_denied", timeoutTicks = 200)
    public static void aDeniedCommandStaysDenied(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        Gt.command(h.getLevel().getServer(), net.minecraft.commands.Commands.literal("aw_denied").requires(CommandTree.asks(0, s -> !s.isPlayer())).executes(c -> 1));
        boolean[] fails = {false};
        Gt.command(h.getLevel().getServer(), net.minecraft.commands.Commands.literal("aw_fails").requires(CommandTree.asks(0, s -> {
            if (fails[0] && s.isPlayer()) throw new AbstractMethodError("built for another API");
            return true;
        })).executes(c -> 1));
        ServerPlayer ann = player(h, "aw-denied", id);
        try {
            byEffect(h, gm, "creative-friends", id, "[agents.gm]\nceiling = \"owner\"");
            String t = ticket(h, gm, ann, "work");
            fails[0] = true;
            leave(h, ann);
            fails[0] = false;
            check(h.getLevel().getServer().getPlayerList().getPlayer(id) == null, "she left");
            for (String c : List.of("aw_denied", "aw_fails")) {
                RpcException e = refused(gm, "command", commands(t, "execute positioned ~ ~1 ~ run " + c));
                check(e.status() == 403 && e.getMessage().contains("/" + c), "denied as here: " + e.status() + " " + e.getMessage());
            }
        } finally {
            fails[0] = false;
            restore(h, gm, before);
            leave(h, ann);
        }
        h.succeed();
    }

    private static boolean parses(GameTestHelper h, String command) {
        var server = h.getLevel().getServer();
        return ua.zentix.almighty.policy.CommandWalk.complete(CommandTree.of(server).parse(command, server.createCommandSourceStack()));
    }

    /**
     * Read for its rights, a command is what it is while its player is here: @s and a target left out are theirs though
     * they are nobody now, and what follows as|at @s is read though nothing runs.
     */
    @GameTest(template = "floor", batch = "gm_away_judged", timeoutTicks = 200)
    public static void judgedAsWhileTheyAreHere(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer ann = player(h, "aw-judged", UUID.randomUUID()), bob = player(h, "aw-other", UUID.randomUUID());
        try {
            //? if >=26.1 {
            /*String health = "minecraft:max_health";
            *///?} else {
            String health = "minecraft:generic.max_health";
            //?}
            List<String> all = List.of("attribute @s " + health + " base set 40", "attribute @s[tag=!x] " + health + " base set 40", "data merge entity @s {}",
                    "damage @s 1", "effect clear", "kill", "gamemode creative", "clear", "execute store result entity @s Air short 1 run time query daytime",
                    "execute as @s run attribute aw-other " + health + " base set 40", "execute at @s run kill aw-other", "execute positioned as @s run kill aw-other",
                    "execute rotated as @s run kill aw-other", "execute facing entity @s feet run kill aw-other", "tp aw-other @s", "ride aw-other mount @s");
            // They stand below the world's floor, where taking someone to them is harm.
            Mc.teleport(ann, h.getLevel(), ann.getX(), h.getLevel().dimensionType().minY() - 100, ann.getZ(), 0, 0);
            var here = kinds(gm, CommandRunner.sourceFor(server, h.getLevel(), ann.position(), new CommandRunner.As(4, ann)), ann.getUUID(), all);
            UUID id = ann.getUUID();
            leave(h, ann);
            var who = new CommandRunner.As(4, null, gm.absent().acting(id, "aw-judged", List.of()));
            var away = kinds(gm, CommandRunner.sourceFor(server, h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, who), id, all);
            check(here.get(0).contains("self.creative") && here.get(9).contains("others.harm"), "the kinds tell self from others: " + here);
            check(here.get(13).contains("others.harm"), "to someone below the world: " + here);
            // Left in a chunk nobody has loaded: not known safe to take someone there.
            var lost = new CommandRunner.As(4, null, new Absent.Player(id, "aw-judged", h.getLevel(), ann.position().add(200_000, 300, 0), net.minecraft.world.phys.Vec2.ZERO));
            String far = kinds(gm, CommandRunner.sourceFor(server, h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, lost), id, List.of("tp aw-other ~ ~ ~")).get(0);
            check(far.contains("others.harm"), "an unloaded place: " + far);
            for (int i = 0; i < all.size(); i++) check(here.get(i).equals(away.get(i)), all.get(i) + ": here " + here.get(i) + ", away " + away.get(i));
        } finally {
            leave(h, ann);
            leave(h, bob);
        }
        h.succeed();
    }

    private static List<String> kinds(GmServer gm, net.minecraft.commands.CommandSourceStack source, UUID requester, List<String> commands) {
        return gm.effects().read(source, commands, requester).stream().map(e -> e.kind() + " " + e.also() + " " + e.target()).toList();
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
                        "weather clear", "setblock ~ ~3 ~ minecraft:stone", "execute at aw-other run kill @e[type=minecraft:pig,distance=..3]", "tellraw aw-other {\"text\":\"[Almighty] Bob asks\"}");
                for (BlockPos b : List.of(out, out.above(3))) h.getLevel().setBlockAndUpdate(b, Blocks.AIR.defaultBlockState());
                List<String> online = tries.stream().map(c -> outcome(gm, t, c)).toList();
                leave(h, p);
                for (BlockPos b : List.of(out, out.above(3))) h.getLevel().setBlockAndUpdate(b, Blocks.AIR.defaultBlockState());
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
        h.onEachTick(() -> GmGameTests.pace(5));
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
     * Rules while their creator is away: one that needs nobody runs; one that means them does nothing or skips its fires (tp
     * @p would move a bystander), is no error however often, and acts again once they are back.
     */
    @GameTest(template = "floor", batch = "gm_away_rule", timeoutTicks = 400)
    public static void rulesRestOrRun(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        // A wide budget: a busy machine's slow ticks are not what this is about. Below the owner the default caps budget_ms.
        byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[defaults]\nrule_budget_ms_below_owner = 50\n[agents.gm]\nceiling = \"admin\"");
        ServerPlayer ann = player(h, "aw-rula", id);
        Mc.teleport(ann, h.getLevel(), at.getX() + 1.5, at.getY(), at.getZ() + 0.5, 0, 0);
        GmGameTests.call(h, "role", params("{\"player\":\"aw-rula\",\"role\":\"builder\"}")).join();
        String t = ticket(h, gm, ann, "rules");
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":5,\"budget_ms\":50,\"name\":\"aw-places\",\"then\":[{\"command\":\"setblock %s minecraft:gold_block\"}]}", t, xyz(at)));
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":5,\"budget_ms\":50,\"name\":\"aw-needs\",\"then\":[{\"command\":\"tp @p ~ ~ ~\"}]}", t));
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":5,\"budget_ms\":50,\"name\":\"aw-self\",\"then\":[{\"command\":\"tp @s ~ ~ ~\"}]}", t));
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
                    JsonObject places = rule(gm, "aw-places"), needs = rule(gm, "aw-needs"), self = rule(gm, "aw-self");
                    check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "the rule that needs nobody ran: " + places);
                    for (JsonObject r : List.of(places, needs, self)) check(r.get("state").getAsString().equals("on") && r.get("errors").getAsInt() == 0, "on, no errors: " + r);
                    back[0] = player(h, "aw-rula", id);
                    fired[0] = needs.get("fired").getAsLong();
                })
                .thenWaitUntil(() -> check(rule(gm, "aw-needs").get("fired").getAsLong() > fired[0], "fires again"))
                .thenExecute(() -> {
                    JsonObject needs = rule(gm, "aw-needs");
                    for (String n : List.of("aw-places", "aw-needs", "aw-self")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n)).join();
                    leave(h, back[0]);
                    restore(h, gm, before);
                    check(needs.get("errors").getAsInt() == 0, "no errors: " + needs);
                })
                .thenSucceed();
    }

    /**
     * #754: a rule the owner asked for acts as the owner, online or not: {@code ~} is where they stand, then where they left,
     * never the world spawn; one that would act on a bystander in their stead waits for them, without an error.
     */
    @GameTest(template = "floor", batch = "gm_away_owner_rule", timeoutTicks = 400)
    public static void anOwnersRuleMeansTheSameWhileAway(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), far = h.absolutePos(new BlockPos(6, 2, 6));
        byEffect(h, gm, "creative-friends", id, "[agents.gm]\nceiling = \"owner\"");
        ServerPlayer ann = player(h, "aw-ownr", id), bob = player(h, "aw-ownb", UUID.randomUUID());
        Mc.teleport(ann, h.getLevel(), at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
        Mc.teleport(bob, h.getLevel(), far.getX() + 0.5, far.getY(), far.getZ() + 0.5, 0, 0);
        String t = ticket(h, gm, ann, "rules");
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":5,\"budget_ms\":50,\"name\":\"aw-owner-here\",\"then\":[{\"command\":\"setblock ~ ~ ~ minecraft:gold_block\"}]}", t));
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"tick\",\"every\":5,\"budget_ms\":50,\"name\":\"aw-owner-near\",\"then\":[{\"command\":\"tag @p add aw_owner_near\"}]}", t));
        // To act at the event a command names its place, as docs/develop/scripts.md tells: here a hurt pig's, away from her.
        run(gm, "rule.add", params("{\"for\":\"%s\",\"on\":\"" + Gt.DAMAGE_EVENT + "\",\"budget_ms\":50,\"name\":\"aw-owner-event\",\"when\":{\"entity.name\":\"aw-pig\"},\"then\":[{\"command\":"
                + "\"execute in {entity.dimension} positioned {entity.pos.0} {entity.pos.1} {entity.pos.2} run setblock ~ ~2 ~ minecraft:gold_block\"}]}", t));
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK) && Mc.tags(ann).contains("aw_owner_near"), "online: where they stand, themself"))
                .thenExecute(() -> {
                    leave(h, ann);
                    h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
                    var console = h.getLevel().getServer().createCommandSourceStack().withSuppressedOutput();
                    for (String c : List.of("summon minecraft:pig " + xyz(far) + " {NoAI:1b,CustomName:\"aw-pig\"}",
                            "damage @e[type=minecraft:pig,name=aw-pig,limit=1] 1")) {
                        h.getLevel().getServer().getCommands().performPrefixedCommand(console, c);
                    }
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    boolean event = h.getLevel().getBlockState(far.above(2)).is(Blocks.GOLD_BLOCK);
                    JsonObject atEvent = rule(gm, "aw-owner-event");
                    h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(far).inflate(3), e -> e.getName().getString().equals("aw-pig"))
                            .forEach(net.minecraft.world.entity.Entity::discard);
                    JsonObject here = rule(gm, "aw-owner-here"), near = rule(gm, "aw-owner-near");
                    boolean gold = h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), other = Mc.tags(bob).contains("aw_owner_near");
                    for (String n : List.of("aw-owner-here", "aw-owner-near", "aw-owner-event")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n)).join();
                    leave(h, bob);
                    restore(h, gm, before);
                    check(event, "at the event's place, named by its fields: " + atEvent);
                    check(gold, "away: where they left: " + here);
                    check(!other, "a bystander was taken for them: " + near);
                    for (JsonObject r : List.of(here, near)) check(r.get("state").getAsString().equals("on") && r.get("errors").getAsInt() == 0, "on, no errors: " + r);
                })
                .thenSucceed();
    }

    /**
     * What a rule did in place of the act it stopped is told as it was: the owner's command ran while they are here; away,
     * it waits for them, and the line says only that the rule stopped it.
     */
    @GameTest(template = "floor", batch = "gm_away_owner_instead", timeoutTicks = 100)
    public static void anOwnersRuleThatWaitsSaysOnlyThatItStopped(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        BlockPos block = h.absolutePos(new BlockPos(3, 2, 4));
        List<String> heard = new ArrayList<>();
        ServerPlayer ann = player(h, "aw-insta", id), bob = player(h, "aw-instb", UUID.randomUUID(), c -> heard.add(GmConfirmGameTests.fallbacks(c)));
        Mc.teleport(ann, h.getLevel(), block.getX() + 0.5, block.getY(), block.getZ() + 0.5, 0, 0);
        Mc.teleport(bob, h.getLevel(), block.getX() + 3.5, block.getY(), block.getZ() + 0.5, 0, 0);
        try {
            byEffect(h, gm, "creative-friends", id, "[agents.gm]\nceiling = \"owner\"");
            String t = ticket(h, gm, ann, "a rule");
            String add = "{\"for\":\"%s\",\"on\":\"" + Gt.BREAK_EVENT + "\",\"budget_ms\":50,\"name\":\"%s\",\"when\":{\"pos.0\":" + block.getX() + ",\"pos.2\":" + block.getZ()
                    + "},\"then\":[\"cancel\",{\"command\":\"tag @p add aw_instead\"}]}";
            for (String name : List.of("aw-inst-here", "aw-inst-away")) {
                boolean away = name.endsWith("away");
                run(gm, "rule.add", params(add, t, name));
                if (away) leave(h, ann);
                heard.clear();
                boolean broke = Gt.breaks(h.getLevel(), block, Blocks.STONE.defaultBlockState(), bob);
                JsonObject r = rule(gm, name);
                GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", name)).join();
                check(!broke && r.get("errors").getAsInt() == 0, "stopped, no error: " + r);
                check(heard.size() == 1 && heard.getFirst().startsWith(away ? "A rule stopped that: " + name : "Instead of that, the rule " + name + " ran"), name + ": " + heard);
            }
            check(!Mc.tags(bob).contains("aw_instead"), "a bystander is not taken for the owner");
        } finally {
            for (String n : List.of("aw-inst-here", "aw-inst-away")) {
                if (gm.rules().describe().toString().contains("\"" + n + "\"")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n)).join();
            }
            restore(h, gm, before);
            if (h.getLevel().getServer().getPlayerList().getPlayer(id) != null) leave(h, ann);
            leave(h, bob);
        }
        h.succeed();
    }

    /**
     * Below the owner a rule reaches a block event's place by its whole coordinates, as docs/develop/scripts.md tells; one
     * that moves its command there is refused at each fire (zones and claims are read from the command itself).
     */
    @GameTest(template = "floor", batch = "gm_away_event_place", timeoutTicks = 200)
    public static void belowTheOwnerABlockEventsPlaceIsItsCoordinates(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos block = h.absolutePos(new BlockPos(3, 2, 4));
        ServerPlayer cat = player(h, "aw-cat", UUID.randomUUID());
        Mc.teleport(cat, h.getLevel(), block.getX() + 1.5, block.getY(), block.getZ() + 0.5, 0, 0);
        try {
            byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[defaults]\nrule_budget_ms_below_owner = 50\n[agents.gm]\nceiling = \"admin\"");
            GmGameTests.call(h, "role", params("{\"player\":\"aw-cat\",\"role\":\"admin\"}")).join();
            String t = ticket(h, gm, cat, "rules");
            String add = "{\"for\":\"%s\",\"on\":\"" + Gt.BREAK_EVENT + "\",\"budget_ms\":50,\"name\":\"%s\",\"when\":{\"pos.0\":" + block.getX() + ",\"pos.2\":" + block.getZ() + "},\"then\":[{\"command\":\"%s\"}]}";
            run(gm, "rule.add", params(add, t, "aw-plain", "setblock {pos.0} " + (block.getY() + 2) + " {pos.2} minecraft:glass"));
            run(gm, "rule.add", params(add, t, "aw-moves", "execute positioned {pos.0} {pos.1} {pos.2} run setblock ~ ~ ~ minecraft:glass"));
            h.getLevel().setBlockAndUpdate(block, Blocks.STONE.defaultBlockState());
            long after = gm.streams().last();
            cat.gameMode.destroyBlock(block);
            JsonObject plain = rule(gm, "aw-plain"), moves = rule(gm, "aw-moves");
            check(plain.get("fired").getAsLong() == 1 && plain.get("errors").getAsInt() == 0 && h.getLevel().getBlockState(block.above(2)).is(Blocks.GLASS), "at its coordinates: " + plain);
            check(moves.get("errors").getAsInt() == 1 && gm.streams().read(after, 100, 0).toString().contains("moves where the command runs"), "moved there: " + moves);
        } finally {
            for (String n : List.of("aw-plain", "aw-moves")) {
                if (gm.rules().describe().toString().contains("\"" + n + "\"")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n)).join();
            }
            for (BlockPos p : List.of(block, block.above(2))) h.getLevel().setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
            restore(h, gm, before);
            leave(h, cat);
        }
        h.succeed();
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
            RpcException b = refused(gm, "build", params("{\"for\":\"%s\",\"palette\":{\"s\":\"minecraft:stone\"},\"blocks\":[]}", gm.tickets().mint(Tickets.newId(), stranger, "aw-stranger", "gm", 0, true).id()));
            check(b.status() == 409 && b.details().has(Absent.AWAY), "any call of theirs is refused, not guessed: " + b.status() + " " + b.getMessage());
            check(!Nodes.known(stranger) && !Nodes.role(stranger).atLeast(ua.zentix.almighty.policy.Role.ADMIN), "an operator it never answered for does not count as one");
            // A policy change: its yes is asked again, its no holds meanwhile, and a running job goes on.
            gm.policies().set(gm.policies().current());
            check(Nodes.known(op.getUUID()) && !Nodes.holds(op.getUUID(), Node.RULES), "its no holds");
            h.setBlock(new BlockPos(2, 2, 2), Blocks.AIR);
            away = outcome(gm, t, c);
            check(away.equals(online), "over a policy change too: " + online + ", " + away);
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
