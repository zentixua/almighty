package ua.zentix.almighty.client.page;

import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.element.Body;
import ua.zentix.almighty.web.element.Div;
import ua.zentix.almighty.web.element.Html;
import ua.zentix.almighty.web.element.Img;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.parser.HTML;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Visible;
import ua.zentix.almighty.web.resource.async.image.Wanted;
import ua.zentix.almighty.web.spi.AuiRenderService;
import ua.zentix.almighty.web.spi.AuiResourceService;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.task.FrameScheduler;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What of a page comes to the screen, with the engine's own style sheet and its painting, on a screen of 800 x 600 that draws nothing. */
final class PageShownTest {
    private final Set<String> painted = new LinkedHashSet<>();
    private final Map<String, String> failed = new HashMap<>();
    private volatile InputStream later;
    PageTree tree;
    private boolean window = true;

    /** Notes that it is painted. */
    private final class Probe extends Div {
        Probe(Document d) {
            super(d);
        }

        @Override
        public void drawPhase(PoseStack pose, Base.RenderPhase phase) {
            if (phase == Base.RenderPhase.BODY) painted.add(getAttribute("class"));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T nothing(Class<T> service, InvocationHandler special) {
        return (T) Proxy.newProxyInstance(service.getClassLoader(), new Class<?>[]{service}, (on, m, args) -> {
            Object v = special.invoke(on, m, args);
            if (v != null) return v;
            // An array of one has the zero of its kind.
            Class<?> r = m.getReturnType();
            return r.isPrimitive() && r != void.class ? Array.get(Array.newInstance(r, 1), 0) : null;
        });
    }

    @BeforeEach
    void screen() {
        AuiServices.setResources(nothing(AuiResourceService.class, (on, m, args) -> m.getName().equals("locationOf") && !named.add((String) args[0]) ? null : m.getReturnType() == Optional.class
                ? Optional.ofNullable(m.getName().equals("openResource") ? file((String) args[0]) : null) : null));
        AuiServices.setRender(nothing(AuiRenderService.class, (on, m, args) -> m.getName().equals("isOnRenderThread") ? true : m.getReturnType() == Matrix4f.class ? new Matrix4f() : null));
        Element.register(Html.TAG_NAME, (d, name) -> new Html(d));
        Element.register(Body.TAG_NAME, (d, name) -> new Body(d));
        Element.register(Div.TAG_NAME, (d, name) -> new Probe(d));
        Element.register(Img.TAG_NAME, (d, name) -> new Img(d));
        HTML.putTemple("shown.html", "<!doctype html><html><head><meta name=\"aui-viewport\" content=\"mode=fixed,width=800,height=600,user-scalable=no\"></head><body></body></html>");
    }

    /** The names textures got. */
    private final java.util.Set<String> named = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The engine's own files, and pictures by their name: {@code t:200x100.jpg}. */
    private InputStream file(String name) {
        if (!name.startsWith("t:")) return getClass().getResourceAsStream("/assets/almighty/" + name);
        if (name.equals("t:memory")) throw new OutOfMemoryError("a test");
        if (name.equals("t:later")) return later;
        String[] n = name.substring(2).split("[x.]");
        if (n.length != 3) return null;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(new BufferedImage(Integer.parseInt(n[0]), Integer.parseInt(n[1]), BufferedImage.TYPE_INT_RGB), n[2], out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ByteArrayInputStream(out.toByteArray());
    }

    @AfterEach
    void none() {
        AuiServices.setResources(null);
        AuiServices.setRender(null);
        Element.register(Div.TAG_NAME, (d, name) -> new Div(d));
    }

    /** {@code body}: elements as {@code class}, {@code class(inner, ...)}. */
    void write(String css, String body) {
        tree = new PageTree(Document.create("shown.html"), e -> {});
        tree.document.window(window);
        int[] id = {0};
        List<String> records = new ArrayList<>();
        records.add("[0,\"head\",{\"id\":\"css\",\"type\":1,\"element\":\"style\",\"children\":[{\"id\":\"rules\",\"type\":3,\"data\":\"" + css + "\"}]},0]");
        records.add("[0,\"body\"," + element(body, id) + ",0]");
        tree.apply("[" + String.join(",", records) + "]", true);
        tree.document.tickFrame();
    }

    private void page(String css, String body) {
        write(css, body);
        draw();
    }

    void draw() {
        painted.clear();
        for (int i = 0; i < 3; i++) Base.drawOverlayDocument(new PoseStack(), tree.document);
    }

    private static String element(String name, int[] id) {
        int open = name.indexOf('(');
        String inner = open < 0 ? "" : name.substring(open + 1, name.length() - 1);
        List<String> children = new ArrayList<>();
        for (int at = 0, deep = 0, from = 0; at <= inner.length() && !inner.isEmpty(); at++) {
            char c = at == inner.length() ? ',' : inner.charAt(at);
            deep += c == '(' ? 1 : c == ')' ? -1 : 0;
            if (c != ',' || deep > 0) continue;
            children.add(element(inner.substring(from, at).trim(), id));
            from = at + 1;
        }
        return "{\"id\":\"e" + id[0]++ + "\",\"type\":1,\"element\":\"div\",\"attributes\":{\"class\":\"" + (open < 0 ? name : name.substring(0, open)) + "\"},\"children\":[" + String.join(",", children) + "]}";
    }

    /** A page of one picture with these attributes, once it has come or failed: its width and height. */
    private List<Object> picture(String css, String attributes) throws InterruptedException {
        write(css, "a");
        tree.apply("[[0,\"e0\",{\"id\":\"p\",\"type\":1,\"element\":\"img\",\"attributes\":{" + attributes.replace('\'', '"') + "}},0]]", true);
        failed.clear();
        long until = System.currentTimeMillis() + 10_000;
        do {
            Thread.sleep(5);
            FrameScheduler.tick();
            box("p");
        } while (Wanted.look(tree.document, true, failed::put) && System.currentTimeMillis() < until);
        FrameScheduler.tick();
        return List.of(box("p").get("width"), box("p").get("height"));
    }

    private static List<Object> size(double width, double height) {
        return List.of(width, height);
    }

    @Test
    void aPictureIsAsLargeAsInABrowser() throws InterruptedException {
        String photo = "'src':'t:200x100.jpg'", none = "'src':'t:none'";
        assertEquals(size(200, 100), picture("", photo), "its natural size: " + failed);
        assertEquals(size(200, 100), picture(".a{display:flex;align-items:flex-start}", photo));
        assertEquals(size(200, 100), picture("img{display:block}", photo));
        assertEquals(size(400, 225), picture("", photo + ",'width':'400','height':'225'"));
        assertEquals(size(400, 200), picture("", photo + ",'width':'400px'"));
        assertEquals(size(100, 50), picture("", photo + ",'height':'50'"));
        assertEquals(size(400, 200), picture("", photo + ",'width':'50%'"));
        assertEquals(size(300, 150), picture("img{width:300px;height:auto}", photo + ",'width':'400','height':'225'"), "the page's rules win, and the picture's proportions");
        assertEquals(size(50, 25), picture("img{max-width:50px}", photo));
        assertEquals(size(80, 40), picture("img{max-width:100px;max-height:40px}", photo));
        assertEquals(size(800, 400), picture("img{width:100%;height:100%}", photo), "a part of a height that is none");
        assertEquals(size(800, 50), picture(".a{height:50px} img{width:100%;height:100%}", photo));
        assertEquals(size(300, 600), picture("body{display:flex} .a{width:300px} img{width:100%;height:100%}", photo), "its box is stretched");
        // Its place is kept before it comes, or though it never does.
        assertEquals(size(400, 225), picture("", none + ",'width':'400','height':'225'"));
        assertEquals(size(200, 112.5), picture("img{width:200px;height:auto}", none + ",'width':'400','height':'225'"));
        assertEquals(size(0, 0), picture("", none));
    }

    /** A mod that names textures for a debugger has 64 KB for the name (Veil, in Sable): a picture's own bytes are none. */
    @Test
    void aPictureOfManyLettersHasAShortName() throws InterruptedException, IOException {
        BufferedImage noise = new BufferedImage(200, 200, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(1);
        for (int i = 0; i < 40_000; i++) noise.setRGB(i % 200, i / 200, random.nextInt());
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(noise, "png", png);
        assertEquals(size(200, 200), picture("", "'src':'data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png.toByteArray()) + "'"));
        // A picture of an earlier test may still come in now: this one's name is looked for, not counted.
        assertTrue(named.stream().anyMatch(n -> n.startsWith("picture-")), () -> "it is there: " + named);
        assertTrue(named.stream().allMatch(n -> n.length() < 200), "and no name is long");
    }

    /** What is missing is what is missing now: one that comes after all, or is not asked for any more, is not. */
    @Test
    void aPictureThatComesLaterIsMissingNoMore() throws InterruptedException {
        later = null;
        picture("", "'src':'t:later'");
        assertTrue(failed.get("t:later").contains("there is no t:later"), failed::toString);
        later = file("t:20x10.png");
        long until = System.currentTimeMillis() + 15_000;
        do {
            Thread.sleep(50);
            FrameScheduler.tick();
            failed.clear();
            assertFalse(Wanted.look(tree.document, true, failed::put), "tried again, it is no news");
        } while (!failed.isEmpty() && System.currentTimeMillis() < until);
        assertEquals(20.0, box("p").get("width"));
        picture("", "'src':'t:none'");
        tree.apply("[[3,\"p\",\"src\",\"t:20x10.png\"]]", true);
        until = System.currentTimeMillis() + 15_000;
        do {
            Thread.sleep(50);
            FrameScheduler.tick();
            failed.clear();
            Wanted.look(tree.document, true, failed::put);
        } while (!failed.isEmpty() && System.currentTimeMillis() < until);
        assertEquals(Map.of(), failed, "another picture in its place");
    }

    /** Whatever goes wrong with one is said, and more pictures at once than are worked on wait their turn. */
    @Test
    void noPictureIsLeftWithoutAWord() throws InterruptedException {
        picture("", "'src':'t:memory'");
        assertEquals(Map.of("t:memory", "no memory for it"), failed);
        StringBuilder many = new StringBuilder("[[0,\"body\",{\"id\":\"first\",\"type\":1,\"element\":\"img\",\"attributes\":{\"src\":\"t:2500x2500.jpg\"}},0]");
        for (int i = 0; i < 600; i++) many.append(",[0,\"body\",{\"id\":\"m").append(i).append("\",\"type\":1,\"element\":\"img\",\"attributes\":{\"src\":\"t:").append(1 + i % 30).append("x").append(1 + i / 30).append(".png\"}},0]");
        write("", "a");
        tree.apply(many + "]", true);
        failed.clear();
        long until = System.currentTimeMillis() + 60_000;
        do {
            FrameScheduler.tick();
            Thread.sleep(5);
        } while (Wanted.look(tree.document, true, failed::put) && System.currentTimeMillis() < until);
        assertEquals(Map.of(), failed);
    }

    /** A file of the server's comes later than one of a pack: until it is here or refused, the page waits for it (client/page/Seen). */
    @Test
    void aFileOfTheServersIsWaitedFor() throws InterruptedException {
        CountDownLatch here = new CountDownLatch(1);
        Loader.media = new Loader.Media() {
            @Override
            public String address(String path) {
                return path;
            }

            @Override
            public byte[] now(String path) {
                return null;
            }

            @Override
            public byte[] read(String path) throws IOException {
                try {
                    here.await();
                    return file("t:20x10.jpg").readAllBytes();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
        };
        try {
            write(".a{height:10px;background-image:url(media/earth.jpg)}", "a");
            assertFalse(Visible.any(tree.document));
            Thread.sleep(100);
            assertTrue(Wanted.look(tree.document, true, failed::put), "on its way");
            here.countDown();
            while (Wanted.look(tree.document, true, failed::put)) {
                Thread.sleep(5);
                FrameScheduler.tick();
                Visible.any(tree.document); // a drawn page asks for its pictures all the time; unasked for 3 s, one is not wanted any more
            }
            assertTrue(Visible.any(tree.document), failed::toString);
        } finally {
            here.countDown();
            Loader.media = null;
        }
    }

    @Test
    void whyAPictureIsNotShown() throws InterruptedException, IOException {
        for (String of : List.of("jpg", "png", "gif")) {
            picture("", "'src':'t:20x10." + of + "'");
            assertEquals(Map.of(), failed);
            assertTrue(Visible.any(tree.document), of);
        }
        for (var e : Map.of("t:none", "there is no t:none", "https://example.invalid/a.png", "https://example.invalid/a.png", "t:4000x4000.jpg", "too large: 4000 x 4000 pixels",
                "data:image/webp;base64,UklGRiQAAABXRUJQVlA4IBgAAAAwAQCdASoBAAEAAgA0JaQAA3AA/vuUAAA=", "WebP", "data:image/png,%89PNG%0D%0A%1A%0Axxxx", "broken",
                "data:image/png,hello", "not a picture").entrySet()) {
            picture("", "'src':'" + e.getKey() + "'");
            assertTrue(failed.getOrDefault(e.getKey(), "nothing").contains(e.getValue()), e.getKey() + ": " + failed);
            assertFalse(Visible.any(tree.document), e.getKey());
        }
        // An address with a semicolon in it, bare and in quotes, in a sheet.
        String jpeg = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(file("t:20x10.jpg").readAllBytes());
        for (String url : List.of(jpeg, "'" + jpeg + "'")) {
            write(".a{background-image:url(" + url + ");height:10px}", "a");
            do {
                Thread.sleep(5);
                FrameScheduler.tick();
                Visible.any(tree.document);
            } while (Wanted.look(tree.document, true, failed::put));
            assertEquals(new Size(800, 10), Visible.size(tree.document), url.substring(0, 5));
        }
        picture(".a{height:10px;background-image:url(t:none)}", "'alt':''");
        assertFalse(Visible.any(tree.document));
        while (Wanted.look(tree.document, true, failed::put)) Thread.sleep(5);
        assertEquals(Set.of("t:none"), failed.keySet(), "a style's picture too");
    }

    private Map<?, ?> box(String id) {
        return (Map<?, ?>) tree.ask(id, "getBoundingClientRect", List.of());
    }

    private static final String BLOCK = "width:200px;height:100px;background:#f00}";

    /** A page of blocks that all stand by themselves was not drawn at all, and its window held the player (30.12.2026): their wrapper has no height. */
    @Test
    void blocksThatStandByThemselvesAreDrawn() {
        for (String at : List.of("left:12px;top:70px;", "left:50%;top:50%;", "left:50%;top:50%;transform:translate(-50%,-50%);")) {
            for (String root : List.of("", ".root{position:relative}", ".root{height:0}", ".root{margin-top:-50px;height:10px}", ".root{position:relative;left:-900px} .a{margin-left:900px}")) {
                page(".a{position:absolute;" + at + BLOCK + root, "root(a, b)");
                assertTrue(painted.contains("a"), at + root + ": " + painted);
                assertTrue(Visible.any(tree.document), at + root);
            }
        }
        // What an element clips stays clipped, and what is off the screen is not drawn for nothing.
        page(".root{position:relative;overflow:hidden} .a{position:absolute;top:0;left:0;" + BLOCK, "root(a)");
        assertFalse(painted.contains("a"), "clipped");
        assertFalse(Visible.any(tree.document), "clipped");
        page(".a{position:absolute;top:0;left:-900px;" + BLOCK, "root(a)");
        assertFalse(painted.contains("a"), "off the screen");
        assertFalse(Visible.any(tree.document), "off the screen");
    }

    @Test
    void thePageIsAsHighAsItsWindow() {
        page("", "a");
        assertEquals(600.0, box("body").get("height"));
        page(".a{height:100%}", "a");
        assertEquals(600.0, box("e0").get("height"));
        page("body{margin:20px;padding:30px;border:1px solid}", "a");
        assertEquals(560.0, box("body").get("height"));
        assertEquals(760.0, box("body").get("width"));
        page("body{display:flex;align-items:center;justify-content:center} .a{width:200px;height:100px}", "a");
        assertEquals(List.of(300.0, 250.0), List.of(box("e0").get("x"), box("e0").get("y")));
        page("body{height:50px}", "a");
        assertEquals(50.0, box("body").get("height"), "the page's own rule wins");
    }

    /** Over the game and in the world the body is a box as high as what is in it: a panel does not cover the game. */
    @Test
    void besidesAWindowTheBodyKeepsItsBox() {
        window = false;
        write("body{background:#223;width:220px} .a{height:30px}", "a");
        assertEquals(List.of(220.0, 30.0), List.of(box("body").get("width"), box("body").get("height")));
        assertEquals(new Size(220, 30), Visible.size(tree.document));
        // One page can be both, in turn.
        tree.document.window(true);
        assertEquals(new Size(800, 600), Visible.size(tree.document));
        tree.document.window(false);
        assertEquals(new Size(220, 30), Visible.size(tree.document));
        page(".a{position:absolute;left:12px;top:70px;" + BLOCK, "root(a)");
        assertTrue(painted.contains("a"));
    }

    /** Each layer costs the whole screen, and a page has 64: a long list of paler rows had them all taken by the rows below the screen. */
    @Test
    void rowsOffTheScreenOpenNoLayer() {
        for (String paler : List.of("opacity:0.5", "filter:blur(2px)", "mix-blend-mode:multiply", "isolation:isolate")) {
            page(".root{padding-top:900px} .a{height:20px;" + paler + "}", "root(" + "a(b(c)), ".repeat(199) + "a(b(c)))");
            assertEquals(Set.of("root"), painted, paler);
        }
        // The screen here cannot take a layer: it fails once what is in it was painted.
        assertThrows(NullPointerException.class, () -> page(".root{height:0} .a{height:0;isolation:isolate} .b{position:absolute;top:900px;left:0;" + BLOCK + " .c{position:absolute;top:-850px;left:0;" + BLOCK, "root(a(b(c)))"));
        assertTrue(painted.contains("c"), "one that reaches into the screen from below is painted");
    }

    @Test
    void whatIsSeen() {
        write("", "a(b)");
        assertEquals(Size.ZERO, Visible.size(tree.document), "boxes alone show nothing");
        write("body{background:#223;height:10px}", "a");
        assertEquals(new Size(800, 600), Visible.size(tree.document), "the body's background is the whole page's");
        write(".a{" + BLOCK, "a");
        assertEquals(new Size(200, 100), Visible.size(tree.document));
        for (String hidden : List.of("opacity:0", "display:none", "visibility:hidden", "transform:translate(0,-300px)")) {
            write(".a{" + hidden + "} .b{" + BLOCK, "a(b)");
            assertFalse(Visible.any(tree.document), hidden);
        }
    }

    /** What stands under an unclipped box off the screen is looked at one by one, 0.5 microseconds each, and still not drawn. */
    @Test
    void whatIsOffTheScreenIsNotDrawn() {
        page(".root{padding-top:3000px} .a{height:20px}", "root(" + "a(b, c), ".repeat(299) + "a(b, c))");
        assertEquals(Set.of("root"), painted);
    }
}
