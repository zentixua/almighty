package ua.zentix.almighty.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineTextWidget;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.Docs;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * Shown to the owner of a world or server whose game master is not installed: what is missing and where its command is. The
 * server tells how it stands ({@code mind/HostStatus}), and an open window follows that up to "connected". Its button opens
 * this jar's own page, never an address the server named.
 */
public final class HostScreen extends Screen {
    /** What the server said last; null: nothing to show. */
    private static String state;
    private static String detail = "";
    /** The window is owed: it opens once no other is in the way. */
    private static boolean owed;

    private HostScreen() {
        super(Component.translatable("almighty.host.title"));
    }

    /** The server's word (client thread). */
    static void receive(UiProtocol.Message m) {
        state = m.string("state");
        detail = java.util.Objects.requireNonNullElse(m.string("detail"), "");
        owed = UiProtocol.HOST_MISSING.equals(state) && ClientConfig.HOST_WINDOW.get();
        if (ClientMc.screen(Minecraft.getInstance()) instanceof HostScreen open) {
            owed = false;
            open.rebuildWidgets();
        }
    }

    static void openOwed() {
        Minecraft mc = Minecraft.getInstance();
        if (!owed || mc.player == null || ClientMc.screen(mc) != null) return;
        owed = false;
        ClientMc.setScreen(mc, new HostScreen());
    }

    static void left() {
        owed = false;
        state = null;
    }

    @Override
    protected void init() {
        int w = Math.min(340, width - 20), x = (width - w) / 2;
        boolean missing = UiProtocol.HOST_MISSING.equals(state), connected = UiProtocol.HOST_CONNECTED.equals(state);
        Component text = missing ? Component.translatable("almighty.host.missing", Component.translatable(
                minecraft.hasSingleplayerServer() ? "almighty.host.here" : "almighty.host.server"))
                : Component.translatable(connected ? "almighty.host.connected" : UiProtocol.HOST_ENDED.equals(state) ? "almighty.host.ended" : "almighty.host.starting", detail);
        MultiLineTextWidget body = new MultiLineTextWidget(x, 0, text, font).setMaxWidth(w);
        int y = Math.max(24, (height - body.getHeight() - 12) / 2 - 12);
        body.setY(y);
        addRenderableWidget(new StringWidget(0, y - 18, width, 12, getTitle(), font));
        addRenderableWidget(body);
        int below = y + body.getHeight() + 12, half = (w - 8) / 2;
        if (!missing) {
            addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose()).bounds(x + w / 4, below, w / 2, 20).build());
            return;
        }
        addRenderableWidget(Button.builder(Component.translatable("almighty.host.open"),
                b -> ClientMc.browse(Docs.url(Docs.INSTALL, minecraft.options.languageCode))).bounds(x, below, half, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("almighty.host.never"), b -> {
            ClientConfig.HOST_WINDOW.set(false);
            ClientConfig.save.run();
            onClose();
        }).bounds(x + half + 8, below, half, 20).build());
    }
}
