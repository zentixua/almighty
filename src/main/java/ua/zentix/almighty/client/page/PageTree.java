package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.web.canvas.CanvasRenderingContext2D;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.LayoutClock;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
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
            ASK = Set.of("value", "scrollTop", "scrollLeft", "clientWidth", "clientHeight", "offsetWidth", "offsetHeight", "scrollWidth", "scrollHeight", "getBoundingClientRect"),
            // Of the canvas's context: what makes or reads whole pictures has no way back to the program and costs memory.
            NOT_DRAWN = Set.of("createImageData", "getImageData", "putImageData", "toBlob", "createPath2D", "createPattern", "=filter", "getCanvas", "isPointInPath", "isPointInStroke", "getTransform"),
            WRITTEN = Set.of("fillText", "strokeText", "measureText"),
            PATH = Set.of("moveTo", "lineTo", "arc", "arcTo", "ellipse", "rect", "roundRect", "bezierCurveTo", "quadraticCurveTo", "closePath");
    /** Told to the element alone, so heard on the way down. */
    private static final Set<String> UNBUBBLED = Set.of("focus", "blur", "mouseenter", "mouseleave", "load", "error");

    final Document document;
    private final Consumer<Map<String, Object>> happened;
    private final Map<String, Node> nodes = new HashMap<>();
    private final Map<Node, String> ids = new IdentityHashMap<>();
    /** Gradients and patterns, by the program's numbers. */
    private final Map<Integer, Object> paints = new HashMap<>();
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
    private long chars;

    PageTree(Document document, Consumer<Map<String, Object>> happened) {
        this.document = document;
        this.happened = happened;
        put("body", document.body);
        put("head", document.getHead());
    }

    private void put(String id, Node n) {
        nodes.put(id, n);
        ids.put(n, id);
    }

    private Node node(String id) {
        Node n = nodes.get(id);
        if (n == null) throw new IllegalArgumentException("no such element in the page");
        return n;
    }

    /** Applies records of the box, in order. {@code whole}: they end a turn, and what is out of the page now stays out. */
    void apply(String records, boolean whole) {
        for (JsonElement e : JsonParser.parseString(records).getAsJsonArray()) {
            // The page's work on the game's thread is one account, its layout's: past it nothing more is done.
            if (!LayoutClock.enter(document)) return;
            try {
                apply(e.getAsJsonArray());
            } finally {
                LayoutClock.leave();
            }
        }
        if (!whole) return;
        for (Node n : List.copyOf(out)) if (n.parentNode == null) forget(n);
        out.clear();
    }

    private void apply(JsonArray r) {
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
        if (nodes.size() >= MAX_NODES) throw new IllegalStateException("a page holds at most " + MAX_NODES + " elements and texts");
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
        if (id != null) nodes.remove(id);
        for (Node c : n.getChildNodes()) forget(c);
        if (n instanceof Element e) e.getAttributes().forEach((name, v) -> chars -= v == null || v.isEmpty() ? 0 : name.length() + v.length());
        else chars -= length(n.getTextContent());
        if (values.remove(n) instanceof Integer set) chars -= set;
        chars = Math.max(0, chars);
        if (n instanceof Canvas c) c.gone();
    }

    /** The page is closed. */
    void gone() {
        forget(document.body);
        if (ruler != null) ruler.gone();
    }

    private static int length(String s) {
        return s == null ? 0 : s.length();
    }

    private void count(long more) {
        if (chars + more > MAX_CHARS) throw new IllegalStateException("the attributes and texts of a page hold at most " + MAX_CHARS + " letters together");
        chars += more;
    }

    private void attribute(Element e, String name, JsonElement v) {
        // Words in an attribute are never code here: a listener is a function of the program, told by a record.
        if (name.regionMatches(true, 0, "on", 0, 2)) return;
        String was = e.getAttribute(name);
        int before = was == null || was.isEmpty() ? 0 : name.length() + was.length();
        String now = v.isJsonNull() ? "" : v.getAsString();
        count((now.isEmpty() ? 0 : name.length() + now.length()) - before);
        // A canvas's size, set anew, wipes it: its path and clips as well.
        if (e instanceof Canvas && (name.equals("width") || name.equals("height"))) pens.remove(e);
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
        document.body.addEventListener(type, e -> {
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
        o.put("type", type);
        LinkedList<String> path = new LinkedList<>();
        for (Node n = at; n != null && n != document.body; n = n.parentNode) if (ids.get(n) instanceof String id) path.addFirst(id);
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

    private void draw(Element on, JsonArray operations) {
        if (!(on instanceof Canvas canvas)) throw new IllegalArgumentException("not a canvas");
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
        if (NOT_DRAWN.contains(name)) throw new IllegalArgumentException("a canvas here has no " + (name.startsWith("=") ? name.substring(1) : name));
        weigh(canvas, (CanvasRenderingContext2D) g, name, a);
        JsonElement last = a.isEmpty() ? null : a.get(a.size() - 1);
        if (last instanceof JsonObject x && x.has("$new")) {
            a.remove(a.size() - 1);
            if (paints.size() >= MAX_NODES) paints.clear();
            paints.put(x.get("$new").getAsInt(), call(g, name, a));
        } else if (name.equals("addColorStop")) {
            Object paint = paints.get(a.remove(0).getAsJsonObject().get("$").getAsInt());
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
        switch (name) {
            case "beginPath" -> pen.path = 0;
            case "save" -> pen.saved.push(pen.clip);
            case "restore" -> pen.clip = pen.saved.isEmpty() ? pen.clip : pen.saved.pop();
            case "clip" -> {
                if ((pen.clip += pen.path) > MAX_CLIP) throw new IllegalStateException("the clips of a canvas hold at most " + MAX_CLIP + " lines together, a curve as " + CURVE);
            }
            case "fill", "stroke" -> {
                boolean shadow = g.getShadowBlur() > 0 || g.getShadowOffsetX() != 0 || g.getShadowOffsetY() != 0;
                if ((long) pen.path * canvas.getBitmapHeight() * (shadow ? 2 : 1) > MAX_STROKE) {
                    throw new IllegalStateException("a path of " + pen.path + " lines is too long for a canvas " + canvas.getBitmapHeight() + " pixels high: begin a new one, or leave out its shadow");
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

    private static final Map<String, Method[]> METHODS = new HashMap<>();

    /** Calls the engine's method of this name whose parameters take these values: {@code =name} sets, a bare property asks. A name it lacks does nothing, as in a browser. */
    private Object call(Object on, String name, JsonArray args) {
        String capital = Character.toUpperCase(name.charAt(name.startsWith("=") ? 1 : 0)) + name.substring(name.startsWith("=") ? 2 : 1);
        String method = name.startsWith("=") ? "set" + capital : name;
        Method[] all = METHODS.computeIfAbsent(on.getClass().getName() + "." + method + "/" + args.size(), k -> Arrays.stream(on.getClass().getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()) && m.getDeclaringClass() != Object.class && m.getParameterCount() == args.size()
                        && (m.getName().equals(method) || args.isEmpty() && m.getName().equals("get" + capital))).toArray(Method[]::new));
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
            Object x = o.has("$") ? paints.get(o.get("$").getAsInt()) : o.has("el") ? nodes.get(o.get("el").getAsString()) : null;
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
