package ua.zentix.almighty.documents;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The document store (E4.1, ADR-7): validate, compare-and-swap, atomic write, reload, history by count, undo. */
class DocumentStoreTest {
    @Test
    void writeKeepsHistoryAndReloads(@TempDir Path root) throws Exception {
        AtomicInteger reloads = new AtomicInteger();
        DocumentStore st = DocumentStore.at(root).register("a.toml", t -> t.contains("bad") ? "bad text" : null,
                () -> { reloads.incrementAndGet(); return null; }, false);
        assertNull(st.write("a.toml", "one").saved(), "nothing before: no entry");
        var r = st.write("a.toml", "two");
        assertTrue(r.changed());
        assertEquals("one", Files.readString(r.saved()));
        assertEquals(root.resolve("a.history"), r.saved().getParent(), "history beside the document, its own name");
        assertEquals(2, reloads.get());
        assertFalse(st.write("a.toml", "two").changed(), "the same text: no entry");
        assertEquals(1, st.history("a.toml").size());
        assertThrows(DocumentStore.Invalid.class, () -> st.write("a.toml", "bad"));
        assertEquals("two", st.read("a.toml"), "an invalid text never lands");
    }

    @Test
    void compareAndSwap(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("n.md", "v1");
        String base = DocumentStore.sha(st.read("n.md"));
        Files.writeString(root.resolve("n.md"), "by hand");
        assertThrows(DocumentStore.Conflict.class, () -> st.write("n.md", "v2", base, null));
        assertEquals("by hand", st.read("n.md"));
        st.write("n.md", "v2", DocumentStore.sha("by hand"), null);
        assertEquals("v2", st.read("n.md"));
    }

    @Test
    void undoRestoresAndRefusesAfterAHandEdit(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("p.toml", "v1");
        st.write("p.toml", "v2");
        st.write("p.toml", "v3");
        var u = st.undo("p.toml");
        assertTrue(u.undone());
        assertEquals("v2", st.read("p.toml"));
        assertEquals(1, st.history("p.toml").size(), "the restored entry leaves the history");
        assertTrue(Files.readString(root.resolve("p.history/undone").toFile().listFiles()[0].toPath()).equals("v3"), "the undone text is kept");
        Files.writeString(root.resolve("p.toml"), "by hand");
        assertThrows(DocumentStore.Conflict.class, () -> st.undo("p.toml"), "a hand edit since: undo would lose it");
        assertEquals("by hand", st.read("p.toml"));
        assertEquals(1, st.history("p.toml").size(), "nothing consumed");
    }

    /** E4.1 review: once the store wrote again after a hand edit, walking back goes on past it. */
    @Test
    void walkingBackGoesOnAfterAHandEditWasWrittenOver(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("p.toml", "A");
        st.write("p.toml", "B");
        Files.writeString(root.resolve("p.toml"), "C by hand");
        st.write("p.toml", "D");
        st.undo("p.toml");
        assertEquals("C by hand", st.read("p.toml"));
        st.undo("p.toml");
        assertEquals("A", st.read("p.toml"), "the hand edit is history now, not pending: undo walks on");
    }

    @Test
    void anUndoOfMustNameTheNewestEntry(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("p.toml", "v1");
        st.write("p.toml", "v2");
        st.write("p.toml", "v3");
        String oldest = st.history("p.toml").get(0).getFileName().toString();
        var r = st.write("p.toml", "v1", null, oldest);
        assertFalse(r.undone(), "an older entry named: a plain write");
        assertEquals(3, st.history("p.toml").size());
        String newest = st.history("p.toml").get(2).getFileName().toString();
        assertTrue(st.write("p.toml", "v3", null, newest).undone());
    }

    /** E4.2 review: two documents sharing a history folder (approved.groovy, approved.json) keep apart last-text marks. */
    @Test
    void documentsSharingAHistoryFolderKeepTheirOwnMarks(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("approved.json", "{}");
        st.write("approved.json", "{\"a\":1}");
        st.write("approved.groovy", "return 1");
        st.write("approved.groovy", "return 2");
        st.undo("approved.json");
        assertEquals("{}", st.read("approved.json"), "the script's write is no hand edit of the JSON");
    }

    @Test
    void historyIsKeptByCount(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        for (int i = 0; i < DocumentStore.KEEP + 7; i++) st.write("c.toml", "v" + i);
        assertEquals(DocumentStore.KEEP, st.history("c.toml").size());
        try (var s = Files.list(root.resolve("c.history"))) {
            assertEquals(DocumentStore.KEEP + 1, s.count(), "the entries and the last-text mark; no orphans");
        }
    }

    @Test
    void entriesFromBeforeTheStoreStayReadableAndUndoable(@TempDir Path root) throws Exception {
        Files.createDirectories(root.resolve("policy.history"));
        Files.writeString(root.resolve("policy.history/001700000000000.toml"), "old");
        Files.writeString(root.resolve("policy.toml"), "now");
        DocumentStore st = DocumentStore.at(root);
        assertEquals(1, st.history("policy.toml").size());
        st.undo("policy.toml");
        assertEquals("old", st.read("policy.toml"), "no hash beside an old entry: restored as it is");
    }

    @Test
    void anEmptyTextRemovesWhenDeclaredAndUndoesBack(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root).register("norms.md", null, null, true);
        st.write("norms.md", "be kind\n");
        assertEquals(1, st.history("norms.md").size(), "'none' before the first write is an entry too");
        st.write("norms.md", "");
        assertFalse(Files.exists(root.resolve("norms.md")));
        st.undo("norms.md");
        assertEquals("be kind\n", st.read("norms.md"));
        st.undo("norms.md");
        assertFalse(Files.exists(root.resolve("norms.md")), "back to none");
    }

    /** A text kept for the journal goes when no journal can still have a change that names it; history stays, and a text named again stays. */
    @Test
    void textsKeptForTheJournalGoByAge(@TempDir Path root) throws Exception {
        DocumentStore st = DocumentStore.at(root);
        st.write("files/a.md", "one");
        st.write("files/a.md", "two");
        for (String t : new String[] {"one", "two", "three"}) st.keep("files/a.md", t, DocumentStore.sha(t));
        for (String t : new String[] {"one", "two"}) {
            Files.setLastModifiedTime(root.resolve("files/a.history/texts/" + DocumentStore.sha(t) + ".md"), java.nio.file.attribute.FileTime.fromMillis(1000));
        }
        st.keep("files/a.md", "two", DocumentStore.sha("two"));
        st.forget(2000, java.util.Set.of(DocumentStore.sha("three")));
        assertNull(st.kept("files/a.md", DocumentStore.sha("one")));
        assertEquals("two", st.kept("files/a.md", DocumentStore.sha("two")));
        assertEquals("three", st.kept("files/a.md", DocumentStore.sha("three")));
        assertEquals(1, st.history("files/a.md").size());
    }
}
