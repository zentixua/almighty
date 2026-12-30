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
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E4.2: every writer of Almighty's documents goes through the store: each write leaves a history entry and
 * {@code file {action: "undo", path}} puts the earlier text back and the live state follows (owner only).
 */
class DocumentWritersTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "127.0.0.1");
    private final Caller console = new Caller(null, "console", null);
    private final AtomicLong now = new AtomicLong(1_000_000);

    private ConfigFiles files(Path dir) throws Exception {
        Files.writeString(dir.resolve("policy.toml"), "preset = \"friends\"\nowners = [\"" + OWNER + "\"]\n");
        Policies p = new Policies(dir.resolve("policy.toml"));
        assertNull(p.reload());
        Gate gate = GateTest.gate(p, new ua.zentix.almighty.policy.Tickets(System::currentTimeMillis), (id, node) -> false, name -> false);
        return new ConfigFiles(dir, p, gate, (a, grants) -> new RpcException(202, "pending", grants));
    }

    private static JsonObject call(ConfigFiles f, Caller as, String action, String path, String text) throws RpcException {
        JsonObject p = new JsonObject();
        p.addProperty("action", action);
        p.addProperty("path", path);
        if (text != null) p.addProperty("text", text);
        return f.call(new Args(p, as));
    }

    @Test
    void ownerRolesAndScriptsKeepHistoryAndUndo(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir);
        call(f, console, "write", "roles/arena.md", "first");
        call(f, console, "write", "roles/arena.md", "second");
        assertEquals(2, Files.list(dir.resolve("roles/arena.history")).filter(x -> x.toString().endsWith(".md")).count(), "'none' and the first text");
        assertEquals(403, assertThrows(RpcException.class, () -> call(f, gm, "undo", "roles/arena.md", null)).status(), "only the owner");
        call(f, console, "undo", "roles/arena.md", null);
        assertEquals("first", Files.readString(dir.resolve("roles/arena.md")));
        call(f, console, "write", "roles/arena.md", "");
        assertFalse(Files.exists(dir.resolve("roles/arena.md")), "an empty text removes it");
        call(f, console, "undo", "roles/arena.md", null);
        assertEquals("first", Files.readString(dir.resolve("roles/arena.md")), "a removal is walked back too");

        call(f, console, "write", "scripts/hello.groovy", "return 1");
        call(f, console, "write", "scripts/hello.groovy", "return 2");
        call(f, console, "undo", "scripts/hello.groovy", null);
        assertEquals("return 1", Files.readString(dir.resolve("scripts/hello.groovy")));
    }

    @Test
    void scriptApprovalsAreADocument(@TempDir Path dir) throws Exception {
        ConfigFiles f = files(dir);
        call(f, console, "write", "scripts/hello.groovy", "return 1");
        assertNull(f.scripts().approve("hello", true));
        assertEquals("return 1", f.scripts().code("hello"));
        assertNull(f.scripts().approve("hello", false));
        assertEquals(403, assertThrows(RpcException.class, () -> f.scripts().code("hello")).status());
        assertEquals(403, assertThrows(RpcException.class, () -> call(f, gm, "undo", "scripts/approved.json", null)).status(), "a step back may grant");
        assertEquals(400, assertThrows(RpcException.class, () -> call(f, console, "write", "scripts/approved.json", "{}")).status());
        call(f, console, "undo", "scripts/approved.json", null);
        assertEquals("return 1", f.scripts().code("hello"), "the revoke walked back: the SHA pin still binds the file");
        call(f, console, "write", "scripts/hello.groovy", "return 2");
        assertEquals(403, assertThrows(RpcException.class, () -> f.scripts().code("hello")).status(), "an edit still needs a new approval");
    }

    @Test
    void rolesAndGrantsUndoAndTheLiveStateFollows(@TempDir Path dir) throws Exception {
        var store = ua.zentix.almighty.documents.DocumentStore.at(dir);
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        UUID bob = UUID.randomUUID();
        assertNull(roles.set(bob, "Bob", Role.BUILDER, Duration.ofHours(2), Role.OWNER, "Artem"));
        assertNull(roles.set(bob, "Bob", Role.MEMBER, Duration.ofHours(2), Role.OWNER, "Artem"));
        assertEquals(Role.MEMBER, roles.of(bob));
        store.undo("roles.json");
        assertEquals(Role.BUILDER, roles.of(bob), "the earlier role is back and live");

        assertNull(roles.grantKind(Node.AREA, Role.MEMBER, now.get() + 3_600_000, "Artem"));
        assertTrue(roles.kindHeld(Node.AREA, Role.MEMBER));
        store.undo("kind-grants.json");
        assertFalse(roles.kindHeld(Node.AREA, Role.MEMBER), "the grant walked back is gone live");
    }

    @Test
    void worldTomlAndWorldNotesKeepHistory(@TempDir Path world) throws Exception {
        Path toml = world.resolve("world.toml");
        new Profiles.Loaded(null, world.resolve("config").resolve("world.toml"), toml);
        Setup.write(toml, new Setup.World("survival-friends", true, false));
        Setup.write(toml, new Setup.World("creative-friends", false, false));
        assertEquals(2, Setup.store(toml).history("world.toml").size());
        assertEquals("creative-friends", Setup.world(toml).profile());
        Setup.store(toml).undo("world.toml");
        assertEquals("survival-friends", Setup.world(toml).profile());

        // WP5: the game masters' files go through the same store (history beside each file, never listed as a file).
        var tree = new ua.zentix.almighty.documents.FileTree(world.resolve("config"), world, "world");
        com.google.gson.JsonObject w = new com.google.gson.JsonObject();
        w.addProperty("action", "write");
        w.addProperty("path", "world/farm.md");
        w.addProperty("text", "The farm is at 10 64 10.");
        tree.call(new ua.zentix.almighty.bridge.Args(w, ua.zentix.almighty.bridge.Caller.INTERNAL), ua.zentix.almighty.documents.FileAccess.Who.SERVER).join();
        w.addProperty("text", "The farm moved to 50 64 50.");
        tree.call(new ua.zentix.almighty.bridge.Args(w, ua.zentix.almighty.bridge.Caller.INTERNAL), ua.zentix.almighty.documents.FileAccess.Who.SERVER).join();
        assertEquals(2, Files.list(world.resolve("files/world/farm.history")).filter(x -> x.toString().endsWith(".md")).count(), "'none' and the first text");
        com.google.gson.JsonObject l = new com.google.gson.JsonObject();
        l.addProperty("action", "list");
        var listed = tree.call(new ua.zentix.almighty.bridge.Args(l, ua.zentix.almighty.bridge.Caller.INTERNAL), ua.zentix.almighty.documents.FileAccess.Who.SERVER)
                .join().getAsJsonObject().getAsJsonArray("files");
        assertEquals(1, listed.size(), "the history is never listed as a file: " + listed);
    }
}
