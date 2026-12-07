package ua.zentix.almighty.client;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * The long-text box of the client part (06.12 P3, 1.21.1: the game has no dialogs there): {@code /gm} alone opens it
 * when the server says {@code compose}; a message of up to {@code max} characters, line breaks kept (the chat box cuts
 * a typed line at 256), goes as {@code ask {via: "box"}} and is the player's own {@code /gm} message on the server.
 * Vanilla widgets only. A refused message's text is kept and comes back the next time the box opens. Not covered by
 * GameTest (no client there): the server's side of {@code ask {via: "box"}} is.
 */
final class ComposeScreen extends Screen {
    /** The status line source of the box's results. */
    private static final String NOTICE = "compose";
    /** What was last sent and not yet taken (null: nothing to restore). */
    private static String draft;
    private final int max;
    private MultiLineEditBox box;

    private ComposeScreen(int max) {
        super(Component.translatable("almighty.compose.title"));
        this.max = max;
    }

    /** The server's {@code compose}: open the box (client thread). */
    static void open(int max) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        ClientMc.setScreen(mc, new ComposeScreen(max));
    }

    /** Leaving a server forgets the draft: it was written for that server. */
    static void forget() {
        draft = null;
    }

    /** The server's answer to the box's {@code ask}: said on the status line; a refused text stays as the draft. */
    static void result(UiProtocol.Message m) {
        boolean ok = m.body().has("ok") && m.body().get("ok").getAsBoolean();
        if (ok) {
            draft = null;
            StatusLine.show(NOTICE, Component.translatable("almighty.compose.sent").withStyle(ChatFormatting.GREEN), 10, 3000);
            return;
        }
        String why = m.string("refusal");
        String key = why != null && java.util.Set.of("too_long", "empty", "not_heard", "limit", "unavailable").contains(why) ? why : "refused";
        StatusLine.show(NOTICE, Component.translatable("almighty.compose.refused." + key).withStyle(ChatFormatting.RED), 10, 5000);
    }

    @Override
    protected void init() {
        int w = Math.min(360, width - 40), x = (width - w) / 2, h = Math.min(160, height - 100), y = Math.max(30, (height - h) / 2 - 10);
        addRenderableWidget(new StringWidget(x, y - 16, w, 12, getTitle(), font));
        box = ClientMc.multiLineBox(font, x, y, w, h, Component.translatable("almighty.compose.placeholder"), getTitle());
        box.setCharacterLimit(max);
        if (draft != null) box.setValue(draft.length() > max ? draft.substring(0, max) : draft);
        addRenderableWidget(box);
        int bw = (w - 8) / 2;
        addRenderableWidget(Button.builder(Component.translatable("almighty.compose.send"), b -> send()).bounds(x, y + h + 8, bw, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("almighty.compose.cancel"), b -> onClose()).bounds(x + bw + 8, y + h + 8, bw, 20).build());
        setInitialFocus(box);
    }

    private void send() {
        String text = UiProtocol.longText(box.getValue());
        if (text == null) return;
        draft = box.getValue();
        if (AlmightyClient.ask(text)) onClose();
    }
}
