package ua.zentix.almighty.gametest;

import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Who may run {@code /almighty}'s owner subcommands, through the server's own command path (typed, {@code execute},
 * functions). From 26.4 the game's parse sees only a permission level, so these checks run when the command does
 * ({@code platform/CommandTree}); on every version the promise is one: an operator who is not an owner cannot make
 * themselves one.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmOwnerCommandGameTests {
    private GmOwnerCommandGameTests() {}

    /** Every owner-only subcommand under /almighty (a new one is caught by the test) and its command lines. */
    private static final Set<String> OWNER_ONLY = Set.of("owner", "agent", "script", "policy", "revoke", "export", "import", "grants");

    private static final List<String> OWNER_LINES = List.of("owner add oc-mallory", "owner remove oc-owner", "agent add oc-agent", "agent remove gm",
            "script approve oc", "script revoke oc", "script list", "policy undo", "revoke gm", "export", "import oc.zip", "grants", "grants clear others.harm",
            "approve 0000", "approve 0000 oc-agent", "approve 0000 oc-agent owner", "approve 0000 oc-agent owner oc-mallory",
            "voice key elevenlabs 0123456789abcdef0123456789abcdef", "voice key clear");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** Runs {@code command} as the server runs a typed one; whether the command itself was executed (its result aside). */
    private static boolean ran(CommandSourceStack source, String command) {
        boolean[] ran = {false};
        source.getServer().getCommands().performPrefixedCommand(source.withSuppressedOutput().withCallback((ok, result) -> ran[0] |= ok), command);
        return ran[0];
    }

    private static Policy ownedBy(UUID owner) throws Policy.Invalid {
        return Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n");
    }

    @GameTest(template = "floor", batch = "gm_owner_commands_operator")
    public static void operatorIsNotAnOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "oc-owner", owner), mallory = player(h, "oc-mallory", UUID.randomUUID());
        try {
            gm.policies().set(ownedBy(owner));
            Policy owned = gm.policies().current();
            CommandSourceStack op = Mc.withLevel(mallory.createCommandSourceStack(), 4);
            check(ran(op, "almighty agents"), "the operator does run a level-4 subcommand");
            for (String line : OWNER_LINES) {
                for (String how : List.of("", "execute as oc-owner run ", "execute as oc-owner at @s run ", "execute as @a run ", "execute as @e run ",
                        "execute as oc-owner run execute as @s run ", "execute summon minecraft:armor_stand run ", "execute in minecraft:overworld run ",
                        "return run ", "execute as oc-owner run return run ")) {
                    check(!ran(op, how + "almighty " + line), "an operator who is not an owner ran /" + how + "almighty " + line);
                }
            }
            check(gm.policies().current() == owned, "the policy did not change");
            check(gm.bridge() == null || !gm.bridge().agents().names().contains("oc-agent"), "no agent was made");

            // Every subcommand the console may use and a level-4 operator may not is one tried above.
            CommandNode<CommandSourceStack> almighty = CommandTree.of(server).getRoot().getChild("almighty");
            Set<String> found = new TreeSet<>();
            for (var child : almighty.getChildren()) {
                if (CommandTree.mayUse(child, server.createCommandSourceStack()) && !CommandTree.mayUse(child, op)) found.add(child.getName());
            }
            check(found.equals(new TreeSet<>(OWNER_ONLY)), "the owner-only subcommands: " + found);
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput().withLevel(h.getLevel()),
                    "kill @e[type=minecraft:armor_stand,distance=0..]");
            gm.policies().set(before);
            server.getPlayerList().remove(artem);
            server.getPlayerList().remove(mallory);
        }
        h.succeed();
    }

    /** The console and a verified owner with level 4 do run them; an owner without op stops the GM, another player does not. */
    @GameTest(template = "floor", batch = "gm_owner_commands_owner")
    public static void ownerAndConsoleRunThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "oc-owner2", owner), alex = player(h, "oc-alex2", UUID.randomUUID());
        try {
            gm.policies().set(ownedBy(owner));
            for (String line : List.of("almighty script list", "almighty grants")) {
                check(ran(server.createCommandSourceStack(), line), "the console runs /" + line);
                check(ran(Mc.withLevel(artem.createCommandSourceStack(), 4), line), "an owner with level 4 runs /" + line);
                check(!ran(artem.createCommandSourceStack(), line), "an owner without op does not run /" + line);
            }
            check(ran(artem.createCommandSourceStack(), "almighty resume"), "an owner without op resumes the GM");
            for (String line : List.of("almighty pause", "almighty resume", "almighty stop", "almighty cancel all", "almighty undo since 1m")) {
                for (String how : List.of("", "return run ")) {
                    check(!ran(alex.createCommandSourceStack(), how + line), "a player who is not an owner ran /" + how + line);
                }
                // Level 2 has execute: an owner without op is not to be spoken for.
                check(!ran(Mc.withLevel(alex.createCommandSourceStack(), 2), "execute as oc-owner2 run " + line), "/execute as the owner run " + line);
            }
            check(!gm.pause().paused("gm"), "nobody paused the GM");
        } finally {
            gm.policies().set(before);
            server.getPlayerList().remove(artem);
            server.getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * A datapack's function never runs an owner subcommand, whoever calls it: up to 26.3 such a function does not load
     * (its lines are parsed for no one), from 26.4 it loads and the line answers as an unknown command.
     */
    @GameTest(template = "floor", batch = "gm_owner_commands_function")
    public static void functionRunsNoOwnerCommand(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "oc-owner3", owner), mallory = player(h, "oc-mallory", UUID.randomUUID());
        try {
            gm.policies().set(ownedBy(owner));
            Policy owned = gm.policies().current();
            boolean loads = server.getFunctions().get(ResourceLocation.fromNamespaceAndPath("almighty_test", "owner")).isPresent();
            //? if >=26.4 {
            /*check(loads, "26.4 loads a function with an owner subcommand");
            *///?} else {
            check(!loads, "before 26.4 a function with an owner subcommand does not load");
            //?}
            for (CommandSourceStack source : List.of(server.createCommandSourceStack(), Mc.withLevel(artem.createCommandSourceStack(), 4),
                    Mc.withLevel(mallory.createCommandSourceStack(), 4))) {
                for (String how : List.of("", "execute as oc-owner3 run ", "return run ")) {
                    ran(source, how + "function almighty_test:owner");
                    check(gm.policies().current() == owned, source.getTextName() + ": /" + how + "function made an owner");
                }
                // The stopping subcommands too (before 26.4 the server's function-permission-level decided at load).
                //? if >=26.4 {
                /*ran(source, "function almighty_test:pause");
                check(!gm.pause().paused("gm"), source.getTextName() + ": a function paused the GM");
                *///?}
                ran(source, "function almighty_test:plain");
                check(server.getScoreboard().getObjective("oc_ran") != null, source.getTextName() + ": an ordinary function runs");
                server.getScoreboard().removeObjective(server.getScoreboard().getObjective("oc_ran"));
            }
        } finally {
            gm.policies().set(before);
            server.getPlayerList().remove(artem);
            server.getPlayerList().remove(mallory);
        }
        h.succeed();
    }

    /**
     * What an agent's call is decided on is what runs: an owner subcommand after {@code execute …} refuses the whole
     * line before any of it runs (from 26.4 the game itself would run the execute part first: summon, store, a
     * condition's function), in {@code command} and {@code function} alike.
     */
    @GameTest(template = "floor", batch = "gm_owner_commands_agent")
    public static void agentRunsNoPartOfAnOwnerLine(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "oc-owner4", owner);
        ResourceLocation stored = ResourceLocation.fromNamespaceAndPath("almighty_test", "oc_stored");
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            String t = GmDecideGameTests.ticket(h, gm, artem, "do it");
            java.util.List<String> ran = new java.util.ArrayList<>();
            for (String line : List.of("execute summon minecraft:armor_stand run almighty grants",
                    "execute store result storage almighty_test:oc_stored v int 1 run almighty grants",
                    "execute store success storage almighty_test:oc_stored v int 1 run almighty pause",
                    "execute if function almighty_test:plain run almighty grants")) {
                // "rule": where a rule's or a script's command ends up, past the call's own deny check.
                for (String method : List.of("command", "function", "rule")) {
                    java.util.Set<UUID> stood = stands(h);
                    var p = GmDecideGameTests.commands(t, line);
                    if (method.equals("function")) p.add("lines", p.remove("commands"));
                    try {
                        if (method.equals("rule")) {
                            try {
                                ua.zentix.almighty.act.CommandRunner.runAs(server, h.getLevel(), h.absoluteVec(new net.minecraft.world.phys.Vec3(2, 2, 2)),
                                        List.of(line), ua.zentix.almighty.act.CommandRunner.As.GM);
                            } catch (IllegalArgumentException e) {
                                // Refused by the deny list there.
                            }
                        } else {
                            GmDecideGameTests.run(gm, method, p);
                        }
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        // Refused: what this test wants, as long as nothing ran.
                    }
                    if (!stood.containsAll(stands(h))) ran.add(method + ": summon");
                    if (!server.getCommandStorage().get(stored).isEmpty()) ran.add(method + ": store");
                    if (server.getScoreboard().getObjective("oc_ran") != null) ran.add(method + ": the condition's function");
                    clear(server, stored);
                }
            }
            check(ran.isEmpty(), "part of a refused line ran: " + ran);
            // Read as the player it would run as, not the console: the policy sees the owner subcommand the game parses.
            //? if >=26.4 {
            /*CommandSourceStack bot = Mc.withLevel(player(h, "oc-bot4", UUID.randomUUID()).createCommandSourceStack(), 4);
            try {
                String why = ua.zentix.almighty.policy.DenyList.botCommand(CommandTree.of(server), bot, "execute summon minecraft:armor_stand run almighty grants");
                check(why != null, "a bot's line whose execute part would run is read whole and refused");
            } finally {
                server.getPlayerList().remove(server.getPlayerList().getPlayerByName("oc-bot4"));
            }
            *///?}
        } finally {
            clear(server, stored);
            GmDecideGameTests.restore(h, gm, before);
            server.getPlayerList().remove(artem);
        }
        h.succeed();
    }

    /** Every armor stand of the level, other tests' too: one in a chunk that does not tick looks new for good. */
    private static java.util.Set<UUID> stands(GameTestHelper h) {
        java.util.Set<UUID> out = new java.util.HashSet<>();
        for (var e : h.getLevel().getAllEntities()) if (e instanceof net.minecraft.world.entity.decoration.ArmorStand) out.add(e.getUUID());
        return out;
    }

    private static void clear(net.minecraft.server.MinecraftServer server, ResourceLocation stored) {
        var console = server.createCommandSourceStack().withSuppressedOutput();
        server.getCommands().performPrefixedCommand(console, "kill @e[type=minecraft:armor_stand]");
        server.getCommandStorage().set(stored, new net.minecraft.nbt.CompoundTag());
        var objective = server.getScoreboard().getObjective("oc_ran");
        if (objective != null) server.getScoreboard().removeObjective(objective);
    }
}
