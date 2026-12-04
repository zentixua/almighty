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

    /** Not listed in policy.toml: the default ceiling, admin (undo.any, never owner). */
    private static final Caller HELPER = new Caller(Agents.of(Map.of("e43helper", "h".repeat(32))).get("e43helper"), "test");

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

    /**
     * E4.3 review: an owner's document write outside any call opens a change of its own, and putting an owner-only
     * document back needs its row (the norms': almighty.file.norms, owner by default): an admin's undo.any is no way
     * around the norms' (or policy's) origin rule.
     */
    @GameTest(template = "floor", batch = "gm_documents_owner", timeoutTicks = 100)
    public static void ownerDocumentsComeBackOnlyForTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String before = gm.norms().text();
        try {
            gm.norms().write("E43: creative friends.", true);
            long change = newest(gm, "file norms.md");
            boolean refused = false;
            try {
                gm.dispatch().invoke(HELPER, "undo", params(String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change))).join();
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                // The norms' own row decides (#590, ConfigFiles.walksBack): owner by default, the request needs it.
                refused = e.status() == 403 && e.getMessage().contains("needs almighty.file.norms") && e.details().has("who_can_allow");
            }
            check(refused, "an admin cannot put the owner's norms back");
            check(gm.norms().text().equals("E43: creative friends."), "nothing changed");
            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change)).getAsJsonObject();
            check(u.getAsJsonObject("files").getAsJsonArray("restored").size() == 1, "the owner's undo restores it: " + u);
            check(gm.norms().text().equals(before), "the earlier norms are back");
        } finally {
            if (!gm.norms().text().equals(before)) gm.norms().write(before, true);
        }
        h.succeed();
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
            // Rules are lever state (E5.2): the rule goes by the action's inverse, rules.json is no file pointer of the change.
            check(u.has("rules") && u.getAsJsonObject("rules").getAsJsonArray("removed").toString().contains("e43-persisted"), "the rule removed: " + u);
            check(!u.has("files"), "rules.json is not restored as a file too: " + u);
            check(!Files.exists(rules) || !Files.readString(rules, StandardCharsets.UTF_8).contains("e43-persisted"), "the file follows");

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
        } catch (Throwable e) {
            // Failed before the undo took the rule away: it must not outlive the test (the bus is shared).
            try {
                call(gm, "rule.remove", "{\"name\":\"e43-persisted\"}");
            } catch (Exception ignored) {
                // Not there.
            }
            throw e;
        } finally {
            Files.deleteIfExists(note);
        }
        // The live rules follow; the reload runs on the server thread, at once there or as its next task (26.x).
        h.succeedWhen(() -> {
            try {
                check(!call(gm, "rules", "{}").toString().contains("e43-persisted"), "the live rules follow the restored rules.json");
            } catch (GameTestAssertException e) {
                throw e;
            } catch (Exception e) {
                throw new GameTestAssertException(e.toString());
            }
        });
    }

    /**
     * E5.2 (ADR-5): rules are lever state, undone by the action's inverse. An added rule goes (one never persisted too,
     * which no file restore could reach); a removed one comes back with its creator and is saved again; a rule replaced
     * since its change is a conflict and stays, and undoing the replacement brings the first rule back.
     */
    @GameTest(template = "floor", batch = "gm_rules_undo", timeoutTicks = 100)
    public static void undoOfARuleChangeAppliesItsInverse(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path rulesFile = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("rules.json");
        String event = Gt.BREAK_EVENT;
        try {
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e52-mem\"}", event));
            long added = newest(gm, "rule.add");
            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", added)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("removed").toString().contains("e52-mem"), "the added rule removed: " + u);
            check(!call(gm, "rules", "{}").toString().contains("e52-mem"), "a rule never persisted is gone too");

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e52-saved\",\"persist\":true}", event));
            call(gm, "rule.remove", "{\"name\":\"e52-saved\"}");
            long removed = newest(gm, "rule.remove");
            check(!Files.readString(rulesFile, StandardCharsets.UTF_8).contains("e52-saved"), "removed from rules.json");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", removed)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("restored").toString().contains("e52-saved"), "the removed rule restored: " + u);
            check(call(gm, "rules", "{}").toString().contains("e52-saved"), "the rule is live again");
            check(Files.readString(rulesFile, StandardCharsets.UTF_8).contains("e52-saved"), "and saved again");

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e52-x\"}", event));
            long first = newest(gm, "rule.add");
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e52-x\",\"every\":5}", event));
            long second = newest(gm, "rule.add");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", first)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("conflicts").size() == 1, "a rule replaced since is a conflict: " + u);
            check(call(gm, "rules", "{}").toString().contains("\"every\":5"), "the replacement stays");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", second)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("restored").toString().contains("e52-x"), "the replaced rule comes back: " + u);
            String live = call(gm, "rules", "{}").toString();
            check(live.contains("e52-x") && !live.contains("\"every\":5"), "the first rule is live again: " + live);

            // E5.2 review: a rule of the owner's (here the owner-ceiling gm's) comes back only for the owner, or an admin's
            // undo.any would make owner rules (no TTL, no re-checks).
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"event\":\"%s\",\"name\":\"e52-own\"}", event));
            call(gm, "rule.remove", "{\"name\":\"e52-own\"}");
            long ownRemoved = newest(gm, "rule.remove");
            boolean refused = false;
            try {
                gm.dispatch().invoke(HELPER, "undo", params(String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", ownRemoved))).join();
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                refused = e.status() == 403 && e.getMessage().contains("needs the owner");
            }
            check(refused, "an admin cannot bring the owner's rule back");
            check(!call(gm, "rules", "{}").toString().contains("e52-own"), "nothing came back");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", ownRemoved)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("restored").toString().contains("e52-own"), "the owner's undo brings it back: " + u);
        } finally {
            for (String n : new String[] {"e52-mem", "e52-saved", "e52-x", "e52-own"}) {
                try {
                    call(gm, "rule.remove", "{\"name\":\"" + n + "\"}");
                } catch (Exception ignored) {
                    // Not there.
                }
            }
        }
        h.succeed();
    }

    /**
     * G15 (principle 6): the owner's rights, effect and profile tables are written by {@code file} through the store,
     * validated first, listed, and walked back with history; an agent on its own initiative never writes one.
     */
    @GameTest(template = "floor", batch = "gm_documents_tables", timeoutTicks = 100)
    public static void theOwnersRightsTablesAreDocuments(GameTestHelper h) throws Exception {
        GmServer gm = GmGameTests.gm(h);
        String path = "rights/g15test.json";
        try {
            boolean bad = false;
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"defaults\\\":{\\\"nope\\\":\\\"member\\\"}}\"}", path)).join();
            } catch (ua.zentix.almighty.bridge.RpcException | java.util.concurrent.CompletionException e) {
                bad = true;
            }
            check(bad, "an unreadable table is refused, the current one stays");
            gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"defaults\\\":{\\\"rules\\\":\\\"admin\\\"}}\"}", path)).join();
            check(call(gm, "file", "{\"action\":\"list\"}").toString().contains(path), "listed");
            boolean refused = false;
            try {
                call(gm, "file", "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"\"}");
            } catch (ua.zentix.almighty.bridge.RpcException | java.util.concurrent.CompletionException e) {
                refused = true;
            }
            check(refused, "the agent unasked never writes a rights table");
            gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"defaults\\\":{\\\"rules\\\":\\\"owner\\\"}}\"}", path)).join();
            boolean undoRefused = false;
            try {
                call(gm, "file", "{\"action\":\"undo\",\"path\":\"" + path + "\"}");
            } catch (ua.zentix.almighty.bridge.RpcException | java.util.concurrent.CompletionException e) {
                undoRefused = true;
            }
            check(undoRefused, "a step back may grant: never the agent's");
            gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"undo\",\"path\":\"%s\"}", path)).join();
            String now = java.nio.file.Files.readString(ua.zentix.almighty.platform.Platform.get().configDir().resolve(Almighty.ID).resolve(path));
            check(now.contains("admin"), "the undo put the earlier text back: " + now);
        } finally {
            java.nio.file.Files.deleteIfExists(ua.zentix.almighty.platform.Platform.get().configDir().resolve(Almighty.ID).resolve(path));
        }
        h.succeed();
    }

    /**
     * VISION P6 ("Settings … change in words at any time, keep their history, can be undone … Who may change what is
     * decided by the same rights table"): the mod's own settings file, {@code almighty-common.toml}, is a document. The
     * owner's short write through {@code file} changes the one setting it names, the store keeps the earlier text as
     * history, the owner's {@code file undo} puts it back, and a builder's write is refused (403) naming the owner. That
     * the loaders then read the file again is theirs (NeoForge's config watcher, Fabric's reload check) and not timed here.
     */
    @GameTest(template = "floor", batch = "gm_documents_settings", timeoutTicks = 100)
    public static void theSettingsFileIsADocument(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Path config = ua.zentix.almighty.platform.Platform.get().configDir();
        Path file = config.resolve(ua.zentix.almighty.documents.Settings.FILE);
        check(Files.isRegularFile(file), "the loader wrote the settings file: " + file);
        String original = Files.readString(file, StandardCharsets.UTF_8);
        java.util.UUID ownerId = java.util.UUID.randomUUID(), builderId = java.util.UUID.randomUUID();
        net.minecraft.server.level.ServerPlayer owner = GmGameTests.player(h, "p6-owner", ownerId);
        net.minecraft.server.level.ServerPlayer builder = GmGameTests.player(h, "p6-builder", builderId);
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            check(gm.roles().set(builderId, "p6-builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test") == null, "role");
            ua.zentix.almighty.policy.Nodes.refresh(server);
            var store = ua.zentix.almighty.documents.DocumentStore.at(config).declare(ua.zentix.almighty.documents.Settings.FILE, false);
            int history = store.history(ua.zentix.almighty.documents.Settings.FILE).size();
            String text = call(gm, "file", "{\"action\":\"read\",\"path\":\"settings.toml\"}").getAsJsonObject().get("text").getAsString();
            int days = text.isBlank() ? 30 : ((Number) new com.electronwill.nightconfig.toml.TomlParser().parse(text)
                    .getOrElse(java.util.List.of("journal", "max_days"), 30)).intValue();
            int next = days == 29 ? 28 : 29;
            String write = String.format(Locale.ROOT, "{\"action\":\"write\",\"path\":\"settings.toml\",\"text\":\"[journal]\\nmax_days = %d\",\"for\":\"%%s\"}", next);

            String bt = GmDecideGameTests.ticket(h, gm, builder, "keep changes for a month");
            ua.zentix.almighty.bridge.RpcException e = GmDecideGameTests.refused(gm, "file", params(write, bt));
            check(e.status() == 403 && e.details() != null && e.details().get("who_can_allow").toString().contains("p6-owner"),
                    "a builder's write is refused naming the owner: " + e.getMessage() + " " + e.details());
            check(Files.readString(file, StandardCharsets.UTF_8).equals(original), "the file is as it was");

            String ot = GmDecideGameTests.ticket(h, gm, owner, "keep changes for a month");
            gm.dispatch().invoke(GM, "file", params(write, ot)).join();
            var written = new com.electronwill.nightconfig.toml.TomlParser().parse(Files.readString(file, StandardCharsets.UTF_8));
            check(((Number) written.get(java.util.List.of("journal", "max_days"))).intValue() == next, "the owner's write changes the setting: " + written);
            check(store.history(ua.zentix.almighty.documents.Settings.FILE).size() > history, "the earlier text is kept as history");

            gm.dispatch().invoke(GM, "file", params("{\"action\":\"undo\",\"path\":\"settings.toml\",\"for\":\"%s\"}", ot)).join();
            check(Files.readString(file, StandardCharsets.UTF_8).equals(original), "the owner's undo puts the earlier text back");
        } finally {
            if (!original.equals(Files.readString(file, StandardCharsets.UTF_8))) {
                Files.writeString(file, original, StandardCharsets.UTF_8);
            }
            gm.roles().set(builderId, "p6-builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            server.getPlayerList().remove(owner);
            server.getPlayerList().remove(builder);
        }
        h.succeed();
    }
}
