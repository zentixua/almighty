package ua.zentix.almighty.platform;

import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** Vanilla's dialogs, which the game has from 26.x on (1.21.6); before that every method says false and the chat stands alone. */
public final class Dialogs {
    private Dialogs() {}

    /**
     * A confirmation dialog (26.x, vanilla dialogs since 1.21.6): the question with Allow and Deny buttons that run
     * their commands as the player. False where the game has no dialogs (1.21.1): the chat line stands alone.
     */
    public static boolean confirm(ServerPlayer player, Component title, Component body,
                                  String allow, String deny, Component allowLabel, Component denyLabel, Component laterLabel) {
        //? if >=26.1 {
        /*var common = new net.minecraft.server.dialog.CommonDialogData(title, java.util.Optional.empty(), true, false,
                net.minecraft.server.dialog.DialogAction.CLOSE,
                List.of(new net.minecraft.server.dialog.body.PlainMessage(body, 300)), List.of());
        var yes = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                allowLabel.copy().withStyle(net.minecraft.ChatFormatting.GREEN), 150),
                java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand(allow))));
        var no = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                denyLabel.copy().withStyle(net.minecraft.ChatFormatting.RED), 150),
                java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand(deny))));
        // Allow, Deny and Later: closing (Escape, Later) leaves the request waiting; it is answered from chat or the
        // typed command until it expires. A confirmation dialog would turn Escape into Deny.
        var later = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                laterLabel, 100), java.util.Optional.empty());
        player.openDialog(net.minecraft.core.Holder.direct(new net.minecraft.server.dialog.MultiActionDialog(common,
                List.of(yes, no), java.util.Optional.of(later), 2)));
        return true;
        *///?} else {
        return false;
        //?}
    }

    /** Whether the game has vanilla dialogs (26.x). */
    public static boolean present() {
        //? if >=26.1 {
        /*return true;
        *///?} else {
        return false;
        //?}
    }

    /** A dialog button that runs {@code command} (without the slash) as the player who clicks it. */
    public record Button(Component label, Component hint, String command) {}

    /**
     * A dialog with one multiline text input (26.x, vanilla dialogs since 1.21.6): {@code send} submits the input as a
     * custom click action ({@code dynamic/custom}: {@code action} with the payload {@code {<key>: text}}), never as a
     * command (a command string may not hold a line break); {@code buttons} run their commands; {@code close} closes.
     * False where the game has no dialogs (1.21.1).
     */
    public static boolean text(ServerPlayer player, Component title, Component label, int maxLength,
                               Component send, ResourceLocation action, String key,
                               List<Button> buttons, Component close) {
        //? if >=26.1 {
        /*var input = new net.minecraft.server.dialog.Input(key, new net.minecraft.server.dialog.input.TextInput(300, label, true, "",
                maxLength, java.util.Optional.of(new net.minecraft.server.dialog.input.TextInput.MultilineOptions(
                        java.util.Optional.empty(), java.util.Optional.of(120)))));
        var common = new net.minecraft.server.dialog.CommonDialogData(title, java.util.Optional.empty(), true, false,
                net.minecraft.server.dialog.DialogAction.CLOSE, List.of(), List.of(input));
        List<net.minecraft.server.dialog.ActionButton> actions = new java.util.ArrayList<>();
        actions.add(new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                send.copy().withStyle(net.minecraft.ChatFormatting.GREEN), 300),
                java.util.Optional.of(new net.minecraft.server.dialog.action.CustomAll(action, java.util.Optional.empty()))));
        for (Button b : buttons) {
            actions.add(new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(
                    b.label(), java.util.Optional.of(b.hint()), 148),
                    java.util.Optional.of(new net.minecraft.server.dialog.action.StaticAction(new ClickEvent.RunCommand("/" + b.command())))));
        }
        var exit = new net.minecraft.server.dialog.ActionButton(new net.minecraft.server.dialog.CommonButtonData(close, 148), java.util.Optional.empty());
        player.openDialog(net.minecraft.core.Holder.direct(new net.minecraft.server.dialog.MultiActionDialog(common, actions,
                java.util.Optional.of(exit), 2)));
        return true;
        *///?} else {
        return false;
        //?}
    }
}
