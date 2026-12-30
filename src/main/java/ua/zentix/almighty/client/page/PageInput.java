package ua.zentix.almighty.client.page;

import net.minecraft.client.Minecraft;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.web.event.KeyEvent;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.world.WorldWindow;

import java.util.List;

/** The player's hand on pages: a window's through its screen, a page in the world through the crosshair. */
public final class PageInput {
    private PageInput() {}

    static void button(int button, boolean down) {
        if (down) Operation.onMouseDown(plain(button));
        else Operation.onMouseUp(plain(button));
    }

    static void scroll(double by) {
        Operation.scroll(by);
    }

    static boolean key(int key, int code, boolean down, int modifiers) {
        return Operation.handleKeyInput(key, code, down ? 1 : 0, modifiers, false, KeyEvent.Source.SCREEN_EVENT);
    }

    static boolean typed(int letter) {
        return letter >= ' ' && letter != 0x7f && letter != 0xa7 && Operation.onCharTyped(letter);
    }

    /** The button as a page counts it: 0 left, 1 right, 2 middle. */
    private static int plain(int button) {
        //? if >=26.3 {
        /*// SDL's: 1 left, 2 middle, 3 right, then the rest.
        return button == 1 ? 0 : button == 3 ? 1 : button == 2 ? 2 : Math.max(0, button - 1);
        *///?} else
        return button;
    }

    /** A click with the crosshair on a page in the world is the page's: true keeps it from the game. */
    public static boolean worldButton(int button, boolean down) {
        return world(at -> new MouseEvent(down ? "mousedown" : "mouseup", at, plain(button)));
    }

    public static boolean worldScroll(double by) {
        return world(at -> {
            MouseEvent e = new MouseEvent("wheel", at);
            e.deltaY = e.scrollDelta = -by * 50;
            e.cancelable = true;
            return e;
        });
    }

    private static boolean world(java.util.function.Function<Position, MouseEvent> event) {
        if (WorldWindow.windows.isEmpty() || ClientMc.screen(Minecraft.getInstance()) != null) return false;
        for (WorldWindow w : List.copyOf(WorldWindow.windows)) {
            Position at = w.getRealPos();
            // Only what the page itself takes: a click beside its elements, or on a page that hears none, stays the game's.
            if (at == null || w.document.hitTest(w.document.screenToDocumentPosition(at)) == null) continue;
            MouseEvent e = event.apply(at);
            MouseEvent.tiggerEvent(e, w.document);
            if (Pages.hearsPointer(w)) return true;
        }
        return false;
    }
}
