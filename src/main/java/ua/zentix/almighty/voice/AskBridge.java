package ua.zentix.almighty.voice;

import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.feed.Feed;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * A spoken message (the client part's {@code ask}) goes the way of {@code /gm <text>}: the same inbox path (rights,
 * hourly limit, routing, ticket, away replies), the same {@code gm} feed event, marked {@code via: "voice"}. The text
 * is the player's own words, so it is untrusted as any {@code /gm} text, and at most {@value UiProtocol#MAX_ASK}
 * characters, the chat limit {@code /gm} has. Server thread.
 */
public final class AskBridge {
    public static final String VIA = "voice";

    private AskBridge() {}

    /** Ask the game master; the refusal key ({@code too_long}, {@code empty}, {@code unavailable}, {@code refused}), or null when delivered. */
    public static String ask(ServerPlayer player, String text) {
        if (text == null) return "empty";
        if (text.length() > UiProtocol.MAX_ASK) return "too_long";
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm == null) return "unavailable";
        // TODO: switch to GmCommand.submit(player, text, VIA) once it lands, and drop Feed.via.
        boolean delivered = Feed.via(VIA, () -> gm.inbox().gm(player, text));
        if (!delivered) return "refused";
        // The echo /gm gives, so the player sees what was sent in chat as when typing it.
        player.sendSystemMessage(ua.zentix.almighty.feed.GmCommand.echo(text, ua.zentix.almighty.feed.GmMessages.language(player)));
        return null;
    }
}
