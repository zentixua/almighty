package ua.zentix.almighty.client.page;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.program.Box;
import ua.zentix.almighty.client.program.BoxFunction;
import ua.zentix.almighty.client.program.BoxPart;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.world.WorldWindow;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The part {@code page}: a program writes HTML and CSS with Preact, and it is a window, lies over the game's picture or
 * stands in the world. Its DOM lives in the box ({@code web/js/page.js}); here is the document the engine draws
 * ({@code web/}, ApricityUI cut to a page) and the place it is shown in ({@link Pages}).
 */
public final class Page implements BoxPart {
    /** How a program that has a page is told from one that has none, which then does not pay for the library. */
    private static final Pattern USED = Pattern.compile("\\b(page|html|render|document|Slot|useState)\\b"), CHART = Pattern.compile("\\bpage\\s*\\.\\s*chart\\b");
    public static final String LIBRARY = "/almighty/page/page.js", CHARTS = "/almighty/page/chart.js";

    /** After its window was closed for showing nothing, how long it can open none: as after the player's Esc. */
    private static final long SHUT_NS = 2_000_000_000L;

    enum Place { HIDDEN, WINDOW, HUD, WORLD }

    final Box box;
    Place place = Place.HIDDEN;
    @Nullable WorldWindow world;
    private @Nullable PageTree tree;
    private @Nullable Seen seen;
    private long shut;
    private @Nullable BoxFunction happened;
    /** Why the page must end, found where the program cannot be ended at once: in the middle of its drawing. */
    private @Nullable String fault;

    public Page(Box box) {
        this.box = box;
    }

    @Override
    public String name() {
        return "page";
    }

    @Override
    public String js() {
        return "const begin = globalThis.almightyPage; delete globalThis.almightyPage; return begin?.(call);";
    }

    @Override
    public List<String> scripts(String code) {
        return !USED.matcher(code).find() ? List.of() : CHART.matcher(code).find() ? List.of(LIBRARY, CHARTS) : List.of(LIBRARY);
    }

    @Override
    public Object call(String op, List<Object> args) throws IOException {
        try {
            return called(op, args);
        } catch (OutOfMemoryError e) {
            // The game lives on: the page goes, with all it holds.
            if (tree != null) LayoutClock.end(tree.document);
            fault("error: no memory for the page");
            throw new IllegalStateException("no memory for the page", e);
        }
    }

    private Object called(String op, List<Object> args) throws IOException {
        switch (op) {
            case "dom" -> tree().apply((String) args.get(0), args.size() < 2 || Boolean.TRUE.equals(args.get(1)));
            case "show" -> show((String) args.get(0), args.get(1) instanceof Map<?, ?> m ? m : Map.of(), (BoxFunction) args.get(2));
            case "hide" -> hide();
            case "ask" -> {
                return tree().ask((String) args.get(0), (String) args.get(1), args.get(2) instanceof List<?> l ? List.copyOf(l) : List.of());
            }
            case "measure" -> {
                return tree().measure((String) args.get(0), (String) args.get(1));
            }
            // A program that comes to Chart.js by a way its text does not show: compiled there and then.
            case "library" -> {
                try (InputStream in = Page.class.getResourceAsStream(CHARTS)) {
                    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            default -> throw new IllegalArgumentException("page has no " + op);
        }
        return null;
    }

    private PageTree tree() {
        if (tree == null) {
            made(new PageTree(Pages.document(null), this::tell));
        }
        return tree;
    }

    private void made(PageTree made) {
        tree = made;
        seen = new Seen(this);
        Pages.live(this);
    }

    @Nullable Document document() {
        return tree == null ? null : tree.document;
    }

    private void show(String where, Map<?, ?> options, BoxFunction happened) {
        this.happened = happened;
        Place to = Place.valueOf(where.toUpperCase(java.util.Locale.ROOT));
        if (to == Place.WORLD) {
            float width = number(options, "width", 320), height = number(options, "height", 200);
            if (!(options.get("at") instanceof List<?> at) || at.size() != 3) throw new IllegalArgumentException("page.world wants at: [x, y, z]");
            if (tree != null && world == null) throw new IllegalStateException("page.world comes before the page has anything in it: a page that was a window or in the HUD cannot move into the world");
            if (tree == null) {
                world = Pages.worldWindow(width, height);
                made(new PageTree(world.document, this::tell));
            }
            world.setPosition(new net.minecraft.world.phys.Vec3(number(at.get(0)), number(at.get(1)), number(at.get(2))));
            // As the game turns a player: 0 looks south, 90 west. The engine counts from north.
            world.setRotation(number(options, "yaw", 0) + 180, number(options, "pitch", 0));
            world.setScale(number(options, "scale", 0.01f));
            world.setMaxDisplayDistance((int) Math.clamp(number(options, "distance", 48), 1, 128));
        } else if (world != null) {
            throw new IllegalStateException("a page in the world stays there: hide() takes it away, world(...) moves it");
        } else {
            tree();
        }
        if (to == Place.WINDOW && shut != 0 && System.nanoTime() - shut < SHUT_NS) return;
        Pages.show(this, to);
    }

    /** Its window showed nothing: the player has the game back. The program hears {@code close}. */
    void shut() {
        shut = System.nanoTime();
        hide();
    }

    private static float number(Map<?, ?> options, String name, float otherwise) {
        return options.get(name) == null ? otherwise : (float) number(options.get(name));
    }

    private static double number(Object v) {
        if (v instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw new IllegalArgumentException("not a number: " + v);
    }

    private void hide() {
        Pages.show(this, Place.HIDDEN);
    }

    /** Something happened in the page: the program hears of it when it is next free. */
    void tell(Map<String, Object> event) {
        if (happened != null) happened.send(event);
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
        if (box.ended() == null && seen != null) seen.tick(tree.document);
    }

    /** It is on the player's screen, or in the world before them, in this frame. */
    void drawn() {
        if (seen != null) seen.drawn();
    }

    @Override
    public boolean settled() {
        return seen == null || seen.settled();
    }

    @Override
    public @Nullable JsonObject news() {
        return seen == null ? null : seen.news();
    }

    @Override
    public void close() {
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
