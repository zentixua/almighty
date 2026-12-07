package ua.zentix.almighty.voice;

import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.feed.GmCommand;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * A spoken message (the client part's {@code ask}) goes the way of {@code /gm <text>}: the same inbox path (rights,
 * hourly limit, routing, ticket, away replies), the same {@code gm} feed event (still {@code via: "gm"}, the way it was addressed), marked {@code input: "voice"}. The text
 * is the player's own words, so it is untrusted as any {@code /gm} text, and at most {@value UiProtocol#MAX_ASK}
 * characters: a long recording arrives whole (a typed {@code /gm} line is held to 256 by the client's chat box). Server thread.
 */
public final class AskBridge {
    public static final String VIA = "voice";

    private AskBridge() {}

    /**
     * Ask the game master; the refusal key, or null when delivered: {@code too_long}, {@code empty}, or why the /gm
     * path did not take it ({@code not_heard}, {@code limit}, {@code unavailable}), which the
     * client's HUD shows (F12: never a bare "not sent"). Refusals are logged for the owner, never the text.
     */
    public static String ask(ServerPlayer player, String text) {
        if (text == null) return "empty";
        if (text.length() > UiProtocol.MAX_ASK) return "too_long";
        // The /gm path itself: inbox (rights, limits, routing, ticket, notices), the echo, the "unavailable" answer.
        String why = GmCommand.refusal(player, text, VIA);
        if (why != null) {
            com.mojang.logging.LogUtils.getLogger().info("Almighty voice: {} ({}) spoken message not passed on: {}",
                    ua.zentix.almighty.platform.Mc.name(player.getGameProfile()), player.getUUID(), why);
        }
        return why;
    }
}
