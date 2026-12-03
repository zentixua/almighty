package ua.zentix.almighty.act;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The game master's words to players: chat with its display name, a title in the middle of the screen, or a line
 * above the hotbar. Text is a string ({@code text}) or a JSON text component ({@code component}, as in {@code /tellraw}).
 *
 * <p>Chat has two shapes (Artem, 29.11), the agent's own speech, apart from the server's marked lines
 * ({@link ua.zentix.almighty.policy.Prompts}): to everyone "Almighty: text" (the name in a calm accent colour, not
 * bold, the text plain white), and to listed players "Almighty → you: text" in gray italic, as a vanilla whisper
 * reads, so a private answer never looks public. Neither shape is one a player's chat or {@code /msg} produces.
 */
public final class Chat {
    private static final Logger LOG = LogUtils.getLogger();

    private Chat() {}

    /** Whether the world's style sends this reply to its requester alone (never public instead). Server thread. */
    private static boolean privateReply(MinecraftServer server, Args args, String style) {
        if (args.has("to") || !style.equals("chat") || args.caller().requester() == null) return false;
        return GmServer.of(server) instanceof GmServer gm && gm.profile().style().replyPrivately(server.getPlayerList().getPlayerCount());
    }

    /** Whether {@code name} is the requester's own (by their ticket) and they are offline: only then a line waits for them. */
    private static boolean requesterNamed(MinecraftServer server, Args args, String name) throws RpcException {
        java.util.UUID requester = args.caller().requester();
        if (requester == null || server.getPlayerList().getPlayer(requester) != null || !(GmServer.of(server) instanceof GmServer gm)) return false;
        String ticket = args.string("for", null);
        var t = ticket == null ? null : gm.tickets().peek(ticket);
        return t != null && requester.equals(t.player()) && ua.zentix.almighty.policy.Nodes.isSelf(requester, t.name(), name);
    }

    /** A reply for a requester who left: kept for their next join (G87); the result says so. */
    private static JsonElement keptForJoin(MinecraftServer server, java.util.UUID requester, Component text) throws RpcException {
        if (!(GmServer.of(server) instanceof GmServer gm)) throw RpcException.notFound("The player who asked is not online: the reply was not sent");
        gm.keepFor(requester, text.getString());
        JsonObject out = new JsonObject();
        out.addProperty("kept_for_join", true);
        out.addProperty("plain", "The player who asked has left; they get this line when they join next.");
        return out;
    }

    public static JsonElement say(MinecraftServer server, Args args) throws RpcException {
        Component text = text(server, args);
        String style = args.string("style", "chat").toLowerCase(Locale.ROOT);
        List<ServerPlayer> to = new ArrayList<>();
        // The world's [style] (F11): a reply to a request without recipients goes to its requester alone where the
        // profile says so (private, or auto above public_fallback_at players online).
        boolean styled = privateReply(server, args, style);
        boolean addressed = args.has("to") || styled;
        if (styled) {
            ServerPlayer only = server.getPlayerList().getPlayer(args.caller().requester());
            // A private reply whose requester has left goes to nobody now: never to public chat instead; it is kept for
            // their next join (G87).
            if (only == null) return keptForJoin(server, args.caller().requester(), text);
            to.add(only);
        } else if (args.has("to")) {
            List<String> missing = new ArrayList<>();
            for (String name : args.strings("to")) {
                ServerPlayer p = ua.zentix.almighty.platform.Mc.playerByName(server, name);
                if (p == null) missing.add(name);
                else to.add(p);
            }
            // G87: the requester who left, alone among the recipients, gets it at their next join.
            if (!missing.isEmpty() && to.isEmpty() && missing.size() == 1 && requesterNamed(server, args, missing.get(0))) {
                return keptForJoin(server, args.caller().requester(), text);
            }
            if (!missing.isEmpty()) throw RpcException.notFound("Not online: " + String.join(", ", missing));
        } else {
            to.addAll(server.getPlayerList().getPlayers());
        }
        // done (design 4.3): this line closes the request it answers; when its work is all finished it is the receipt,
        // with the receipt's [Undo] for the requester, and the server sends no "Done for you" line of its own.
        String closed = null;
        Long undo = null;
        java.util.UUID requester = args.caller().requester();
        if (args.bool("done", false)) {
            String ticket = args.string("for", null);
            if (requester == null || ticket == null) throw RpcException.badRequest("done: with for, the ticket of the request this line closes");
            // Only a chat line the requester actually reads can be their receipt (it carries the [Undo]); otherwise the
            // server's own receipt stays.
            ServerPlayer asker = server.getPlayerList().getPlayer(requester);
            boolean reaches = style.equals("chat") && asker != null && (addressed ? to.contains(asker)
                    : !(GmServer.of(server) instanceof GmServer g && g.mutes() != null && g.mutes().muted(requester)));
            if (!reaches) closed = "kept";
            else if (GmServer.of(server) instanceof GmServer gm) {
                String[] state = {null};
                undo = gm.closeByReply(ticket, s -> state[0] = s);
                closed = state[0];
            }
        }
        Long undoChange = undo;
        java.util.function.BiFunction<ServerPlayer, Component, Component> withUndo = (p, line) -> undoChange != null && p.getUUID().equals(requester)
                ? line.copy().append(ua.zentix.almighty.policy.Prompts.undoButton(undoChange, ua.zentix.almighty.feed.GmMessages.language(p))) : line;
        switch (style) {
            case "chat" -> {
                if (addressed) to.forEach(p -> p.sendSystemMessage(withUndo.apply(p, Markup.forPlayer(whisper(text, ua.zentix.almighty.feed.GmMessages.language(p)), p))));
                else {
                    Component line = speech(args.caller().agent() == null ? GmConfig.name() : GmConfig.displayName(args.caller().name()), text);
                    ua.zentix.almighty.feed.Mutes.broadcast(server, line, p -> withUndo.apply(p, Markup.forPlayer(line, p)));
                }
            }
            case "title", "subtitle" -> {
                int fadeIn = args.integer("fade_in", 10, 0, 200), stay = args.integer("stay", 70, 0, 1200), fadeOut = args.integer("fade_out", 20, 0, 200);
                for (ServerPlayer p : to) {
                    p.connection.send(new ClientboundSetTitlesAnimationPacket(fadeIn, stay, fadeOut));
                    if (style.equals("title")) {
                        p.connection.send(new ClientboundSetTitleTextPacket(text));
                    } else {
                        // A subtitle is visible only alongside a title: an empty title makes it visible.
                        p.connection.send(new ClientboundSetSubtitleTextPacket(text));
                        p.connection.send(new ClientboundSetTitleTextPacket(Component.empty()));
                    }
                }
            }
            case "actionbar" -> to.forEach(p -> p.sendSystemMessage(text, true));
            default -> throw RpcException.badRequest("style: chat, title, subtitle or actionbar");
        }
        if (!style.equals("chat") || addressed) LOG.info("GM ({}): {}", style, text.getString());
        // A reply opens a conversation: the players' next lines reach the GM without its name.
        if (GmServer.of(server) instanceof GmServer gm) gm.inbox().replied(addressed ? to : null);
        JsonObject out = new JsonObject();
        out.addProperty("players", to.size());
        if (closed != null) {
            // closed: this line was the receipt; working: the server's receipt comes when the work ends; kept: the line
            // does not reach the requester as chat, so the server's receipt stays; none: nothing open.
            out.addProperty("request", closed);
            if (undo != null) out.addProperty("undo_change", undo);
        }
        return out;
    }

    /** The colour of the game master's name in its public lines. */
    public static final ChatFormatting NAME_COLOR = ChatFormatting.DARK_AQUA;

    /**
     * A public line: "Almighty: text", the speaking agent's display name coloured (E7.3: each GM its own), the text as
     * the agent styled it (white by default).
     */
    public static Component speech(String name, Component text) {
        return Component.empty().append(Component.literal(name).withStyle(NAME_COLOR)).append(": ").append(text);
    }

    /** A private line: "Almighty → you: text" in gray italic (the agent's own colours inside stay), in the reader's language. */
    public static Component whisper(Component text, String lang) {
        return Component.empty().withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC)
                .append(ua.zentix.almighty.feed.GmMessages.get("almighty.say.to_you", lang)).append(text);
    }

    /** The prefix of the server's own confirmations and receipts; agent text below owner may not carry it. */
    public static final String RESERVED = "[Almighty]";

    private static Component text(MinecraftServer server, Args args) throws RpcException {
        boolean owner = owner(server, args);
        // G36 (principle 2): clicks that act as whoever clicks are the content kind speak.clicks, refused below the owner
        // by default and kept where a row lifts it for the speaker, as for a command's components.
        boolean clicks = owner || clicksLifted(server, args);
        Component c;
        if (args.has("component")) {
            JsonElement json = args.raw().get("component").deepCopy();
            // Below owner (plan 4.8): no buttons that run or type commands as the clicker (on 1.21.1 a run_command
            // click runs without a prompt). Stripped in the JSON, so translation arguments are covered too.
            if (!clicks) strip(json);
            c = ComponentSerialization.CODEC.parse(server.registryAccess().createSerializationContext(JsonOps.INSTANCE), json)
                    .getOrThrow(error -> RpcException.badRequest("component: " + error));
        } else {
            c = Markup.text(server, args, owner, clicks);
        }
        if (!owner && ua.zentix.almighty.policy.Forgery.prefix(c.getString())) {
            throw new RpcException(403, "policy", "Text may not contain " + RESERVED + " (reserved for the server's own messages)");
        }
        // The server writes the name before the agent's text; text that writes it again ("Almighty: …", "Almighty →
        // you: …") would read as a second, separate line of the game master's (a forged private answer).
        if (!owner && ua.zentix.almighty.policy.Forgery.speaker(c.getString())) {
            throw new RpcException(403, "policy", "Text may not write a game master's name as a speaker (" + GmConfig.name()
                    + ": or " + GmConfig.name() + " →): the server adds it");
        }
        return c;
    }

    /** Whether this call speaks with owner rights (in-process calls do). */
    private static boolean owner(MinecraftServer server, Args args) throws RpcException {
        if (args.caller().agent() == null) return true;
        GmServer gm = GmServer.of(server);
        return gm != null && gm.gate().rights(args.caller(), args.raw()).effective() == ua.zentix.almighty.policy.Role.OWNER;
    }

    /** Whether a row of the rights table lifts {@code speak.clicks} for this call's speaker (G36). */
    private static boolean clicksLifted(MinecraftServer server, Args args) throws RpcException {
        GmServer gm = GmServer.of(server);
        return gm != null && gm.gate().contentLifted(gm.gate().rights(args.caller(), args.raw())).test(ua.zentix.almighty.policy.ContentLimits.CLICKS);
    }

    /** Click actions that never act as whoever clicks: everything else (run_command, suggest_command, show_dialog, custom) goes. */
    static final java.util.Set<String> SAFE_CLICKS = java.util.Set.of("open_url", "copy_to_clipboard", "change_page");

    /** Remove click events that act as whoever clicks, at any depth of a JSON text component (plan 4.8). */
    static void strip(JsonElement e) {
        if (e instanceof com.google.gson.JsonArray a) {
            for (JsonElement x : a) strip(x);
        } else if (e instanceof JsonObject o) {
            for (String key : new String[]{"clickEvent", "click_event"}) {
                if (!o.has(key)) continue;
                JsonElement action = o.get(key) instanceof JsonObject click ? click.get("action") : null;
                String id = action != null && action.isJsonPrimitive() ? action.getAsString().toLowerCase(java.util.Locale.ROOT) : "";
                if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
                if (!SAFE_CLICKS.contains(id)) o.remove(key);
            }
            for (var entry : o.entrySet()) strip(entry.getValue());
        }
    }
}
