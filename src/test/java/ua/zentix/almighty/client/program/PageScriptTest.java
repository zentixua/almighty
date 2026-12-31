package ua.zentix.almighty.client.program;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.client.page.Page;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page's side in the box: what a program writes comes out as records, and what happens in the page comes back. */
final class PageScriptTest implements Box.Out {
    private final List<String> emitted = new ArrayList<>(), asked = new ArrayList<>();
    private BoxFunction happened;

    /** The page part's JavaScript over a page that only listens. */
    private final class Paper implements BoxPart {
        private final Page page;

        Paper(Box box) {
            page = new Page(box);
        }

        @Override
        public String name() {
            return page.name();
        }

        @Override
        public String js() {
            return page.js();
        }

        @Override
        public List<String> scripts(String code) {
            return page.scripts(code);
        }

        @Override
        public Object call(String op, List<Object> args) {
            asked.add(op + args);
            if (op.equals("show")) happened = (BoxFunction) args.get(2);
            return op.equals("measure") ? Map.of("width", 10) : null;
        }

        @Override
        public void close() {}
    }

    @Override
    public void emit(JsonElement value) {
        emitted.add(value.toString());
    }

    @Override
    public void log(String line) {
        emitted.add(line);
    }

    private Box run(String code, java.util.function.Predicate<Box> done) {
        Box box = new Box("test", code, new JsonObject(), List.of(Paper::new), this);
        serve(box, done);
        return box;
    }

    private void serve(Box box, java.util.function.Predicate<Box> done) {
        long end = System.nanoTime() + 60_000_000_000L;
        while (!done.test(box)) {
            assertTrue(System.nanoTime() < end, () -> "ended: " + box.ended() + ", emitted " + emitted + ", asked " + asked);
            box.serve(5_000_000);
        }
    }

    @Test
    void rendersAndHears() {
        Box box = run("""
                const App = () => { const [n, set] = useState(0); return html`<button onClick=${() => { set(n + 1); emit(n); }}>${n}</button>`; };
                render(html`<${App} />`, document.body);
                page.window();
                """, b -> happened != null || b.ended() != null);
        assertNull(box.ended());
        String all = String.join("\n", asked);
        assertTrue(all.contains("\"element\":\"button\""), all);
        String id = all.replaceAll("(?s).*\"id\":\"([^\"]+)\",\"type\":1,\"element\":\"button\".*", "$1");
        happened.send(Map.of("type", "click", "path", List.of(id)));
        serve(box, b -> emitted.contains("0") && asked.stream().anyMatch(a -> a.startsWith("dom") && a.contains("\"1\"")) || b.ended() != null);
        assertNull(box.ended());
        box.stop("done");
    }

    @Test
    void aSlotCarriesWhatIsDragged() {
        Box box = run("""
                render(html`<div><${Slot} item="minecraft:stone" drag=${{ from: 1 }} /><${Slot} onDrop=${(got) => emit(got)} /></div>`, document.body);
                page.window();
                emit([...document.querySelectorAll('.slot')].length);
                """, b -> emitted.contains("2") || b.ended() != null);
        assertNull(box.ended());
        var ids = java.util.regex.Pattern.compile("\"id\":\"([^\"]+)\",\"type\":1,\"element\":\"div\"").matcher(String.join("\n", asked)).results().map(m -> m.group(1)).toList();
        for (Object[] e : new Object[][]{{"mousedown", 1, 0}, {"mousemove", 1, 20}, {"mousemove", 2, 60}, {"mouseup", 2, 60}}) {
            happened.send(Map.of("type", e[0], "path", List.of(ids.get(0), ids.get((int) e[1])), "clientX", e[2], "clientY", 0, "button", 0));
        }
        serve(box, b -> emitted.size() > 1 || b.ended() != null);
        assertEquals("{\"from\":1}", emitted.get(1));
        box.stop("done");
    }

    /** A field gets its value before it is in the page: the game must know the element. A canvas is known beside the page as well, and drawn on there. */
    @Test
    void anElementIsSpokenOfOnlyWhileItIsThere() {
        Box box = run("""
                const c = document.createElement('canvas'), field = document.createElement('input');
                c.getContext('2d').fillRect(1, 1, 1, 1);
                field.value = 'early';
                document.body.append(c, field);
                field.value = 'later';
                page.window();
                c.remove();
                field.remove();
                setTimeout(() => {
                  c.getContext('2d').fillRect(9, 9, 9, 9);
                  emit(field.getBoundingClientRect().width + field.clientWidth);
                  document.body.append(document.createElement('hr'));
                  page.window();
                }, 1);
                """, b -> asked.stream().anyMatch(a -> a.contains("\"hr\"")) || b.ended() != null);
        assertNull(box.ended());
        String all = String.join("\n", asked);
        int in = all.indexOf("\"element\":\"canvas\""), drawn = all.indexOf("[\"fillRect\",1,1,1,1]"), out = all.indexOf("[1,\"body\",0]"), again = all.indexOf("[\"fillRect\",9,9,9,9]");
        assertTrue(all.contains("[0,\"head\"") && in >= 0 && in < drawn && drawn < out && out < again, all);
        assertTrue(all.indexOf("early") > all.indexOf("\"element\":\"input\"") && all.indexOf("early") < all.indexOf("later"), all);
        assertEquals(List.of("0"), emitted);
        box.stop("done");
    }

    /** A field that comes back in a later turn is a new one to the game; a canvas is the same one, and hears nothing twice. */
    @Test
    void whatComesBackIsToldAgain() {
        Box box = run("""
                const field = document.createElement('input'), c = document.createElement('canvas');
                document.body.append(field, c);
                field.value = 'kept';
                c.getContext('2d').fillRect(1, 1, 1, 1);
                page.window();
                field.remove(); c.remove();
                setTimeout(() => {
                  c.getContext('2d').fillRect(7, 7, 7, 7);
                  document.body.append(field, c);
                  page.hud();
                  emit('done');
                }, 1);
                """, b -> !emitted.isEmpty() || b.ended() != null);
        assertNull(box.ended());
        String all = String.join("\n", asked), later = all.substring(all.lastIndexOf("\"element\":\"input\""));
        assertTrue(later.contains("\"=value\",[\"kept\"]") && all.contains("[\"fillRect\",7,7,7,7]"), all);
        assertEquals(all.indexOf("[\"fillRect\",1,1,1,1]"), all.lastIndexOf("[\"fillRect\",1,1,1,1]"), all);
        box.stop("done");
    }

    @Test
    void aProgramWithoutAPagePaysNothing() {
        Box box = run("return typeof html + typeof page", b -> b.result() != null || b.ended() != null);
        // The word page alone brings the library: the check is of a program that says none of its names.
        assertEquals("\"functionobject\"", box.result().toString());
        assertEquals(List.of(), new Page(box).scripts("emit(data.gold)"));
        box.stop("done");
    }
}
