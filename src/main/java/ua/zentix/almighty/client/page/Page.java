package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.client.program.Box;
import ua.zentix.almighty.client.program.BoxFunction;
import ua.zentix.almighty.client.program.BoxPart;
import ua.zentix.almighty.web.canvas.CanvasPixels;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.layout.Owner;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.resource.SystemFonts;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * The part {@code page}: a program writes HTML and CSS with Preact, and it is a window, lies over the game's picture or
 * stands in the world. Its DOM lives in the box ({@code web/js/page.js}); here is the document the engine draws
 * ({@code web/}, ApricityUI cut to a page) and the place it is shown in ({@link Sheet}, {@link Pages}).
 */
public final class Page implements BoxPart {
    /** How a program that has a page is told from one that has none, which then does not pay for the library. */
    private static final Pattern USED = Pattern.compile("\\b(page|html|render|document|Slot|useState|Image|OffscreenCanvas|createImageBitmap|Path2D|Blob|Audio|AudioContext)\\b"), CHART = Pattern.compile("\\bpage\\s*\\.\\s*chart\\b");
    public static final String LIBRARY = "/almighty/page/page.js", CHARTS = "/almighty/page/chart.js";

    final Box box;
    /** Pages of one program. One in which nothing moves takes 0.12 ms of each frame, so these take half of one at 60 a second. */
    static final int MAX_SHEETS = 64;
    private final List<Sheet> sheets = new ArrayList<>();
    /** The kinds of events the program listens to, for a page that comes later. */
    final List<JsonArray> heard = new ArrayList<>();
    final PageTree.Load load = new PageTree.Load();
    private @Nullable BoxFunction happened;
    private @Nullable PageTree ruler;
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
        if (!USED.matcher(code).find()) return List.of();
        SystemFonts.wake();
        return CHART.matcher(code).find() ? List.of(LIBRARY, CHARTS) : List.of(LIBRARY);
    }

    @Override
    public Object call(String op, List<Object> args) throws IOException {
        try {
            return called(op, args);
        } catch (OutOfMemoryError e) {
            // The game lives on: the page goes, with all it holds.
            for (Sheet x : sheets) if (x.document() != null) {
                LayoutClock.end(x.document());
                x.fault("error: no memory for the page");
            }
            throw new IllegalStateException("no memory for the page", e);
        }
    }

    private Object called(String op, List<Object> args) throws IOException {
        switch (op) {
            case "dom" -> apply((String) args.get(0), args.size() < 2 || Boolean.TRUE.equals(args.get(1)));
            case "show" -> {
                happened = (BoxFunction) args.get(2);
                sheet(args.get(3)).show(Sheet.Place.valueOf(((String) args.get(0)).toUpperCase(java.util.Locale.ROOT)), args.get(1) instanceof Map<?, ?> m ? m : Map.of());
            }
            case "hide" -> sheet(args.get(0)).hide();
            case "ask" -> {
                return of(args.get(0)).ask((String) args.get(0), (String) args.get(1), args.get(2) instanceof List<?> l ? List.copyOf(l) : List.of());
            }
            case "measure" -> {
                if (ruler == null) {
                    // Apart from the pages: to have been measured with would keep the first one out of the world.
                    ruler = new PageTree(Pages.document(null), MAX_SHEETS, load, e -> {});
                    Owner.join(ruler.document, first(ruler.document));
                }
                return ruler.measure((String) args.get(0), (String) args.get(1));
            }
            case "canvas" -> {
                return of(args.get(0)).askCanvas((String) args.get(0), (String) args.get(1), (String) args.get(2));
            }
            case "pixels" -> {
                return lend(of(args.get(0)).pixels((String) args.get(0), whole(args.get(1)), whole(args.get(2)), whole(args.get(3)), whole(args.get(4))));
            }
            // toDataURL is answered at once, toBlob beside the game.
            case "dataURL" -> {
                return of(args.get(0)).dataURL((String) args.get(0), "image/jpeg".equals(args.get(1)), quality(args.get(2)));
            }
            case "blob" -> {
                boolean jpeg = "image/jpeg".equals(args.get(1));
                double quality = quality(args.get(2));
                if (filing.get() >= MAX_FILING) throw new IllegalStateException("over " + MAX_FILING + " pictures are being made into files: await some first");
                BufferedImage picture = of(args.get(0)).picture((String) args.get(0), jpeg);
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
            case "given" -> {
                byte[] all = given();
                for (Sheet x : sheets) if (x.known() != null) x.known().given(all);
            }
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

    private Sheet sheet(Object number) {
        int n = whole(number);
        if (n < 0 || n >= MAX_SHEETS) throw new IllegalArgumentException("a program has at most " + MAX_SHEETS + " pages: hide() one you are done with and fill it anew");
        while (sheets.size() <= n) sheets.add(new Sheet(this, sheets.size()));
        return sheets.get(n);
    }

    /** The document whose account all pages of the program are on. */
    Document first(Document made) {
        for (Sheet x : sheets) if (x.document() != null && x.document() != made) return Owner.of(x.document());
        return ruler != null && ruler.document != made ? Owner.of(ruler.document) : made;
    }

    /** The page this element is in. */
    private PageTree of(Object id) {
        for (Sheet x : sheets) if (x.known() != null && x.known().has((String) id)) return x.known();
        // The root of a page nobody has asked for yet.
        for (int n = 0; n < MAX_SHEETS; n++) if (PageTree.root("body", n).equals(id) || PageTree.root("head", n).equals(id)) return sheet(n).tree();
        // It says that there is none.
        return sheet(0).tree();
    }

    private void apply(String records, boolean whole) {
        for (JsonElement e : JsonParser.parseString(records).getAsJsonArray()) {
            JsonArray r = e.getAsJsonArray();
            if (r.get(0).getAsInt() == PageTree.LISTEN) {
                if (heard.size() < 64) heard.add(r);
                for (Sheet x : sheets) if (x.known() != null) x.known().apply(r);
                continue;
            }
            of(r.get(1).getAsString()).apply(r);
        }
        if (whole) for (Sheet x : sheets) if (x.known() != null) x.known().settle();
    }

    static double number(Object v) {
        if (v instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw new IllegalArgumentException("not a number: " + v);
    }

    /** Something happened in the page: the program hears of it when it is next free. */
    void tell(Map<String, Object> event) {
        if (happened != null) happened.send(event);
    }

    @Override
    public boolean settled() {
        for (Sheet x : sheets) if (x.seen() != null && !x.seen().settled()) return false;
        return true;
    }

    @Override
    public @Nullable JsonObject news() {
        for (Sheet x : sheets) {
            if (x.seen() == null || !(x.seen().news() instanceof JsonObject n)) continue;
            if (x.number > 0) n.addProperty("page", x.number);
            return n;
        }
        return null;
    }

    @Override
    public void close() {
        sheets.forEach(Sheet::close);
        sheets.clear();
        if (ruler != null) {
            ruler.gone();
            ruler.document.remove();
            ruler = null;
        }
        if (sounds != null) sounds.close();
        sounds = null;
        urls.keySet().forEach(Loader::revoke);
        urls.clear();
    }
}
