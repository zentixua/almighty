package ua.zentix.almighty.documents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who a file belongs to and which text its metadata is for, through writes, undos, imports and purges
 * ({@code FileTree.standing}, {@code FileTree.land}): the memory page's "Private files" and "What a player can do about their own".
 */
class FileOwnershipTest {
    @TempDir Path root;
    Journal journal;
    DocumentChanges changes;
    static final FileAccess.Who HOST = new FileAccess.Who(false, "raid-host", "gm", null, false);
    static final FileAccess.Who OTHER = new FileAccess.Who(false, "companion-bob", "gm", null, false);
    static final FileAccess.Who BOB = new FileAccess.Who(false, "companion-bob", "gm", "Bob", false);

    @BeforeEach void journal() {
        journal = new Journal(root.resolve("a/changes"));
        changes = new DocumentChanges(journal, root.resolve("a/changes"), Runnable::run, () -> true);
        DocumentStore.listen(changes);
    }
    @AfterEach void off() {
        DocumentStore.listen(null);
        // The folder goes with the test: nothing may still be written there.
        journal.written();
    }

    FileTree tree() { return new FileTree(root.resolve("config"), root.resolve("a"), "world").maxFiles(() -> 5000); }

    static JsonObject call(FileTree t, FileAccess.Who w, String json) throws RpcException {
        try { return t.call(new Args(JsonParser.parseString(json).getAsJsonObject(), Caller.INTERNAL), w).join().getAsJsonObject(); }
        catch (CompletionException e) { throw (RpcException) e.getCause(); }
    }
    interface Work { void run() throws Exception; }
    /** Runs work as one journal change, as a bridge call does; its id. */
    long change(Work w) throws Exception {
        Journal.Change c = journal.begin("gm", "file", null);
        Exception[] bad = new Exception[1];
        Journal.with(c, () -> { try { w.run(); } catch (Exception e) { bad[0] = e; } return null; });
        c.release();
        if (bad[0] != null) throw bad[0];
        return c.id;
    }
    /** undo {change} as Undo.revert does it. */
    JsonObject undo(FileTree t, long id, FileAccess.Who who) throws Exception {
        t.mayRevert(id, changes.treeFiles(id), who);
        JsonObject[] out = new JsonObject[1];
        change(() -> out[0] = t.whole(() -> changes.revert(id)));
        return out[0];
    }

    private static int status(Work w) {
        return assertThrows(RpcException.class, w::run).status();
    }

    /** The subject of a file somebody else made is not a writer's to name, and so neither is its purge, in one step or in several. */
    private static void keepsItsOwner(FileTree t, String path) throws Exception {
        call(t, BOB, "{'action':'write','path':'" + path + "','text':'x'}");
        assertFalse(call(t, BOB, "{'action':'read','path':'" + path + "'}").toString().contains("companion-bob"), "a later writer is not its creator");
        assertEquals(403, status(() -> call(t, BOB, "{'action':'write','path':'" + path + "','text':'x','subject':'Bob'}")));
        assertEquals(403, status(() -> call(t, BOB, "{'action':'purge','path':'" + path + "'}")));
    }

    private Path byHand(String path, String text) throws Exception {
        Path f = root.resolve("config/files").resolve(path);
        Files.createDirectories(f.getParent());
        return Files.writeString(f, text);
    }

    @Test
    void aFilePutThereByHandHasNoCreator() throws Exception {
        byHand("notes/house.md", "The house rules.");
        keepsItsOwner(tree(), "notes/house.md");
    }

    @Test
    void aFileWhoseCreationWasUndoneKeepsItsCreator() throws Exception {
        FileTree t = tree();
        long made = change(() -> call(t, HOST, "{'action':'write','path':'notes/raid.md','text':'How we raid.'}"));
        undo(t, made, HOST);
        call(t, HOST, "{'action':'write','path':'notes/raid.md','text':'x','subject':'Ann'}");
        long again = change(() -> call(t, HOST, "{'action':'write','path':'notes/raid2.md','text':'How we raid.'}"));
        undo(t, again, BOB);
        keepsItsOwner(t, "notes/raid2.md");
    }

    /** A new text where another one's is gone, by an undo or a removal, is not the old creator's, nor the old texts the new writer's. */
    @Test
    void aTextWrittenWhereAnotherIsGoneIsNotTheOldCreators() throws Exception {
        FileTree t = tree();
        for (String gone : new String[] {"undone", "removed"}) {
            String path = "notes/" + gone + ".md", write = "{'action':'write','path':'" + path + "','text':'%s'%s}";
            long made = change(() -> call(t, OTHER, write.formatted("draft", "")));
            if (gone.equals("undone")) undo(t, made, OTHER);
            else call(t, OTHER, write.formatted("", ""));
            JsonObject done = call(t, HOST, write.formatted("x", ",'readers':['owner'],'base':'new'"));
            assertTrue(done.has("private"), done.toString());
            assertEquals("x", call(t, HOST, "{'action':'read','path':'" + path + "'}").get("text").getAsString(), "its writer reads it");
            assertEquals(404, status(() -> call(t, OTHER, "{'action':'read','path':'" + path + "'}")), gone);
            assertEquals(403, status(() -> call(t, BOB, write.formatted("y", ",'subject':'Bob'"))), gone);
            assertEquals(404, status(() -> call(t, BOB, "{'action':'purge','path':'" + path + "'}")), gone);
        }
        call(t, OTHER, "{'action':'write','path':'notes/plan.md','text':'draft','subject':'Bob'}");
        call(t, OTHER, "{'action':'write','path':'notes/plan.md','text':''}");
        assertEquals(403, status(() -> call(t, HOST, "{'action':'write','path':'notes/plan.md','text':'x','readers':['raid-host']}")), "Bob would read it");
        call(t, HOST, "{'action':'write','path':'notes/plan.md','text':'x'}");
    }

    /** A file half written, or left so by a crash, has no metadata: it is no file of the tree, and goes with the file. */
    @Test
    void aHalfWrittenFileIsNotListedNorRead() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{'action':'write','path':'memory/bob/a.md','text':'zebra','readers':['raid-host']}");
        Path half = byHand("memory/bob/a.md1234567.tmp", "zebra");
        for (String q : new String[] {"'action':'list','path':'memory/'", "'action':'search','query':'zebra'"}) {
            assertFalse(call(t, OTHER, "{" + q + "}").get("files").toString().contains("a.md"));
        }
        assertEquals(400, status(() -> call(t, OTHER, "{'action':'read','path':'memory/bob/a.md1234567.tmp'}")));
        call(t, BOB, "{'action':'purge','path':'memory/bob/a.md'}");
        assertFalse(Files.exists(half));
    }

    /** A purge takes the file's own leftovers, in its history too, and nothing of a file beside it. */
    @Test
    void aPurgeTakesNothingOfItsNeighbours() throws Exception {
        FileTree t = tree();
        change(() -> call(t, OTHER, "{'action':'write','path':'notes/n.md','text':'x','subject':'Bob'}"));
        for (String name : new String[] {"n.mdx", "n.md-old.txt", "n.json"}) call(t, HOST, "{'action':'write','path':'notes/" + name + "','text':'mine'}");
        assertEquals(400, status(() -> call(t, HOST, "{'action':'write','path':'notes/n.md-old.tmp','text':'mine'}")), "no file is named as a leftover");
        Path half = byHand("notes/n.history/texts/0a.md123.tmp", "x");
        call(t, BOB, "{'action':'purge','path':'notes/n.md'}");
        assertFalse(Files.exists(half));
        for (String name : new String[] {"n.mdx", "n.md-old.txt", "n.json"}) {
            assertEquals("mine", call(t, HOST, "{'action':'read','path':'notes/" + name + "'}").get("text").getAsString());
        }
    }

    /** In a file with no creator a writer never shuts itself out: writing for a person, a second time, or with writers only. */
    @Test
    void aWriterIsLetInByTheListsItGives() throws Exception {
        FileTree t = tree();
        FileAccess.Who forBob = new FileAccess.Who(false, "raid-host", "gm", "Bob", false);
        for (String text : new String[] {"draft", ""}) call(t, OTHER, "{'action':'write','path':'memory/bob/l.md','text':'" + text + "'}");
        JsonObject done = call(t, forBob, "{'action':'write','path':'memory/bob/l.md','text':'x','readers':['owner'],'writers':['owner']}");
        assertEquals("bob", done.get("subject").getAsString(), "who else reads it is said");
        for (int i = 0; i < 2; i++) {
            assertEquals("x" + (i == 0 ? "" : "y"), call(t, HOST, "{'action':'read','path':'memory/bob/l.md'}").get("text").getAsString());
            call(t, HOST, "{'action':'write','path':'memory/bob/l.md','text':'xy','readers':['owner'],'writers':['owner']}");
        }
        assertEquals(404, status(() -> call(t, OTHER, "{'action':'read','path':'memory/bob/l.md'}")));
    }

    /** Without the copy beside the text (kept before there was one), the metadata's own history says whose the file was. */
    @Test
    void aFileKeptBeforeTextsHadTheirMetadataStaysWhoseItWas() throws Exception {
        FileTree t = tree();
        long made = change(() -> call(t, HOST, "{'action':'write','path':'notes/w.md','text':'x','readers':['raid-host']}"));
        undo(t, made, HOST);
        try (var s = Files.list(root.resolve("config/files/notes/w.history/beside"))) {
            for (Path p : s.toList()) Files.delete(p);
        }
        assertEquals(403, status(() -> call(t, OTHER, "{'action':'write','path':'notes/w.md','text':'y'}")));
    }

    @Test
    void aGrantPutThereByHandIsAboutThePersonOfItsFolder() throws Exception {
        Path f = root.resolve("a/files/rights/grants/ann/x.json");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "{}");
        FileAccess.Who click = new FileAccess.Who(false, "companion-bob", "gm", "Bob", false, java.util.UUID.randomUUID(), true);
        assertEquals(403, status(() -> call(tree(), click, "{'action':'write','path':'rights/grants/ann/x.json','text':''}")));
        assertTrue(Files.exists(f));
    }

    /** As a removed private file: it is still private, and nobody else learns whom it is about. */
    @Test
    void aPrivateFileWhoseCreationWasUndoneStaysPrivate() throws Exception {
        FileTree t = tree();
        long made = change(() -> call(t, HOST, "{'action':'write','path':'notes/wolf.md','text':'x','readers':['raid-host'],'subject':'Ann'}"));
        undo(t, made, HOST);
        for (String more : new String[] {"", ",'subject':'Bob'"}) {
            RpcException e = assertThrows(RpcException.class, () -> call(t, BOB, "{'action':'write','path':'notes/wolf.md','text':'y'" + more + "}"));
            assertEquals(403, e.status());
            assertFalse((e.getMessage() + e.details()).contains("Ann"), e.getMessage());
        }
        for (String action : new String[] {"read", "history", "undo", "purge"}) {
            RpcException e = assertThrows(RpcException.class, () -> call(t, OTHER, "{'action':'" + action + "','path':'notes/wolf.md'}"));
            assertEquals(404, e.status(), action);
            assertFalse(e.getMessage().contains("Ann"), e.getMessage());
        }
        call(t, HOST, "{'action':'write','path':'notes/wolf.md','text':'y'}");
        assertEquals("Ann", call(t, HOST, "{'action':'read','path':'notes/wolf.md'}").get("subject").getAsString());
        assertEquals(404, status(() -> call(t, OTHER, "{'action':'read','path':'notes/wolf.md'}")));
    }

    /** An export carries the metadata of a removed file without a text: it is not for the text that is here. */
    @Test
    void anImportBringsMetadataOnlyWithItsText() throws Exception {
        FileTree a = new FileTree(root.resolve("o/config"), root.resolve("o/w"), "world").maxFiles(() -> 100);
        for (String text : new String[] {"old", ""}) call(a, HOST, "{'action':'write','path':'notes/quest.md','text':'" + text + "'}");
        Path zip = root.resolve("e.zip");
        Portable.export(root.resolve("o/config"), root.resolve("o/w"), "online", Set.of("gm"), zip);
        FileTree t = tree();
        call(t, HOST, "{'action':'write','path':'notes/quest.md','text':'x','readers':['raid-host']}");
        JsonObject done = Portable.importFrom(zip, root.resolve("config"), root.resolve("a"), "online", Set.of("gm"), t);
        assertFalse(done.get("imported").toString().contains("quest"), done.toString());
        assertEquals(404, status(() -> call(t, OTHER, "{'action':'read','path':'notes/quest.md'}")));
    }

    /** {@code memory/<person>/} is about that person also when nobody wrote it down. */
    @Test
    void aMindUndoesItsOwnChangeOfAPersonsFilePutThereByHand() throws Exception {
        byHand("memory/steve/likes.md", "Steve likes boats.");
        FileTree t = tree();
        long id = change(() -> call(t, HOST, "{'action':'write','path':'memory/steve/likes.md','text':'Trains.'}"));
        assertEquals(0, undo(t, id, HOST).getAsJsonArray("conflicts").size());
        assertEquals("Steve likes boats.", call(t, HOST, "{'action':'read','path':'memory/steve/likes.md'}").get("text").getAsString());
    }

    /** The journal keeps its newest change however old it is; the texts that change names stay, others of that age go. */
    @Test
    void theTextsOfAChangeTheJournalStillKeepsStay() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{'action':'write','path':'notes/a.md','text':'one'}");
        long id = change(() -> call(t, HOST, "{'action':'write','path':'notes/a.md','text':'two'}"));
        DocumentStore st = DocumentStore.at(root.resolve("config"));
        st.keep("files/notes/a.md", "named by no change", DocumentStore.sha("named by no change"));
        FileTime old = FileTime.fromMillis(System.currentTimeMillis() - journal.maxAge() - 86_400_000L);
        try (var s = Files.walk(root.resolve("config"))) {
            for (Path p : s.filter(p -> p.getParent().endsWith("texts")).toList()) Files.setLastModifiedTime(p, old);
        }
        assertNotNull(journal.describe(id));
        changes.cleanUp();
        assertEquals(null, st.kept("files/notes/a.md", DocumentStore.sha("named by no change")));
        JsonObject r = undo(t, id, HOST);
        assertEquals(0, r.getAsJsonArray("conflicts").size(), r.toString());
    }

    /** When the journal drops a change, the list of the documents it wrote goes with it; a kept change's stays. */
    @Test
    void theListOfADroppedChangeGoesWithIt() throws Exception {
        long dropped = change(() -> call(tree(), HOST, "{'action':'write','path':'notes/a.md','text':'one'}"));
        assertTrue(changes.has(dropped));
        journal.limits(Long.MAX_VALUE, 1);
        Thread.sleep(20);   // older than the 1 ms it may be
        long kept = change(() -> call(tree(), HOST, "{'action':'write','path':'notes/a.md','text':'two'}"));
        journal.written();
        assertFalse(changes.has(dropped));
        assertTrue(changes.has(kept));
    }

    /** Create, rewrite, open, undo each, redo: each step gives back the text and its readers together. */
    @Test
    void aWalkOfUndosAndARedo() throws Exception {
        FileTree t = tree();
        String p = "'path':'memory/steve/likes.md'";
        long c1 = change(() -> call(t, HOST, "{'action':'write'," + p + ",'text':'one','readers':['raid-host']}"));
        long c2 = change(() -> call(t, HOST, "{'action':'write'," + p + ",'text':'two','readers':['all']}"));
        long c3 = change(() -> { call(t, HOST, "{'action':'write'," + p + ",'text':'three'}"); call(t, HOST, "{'action':'write'," + p + ",'text':'four','writers':['raid-host']}"); });
        assertEquals(403, assertThrows(RpcException.class, () -> undo(t, c2, OTHER)).status());
        assertEquals(0, undo(t, c3, HOST).getAsJsonArray("conflicts").size());
        assertEquals("two", call(t, OTHER, "{'action':'read'," + p + "}").get("text").getAsString());
        assertEquals(0, undo(t, c2, HOST).getAsJsonArray("conflicts").size());
        assertThrows(RpcException.class, () -> call(t, OTHER, "{'action':'read'," + p + "}"));
        assertEquals("one", call(t, HOST, "{'action':'read'," + p + "}").get("text").getAsString());
        long last = c1;
        assertEquals(0, undo(t, last, HOST).getAsJsonArray("conflicts").size());
        assertThrows(RpcException.class, () -> call(t, HOST, "{'action':'read'," + p + "}"));
        long redo = Long.parseLong(Files.list(root.resolve("a/changes")).map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".files.json"))
                .map(n -> n.substring(0, n.indexOf('.'))).max(java.util.Comparator.comparingLong(Long::parseLong)).get());
        assertEquals(0, undo(t, redo, HOST).getAsJsonArray("conflicts").size());
        assertThrows(RpcException.class, () -> call(t, OTHER, "{'action':'read'," + p + "}"), "back as private");
        assertEquals("one", call(t, HOST, "{'action':'read'," + p + "}").get("text").getAsString());
    }

    /** What a step back replaced is kept for the change that made the step: undoing that brings it back. */
    @Test
    void anUndoneTextComesBackWithItsChange() throws Exception {
        FileTree t = tree();
        String p = "'path':'notes/a.md'";
        call(t, HOST, "{'action':'write'," + p + ",'text':'one'}");
        call(t, HOST, "{'action':'write'," + p + ",'text':'two'}");
        long back = change(() -> call(t, HOST, "{'action':'undo'," + p + "}"));
        assertEquals("one", call(t, HOST, "{'action':'read'," + p + "}").get("text").getAsString());
        assertEquals(0, undo(t, back, HOST).getAsJsonArray("conflicts").size());
        assertEquals("two", call(t, HOST, "{'action':'read'," + p + "}").get("text").getAsString());
        // The same for an owner's document, written outside any call.
        DocumentStore st = DocumentStore.at(root.resolve("config")).declare("policy.toml", false);
        st.write("policy.toml", "v1");
        st.write("policy.toml", "v2");
        st.undo("policy.toml");
        long own = journal.list(1).get(0).getAsJsonObject().get("id").getAsLong();
        assertEquals(0, changes.revert(own).getAsJsonArray("conflicts").size());
        assertEquals("v2", st.read("policy.toml"));
    }

    /** A file is read whole while it is written, undone, listed and cleaned up at once, and nothing waits for ever. */
    @Test
    void aFileIsReadWholeWhileItChanges() throws Exception {
        FileTree t = tree();
        for (int i = 0; i < 300; i++) {
            call(t, HOST, "{'action':'write','path':'notes/n" + i + ".md','text':'n'}");
            if (i % 2 == 0) call(t, HOST, "{'action':'write','path':'notes/n" + i + ".md','text':''}");
        }
        call(t, HOST, "{'action':'write','path':'q/quest.md','text':'open'}");
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var bad = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(5);
        Runnable reader = () -> { while (!stop.get()) try {
            JsonObject r = call(t, OTHER, "{'action':'read','path':'q/quest.md'}");
            if (r.get("text").getAsString().startsWith("closed")) bad.add(r.toString());
        } catch (RpcException e) { if (e.status() != 404) bad.add(e.toString()); } };
        pool.submit(reader); pool.submit(reader);
        pool.submit(() -> { while (!stop.get()) try { call(t, OTHER, "{'action':'list','path':''}"); } catch (Exception e) { bad.add("list " + e); } });
        pool.submit(() -> { while (!stop.get()) try { DocumentStore.forgetAll(System.currentTimeMillis() - 1000L * 3600, Set.of()); } catch (Exception e) { bad.add("forget " + e); } });
        pool.submit(() -> { int i = 0; while (!stop.get()) try { call(t, HOST, "{'action':'write','path':'x/new" + (i++ % 50) + ".md','text':'t" + i + "'}"); } catch (Exception e) { bad.add("write " + e); } });
        for (int i = 0; i < 60; i++) {
            int n = i;
            long id = change(() -> call(t, HOST, "{'action':'write','path':'q/quest.md','text':'closed" + n + "','readers':['raid-host']}"));
            JsonObject r = undo(t, id, HOST);
            if (r.getAsJsonArray("conflicts").size() > 0) bad.add(r.toString());
        }
        stop.set(true);
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS), "deadlock");
        assertTrue(bad.isEmpty(), bad.stream().limit(5).toList().toString());
    }

    /** Bytes of everything kept of the documents and the journal's pointers, but the files themselves. */
    private long kept() throws Exception {
        long sum = 0;
        for (String part : new String[] {"config", "a"}) {
            if (!Files.isDirectory(root.resolve(part))) continue;
            try (var s = Files.walk(root.resolve(part))) {
                for (Path f : s.filter(f -> Files.isRegularFile(f) && (f.toString().contains(".history") || f.toString().contains("changes"))).toList()) sum += Files.size(f);
            }
        }
        return sum;
    }

    /**
     * file append: a log grows line by line and only the lines are written, not the whole text again for each; one change's
     * lines go back in one undo, and earlier ones stay.
     */
    @Test
    void aFileGrowsWithoutBeingKeptAgainForEveryLine() throws Exception {
        FileTree t = tree();
        String first = "x".repeat(200_000) + "\n";
        change(() -> call(t, HOST, "{'action':'write','path':'games/a/log.jsonl','text':'" + first.replace("\n", "\\n") + "'}"));
        long before = kept();
        change(() -> { for (int i = 0; i < 40; i++) call(t, HOST, "{'action':'append','path':'games/a/log.jsonl','text':'line é " + i + "\\n'}"); });
        long id = change(() -> { for (int i = 0; i < 40; i++) call(t, HOST, "{'action':'append','path':'games/a/log.jsonl','text':'more " + i + "\\n'}"); });
        assertTrue(kept() - before < 100_000, "80 lines keep no copy of the text: " + (kept() - before) + " bytes");
        assertEquals(1, JsonParser.parseString(Files.readString(root.resolve("a/changes/" + id + ".files.json"))).getAsJsonArray().size(), "one step, not 40");
        assertEquals(0, undo(t, id, HOST).getAsJsonArray("conflicts").size());
        String text = call(t, HOST, "{'action':'read','path':'games/a/log.jsonl'}").get("text").getAsString();
        assertTrue(text.startsWith(first) && text.endsWith("line é 39\n") && !text.contains("more"), text.substring(200_000));
    }

    /** Lines added since stay: an undo of the earlier ones is a conflict, as after any later write. */
    @Test
    void anUndoOfAddedLinesNeverTakesLaterOnes() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{'action':'write','path':'notes/log.md','text':'a\\n'}");
        long mine = change(() -> call(t, HOST, "{'action':'append','path':'notes/log.md','text':'b\\n'}"));
        long theirs = change(() -> call(t, HOST, "{'action':'append','path':'notes/log.md','text':'c\\n'}"));
        JsonObject r = undo(t, mine, HOST);
        assertTrue(r.getAsJsonArray("conflicts").get(0).getAsString().contains("changed since"), r.toString());
        assertEquals(0, undo(t, theirs, HOST).getAsJsonArray("conflicts").size());
        assertEquals(0, undo(t, mine, HOST).getAsJsonArray("conflicts").size());
        assertEquals("a\n", call(t, HOST, "{'action':'read','path':'notes/log.md'}").get("text").getAsString());
    }

    /** A change that writes and adds, in turns, goes back whole; so does its undo. */
    @Test
    void aChangeThatWritesAndAddsGoesBackWhole() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{'action':'write','path':'notes/m.md','text':'start'}");
        long id = change(() -> {
            call(t, HOST, "{'action':'append','path':'notes/m.md','text':' 1'}");
            call(t, HOST, "{'action':'append','path':'notes/m.md','text':' 2','readers':['raid-host']}");
            call(t, HOST, "{'action':'append','path':'notes/m.md','text':' 3'}");
            call(t, HOST, "{'action':'write','path':'notes/m.md','text':'other'}");
            call(t, HOST, "{'action':'append','path':'notes/m.md','text':' 4'}");
        });
        long[] redo = new long[1];
        redo[0] = change(() -> assertEquals(0, t.whole(() -> changes.revert(id)).getAsJsonArray("conflicts").size()));
        assertEquals("start", call(t, OTHER, "{'action':'read','path':'notes/m.md'}").get("text").getAsString(), "and its readers");
        assertEquals(0, undo(t, redo[0], HOST).getAsJsonArray("conflicts").size());
        assertEquals("other 4", call(t, HOST, "{'action':'read','path':'notes/m.md'}").get("text").getAsString());
        assertEquals(404, status(() -> call(t, OTHER, "{'action':'read','path':'notes/m.md'}")), "private again");
    }

    /** A purge leaves nothing of a file that grew, whole or in part. */
    @Test
    void aPurgeOfAGrownFileLeavesNothing() throws Exception {
        FileTree t = tree();
        long id = change(() -> { for (String w : new String[] {"one", "two", "three"}) call(t, HOST, "{'action':'append','path':'memory/bob/said.md','text':'" + w + "\\n'}"); });
        call(t, BOB, "{'action':'purge','path':'memory/bob/said.md'}");
        assertTrue(!Files.exists(root.resolve("config/files/memory/bob/said.history")) && !Files.exists(root.resolve("config/files/memory/bob/said.md")));
        assertEquals(0, t.whole(() -> changes.revert(id)).getAsJsonArray("restored").size());
        assertEquals(404, status(() -> call(t, BOB, "{'action':'read','path':'memory/bob/said.md'}")));
    }
}
