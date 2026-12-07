package ua.zentix.almighty.feed;

import net.minecraft.ChatFormatting;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * The long-text box behind {@code /gm} alone (06.12 P3): the chat box cuts a typed line at 256 characters, so a long
 * request is written here, up to {@link UiProtocol#MAX_ASK} (2000, as voice), line breaks kept. On 26.x it is a vanilla
 * dialog with a multiline text input that submits through a custom click action ({@code dynamic/custom}, not
 * {@code dynamic/run_command}: a command string may not hold a line break, and the server disconnects a client that
 * sends one); on 1.21.1 it is the optional client part's screen ({@code compose} over {@code almighty:ui}); without
 * either, {@code /gm} alone keeps its chat menu. Either way the text goes the {@code /gm} path
 * ({@link GmCommand#refusal}: rights, limits, routing, ticket, echo), marked {@code input: "box"}, untrusted as any
 * player text. Server thread.
 */
public final class LongText {
    /** The dialog's submit action (a custom click id in the mod's namespace) and the input's key in its payload. */
    public static final String ACTION = "gm_text", KEY = "text";
    /** The {@code input} mark of a message written in the box (the feed event, the audit). */
    public static final String INPUT = UiProtocol.VIA_BOX;

    private LongText() {}

    /** The dialog's submit action id, {@code almighty:gm_text}. */
    public static ResourceLocation action() {
        return ResourceLocation.fromNamespaceAndPath(Almighty.ID, ACTION);
    }

    /**
     * {@code /gm} alone: opens the box where this player has one: the dialog on 26.x (with the menu's actions as its
     * buttons), the client part's screen on 1.21.1 when their client offers it. False when neither: the caller shows
     * the chat menu.
     */
    public static boolean open(ServerPlayer player, boolean muted) {
        String lang = GmMessages.language(player);
        String name = Status.name();
        java.util.List<Mc.DialogButton> buttons = java.util.List.of(
                new Mc.DialogButton(t("almighty.gm.menu.stop", lang), t("almighty.gm.menu.stop_hint", lang, name), "gm stop"),
                new Mc.DialogButton(t("almighty.gm.menu.undo", lang), t("almighty.gm.menu.undo_hint", lang), "gm undo"),
                new Mc.DialogButton(t("almighty.gm.menu.done_to_me", lang), t("almighty.gm.menu.done_to_me_hint", lang), "gm restore"),
                muted ? new Mc.DialogButton(t("almighty.gm.menu.unmute", lang), t("almighty.gm.menu.unmute_hint", lang, name), "gm unmute")
                        : new Mc.DialogButton(t("almighty.gm.menu.mute", lang), t("almighty.gm.menu.mute_hint", lang, name), "gm mute"));
        if (Mc.textDialog(player, Component.literal(name), t("almighty.gm.box.label", lang, name), UiProtocol.MAX_ASK,
                t("almighty.gm.box.send", lang), action(), KEY, buttons, t("almighty.gm.box.close", lang))) return true;
        return UiChannel.compose(player, UiProtocol.MAX_ASK);
    }

    /**
     * A custom click from a player: true when it is the box's submit (handled here, vanilla's handling skipped), false
     * for anyone else's action. A text too long or empty is told in chat; the {@code /gm} path tells its own refusals.
     */
    public static boolean click(ServerPlayer player, ResourceLocation id, Tag payload) {
        if (!action().equals(id)) return false;
        String why = submit(player, Mc.stringField(payload, KEY));
        if ("too_long".equals(why) || "empty".equals(why)) {
            player.sendSystemMessage(t("almighty.gm.box." + why, GmMessages.language(player), UiProtocol.MAX_ASK)
                    .copy().withStyle(ChatFormatting.GRAY));
        }
        return true;
    }

    /**
     * The box's text as the player's own message to the game master: null when taken, else why not ({@code empty},
     * {@code too_long} past {@link UiProtocol#MAX_ASK}: refused whole, never cut; or the {@code /gm} path's reason).
     */
    public static String submit(ServerPlayer player, String raw) {
        String why = UiProtocol.longTextRefusal(raw);
        if (why != null) return why;
        return GmCommand.refusal(player, UiProtocol.longText(raw), INPUT);
    }

    private static Component t(String key, String lang, Object... args) {
        return GmMessages.get(key, lang, args);
    }
}
