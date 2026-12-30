package ua.zentix.almighty.knowledge;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.ConfigFiles;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Policies;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Each GM's role (E7.2, ADR-9): templates in the jar, the owner's copy per GM through the document store, Companion by default. */
class GmRolesTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private final Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "127.0.0.1");
    private final Caller console = new Caller(null, "console", null);

    @Test
    void everyTemplateShipsAndCompanionIsTheDefault() {
        for (String t : GmRoles.TEMPLATES) {
            assertNotNull(GmRoles.template(t), t);
            assertTrue(GmRoles.template(t).startsWith("## Your role: "), t);
        }
        assertEquals(GmRoles.template("companion").strip(), GmRoles.text(null, "gm"));
        assertNull(GmRoles.path("../evil"), "an odd agent name never names a file");
    }

    @Test
    void theOwnersCopyWinsAndKeepsHistory(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("policy.toml"), "preset = \"friends\"\nowners = [\"" + OWNER + "\"]\n");
        Policies p = new Policies(dir.resolve("policy.toml"));
        assertNull(p.reload());
        ConfigFiles f = new ConfigFiles(dir, p, ua.zentix.almighty.policy.GateTest.gate(p, new ua.zentix.almighty.policy.Tickets(System::currentTimeMillis), (id, node) -> false,
                name -> false), (a, grants) -> new RpcException(202, "pending", grants));
        assertEquals(GmRoles.template("companion").strip(), GmRoles.text(dir, "chaos"), "no copy: the Companion");
        write(f, console, GmRoles.template("chaos"));
        assertTrue(GmRoles.text(dir, "chaos").startsWith("## Your role: Chaos"), "the owner's copy");
        assertEquals(GmRoles.template("companion").strip(), GmRoles.text(dir, "gm"), "only that GM's");
        write(f, console, "## Your role: Chaos, softer\nA gentler trickster.");
        assertEquals(403, assertThrows(RpcException.class, () -> write(f, gm, "## Your role: anything")).status(), "only the owner writes a role");
        JsonObject undo = new JsonObject();
        undo.addProperty("action", "undo");
        undo.addProperty("path", "roles/chaos.md");
        f.call(new Args(undo, console));
        assertTrue(GmRoles.text(dir, "chaos").startsWith("## Your role: Chaos\n"), "undo walks back to the template copy");
        write(f, console, "");
        assertEquals(GmRoles.template("companion").strip(), GmRoles.text(dir, "chaos"), "an empty text: the Companion again");
    }

    private static void write(ConfigFiles f, Caller as, String text) throws RpcException {
        JsonObject p = new JsonObject();
        p.addProperty("action", "write");
        p.addProperty("path", "roles/chaos.md");
        p.addProperty("text", text);
        f.call(new Args(p, as));
    }

    /** G8 (#376): every template is readable by the GM in one note, which says how the owner's choice is written. */
    @Test
    void theTemplatesAreANoteTheGmReads(@TempDir Path dir) {
        String text = GmRoles.templatesNote().doc().body();
        for (String t : GmRoles.TEMPLATES) assertTrue(text.contains(GmRoles.template(t).strip().lines().findFirst().orElseThrow()), t);
        assertTrue(text.contains("roles/<agent>.md"), "how the owner picks one");
        var notes = Knowledge.ordered(java.util.List.of(), "role");
        assertTrue(notes.stream().anyMatch(n -> n.id().equals(GmRoles.NOTE_ID)), "served beside the base");
    }
}
