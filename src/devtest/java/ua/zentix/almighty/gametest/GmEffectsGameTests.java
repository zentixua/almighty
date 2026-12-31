package ua.zentix.almighty.gametest;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.List;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.xyz;

/**
 * The effect reader: what a command does, read by the server from vanilla's parse with the source it
 * runs with: the path (aliases resolved), the kind from the shipped table, whom it targets (the requester, another
 * player, a pet that is someone's), every execute fork, the blocks it takes, and a mod command (unclassified: mods,
 * its strings may name anyone).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmEffectsGameTests {
    private GmEffectsGameTests() {}

    /** The one effect of {@code command} as {@code who} asks it (their own source at level 2). */
    private static Effect read(GmServer gm, ServerPlayer who, String command) {
        CommandSourceStack source = Mc.withLevel(who.createCommandSourceStack(), 2);
        List<Effect> list = gm.effects().read(source, List.of(command), who.getUUID());
        check(list.size() == 1, "one effect for " + command);
        return list.get(0);
    }

    /**
     * #586: what a question or receipt says runs ({@code policy/Facts}) and the memory's privacy label
     * ({@code memory/Personal}) are read from the parse's effects, not the command's text: whom a selector or name
     * matched, aliases resolved, positions as the blocks they resolve to, an execute's as by name.
     */
    @GameTest(template = "floor", batch = "gm_effects_facts")
    public static void factsAndPrivacyReadTheParse(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-facts-a", UUID.randomUUID()), bob = player(h, "fx-facts-b", UUID.randomUUID());
        try {
            // On the platform, apart (26.x test players start at the origin, both in one block).
            for (ServerPlayer p : new ServerPlayer[]{alex, bob}) {
                BlockPos on = h.absolutePos(new BlockPos(p == alex ? 1 : 3, 2, 1));
                p.teleportTo(on.getX() + 0.5, on.getY(), on.getZ() + 0.5);
            }
            java.util.function.Function<String, String> facts = c -> ua.zentix.almighty.policy.Facts.english(ua.zentix.almighty.policy.Facts.of(
                    "command", GmGameTests.params("{\"commands\": \"" + c + "\"}"), "Alex", List.of(read(gm, alex, c))));
            String give = facts.apply("give @s diamond 3");
            check(give.equals("give 3 × diamond to Alex"), "@s is the requester: " + give);
            String tp = facts.apply("tp fx-facts-b");
            check(tp.equals("teleport Alex to fx-facts-b"), "an alias, a name resolved: " + tp);
            BlockPos at = h.absolutePos(new BlockPos(1, 1, 1));
            String set = facts.apply("setblock ~ ~ ~ stone");
            BlockPos feet = alex.blockPosition();
            check(set.equals("change blocks at " + xyz(feet)), "a relative place as the block it resolves to: " + set);
            // A write where another player stands is harm by its kind, but the place is still a place, never a name.
            String over = facts.apply("setblock " + xyz(bob.blockPosition()) + " stone");
            check(over.equals("change blocks at " + xyz(bob.blockPosition())), "a place, not a who: " + over);
            String fill = facts.apply("fill " + xyz(at) + " " + xyz(at.offset(2, 0, 2)) + " stone");
            check(fill.equals("change blocks at " + xyz(at) + " … " + xyz(at.offset(2, 0, 2))), fill);
            String ex = facts.apply("execute as fx-facts-b run kill @s");
            check(ex.equals("kill (1 other player or what is theirs), for each of fx-facts-b"), "@s under execute is whom it picked: " + ex);
            // Review of #604: whom a selector matched is counted, never named (a requester reads this: others.observe).
            for (String c : new String[]{"execute as @a[distance=..64] run title @s actionbar hi", "kill @a", "execute at @a run say hi"}) {
                String f = facts.apply(c);
                check(!f.contains("fx-facts-b"), "a selector names nobody: " + c + " → " + f);
            }
            String all = facts.apply("kill @a");
            check(all.contains("other player"), "counted: " + all);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * #609: what stands after {@code execute summon} acts on the new mob, never on who asked, and nothing appears while it is
     * read; {@code positioned over} moves a place to the height of the world there.
     */
    @GameTest(template = "floor", batch = "gm_effects_moved")
    public static void executeSummonAndOverAreReadAsTheyRun(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-moved-a", UUID.randomUUID());
        try {
            BlockPos on = h.absolutePos(new BlockPos(2, 2, 2));
            alex.teleportTo(on.getX() + 0.5, on.getY(), on.getZ() + 0.5);
            Effect own = read(gm, alex, "kill @s"), mob = read(gm, alex, "execute summon minecraft:pig run kill @s");
            check(own.target() == EffectTable.Target.SELF && mob.target() == EffectTable.Target.ENTITIES, "@s is the summoned mob: " + mob.plain());
            check(mob.kinds().contains("spawn"), "the summon is the call's too: " + mob.plain());
            check(mob.targetPlaces().size() == 1 && mob.targetPlaces().get(0).x() == on.getX() && mob.targetPlaces().get(0).z() == on.getZ(),
                    "it stands where it would appear: " + mob.targetPlaces());
            check(h.getLevel().getEntities(alex, alex.getBoundingBox().inflate(3), e -> net.minecraft.world.entity.EntityType.getKey(e.getType()).getPath().equals("pig")).isEmpty(),
                    "reading summons nothing");
            Effect rides = read(gm, alex, "execute summon minecraft:pig on vehicle run give @a minecraft:dirt 5");
            check(rides.amounts().items() >= 5, "a mob may come mounted: what follows is still read: " + rides.plain());
            int top = h.getLevel().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING, on.getX(), on.getZ());
            Effect over = read(gm, alex, "execute positioned ~ ~50 ~ positioned over motion_blocking run setblock ~ ~ ~ stone");
            check(over.places().get(0)[1] == top, "over the heightmap is " + top + ": " + over.places().get(0)[1]);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * Every command of this game version, a dedicated server's and a single-player world's, has its kind in a table: one that
     * is missing would count as an unknown mod's command, which no role may run. A command is the game's own when the
     * game's code runs it: the tree also holds this mod's, the loader's and other mods'.
     */
    @GameTest(template = "floor", batch = "gm_effects_vanilla")
    public static void everyVanillaCommandHasItsKind(GameTestHelper h) {
        //? if >=26.4 {
        /*var dispatcher = new com.mojang.brigadier.CommandDispatcher<CommandSourceStack>();
        net.minecraft.commands.Commands.registerVanillaCommands(dispatcher, net.minecraft.commands.Commands.CommandSelection.ALL,
                net.minecraft.commands.CommandBuildContext.simple(h.getLevel().enabledFeatures()));
        *///?} else {
        var context = net.minecraft.commands.CommandBuildContext.simple(h.getLevel().registryAccess(), h.getLevel().enabledFeatures());
        var dispatcher = new net.minecraft.commands.Commands(net.minecraft.commands.Commands.CommandSelection.ALL, context).getDispatcher();
        //?}
        java.util.Set<String> seen = new java.util.TreeSet<>(), missing = new java.util.TreeSet<>();
        for (var root : dispatcher.getRoot().getChildren()) kinds(gm(h).effects().table(), root, List.of(), seen, missing);
        check(seen.contains("give") && seen.contains("ban") && seen.contains("publish"), "the game's commands: " + seen);
        check(missing.isEmpty(), "no entry in effects/vanilla.json: " + missing);
        //? if >=26.3 {
        /*// What writes into a block is read by its word, for the protected zones: item's new ones too.
        var server = h.getLevel().getServer();
        var tree = ua.zentix.almighty.platform.CommandTree.of(server);
        for (String word : new String[] {"replace", "fill", "override"}) {
            var shape = ua.zentix.almighty.policy.CommandZones.shape(tree.parse("item " + word + " block 1 2 3 container.0 with minecraft:stone",
                    server.createCommandSourceStack()), gm(h).effects().table());
            check(shape != null && java.util.Arrays.equals(shape.lo(), new int[] {1, 2, 3}), "item " + word + " block edits that block");
            var held = ua.zentix.almighty.policy.CommandZones.shape(tree.parse("item " + word + " entity @a hotbar.0 with minecraft:stone",
                    server.createCommandSourceStack()), gm(h).effects().table());
            check(held != null && held.lo() == null, "item " + word + " entity edits no block");
        }
        *///?}
        h.succeed();
    }

    /** Where places are protected, a function runs nowhere: its lines cannot be read first, whoever starts it, execute's condition too. */
    @GameTest(template = "floor", batch = "gm_effects_read")
    public static void aFunctionIsRefusedWherePlacesAreProtected(GameTestHelper h) {
        var server = h.getLevel().getServer();
        var tree = ua.zentix.almighty.platform.CommandTree.of(server);
        for (String c : List.of("function minecraft:fx_none", "execute if function minecraft:fx_none", "execute unless function minecraft:fx_none run say hi",
                "execute if block 1 2 3 stone run function minecraft:fx_none", "return run function minecraft:fx_none", "schedule function minecraft:fx_none 1t")) {
            try {
                ua.zentix.almighty.policy.CommandZones.check(ua.zentix.almighty.policy.CommandWalk.parse(tree, server.createCommandSourceStack(), c), (node, dim, lo, hi) -> {});
                check(false, "not refused: " + c);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                check(e.getMessage().contains("runs commands that cannot be checked first"), c + ": " + e.getMessage());
            }
        }
        h.succeed();
    }

    /** A mod's command that runs another after an argument ({@code sudo <player> …}): the one that runs is what every check reads. */
    @GameTest(template = "floor", batch = "gm_effects_read")
    public static void aCommandBehindAModsArgumentIsRead(GameTestHelper h) {
        var source = h.getLevel().getServer().createCommandSourceStack();
        // Brigadier's own builders: 26.4's Commands.argument refuses a plain word.
        var mods = new com.mojang.brigadier.CommandDispatcher<CommandSourceStack>();
        var word = StringArgumentType.word();
        mods.register(node("reload").executes(c -> 1));
        mods.register(node("function").then(node("name", word).executes(c -> 1)));
        mods.register(node("execute").then(node("at").then(node("who", word).executes(c -> 1))));
        mods.register(node("sudo").then(node("player", word).redirect(mods.getRoot())));
        var off = mods.parse("sudo Bob reload", source);
        check(ua.zentix.almighty.policy.CommandWalk.path(off).equals(List.of("reload")), "path: " + ua.zentix.almighty.policy.CommandWalk.path(off));
        check(ua.zentix.almighty.policy.CommandWalk.roots(off).equals(List.of("sudo", "reload")), "roots: " + ua.zentix.almighty.policy.CommandWalk.roots(off));
        check(ua.zentix.almighty.policy.DenyList.command(mods, source, "sudo Bob reload") != null, "the deny list reads it");
        for (String c : List.of("sudo Bob execute at Bob", "sudo Bob function f")) {
            try {
                ua.zentix.almighty.policy.CommandZones.check(mods.parse(c, source), (node, dim, lo, hi) -> {});
                check(false, "not refused: " + c);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                check(e.getMessage().startsWith("Not run: "), c + ": " + e.getMessage());
            }
        }
        h.succeed();
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> node(String literal) {
        return com.mojang.brigadier.builder.LiteralArgumentBuilder.literal(literal);
    }

    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> node(String name, StringArgumentType type) {
        return com.mojang.brigadier.builder.RequiredArgumentBuilder.argument(name, type);
    }

    /** Collects the literal paths under {@code node} that the game's own code runs, and those of them no table names. An alias is its target's. */
    private static void kinds(EffectTable table, com.mojang.brigadier.tree.CommandNode<CommandSourceStack> node, List<String> above,
                              java.util.Set<String> seen, java.util.Set<String> missing) {
        List<String> path = new java.util.ArrayList<>(above);
        if (node instanceof com.mojang.brigadier.tree.LiteralCommandNode<CommandSourceStack> literal) path.add(literal.getLiteral());
        // Sable (1.21.1's test server has it) puts its ships into the game's own /data: its way through it is not the game's.
        if (path.contains("sub_level")) return;
        // A lambda's class is named after the class that wrote it.
        if (node.getRedirect() == null && node.getCommand() != null && node.getCommand().getClass().getName().startsWith("net.minecraft.")) {
            seen.add(String.join(".", path));
            if (table.lookup(path) == null) missing.add(String.join(".", path));
        }
        for (var child : node.getChildren()) kinds(table, child, path, seen, missing);
    }

    @GameTest(template = "floor", batch = "gm_effects_read")
    public static void dataGetIsRead(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex1", UUID.randomUUID());
        try {
            Effect e = read(gm, alex, "data get entity @s LastDeathLocation");
            check(e.kind().equals("read") && e.matched().equals("data.get"), "data get: " + e);
            Effect b = read(gm, alex, "data get block " + xyz(h.absolutePos(new BlockPos(1, 1, 1))));
            check(b.kind().equals("read"), "data get block: " + b);
            check(read(gm, alex, "locate structure #minecraft:village").kind().equals("read"), "locate");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_tp_self")
    public static void tpSelfIsSelfMove(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex2", UUID.randomUUID());
        try {
            Effect e = read(gm, alex, "tp @s 0 100 0");
            check(e.kind().equals("self.move") && e.target() == EffectTable.Target.SELF && e.others().isEmpty(), "tp @s: " + e);
            Effect s = read(gm, alex, "spreadplayers 2500 1500 0 100 false fx-alex2");
            check(s.kind().equals("self.move") && s.target() == EffectTable.Target.SELF, "spreadplayers self (R28): " + s);
            check(read(gm, alex, "effect give @s minecraft:slow_falling 30").kind().equals("self.state"), "an effect on oneself");
            check(read(gm, alex, "give @s minecraft:elytra").kind().equals("self.items"), "give oneself");
            check(read(gm, alex, "gamemode creative @s").kind().equals("self.creative"), "creative is its own kind: the mode is an argument");
            check(read(gm, alex, "gamemode survival").kind().equals("self.state"), "survival on oneself, no target: the source");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_tp_bob")
    public static void tpBobTargetsBob(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex3", UUID.randomUUID());
        ServerPlayer bob = player(h, "fx-bob3", UUID.randomUUID());
        // On the platform, as real players stand where their chunks are loaded (26.x test players start at the origin).
        for (ServerPlayer p : new ServerPlayer[] {alex, bob}) {
            BlockPos on = h.absolutePos(new BlockPos(p == alex ? 1 : 3, 2, 1));
            p.teleportTo(on.getX() + 0.5, on.getY(), on.getZ() + 0.5);
        }
        try {
            Effect e = read(gm, alex, "tp fx-bob3 " + xyz(h.absolutePos(new BlockPos(4, 2, 4))));
            check(e.kind().equals("others.move") && e.others().containsValue("fx-bob3"), "tp Bob: " + e);
            // Going to Bob moves only Alex, but it is about Bob (a visit): others.move.
            Effect visit = read(gm, alex, "tp @s fx-bob3");
            check(visit.kind().equals("others.move") && visit.others().containsKey(bob.getUUID()), "tp @s Bob: " + visit);
            check(read(gm, alex, "give fx-bob3 minecraft:bread").kind().equals("others.give"), "give Bob");
            check(read(gm, alex, "kill fx-bob3").kind().equals("others.harm"), "kill Bob");
            check(read(gm, alex, "clear fx-bob3").kind().equals("others.take"), "clear Bob");
            // Bob into the void is harm undo cannot bring back; lowering his experience takes from him.
            Effect drop = read(gm, alex, "tp fx-bob3 0 -200 0");
            check(drop.kind().equals("others.harm") && "none".equals(drop.undoable()), "tp Bob below the world: " + drop);
            // A long fall, or levitation that lifts him to one, kills Bob as surely as the void.
            BlockPos sky = h.absolutePos(new BlockPos(3, 60, 3));
            check(read(gm, alex, "tp fx-bob3 " + xyz(sky)).kind().equals("others.harm"), "tp Bob into the sky");
            check(read(gm, alex, "tp fx-bob3 " + xyz(h.absolutePos(new BlockPos(3, 2, 3)))).kind().equals("others.move"), "tp Bob onto the floor");
            // Only the destination is read for a fall: a rotation (yaw 90 pitch 0) is no place.
            check(read(gm, alex, "tp fx-bob3 " + xyz(h.absolutePos(new BlockPos(3, 2, 3))) + " 90 0").kind().equals("others.move"), "a turned Bob onto the floor");
            // Particles another player sees are said to them, and a count past the table's cap is a content limit.
            String flame = "particle minecraft:flame " + xyz(h.absolutePos(new BlockPos(3, 3, 3))) + " 0 0 0 0 ";
            check(read(gm, alex, flame + "5 force fx-alex3").kind().equals("chat.reply"), "particles for oneself");
            Effect shown = read(gm, alex, flame + "5 force fx-bob3");
            check(shown.kind().equals("chat.all") && shown.refusal() == null, "particles Bob sees: " + shown);
            check(read(gm, alex, flame + "2147483647 force fx-bob3").refusal() != null, "a count that freezes Bob's client");
            check(read(gm, alex, "effect give fx-bob3 minecraft:levitation 30 0").kind().equals("others.harm"), "30 s of levitation");
            check(read(gm, alex, "effect give fx-bob3 minecraft:levitation 5 0").kind().equals("others.prank"), "5 s of levitation");
            // What an execute makes another player run acts on them (speaking as Bob, spending his trigger).
            check(read(gm, alex, "execute as fx-bob3 run say hi").kind().equals("others.prank"), "speaking as Bob");
            check(read(gm, alex, "say hi").kind().equals("chat.all"), "speaking as oneself");
            check(read(gm, alex, "execute as fx-bob3 run trigger fx_shop set 5").kind().equals("others.take"), "Bob's trigger");
            check(read(gm, alex, "execute as fx-bob3 run msg fx-alex3 hi").kind().equals("others.prank"), "whispering as Bob");
            check(read(gm, alex, "msg fx-bob3 hi").kind().equals("chat.all"), "whispering to Bob");
            // Review of #519: forks over every player running a command with its own targets act on those targets only.
            Effect clear = read(gm, alex, "execute as @a at @s run kill @e[type=minecraft:item,distance=..3]");
            check(!clear.kind().startsWith("others.") && clear.others().isEmpty(), "an item clear around everyone: " + clear);
            // A function an execute condition runs is the function command (mods).
            check(read(gm, alex, "execute if function minecraft:fx_none").kinds().contains("mods"), "execute if function");
            check(read(gm, alex, "experience set fx-bob3 0 levels").kind().equals("others.take"), "Bob's levels set to 0");
            check(read(gm, alex, "experience add fx-bob3 -5 levels").kind().equals("others.take"), "Bob loses 5 levels");
            check(read(gm, alex, "experience add fx-bob3 5 levels").kind().equals("others.give"), "Bob gets 5 levels");
            // Reading another player's data is looking at them (where they are, what they hold); one's own is a read.
            check(read(gm, alex, "data get entity fx-bob3 Pos").kind().equals("others.observe"), "Bob's place");
            check(read(gm, alex, "data get entity fx-alex3 Pos").kind().equals("read"), "one's own place");
            // A harmful effect on Bob: a short one is a prank, a long or damaging one is harm.
            check(read(gm, alex, "effect give fx-bob3 minecraft:slowness 10").kind().equals("others.prank"), "10 s of slowness");
            check(read(gm, alex, "effect give fx-bob3 minecraft:wither 60 1").kind().equals("others.harm"), "a minute of wither II");
            check(read(gm, alex, "effect give fx-bob3 minecraft:speed 60").kind().equals("others.give"), "speed for Bob");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * #592: which harmful effects are harm on another player is read from the mob-effect tags, not Java: instant damage
     * ({@code #almighty:harm}) whatever its length, wither and poison above level I ({@code #almighty:harm_above_one}),
     * levitation long and strong enough to lift to a deadly fall ({@code #almighty:lifts}); other short ones are pranks.
     */
    @GameTest(template = "floor", batch = "gm_effects_tags")
    public static void harmfulEffectsAreReadFromTags(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex9", UUID.randomUUID());
        ServerPlayer bob = player(h, "fx-bob9", UUID.randomUUID());
        for (ServerPlayer p : new ServerPlayer[] {alex, bob}) {
            BlockPos on = h.absolutePos(new BlockPos(p == alex ? 1 : 3, 2, 1));
            p.teleportTo(on.getX() + 0.5, on.getY(), on.getZ() + 0.5);
        }
        try {
            String give = "effect give fx-bob9 minecraft:";
            check(read(gm, alex, give + "instant_damage 1 0").kind().equals("others.harm"), "instant damage");
            check(read(gm, alex, give + "wither 5 1").kind().equals("others.harm"), "wither II");
            check(read(gm, alex, give + "poison 5 1").kind().equals("others.harm"), "poison II");
            check(read(gm, alex, give + "wither 5 0").kind().equals("others.prank"), "wither I, short");
            check(read(gm, alex, give + "levitation 20 0").kind().equals("others.harm"), "20 s of levitation lifts to a deadly fall");
            check(read(gm, alex, give + "slowness 5 1").kind().equals("others.prank"), "slowness II, short");
            // 26.4 gives every effect of a tag at once (speed, slowness, instant damage here): the worst decides.
            //? if >=26.4 {
            /*check(read(gm, alex, "effect give fx-bob9 #almighty_test:mixed 5 0").kind().equals("others.harm"), "a tag holding instant damage");
            check(read(gm, alex, "effect give @s #almighty_test:mixed 5 0").kind().equals("self.state"), "the same tag on oneself");
            *///?}
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_alias")
    public static void teleportAliasResolves(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex4", UUID.randomUUID());
        try {
            Effect tp = read(gm, alex, "tp @s 0 100 0");
            check(tp.dotted().equals("teleport") && "teleport".equals(tp.matched()), "tp is teleport: " + tp);
            check(read(gm, alex, "xp add @s 5").dotted().startsWith("experience"), "xp is experience");
            check(read(gm, alex, "w fx-alex4 hi").dotted().equals("msg"), "w is msg");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_fan")
    public static void executeAsAllFansOut(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex5", UUID.randomUUID());
        ServerPlayer bob = player(h, "fx-bob5", UUID.randomUUID());
        // On the platform, as real players stand where their chunks are loaded (26.x test players start at the origin).
        for (ServerPlayer p : new ServerPlayer[] {alex, bob}) {
            BlockPos on = h.absolutePos(new BlockPos(p == alex ? 1 : 3, 2, 1));
            p.teleportTo(on.getX() + 0.5, on.getY(), on.getZ() + 0.5);
        }
        try {
            int online = h.getLevel().getServer().getPlayerList().getPlayerCount();
            Effect e = read(gm, alex, "execute as @a run tp @s ~ ~1 ~");
            // @s is each player in turn: Bob too, so it moves others.
            check(e.forks() == online && e.kind().equals("others.move") && e.others().containsKey(bob.getUUID()), "execute as @a: " + e);
            // "as" after another subcommand is still execute's own: @s is each player, not the requester.
            Effect chained = read(gm, alex, "execute at @s as @a run kill @s");
            check(chained.kind().equals("others.harm") && chained.others().containsKey(bob.getUUID()), "execute at @s as @a: " + chained);
            Effect afterIf = read(gm, alex, "execute if entity @a as @a run tp @s ~ ~1 ~");
            // A condition never multiplies the forks: as @a alone decides them.
            check(afterIf.kind().equals("others.move") && afterIf.forks() == online, "execute if … as @a: " + afterIf);
            for (String c : new String[] {"execute positioned ~ ~ ~ as @a run kill @s", "execute rotated ~ ~ as @a run kill @s",
                    "execute in minecraft:overworld as @a run kill @s", "execute anchored eyes as @a run kill @s"}) {
                Effect after = read(gm, alex, c);
                check(after.kind().equals("others.harm") && after.others().containsKey(bob.getUUID()), c + ": " + after);
            }
            // positioned as / rotated as move or turn the source: @s stays the requester.
            Effect posAs = read(gm, alex, "execute positioned as fx-bob5 run tp @s ~ ~1 ~");
            check(posAs.kind().equals("self.move"), "positioned as: " + posAs);
            // on <relation> runs as the related entity: Bob, who last hit Alex.
            alex.setLastHurtByMob(bob);
            Effect onAttacker = read(gm, alex, "execute on attacker run kill @s");
            check(onAttacker.kind().equals("others.harm") && onAttacker.others().containsKey(bob.getUUID()), "on attacker: " + onAttacker);
            // No target argument: the command acts on each fork's entity (kill, clear, gamemode).
            Effect implicit = read(gm, alex, "execute as fx-bob5 run kill");
            check(implicit.kind().equals("others.harm") && implicit.others().containsKey(bob.getUUID()), "execute as Bob run kill: " + implicit);
            Effect ret = read(gm, alex, "return run kill fx-bob5");
            check(ret.dotted().equals("kill") && ret.kind().equals("others.harm"), "return run is the command it runs: " + ret);
            Effect summon = read(gm, alex, "execute summon minecraft:wither run say hi");
            check(summon.kinds().contains("spawn") && summon.content().containsKey("summon.never_summon"), "execute summon is a summon: " + summon);
            Effect own = read(gm, alex, "execute as fx-alex5 run tp @s ~ ~1 ~");
            check(own.forks() == 1 && own.kind().equals("self.move"), "execute as oneself: " + own);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_fill")
    public static void fillVolumeCounted(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex6", UUID.randomUUID());
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1));
        try {
            Effect e = read(gm, alex, "fill " + xyz(a) + " " + xyz(a.offset(2, 2, 2)) + " minecraft:stone");
            check(e.kind().equals("blocks") && e.amounts().blocks() == 27 && e.places().size() == 2, "fill 3x3x3: " + e);
            Effect tnt = read(gm, alex, "summon minecraft:tnt " + xyz(a));
            check(tnt.kind().equals("world.explosive") && tnt.explosives() == 1 && tnt.amounts().summons() == 1 && "none".equals(tnt.undoable()), "primed TNT: " + tnt);
            // Lightning sets fire after the call: an explosion's kind, not undoable.
            Effect bolt = read(gm, alex, "summon minecraft:lightning_bolt " + xyz(a));
            check(bolt.kind().equals("world.explosive") && "none".equals(bolt.undoable()), "lightning: " + bolt);
            // What spreads, flows, falls or explodes on later ticks is not the command's own write: not undoable.
            Effect stone = read(gm, alex, "setblock " + xyz(a) + " minecraft:stone");
            check("journal".equals(stone.undoable()) && !stone.spreads() && !stone.unrestorable(), "stone is undoable: " + stone);
            Effect sand = read(gm, alex, "setblock " + xyz(a) + " minecraft:sand");
            check("journal".equals(sand.undoable()) && !sand.spreads(), "building with sand stays ordinary: " + sand);
            for (String b : List.of("minecraft:tnt", "minecraft:fire", "minecraft:lava", "minecraft:water",
                    "minecraft:oak_slab[waterlogged=true]")) {
                Effect placed = read(gm, alex, "setblock " + xyz(a) + " " + b);
                // It lands on the world, though the requester runs it: below the owner it asks the owner (undoable.none).
                check("none".equals(placed.undoable()) && placed.spreads() && placed.unrestorable(), b + " is not undoable and asks the owner: " + placed);
            }
            // fill|setblock … destroy drop the blocks' loot for anyone to pick up: undo would make it twice, so it is not
            // undoable; the box still counts against the volume bound and the quota. On unclaimed ground the blocks are
            // the requester's own (target self): no owner is asked (Effect.unrestorable), only another's are.
            Effect destroy = read(gm, alex, "fill " + xyz(a) + " " + xyz(a.offset(2, 2, 2)) + " minecraft:stone destroy");
            check("fill.destroy".equals(destroy.matched()) && "none".equals(destroy.undoable())
                    && destroy.amounts().blocks() == 27, "a member's fill … destroy is not undoable and keeps its volume: " + destroy);
            Effect broken = read(gm, alex, "setblock " + xyz(a) + " minecraft:air destroy");
            check("none".equals(broken.undoable()), "setblock … destroy is not undoable: " + broken);
            //? if >=26.1 {
            /*// 26.x also takes destroy after replace <filter>.
            Effect filtered = read(gm, alex, "fill " + xyz(a) + " " + xyz(a.offset(2, 2, 2)) + " minecraft:stone replace minecraft:dirt destroy");
            check("none".equals(filtered.undoable()), "fill … replace <filter> destroy is not undoable: " + filtered);
            *///?}
            Effect spawner = read(gm, alex, "setblock " + xyz(a) + " minecraft:spawner");
            check(spawner.content().containsKey("blocks.never_build"), "a content limit is named: " + spawner);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** A command no effect table names (a mod's): mods, which is never raised above the player's own level. */
    @GameTest(template = "floor", batch = "gm_effects_mod")
    public static void unknownModCommandIsMods(GameTestHelper h) {
        GmServer gm = gm(h);
        Gt.command(h.getLevel().getServer(), Commands.literal("almightytestmod").then(Commands.literal("status").executes(c -> 1)));
        ServerPlayer alex = player(h, "fx-alex7", UUID.randomUUID());
        try {
            Effect e = read(gm, alex, "almightytestmod status");
            check(e.kind().equals(Effect.MODS) && e.matched() == null && !e.unknownTargets(), "a mod command: " + e);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** A mod's greedy string may name anyone: the reader cannot see its targets and says so. */
    @GameTest(template = "floor", batch = "gm_effects_greedy")
    public static void greedyStringHasUnknownTargets(GameTestHelper h) {
        GmServer gm = gm(h);
        Gt.command(h.getLevel().getServer(), Commands.literal("almightytestnuke").then(ua.zentix.almighty.platform.CommandTree.argument("where", StringArgumentType.greedyString()).executes(c -> 1)));
        ServerPlayer alex = player(h, "fx-alex8", UUID.randomUUID());
        try {
            Effect e = read(gm, alex, "almightytestnuke at fx-bob somewhere");
            check(e.kind().equals(Effect.MODS) && e.unknownTargets(), "greedy string: " + e);
            // A classified command's message is words, not hidden targets.
            check(!read(gm, alex, "say hello fx-bob").unknownTargets(), "say");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_effects_wolf")
    public static void ownedWolfIsOthers(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "fx-alex9", UUID.randomUUID());
        ServerPlayer bob = player(h, "fx-bob9", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        var server = h.getLevel().getServer();
        try {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), "summon minecraft:wolf " + xyz(at));
            var box = new net.minecraft.world.phys.AABB(at).inflate(2);
            var wolves = h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, box,
                    x -> x instanceof net.minecraft.world.entity.TamableAnimal);
            check(wolves.size() == 1, "one wolf");
            String select = "@e[type=minecraft:wolf,x=" + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ() + ",distance=..3]";
            Effect wild = read(gm, alex, "kill " + select);
            check(wild.kind().equals("spawn") && wild.target() == EffectTable.Target.ENTITIES, "a wild wolf: " + wild);
            ((net.minecraft.world.entity.TamableAnimal) wolves.get(0)).tame(bob);
            Effect owned = read(gm, alex, "kill " + select);
            check(owned.kind().equals("others.harm") && owned.others().containsKey(bob.getUUID()), "Bob's wolf: " + owned);
            // Storing a read's result into Bob's wolf writes the wolf: taking from Bob, whatever runs after run.
            Effect stored = read(gm, alex, "execute store result entity " + select.replace("]", ",limit=1]") + " Health float 0 run time query gametime");
            check(stored.kind().equals("others.take") && stored.others().containsKey(bob.getUUID()), "a store into Bob's wolf: " + stored);
            // Review of #519: an if entity selector under a store is counted, not written; the store into a
            // score or storage is the write it is (scoreboard players set, data modify storage), whatever runs after run.
            Effect counted = read(gm, alex, "execute store result score @s n if entity " + select);
            check(counted.kind().equals("world.rules") && counted.kinds().contains("others.observe"), "counting Bob's wolf into a score: " + counted);
            // A condition on an entity reads it as data get does: Bob's wolf is Bob's to be looked at.
            Effect counting = read(gm, alex, "execute if entity " + select);
            check(counting.kind().equals("others.observe") && counting.others().containsKey(bob.getUUID()), "counting Bob's wolf: " + counting);
            check(read(gm, bob, "execute if entity " + select).kind().equals("read"), "Bob counting his own wolf");
            check(read(gm, alex, "execute store result storage almighty_test:s v int 1 run time query gametime").kind().equals("world.rules"), "a store into storage");
            // An entity destination standing high in the air is a fall for whoever is moved there.
            Effect toWolf = read(gm, alex, "tp fx-bob9 " + select.replace("]", ",limit=1]"));
            check(toWolf.kind().equals("others.move"), "Bob to a wolf on the floor: " + toWolf);
            wolves.get(0).teleportTo(at.getX() + 0.5, at.getY() + 40, at.getZ() + 0.5);
            String high = "@e[type=minecraft:wolf,x=" + at.getX() + ",y=" + (at.getY() + 40) + ",z=" + at.getZ() + ",distance=..3,limit=1]";
            check(read(gm, alex, "tp fx-bob9 " + high).kind().equals("others.harm"), "Bob to a wolf high in the air");
            wolves.get(0).teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            // A border shrunk so Bob stands outside it kills him by degrees; the world's own size does not.
            // Bob far from the border's centre (the world spawn), so a 10-block border leaves him outside.
            bob.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            check(Math.abs(bob.getX() - h.getLevel().getWorldBorder().getCenterX()) > 100, "Bob is far from the centre");
            Effect border = read(gm, alex, "worldborder set 10");
            check(border.kind().equals("others.harm") && border.others().containsKey(bob.getUUID()), "a border around Bob: " + border);
            check(read(gm, alex, "worldborder set 59999968").kind().equals("world.rules"), "the world's full size");
            // Lava written where Bob stands kills him; the same block six blocks off is building.
            check(read(gm, alex, "setblock " + xyz(bob.blockPosition()) + " minecraft:lava").kind().equals("others.harm"), "lava on Bob");
            check(read(gm, alex, "setblock " + xyz(bob.blockPosition().east(6)) + " minecraft:lava").kind().equals("blocks"), "lava beside Bob");
            // Review of #528: only what a fill writes counts: a hollow room around Bob, a grass-only replace over him.
            BlockPos b0 = bob.blockPosition().offset(-2, -1, -2), b1 = bob.blockPosition().offset(2, 3, 2);
            check(read(gm, alex, "fill " + xyz(b0) + " " + xyz(b1) + " minecraft:stone hollow").kind().equals("blocks"), "a room around Bob");
            check(read(gm, alex, "fill " + xyz(b0) + " " + xyz(b1) + " minecraft:stone replace minecraft:grass_block").kind().equals("blocks"), "grass replaced around Bob");
            check(read(gm, alex, "fill " + xyz(b0) + " " + xyz(b1) + " minecraft:stone").kind().equals("others.harm"), "Bob filled in");
            // A clone of the floor's stone onto Bob's feet buries him as a fill would.
            BlockPos under = bob.blockPosition().below();
            check(read(gm, alex, "clone " + xyz(under) + " " + xyz(under) + " " + xyz(bob.blockPosition())).kind().equals("others.harm"), "stone cloned onto Bob");
            // A place no chunk is loaded at is not known safe.
            check(read(gm, alex, "tp fx-bob9 " + (bob.getBlockX() + 200000) + " 100 " + bob.getBlockZ()).kind().equals("others.harm"), "Bob sent where nothing is loaded");
            // What a member's change summoned (a zombie with its tag) may not hurt Bob, nor anyone's beside Alex.
            ua.zentix.almighty.audit.Journal.Change c = gm.journal().begin("gm", "test", alex.getUUID());
            c.keep();
            long id = c.id;
            c.release();
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                    "summon minecraft:zombie " + xyz(at.east(3)) + " {NoAI:1b,Tags:[\"" + ua.zentix.almighty.audit.Journal.summonTag(id) + "\",\"fx110\"]}");
            var zombies = h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(at.east(3)).inflate(2),
                    x -> Mc.tags(x).contains("fx110"));
            check(zombies.size() == 1, "one zombie");
            var bite = h.getLevel().damageSources().mobAttack((net.minecraft.world.entity.LivingEntity) zombies.get(0));
            check(ua.zentix.almighty.Almighty.gmDamageRefused(bob, bite), "the member's zombie bites Bob");
            check(!ua.zentix.almighty.Almighty.gmDamageRefused(alex, bite), "the member's own zombie may bite the member");
            zombies.get(0).discard();
            Effect mine = read(gm, bob, "kill " + select);
            check(mine.target() == EffectTable.Target.SELF, "Bob's own wolf for Bob: " + mine);
            wolves.get(0).discard();
        } finally {
            server.getPlayerList().remove(alex);
            server.getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * A bot's block use is decided by what it does: a bed in the Nether or an anchor in the Overworld explodes
     * (world.explosive), axes, hoes, shovels and bone meal change blocks; a bed in the Overworld is play; fire set and a
     * fluid poured spread on their own (BotActs.useSpreads), so the owner decides them first.
     */
    @GameTest(template = "floor", batch = "gm_effects_bot_use")
    public static void aBotsBlockUseIsDecidedByWhatItDoes(GameTestHelper h) {
        var server = h.getLevel().getServer();
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        // Any bed (26.3 keeps beds' constants elsewhere): the block registry's first.
        var bed = net.minecraft.core.registries.BuiltInRegistries.BLOCK.stream()
                .filter(b -> b instanceof net.minecraft.world.level.block.BedBlock).findFirst().orElseThrow().defaultBlockState();
        var anchor = net.minecraft.world.level.block.Blocks.RESPAWN_ANCHOR.defaultBlockState();
        check(!Mc.explodesWhenUsed(h.getLevel(), at, bed), "a bed in the Overworld is a bed");
        check(Mc.explodesWhenUsed(h.getLevel(), at, anchor), "an anchor in the Overworld explodes");
        check(Mc.explodesWhenUsed(server.getLevel(net.minecraft.world.level.Level.NETHER), at, bed), "a bed in the Nether explodes");
        var log = net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState();
        for (var tool : new net.minecraft.world.item.Item[] {net.minecraft.world.item.Items.IRON_AXE, net.minecraft.world.item.Items.IRON_HOE,
                net.minecraft.world.item.Items.IRON_SHOVEL, net.minecraft.world.item.Items.BONE_MEAL}) {
            check("blocks".equals(ua.zentix.almighty.bot.BotActs.useKind(new net.minecraft.world.item.ItemStack(tool), log)), "changes blocks: " + tool);
        }
        check(ua.zentix.almighty.bot.BotActs.useKind(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BREAD), log) == null, "bread is play");
        // #592: the item tags decide: what sets down an explosive (#almighty:explosive), a lighter on TNT (#almighty:lighters).
        for (var boom : new net.minecraft.world.item.Item[] {net.minecraft.world.item.Items.END_CRYSTAL, net.minecraft.world.item.Items.TNT_MINECART}) {
            check("world.explosive".equals(ua.zentix.almighty.bot.BotActs.useKind(new net.minecraft.world.item.ItemStack(boom), log)), "explosive: " + boom);
        }
        check("world.explosive".equals(ua.zentix.almighty.bot.BotActs.useKind(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FIRE_CHARGE),
                net.minecraft.world.level.block.Blocks.TNT.defaultBlockState())), "a fire charge on TNT");
        // Fire set and a fluid poured spread on their own, as a command placing them: the owner's row decides first.
        for (var spreads : new net.minecraft.world.item.Item[] {net.minecraft.world.item.Items.FLINT_AND_STEEL, net.minecraft.world.item.Items.FIRE_CHARGE,
                net.minecraft.world.item.Items.LAVA_BUCKET, net.minecraft.world.item.Items.WATER_BUCKET}) {
            var held = new net.minecraft.world.item.ItemStack(spreads);
            check("blocks".equals(ua.zentix.almighty.bot.BotActs.useKind(held, log)) && ua.zentix.almighty.bot.BotActs.useSpreads(held), "spreads: " + spreads);
        }
        for (var plain : new net.minecraft.world.item.Item[] {net.minecraft.world.item.Items.BUCKET, net.minecraft.world.item.Items.IRON_AXE,
                net.minecraft.world.item.Items.BONE_MEAL}) {
            check(!ua.zentix.almighty.bot.BotActs.useSpreads(new net.minecraft.world.item.ItemStack(plain)), "does not spread: " + plain);
        }
        h.succeed();
    }
}
