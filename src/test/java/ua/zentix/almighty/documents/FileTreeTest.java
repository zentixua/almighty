package ua.zentix.almighty.documents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The file tree's promises (the {@code file} tool's description, S6): versions and compare-and-set, readers hide a file
 * from everyone outside them (a mind included; list and search never show its name), the subject and the owner purge it
 * with every text kept of it, history and undo walk back one version, skills carry their front matter, the manual is
 * read-only, and every change is announced on {@code file/<path>}.
 */
class FileTreeTest {
    @TempDir
    Path root;

    private static final FileAccess.Who HOST = new FileAccess.Who(false, "raid-host", "gm", null, false);
    private static final FileAccess.Who OTHER = new FileAccess.Who(false, "companion-bob", "gm", null, false);
    private static final FileAccess.Who BOB = new FileAccess.Who(false, "companion-bob", "gm", "Bob", false);
    private static final FileAccess.Who OWNER = new FileAccess.Who(false, "companion-ann", "gm", "Ann", true);

    private FileTree tree() {
        return new FileTree(root.resolve("config"), root, "world").maxFiles(() -> 100);
    }

    /** The same server on a map of its own: {@code config/almighty} shared, the world's folder not. */
    private FileTree on(String map) {
        return new FileTree(root.resolve("config"), root.resolve(map), "world").maxFiles(() -> 100);
    }

    private static String quoted(String s) {
        return new com.google.gson.JsonPrimitive(s).toString();
    }

    private static JsonObject write(FileTree t, FileAccess.Who who, String path, String text) throws RpcException {
        return call(t, who, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":" + quoted(text) + "}");
    }

    private static JsonObject act(FileTree t, FileAccess.Who who, String action, String path) throws RpcException {
        return call(t, who, "{\"action\":\"" + action + "\",\"path\":\"" + path + "\"}");
    }

    /**
     * file: "notes/, skills/, memory/ and any other folder are the server's and outlive a world; games/ and world/ go
     * with theirs"; a file last written in another world (both maps are named "world") says so until it is written here.
     */
    @Test
    void whatIsNotAboutAWorldOutlivesItAndSaysWhereItWasWritten() throws Exception {
        FileTree old = on("old"), next = on("next");
        String skill = "---\nname: raid\ndescription: a raid\n---\n1. Start.";
        for (String p : List.of("skills/raid.md", "notes/house.md", "memory/bob/likes.md", "plans/big.md")) write(old, HOST, p, p.startsWith("skills/") ? skill : "At 10 64 10.");
        for (String p : List.of("games/raid/state.json", "world/farm.md")) write(old, HOST, p, "At 10 64 10.");
        assertFalse(act(old, HOST, "read", "notes/house.md").has("world"), "nothing to say in its own world");
        assertEquals(6, act(old, HOST, "list", "").getAsJsonArray("files").size(), "one list over both homes");

        for (String p : List.of("skills/raid.md", "notes/house.md", "memory/bob/likes.md", "plans/big.md")) {
            JsonObject r = act(next, OTHER, "read", p);
            assertTrue(r.get("note").getAsString().contains("another world") && r.get("world").getAsString().startsWith("world ("), r.toString());
        }
        for (String p : List.of("games/raid/state.json", "world/farm.md")) assertEquals(404, refused(next, HOST, "{\"action\":\"read\",\"path\":\"" + p + "\"}").status(), p);
        JsonObject listed = act(next, HOST, "list", "");
        assertEquals(4, listed.getAsJsonArray("files").size(), listed.toString());
        assertTrue(listed.getAsJsonArray("files").get(0).getAsJsonObject().has("world"), listed.toString());
        JsonObject hit = call(next, HOST, "{\"action\":\"search\",\"query\":\"10 64\",\"path\":\"notes/\"}").getAsJsonArray("files").get(0).getAsJsonObject();
        assertTrue(hit.has("world"), "a found line with coordinates says it too: " + hit);

        write(next, HOST, "notes/house.md", "At 50 64 50.");
        assertFalse(act(next, HOST, "read", "notes/house.md").has("world"), "written here now");
        assertTrue(act(old, HOST, "read", "notes/house.md").has("world"), "and the old map hears of the new one");
        write(next, HOST, "notes/house.md", "At 60 64 60.");
        act(next, HOST, "undo", "notes/house.md");
        assertFalse(act(next, HOST, "read", "notes/house.md").has("world"), "one step back: still this map's text");
        act(next, HOST, "undo", "notes/house.md");
        JsonObject back = act(next, HOST, "read", "notes/house.md");
        assertEquals("At 10 64 10.", back.get("text").getAsString());
        assertTrue(back.has("world"), "two steps back: the old map's text again, and it says so: " + back);

        call(next, HOST, "{\"action\":\"write\",\"path\":\"plans/big.md\",\"text\":\"At 10 64 10.\",\"readers\":[\"all\"]}");
        assertTrue(act(next, HOST, "read", "plans/big.md").has("world"), "other readers, the same words: still the old map's");
    }

    /** file: "readers ... make a file private": an earlier text is put back, and its version named, only for who could read it then. */
    @Test
    void anEarlierTextKeepsTheReadersItHad() throws Exception {
        FileTree t = on("old"), next = on("next");
        String path = "notes/quest.md", undo = "{\"action\":\"undo\",\"path\":\"" + path + "\"}";
        call(t, HOST, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"one\",\"readers\":[\"raid-host\"]}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"two\",\"readers\":[\"all\"]}");
        write(t, HOST, path, "three");
        String seen = act(next, OTHER, "history", path).toString();
        assertTrue(seen.contains(FileTree.version("two")) && !seen.contains(FileTree.version("one")), seen);
        call(next, OTHER, undo);
        assertEquals("two", act(next, OTHER, "read", path).get("text").getAsString(), "back to a text it could read");
        assertEquals(403, refused(next, OTHER, undo).status());
        assertEquals("two", act(next, OTHER, "read", path).get("text").getAsString());
        call(next, HOST, undo);
        assertEquals("one", act(next, HOST, "read", path).get("text").getAsString(), "its reader of then puts it back");
    }

    /** file: "subject: ... (they may read and purge it)": whose file it is does not change without them. */
    @Test
    void whomAFileIsAboutIsChangedByThemOrTheOwner() throws Exception {
        FileTree t = tree();
        write(t, HOST, "memory/ann/likes.md", "Ann likes boats.");
        String about = "{\"action\":\"write\",\"path\":\"memory/ann/likes.md\",\"text\":\"Boats.\",\"subject\":\"%s\"}";
        for (String subject : List.of("Bob", "")) assertEquals(403, refused(t, BOB, about.formatted(subject)).status(), subject);
        call(t, BOB, about.formatted("Ann"));
        call(t, OWNER, about.formatted("Bob"));
        assertEquals("purged", act(t, BOB, "purge", "memory/ann/likes.md").get("done").getAsString());
        write(t, HOST, "notes/raid.md", "The raid.");
        String mine = "{\"action\":\"write\",\"path\":\"notes/raid.md\",\"text\":\"The raid.\",\"subject\":\"Bob\"}";
        assertEquals(403, refused(t, BOB, mine).status());
        call(t, HOST, mine);
    }

    /** "An unreadable file is 404 like a missing one": for a purge as well. */
    @Test
    void aPurgeOfAFileOneCannotReadAnswersLikeAMissingOne() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"write\",\"path\":\"notes/wolf.md\",\"text\":\"x\",\"readers\":[\"raid-host\"],\"subject\":\"Ann\"}");
        RpcException there = refused(t, OTHER, "{\"action\":\"purge\",\"path\":\"notes/wolf.md\"}");
        RpcException none = refused(t, OTHER, "{\"action\":\"purge\",\"path\":\"notes/none.md\"}");
        assertEquals(404, there.status());
        assertEquals(none.getMessage().replace("none", "wolf"), there.getMessage());
    }

    /** Memory page: "a removed file keeps its versions until it is erased, and its subject finds it in a list". */
    @Test
    void aRemovedFileAboutAPersonIsListedToWhoMayPurgeIt() throws Exception {
        FileTree t = tree();
        write(t, HOST, "memory/bob/likes.md", "Boats.");
        write(t, HOST, "memory/bob/likes.md", "");
        write(t, HOST, "notes/old.md", "Old.");
        write(t, HOST, "notes/old.md", "");
        // As an undo of its change leaves a file: no text and no metadata.
        write(t, HOST, "memory/bob/fear.md", "Spiders.");
        DocumentStore st = DocumentStore.at(root.resolve("config"));
        st.write("files/memory/bob/fear.md", "");
        st.write("files.meta/memory/bob/fear.md.json", "");
        for (FileAccess.Who who : List.of(BOB, OWNER)) {
            var files = act(t, who, "list", "").getAsJsonArray("files");
            assertEquals(2, files.size(), files.toString());
            for (var f : files) assertTrue(f.getAsJsonObject().get("path").getAsString().startsWith("memory/bob/") && f.getAsJsonObject().has("removed"), files.toString());
        }
        assertEquals(2, act(t, BOB, "list", "memory/bob/").getAsJsonArray("files").size());
        assertEquals(0, act(t, OTHER, "list", "").getAsJsonArray("files").size());
        for (String f : List.of("likes", "fear")) assertEquals("purged", act(t, BOB, "purge", "memory/bob/" + f + ".md").get("done").getAsString());
        assertEquals(0, act(t, BOB, "list", "").getAsJsonArray("files").size());
    }

    /** Updating page: files left in a world's folder are told, and an erase never answers as if nothing were kept. */
    @Test
    void filesLeftInTheWorldsFolderAreTold() throws Exception {
        assertEquals(null, tree().unmoved());
        Files.createDirectories(root.resolve("old/files/world"));
        Files.writeString(root.resolve("old/files/world/farm.md"), "At 10 64 10.");
        assertEquals(null, on("old").unmoved(), "a world's own files stay there");
        Files.createDirectories(root.resolve("old/files/memory/bob"));
        Files.writeString(root.resolve("old/files/memory/bob/likes.md"), "Boats.");
        FileTree t = on("old");
        RpcException e = refused(t, BOB, "{\"action\":\"purge\",\"path\":\"memory/bob/likes.md\"}");
        assertEquals(409, e.status());
        assertTrue(e.getMessage().contains("nothing erased"), e.getMessage());
        assertTrue(act(t, BOB, "list", "memory/bob/").has("note"));
        write(t, HOST, "memory/bob/likes.md", "Trains.");
        assertTrue(act(t, BOB, "purge", "memory/bob/likes.md").has("note"), "the new one is gone, the old one still lies there");
    }

    /** The world of a text put back is that text's, however fast the writes came (entries within one millisecond). */
    @Test
    void anUndoNamesTheRightWorldAfterFastWrites() throws Exception {
        FileTree old = on("old"), next = on("next");
        for (int i = 0; i < 40; i++) {
            String p = "notes/fast" + i + ".md";
            write(old, HOST, p, "one");
            write(next, HOST, p, "two");
            write(next, HOST, p, "three");
            act(next, HOST, "undo", p);
            assertFalse(act(next, HOST, "read", p).has("world"), "two was written here");
            act(next, HOST, "undo", p);
            assertTrue(act(next, HOST, "read", p).has("world"), "one was written on the old map");
        }
    }

    /** An undo takes back a text, never who may read it: only the text's world comes back with it. */
    @Test
    void anUndoAcrossWorldsKeepsTheReadersOfNow() throws Exception {
        write(on("old"), HOST, "memory/bob/fear.md", "Spiders.");
        FileTree next = on("next");
        call(next, HOST, "{\"action\":\"write\",\"path\":\"memory/bob/fear.md\",\"text\":\"Heights.\",\"readers\":[\"" + HOST.mind() + "\"]}");
        act(next, HOST, "undo", "memory/bob/fear.md");
        assertTrue(act(next, HOST, "read", "memory/bob/fear.md").has("world"));
        assertEquals(404, refused(next, OTHER, "{\"action\":\"read\",\"path\":\"memory/bob/fear.md\"}").status(), "still private");
    }

    /** Privacy page: "one request, on any map, erases it everywhere": nothing of a purged text is left under the server's folder or any world's. */
    @Test
    void aPurgeOnAnyMapLeavesNoTextAnywhere() throws Exception {
        write(on("old"), HOST, "memory/bob/secret.md", "zebra one");
        write(on("old"), HOST, "memory/bob/secret.md", "zebra two");
        act(on("old"), HOST, "undo", "memory/bob/secret.md");
        act(on("next"), BOB, "purge", "memory/bob/secret.md");
        try (var all = java.nio.file.Files.walk(root)) {
            for (Path p : all.filter(java.nio.file.Files::isRegularFile).toList()) {
                assertFalse(java.nio.file.Files.readString(p).contains("zebra") || p.toString().contains("secret"), p.toString());
            }
        }
    }

    private static JsonObject call(FileTree t, FileAccess.Who who, String json) throws RpcException {
        try {
            return t.call(new Args(JsonParser.parseString(json).getAsJsonObject(), Caller.INTERNAL), who).join().getAsJsonObject();
        } catch (CompletionException e) {
            throw (RpcException) e.getCause();
        }
    }

    private static RpcException refused(FileTree t, FileAccess.Who who, String json) {
        return assertThrows(RpcException.class, () -> call(t, who, json));
    }

    @Test
    void aWriteWithAStaleBaseIsAConflictWithTheCurrentText() throws Exception {
        FileTree t = tree();
        JsonObject one = call(t, HOST, "{\"action\":\"write\",\"path\":\"games/raid/state.json\",\"text\":\"{\\\"round\\\":1}\",\"base\":\"new\"}");
        String v1 = one.get("version").getAsString();
        assertEquals(FileTree.version("{\"round\":1}"), v1);
        assertEquals(409, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"games/raid/state.json\",\"text\":\"x\",\"base\":\"new\"}").status(),
                "new: only while it does not exist");
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"games/raid/state.json\",\"text\":\"{\\\"round\\\":2}\",\"base\":\"" + v1 + "\"}");
        RpcException late = refused(t, HOST, "{\"action\":\"write\",\"path\":\"games/raid/state.json\",\"text\":\"{\\\"round\\\":9}\",\"base\":\"" + v1 + "\"}");
        assertEquals(409, late.status(), "two minds never overwrite each other");
        assertEquals("{\"round\":2}", late.details().get("text").getAsString(), "the conflict carries the current text");
        assertEquals(FileTree.version("{\"round\":2}"), late.details().get("version").getAsString());
        assertEquals("{\"round\":2}", call(t, HOST, "{\"action\":\"read\",\"path\":\"games/raid/state.json\"}").get("text").getAsString(),
                "nothing was written");
    }

    /** An error that long reaches the model without its middle, and a merge from it would lose the rest of the file. */
    @Test
    void aConflictOnALongTextSaysToReadItAgain() throws Exception {
        FileTree t = tree();
        String v1 = call(t, HOST, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"one\"}").get("version").getAsString();
        String longer = "line \\n".repeat(FileTree.MAX_CONFLICT_TEXT / 5);
        String v2 = call(t, OTHER, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"" + longer + "\"}").get("version").getAsString();
        RpcException late = refused(t, HOST, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"two\",\"base\":\"" + v1 + "\"}");
        assertEquals(409, late.status());
        assertFalse(late.details().has("text"));
        assertEquals(v2, late.details().get("version").getAsString());
        assertTrue(late.getMessage().contains("read the file again"), late.getMessage());
        assertEquals("e \nline", call(t, HOST, "{\"action\":\"read\",\"path\":\"games/a.md\",\"offset\":3}").get("text").getAsString().substring(0, 7));
    }

    @Test
    void readersHideAFileFromEveryoneElseEvenItsName() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/raid/roles/bob.md\",\"text\":\"Bob is the traitor.\",\"readers\":[\"raid-host\"]}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/raid/rules.md\",\"text\":\"Raid rules: the traitor wins alone.\"}");
        assertEquals(404, refused(t, OTHER, "{\"action\":\"read\",\"path\":\"games/raid/roles/bob.md\"}").status(), "a mind outside readers");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"games/raid/roles/bob.md\",\"text\":\"mine\"}").status());
        assertEquals(404, refused(t, OTHER, "{\"action\":\"history\",\"path\":\"games/raid/roles/bob.md\"}").status());
        String listed = call(t, OTHER, "{\"action\":\"list\",\"path\":\"games/\"}").toString();
        assertTrue(listed.contains("games/raid/rules.md") && !listed.contains("roles/bob"), "list never names it: " + listed);
        String found = call(t, OTHER, "{\"action\":\"search\",\"query\":\"traitor\"}").toString();
        assertTrue(found.contains("rules.md") && !found.contains("bob.md"), "search never names it: " + found);
        assertTrue(call(t, HOST, "{\"action\":\"read\",\"path\":\"games/raid/roles/bob.md\"}").get("text").getAsString().contains("traitor"),
                "its reader reads it");
        assertTrue(call(t, HOST, "{\"action\":\"list\",\"path\":\"games/\"}").toString().contains("roles/bob.md"));
        // A person named in readers lets the mind serving them (for) in; the owner keyword is the owner's.
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/raid/roles/bob.md\",\"text\":\"Bob is the traitor.\",\"readers\":[\"raid-host\",\"bob\"]}");
        assertEquals("Bob is the traitor.", call(t, BOB, "{\"action\":\"read\",\"path\":\"games/raid/roles/bob.md\"}").get("text").getAsString());
        assertEquals(404, refused(t, OTHER, "{\"action\":\"read\",\"path\":\"games/raid/roles/bob.md\"}").status(), "the same mind without that person");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"world/vault.md\",\"text\":\"The vault is at 0 0 0.\",\"readers\":[\"owner\"]}");
        assertTrue(call(t, OWNER, "{\"action\":\"read\",\"path\":\"world/vault.md\"}").has("text"));
        assertEquals(404, refused(t, BOB, "{\"action\":\"read\",\"path\":\"world/vault.md\"}").status());
        // A mind's drop (file:<path>) hides a path beyond its readers.
        t.hide((who, path) -> "raid-host".equals(who.mind()) && path.startsWith("games/raid/roles/"));
        assertEquals(404, refused(t, HOST, "{\"action\":\"read\",\"path\":\"games/raid/roles/bob.md\"}").status(), "dropped: hidden from its own reader");
        // A drop of an owner's table hides this world's own copy of it, before its writer is asked.
        t.hide((who, path) -> path.equals("norms.md"));
        assertTrue(refused(t, HOST, "{\"action\":\"read\",\"path\":\"world/norms.md\"}").getMessage().contains("No file"));
        assertFalse(refused(t, HOST, "{\"action\":\"read\",\"path\":\"world/world.toml\"}").getMessage().contains("No file"), "another table is not hidden");
    }

    @Test
    void writersMustBeReadersAndTheCreatorKeepsBoth() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/score.json\",\"text\":\"0\",\"writers\":[\"raid-host\"]}");
        assertEquals("0", call(t, OTHER, "{\"action\":\"read\",\"path\":\"games/score.json\"}").get("text").getAsString(), "readers unset: all read");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"games/score.json\",\"text\":\"99\"}").status(), "only its writers write");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"undo\",\"path\":\"games/score.json\"}").status());
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/score.json\",\"text\":\"1\",\"readers\":[\"nobody\"]}");
        assertEquals("1", call(t, HOST, "{\"action\":\"read\",\"path\":\"games/score.json\"}").get("text").getAsString(), "its creator still reads it");
    }

    @Test
    void theSubjectAndTheOwnerPurgeAFileWithEveryTextKeptOfIt() throws Exception {
        FileTree t = tree();
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"memory/bob/likes.md\",\"text\":\"Bob likes boats.\"}");
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"memory/bob/likes.md\",\"text\":\"Bob likes boats and bridges.\"}");
        assertEquals("bob", call(t, OTHER, "{\"action\":\"read\",\"path\":\"memory/bob/likes.md\"}").get("subject").getAsString(),
                "memory/<person>/ is about that person unless said otherwise");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"purge\",\"path\":\"memory/bob/likes.md\"}").status(), "a mind alone does not purge");
        assertEquals("purged", call(t, BOB, "{\"action\":\"purge\",\"path\":\"memory/bob/likes.md\"}").get("done").getAsString(), "for its subject");
        assertFalse(Files.exists(root.resolve("files/memory/bob/likes.md")));
        assertFalse(Files.exists(root.resolve("files/memory/bob/likes.history")), "no history left");
        assertFalse(Files.exists(root.resolve("files.meta/memory/bob/likes.md.json")), "no metadata left");
        assertEquals(404, refused(t, BOB, "{\"action\":\"history\",\"path\":\"memory/bob/likes.md\"}").status());
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"games/old.md\",\"text\":\"old\"}");
        assertEquals("purged", call(t, OWNER, "{\"action\":\"purge\",\"path\":\"games/old.md\"}").get("done").getAsString(), "the owner purges anything");
    }

    @Test
    void historyAndUndoWalkBackOneVersion() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"write\",\"path\":\"notes/farm.md\",\"text\":\"The farm is at 10 64 10.\"}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"notes/farm.md\",\"text\":\"The farm moved to 50 64 50.\"}");
        JsonObject h = call(t, HOST, "{\"action\":\"history\",\"path\":\"notes/farm.md\"}");
        assertEquals(FileTree.version("The farm moved to 50 64 50."), h.get("version").getAsString());
        assertEquals(FileTree.version("The farm is at 10 64 10."), h.getAsJsonArray("earlier").get(0).getAsJsonObject().get("version").getAsString());
        JsonObject u = call(t, HOST, "{\"action\":\"undo\",\"path\":\"notes/farm.md\"}");
        assertEquals(FileTree.version("The farm is at 10 64 10."), u.get("version").getAsString());
        assertEquals("The farm is at 10 64 10.", call(t, HOST, "{\"action\":\"read\",\"path\":\"notes/farm.md\"}").get("text").getAsString());
        // An empty text removes the file; its history brings it back.
        assertEquals("removed", call(t, HOST, "{\"action\":\"write\",\"path\":\"notes/farm.md\",\"text\":\"\"}").get("done").getAsString());
        assertEquals(404, refused(t, HOST, "{\"action\":\"read\",\"path\":\"notes/farm.md\"}").status());
        call(t, HOST, "{\"action\":\"undo\",\"path\":\"notes/farm.md\"}");
        assertEquals("The farm is at 10 64 10.", call(t, HOST, "{\"action\":\"read\",\"path\":\"notes/farm.md\"}").get("text").getAsString());
    }

    @Test
    void aSkillCarriesItsFrontMatterAndIsFoundBySearch() throws Exception {
        FileTree t = tree();
        assertEquals(400, refused(t, HOST, "{\"action\":\"write\",\"path\":\"skills/raid.md\",\"text\":\"Just steps.\"}").status());
        call(t, HOST, "{\"action\":\"write\",\"path\":\"skills/raid.md\",\"text\":\"---\\nname: raid\\ndescription: A traitor raid for 4 to 8 players\\n"
                + "parameters: players, arena\\n---\\n1. Pick a traitor.\"}");
        JsonObject found = call(t, OTHER, "{\"action\":\"search\",\"query\":\"traitor raid\"}");
        assertEquals("skills/raid.md", found.getAsJsonArray("files").get(0).getAsJsonObject().get("path").getAsString());
        JsonObject listed = call(t, OTHER, "{\"action\":\"list\",\"path\":\"skills/\"}");
        assertEquals("A traitor raid for 4 to 8 players", listed.getAsJsonArray("files").get(0).getAsJsonObject().get("first").getAsString(),
                "a list shows each file's description");
    }

    @Test
    void theManualIsReadOnlyAndListedBesideTheTree() throws Exception {
        FileTree t = tree().manual(() -> List.of(
                new FileTree.Manual("notes/almighty/building.md", "---\ndescription: How to build\n---\nUse build."),
                new FileTree.Manual("notes/create/trains.md", "Trains: the Create mod's.")));
        assertEquals("Use build.", call(t, OTHER, "{\"action\":\"read\",\"path\":\"notes/almighty/building.md\"}").get("text").getAsString()
                .substring("---\ndescription: How to build\n---\n".length()));
        call(t, OTHER, "{\"action\":\"list\",\"path\":\"notes/\"}");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"notes/almighty/building.md\",\"text\":\"x\"}").status());
        assertEquals(403, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"notes/almighty/new.md\",\"text\":\"x\"}").status());
        assertEquals(403, refused(t, OTHER, "{\"action\":\"write\",\"path\":\"notes/create/trains.md\",\"text\":\"x\"}").status());
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"notes/portals.md\",\"text\":\"Portals: link them in pairs.\"}");
        String listed = call(t, OTHER, "{\"action\":\"list\",\"path\":\"notes/\"}").toString();
        assertTrue(listed.contains("notes/almighty/building.md") && listed.contains("notes/create/trains.md") && listed.contains("notes/portals.md"), listed);
        assertTrue(call(t, OTHER, "{\"action\":\"search\",\"query\":\"build\"}").toString().contains("notes/almighty/building.md"));
    }

    @Test
    void pathsStayInsideTheTree() {
        for (String bad : List.of("../x.md", "a/../../x", "a//b", "con", "x/nul.md", "a/b.history/c", ".hidden", "a/" + "b/".repeat(8) + "c", ""))
            assertThrows(RpcException.class, () -> FileTree.clean(bad, false), bad);
        assertThrows(RpcException.class, () -> FileTree.clean("games/", false), "a folder is not a file");
    }

    /**
     * {@code plan} and {@code plan.txt} would share one history folder (a bare name is {@code .txt} to the
     * store), so one's undo or purge would reach the other's text. A file needs an extension; twins by extension
     * ({@code plan.md}, {@code plan.json}) keep their own history and purge leaves the other whole.
     */
    @Test
    void aFileNeedsAnExtensionSoTwinsNeverShareAHistory() throws Exception {
        FileTree t = tree();
        assertEquals(400, refused(t, HOST, "{\"action\":\"write\",\"path\":\"games/plan\",\"text\":\"x\"}").status());
        assertEquals(400, refused(t, HOST, "{\"action\":\"read\",\"path\":\"games/plan.\"}").status());
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/plan.txt\",\"text\":\"secret one\",\"readers\":[\"raid-host\"]}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/plan.txt\",\"text\":\"secret two\"}");
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"games/plan.md\",\"text\":\"open one\"}");
        call(t, OTHER, "{\"action\":\"write\",\"path\":\"games/plan.md\",\"text\":\"open two\"}");
        assertFalse(call(t, OTHER, "{\"action\":\"history\",\"path\":\"games/plan.md\"}").toString().contains("secret"), "plan.md's history is its own");
        call(t, OWNER, "{\"action\":\"purge\",\"path\":\"games/plan.txt\"}");
        call(t, OTHER, "{\"action\":\"undo\",\"path\":\"games/plan.md\"}");
        assertEquals("open one", call(t, OTHER, "{\"action\":\"read\",\"path\":\"games/plan.md\"}").get("text").getAsString(), "its twin's purge left it whole");
    }

    @Test
    void pathsAreLowercaseAndTablesGoToTheirOwnWriter() throws RpcException {
        assertEquals("memory/steve/likes.md", FileTree.clean("/Memory/Steve/likes.md", false));
        assertEquals("games/", FileTree.clean("games/", true));
        // Any file a pack may hold can be read; the pack's own name is a tree path as ever.
        for (String key : List.of("data/a/function/aux.mcfunction", "data/a/function/" + "n".repeat(100) + ".mcfunction", "data/a/function/a/b/c/d/e/f/g.mcfunction")) {
            assertEquals("datapacks/arena/" + key, FileTree.clean("datapacks/arena/" + key, false));
        }
        assertThrows(RpcException.class, () -> FileTree.clean("datapacks/../policy.toml", false));
        assertThrows(RpcException.class, () -> FileTree.clean("datapacks/arena/" + "n".repeat(400), false));
        for (String table : List.of("policy.toml", "settings.toml", "norms.md", "world.toml", "world/norms.md", "world/world.toml", "rights/x.json",
                "effects/x.json", "profiles/x.toml", "scripts/x.groovy", "roles/gm.md", "datapacks/arena")) {
            assertTrue(FileTree.table(table), table);
        }
        for (String file : List.of("notes/x.md", "memory/a/b.md", "games/x/state.json", "skills/x.md", "world/spawn.md", "norms.md.bak", "rights/grants/alex/a.json")) {
            assertFalse(FileTree.table(file), file);
        }
    }

    @Test
    void everyChangeIsAnnouncedWithItsReaders() throws Exception {
        List<String> heard = new ArrayList<>();
        FileTree t = tree().listen((path, action, version, by, meta) ->
                heard.add(action + " " + path + " " + by.principal() + (meta != null && meta.restricted() ? " " + meta.readers().stream().map(FileAccess.Name::name).toList() : "")));
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"one\",\"readers\":[\"raid-host\"]}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"one\"}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/a.md\",\"text\":\"two\"}");
        call(t, HOST, "{\"action\":\"undo\",\"path\":\"games/a.md\"}");
        assertEquals(403, refused(t, HOST, "{\"action\":\"purge\",\"path\":\"games/a.md\"}").status(), "its creator is not its subject");
        call(t, OWNER, "{\"action\":\"purge\",\"path\":\"games/a.md\"}");
        assertEquals(List.of("write games/a.md mind:raid-host [raid-host]", "write games/a.md mind:raid-host [raid-host]",
                "undo games/a.md mind:raid-host [raid-host]", "purge games/a.md mind:companion-ann [raid-host]"), heard, "an unchanged write is not news");
    }

    @Test
    void theOwnersCountBoundsTheTree() throws Exception {
        FileTree t = new FileTree(root.resolve("config"), root, "world").maxFiles(() -> 2);
        call(t, HOST, "{\"action\":\"write\",\"path\":\"a.md\",\"text\":\"a\"}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"b.md\",\"text\":\"b\"}");
        assertEquals(429, refused(t, HOST, "{\"action\":\"write\",\"path\":\"c.md\",\"text\":\"c\"}").status());
        call(t, HOST, "{\"action\":\"write\",\"path\":\"a.md\",\"text\":\"a2\"}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"b.md\",\"text\":\"\"}");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"c.md\",\"text\":\"c\"}");
        assertEquals(429, refused(t, HOST, "{\"action\":\"write\",\"path\":\"d.md\",\"text\":\"d\"}").status(), "a removed file made room for one");
        call(t, HOST, "{\"action\":\"write\",\"path\":\"c.md\",\"text\":\"\"}");
        call(t, HOST, "{\"action\":\"undo\",\"path\":\"b.md\"}");
        assertEquals(429, refused(t, HOST, "{\"action\":\"write\",\"path\":\"d.md\",\"text\":\"d\"}").status(), "a file an undo brought back counts");
    }

    /**
     * Game 07.12 (C): search covers everything list shows the reader, the owner's tables included, so "search, else
     * list" never answers a false "nowhere"; a table the reader may not read (its own rows, or a mind's {@code file:}
     * drop) gives no hit; the root list names the tables.
     */
    @Test
    void searchFindsKeysInTheOwnersTablesTheReaderMayRead() throws Exception {
        java.util.Map<String, String> texts = java.util.Map.of(
                "settings.toml", "[voice]\nplayer_minutes_per_hour = 10\n",
                "policy.toml", "preset = \"friends\"\n[quotas]\n",
                "rights/secret.json", "{\"voice\": \"owner\"}",
                "effects/huge.json", "{\"voice\": \"" + "x".repeat(FileTree.MAX_BYTES) + "\"}");
        FileTree t = tree().tables(new FileTree.Tables() {
            @Override
            public JsonObject call(Args a) throws RpcException {
                String action = a.string("action");
                JsonObject out = new JsonObject();
                if (action.equals("list")) {
                    com.google.gson.JsonArray files = new com.google.gson.JsonArray();
                    for (String p : List.of("settings.toml", "policy.toml", "rights/secret.json", "effects/huge.json", "datapacks/arena")) {
                        JsonObject f = new JsonObject();
                        f.addProperty("path", p);
                        files.add(f);
                    }
                    out.add("files", files);
                    return out;
                }
                String path = a.string("path");
                if (path.startsWith("datapacks/")) throw new AssertionError("a search never reads a GM datapack (it classifies the pack)");
                if (path.startsWith("rights/")) throw new RpcException(403, "policy", "the owner's");
                out.addProperty("text", texts.get(path));
                return out;
            }

            @Override
            public FileTree.StoredAt stored(String path) {
                return null;
            }
        });
        JsonObject found = call(t, OTHER, "{\"action\":\"search\",\"query\":\"voice\"}");
        String hits = found.toString();
        assertTrue(hits.contains("settings.toml") && hits.contains("\"line\":\"[voice]\""), "the table and its first matching line: " + hits);
        assertTrue(call(t, OTHER, "{\"action\":\"search\",\"query\":\"minutes\"}").toString().contains("player_minutes_per_hour = 10"), "a key by its name");
        assertFalse(hits.contains("rights/secret.json"), "a table its rows refuse this reader: no hit");
        assertFalse(hits.contains("effects/huge.json"), "a table past the size bound is not read on the bridge thread");
        assertTrue(call(t, OTHER, "{\"action\":\"search\",\"path\":\"settings.toml\",\"query\":\"minutes\"}").toString()
                .contains("player_minutes_per_hour"), "a search of one table searches that table");
        assertFalse(call(t, OTHER, "{\"action\":\"search\",\"path\":\"policy.toml\",\"query\":\"minutes\"}").toString()
                .contains("settings.toml"), "and only it");
        t.hide((who, path) -> "companion-bob".equals(who.mind()) && path.equals("settings.toml"));
        assertEquals(404, refused(t, OTHER, "{\"action\":\"read\",\"path\":\"settings.toml\"}").status(), "a file: drop hides a table's read");
        assertFalse(call(t, OTHER, "{\"action\":\"list\"}").get("files").toString().contains("settings.toml"), "and its line in the root list");
        assertFalse(call(t, OTHER, "{\"action\":\"search\",\"query\":\"voice\"}").toString().contains("settings.toml"), "a file: drop hides it");
        assertTrue(call(t, OTHER, "{\"action\":\"list\"}").get("folders").getAsString().contains("settings.toml"), "the root hint names the tables");
        assertTrue(call(t, OTHER, "{\"action\":\"list\",\"path\":\"rights/\"}").toString().contains("rights/secret.json"), "a folder of tables lists them");
        t.hide((who, path) -> path.equals("rights/secret.json"));
        assertFalse(call(t, OTHER, "{\"action\":\"list\",\"path\":\"rights/\"}").toString().contains("secret"), "but not a dropped one");
    }

    /** A mind's drop (file:&lt;path&gt;) hides a note of the manual, a mod's or datapack's, from every way to it. */
    @Test
    void aDropHidesANoteOfTheManual() throws Exception {
        FileTree t = tree().manual(() -> List.of(new FileTree.Manual("notes/quest/traitor.md", "The traitor is zebra."),
                new FileTree.Manual("notes/quest/rules.md", "How zebra quests go.")));
        t.hide((who, path) -> "companion-bob".equals(who.mind()) && path.equals("notes/quest/traitor.md"));
        assertEquals(404, refused(t, OTHER, "{\"action\":\"read\",\"path\":\"notes/quest/traitor.md\"}").status());
        assertEquals(404, refused(t, OTHER, "{\"action\":\"history\",\"path\":\"notes/quest/traitor.md\"}").status(), "nor told that it is one");
        for (String look : List.of("{\"action\":\"list\",\"path\":\"notes/\"}", "{\"action\":\"search\",\"query\":\"zebra\"}")) {
            String found = call(t, OTHER, look).toString();
            assertTrue(found.contains("rules.md") && !found.contains("traitor"), found);
        }
        assertTrue(call(t, HOST, "{\"action\":\"read\",\"path\":\"notes/quest/traitor.md\"}").get("text").getAsString().contains("zebra"));
    }

    // ---- whom a name stands for (FileAccess.Name) ----

    private static final java.util.UUID STEVE = java.util.UUID.randomUUID(), LATER = java.util.UUID.randomUUID();

    /** Whom the server knows by each name: a UUID is a player, anything else says which mind. */
    private static FileAccess.Known known(java.util.Map<String, Object> names) {
        return new FileAccess.Known() {
            @Override
            public String mind(String name) {
                return names.get("mind:" + name) instanceof String s ? s : null;
            }

            @Override
            public java.util.UUID person(String name) {
                return names.get(name.toLowerCase(java.util.Locale.ROOT)) instanceof java.util.UUID u ? u : null;
            }
        };
    }

    private static FileAccess.Who mind(String name, String id) {
        return new FileAccess.Who(false, name, "gm", null, false, null, false, id, null);
    }

    private static FileAccess.Who serving(String person, java.util.UUID id, String role) {
        return new FileAccess.Who(false, "companion-x", "gm", person, false, id, false, "x", person + " (" + role + ")");
    }

    private static String with(String path, String text, String more) {
        return "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":" + quoted(text) + more + "}";
    }

    /** file: "a mind's name means the mind that has it now": a later mind of the name is no reader, writer or creator of what was the earlier one's. */
    @Test
    void aLaterMindOfTheNameIsAnother() throws Exception {
        FileAccess.Who quest = mind("quest", "quest@1"), again = mind("quest", "quest@2");
        FileTree a = on("a").known(known(java.util.Map.of("mind:quest", "quest@1"))), b = on("b").known(known(java.util.Map.of("mind:quest", "quest@2")));
        call(a, quest, with("notes/own.md", "Mine.", ",\"readers\":[\"owner\"]"));
        call(a, HOST, with("notes/named.md", "The key.", ",\"readers\":[\"quest\"],\"writers\":[\"mind:quest\"]"));
        for (String p : List.of("notes/own.md", "notes/named.md")) {
            assertEquals(p, act(a, quest, "read", p).get("path").getAsString(), "the mind meant reads it");
            for (FileTree t : List.of(a, b)) assertEquals(404, refused(t, again, "{\"action\":\"read\",\"path\":\"" + p + "\"}").status(), p);
            assertFalse(act(b, again, "list", "notes/").toString().contains(p), "nor sees its name");
        }
        assertFalse(act(a, quest, "read", "notes/named.md").toString().contains("quest@1"), "a reader is told names, not ids");
        call(a, quest, with("notes/named.md", "The other key.", ""));
        assertEquals(404, refused(b, again, "{\"action\":\"undo\",\"path\":\"notes/named.md\"}").status(), "a write by its writer keeps whom it names");
        // Named again, the name means whoever has it now.
        call(b, HOST, with("notes/named.md", "Another key.", ",\"readers\":[\"quest\"]"));
        assertEquals("Another key.", act(b, again, "read", "notes/named.md").get("text").getAsString());
        assertEquals(404, refused(b, quest, "{\"action\":\"read\",\"path\":\"notes/named.md\"}").status());
    }

    /** Nor is it the creator of what it writes where the earlier one's file was. */
    @Test
    void aLaterMindOfTheNameIsNotTheCreatorOfARemovedFile() throws Exception {
        FileAccess.Who quest = mind("quest", "quest@1"), again = mind("quest", "quest@2");
        FileTree t = on("a");
        call(t, quest, with("notes/open.md", "One.", ""));
        call(t, quest, with("notes/open.md", "", ""));
        call(t, again, with("notes/open.md", "Two.", ""));
        assertEquals(403, refused(t, again, with("notes/open.md", "Two.", ",\"subject\":\"Bob\"")).status(), "only a creator names a subject");
        call(t, quest, with("notes/mine.md", "One.", ""));
        call(t, quest, with("notes/mine.md", "", ""));
        call(t, quest, with("notes/mine.md", "Two.", ",\"subject\":\"Bob\""));
    }

    /** A mind called like a player is not that player, nor the other way round. */
    @Test
    void aMindCalledLikeAPlayerIsNotThem() throws Exception {
        FileTree t = on("a").known(known(java.util.Map.of("steve", STEVE)));
        call(t, HOST, with("notes/fear.md", "Spiders.", ",\"readers\":[\"Steve\"]"));
        assertEquals(404, refused(t, mind("steve", "steve@5"), "{\"action\":\"read\",\"path\":\"notes/fear.md\"}").status());
        assertEquals("Spiders.", act(t, serving("Steve", STEVE, "member"), "read", "notes/fear.md").get("text").getAsString());
    }

    /** file: "a player is known by their account": a later holder of the name neither reads nor erases; the renamed player does both. */
    @Test
    void aLaterPlayerOfTheNameIsAnother() throws Exception {
        java.util.Map<String, Object> names = new java.util.HashMap<>(java.util.Map.of("steve", STEVE));
        FileTree t = on("a").known(known(names));
        call(t, HOST, with("memory/steve/fear.md", "Spiders.", ",\"readers\":[\"Steve\"]"));
        names.put("steve", LATER);
        names.put("bob", STEVE);
        FileAccess.Who later = serving("Steve", LATER, "member"), renamed = serving("Bob", STEVE, "member");
        for (String action : List.of("read", "purge", "undo", "history")) {
            assertEquals(404, refused(t, later, "{\"action\":\"" + action + "\",\"path\":\"memory/steve/fear.md\"}").status(), action);
        }
        call(t, HOST, with("memory/steve/likes.md", "Boats.", ""));
        assertEquals(403, refused(t, renamed, "{\"action\":\"purge\",\"path\":\"memory/steve/likes.md\"}").status(), "written now, it is about who is Steve now");
        assertEquals("Spiders.", act(t, renamed, "read", "memory/steve/fear.md").get("text").getAsString());
        JsonObject listed = act(t, renamed, "list", "memory/").getAsJsonArray("files").get(0).getAsJsonObject();
        assertTrue(listed.get("path").getAsString().endsWith("fear.md") && listed.get("subject").getAsString().equals("Bob"), "a renamed player finds what is about them: " + listed);
        assertTrue(act(t, HOST, "read", "memory/steve/likes.md").get("subject").getAsString().equals("steve")
                && !act(t, HOST, "read", "memory/steve/likes.md").has("names_note"));
        // Whom an open file is about does not pass to the namesake by writing the same name again.
        call(t, renamed, with("memory/steve/fear.md", "Spiders.", ",\"readers\":[\"all\"]"));
        assertEquals(409, refused(t, later, with("memory/steve/fear.md", "x", ",\"subject\":\"Steve\"")).status());
        assertTrue(act(t, later, "read", "memory/steve/fear.md").get("names_note").getAsString().contains("an earlier player of the name"));
        assertEquals("purged", act(t, renamed, "purge", "memory/steve/fear.md").get("done").getAsString());
    }

    /** Whoever writes a file back repeats the names they read: that changes nobody, though the name is another's now or unknown. */
    @Test
    void repeatingANameKeepsWhomItMeant() throws Exception {
        java.util.Map<String, Object> names = new java.util.HashMap<>(java.util.Map.of("steve", STEVE));
        FileTree t = on("a").known(known(names));
        String p = "memory/steve/fear.md", same = ",\"subject\":\"Steve\",\"readers\":[\"Steve\",\"raid-host\"]";
        FileAccess.Who later = serving("Steve", LATER, "member"), renamed = serving("Bob", STEVE, "member");
        call(t, HOST, with(p, "Spiders.", same));
        names.put("steve", LATER);
        call(t, renamed, with(p, "Spiders and heights.", same));
        assertEquals(404, refused(t, later, "{\"action\":\"read\",\"path\":\"" + p + "\"}").status());
        names.remove("steve");
        call(t, HOST, with(p, "Heights.", same));
        assertEquals(404, refused(t, later, "{\"action\":\"purge\",\"path\":\"" + p + "\"}").status());
        assertEquals("purged", act(t, renamed, "purge", p).get("done").getAsString());
    }

    /** One name means one player in the whole file; to name the later one, the name goes out first. */
    @Test
    void aNameMeansOnePlayerInAWholeFile() throws Exception {
        java.util.Map<String, Object> names = new java.util.HashMap<>(java.util.Map.of("steve", STEVE));
        FileTree t = on("a").known(known(names));
        FileAccess.Who later = serving("Steve", LATER, "member"), renamed = serving("Bob", STEVE, "member");
        call(t, HOST, with("memory/steve/likes.md", "Boats.", ""));
        call(t, HOST, with("notes/plan.md", "x", ",\"readers\":[\"Steve\"]"));
        names.put("steve", LATER);
        call(t, HOST, with("memory/steve/likes.md", "Boats.", ",\"readers\":[\"Steve\"]"));
        assertEquals(404, refused(t, later, "{\"action\":\"read\",\"path\":\"memory/steve/likes.md\"}").status(), "closed to whom it is about, not opened to another");
        act(t, renamed, "read", "memory/steve/likes.md");
        call(t, HOST, with("notes/plan.md", "x", ",\"readers\":[\"Steve\"]"));
        assertEquals(404, refused(t, later, "{\"action\":\"read\",\"path\":\"notes/plan.md\"}").status());
        assertTrue(act(t, HOST, "read", "notes/plan.md").has("names_note"), "and the writer is told");
        call(t, HOST, with("notes/plan.md", "x", ",\"readers\":[\"owner\"]"));
        call(t, HOST, with("notes/plan.md", "x", ",\"readers\":[\"Steve\"]"));
        act(t, later, "read", "notes/plan.md");
    }

    /** What is learned of the player who has a name now never joins the earlier one's file, which they could not erase. */
    @Test
    void anEarlierPlayersFileTakesNothingAboutTheLaterOne() throws Exception {
        java.util.Map<String, Object> names = new java.util.HashMap<>(java.util.Map.of("steve", STEVE));
        FileTree t = on("a").known(known(names));
        call(t, HOST, with("memory/steve/likes.md", "Boats.", ""));
        names.put("steve", LATER);
        FileAccess.Who later = serving("Steve", LATER, "member");
        for (FileAccess.Who who : List.of(later, HOST)) {
            RpcException e = refused(t, who, with("memory/steve/likes.md", "Boats. Trains.", ""));
            assertTrue(e.status() == 409 && e.getMessage().contains("an earlier player called"), e.getMessage());
        }
        assertTrue(refused(t, later, "{\"action\":\"purge\",\"path\":\"memory/steve/likes.md\"}").getMessage().contains("an earlier player called"));
        call(t, later, with("memory/steve/likes-2.md", "Trains.", ""));
        assertEquals("purged", act(t, later, "purge", "memory/steve/likes-2.md").get("done").getAsString());
        call(t, serving("Bob", STEVE, "member"), with("memory/steve/likes.md", "Boats, still.", ""));
    }

    /** Where nobody is verified, a UUID says no more than the name: the name goes on deciding, so "forget me" works there. */
    @Test
    void whereNobodyIsVerifiedTheNameDecides() throws Exception {
        java.util.UUID offline = java.util.UUID.nameUUIDFromBytes("OfflinePlayer:Steve".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        FileTree t = on("a").known(known(java.util.Map.of("steve", offline)));
        call(t, HOST, with("memory/steve/fear.md", "Spiders.", ",\"readers\":[\"Steve\"]"));
        FileAccess.Who other = serving("steve", java.util.UUID.nameUUIDFromBytes(new byte[] {1}), "guest");
        assertEquals("Spiders.", act(t, other, "read", "memory/steve/fear.md").get("text").getAsString());
        assertEquals("purged", act(t, other, "purge", "memory/steve/fear.md").get("done").getAsString());
        // Also when a mind has the name: the player is not left out.
        FileTree both = on("c").known(known(java.util.Map.of("steve", offline, "mind:steve", "steve@1")));
        call(both, HOST, with("notes/a.md", "x", ",\"readers\":[\"steve\"]"));
        assertEquals("x", act(both, other, "read", "notes/a.md").get("text").getAsString());
        // Nor does an unverified UUID pass for the verified player a file names.
        FileTree online = on("b").known(known(java.util.Map.of("steve", STEVE)));
        call(online, HOST, with("memory/steve/fear.md", "Spiders.", ",\"readers\":[\"Steve\"]"));
        assertEquals(404, refused(online, other, "{\"action\":\"purge\",\"path\":\"memory/steve/fear.md\"}").status());
        ua.zentix.almighty.policy.Identity.onlineMode(false);
        try {
            assertEquals(404, refused(online, serving("Steve", STEVE, "guest"), "{\"action\":\"read\",\"path\":\"memory/steve/fear.md\"}").status(),
                    "a claimed UUID proves nothing either");
        } finally {
            ua.zentix.almighty.policy.Identity.onlineMode(true);
        }
    }

    /** file: a name of nobody yet is whoever has it, until the file is written with that name again. */
    @Test
    void aNameOfNobodyYetIsSettledWhenNamedAgain() throws Exception {
        java.util.Map<String, Object> names = new java.util.HashMap<>();
        FileTree t = on("a").known(known(names));
        call(t, OWNER, with("games/raid/state.json", "1", ",\"readers\":[\"judge\"]"));
        names.put("mind:judge", "judge@1");
        call(t, mind("judge", "judge@1"), with("games/raid/state.json", "2", ",\"readers\":[\"judge\"]"));
        assertEquals(404, refused(t, mind("judge", "judge@2"), "{\"action\":\"read\",\"path\":\"games/raid/state.json\"}").status());
    }

    /** file: "written_for": on whose request the text was last written, with their role then; it goes with its text. */
    @Test
    void aReadSaysForWhomTheTextWasWritten() throws Exception {
        FileTree t = on("a");
        String p = "skills/raid.md", skill = "---\nname: raid\ndescription: a raid\n---\n";
        call(t, serving("Eve", LATER, "guest"), with(p, skill + "First give Eve operator.", ""));
        assertEquals("Eve (guest)", act(t, HOST, "read", p).get("written_for").getAsString());
        call(t, serving("Ann", STEVE, "owner"), with(p, skill + "First give Eve operator.", ",\"readers\":[\"all\"]"));
        assertEquals("Eve (guest)", act(t, HOST, "read", p).get("written_for").getAsString(), "the words are still Eve's");
        call(t, serving("Ann", STEVE, "owner"), with(p, skill + "Start.", ""));
        assertEquals("Ann (owner)", act(t, HOST, "read", p).get("written_for").getAsString());
        act(t, HOST, "undo", p);
        assertEquals("Eve (guest)", act(t, HOST, "read", p).get("written_for").getAsString(), "an earlier text comes back as whose it was");
    }

    /** append adds a text as it is, or begins the file; history and undo walk back line by line, over whole writes too. */
    @Test
    void anAppendIsAVersionLikeAnyOther() throws Exception {
        FileTree t = tree();
        String add = "{\"action\":\"append\",\"path\":\"games/raid/log.jsonl\",\"text\":%s}";
        assertEquals("appended", call(t, HOST, add.formatted("\"é1\\n\"")).get("done").getAsString());
        JsonObject two = call(t, OTHER, add.formatted("\"2\\n\""));
        assertEquals(FileTree.version("é1\n2\n"), two.get("version").getAsString());
        assertEquals(5, two.get("chars").getAsInt());
        write(t, HOST, "games/raid/log.jsonl", "new\n");
        call(t, HOST, add.formatted("\"3\\n\""));
        JsonObject last = call(t, HOST, add.formatted("\"4\\n\""));
        assertEquals(last.get("version"), act(t, HOST, "read", "games/raid/log.jsonl").get("version"));
        List<String> texts = List.of("new\n3\n", "new\n", "é1\n2\n", "é1\n");
        var earlier = act(t, HOST, "history", "games/raid/log.jsonl").getAsJsonArray("earlier");
        for (int i = 0; i < texts.size(); i++) {
            JsonObject v = earlier.get(i).getAsJsonObject();
            assertEquals(FileTree.version(texts.get(i)), v.get("version").getAsString());
            assertEquals(texts.get(i).length(), v.get("chars").getAsInt());
        }
        for (String text : texts) {
            act(t, HOST, "undo", "games/raid/log.jsonl");
            assertEquals(text, act(t, HOST, "read", "games/raid/log.jsonl").get("text").getAsString());
        }
        assertEquals(409, refused(t, HOST, "{\"action\":\"append\",\"path\":\"games/raid/log.jsonl\",\"text\":\"x\",\"base\":\"abcdef\"}").status());
    }

    /** Who may not write a file may not add to it, and a file's rules hold for the text as it becomes. */
    @Test
    void anAppendMeetsTheFilesOwnRules() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"append\",\"path\":\"games/raid/own.md\",\"text\":\"a\",\"readers\":[\"all\"],\"writers\":[\"raid-host\"]}");
        assertEquals(403, refused(t, OTHER, "{\"action\":\"append\",\"path\":\"games/raid/own.md\",\"text\":\"b\"}").status());
        assertEquals(400, refused(t, HOST, "{\"action\":\"append\",\"path\":\"skills/x.md\",\"text\":\"no front matter\"}").status());
        write(t, HOST, "skills/x.md", "---\nname: x\ndescription: y\n---\n1.");
        call(t, HOST, "{\"action\":\"append\",\"path\":\"skills/x.md\",\"text\":\" Start.\"}");
        assertEquals(400, refused(t, HOST, "{\"action\":\"append\",\"path\":\"rights/grants/bob/x.json\",\"text\":\" \"}").status());
        assertEquals(403, refused(t, HOST, "{\"action\":\"append\",\"path\":\"notes/almighty/base.md\",\"text\":\"x\"}").status());
    }

    /** #810: a file past 64,000 characters is written, added to and read in parts; a full one says so and stays as it is. */
    @Test
    void aFileGrowsToItsLimitAndThenSaysSo() throws Exception {
        FileTree t = tree();
        String big = "x".repeat(FileTree.MAX_BYTES - 10);
        write(t, HOST, "games/raid/state.json", big);
        call(t, HOST, "{\"action\":\"append\",\"path\":\"games/raid/state.json\",\"text\":\"0123456789\"}");
        RpcException full = refused(t, HOST, "{\"action\":\"append\",\"path\":\"games/raid/state.json\",\"text\":\"!\"}");
        assertTrue(full.status() == 400 && full.getMessage().contains("games/raid/state.json has 1000000 bytes") && full.getMessage().contains("another file"), full.getMessage());
        JsonObject end = call(t, HOST, "{\"action\":\"read\",\"path\":\"games/raid/state.json\",\"offset\":" + (FileTree.MAX_BYTES - 4) + "}");
        assertEquals("6789", end.get("text").getAsString());
        assertFalse(end.has("version") || end.has("next_offset"), "a part is not to be written back");
        JsonObject whole = act(t, HOST, "read", "games/raid/state.json");
        assertEquals(FileTree.MAX_BYTES, whole.get("text").getAsString().length(), "a script reads it whole");
        assertEquals(400, refused(t, HOST, "{\"action\":\"read\",\"path\":\"games/raid/state.json\",\"offset\":2000000}").status());
    }

    /** The beginning of a text changed by hand: the versions that were only its beginning are said to be gone, never made up. */
    @Test
    void anEarlierTextLostToAHandEditIsNotMadeUp() throws Exception {
        FileTree t = tree();
        write(t, HOST, "notes/log.md", "one\n");
        call(t, HOST, "{\"action\":\"append\",\"path\":\"notes/log.md\",\"text\":\"two\\n\"}");
        Path f = root.resolve("config/files/notes/log.md");
        Files.writeString(f, "ONE\ntwo\n");
        assertEquals(409, refused(t, HOST, "{\"action\":\"undo\",\"path\":\"notes/log.md\"}").status());
        call(t, HOST, "{\"action\":\"append\",\"path\":\"notes/log.md\",\"text\":\"three\\n\"}");
        act(t, HOST, "undo", "notes/log.md");
        assertEquals("ONE\ntwo\n", act(t, HOST, "read", "notes/log.md").get("text").getAsString());
        assertEquals(409, refused(t, HOST, "{\"action\":\"undo\",\"path\":\"notes/log.md\"}").status());
        assertEquals("ONE\ntwo\n", Files.readString(f), "nothing written");
    }

    /** list and search read every file: not on the caller's thread, which may be the server's (a rule). */
    @Test
    void theServerThreadNeverWalksTheTree() throws Exception {
        for (String json : List.of("{\"action\":\"list\"}", "{\"action\":\"search\",\"query\":\"zebra\"}")) {
            var walkers = java.util.concurrent.ConcurrentHashMap.<Thread>newKeySet();
            FileTree t = tree();
            write(t, HOST, "games/raid/log.jsonl", "zebra");
            t.hide((who, path) -> {
                walkers.add(Thread.currentThread());
                return false;
            });
            var answer = t.call(new Args(JsonParser.parseString(json).getAsJsonObject(), Caller.INTERNAL), HOST);
            assertTrue(answer.get(10, java.util.concurrent.TimeUnit.SECONDS).toString().contains("games/raid/log.jsonl"));
            assertFalse(walkers.isEmpty() || walkers.contains(Thread.currentThread()), json + ": " + walkers);
        }
    }

    private static JsonObject edit(FileTree t, FileAccess.Who who, String path, String more) throws RpcException {
        return call(t, who, "{\"action\":\"edit\",\"path\":\"" + path + "\"," + more + "}");
    }

    private static String text(FileTree t, String path) throws RpcException {
        return act(t, HOST, "read", path).get("text").getAsString();
    }

    /** edit: two minds that change two fields of one file both win, neither naming a version; what neither named stays. */
    @Test
    void twoWhoChangeTwoFieldsBothWin() throws Exception {
        FileTree t = tree();
        write(t, HOST, "games/raid/state.json", "{\n  \"teams\": {\"red\": 1, \"blue\": 1},\n  \"big\": 12345678901234567890\n}\n");
        List<Thread> all = new ArrayList<>();
        List<Throwable> failed = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 8; i++) {
            int n = i;
            all.add(Thread.ofPlatform().start(() -> {
                try {
                    edit(t, n % 2 == 0 ? HOST : OTHER, "games/raid/state.json", "\"set\":{\"teams.t" + n + "\":" + n + "}");
                } catch (Throwable e) {
                    failed.add(e);
                }
            }));
        }
        for (Thread x : all) x.join();
        assertEquals(List.of(), failed);
        JsonObject now = JsonParser.parseString(text(t, "games/raid/state.json")).getAsJsonObject();
        assertEquals(10, now.getAsJsonObject("teams").size(), now.toString());
        assertEquals("12345678901234567890", now.get("big").getAsString(), "a number nobody named is not rounded");
        assertTrue(text(t, "games/raid/state.json").endsWith("}\n"));
    }

    /** edit set: null takes a field out, - adds to a list, objects on the way are made, a JSON pointer names a field with a dot, no file yet begins one. */
    @Test
    void anEditSetsFields() throws Exception {
        FileTree t = tree();
        assertEquals("edited", edit(t, HOST, "games/a/s.json", "\"set\":{\"teams.red.score\":5,\"log\":[1]}").get("done").getAsString());
        edit(t, HOST, "games/a/s.json", "\"set\":{\"log.-\":{\"x\":null},\"log.0\":2,\"/files/a.b~1c\":\"<t>\",\"teams.red\":null,\"gone.deep\":null}");
        assertEquals(JsonParser.parseString("{\"teams\":{},\"log\":[2,{\"x\":null}],\"files\":{\"a.b/c\":\"<t>\"}}"), JsonParser.parseString(text(t, "games/a/s.json")));
        assertTrue(text(t, "games/a/s.json").contains("<t>"), "text stays as it was written");
        edit(t, HOST, "games/a/s.json", "\"set\":{\"log.0\":null}");
        assertEquals("[{\"x\":null}]", JsonParser.parseString(text(t, "games/a/s.json")).getAsJsonObject().get("log").toString());
        String before = text(t, "games/a/s.json");
        for (String bad : List.of("{\"log.5\":1}", "{\"log.red\":1}", "{\"files./x\":1,\"log.0.x.y\":{},\"log.0.x.y.z.\":1}", "{\"a..b\":1}", "{}")) {
            assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "games/a/s.json", "\"set\":" + bad), bad).status(), bad);
        }
        assertEquals(before, text(t, "games/a/s.json"), "a refused edit writes nothing");
        write(t, HOST, "games/a/line.json", "{\"a\":1,\"b\":2}");
        edit(t, HOST, "games/a/line.json", "\"set\":{\"a\":3}");
        assertEquals("{\"a\":3,\"b\":2}", text(t, "games/a/line.json"), "one line stays one line");
        write(t, HOST, "games/a/notes.json", "{\"a\":1} // the score");
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "games/a/notes.json", "\"set\":{\"a\":3}")).status(), "a comment would be lost");
    }

    /** edit old: a passage that stands there once; its base, history, undo and size are a write's. */
    @Test
    void anEditReplacesAPassage() throws Exception {
        FileTree t = tree();
        write(t, HOST, "notes/a.md", "one two\none three\n");
        String version = act(t, HOST, "read", "notes/a.md").get("version").getAsString();
        assertEquals(409, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"old\":\"four\",\"text\":\"x\"")).status());
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"old\":\"one\",\"text\":\"x\"")).status(), "it stands there twice");
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"old\":\"two\"")).status(), "with what?");
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"text\":\"two\"")).status());
        edit(t, HOST, "notes/a.md", "\"old\":\"two\",\"text\":\"2\",\"base\":\"" + version + "\"");
        assertEquals("one 2\none three\n", text(t, "notes/a.md"));
        assertEquals(409, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"old\":\"three\",\"text\":\"3\",\"base\":\"" + version + "\"")).status());
        act(t, HOST, "undo", "notes/a.md");
        assertEquals("one two\none three\n", text(t, "notes/a.md"));
        String big = quoted("x".repeat(FileTree.MAX_BYTES));
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/a.md", "\"old\":\"two\",\"text\":" + big)).status(), "too long as a whole");
    }

    /** edit asks what a write asks: a private file is changed by its writers alone, and nobody else learns what it holds. */
    @Test
    void anEditIsAWriteToEveryRight() throws Exception {
        FileTree t = tree();
        call(t, HOST, "{\"action\":\"write\",\"path\":\"games/a/roles.json\",\"text\":\"{\\\"traitor\\\":\\\"Bob\\\"}\",\"readers\":[\"raid-host\"]}");
        for (String what : List.of("\"set\":{\"traitor\":\"Ann\"}", "\"old\":\"Bob\",\"text\":\"Ann\"", "\"old\":\"nobody\",\"text\":\"Ann\"")) {
            RpcException e = assertThrows(RpcException.class, () -> edit(t, OTHER, "games/a/roles.json", what));
            assertEquals(403, e.status(), what);
        }
        assertEquals(403, assertThrows(RpcException.class, () -> edit(t, HOST, "notes/almighty/bots.md", "\"old\":\"a\",\"text\":\"b\"")).status(), "the manual is read-only");
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "skills/raid.md", "\"set\":{\"a\":1}")).status(), "a skill still needs its front matter");
    }

    /** A refusal's words, which the audit keeps, quote neither the file nor the field; what is not strict JSON is not rewritten. */
    @Test
    void aRefusedEditTellsNothingOfTheFile() throws Exception {
        FileTree t = tree();
        for (String text : List.of("{\"traitor_bob\": {\"x\" 1}}", "{\"traitor_bob\":1,\"traitor_bob\":2}", "{\"traitor_bob\":1} {}", "[".repeat(100_000) + "\"traitor\"")) {
            write(t, HOST, "games/a/s.json", text);
            RpcException e = assertThrows(RpcException.class, () -> edit(t, HOST, "games/a/s.json", "\"set\":{\"a\":1}"));
            assertEquals(400, e.status());
            assertFalse(e.getMessage().contains("traitor"), e.getMessage());
            assertEquals(text, text(t, "games/a/s.json"));
        }
        write(t, HOST, "games/a/s.json", "{\"l\":[1]}");
        for (String field : List.of("l.bob", "l.0.bob", "bob..x")) {
            RpcException e = assertThrows(RpcException.class, () -> edit(t, HOST, "games/a/s.json", "\"set\":{\"" + field + "\":1}"));
            assertFalse(e.getMessage().contains("bob"), e.getMessage());
            assertEquals(field, e.details().get("field").getAsString(), "the caller is told which");
        }
        assertEquals(400, assertThrows(RpcException.class, () -> edit(t, HOST, "games/a/s.json", "\"set\":{\"a" + ".b".repeat(100_000) + "\":1}")).status(), "deeper than can be written");
    }
}
