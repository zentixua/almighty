package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Step 10: policy edits by asking the agent — restricting applies, granting waits for the owner, history and undo. */
class PolicyFilesTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "127.0.0.1");
    private final AtomicReference<String> asked = new AtomicReference<>();
    private final AtomicReference<JsonObject> proposal = new AtomicReference<>();
    private final AtomicReference<String> told = new AtomicReference<>();

    private ConfigFiles files(Path dir, String toml) throws Exception {
        Files.writeString(dir.resolve("policy.toml"), toml);
        Policies p = new Policies(dir.resolve("policy.toml"));
        assertNull(p.reload());
        Gate gate = GateTest.gate(p, new Tickets(System::currentTimeMillis), (id, node) -> false, name -> false);
        return new ConfigFiles(dir, p, gate, new ConfigFiles.Asker() {
            @Override
            public RpcException ask(Args a, String grants) {
                asked.set(grants);
                proposal.set(a.raw().deepCopy());
                return new RpcException(202, "pending", "waiting: " + grants);
            }

            @Override
            public void told(String text) {
                told.set(text);
            }
        });
    }

    private JsonObject write(ConfigFiles f, Caller as, String text) throws RpcException {
        JsonObject p = new JsonObject();
        p.addProperty("action", "write");
        p.addProperty("path", "policy.toml");
        p.addProperty("text", text);
        return f.call(new Args(p, as));
    }

    private static String friends(String extra) {
        return "preset = \"friends\"\nowners = [\"" + OWNER + "\"]\n" + extra;
    }

    @Test
    void grantsAndHostLevel() throws Exception {
        Policy friends = Policy.parse(friends(""));
        assertNull(PolicyEdits.grants(friends, Policy.parse("preset = \"public\"\nowners = [\"" + OWNER + "\"]")), "public restricts");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse("preset = \"private\"\nowners = [\"" + OWNER + "\"]")), "private grants");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse(friends("").replace(OWNER + "\"]", OWNER + "\", \"" + UUID.randomUUID() + "\"]"))), "a new owner");
        assertNotNull(PolicyEdits.grants(Policy.parse(friends("").replace(OWNER + "\"]", OWNER + "\", \"" + UUID.randomUUID() + "\"]")), friends),
                "removing an owner is never the agent's own decision");
        // A permission plugin's almighty:zone=<name> grants apply in the zone's box, whatever it denies: adding a
        // zone or making it cover more is a grant; shrinking it, or denying more in the same box, only restricts.
        Policy spawn = Policy.parse(friends("[zones.spawn]\nfrom = [0,0,0]\nto = [9,9,9]\ndeny = [\"build\"]"));
        assertNotNull(PolicyEdits.grants(friends, spawn), "a zone added widens a plugin's zone grants");
        assertNotNull(PolicyEdits.grants(spawn, Policy.parse(friends("[zones.spawn]\nfrom = [0,0,0]\nto = [19,9,9]\ndeny = [\"build\"]"))), "a box grown");
        assertNotNull(PolicyEdits.grants(spawn, Policy.parse(friends("[zones.spawn]\nfrom = [100,0,0]\nto = [109,9,9]\ndeny = [\"build\"]"))), "a box moved");
        assertNotNull(PolicyEdits.grants(spawn, Policy.parse(friends("[zones.spawn]\ndim = \"minecraft:the_nether\"\nfrom = [0,0,0]\nto = [9,9,9]\ndeny = [\"build\"]"))), "another dimension");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse(friends("[zones.plain]\nfrom = [0,0,0]\nto = [9,9,9]"))), "a plain zone added");
        assertNull(PolicyEdits.grants(spawn, Policy.parse(friends("[zones.spawn]\nfrom = [0,0,0]\nto = [9,9,9]\ndeny = [\"build\", \"command\"]"))), "denying more restricts");
        assertNotNull(PolicyEdits.grants(Policy.parse(friends("[zones.spawn]\nfrom = [0,0,0]\nto = [9,9,9]\ndeny = [\"build\"]")), friends), "dropping it grants");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse(friends("[zones.arena]\nfrom = [0,0,0]\nto = [9,9,9]\nagent_may = [\"build\"]"))), "an arena grants");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse(friends("[quotas]\nbuild_blocks = 999999"))), "larger quotas grant");
        assertNull(PolicyEdits.grants(friends, Policy.parse(friends("[quotas]\nbuild_blocks = 10"))), "smaller quotas restrict");
        assertNotNull(PolicyEdits.grants(Policy.parse("preset = \"private\"\nowners = [\"" + OWNER + "\"]"), friends),
                "leaving private lets players reach the agents");
        assertNotNull(PolicyEdits.grants(friends, Policy.parse(friends("identity = \"proxy\"\n"))), "auto → proxy may verify more people");
        assertNull(PolicyEdits.grants(Policy.parse(friends("identity = \"proxy\"\n")), friends), "back to auto");
        assertNotNull(PolicyEdits.hostLevel(friends, Policy.parse(friends("[agents.mod]\nceiling = \"owner\""))), "owner ceiling: console only");
    }

    @Test
    void agentRestrictsAtOnceGrantsWaitAndUndoWalksBack(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        JsonObject done = write(f, gm, friends("[quotas]\nbuild_blocks = 10"));
        assertEquals("applied (it only restricts)", done.get("how").getAsString());
        assertTrue(Files.readString(dir.resolve("policy.toml")).contains("build_blocks = 10"));
        RpcException wait = assertThrows(RpcException.class, () -> write(f, gm, friends("[quotas]\nbuild_blocks = 999999")));
        assertEquals(202, wait.status());
        assertEquals("larger quotas", asked.get());
        assertTrue(Files.readString(dir.resolve("policy.toml")).contains("build_blocks = 10"), "nothing applied while waiting");
        assertEquals(403, assertThrows(RpcException.class, () -> write(f, gm, friends("[agents.mod]\nceiling = \"owner\""))).status(),
                "host-level changes only at the console");
        assertEquals(400, assertThrows(RpcException.class, () -> write(f, gm, "preset = \"nope\"")).status(), "invalid: the old file stays");
        // The console (an internal caller) is the owner: applied at once; then undo walks back one change at a time.
        Caller console = new Caller(null, "console", null);
        write(f, console, friends("[quotas]\nbuild_blocks = 20"));
        assertNull(f.undoByOwner());
        assertTrue(Files.readString(dir.resolve("policy.toml")).contains("build_blocks = 10"));
        assertNull(f.undoByOwner());
        assertTrue(!Files.readString(dir.resolve("policy.toml")).contains("build_blocks"), "back to the start");
        assertNotNull(f.undoByOwner(), "nothing earlier");
    }

    /** An undo after a hand edit of policy.toml is a conflict (409) and keeps the hand edit; owner edits keep history. */
    @Test
    void anUndoAfterAHandEditIsAConflict(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        Caller console = new Caller(null, "console", null);
        write(f, console, friends("[quotas]\nbuild_blocks = 20"));
        String byHand = friends("[quotas]\nbuild_blocks = 30");
        Files.writeString(dir.resolve("policy.toml"), byHand);
        JsonObject undo = new JsonObject();
        undo.addProperty("action", "undo");
        assertEquals(409, assertThrows(RpcException.class, () -> f.call(new Args(undo, console))).status());
        assertEquals(byHand, Files.readString(dir.resolve("policy.toml")), "the hand edit stays");
        assertTrue(f.undoByOwner().contains("edited by hand"), "the owner's command says why");
        int before = (int) Files.list(dir.resolve("policy.history")).filter(x -> x.toString().endsWith(".toml")).count();
        assertNull(PolicyFile.owners(dir.resolve("policy.toml"), java.util.Set.of(OWNER, UUID.randomUUID())));
        assertEquals(before + 1, Files.list(dir.resolve("policy.history")).filter(x -> x.toString().endsWith(".toml")).count(),
                "an owner edit through PolicyFile keeps history too");
    }

    /**
     * Rights audit m3: an approved proposal applies only to the file it was made against; an owner edit since makes
     * it a conflict, never a silent revert. m4: the owners hear of the agent's own restricting change.
     */
    @Test
    void approvalsAreBoundToTheirBaseAndOwnersHearOfRestrictions(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        write(f, gm, friends("[quotas]\nbuild_blocks = 10"));
        assertNotNull(told.get(), "the owners are told of a restricting change");
        assertEquals(202, assertThrows(RpcException.class, () -> write(f, gm, friends("[quotas]\nbuild_blocks = 999999"))).status());
        JsonObject asked = proposal.get();
        assertTrue(asked.has(ConfigFiles.BASE), "the proposal carries its base");
        // The owner edits the file by hand meanwhile; the approval then runs the proposal.
        Caller console = new Caller(null, "console", null);
        write(f, console, friends("[quotas]\nbuild_blocks = 20"));
        Confirmations.Pending p = new Confirmations.Pending(Confirmations.Kind.ADMIN, gm, "file", asked, "x", null, Node.POLICY_APPROVE, null, "the agent",
                null, true);
        p.decider = OWNER;
        ua.zentix.almighty.bridge.Dispatch d = new ua.zentix.almighty.bridge.Dispatch(Map.of("file",
                a -> java.util.concurrent.CompletableFuture.completedFuture(f.call(a))));
        var stale = Confirmations.run(p, d, asked, false);
        assertTrue(stale.isCompletedExceptionally(), "a stale approval is refused");
        assertTrue(Files.readString(dir.resolve("policy.toml")).contains("build_blocks = 20"), "the owner's edit stays");
        // Against the current file, the same approval applies.
        assertEquals(202, assertThrows(RpcException.class, () -> write(f, gm, friends("[quotas]\nbuild_blocks = 999999"))).status());
        JsonObject fresh = proposal.get();
        Confirmations.Pending q = new Confirmations.Pending(Confirmations.Kind.ADMIN, gm, "file", fresh, "x", null, Node.POLICY_APPROVE, null, "the agent",
                null, true);
        q.decider = OWNER;
        assertEquals("applied (approved by the owner)", Confirmations.run(q, d, fresh, false).join().getAsJsonObject().get("how").getAsString());
    }

    /** An undo that grants waits for the owner's yes, which runs the call again as any other: with nothing in it file does not take. */
    @Test
    void anUndoThatWaitsForAYesCanStillBeApplied(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends("[quotas]\nbuild_blocks = 50"));
        write(f, gm, friends("[quotas]\nbuild_blocks = 10"));
        JsonObject undo = new JsonObject();
        undo.addProperty("action", "undo");
        undo.addProperty("path", "policy.toml");
        assertEquals(202, assertThrows(RpcException.class, () -> f.call(new Args(undo, gm))).status());
        assertTrue(proposal.get().has(ConfigFiles.UNDO_OF), "it knows which entry it goes back to");
        Args.check("file", proposal.get(), Methods.takes("file"));
    }

    /** Rights audit m4: a plain write naming a history entry as its undo deletes nothing unless it is the newest. */
    @Test
    void aCallerSuppliedUndoOfDeletesNoOlderEntry(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends("[quotas]\nbuild_blocks = 5"));
        Caller console = new Caller(null, "console", null);
        write(f, console, friends("[quotas]\nbuild_blocks = 100"));
        write(f, console, friends("[quotas]\nbuild_blocks = 50"));
        java.util.List<Path> before = Files.list(dir.resolve("policy.history")).filter(x -> x.toString().endsWith(".toml")).sorted().toList();
        assertEquals(2, before.size());
        // The oldest entry holds "5"; the agent writes that text (restricting) naming it: no entry is deleted.
        JsonObject p = new JsonObject();
        p.addProperty("action", "write");
        p.addProperty("path", "policy.toml");
        p.addProperty("text", friends("[quotas]\nbuild_blocks = 5"));
        p.addProperty(ConfigFiles.UNDO_OF, before.get(0).getFileName().toString());
        assertEquals("applied (it only restricts)", f.call(new Args(p, gm)).get("how").getAsString());
        assertTrue(Files.exists(before.get(0)), "an older entry is not deleted by a plain write");
        assertEquals(3, Files.list(dir.resolve("policy.history")).filter(x -> x.toString().endsWith(".toml")).count());
    }

    private static JsonObject file(ua.zentix.almighty.documents.FileTree tree, Caller as, ua.zentix.almighty.documents.FileAccess.Who who,
                                   String json) throws Exception {
        try {
            return tree.call(new Args(com.google.gson.JsonParser.parseString(json).getAsJsonObject(), as), who).join().getAsJsonObject();
        } catch (java.util.concurrent.CompletionException e) {
            throw (Exception) e.getCause();
        }
    }

    /** A change of an owner's table is told under the path file knows it by (GmServer.tableChanged), and of nothing else in the folder. */
    @Test
    void aDocumentIsNamedAsFileNamesIt(@TempDir Path dir) throws Exception {
        Path config = Files.createDirectories(dir.resolve("config/almighty")), world = Files.createDirectories(dir.resolve("world/almighty"));
        ConfigFiles f = files(config, friends("")).world(new ua.zentix.almighty.knowledge.Norms(config, world), null);
        var server = ua.zentix.almighty.documents.DocumentStore.at(config);
        for (String path : java.util.List.of("policy.toml", "norms.md", "world.toml", "rights/x.json", "effects/x.json", "profiles/x.toml", "roles/x.md", "scripts/x.groovy")) {
            assertEquals(path, f.table(server, path));
        }
        // Not files of the tool, or files of the tree, which it announces itself.
        for (String path : java.util.List.of(ScriptApprovals.FILE, "roles.json", "kind-grants.json", "rules.json", "files/notes/a.md", "files.meta/notes/a.md.json")) {
            assertNull(f.table(server, path), path);
        }
        assertEquals("settings.toml", f.table(ua.zentix.almighty.documents.DocumentStore.at(config.getParent()), "almighty-common.toml"));
        var here = ua.zentix.almighty.documents.DocumentStore.at(world);
        assertEquals("world/norms.md", f.table(here, "norms.md"));
        assertEquals("world/world.toml", f.table(here, "world.toml"));
        assertEquals("datapacks/quest", f.table(here, ua.zentix.almighty.packs.DataPacks.doc("quest")));
        assertNull(f.table(here, "rules.json"));
    }

    /**
     * The owner's tables are paths of the one file tree, handed to their own writer with its validators, rights rows
     * and friction (the agent unasked writes no rights table; the console does); a read gives the version a write may
     * name as base; a path outside the tables (notes/) is the world's file tree, never the config folder.
     */
    @Test
    void theOwnersTablesAreFilesOfTheTree(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        Path world = Files.createDirectories(dir.resolve("world"));
        var tree = new ua.zentix.almighty.documents.FileTree(dir, world, "world").tables(f);
        var agent = new ua.zentix.almighty.documents.FileAccess.Who(false, null, "gm", null, false);
        Caller console = new Caller(null, "console", null);
        String table = "{\"defaults\": {\"build\": \"guest\"}}";
        JsonObject w = new JsonObject();
        w.addProperty("action", "write");
        w.addProperty("path", "rights/mine.json");
        w.addProperty("text", table);
        RpcException refused = assertThrows(RpcException.class, () -> f.call(new Args(w.deepCopy(), gm)));
        assertEquals(403, refused.status(), "rights decide rights: the agent unasked never writes them");
        assertEquals(403, assertThrows(RpcException.class, () -> file(tree, gm, agent, w.toString())).status(), "the same writer through the tree");
        file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, w.toString());
        assertTrue(Files.exists(dir.resolve("rights/mine.json")), "written where the rights reader reads it");
        JsonObject read = file(tree, gm, agent, "{\"action\":\"read\",\"path\":\"rights/mine.json\"}");
        assertEquals(ua.zentix.almighty.documents.FileTree.version(table), read.get("version").getAsString());
        w.addProperty("text", "{\"defaults\": {\"build\": \"member\"}}");
        w.addProperty("base", "0000000000");
        RpcException stale = assertThrows(RpcException.class, () -> file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, w.toString()));
        assertEquals(409, stale.status(), "a stale base is a conflict for a table too");
        assertEquals(table, stale.details().get("text").getAsString(), "with the current text");
        w.addProperty("text", "{\"defaults\": {\"nope\": \"member\"}}");
        w.addProperty("base", read.get("version").getAsString());
        assertEquals(400, assertThrows(RpcException.class, () -> file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, w.toString())).status(),
                "the table's own validator still decides");
        // An edit is judged by the same writer on the whole text it makes.
        String set = "{\"action\":\"edit\",\"path\":\"rights/mine.json\",\"set\":";
        assertEquals(400, assertThrows(RpcException.class, () -> file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, set + "{\"defaults.nope\":\"member\"}}")).status());
        assertEquals(403, assertThrows(RpcException.class, () -> file(tree, gm, agent, set + "{\"defaults.build\":\"member\"}}")).status(), "nor does an edit go round the rights");
        assertEquals(400, assertThrows(RpcException.class, () -> file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER,
                set + "{\"defaults.build\":\"member\"},\"readers\":[\"all\"]}")).status());
        // Another write lands between an edit's reading and its writing: both stay. A write that names what it read is refused.
        int[] reads = {0};
        ua.zentix.almighty.documents.FileTree.Tables between = new ua.zentix.almighty.documents.FileTree.Tables() {
            @Override
            public JsonObject call(Args a) throws RpcException {
                JsonObject out = f.call(a);
                if (a.string("action").equals("read") && reads[0]++ == 0) {
                    JsonObject other = w.deepCopy();
                    other.remove("base");
                    other.addProperty("text", "{\"defaults\": {\"build\": \"guest\", \"area\": \"owner\"}}");
                    f.call(new Args(other, console));
                }
                return out;
            }

            @Override
            public ua.zentix.almighty.documents.FileTree.StoredAt stored(String path) {
                return f.stored(path);
            }
        };
        var busy = new ua.zentix.almighty.documents.FileTree(dir, world, "world").tables(between);
        file(busy, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, set + "{\"defaults.build\":\"member\"}}");
        assertEquals("{\"defaults\":{\"build\":\"member\",\"area\":\"owner\"}}", Files.readString(dir.resolve("rights/mine.json")));
        reads[0] = 0;
        String read2 = file(tree, gm, agent, "{\"action\":\"read\",\"path\":\"rights/mine.json\"}").get("version").getAsString();
        assertEquals(409, assertThrows(RpcException.class, () -> file(busy, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER,
                "{\"action\":\"write\",\"path\":\"rights/mine.json\",\"text\":" + new com.google.gson.JsonPrimitive(table) + ",\"base\":\"" + read2 + "\"}")).status());
        file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, "{\"action\":\"write\",\"path\":\"rights/mine.json\",\"text\":" + new com.google.gson.JsonPrimitive(table) + "}");
        JsonObject edited = file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, set + "{\"defaults.build\":\"admin\"}}");
        assertEquals("{\"defaults\":{\"build\":\"admin\"}}", Files.readString(dir.resolve("rights/mine.json")));
        assertEquals(edited.get("version").getAsString(), file(tree, gm, agent, "{\"action\":\"read\",\"path\":\"rights/mine.json\"}").get("version").getAsString());
        file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, "{\"action\":\"undo\",\"path\":\"rights/mine.json\"}");
        JsonObject hist = file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER, "{\"action\":\"history\",\"path\":\"rights/mine.json\"}");
        assertEquals(ua.zentix.almighty.documents.FileTree.version(table), hist.get("version").getAsString());
        assertTrue(file(tree, gm, agent, "{\"action\":\"list\",\"path\":\"rights/\"}").toString().contains("rights/mine.json"));
        file(tree, gm, agent, "{\"action\":\"write\",\"path\":\"notes/arena.md\",\"text\":\"The arena is at 5000 70 5000.\"}");
        assertTrue(Files.exists(dir.resolve("files/notes/arena.md")), "the game masters' files lie beside the owner's tables, never among them");
        assertEquals(400, assertThrows(RpcException.class, () -> file(tree, console, ua.zentix.almighty.documents.FileAccess.Who.SERVER,
                "{\"action\":\"purge\",\"path\":\"policy.toml\"}")).status(), "a table is never purged");
    }

    @Test
    void onPrivateTheAgentUnaskedIsNotTheOwner(@TempDir Path dir) throws Exception {
        // Private: the agent's floor is its ceiling (owner for gm), but its own initiative still gets the friction.
        String priv = "preset = \"private\"\nowners = [\"" + OWNER + "\"]\n";
        ConfigFiles f = files(dir, priv);
        RpcException wait = assertThrows(RpcException.class, () -> write(f, gm, priv.replace(OWNER.toString(), OWNER + "\", \"" + UUID.randomUUID())));
        assertEquals(202, wait.status(), "a new owner, unasked: waits for the owner");
        assertEquals(202, assertThrows(RpcException.class, () -> write(f, gm, priv + "identity = \"offline\"")).status());
        assertEquals("applied (it only restricts)", write(f, gm, priv + "[quotas]\nbuild_blocks = 5").get("how").getAsString());
    }

    @Test
    void anAgentsUndoIsBoundToTheTextItRestores(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends("[quotas]\nbuild_blocks = 999"));
        write(f, gm, friends("[quotas]\nbuild_blocks = 10"));
        JsonObject undo = new JsonObject();
        undo.addProperty("action", "undo");
        // Undoing back to the larger quota grants: it waits, and what waits is the exact text.
        assertEquals(202, assertThrows(RpcException.class, () -> f.call(new Args(undo, gm))).status());
        assertTrue(Files.readString(dir.resolve("policy.toml")).contains("build_blocks = 10"));
        assertEquals(1, Files.list(dir.resolve("policy.history")).filter(x -> x.toString().endsWith(".toml")).count(), "nothing consumed");
    }

    @Test
    void lastOwnerAndScripts(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        Caller console = new Caller(null, "console", null);
        assertEquals(409, assertThrows(RpcException.class, () -> write(f, console, "preset = \"friends\"")).status(), "last owner");
        Caller forPlayer = gm.withRequester(UUID.randomUUID());
        assertEquals(403, assertThrows(RpcException.class, () -> write(f, forPlayer, friends("[quotas]\nbuild_blocks = 1"))).status(),
                "a player's request never changes the policy");
        JsonObject s = new JsonObject();
        s.addProperty("action", "write");
        s.addProperty("path", "scripts/hello.groovy");
        s.addProperty("text", "return 1");
        assertEquals(403, assertThrows(RpcException.class, () -> f.call(new Args(s, gm))).status(), "the agent never writes scripts");
        s.addProperty("path", "../token");
        assertEquals(400, assertThrows(RpcException.class, () -> f.call(new Args(s, console))).status(), "only Almighty's own files");
    }

    @Test
    void approvedScriptsRunOnlyWhileUnchanged(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir, friends(""));
        Files.createDirectories(dir.resolve("scripts"));
        Files.writeString(dir.resolve("scripts/hello.groovy"), "return 1");
        assertEquals(403, assertThrows(RpcException.class, () -> f.scripts().code("hello")).status(), "not approved yet");
        assertNull(f.scripts().approve("hello", true));
        assertEquals("return 1", f.scripts().code("hello"));
        Files.writeString(dir.resolve("scripts/hello.groovy"), "return 2");
        assertTrue(assertThrows(RpcException.class, () -> f.scripts().code("hello")).getMessage().contains("changed"), "an edit needs a new approval");
        assertNull(f.scripts().approve("hello", false));
        assertNotNull(f.scripts().approve("nope", true));
        assertEquals(400, assertThrows(RpcException.class, () -> f.scripts().code("../token")).status());
    }

    /** /almighty owner remove takes the same rule as the file route: the last owner stays. */
    @Test
    void theCommandNeverRemovesTheLastOwner(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("policy.toml");
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        Files.writeString(file, "preset = \"friends\"\nowners = [\"" + a + "\", \"" + b + "\"]\n");
        assertNull(PolicyFile.owners(file, java.util.Set.of(a)), "one of two owners removed");
        String refused = PolicyFile.owners(file, java.util.Set.of());
        assertNotNull(refused, "the last owner removed");
        assertTrue(refused.contains("last owner"), refused);
        assertEquals(java.util.Set.of(a), Policy.parse(Files.readString(file)).owners(), "the file still has its owner");
    }

    /** Settings merge what they are given: a text made from an older one is refused, or it would take the newer setting back. */
    @Test
    void settingsMadeFromAnOlderTextAreRefused(@TempDir Path root) throws Exception {
        ConfigFiles f = files(Files.createDirectories(root.resolve("almighty")), friends(""));
        Path file = root.resolve(ua.zentix.almighty.documents.Settings.FILE);
        String read = "[journal]\nmax_days = 60\n", newer = "[journal]\nmax_days = 90\n";
        Files.writeString(file, newer);
        JsonObject w = new JsonObject();
        w.addProperty("action", "write");
        w.addProperty("path", "settings.toml");
        w.addProperty("text", read + "max_mb = 100\n");
        w.addProperty("base", ua.zentix.almighty.documents.DocumentStore.sha(read));
        assertEquals(409, assertThrows(RpcException.class, () -> f.call(new Args(w, new Caller(null, "console", null)))).status());
        assertEquals(newer, Files.readString(file));
    }
}
