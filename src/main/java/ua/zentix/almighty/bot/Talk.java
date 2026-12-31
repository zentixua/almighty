package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.LastSeenMessages;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.DenyList;

import java.util.BitSet;
import java.util.List;

/** The steps by which a bot speaks, gives commands and presses what it was sent: a button in the chat, one of a dialog. */
final class Talk {
    private Talk() {}

    /**
     * Chat and commands use packets, like a client. A bot cannot sign messages (it has no Mojang key): a server with
     * {@code enforce-secure-profile} would reject chat and commands with signable text ({@code /msg}, {@code /me}),
     * and clients of that server hide unsigned player messages. Then use the command-block text path: NeoForge chat
     * event and broadcast as a "disguised" message; commands use the bot's source without a signature.
     */
    record Chat(String text) implements Steps.Step {
        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "chat");
            MinecraftServer server = Mc.server(p);
            boolean unsigned = server.enforceSecureProfile() && p.getChatSession() == null;
            if (!text.startsWith("/") && GmServer.of(server) instanceof GmServer gm) {
                String why = gm.effectDecisions().botSpeech(bot.agent(), bot.requester());
                if (why != null) {
                    out.addProperty("refused", why);
                    gm.bots().acts().refused(bot, "chat", why, bot.requester());
                    return true;
                }
            }
            if (text.startsWith("/")) {
                command(bot, p, text.substring(1), "chat", out);
            } else if (unsigned) {
                out.addProperty("unsigned", true);
                Component decorated = Platform.get().decorateChat(p, Component.literal(text));
                if (decorated != null) server.getPlayerList().broadcastChatMessage(PlayerChatMessage.system(text).withUnsignedContent(decorated), p, ChatType.bind(ChatType.CHAT, p));
            } else {
                //? if >=26.3 {
                /*bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, java.util.Optional.empty(),
                        new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet(), LastSeenMessages.Update.IGNORE_CHECKSUM)));
                *///?} else if >=26.1 {
                /*bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, null,
                        new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet(), LastSeenMessages.Update.IGNORE_CHECKSUM)));
                *///?} else {
                bot.send(new ServerboundChatPacket(text, bot.chatTime(), 0L, null, new LastSeenMessages.Update(bot.takeChatAcks(), new BitSet())));
                //?}
            }
            return true;
        }
    }

    /**
     * A command in the bot's name, typed or by a button: whoever wrote the button, the bot's own rights and its program's limits
     * decide, here and nowhere else. {@code by}: the step, for its refusal.
     */
    private static void command(Bot bot, ServerPlayer p, String command, String by, JsonObject out) {
        MinecraftServer server = Mc.server(p);
        CommandSourceStack source = p.createCommandSourceStack();
        // The deny list at run time, as CommandRunner checks every GM command: a bot's command reaches vanilla
        // as its player, past the bridge's pre-check (the place it resolves ~ from is the bot's own here).
        String denied = DenyList.botCommand(CommandTree.of(server), source, command);
        // Below the owner, the content limits a GM command gets, on the parse (clicks, the marker; #591).
        if (denied == null && GmServer.of(server) instanceof GmServer gm) {
            denied = gm.effectDecisions().botCommand(bot.agent(), bot.requester(), bot.mind(), source, command);
        }
        if (denied != null) {
            out.addProperty("refused", denied);
            // As every refused act: who can allow it in the bot's inbox, and the requester told.
            if (GmServer.of(server) instanceof GmServer gm) gm.bots().acts().refused(bot, by + " /" + command, denied, bot.requester());
        } else if (server.enforceSecureProfile() && p.getChatSession() == null && Mc.signable(CommandTree.of(server).parse(command, source))) {
            out.addProperty("unsigned", true);
            server.getCommands().performPrefixedCommand(source, command);
        } else {
            bot.send(new ServerboundChatCommandPacket(command));
        }
    }

    /**
     * A press on a button by its words or its number: of the dialog that is open, else of the newest line in the inbox that has it
     * ({@code line}: of that one). {@code with}: what a dialog's inputs hold.
     */
    record PressButton(JsonElement button, long line, JsonObject with) implements Steps.Step {
        static PressButton parse(Args a) throws RpcException {
            JsonElement button = a.raw().get("press_button");
            if (!button.isJsonPrimitive() || button.getAsJsonPrimitive().isBoolean()) throw RpcException.badRequest("press_button: the words on it, or its number from 0");
            JsonElement with = a.has("with") ? a.raw().get("with") : new JsonObject();
            if (!(with instanceof JsonObject inputs)) throw RpcException.badRequest("with: an object, {\"<input's key>\": what it holds}");
            return new PressButton(button, a.has("line") ? a.integer("line", 1, Integer.MAX_VALUE) : 0, inputs);
        }

        @Override
        public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
            out.addProperty("do", "press_button");
            //? if >=26.1 {
            /*if (bot.dialog != null && line == 0) {
                OpenDialog dialog = bot.dialog;
                int at = Buttons.find(dialog.labels(), button);
                if (at < 0) return none(out, dialog.labels(), "the open dialog has");
                var click = dialog.press(at, with, bot);
                // Closed before what it does: that may open the next one.
                if (!dialog.stays()) bot.dialog = null;
                out.addProperty("pressed", dialog.labels().get(at));
                if (click.isPresent()) press(bot, p, click.get(), out);
                return true;
            }
            *///?}
            if (!with.isEmpty()) throw new Steps.Failed("with: no dialog is open");
            Buttons.Button found = bot.button(line, button);
            if (found == null) return none(out, bot.buttons(line).stream().map(Buttons.Button::label).toList(), line > 0 ? "line " + line + " has" : "the inbox has");
            out.addProperty("pressed", found.label().strip());
            press(bot, p, found.click(), out);
            return true;
        }

        private boolean none(JsonObject out, List<String> labels, String where) {
            JsonArray has = new JsonArray();
            labels.forEach(has::add);
            out.add("buttons", has);
            return Steps.ignored(out, "no button " + button + ": " + where + (labels.isEmpty() ? " none" : " others"));
        }
    }

    //? if >=26.1 {
    /*// Escape on a dialog: what it does when it is closed so.
    static boolean escape(Bot bot, ServerPlayer p, JsonObject out) {
        var click = bot.dialog.escape();
        if (click == null) return Steps.ignored(out, "this dialog closes by its buttons alone (press_button)");
        bot.dialog = null;
        if (click.isPresent()) press(bot, p, click.get(), out);
        return true;
    }
    *///?}

    /** What the client does at a click: a command and a custom click go to the server, the rest stays with the reader. */
    private static void press(Bot bot, ServerPlayer p, ClickEvent click, JsonObject out) {
        String does = Buttons.kind(click), value = Buttons.value(click);
        out.addProperty("does", does);
        out.addProperty("value", value);
        switch (does) {
            case "run_command" -> {
                //? if <26.1 {
                if (!value.startsWith("/")) {
                    Steps.ignored(out, "the game runs only a command that begins with /");
                    return;
                }
                //?}
                command(bot, p, value.startsWith("/") ? value.substring(1) : value, "press_button", out);
            }
            //? if >=26.1 {
            /*case "custom" -> {
                ClickEvent.Custom c = (ClickEvent.Custom) click;
                bot.send(new net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket(c.id(), c.payload()));
            }
            case "show_dialog" -> bot.show(((ClickEvent.ShowDialog) click).dialog().value());
            *///?}
            default -> out.addProperty("only_shown", true);
        }
    }
}
