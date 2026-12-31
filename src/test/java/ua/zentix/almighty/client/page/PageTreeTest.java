package ua.zentix.almighty.client.page;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.element.Div;
import ua.zentix.almighty.web.element.Input;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.layout.Owner;
import ua.zentix.almighty.web.parser.HTML;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The records of the box as the engine's document takes them: what is moved stays itself, and no step of them is without an end. */
final class PageTreeTest {
    private PageTree tree;

    @BeforeEach
    void page() {
        Element.register(Canvas.TAG_NAME, (d, name) -> new Canvas(d));
        Element.register(Input.TAG_NAME, (d, name) -> new Input(d));
        Element.register(Div.TAG_NAME, (d, name) -> new Div(d));
        HTML.putTemple("test.html", "<!doctype html><html><head></head><body></body></html>");
        tree = new PageTree(Document.create("test.html"), e -> {});
    }

    private static String insert(int at, String id, String element, String attributes) {
        return "[0,\"body\",{\"id\":\"" + id + "\",\"type\":1,\"element\":\"" + element + "\",\"attributes\":{" + attributes + "}}," + at + "]";
    }

    @Test
    void whatIsMovedStaysItself() {
        tree.apply("[" + insert(0, "a", "input", "") + "," + insert(1, "b", "div", "") + ",[4,\"a\",\"=value\",[\"typed\"]]]", true);
        Node a = tree.document.body.getChildNodes().get(0);
        // A list is sorted: out and in again, in two calls of one turn, with an attribute that changed on the way.
        tree.apply("[[1,\"body\",0]]", false);
        tree.apply("[" + insert(1, "a", "input", "\"class\":\"last\"") + "]", true);
        assertSame(a, tree.document.body.getChildNodes().get(1));
        assertEquals("typed", ((Element) a).getValue());
        assertEquals("last", ((Element) a).getAttribute("class"));
        // Taken out for good, it is nobody's.
        tree.apply("[[1,\"body\",1]]", true);
        assertThrows(IllegalArgumentException.class, () -> tree.ask("a", "value", java.util.List.of()));
    }

    @Test
    void aWordUsedManyTimesIsCountedEachTime() {
        String word = "x".repeat(PageTree.MAX_CHARS / 4);
        tree.apply("[" + insert(0, "a", "input", "") + "]", true);
        for (int i = 0; i < 20; i++) tree.apply("[[4,\"a\",\"=value\",[\"" + i + word + "\"]]]", true);
        assertTrue(assertThrows(IllegalStateException.class, () -> {
            for (int i = 1; i < 6; i++) tree.apply("[" + insert(i, "i" + i, "input", "") + ",[4,\"i" + i + "\",\"=value\",[\"" + word + "\"]]]", true);
        }).getMessage().contains("letters together"));
    }

    /** Each list is one record on a page of its own: the clock, which ends a page on a slow machine, is asked between records alone. */
    @Test
    void aPageHoldsSoManyElementsAndNoMore() {
        int room = PageTree.MAX_NODES - 2; // its head and its body; an element is counted after what is in it
        tree.apply(list(room), true);
        assertEquals(room, tree.document.body.getChildNodes().get(0).getChildNodes().size());
        page();
        assertTrue(assertThrows(IllegalStateException.class, () -> tree.apply(list(room + 1), true)).getMessage().contains("at most " + PageTree.MAX_NODES));
        assertEquals(0, tree.document.body.getChildNodes().size(), "nothing of it went in");
    }

    /** Two pages of one program have the room of one. */
    @Test
    void theRoomIsTheProgramsNotThePages() {
        PageTree.Load load = new PageTree.Load();
        PageTree first = new PageTree(Document.create("test.html"), 0, load, e -> {}), second = new PageTree(Document.create("test.html"), 1, load, e -> {});
        first.apply(list(PageTree.MAX_NODES - 10), true);
        String more = list(20).replace("\"body\"", "\"body1\"").replace("\"id\":\"", "\"id\":\"other");
        assertThrows(IllegalStateException.class, () -> second.apply(more, true));
        first.apply("[[1,\"body\",0]]", true);
        second.apply(more, true);
        assertEquals(20, second.document.body.getChildNodes().get(0).getChildNodes().size());
        // One named again in the other page is the same one, gone from the first.
        Node was = second.document.body.getChildNodes().get(0);
        first.apply(more.replace("\"body1\"", "\"body\""), true);
        assertEquals(List.of(was), first.document.body.getChildNodes());
        assertEquals(0, second.document.body.getChildNodes().size());
    }

    /** Time used up by one is told of by whichever asks next, in the name of all: what the program measures with is in no sheet. */
    @Test
    void theTimeIsTheProgramsToo() throws InterruptedException {
        Document page = Document.create("test.html"), ruler = Document.create("test.html"), other = Document.create("test.html");
        Owner.join(ruler, page);
        List<Document> late = new ArrayList<>();
        var was = LayoutClock.late;
        LayoutClock.late = late::add;
        try {
            assertTrue(LayoutClock.enter(page));
            Thread.sleep(1300);
            LayoutClock.leave();
            assertFalse(LayoutClock.enter(ruler));
            assertEquals(1, late.size());
            assertTrue(Owner.same(page, late.get(0)));
            assertFalse(Owner.same(other, late.get(0)));
        } finally {
            LayoutClock.late = was;
        }
    }

    private static String list(int texts) {
        StringBuilder all = new StringBuilder("[[0,\"body\",{\"id\":\"list\",\"type\":1,\"element\":\"div\",\"children\":[");
        for (int i = 0; i < texts; i++) all.append(i > 0 ? "," : "").append("{\"id\":\"t").append(i).append("\",\"type\":3,\"data\":\"x\"}");
        return all.append("]},0]]").toString();
    }

    /** On a page of its own: one that held the game for a second, as the first drawing does on a slow machine, is over, and hears no further step. */
    private void draw(String steps) {
        page();
        tree.apply("[" + insert(0, "c", "canvas", "\"width\":\"600\",\"height\":\"300\"") + "]", true);
        tree.apply("[[6,\"c\",[" + steps + "]]]", true);
    }

    @Test
    void aStepOfACanvasHasAnEnd() {
        // An unlabelled chart writes nothing at all, and a line of two thousand points is a chart as well.
        draw("[\"fillText\",null,1,1],[\"beginPath\"],[\"moveTo\",0,0]" + ",[\"lineTo\",5,5]".repeat(4_000) + ",[\"stroke\"]");
        assertThrows(IllegalStateException.class, () -> draw("[\"beginPath\"],[\"moveTo\",0,0]" + ",[\"lineTo\",5,5]".repeat(19_000) + ",[\"stroke\"]"));
        assertThrows(IllegalStateException.class, () -> draw("[\"=font\",\"" + "x".repeat(PageTree.MAX_PROPERTY + 1) + "\"]"));
        assertThrows(IllegalStateException.class, () -> draw("[\"fillText\",\"" + "x".repeat(PageTree.MAX_WRITTEN + 1) + "\",1,1]"));
        String clip = "[\"beginPath\"],[\"moveTo\",0,0]" + ",[\"lineTo\",5,5]".repeat(PageTree.MAX_CLIP / 2) + ",[\"clip\"]";
        draw("[\"save\"]," + clip + ",[\"restore\"],[\"save\"]," + clip + ",[\"restore\"]");
        assertThrows(IllegalStateException.class, () -> draw(clip + "," + clip));
    }
}
