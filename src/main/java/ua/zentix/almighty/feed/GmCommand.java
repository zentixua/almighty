package ua.zentix.almighty.feed;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

/**
 * A player's private channel to the game master: any player can use {@code /gm <text>}. The text enters the feed
 * as a {@code gm} event (player, location, text), hidden from other players and operators; the sender sees a gray
 * line "To Almighty: ..." ({@link #echo}). The game master can reply privately with {@code say} and {@code to}.
 * {@code /gm @<agent> <text>} addresses another agent ({@link Inbox}).
 */
public final class GmCommand {
    static final String NAME = "gm";

    private GmCommand() {}

    public static void register(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal(NAME)
                .then(Commands.argument("text", StringArgumentType.greedyString())
                        .executes(c -> send(c.getSource(), StringArgumentType.getString(c, "text")))));
    }

    static int send(CommandSourceStack source, String text) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        // Only what the player typed: "execute as <player> run gm …" (from the GM, a function or another player)
        // would otherwise speak, and mint a ticket, in that player's name.
        if (Mc.typedBy(source) != player) {
            source.sendFailure(Component.literal("/gm speaks only for the player who types it"));
            return 0;
        }
        if (GmServer.of(source.getServer()) == null) {
            source.sendFailure(GmMessages.unavailable(player.clientInformation().language()));
            return 0;
        }
        return submit(player, text, "gm") ? 1 : 0;
    }

    /**
     * The one entry for a player's message to the game master: {@code /gm <text>} and the client mod's voice
     * ({@code via} "gm" typed, "voice" spoken). The caller has made sure the player themself said it. On acceptance
     * the player sees their echo first, then any away or paused notice; refused (not heard, over the limit), the
     * server tells them why and there is no echo. Server thread. False if refused or the GM is not running.
     */
    public static boolean submit(ServerPlayer player, String text, String via) {
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm == null) {
            player.sendSystemMessage(GmMessages.unavailable(GmMessages.language(player)));
            return false;
        }
        String lang = GmMessages.language(player);
        // Only the sender, never broadcast to operators. The "received" acknowledgement, before any notice.
        return gm.inbox().gm(player, text, via, () -> player.sendSystemMessage(echo(text, lang)));
    }

    /** The sender's own copy of their /gm line, in their language: "To Almighty: …" / "Ведущему: …" (every node). */
    public static Component echo(String text, String lang) {
        return GmMessages.get("almighty.gm.echo", lang, text).copy().withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC);
    }
}
