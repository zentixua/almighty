package ua.zentix.almighty.policy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.policy.rights.MethodDefaults;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** E2.3: method defaults are data; the owner's files change them; engine and policy.approve stay the owner's. */
class MethodDefaultsTest {
    @TempDir
    Path dir;

    @AfterEach
    void reset() {
        MethodDefaults.reset();
    }

    @Test
    void theModsRowsCoverEveryNode() {
        for (Node n : Node.values()) assertEquals(MethodDefaults.builtIn(n), n.defaultRole(), n.id());
        assertEquals(Role.OWNER, Node.ENGINE.defaultRole());
        assertEquals(Role.OWNER, Node.POLICY_APPROVE.defaultRole(), "approving policy is its own right, the owner's by default");
        assertEquals(Role.ADMIN, Node.APPROVE.defaultRole());
        assertEquals(Role.MEMBER, Node.BUILD.defaultRole());
    }

    @Test
    void theOwnersFilesWinAndBumpTheChanges() throws Exception {
        Files.writeString(dir.resolve("a.json"), "{\"defaults\": {\"web.read\": \"guest\", \"engine\": \"admin\", \"nope\": \"guest\", \"build\": \"god\"}}");
        Files.writeString(dir.resolve("b.json"), "{\"defaults\": {\"web.read\": \"builder\"}}");
        long before = Policies.CHANGES.get();
        MethodDefaults.load(null, dir);
        assertTrue(Policies.CHANGES.get() > before, "the table and cached answers follow");
        assertEquals(Role.BUILDER, Node.WEB_READ.defaultRole(), "a later file wins");
        assertEquals("config:b.json", MethodDefaults.get(Node.WEB_READ).source());
        assertEquals(Role.ADMIN, Node.ENGINE.defaultRole(), "the owner may lower engine in their own file");
        assertEquals(Role.MEMBER, Node.BUILD.defaultRole(), "a bad role is skipped");
        assertTrue(MethodDefaults.errors().stream().anyMatch(e -> e.contains("unknown node nope")), MethodDefaults.errors().toString());
        assertTrue(MethodDefaults.errors().stream().anyMatch(e -> e.contains("build: a role is")), MethodDefaults.errors().toString());
        assertEquals(Role.OWNER, MethodDefaults.builtIn(Node.ENGINE), "a click's bound stays the mod's");
        MethodDefaults.reset();
        assertEquals(Role.MEMBER, Node.WEB_READ.defaultRole(), "a stop puts back the mod's rows");
    }

    @Test
    void aDatapackNeverLowersAnAdminsOrOwnersNode() {
        java.util.Map<Node, MethodDefaults.Default> into = new java.util.EnumMap<>(Node.class);
        java.util.List<String> errs = new java.util.ArrayList<>();
        java.util.Map<Node, MethodDefaults.Default> mod = new java.util.EnumMap<>(Node.class);
        for (Node n : Node.values()) mod.put(n, MethodDefaults.get(n));
        MethodDefaults.apply(into, mod, "pack:x", "{\"defaults\": {\"engine\": \"admin\", \"policy.approve\": \"builder\", \"observe.players\": \"guest\", \"audit\": \"owner\", \"web.read\": \"guest\"}}", false, errs);
        assertEquals(java.util.Set.of(Node.WEB_READ, Node.AUDIT), into.keySet(), "web.read lowered, audit raised: " + errs);
        assertEquals(3, errs.size(), "engine, policy.approve, observe.players: " + errs);
    }

    /** E4.5: who may change which of Almighty's files is a row, the owner's by default; only the owner's files lower it. */
    @Test
    void fileAreasAreTheOwnersRows() {
        for (Node n : Node.values()) if (n.id().startsWith("file.")) assertEquals(Role.OWNER, n.defaultRole(), n.id());
        java.util.Map<Node, MethodDefaults.Default> into = new java.util.EnumMap<>(Node.class);
        java.util.Map<Node, MethodDefaults.Default> mod = new java.util.EnumMap<>(Node.class);
        for (Node n : Node.values()) mod.put(n, MethodDefaults.get(n));
        java.util.List<String> errs = new java.util.ArrayList<>();
        MethodDefaults.apply(into, mod, "pack:x", "{\"defaults\": {\"file.notes\": \"builder\"}}", false, errs);
        assertTrue(into.isEmpty() && errs.size() == 1, "a datapack cannot lower file.notes: " + errs);
        MethodDefaults.apply(into, mod, "config:x", "{\"defaults\": {\"file.notes\": \"builder\"}}", true, errs);
        assertEquals(Role.BUILDER, into.get(Node.FILE_NOTES).role(), "the owner's file can");
        assertEquals(Node.FILE_NOTES, ConfigFiles.area("notes/farm.md"));
        assertEquals(Node.FILE_SCRIPTS, ConfigFiles.area("scripts/approved.json"));
        assertEquals(Node.FILE_GRANTS, ConfigFiles.area("kind-grants.json"));
        assertEquals(Node.FILE_POLICY, ConfigFiles.area("policy.toml"));
    }
}
