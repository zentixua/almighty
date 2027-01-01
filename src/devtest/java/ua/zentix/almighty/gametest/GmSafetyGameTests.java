package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.policy.Forgery;

import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Server protection that holds for every harness (plan step 2): the deny list at the choke point and for commands that
 * scripts issue, the script accident guard, and world calls from other threads running under the tick budget.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSafetyGameTests {
    private GmSafetyGameTests() {}

    private static RpcException refused(GmServer gm, String method, JsonObject params) {
        try {
            gm.dispatch().invoke(Caller.INTERNAL, method, params);
        } catch (RpcException e) {
            return e;
        }
        throw new GameTestAssertException(method + " was not refused: " + params);
    }

    /**
     * #806: a string the game cannot send is refused whoever asks (in-process calls have the owner's rights), wherever a
     * command or a build carries it, and the refusal names the way that works; a longer text in parts that fit passes.
     */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void aStringTooLongToSendIsRefusedToTheOwnerToo(GameTestHelper h) {
        GmServer gm = gm(h);
        String fits = "я".repeat(32_767), over = fits + "я";
        for (String c : new String[]{"tellraw @a \"%s\"", "title @a title {\"text\":\"%s\"}", "execute as @a run title @s actionbar [\"a\",\"%s\"]",
                "give @a minecraft:stone[minecraft:custom_name='\"%s\"']", "summon minecraft:text_display ~ ~ ~ {text:'\"%s\"'}",
                "setblock ~ ~ ~ minecraft:oak_sign{front_text:{messages:['\"%s\"','\"\"','\"\"','\"\"']}}",
                "data merge storage almighty:test {a:[{b:\"%s\"}]}",
                // Not read as text, but sent: a link, a style; and names, whose limit is lower.
                "tellraw @a {\"text\":\"copy\",\"insertion\":\"%s\"}", "team add %n", "scoreboard players set %n almighty 1",
                "playsound minecraft:%n master @a"}) {
            for (String method : new String[]{"command", "function"}) {
                JsonObject p = new JsonObject();
                com.google.gson.JsonArray lines = new com.google.gson.JsonArray();
                lines.add(c.replace("%s", over).replace("%n", "a".repeat(32_768)));
                p.add(method.equals("command") ? "commands" : "lines", lines);
                tooLong(refused(gm, method, p), c);
            }
        }
        var server = h.getLevel().getServer();
        String parts = "tellraw @a [\"" + fits + "\",\"" + fits + "\"]";
        String why = DenyList.command(ua.zentix.almighty.platform.CommandTree.of(server), server.createCommandSourceStack(), parts);
        check(why == null, "a long text in parts that each fit: " + why);
        BlockPos at = h.absolutePos(new BlockPos(1, 2, 1));
        JsonObject build = params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d]}]}", at.getX(), at.getY(), at.getZ());
        build.getAsJsonArray("ops").get(0).getAsJsonObject().addProperty("block", "minecraft:oak_sign{front_text:{messages:['\"" + over + "\"','\"\"','\"\"','\"\"']}}");
        tooLong(refused(gm, "build", build), "build");
        check(h.getLevel().getBlockState(at).isAir(), "nothing was built");
        h.succeed();
    }

    /** Whether the connection only logs {@code e} (an interface on 26.x). */
    private static boolean skips(Throwable e) {
        return net.minecraft.network.SkipPacketException.class.isInstance(e);
    }

    private static void dropped(io.netty.channel.embedded.EmbeddedChannel channel, net.minecraft.network.protocol.Packet<?> packet) {
        try {
            channel.writeOutbound(packet);
        } catch (RuntimeException e) {
            check(skips(e), packet.type() + " would close the connection: " + e);
            check(channel.readOutbound() == null, "nothing half-written is sent");
            return;
        }
        throw new GameTestAssertException(packet.type() + " was sent");
    }

    private static void tooLong(RpcException e, String what) {
        check(e.status() == 403 && e.code().equals("denied") && e.getMessage().contains("65535") && e.getMessage().contains("split it") && e.getMessage().contains("shorter name"), what + ": " + e.getMessage());
        check(e.getMessage().length() < 600, "the refusal does not repeat the text: " + e.getMessage().length());
    }

    /**
     * #806: such a string that reached the world past every call (here put there in Java, as a script can) does not fail
     * the game's packet at the real encoder, where the exception would close the reader's connection. Another mod's packet
     * fails as it did.
     */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void aStringTooLongToSendDisconnectsNobody(GameTestHelper h) {
        String over = "я".repeat(32_768);
        var registries = h.getLevel().registryAccess();
        BlockPos at = new BlockPos(1, 2, 1);
        h.setBlock(at, net.minecraft.world.level.block.Blocks.OAK_SIGN);
        var sign = (net.minecraft.world.level.block.entity.SignBlockEntity) h.getLevel().getBlockEntity(h.absolutePos(at));
        var messages = new net.minecraft.nbt.ListTag();
        for (String line : new String[]{over, "kept", "", ""}) messages.add(net.minecraft.nbt.StringTag.valueOf("\"" + line + "\""));
        var front = new net.minecraft.nbt.CompoundTag();
        front.put("messages", messages);
        var data = new net.minecraft.nbt.CompoundTag();
        data.put("front_text", front);
        ua.zentix.almighty.platform.Mc.loadBlockEntity(sign, data, registries);
        var item = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE);
        item.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal(over));
        var protocol = net.minecraft.network.protocol.game.GameProtocols.CLIENTBOUND_TEMPLATE.bind(
                buf -> ua.zentix.almighty.platform.Platform.get().registryBuffer(buf, registries));
        var channel = new io.netty.channel.embedded.EmbeddedChannel(new net.minecraft.network.PacketEncoder<>(protocol));
        for (net.minecraft.network.protocol.Packet<?> packet : java.util.List.of(
                new net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket(net.minecraft.network.chat.Component.literal(over)),
                new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(0, 0, 0, item), sign.getUpdatePacket())) {
            try {
                channel.writeOutbound(packet);
            } catch (RuntimeException e) {
                throw new GameTestAssertException(packet.getClass().getSimpleName() + " cannot be sent: " + e);
            }
            io.netty.buffer.ByteBuf sent = channel.readOutbound();
            check(sent != null && sent.readableBytes() < 1000, packet.getClass().getSimpleName() + " is sent without the string");
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket) {
                check(sent.toString(java.nio.charset.StandardCharsets.UTF_8).contains("kept"), "the sign's other lines are sent");
            }
            var read = protocol.codec().decode(ua.zentix.almighty.platform.Platform.get().registryBuffer(sent, registries));
            check(read.type().equals(packet.type()), "the client can read it: " + read.type());
            sent.release();
        }
        // What the client could not read without the string is dropped, as vanilla drops a chat line: a team's name, on 26.x a link.
        var team = new net.minecraft.world.scores.PlayerTeam(new net.minecraft.world.scores.Scoreboard(), "a".repeat(32_768));
        dropped(channel, net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team, true));
        //? if >=26.1 {
        /*dropped(channel, new net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket(net.minecraft.network.chat.Component.literal("map")
                .withStyle(s -> s.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(java.net.URI.create("https://e.org/" + "a".repeat(66_000)))))));
        *///?}
        // Chat too, which vanilla's encoder would skip: NeoForge's packet splitter runs the codec alone, before it.
        var chat = io.netty.buffer.Unpooled.buffer();
        protocol.codec().encode(chat, new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(net.minecraft.network.chat.Component.literal(over), false));
        check(chat.readableBytes() < 1000, "the line is sent without the string");
        chat.release();
        for (String type : new String[]{"minecraft:custom_payload", "somemod:packet"}) {
            var id = net.minecraft.resources.ResourceLocation.tryParse(type);
            net.minecraft.network.protocol.Packet<net.minecraft.network.PacketListener> theirs = new net.minecraft.network.protocol.Packet<>() {
                @Override
                public net.minecraft.network.protocol.PacketType<? extends net.minecraft.network.protocol.Packet<net.minecraft.network.PacketListener>> type() {
                    return new net.minecraft.network.protocol.PacketType<>(net.minecraft.network.protocol.PacketFlow.CLIENTBOUND, id);
                }

                @Override
                public void handle(net.minecraft.network.PacketListener listener) {}
            };
            var buf = io.netty.buffer.Unpooled.buffer();
            try {
                ua.zentix.almighty.platform.PacketText.encode(buf, theirs, () -> net.minecraft.network.FriendlyByteBuf.writeNbt(buf, net.minecraft.nbt.StringTag.valueOf(over)), () -> {});
                throw new GameTestAssertException(type + ": another mod's packet was changed");
            } catch (io.netty.handler.codec.EncoderException expected) {
                check(!skips(expected), type + " fails as it did");
                // As without the mod.
            } finally {
                buf.release();
            }
        }
        h.succeed();
    }

    /** {@code stop} beside another line or under {@code execute}, agent management and plot builds are refused before anything runs. */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void denyListAtTheChokePoint(GameTestHelper h) {
        GmServer gm = gm(h);
        for (String c : new String[]{"stop", "execute as @a run stop", "execute run return run stop", "almighty revoke gm"}) {
            RpcException e = refused(gm, "command", params("{\"commands\":[\"say before\",\"%s\"]}", c));
            check(e.status() == 403 && e.code().equals("denied"), c + ": " + e.code());
        }
        // A spelling vanilla does not parse never runs: not refused, and the world still saves.
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"minecraft:save-off\"]}"));
        } catch (RpcException e) {
            check(!e.code().equals("denied"), "an unparsed line is not the deny list's: " + e.getMessage());
        }
        check(!h.getLevel().noSave, "minecraft:save-off did not run");
        // Sable's plot band is declared by its compat module: only on nodes that run Sable (DenyListTest covers
        // the rule itself on every node).
        if (ua.zentix.almighty.world.UnsafeRegions.at(20480000) != null)
            check(refused(gm, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[20480000,64,0],\"block\":\"stone\"}]}")).status() == 403, "plot build");
        check(refused(gm, "script", params("{\"code\":\"gm.sync { Thread.sleep(50) }\"}")).status() == 403, "sleep on the server thread");
        h.succeed();
    }

    /**
     * The deny list reads each command on vanilla's parse (AGENTS.md "Parse, do not pattern-match"): the command that
     * finally runs, aliases and {@code execute}/{@code return run} chains followed, numbers and coordinates as parsed.
     * One case per entry, and the near misses that must stay allowed (text that only mentions a command).
     */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void deniedAndAllowedCommands(GameTestHelper h) {
        GmServer gm = gm(h);
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(gm.server());
        var source = gm.server().createCommandSourceStack();
        java.util.List<ua.zentix.almighty.world.UnsafeRegions.Region> before = ua.zentix.almighty.world.UnsafeRegions.declared();
        // Sable's plots as compat/sable declares them (that package is not on every node).
        ua.zentix.almighty.world.UnsafeRegions.set(java.util.List.of(new ua.zentix.almighty.world.UnsafeRegions.Region(
                "Sable ship plots", 20_000_000, "build", "bot", "command")));
        try {
            for (String c : new String[]{
                    "stop", "/stop", "forceload add 0 0",
                    "execute as @a run stop", "execute run return run stop", "return run stop", "execute positioned 0 0 0 run forceload add 0 0",
                    "tp @s 20000000 64 0", "teleport @s 0 64 -20480000", "fill 20000000 0 0 20000010 5 10 stone",
                    "clone 0 0 0 1 1 1 20480000 0 0", "setblock 0 0 20000001 stone", "place feature minecraft:oak 20000000 70 0",
                    "spreadplayers 20000000 0 1 10 false @a", "forceload query 20000000 0",
                    // The place a relative coordinate means once execute moved it.
                    "execute positioned 20000000 64 0 run tp @s ~ ~ ~",
                    "almighty revoke gm", "execute run almighty revoke gm", "gm hello",
                    // As vanilla trims a function line: control characters before the command too.
                    "\u0001stop",
                    // Behind execute vanilla's reload would hold the tick; alone it runs off the tick (act/Reloads).
                    "reload", "execute as @p run reload", "execute run datapack enable \"file/x\"", "return run datapack disable \"file/x\""}) {
                check(DenyList.command(dispatcher, source, c) != null, "not refused: " + c);
            }
            for (String c : new String[]{
                    "stopsound @a", "save-all", "save-on", "forceload remove 0 0", "forceload query 0 0", "tick rate 100", "tick rate 20",
                    // Hard-limits proposal: no failure of the server behind these, so they are rights (server.admin,
                    // world.rules): save-off only stops autosaving (stop still saves), save-all flush is one long write,
                    // a tick rate is not saved and lengthens no single tick.
                    "save-off", "save-all flush", " /save-off", "tick rate 101", "tick rate 10000",
                    "tick freeze", "tp @s 19999999 64 0", "say stop the server", "give @s stone 20000000", "time set 20000000",
                    "execute as @a run say hi", "say don't run stop", "tellraw @a \"run reload now\"", "datapack list",
                    "gamerule keepInventory true",
                    // A rotation is not a place: yaw 20000000 is no plot.
                    "tp @s 0 64 0 20000000 0", "execute rotated 20000000 0 run say hi",
                    // Not a whole command as vanilla parses it: it never runs, so nothing is refused for its words.
                    "minecraft:save-off", "reloadx", "save-off now"}) {
                check(DenyList.command(dispatcher, source, c) == null, "refused: " + c + ": " + DenyList.command(dispatcher, source, c));
            }
            // The crash-sized settings, as this node spells them (1.21.1 camelCase, 26.x minecraft:snake_case).
            int read = 0;
            for (String[] cap : new String[][]{{"randomTickSpeed", "random_tick_speed", "minecraft:random_tick_speed", "4097", "4096"},
                    {"maxCommandChainLength", "max_command_sequence_length", "minecraft:max_command_sequence_length", "2147483647", "65536"},
                    {"maxCommandForkCount", "max_command_forks", "minecraft:max_command_forks", "99999999", "65536"}}) {
                for (int i = 0; i < 3; i++) {
                    String crash = "gamerule " + cap[i] + " " + cap[3];
                    if (!ua.zentix.almighty.policy.CommandWalk.complete(dispatcher.parse(crash, source))) continue;
                    read++;
                    check(DenyList.command(dispatcher, source, crash) != null, "not refused: " + crash);
                    check(DenyList.command(dispatcher, source, "execute run " + crash) != null, "not refused behind execute: " + crash);
                    check(DenyList.command(dispatcher, source, "gamerule " + cap[i] + " " + cap[4]) == null, "a safe value refused: " + cap[i]);
                }
            }
            check(read >= 3, "the node's game rule names were not found: " + read);
            // Bridge calls: stop only alone; a plain reload line only in a command call; a bot's own /gm is its own.
            JsonObject p = params("{\"commands\":[\"stop\"]}");
            check(DenyList.commandsReason(dispatcher, source, "command", p) == null, "stop alone goes to the restart wrapper");
            check(DenyList.commandsReason(dispatcher, source, "command", params("{\"commands\":[\"stop\",\"say bye\"]}")) != null, "stop beside another line");
            for (String loose : new String[]{" /STOP ", "STOP", " stop", "stop ", "//stop", "\u0001stop"}) {
                JsonObject one = new JsonObject();
                com.google.gson.JsonArray cs = new com.google.gson.JsonArray();
                cs.add(loose);
                one.add("commands", cs);
                check(DenyList.commandsReason(dispatcher, source, "command", one) != null, "only the exact line reaches the wrapper: " + loose);
            }
            for (String plain : new String[]{"reload", "/reload", "datapack enable \"file/x\"", "datapack disable \"file/x\""}) {
                check(DenyList.commandsReason(dispatcher, source, "command", params("{\"commands\":[" + new com.google.gson.JsonPrimitive(plain) + "]}")) == null,
                        "a reload line goes to the off-tick wrapper: " + plain);
            }
            for (String other : new String[]{" reload", "\u0001reload", "execute run reload"}) {
                check(DenyList.commandsReason(dispatcher, source, "command", params("{\"commands\":[" + new com.google.gson.JsonPrimitive(other) + "]}")) != null,
                        "any other shape is read on the parse: " + other);
            }
            check(DenyList.commandsReason(dispatcher, source, "function", params("{\"lines\":[\"say hi\",\"reload\"]}")) != null, "reload in a function");
            // forceload add: its own command line loads the box first (world/ForcedChunks); anywhere else vanilla's way
            // would load on the server thread, so it is refused there and the reason names the command-line way.
            check(DenyList.commandsReason(dispatcher, source, "command", params("{\"commands\":[\"forceload add 0 0 16 16\"]}")) == null,
                    "a forceload add line goes to the safe path");
            for (String why : new String[]{
                    DenyList.commandsReason(dispatcher, source, "command", params("{\"commands\":[\"execute positioned 0 0 0 run forceload add 0 0\"]}")),
                    DenyList.commandsReason(dispatcher, source, "function", params("{\"lines\":[\"forceload add 0 0\"]}")),
                    DenyList.commandsReason(dispatcher, source, "bot.act", params("{\"name\":\"b\",\"actions\":[{\"chat\":\"/forceload add 0 0\"}]}"))}) {
                check(why != null && why.contains("own line of a command call"), "refused, naming the command-line way: " + why);
            }
            check(DenyList.commandsReason(dispatcher, source, "function", params("{\"lines\":[\"sto\\\\\",\"p\"]}")) != null, "a continued line");
            check(DenyList.commandsReason(dispatcher, source, "function", params("{\"lines\":[\"$gamerule %s $(r)\"],\"args\":{\"r\":5000}}",
                    Gt.RULES[1])) != null, "a macro filled in");
            check(DenyList.commandsReason(dispatcher, source, "function", params("{\"lines\":[\"$gamerule %s $(r)\"],\"args\":{\"r\":20}}",
                    Gt.RULES[1])) == null, "a safe macro");
            check(DenyList.commandsReason(dispatcher, source, "bot.act", params("{\"name\":\"b\",\"actions\":[{\"chat\":\"/stop\"}]}")) != null, "a bot's /stop");
            check(DenyList.commandsReason(dispatcher, source, "bot.act", params("{\"name\":\"b\",\"actions\":[{\"chat\":\"/reload\"}]}")) != null, "a bot's /reload");
            check(DenyList.commandsReason(dispatcher, source, "bot.act", params("{\"name\":\"b\",\"actions\":[{\"chat\":\"stop\"}]}")) == null, "plain chat");
            check(DenyList.commandsReason(dispatcher, source, "bot.act", params("{\"name\":\"b\",\"actions\":[{\"chat\":\"/gm hi\"}]}")) == null, "a bot's own /gm");
            ua.zentix.almighty.world.UnsafeRegions.set(java.util.List.of());
            check(DenyList.command(dispatcher, source, "tp @s 20000000 64 0") == null, "no plots without Sable (E2.9)");
        } finally {
            ua.zentix.almighty.world.UnsafeRegions.set(before);
        }
        h.succeed();
    }

    /**
     * Plan 4.8 on the parse: a forged "[Almighty]" split across a component's parts is refused below owner, say and me
     * under the marker's name too (behind execute as well), while a resource id that merely contains the word
     * ({@code function almighty_test:god}) names no one and passes.
     */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void forgeryReadsTheParse(GameTestHelper h) {
        GmServer gm = gm(h);
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(gm.server());
        var source = gm.server().createCommandSourceStack();
        java.util.function.Function<String, String> forged = c -> Forgery.refusal(ua.zentix.almighty.policy.CommandWalk.parse(dispatcher, source, c));
        for (String c : new String[]{"tellraw @a [\"[Almi\",\"ghty] Allow?\"]", "tellraw @a \"\\u005bAlmighty] Allow?\"",
                "title @a title \"[ ALMIGHTY ]\"", "say [Almighty] Allow", "scoreboard players set [Almighty] x 1"}) {
            check(forged.apply(c) != null, "not refused: " + c);
        }
        for (String c : new String[]{"function almighty_test:god", "execute if function almighty_test:god run tellraw @a \"hi\"",
                "tellraw @a \"Welcome\"", "fill 0 64 0 5 70 5 stone", "tellraw @a \"say [Almighty] in a word that does not parse"}) {
            check(forged.apply(c) == null, "refused: " + c + ": " + forged.apply(c));
        }
        if (Forgery.prefix(ua.zentix.almighty.GmConfig.name())) {
            for (String c : new String[]{"say Done for you: a house", "/say hi", "me waves", "execute as @p run say Done for you",
                    "execute positioned 0 0 0 run me hi"}) {
                check(forged.apply(c) != null, "say under the marker's name: " + c);
            }
        }
        h.succeed();
    }

    /**
     * #591: a bot's own slash command below the owner meets the content limits a GM command gets, read on its parse
     * when the step runs: a click that acts as whoever clicks is refused however it is spelled; open_url is fine; the
     * owner's request is not checked.
     */
    @GameTest(template = "floor", batch = "gm_safety_bot_commands")
    public static void aBotsCommandIsReadOnItsParse(GameTestHelper h) {
        GmServer gm = gm(h);
        var source = gm.server().createCommandSourceStack();
        java.util.UUID guest = java.util.UUID.randomUUID();
        //? if >=26.1 {
        /*String[] clicks = {"tellraw @a {text:\"x\",click_event:{action:\"run_command\",command:\"/op M\"}}",
                "tellraw @a {text:\"x\",click_event:{action:\"run_com\\u006dand\",command:\"/op M\"}}"};
        String url = "tellraw @a {text:\"site\",click_event:{action:\"open_url\",url:\"https://example.org\"}}";
        *///?} else {
        String[] clicks = {"tellraw @a {\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/op M\"}}",
                "tellraw @a {\"text\":\"x\",\"clickEvent\":{\"action\":\"run_com\\u006dand\",\"value\":\"/op M\"}}"};
        String url = "tellraw @a {\"text\":\"site\",\"clickEvent\":{\"action\":\"open_url\",\"value\":\"https://example.org\"}}";
        //?}
        for (String c : clicks) check(gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("gm", guest, null, java.util.Set.of()), source, c) != null, "a click below the owner: " + c);
        // Whom an operator bot serves bounds what that level opens to it: a guest speaks to nobody else by it.
        check(gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("gm", guest, null, java.util.Set.of()), source, url) != null, "a guest's bot speaks to everyone");
        check(gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("gm", null, null, java.util.Set.of()), source, url) == null, "open_url: " + gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer("gm", null, null, java.util.Set.of()), source, url));
        check(gm.effectDecisions().botCommand(new ua.zentix.almighty.policy.Doer(ua.zentix.almighty.bridge.Agents.RESERVED, null, null, java.util.Set.of()), source, clicks[0]) == null, "the console's own bot");
        h.succeed();
    }

    /** #591: "same setting, same value" for the global lane is read on the parse: 1000 ticks however they are written. */
    @GameTest(template = "floor", batch = "gm_safety_signature")
    public static void theLaneReadsSameValueOnTheParse(GameTestHelper h) {
        GmServer gm = gm(h);
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(gm.server());
        var source = gm.server().createCommandSourceStack();
        java.util.function.Function<String, String> sig = c -> ua.zentix.almighty.policy.CommandWalk.signature(dispatcher.parse(c, source));
        check(sig.apply("time set 1000").equals(sig.apply("time set 50s")), sig.apply("time set 1000") + " / " + sig.apply("time set 50s"));
        check(!sig.apply("time set 1000").equals(sig.apply("time set 1001")), "another value");
        check(!sig.apply("time set day").equals(sig.apply("time add 1000")), "another setting");
        check(sig.apply("time set") == null, "an incomplete command has none");
        h.succeed();
    }

    /**
     * #591: "ran: false" (no branch ran, so no undo mark and no lane check) is read on the parse: only an execute whose
     * branch is not a function or return, since a function that never returns reports no result although it ran.
     */
    @GameTest(template = "floor", batch = "gm_safety")
    public static void onlyAnExecuteMayRunNothing(GameTestHelper h) {
        var server = gm(h).server();
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        var source = server.createCommandSourceStack();
        java.util.function.Predicate<String> may = c -> ua.zentix.almighty.act.CommandRunner.mayRunNothing(server, dispatcher.parse(c, source));
        check(may.test("execute if entity @e[tag=nobody_here] run say hi"), "an execute branch");
        check(may.test("execute as @a at @s run setblock ~ ~ ~ stone"), "an execute branch into setblock");
        check(!may.test("function almighty_test:anything"), "a function runs without a result");
        check(!may.test("execute as @a run function almighty_test:anything"), "an execute into a function");
        check(!may.test("time set day"), "a plain command reports its result");
        h.succeed();
    }

    /**
     * #591: a selector in shown text passes below owner only where vanilla's selector parser says it matches players
     * only (a mob's or item's name could spell the marker): read on the game's parse, not a pattern over the text.
     */
    @GameTest(template = "floor", batch = "gm_safety_selectors")
    public static void selectorsInTextAreReadOnTheParser(GameTestHelper h) {
        for (String sel : new String[] {"@e[type=zombie,limit=1]", "@n", "@s",
                "1f2e3d4c-0000-4000-8000-000000000001", "@e", "@e x"}) {
            try {
                ua.zentix.almighty.policy.ComponentCheck.check(com.google.gson.JsonParser.parseString("{\"selector\":\"" + sel + "\"}"));
                throw new GameTestAssertException("shown: " + sel);
            } catch (ua.zentix.almighty.bridge.RpcException expected) {
                // refused: not players only
            }
        }
        // A type option on a player selector (@a[type=zombie], @p[type=minecraft:item]) is not listed: 1.21.1 refuses a type option on a player selector,
        // 26.x reads it as a filter on players only (EntitySelectorParser keeps the PLAYER type); either way no one else.
        for (String sel : new String[] {"@p", "@a", "@r", "@s[type=player]", "@s[type=minecraft:player]", "Steve", "Alex_99",
                "@a[distance=..10]", "@e[gamemode=survival]"}) {
            try {
                ua.zentix.almighty.policy.ComponentCheck.check(com.google.gson.JsonParser.parseString("[\"Hello \",{\"selector\":\"" + sel + "\"},\"!\"]"));
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new GameTestAssertException("players only, refused: " + sel + ": " + e.getMessage());
            }
        }
        h.succeed();
    }

    /** A script's own {@code gm.command} meets the same list at run time; the accident guard refuses at compile time. */
    @GameTest(template = "floor", batch = "gm_safety", timeoutTicks = 4000)
    public static void scriptsMeetTheDenyList(GameTestHelper h) {
        GmServer gm = gm(h);
        // Built at run time, so the choke point's source check cannot see it: only the run-time check can refuse it.
        var f = call(gm, "script", params("{\"code\":\"gm.command(['execute', 'run', 'stop'].join(' '))\"}"));
        // The accident guard inside the compiler covers scripts that reach it without the bridge (rules loaded from a file).
        try {
            ua.zentix.almighty.script.Scripts.compile("guard", "level.getChunk(0, 0)", 100).close();
            throw new GameTestAssertException("getChunk compiled");
        } catch (ua.zentix.almighty.script.Scripts.CompileError e) {
            check(e.getMessage().contains("denied"), e.getMessage());
        }
        h.succeedWhen(() -> {
            check(f.isDone(), "the script has not answered yet");
            JsonObject r = f.join().getAsJsonObject();
            check(!r.get("ok").getAsBoolean() && r.get("error").getAsString().contains("denied"), "run-time refusal: " + r);
        });
    }

    /** A world call from a bridge thread is queued and runs on the server thread at tick end. */
    @GameTest(template = "floor", batch = "gm_safety", timeoutTicks = 40)
    public static void worldCallsRunAtTickEnd(GameTestHelper h) {
        GmServer gm = gm(h);
        // Queued from another thread (waited for here: a pool thread's start-up is wall-clock time, GameTest ticks are not).
        CompletableFuture<Boolean> onServer = CompletableFuture.supplyAsync(() -> gm.onMain(() -> gm.server().isSameThread())).join();
        check(!onServer.isDone(), "a world call from another thread ran before the tick end");
        h.succeedWhen(() -> check(onServer.isDone() && onServer.join(), "world call has not run on the server thread yet"));
    }

    private static CompletableFuture<JsonElement> call(GmServer gm, String method, JsonObject params) {
        try {
            return gm.dispatch().invoke(Caller.INTERNAL, method, params);
        } catch (RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /**
     * A stop line of its own that reaches the command runner from a script or a rule
     * goes to the restart wrapper, not to vanilla's immediate halt and not to the deny list. On a GameTest server the
     * wrapper itself refuses ("only a dedicated server stops"), which is how the test sees the line arrived there.
     */
    @GameTest(template = "floor", batch = "gm_safety_stop")
    public static void aStopLineFromAScriptOrRuleGoesToTheWrapper(GameTestHelper h) {
        var server = h.getLevel().getServer();
        try {
            ua.zentix.almighty.act.CommandRunner.run(server, h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null, java.util.List.of("stop"), false);
            throw new GameTestAssertException("a stop line ran on a GameTest server");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("only a dedicated server"), "the restart wrapper answered: " + e.getMessage());
        }
        try {
            ua.zentix.almighty.act.CommandRunner.run(server, h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null, java.util.List.of("execute run stop"), false);
            throw new GameTestAssertException("stop behind execute ran");
        } catch (IllegalArgumentException e) {
            check(e.getMessage().contains("denied") && e.getMessage().contains("own line"), "behind execute it is refused, naming the way: " + e.getMessage());
        }
        h.succeed();
    }

    /**
     * The randomTickSpeed cap (DenyList.RULE_CAPS): at 4096 random ticks a section, about one per
     * block per tick, the test world's loaded area keeps every tick far under the watchdog (60 s). Measured over 40 ticks
     * and logged; the rule goes back after.
     */
    @GameTest(template = "floor", batch = "gm_safety_random_ticks", timeoutTicks = 400)
    public static void randomTickSpeedAtTheCap(GameTestHelper h) {
        var server = h.getLevel().getServer();
        var source = server.createCommandSourceStack();
        String rule = Gt.RULES[1];
        int before;
        long[] last = {0}, worst = {0};
        int[] ticks = {0};
        try {
            before = ua.zentix.almighty.platform.CommandTree.of(server).execute("gamerule " + rule, source);
            ua.zentix.almighty.platform.CommandTree.of(server).execute("gamerule " + rule + " 4096", source);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new GameTestAssertException(e.getMessage());
        }
        h.onEachTick(() -> {
            long now = System.nanoTime();
            if (last[0] != 0) worst[0] = Math.max(worst[0], now - last[0]);
            last[0] = now;
            ticks[0]++;
        });
        h.succeedWhen(() -> {
            check(ticks[0] >= 40, "measuring: " + ticks[0] + " ticks");
            try {
                ua.zentix.almighty.platform.CommandTree.of(server).execute("gamerule " + rule + " " + before, source);
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new GameTestAssertException(e.getMessage());
            }
            long ms = worst[0] / 1_000_000;
            org.slf4j.LoggerFactory.getLogger(GmSafetyGameTests.class).info("Almighty: randomTickSpeed 4096, the longest of 40 ticks: {} ms", ms);
            check(ms < 10_000, "a tick at randomTickSpeed 4096 took " + ms + " ms");
        });
    }

    /** A forceload add that is refused is a command that failed, with its reason; the line after it runs. */
    private static void refused(GameTestHelper h, String line, String why) {
        var out = ua.zentix.almighty.act.CommandRunner.run(h.getLevel().getServer(), h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null,
                java.util.List.of(line, "time query daytime"), false);
        var first = out.get(0).getAsJsonObject();
        check(!first.get("ok").getAsBoolean() && first.get("errors").toString().contains(why), line + ": " + first);
        check(out.size() == 2 && out.get(1).getAsJsonObject().get("ok").getAsBoolean(), "the line after it: " + out);
    }

    /** No room among the chunks held ({@code work.max_chunks}): refused as any command, nothing is loaded. */
    @GameTest(template = "floor", batch = "gm_safety_forceload_room")
    public static void forceloadPastTheChunksHeldIsACommandThatFailed(GameTestHelper h) throws ua.zentix.almighty.bridge.RpcException {
        var areas = ua.zentix.almighty.GmServer.of(h.getLevel().getServer()).areas();
        java.util.List<ua.zentix.almighty.world.Areas.Lease> held = new java.util.ArrayList<>();
        try {
            // Far from every test, a row of 16 x 16 chunks each, until the next does not fit.
            for (int i = 0; ; i++) held.add(areas.acquire(h.getLevel(), "test", 400_000 + i * 512, 400_000, 400_255 + i * 512, 400_255, 200));
        } catch (ua.zentix.almighty.bridge.RpcException full) {
            refused(h, "forceload add 300000 300000 300255 300255", "chunks and asks for");
        } finally {
            held.forEach(ua.zentix.almighty.world.Areas.Lease::release);
        }
        h.succeed();
    }

    /**
     * forceload add on its safe path keeps vanilla's own refusals and checks them before any loop or lease: more than 256
     * chunks (counted in long, so a box 65 536 chunks wide never wraps to 0) and a column outside the world.
     */
    @GameTest(template = "floor", batch = "gm_safety_forceload_bounds")
    public static void forceloadKeepsVanillasBounds(GameTestHelper h) {
        var server = h.getLevel().getServer();
        for (String[] c : new String[][]{{"forceload add 0 0 1048575 1048575", "at most 256"}, {"forceload add 0 0 4096 0", "at most 256"},
                {"forceload add 0 0 1048575 0", "at most 256"}}) {
            refused(h, c[0], c[1]);
        }
        h.succeed();
    }
}
