package ua.zentix.almighty.client.page;

import net.minecraft.client.Minecraft;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.web.event.KeyEvent;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.render.PageGuard;
import ua.zentix.almighty.web.world.WorldWindow;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** The player's hand on pages: a window's through its screen, a page in the world through the crosshair. */
public final class PageInput {
    /** Who got a button's press: it gets the release, wherever the crosshair is by then. */
    private record Press(WorldWindow window, boolean taken) {}

    private static final Map<Integer, Press> PRESSED = new HashMap<>();

    private PageInput() {}

    /** What the engine throws under the player's hand is the open page's fault. */
    private static boolean guarded(BooleanSupplier hand) {
        boolean[] taken = {false};
        PageGuard.run(ClientMc.screen(Minecraft.getInstance()) instanceof PageScreen s ? s.page.document() : null, () -> taken[0] = hand.getAsBoolean());
        return taken[0];
    }

    static void button(int button, boolean down) {
        guarded(() -> down ? Operation.onMouseDown(plain(button)) : Operation.onMouseUp(plain(button)));
    }

    static void scroll(double by) {
        guarded(() -> Operation.scroll(by));
    }

    static boolean key(int key, int code, boolean down, int modifiers) {
        return guarded(() -> Operation.handleKeyInput(key, code, down ? 1 : 0, modifiers, false, KeyEvent.Source.SCREEN_EVENT));
    }

    static boolean typed(int letter) {
        return letter >= ' ' && letter != 0x7f && letter != 0xa7 && guarded(() -> Operation.onCharTyped(letter));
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
        if (down) return world(button, at -> new MouseEvent("mousedown", at, plain(button)));
        Press press = PRESSED.remove(button);
        if (press == null) return false;
        PageGuard.run(press.window.document, () -> {
            Position at = press.window.getRealPos();
            // Let go beside the page: it hears so far from everything on it, and that is no click.
            MouseEvent.tiggerEvent(new MouseEvent("mouseup", at == null ? new Position(-1e6, -1e6) : at, plain(button)), press.window.document);
        });
        // The game saw the press only if the page did not take it, and must see the release then.
        return press.taken;
    }

    public static boolean worldScroll(double by) {
        return world(-1, at -> {
            MouseEvent e = new MouseEvent("wheel", at);
            e.deltaY = e.scrollDelta = -by * 50;
            e.cancelable = true;
            return e;
        });
    }

    private static boolean world(int button, Function<Position, MouseEvent> event) {
        if (WorldWindow.windows.isEmpty() || ClientMc.screen(Minecraft.getInstance()) != null) return false;
        for (WorldWindow w : List.copyOf(WorldWindow.windows)) {
            boolean[] taken = {false};
            PageGuard.run(w.document, () -> {
                Position at = w.getRealPos();
                // Only what the page itself takes: a click beside its elements, or on a page that hears none, stays the game's.
                if (at == null || w.document.hitTest(w.document.screenToDocumentPosition(at)) == null) return;
                MouseEvent.tiggerEvent(event.apply(at), w.document);
                taken[0] = Pages.hearsPointer(w);
                if (button >= 0) PRESSED.put(button, new Press(w, taken[0]));
            });
            if (taken[0]) return true;
        }
        return false;
    }
}
