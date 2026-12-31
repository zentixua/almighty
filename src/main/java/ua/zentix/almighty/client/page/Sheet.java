package ua.zentix.almighty.client.page;

import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.program.Box;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.Owner;
import ua.zentix.almighty.web.world.WorldWindow;

import java.util.Map;

/** One page of a program ({@link Page} has them all): the document the engine draws, where it is shown, and what the player has of it. Client thread. */
final class Sheet {
    enum Place { HIDDEN, WINDOW, HUD, WORLD }

    private final Page page;
    final Box box;
    /** 0: the one every program has; the others by the program's numbers. */
    final int number;
    Place place = Place.HIDDEN;
    @Nullable WorldWindow world;
    private @Nullable PageTree tree;
    private @Nullable Seen seen;
    /** Why the program must end, found where it cannot be ended at once: in the middle of its drawing. */
    private @Nullable String fault;

    Sheet(Page page, int number) {
        this.page = page;
        this.box = page.box;
        this.number = number;
    }

    PageTree tree() {
        if (tree == null) made(new PageTree(Pages.document(null), number, page.load, page::tell));
        return tree;
    }

    private void made(PageTree made) {
        tree = made;
        // What a page may cost is the program's, however many it has.
        Owner.join(made.document, page.first(made.document));
        seen = new Seen(this);
        Pages.live(this);
        page.heard.forEach(made::apply);
    }

    /** Its tree, if there is one yet. */
    @Nullable PageTree known() {
        return tree;
    }

    @Nullable Document document() {
        return tree == null ? null : tree.document;
    }

    void show(Place to, Map<?, ?> options) {
        if (to == Place.WORLD) {
            float width = number(options, "width", 320), height = number(options, "height", 200);
            if (!(options.get("at") instanceof java.util.List<?> at) || at.size() != 3) throw new IllegalArgumentException("page.world wants at: [x, y, z]");
            if (tree != null && world == null) throw new IllegalStateException("page.world comes before the page has anything in it: a page that was a window or in the HUD cannot move into the world; take page.create()");
            if (tree == null) {
                world = Pages.worldWindow(width, height);
                made(new PageTree(world.document, number, page.load, page::tell));
            }
            world.setPosition(new net.minecraft.world.phys.Vec3(Page.number(at.get(0)), Page.number(at.get(1)), Page.number(at.get(2))));
            // As the game turns a player: 0 looks south, 90 west. The engine counts from north.
            world.setRotation(number(options, "yaw", 0) + 180, number(options, "pitch", 0));
            world.setScale(number(options, "scale", 0.01f));
            world.setMaxDisplayDistance((int) Math.clamp(number(options, "distance", 48), 1, 128));
        } else if (world != null) {
            throw new IllegalStateException("a page in the world stays there: hide() takes it away, world(...) moves it");
        } else {
            tree();
        }
        if (to == Place.WINDOW && Programs.isShut(box)) return;
        Pages.show(this, to);
    }

    private static float number(Map<?, ?> options, String name, float otherwise) {
        return options.get(name) == null ? otherwise : (float) Page.number(options.get(name));
    }

    /** Its window showed nothing: the player has the game back. The program hears {@code close}. */
    void shut() {
        Programs.shut(box);
        hide();
    }

    void hide() {
        Pages.show(this, Place.HIDDEN);
    }

    void tell(Map<String, Object> event) {
        page.tell(event);
    }

    boolean hearsPointer() {
        return tree != null && tree.hearsPointer();
    }

    void fault(String why) {
        if (fault == null) fault = why;
    }

    /** Ends the program if its page did what it may not. Between frames. */
    void settle() {
        if (fault != null && box.ended() == null) box.stop(fault);
        if (box.ended() == null && seen != null) seen.tick(tree.document, box.waits());
    }

    /** It is on the player's screen, or in the world before them, in this frame. */
    void drawn() {
        if (seen != null) seen.drawn();
    }

    @Nullable Seen seen() {
        return seen;
    }

    void close() {
        hide();
        if (tree != null) {
            tree.gone();
            tree.document.remove();
            Pages.gone(this);
        }
        tree = null;
        seen = null;
        world = null;
    }
}
