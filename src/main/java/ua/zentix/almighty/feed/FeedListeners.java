package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.DisplayInfo;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Logins;

/**
 * Game events to the streams: chat ({@code chat}, and a line addressed to the GM on {@code player/<p>} too:
 * {@link Inbox}), joins and leaves, player deaths with cause, advancements, dimension changes and player commands
 * (as {@link TypedCommand} lets them be read) on {@code game/<type>}, each with its player as the source. The loader calls these as an
 * observer, last (NeoForge: {@code LOWEST} priority; the bus does not deliver events canceled by another mod there).
 */
public final class FeedListeners {
    private FeedListeners() {}

    public static void onChat(ServerPlayer player, String raw) {
        if (!Logins.here(player)) return;
        JsonObject d = who(player);
        d.addProperty("text", raw);
        d.add("untrusted", Inbox.untrusted("text"));
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm != null) gm.inbox().chat(player, d, raw);
    }

    /** A player is on the server's list: they have come once their login is done, at once or later ({@link Logins}). */
    public static void onLogin(ServerPlayer p) {
        if (!Logins.waits(p)) arrived(p);
    }

    /** A player has come and is who they say. */
    public static void arrived(ServerPlayer p) {
        java.util.List<Runnable> waited = Logins.arrive(p);
        // The gate's player snapshot follows joins at once (a case twin who just joined is never read as "yourself").
        ua.zentix.almighty.policy.Nodes.refresh(Mc.server(p));
        add(p, "join", where(p));
        GmServer gm = GmServer.of(Mc.server(p));
        // Plan 4.5: joining players are told an AI reads messages addressed to it (safety.privacy_notice); not bots.
        if (gm != null && gm.bots().of(p) == null && gm.policies().current().safety().privacyNotice()) privacyNotice(p);
        // A lifted default that concerns players is told at every join; not to bots.
        if (gm != null && gm.bots().of(p) == null) {
            gm.lifted().joined(gm, p);
            if (gm.endedRights() != null) gm.endedRights().joined(p);
        }
        // What reached this player while offline (to/<p> lines kept for them) is shown at their join.
        if (gm != null && gm.bots().of(p) == null) gm.kept().showKept(p);
        // Vanilla re-sends no resource pack on reconnect: the packs active for this player go again.
        if (gm != null) gm.packs().joined(p);
        // A single-player world opened to LAN: the first guest makes the agent ask the host once.
        if (gm != null && !Mc.server(p).isDedicatedServer()) {
            com.mojang.authlib.GameProfile host = Mc.server(p).getSingleplayerProfile();
            gm.setup().lanGuest(p, host == null ? null : Mc.id(host), Mc.server(p).isPublished());
        }
        ua.zentix.almighty.ui.UiChannel.arrived(p);
        waited.forEach(Runnable::run);
    }

    /**
     * The scoreboard tag a player gets once told of the AI (kept with their player data, on every version and loader):
     * the notice comes on a player's first join, not every join. A new tag name would tell everyone
     * again, for a notice that changes what it says.
     */
    public static final String NOTICE_TAG = "almighty.privacy_notice.1";

    /**
     * The privacy notice, once per player: a server line (the marker, gray) that says what the AI reads and acts on,
     * as {@code Addressing} decides it (/gm, its name, a conversation after it answers, all chat of a player alone);
     * a click puts "/gm " in the chat box. True if it was sent now.
     */
    public static boolean privacyNotice(ServerPlayer p) {
        if (Mc.tags(p).contains(NOTICE_TAG) || !p.addTag(NOTICE_TAG)) return false;
        String lang = GmMessages.language(p);
        net.minecraft.network.chat.Component hover = GmMessages.get("almighty.gm.privacy_hover", lang);
        p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.line(GmMessages.get("almighty.gm.privacy_notice", lang).copy()
                .withStyle(s -> s.withClickEvent(Mc.suggestCommand("/gm ")).withHoverEvent(Mc.showText(hover)))));
        return true;
    }

    /**
     * A player is leaving and nothing of theirs is gone yet: what a permission plugin says of them is kept for the work
     * they leave behind (#693). Before {@link #onLogout}, and before a permission plugin lets go of them.
     */
    public static void onLeaving(ServerPlayer p) {
        // Whoever only had the name leaves everything of the player it belongs to as it is.
        if (!Logins.here(p)) return;
        ua.zentix.almighty.policy.Nodes.left(p);
        GmServer gm = GmServer.of(Mc.server(p));
        if (gm != null) gm.absent().left(p);
    }

    public static void onLogout(ServerPlayer p) {
        ua.zentix.almighty.ui.UiChannel.left(p);
        Logins.left(p);
        GmServer gm = GmServer.of(Mc.server(p));
        if (gm != null) gm.clients().left(p);
        if (!Logins.here(p)) return;
        if (gm != null) gm.seen().left(p);
        add(p, "leave", where(p));
        if (gm != null) gm.inbox().left(p);
        if (gm != null) gm.packs().left(p);
        if (gm != null) gm.lifted().left(p);
    }

    public static void onDeath(ServerPlayer p, DamageSource source) {
        JsonObject d = where(p);
        d.addProperty("message", source.getLocalizedDeathMessage(p).getString());
        // Death messages carry names, which players choose (an item or a named mob): anybody's words, not those of who died.
        ua.zentix.almighty.stream.Words.unknown(d, "message", "killer");
        Entity killer = source.getEntity();
        if (killer != null && killer != p) d.addProperty("killer", killer.getName().getString());
        add(p, "death", d);
    }

    public static void onAdvancement(ServerPlayer p, AdvancementHolder advancement) {
        DisplayInfo display = advancement.value().display().orElse(null);
        if (display == null || !ua.zentix.almighty.platform.Mc.announces(display)) return;
        JsonObject d = who(p);
        d.addProperty("title", ua.zentix.almighty.platform.Mc.title(display).getString());
        add(p, "advancement", d);
    }

    public static void onDimension(ServerPlayer p, ResourceKey<Level> from, ResourceKey<Level> to) {
        JsonObject d = who(p);
        d.addProperty("from", Mc.id(from).toString());
        d.addProperty("to", Mc.id(to).toString());
        add(p, "dimension", d);
    }

    /** A player's client has loaded a pack of the game master's, or declined it, or failed to. */
    public static void onPack(ServerPlayer p, String pack, String state) {
        JsonObject d = who(p);
        d.addProperty("pack", pack);
        d.addProperty("state", state);
        add(p, "pack", d);
    }

    /** A command about to run (the loader's command event, before execution). */
    public static void onCommand(CommandSourceStack source, String command) {
        // Only commands typed by the player: a GM command as the player (commandAs) is not their command.
        if (!(Mc.typedBy(source) instanceof ServerPlayer p)) return;
        String readable = TypedCommand.readable(source, command);
        if (readable == null) return;
        // Player-authored text: each agent reads it only if the player may reach it (ApiStreams.heardBy, by trust floor).
        JsonObject d = who(p);
        d.addProperty("command", readable);
        d.add("untrusted", Inbox.untrusted("command"));
        add(p, "command", d);
    }

    /**
     * Who: name, UUID, whether the identity is verified ({@link Identity}), Bedrock through Floodgate, and the client
     * language (so the GM answers in it).
     */
    public static JsonObject who(Player p) {
        JsonObject d = new JsonObject();
        d.addProperty("player", Mc.name(p.getGameProfile()));
        d.addProperty("uuid", p.getUUID().toString());
        d.addProperty("verified", Identity.verified(p.getUUID()));
        if (Identity.bedrock(p.getUUID())) d.addProperty("bedrock", true);
        if (p instanceof ServerPlayer sp) d.addProperty("lang", sp.clientInformation().language());
        // A GM bot is a player to everyone, but the GM needs to distinguish its actions from human actions.
        if (p instanceof ServerPlayer sp && GmServer.of(Mc.server(sp)) instanceof GmServer gm && gm.bots().of(sp) != null) d.addProperty("bot", true);
        return d;
    }

    static JsonObject where(ServerPlayer p) {
        JsonObject d = who(p);
        d.addProperty("dimension", Mc.id(p.level().dimension()).toString());
        d.addProperty("x", p.getBlockX());
        d.addProperty("y", p.getBlockY());
        d.addProperty("z", p.getBlockZ());
        return d;
    }

    /** A game event on {@code game/<type>}, its player the source, who is here. */
    private static void add(ServerPlayer p, String type, JsonObject data) {
        if (!Logins.here(p)) return;
        GmServer gm = GmServer.of(Mc.server(p));
        if (gm != null) gm.streams().append("game/" + type, ua.zentix.almighty.stream.Streams.Source.player(Mc.name(p.getGameProfile())),
                GmServer.typed(type, data));
    }
}
