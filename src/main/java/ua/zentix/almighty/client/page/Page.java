package ua.zentix.almighty.client.page;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.program.Box;
import ua.zentix.almighty.client.program.BoxFunction;
import ua.zentix.almighty.client.program.BoxPart;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.web.canvas.CanvasPixels;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.world.WorldWindow;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The part {@code page}: a program writes HTML and CSS with Preact, and it is a window, lies over the game's picture or
 * stands in the world. Its DOM lives in the box ({@code web/js/page.js}); here is the document the engine draws
 * ({@code web/}, ApricityUI cut to a page) and the place it is shown in ({@link Pages}).
 */
public final class Page implements BoxPart {
    /** How a program that has a page is told from one that has none, which then does not pay for the library. */
    private static final Pattern USED = Pattern.compile("\\b(page|html|render|document|Slot|useState|Image|OffscreenCanvas|createImageBitmap|Path2D|Blob|Audio|AudioContext)\\b"), CHART = Pattern.compile("\\bpage\\s*\\.\\s*chart\\b");
    public static final String LIBRARY = "/almighty/page/page.js", CHARTS = "/almighty/page/chart.js";

    enum Place { HIDDEN, WINDOW, HUD, WORLD }

    final Box box;
    Place place = Place.HIDDEN;
    @Nullable WorldWindow world;
    private @Nullable PageTree tree;
    private @Nullable Seen seen;
    private @Nullable BoxFunction happened;
    /** Why the page must end, found where the program cannot be ended at once: in the middle of its drawing. */
    private @Nullable String fault;
    /** Bytes the program hands over at once, or keeps behind {@code blob:} addresses: as much as its whole memory. */
    private static final int MAX_GIVEN = 16 << 20;
    private static final int MAX_FILING = 4;
    private ByteArrayOutputStream given = new ByteArrayOutputStream();
    private final AtomicInteger filing = new AtomicInteger();
    private final Map<String, Integer> urls = new HashMap<>();
    private @Nullable Sounds sounds;

    /** Bytes on their way into the box, piece by piece, as letters 0 to 255; nothing once the last is there. */
    static final class Bytes {
        private static final int PIECE = 1 << 18;
        private byte[] all;
        private int at;

        synchronized boolean taken() {
            return all == null;
        }

        synchronized String take() {
            if (all == null) throw new IllegalStateException("over " + MAX_LENT + " others were asked for before these bytes were taken");
            String piece = new String(all, at, Math.min(PIECE, all.length - at), StandardCharsets.ISO_8859_1);
            if ((at += piece.length()) == all.length) all = null;
            return piece;
        }

        synchronized void drop() {
            all = null;
        }
    }

    /** Those a program asked for and has not taken: it could ask without end. */
    private static final int MAX_LENT = 8;
    private final ArrayDeque<Bytes> lent = new ArrayDeque<>();

    /** Any thread. */
    Map<String, Object> lend(byte[] all) {
        Bytes b = new Bytes();
        b.all = all;
        synchronized (lent) {
            lent.removeIf(Bytes::taken);
            lent.add(b);
            if (lent.size() > MAX_LENT) lent.poll().drop();
        }
        return Map.of("lent", b, "size", all.length);
    }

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
            case "canvas" -> {
                return tree().askCanvas((String) args.get(0), (String) args.get(1), (String) args.get(2));
            }
            case "pixels" -> {
                return lend(tree().pixels((String) args.get(0), whole(args.get(1)), whole(args.get(2)), whole(args.get(3)), whole(args.get(4))));
            }
            // toDataURL is answered at once, toBlob beside the game.
            case "dataURL" -> {
                return tree().dataURL((String) args.get(0), "image/jpeg".equals(args.get(1)), quality(args.get(2)));
            }
            case "blob" -> {
                boolean jpeg = "image/jpeg".equals(args.get(1));
                double quality = quality(args.get(2));
                if (filing.get() >= MAX_FILING) throw new IllegalStateException("over " + MAX_FILING + " pictures are being made into files: await some first");
                BufferedImage picture = tree().picture((String) args.get(0), jpeg);
                filing.incrementAndGet();
                return CompletableFuture.supplyAsync(() -> {
                    try {
                        return lend(CanvasPixels.file(picture, jpeg, quality));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    } finally {
                        filing.decrementAndGet();
                    }
                });
            }
            case "take" -> {
                return ((Bytes) args.get(0)).take();
            }
            case "give" -> {
                if (Boolean.TRUE.equals(args.get(1))) given.reset();
                given.writeBytes(((String) args.get(0)).getBytes(StandardCharsets.ISO_8859_1));
                if (given.size() > MAX_GIVEN) throw new IllegalArgumentException("over " + MAX_GIVEN + " bytes at once");
            }
            case "given" -> tree().given(given());
            case "url" -> {
                byte[] file = args.isEmpty() ? given() : ((String) args.get(0)).getBytes(StandardCharsets.ISO_8859_1);
                if (urls.values().stream().mapToLong(Integer::longValue).sum() + file.length > MAX_GIVEN || urls.size() >= 1000) {
                    throw new IllegalStateException("the files behind URL.createObjectURL hold at most " + MAX_GIVEN + " bytes together: URL.revokeObjectURL lets one go");
                }
                String url = Loader.blob(file);
                urls.put(url, file.length);
                return url;
            }
            case "revoke" -> {
                if (args.get(0) instanceof String url && urls.remove(url) != null) Loader.revoke(url);
            }
            case "sound" -> {
                if (sounds == null) sounds = new Sounds(this);
                return sounds.call((String) args.get(0), args.subList(1, args.size()), "samples".equals(args.get(0)) || "decode".equals(args.get(0)) ? given() : null);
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

    /** What was handed over, once. */
    private byte[] given() {
        byte[] all = given.toByteArray();
        given = new ByteArrayOutputStream();
        return all;
    }

    private static int whole(Object v) {
        return (int) number(v);
    }

    private static double quality(Object v) {
        return v instanceof Double d ? d : -1;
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
        if (to == Place.WINDOW && Programs.isShut(box)) return;
        Pages.show(this, to);
    }

    /** Its window showed nothing: the player has the game back. The program hears {@code close}. */
    void shut() {
        Programs.shut(box);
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
        if (box.ended() == null && seen != null) seen.tick(tree.document, box.waits());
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
        if (sounds != null) sounds.close();
        sounds = null;
        urls.keySet().forEach(Loader::revoke);
        urls.clear();
        tree = null;
        seen = null;
        world = null;
    }
}
