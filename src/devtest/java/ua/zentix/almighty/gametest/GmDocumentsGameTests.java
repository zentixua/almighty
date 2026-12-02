package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * Change records point at document history (E4.3, ADR-7): an agent's call that writes a document lists it in its
 * change, and {@code undo {change}} puts the file back through the store and the live state follows; a hand edit
 * since is a conflict that keeps the edit; the document's own history does not depend on the journal.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmDocumentsGameTests {
    private GmDocumentsGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static JsonElement call(GmServer gm, String method, String json) throws Exception {
        return gm.dispatch().invoke(GM, method, params(json)).join();
    }

    /** The newest change of {@code method} (this batch's own: its note and rule names are unique). */
    private static long newest(GmServer gm, String method) {
        for (JsonElement e : gm.journal().list(50)) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("method").getAsString().equals(method)) return o.get("id").getAsLong();
        }
        throw new GameTestAssertException("no change of " + method);
    }

    @GameTest(template = "floor", batch = "gm_documents_undo", timeoutTicks = 200)
    public static void undoOfAChangeRestoresItsDocuments(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path almighty = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty");
        Path note = almighty.resolve("notes").resolve("e43-doc.md");
        Path rules = almighty.resolve("rules.json");
        try {
            call(gm, "notes", "{\"id\":\"world:e43-doc\",\"text\":\"The farm is at 10 64 10.\"}");
            call(gm, "notes", "{\"id\":\"world:e43-doc\",\"text\":\"The farm moved to 50 64 50.\"}");
            long noteChange = newest(gm, "notes");
            check(gm.journal().describe(noteChange) != null, "a change that wrote only a document is kept: " + noteChange);

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e43-persisted\",\"persist\":true}", Gt.BREAK_EVENT));
            long ruleChange = newest(gm, "rule.add");
            check(Files.readString(rules, StandardCharsets.UTF_8).contains("e43-persisted"), "the rule is saved");

            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", noteChange)).getAsJsonObject();
            check(u.has("files") && u.getAsJsonObject("files").getAsJsonArray("restored").toString().contains("notes/e43-doc.md"), "the note restored: " + u);
            check(Files.readString(note, StandardCharsets.UTF_8).contains("10 64 10"), "the note's earlier text is back");

            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", ruleChange)).getAsJsonObject();
            check(u.getAsJsonObject("files").getAsJsonArray("restored").toString().contains("rules.json"), "rules.json restored: " + u);
            // No rules.json before the rule: the undo removes it again.
            check(!Files.exists(rules) || !Files.readString(rules, StandardCharsets.UTF_8).contains("e43-persisted"), "the file follows");
            check(!call(gm, "rules", "{}").toString().contains("e43-persisted"), "and the live rules follow: " + call(gm, "rules", "{}"));

            // A hand edit since: a conflict, and the edit stays.
            call(gm, "notes", "{\"id\":\"world:e43-doc\",\"text\":\"The farm is gone.\"}");
            long third = newest(gm, "notes");
            Files.writeString(note, "Edited by hand.\n", StandardCharsets.UTF_8);
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", third)).getAsJsonObject();
            check(u.getAsJsonObject("files").getAsJsonArray("conflicts").size() == 1, "a hand edit since is a conflict: " + u);
            check(Files.readString(note, StandardCharsets.UTF_8).startsWith("Edited by hand."), "the hand edit stays");

            // The journal dropping a change's pointers leaves the document's own history.
            Files.deleteIfExists(almighty.resolve("changes").resolve(third + ".files.json"));
            try (var s = Files.list(almighty.resolve("notes").resolve("e43-doc.history"))) {
                check(s.filter(p -> p.toString().endsWith(".md")).count() >= 3, "the note's history is the store's, not the journal's");
            }
        } finally {
            try {
                call(gm, "rule.remove", "{\"name\":\"e43-persisted\"}");
            } catch (Exception ignored) {
                // Undone already.
            }
            Files.deleteIfExists(note);
        }
        h.succeed();
    }
}
