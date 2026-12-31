package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.jetbrains.annotations.Nullable;
import ua.zentix.almighty.web.canvas.CanvasPath2D;
import ua.zentix.almighty.web.canvas.CanvasPattern;
import ua.zentix.almighty.web.canvas.CanvasPixels;
import ua.zentix.almighty.web.canvas.CanvasRenderingContext2D;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.element.Img;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.resource.Pictures;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A program's document as the engine holds it: the box's records applied to it ({@code web/js/page.js} lists them), and what
 * happens in it told back. Client thread.
 */
final class PageTree {
    /** Elements and texts of one page: a page of any use has hundreds, each costs the game kilobytes, and one more costs by how many there are. */
    static final int MAX_NODES = 5_000;
    /**
     * Elements one inside another: the engine's layout goes some 17 calls deeper by each, on the game's own stack of 1 MB, which
     * 190 of them overflowed on 26.4.1. Half of that is far more than a page of any use has.
     */
    static final int MAX_DEEP = 100;
    /** Lines of one path of a canvas, a curve as {@value #CURVE}. */
    static final int MAX_PATH = 20_000;
    private static final int CURVE = 2;
    /** Those lines times the canvas's height, twice with a shadow: what one fill or stroke, which cannot be cut short, may cost. */
    static final int MAX_STROKE = 3_000_000;
    /** Pixels a filter goes over in one step, once more for each of its functions: one of a canvas of 1920 x 1080 takes up to 0.3 s. */
    static final int MAX_FILTERED = 1 << 22;
    /** Pixels read at once: more than the program's memory has room for beside itself. */
    static final int MAX_READ = 3 << 20;
    /** Lines of all the clips in force: each is cut out of the one before, line by line. */
    static final int MAX_CLIP = 256;
    /** Letters of one property of a canvas (a font, a colour), and dashes of its lines. */
    static final int MAX_PROPERTY = 1_000;
    /** Letters a canvas writes or measures at once. */
    static final int MAX_WRITTEN = 200;
    /** Letters of all attributes and texts of a page: the box holds a word once, the page as often as it is used. */
    static final int MAX_CHARS = 8 << 20;
    /** What a program may do with an element beside its attributes: one method of the engine's element each, set or asked. */
    private static final Set<String> DO = Set.of("=value", "=checked", "=selected", "=scrollTop", "=scrollLeft", "focus", "blur", "scrollTo", "scrollBy"),
            ASK = Set.of("value", "scrollTop", "scrollLeft", "clientWidth", "clientHeight", "offsetWidth", "offsetHeight", "scrollWidth", "scrollHeight", "getBoundingClientRect",
                    "naturalWidth", "naturalHeight", "complete"),
            // Of the canvas's context: what hands out whole pictures or objects goes by ways of its own (pixels, picture, canvas).
            NOT_DRAWN = Set.of("createImageData", "getImageData", "toBlob", "createPath2D", "getCanvas"),
            CANVAS_ASK = Set.of("isPointInPath", "isPointInStroke", "getTransform"),
            PAINTS = Set.of("fill", "stroke", "fillRect", "strokeRect", "fillText", "strokeText", "drawImage"),
            WRITTEN = Set.of("fillText", "strokeText", "measureText"),
            PATH = Set.of("moveTo", "lineTo", "arc", "arcTo", "ellipse", "rect", "roundRect", "bezierCurveTo", "quadraticCurveTo", "closePath");
    /** Told to the element alone, so heard on the way down. */
    private static final Set<String> UNBUBBLED = Set.of("focus", "blur", "mouseenter", "mouseleave", "load", "error");

    final Document document;
    private final Consumer<Map<String, Object>> happened;
    private final Map<String, Node> nodes = new HashMap<>();
    private final Map<Node, String> ids = new IdentityHashMap<>();
    /** How long the path of each canvas is by now, and its clips, with those saved. */
    private static final class Pen {
        int path, clip;
        final ArrayDeque<Integer> saved = new ArrayDeque<>();
    }

    private final Map<Canvas, Pen> pens = new WeakHashMap<>();
    /** Letters of the values set by the program. */
    private final Map<Node, Integer> values = new WeakHashMap<>();
    /** Taken out of the page in this turn: moving is taking out and putting in. */
    private final Set<Node> out = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<String> heard = new HashSet<>();
    private Canvas ruler;
    /** The bytes the program handed over last, for the step that takes them. */
    private byte[] given = {};

    static final int LISTEN = 5;

    /** What all pages of a program hold together. */
    static final class Load {
        int nodes;
        long chars;
        /** All of them: what one draws may be in another. */
        final List<PageTree> trees = new ArrayList<>();
        /** Gradients and patterns, by the program's numbers. */
        final Map<Integer, Object> paints = new HashMap<>();
        /** The one drawn with last at the end. */
        private final LinkedHashSet<CanvasPattern> patterns = new LinkedHashSet<>();
        private long patterned;

        @Nullable Node node(String id) {
            for (PageTree t : trees) if (t.nodes.get(id) instanceof Node n) return n;
            return null;
        }
    }

    private final Load load;

    PageTree(Document document, Consumer<Map<String, Object>> happened) {
        this(document, 0, new Load(), happened);
    }

    PageTree(Document document, int number, Load load, Consumer<Map<String, Object>> happened) {
        this.document = document;
        this.load = load;
        this.happened = happened;
        load.trees.add(this);
        put(root("body", number), document.body);
        put(root("head", number), document.getHead());
    }

    /** The name of the body or head of this page of the program's. */
    static String root(String name, int number) {
        return number == 0 ? name : name + number;
    }

    boolean has(String id) {
        return nodes.containsKey(id);
    }

    /** One that was in another page of the program comes here as it is, a canvas with its drawing. */
    private @Nullable Node moved(String id) {
        for (PageTree t : load.trees) {
            if (t == this || !(t.nodes.get(id) instanceof Node n)) continue;
            if (n == t.document.body || n == t.document.getHead()) throw new IllegalArgumentException("the root of a page stays there");
            if (n.parentNode != null) n.parentNode.removeChild(n);
            take(n, t);
            return n;
        }
        return null;
    }

    private void take(Node n, PageTree from) {
        from.out.remove(n);
        if (from.ids.remove(n) instanceof String id) {
            from.nodes.remove(id);
            nodes.put(id, n);
            ids.put(n, id);
        }
        if (from.values.remove(n) instanceof Integer set) values.put(n, set);
        if (n instanceof Canvas c && from.pens.remove(c) instanceof Pen pen) pens.put(c, pen);
        for (Node c : n.getChildNodes()) take(c, from);
    }

    private void put(String id, Node n) {
        if (nodes.put(id, n) == null) load.nodes++;
        ids.put(n, id);
    }

    private Node node(String id) {
        Node n = nodes.get(id);
        if (n == null) throw new IllegalArgumentException("no such element in the page");
        return n;
    }

    /** Applies records of the box, in order. {@code whole}: they end a turn, and what is out of the page now stays out. */
    void apply(String records, boolean whole) {
        for (JsonElement e : JsonParser.parseString(records).getAsJsonArray()) apply(e.getAsJsonArray());
        if (whole) settle();
    }

    void apply(JsonArray record) {
        // The page's work on the game's thread is one account, its layout's: past it nothing more is done.
        if (!LayoutClock.enter(document)) return;
        try {
            change(record);
        } finally {
            LayoutClock.leave();
        }
    }

    /** A turn ends: what is out of the page now stays out. */
    void settle() {
        for (Node n : List.copyOf(out)) if (n.parentNode == null) forget(n);
        out.clear();
    }

    private void change(JsonArray r) {
        int op = r.get(0).getAsInt();
        String about = r.get(1).getAsString();
        switch (op) {
            case 0 -> {
                Node parent = node(about);
                List<Node> children = parent.getChildNodes();
                int at = r.get(3).getAsInt();
                parent.insertBefore(put(r.get(2).getAsJsonObject(), deep(parent) + 1), at >= 0 && at < children.size() ? children.get(at) : null);
            }
            case 1 -> {
                Node parent = node(about), gone = parent.getChildNodes().get(r.get(2).getAsInt());
                parent.removeChild(gone);
                out.add(gone);
            }
            case 2 -> {
                Node text = node(about);
                if (text instanceof Element) throw new IllegalArgumentException("an element is no text");
                text(text, r.get(2).getAsString());
            }
            case 3 -> attribute(element(about), r.get(2).getAsString(), r.size() > 3 ? r.get(3) : JsonNull.INSTANCE);
            case 4 -> {
                // Gone from the page meanwhile: as in a browser, nothing happens to it.
                if (!nodes.containsKey(about)) return;
                String name = r.get(2).getAsString();
                if (!DO.contains(name)) throw new IllegalArgumentException("a page has no " + name);
                Element e = element(about);
                JsonArray args = r.get(3).getAsJsonArray();
                if (name.equals("=value") && !args.isEmpty() && args.get(0) instanceof JsonPrimitive v) {
                    // Told again to one that came back: the player's place in it stays.
                    if (v.getAsString().equals(e.getValue())) return;
                    count(v.getAsString().length() - values.getOrDefault(e, 0));
                    values.put(e, v.getAsString().length());
                }
                call(e, name, args);
            }
            case 5 -> listen(about);
            case 6 -> {
                if (nodes.containsKey(about)) draw(element(about), r.get(2).getAsJsonArray());
            }
            default -> throw new IllegalArgumentException("not a record");
        }
    }

    private Element element(String id) {
        if (node(id) instanceof Element e) return e;
        throw new IllegalArgumentException("a text is no element");
    }

    private static int deep(Node n) {
        int deep = 0;
        for (Node up = n; up != null; up = up.parentNode) deep++;
        return deep;
    }

    /** The node of this record: the very one that was taken out in this turn, brought up to date, or a new one. */
    private Node put(JsonObject o, int deep) {
        Node n = nodes.get(o.get("id").getAsString());
        if (n == null) n = moved(o.get("id").getAsString());
        if (n == null) return build(o, deep);
        if (deep > MAX_DEEP) throw new IllegalStateException("elements nest at most " + MAX_DEEP + " deep");
        if (n.parentNode != null) n.parentNode.removeChild(n);
        refresh(n, o, deep);
        return n;
    }

    /** Brings a node up to what the box has of it. */
    private void refresh(Node n, JsonObject o, int deep) {
        if (n instanceof Element e) {
            JsonObject now = o.has("attributes") ? o.getAsJsonObject("attributes") : new JsonObject();
            for (var a : now.entrySet()) if (!a.getValue().getAsString().equals(e.getAttribute(a.getKey()))) attribute(e, a.getKey(), a.getValue());
            for (String name : List.copyOf(e.getAttributes().keySet())) if (!now.has(name)) attribute(e, name, JsonNull.INSTANCE);
            JsonArray children = o.has("children") ? o.getAsJsonArray("children") : new JsonArray();
            // Most often the same ones: they stay as they are.
            for (int i = 0; i < children.size(); i++) {
                JsonObject c = children.get(i).getAsJsonObject();
                List<Node> there = e.getChildNodes();
                Node old = i < there.size() ? there.get(i) : null;
                if (old != null && old == nodes.get(c.get("id").getAsString())) {
                    refresh(old, c, deep + 1);
                } else {
                    e.insertBefore(put(c, deep + 1), old);
                }
            }
            while (e.getChildNodes().size() > children.size()) {
                Node rest = e.getChildNodes().get(children.size());
                e.removeChild(rest);
                out.add(rest);
            }
        } else if (!o.get("data").getAsString().equals(n.getTextContent())) {
            text(n, o.get("data").getAsString());
        }
    }

    private void text(Node n, String now) {
        count(now.length() - length(n.getTextContent()));
        n.setTextContent(now);
    }

    private Node build(JsonObject o, int deep) {
        if (deep > MAX_DEEP) throw new IllegalStateException("elements nest at most " + MAX_DEEP + " deep");
        if (load.nodes >= MAX_NODES) throw new IllegalStateException("a program's pages hold at most " + MAX_NODES + " elements and texts");
        int type = o.get("type").getAsInt();
        Node n;
        if (type == 1) {
            Element e = document.createElement(o.get("element").getAsString());
            if (o.has("attributes")) for (var a : o.getAsJsonObject("attributes").entrySet()) attribute(e, a.getKey(), a.getValue());
            // Here a plain element becomes its own kind (an input, a canvas, an item), as the engine does with a page it reads.
            e = Element.init(e);
            if (o.has("children")) for (JsonElement c : o.getAsJsonArray("children")) e.appendChild(put(c.getAsJsonObject(), deep + 1));
            n = e;
        } else {
            String text = o.get("data").getAsString();
            count(text.length());
            n = type == 3 ? document.createTextNode(text) : document.createComment(text);
        }
        put(o.get("id").getAsString(), n);
        return n;
    }

    private void forget(Node n) {
        String id = ids.remove(n);
        if (id != null && nodes.remove(id) != null) load.nodes--;
        for (Node c : n.getChildNodes()) forget(c);
        if (n instanceof Element e) e.getAttributes().forEach((name, v) -> load.chars -= v == null || v.isEmpty() ? 0 : name.length() + v.length());
        else load.chars -= length(n.getTextContent());
        if (values.remove(n) instanceof Integer set) load.chars -= set;
        load.chars = Math.max(0, load.chars);
        if (n instanceof Canvas c) c.gone();
    }

    /** The page is closed. */
    void gone() {
        forget(document.body);
        forget(document.getHead());
        if (ruler != null) ruler.gone();
        load.trees.remove(this);
    }

    private static int length(String s) {
        return s == null ? 0 : s.length();
    }

    private void count(long more) {
        if (load.chars + more > MAX_CHARS) throw new IllegalStateException("the attributes and texts of a page hold at most " + MAX_CHARS + " letters together");
        load.chars += more;
    }

    private void attribute(Element e, String name, JsonElement v) {
        // Words in an attribute are never code here: a listener is a function of the program, told by a record.
        if (name.regionMatches(true, 0, "on", 0, 2)) return;
        String was = e.getAttribute(name);
        int before = was == null || was.isEmpty() ? 0 : name.length() + was.length();
        String now = v.isJsonNull() ? "" : v.getAsString();
        count((now.isEmpty() ? 0 : name.length() + now.length()) - before);
        // A canvas's size, set anew, wipes it: its path and clips as well.
        if (e instanceof Canvas c && (name.equals("width") || name.equals("height"))) {
            pens.remove(e);
            c.lost = false;
        }
        if (v.isJsonNull()) e.removeAttribute(name);
        else e.setAttribute(name, now);
    }

    /** Whether the program listens to the pointer: only then a click on a page in the world is the page's. */
    boolean hearsPointer() {
        return heard.contains("click") || heard.contains("mousedown") || heard.contains("mouseup") || heard.contains("input") || heard.contains("change");
    }

    // ---- events

    /** One listener a kind, at the root: the box's own DOM finds who listens. */
    private void listen(String type) {
        if (heard.size() >= 64 || !heard.add(type)) return;
        // The head keeps the pictures and canvases that are beside the page.
        for (Element root : List.of(document.body, document.getHead())) root.addEventListener(type, e -> {
            Node at = e.target instanceof Node n ? n : null;
            while (at != null && !ids.containsKey(at)) at = at.parentNode;
            if (at != null) happened.accept(event(type, e, at));
        }, UNBUBBLED.contains(type));
    }

    private Map<String, Object> event(String type, Event e, Node at) {
        Map<String, Object> o = new LinkedHashMap<>();
        for (Field f : e.getClass().getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) && field(e, f) instanceof Object v && (v instanceof Number || v instanceof Boolean || v instanceof String)) o.put(f.getName(), v);
        }
        if (o.remove("controlKey") instanceof Boolean ctrl) o.put("ctrlKey", ctrl);
        if (at instanceof Element x && Set.of("INPUT", "TEXTAREA", "SELECT").contains(x.tagName)) {
            o.put("value", x.getValue());
            o.put("checked", x.isChecked());
        }
        if (at instanceof Img i && type.equals("load")) {
            o.put("naturalWidth", i.getNaturalWidth());
            o.put("naturalHeight", i.getNaturalHeight());
        }
        o.put("type", type);
        LinkedList<String> path = new LinkedList<>();
        for (Node n = at; n != null; n = n.parentNode) if (ids.get(n) instanceof String id) path.addFirst(id);
        o.put("path", path);
        return o;
    }

    // ---- questions

    /** A question may lay the page out, so it is on the page's account. */
    private Object counted(Supplier<Object> question) {
        if (!LayoutClock.enter(document)) throw new IllegalStateException("the page held the game too long");
        try {
            return question.get();
        } finally {
            LayoutClock.leave();
        }
    }

    Object ask(String id, String name, List<Object> args) {
        return counted(() -> answer(id, name, args));
    }

    private Object answer(String id, String name, List<Object> args) {
        Element e = element(id);
        if (name.equals("computed")) {
            String property = camel((String) args.get(0));
            for (Field f : e.getComputedStyle().getClass().getFields()) if (f.getName().equals(property)) return String.valueOf(field(e.getComputedStyle(), f));
            return "";
        }
        if (!ASK.contains(name)) throw new IllegalArgumentException("a page has no " + name);
        // Fields in the engine, set by the layout that the question for the size brings about.
        if (name.equals("scrollHeight")) return Math.max(e.getClientHeight(), e.scrollHeight);
        if (name.equals("scrollWidth")) return Math.max(e.getClientWidth(), e.scrollWidth);
        return plain(call(e, name, new JsonArray()));
    }

    Object measure(String font, String text) {
        if (ruler == null) ruler = (Canvas) Element.init(document.createElement("canvas"));
        if (text.length() > MAX_WRITTEN) throw new IllegalArgumentException("a canvas measures at most " + MAX_WRITTEN + " letters at once");
        return counted(() -> {
            var g = ruler.getContext("2d");
            g.setFont(font);
            return plain(g.measureText(text));
        });
    }

    /** What goes to the box: a number, a word, a switch; of anything else its numbers. */
    private static Object plain(Object v) {
        if (v == null || v instanceof Number || v instanceof Boolean || v instanceof String) return v;
        Map<String, Object> o = new LinkedHashMap<>();
        for (Field f : v.getClass().getFields()) if (!Modifier.isStatic(f.getModifiers()) && field(v, f) instanceof Number n) o.put(f.getName(), n);
        if (v.getClass().isRecord()) {
            for (var c : v.getClass().getRecordComponents()) if (invoke(v, c.getAccessor()) instanceof Number n) o.put(c.getName(), n);
        }
        return o;
    }

    private static Object field(Object on, Field f) {
        try {
            return f.get(on);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String camel(String s) {
        StringBuilder b = new StringBuilder();
        for (String p : s.split("-")) b.append(b.isEmpty() || p.isEmpty() ? p : Character.toUpperCase(p.charAt(0)) + p.substring(1));
        return b.toString();
    }

    // ---- canvas, and calls by name on the engine's objects

    void given(byte[] bytes) {
        given = bytes;
    }

    /** Pictures of all patterns of the program together, pixels: past it the oldest are let go, whether the program still draws with them or not. */
    static final int MAX_PATTERNS = 1 << 22;
    private static final int PATTERNS = 1000;
    private void patterns(CanvasPattern p) {
        load.patterns.add(p);
        load.patterned += p.pixels();
        while (load.patterns.size() > 1 && (load.patterned > MAX_PATTERNS || load.patterns.size() > PATTERNS)) {
            CanvasPattern old = load.patterns.removeFirst();
            load.patterned -= old.pixels();
            old.gone();
        }
    }

    private Canvas canvas(String id) {
        if (!nodes.containsKey(id) || !(nodes.get(id) instanceof Canvas c)) throw new IllegalArgumentException("not a canvas of this page, or one that has left it");
        return used(c);
    }

    private static boolean beside(Node n) {
        for (Node up = n; up != null; up = up.parentNode) if (up == n.document.getHead()) return true;
        return false;
    }

    private Canvas used(Canvas c) {
        // Back in the page it begins anew, as any that comes back.
        if (c.lost && !beside(c)) c.lost = false;
        if (c.lost) throw new IllegalStateException("this canvas beside the page was let go: the canvases of a page hold at most " + Pictures.CANVASES + " pixels together. Its width set anew begins it again");
        c.used = System.nanoTime();
        return c;
    }

    /** {@code getImageData}, as bytes. */
    byte[] pixels(String id, int x, int y, int width, int height) {
        if (width < 1 || height < 1 || (long) width * height > MAX_READ) throw new IllegalArgumentException("a program reads 1 to " + MAX_READ + " pixels at once, four bytes each: its memory is 16 MiB");
        return (byte[]) counted(() -> CanvasPixels.read(canvas(id), x, y, width, height));
    }

    /** Its picture as it is now, to make a file of on any thread. */
    BufferedImage picture(String id, boolean opaque) {
        return (BufferedImage) counted(() -> CanvasPixels.picture(canvas(id), opaque));
    }

    /** {@code toDataURL}: the game waits for it. */
    String dataURL(String id, boolean jpeg, double quality) {
        return (String) counted(() -> {
            try {
                return "data:image/" + (jpeg ? "jpeg" : "png") + ";base64," + Base64.getEncoder().encodeToString(CanvasPixels.file(CanvasPixels.picture(canvas(id), jpeg), jpeg, quality));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
    }

    /** A question to its context. */
    Object askCanvas(String id, String name, String args) {
        if (!CANVAS_ASK.contains(name)) throw new IllegalArgumentException("a canvas answers no " + name);
        return counted(() -> {
            Canvas canvas = canvas(id);
            CanvasRenderingContext2D g = canvas.getContext("2d");
            JsonArray a = JsonParser.parseString(args).getAsJsonArray();
            weigh(canvas, g, name.equals("isPointInStroke") ? "stroke" : name, a);
            return plain(call(g, name, a));
        });
    }

    private void draw(Element on, JsonArray operations) {
        if (!(on instanceof Canvas canvas)) throw new IllegalArgumentException("not a canvas");
        used(canvas).begin(!beside(canvas));
        Object g = canvas.getContext("2d");
        for (JsonElement o : operations) {
            // One record may draw for as long as it likes: each step of it is reckoned.
            if (!LayoutClock.enter(document)) return;
            try {
                draw(canvas, g, o.getAsJsonArray());
            } finally {
                LayoutClock.leave();
            }
        }
    }

    private void draw(Canvas canvas, Object g, JsonArray a) {
        String name = a.remove(0).getAsString();
        if (name.equals("putImageData")) {
            int[] n = new int[a.size()];
            for (int i = 0; i < n.length; i++) n[i] = a.get(i).getAsInt();
            if (n.length != 8 || n[0] < 1 || n[1] < 1 || (long) n[0] * n[1] * 4 != given.length) throw new IllegalArgumentException("not the pixels of such a picture");
            CanvasPixels.write(canvas, given, n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7]);
            return;
        }
        if (name.equals("patternTransform")) {
            if (load.paints.get(a.remove(0).getAsJsonObject().get("$").getAsInt()) instanceof CanvasPattern p) call(p, "setTransform", a);
            return;
        }
        if (NOT_DRAWN.contains(name)) throw new IllegalArgumentException("a canvas here has no " + (name.startsWith("=") ? name.substring(1) : name));
        weigh(canvas, (CanvasRenderingContext2D) g, name, a);
        JsonElement last = a.isEmpty() ? null : a.get(a.size() - 1);
        if (last instanceof JsonObject x && x.has("$new")) {
            a.remove(a.size() - 1);
            if (load.paints.size() >= MAX_NODES) load.paints.clear();
            Object paint = call(g, name, a);
            load.paints.put(x.get("$new").getAsInt(), paint);
            if (paint instanceof CanvasPattern p) patterns(p);
        } else if (name.equals("addColorStop")) {
            Object paint = load.paints.get(a.remove(0).getAsJsonObject().get("$").getAsInt());
            if (paint != null) call(paint, name, a);
        } else {
            call(g, name, a);
        }
    }

    /** Whether this step is one the game can wait for: nothing cuts it short once it has begun. */
    private void weigh(Canvas canvas, CanvasRenderingContext2D g, String name, JsonArray a) {
        Pen pen = pens.computeIfAbsent(canvas, c -> new Pen());
        if (PATH.contains(name) && (pen.path += name.equals("moveTo") || name.equals("lineTo") || name.equals("rect") ? 1 : CURVE) > MAX_PATH) {
            throw new IllegalStateException("a path holds at most " + MAX_PATH + " lines, a curve as " + CURVE + ": begin a new one");
        }
        int path = pen.path;
        for (JsonElement v : a) if (v instanceof JsonObject o && o.has("path")) path = lines(o.getAsJsonArray("path"), 0);
        // One kept finer than its own pixels gives that up for its filter.
        if (PAINTS.contains(name) && CanvasPixels.filtered(canvas, g.getFilter(), false) > MAX_FILTERED) {
            if (CanvasPixels.filtered(canvas, g.getFilter(), true) <= MAX_FILTERED) canvas.plain();
            else throw new IllegalStateException("a filter goes over at most " + MAX_FILTERED + " pixels at once, once for each of its functions: make the canvas smaller, draw all of it without one"
                    + " and filter it in one step with drawImage, or give the element the CSS filter");
        }
        switch (name) {
            case "beginPath" -> pen.path = 0;
            case "save" -> pen.saved.push(pen.clip);
            case "restore" -> pen.clip = pen.saved.isEmpty() ? pen.clip : pen.saved.pop();
            case "clip" -> {
                if ((pen.clip += path) > MAX_CLIP) throw new IllegalStateException("the clips of a canvas hold at most " + MAX_CLIP + " lines together, a curve as " + CURVE);
            }
            case "fill", "stroke" -> {
                boolean shadow = g.getShadowBlur() > 0 || g.getShadowOffsetX() != 0 || g.getShadowOffsetY() != 0;
                if ((long) path * canvas.getBitmapHeight() * (shadow ? 2 : 1) > MAX_STROKE) {
                    throw new IllegalStateException("a path of " + path + " lines is too long for a canvas " + canvas.getBitmapHeight() + " pixels high: begin a new one, or leave out its shadow");
                }
            }
            default -> {}
        }
        for (JsonElement v : a) {
            if (v instanceof JsonPrimitive p && p.isString() && p.getAsString().length() > (WRITTEN.contains(name) ? MAX_WRITTEN : MAX_PROPERTY)) {
                throw new IllegalStateException(WRITTEN.contains(name) ? "a canvas writes at most " + MAX_WRITTEN + " letters at once" : "a canvas's " + name.replace("=", "") + " holds at most " + MAX_PROPERTY + " letters");
            }
            if (v instanceof JsonArray all && all.size() > MAX_PROPERTY) throw new IllegalStateException("a line has at most " + MAX_PROPERTY + " dashes in its pattern");
        }
    }

    /** The lines of a {@code Path2D}, given as its steps; of one written as SVG as many as its letters can name. */
    private static int lines(JsonArray steps, int deep) {
        long all = 0;
        for (JsonElement e : steps) {
            JsonArray step = e.getAsJsonArray();
            String name = step.get(0).getAsString();
            if (name.equals("svg")) all += step.get(1).getAsString().length() / 2;
            else if (name.equals("addPath") && deep < 8) all += lines(step.get(1).getAsJsonObject().getAsJsonArray("path"), deep + 1);
            else if (PATH.contains(name)) all += name.equals("moveTo") || name.equals("lineTo") || name.equals("rect") ? 1 : CURVE;
            else throw new IllegalArgumentException("a path has no " + name);
        }
        if (all > MAX_PATH) throw new IllegalStateException("a path holds at most " + MAX_PATH + " lines, a curve as " + CURVE + ", two letters of SVG as one");
        return (int) all;
    }

    private CanvasPath2D path(JsonArray steps) {
        CanvasPath2D path = new CanvasPath2D();
        for (JsonElement e : steps) {
            JsonArray step = e.getAsJsonArray().deepCopy();
            String name = step.remove(0).getAsString();
            if (name.equals("svg")) path.addPath(new CanvasPath2D(step.get(0).getAsString()));
            else call(path, name, step);
        }
        return path;
    }

    private static final Map<String, Method[]> METHODS = new HashMap<>();

    /** Calls the engine's method of this name whose parameters take these values: {@code =name} sets, a bare property asks. A name it lacks does nothing, as in a browser. */
    private Object call(Object on, String name, JsonArray args) {
        String capital = Character.toUpperCase(name.charAt(name.startsWith("=") ? 1 : 0)) + name.substring(name.startsWith("=") ? 2 : 1);
        String method = name.startsWith("=") ? "set" + capital : name;
        Method[] all = METHODS.computeIfAbsent(on.getClass().getName() + "." + method + "/" + args.size(), k -> Arrays.stream(on.getClass().getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()) && m.getDeclaringClass() != Object.class && m.getParameterCount() == args.size()
                        && (m.getName().equals(method) || args.isEmpty() && (m.getName().equals("get" + capital) || m.getName().equals("is" + capital)))).toArray(Method[]::new));
        next:
        for (Method m : all) {
            Object[] a = new Object[args.size()];
            for (int i = 0; i < a.length; i++) {
                JsonElement v = args.get(i);
                // A number that is none (NaN is null in JSON): the standard's canvas skips such a call.
                if (v.isJsonNull() && m.getParameterTypes()[i].isPrimitive()) return null;
                a[i] = argument(v, m.getParameterTypes()[i]);
                if (a[i] == null && !v.isJsonNull()) continue next;
            }
            return invoke(on, m, a);
        }
        return null;
    }

    private static Object invoke(Object on, Method m, Object... args) {
        try {
            return m.invoke(on, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof Error x) throw x;
            throw new IllegalArgumentException(m.getName() + ": " + e.getCause().getMessage(), e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The value as this parameter takes it, or null when it does not. */
    private Object argument(JsonElement v, Class<?> type) {
        if (v instanceof JsonObject o) {
            if (o.has("path")) return type.isAssignableFrom(CanvasPath2D.class) ? path(o.getAsJsonArray("path")) : null;
            Object x = o.has("$") ? load.paints.get(o.get("$").getAsInt()) : o.has("el") ? load.node(o.get("el").getAsString()) : null;
            if (x instanceof Canvas c) used(c);
            if (x instanceof CanvasPattern p && load.patterns.remove(p)) load.patterns.add(p);
            return type.isInstance(x) ? x : null;
        }
        if (v instanceof JsonArray a) {
            if (type != Object.class && type != List.class) return null;
            List<Double> numbers = new ArrayList<>();
            for (JsonElement n : a) numbers.add(n.getAsDouble());
            return numbers;
        }
        if (!(v instanceof JsonPrimitive p)) return null;
        if (p.isNumber()) {
            return type == double.class || type == Double.class || type == Object.class ? (Object) p.getAsDouble() : type == int.class ? (Object) p.getAsInt()
                    : type == String.class ? p.getAsString() : null;
        }
        if (p.isBoolean()) return type == boolean.class || type == Boolean.class ? p.getAsBoolean() : null;
        return type == String.class || type == Object.class ? p.getAsString() : null;
    }
}
