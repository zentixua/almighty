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
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Change records point at document history: an agent's call that writes a document lists it in its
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
     * An owner's document write outside any call opens a change of its own, and putting an owner-only
     * document back needs its row (the norms': almighty.file.norms, owner by default): an admin's undo.any is no way
     * around the norms' (or policy's) origin rule.
     */
    @GameTest(template = "floor", batch = "gm_documents_owner", timeoutTicks = 100)
    public static void ownerDocumentsComeBackOnlyForTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String before = gm.norms().text();
        try {
            gm.norms().write("E43: creative friends.", true, false);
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
            if (!gm.norms().text().equals(before)) gm.norms().write(before, true, false);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_documents_undo", timeoutTicks = 200)
    public static void undoOfAChangeRestoresItsDocuments(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path almighty = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty");
        Path note = almighty.resolve("files").resolve("world").resolve("e43-doc.md");
        Path rules = almighty.resolve("rules.json");
        try {
            call(gm, "file", "{\"action\":\"write\",\"path\":\"world/e43-doc.md\",\"text\":\"The farm is at 10 64 10.\"}");
            call(gm, "file", "{\"action\":\"write\",\"path\":\"world/e43-doc.md\",\"text\":\"The farm moved to 50 64 50.\"}");
            long noteChange = newest(gm, "file");
            check(gm.journal().describe(noteChange) != null, "a change that wrote only a document is kept: " + noteChange);

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e43-persisted\",\"persist\":true,\"then\":[" + Gt.EMIT + "]}", Gt.BREAK_EVENT));
            long ruleChange = newest(gm, "rule.add");
            check(Files.readString(rules, StandardCharsets.UTF_8).contains("e43-persisted"), "the rule is saved");

            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", noteChange)).getAsJsonObject();
            check(u.has("files") && u.getAsJsonObject("files").getAsJsonArray("restored").toString().contains("files/world/e43-doc.md"), "the note restored: " + u);
            check(Files.readString(note, StandardCharsets.UTF_8).contains("10 64 10"), "the note's earlier text is back");

            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", ruleChange)).getAsJsonObject();
            // Rules are lever state: the rule goes by the action's inverse, rules.json is no file pointer of the change.
            check(u.has("rules") && u.getAsJsonObject("rules").getAsJsonArray("removed").toString().contains("e43-persisted"), "the rule removed: " + u);
            check(!u.has("files"), "rules.json is not restored as a file too: " + u);
            check(!Files.exists(rules) || !Files.readString(rules, StandardCharsets.UTF_8).contains("e43-persisted"), "the file follows");

            // A hand edit since: a conflict, and the edit stays.
            call(gm, "file", "{\"action\":\"write\",\"path\":\"world/e43-doc.md\",\"text\":\"The farm is gone.\"}");
            long third = newest(gm, "file");
            Files.writeString(note, "Edited by hand.\n", StandardCharsets.UTF_8);
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", third)).getAsJsonObject();
            check(u.getAsJsonObject("files").getAsJsonArray("conflicts").size() == 1, "a hand edit since is a conflict: " + u);
            check(Files.readString(note, StandardCharsets.UTF_8).startsWith("Edited by hand."), "the hand edit stays");

            // The journal dropping a change's pointers leaves the document's own history.
            Files.deleteIfExists(almighty.resolve("changes").resolve(third + ".files.json"));
            try (var s = Files.list(note.resolveSibling("e43-doc.history"))) {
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
            purge(gm, "world/e43-doc.md");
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
     * Rules are lever state, undone by the action's inverse. An added rule goes (one never persisted too,
     * which no file restore could reach); a removed one comes back with its creator and is saved again; a rule replaced
     * since its change is a conflict and stays, and undoing the replacement brings the first rule back.
     */
    @GameTest(template = "floor", batch = "gm_rules_undo", timeoutTicks = 100)
    public static void undoOfARuleChangeAppliesItsInverse(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path rulesFile = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("rules.json");
        String event = Gt.BREAK_EVENT;
        try {
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e52-mem\",\"persist\":false,\"then\":[" + Gt.EMIT + "]}", event));
            long added = newest(gm, "rule.add");
            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", added)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("removed").toString().contains("e52-mem"), "the added rule removed: " + u);
            check(!call(gm, "rules", "{}").toString().contains("e52-mem"), "a rule never persisted is gone too");

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e52-saved\",\"persist\":true,\"then\":[" + Gt.EMIT + "]}", event));
            call(gm, "rule.remove", "{\"name\":\"e52-saved\"}");
            long removed = newest(gm, "rule.remove");
            check(!Files.readString(rulesFile, StandardCharsets.UTF_8).contains("e52-saved"), "removed from rules.json");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", removed)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("restored").toString().contains("e52-saved"), "the removed rule restored: " + u);
            check(call(gm, "rules", "{}").toString().contains("e52-saved"), "the rule is live again");
            check(Files.readString(rulesFile, StandardCharsets.UTF_8).contains("e52-saved"), "and saved again");

            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e52-x\",\"then\":[" + Gt.EMIT + "]}", event));
            long first = newest(gm, "rule.add");
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e52-x\",\"every\":5,\"then\":[" + Gt.EMIT + "]}", event));
            long second = newest(gm, "rule.add");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", first)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("conflicts").size() == 1, "a rule replaced since is a conflict: " + u);
            check(call(gm, "rules", "{}").toString().contains("\"every\":5"), "the replacement stays");
            u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", second)).getAsJsonObject();
            check(u.getAsJsonObject("rules").getAsJsonArray("restored").toString().contains("e52-x"), "the replaced rule comes back: " + u);
            String live = call(gm, "rules", "{}").toString();
            check(live.contains("e52-x") && !live.contains("\"every\":5"), "the first rule is live again: " + live);

            // A rule of the owner's (here the owner-ceiling gm's) comes back only for the owner, or an admin's
            // undo.any would make owner rules (no TTL, no re-checks).
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"e52-own\",\"then\":[" + Gt.EMIT + "]}", event));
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
     * The owner's rights, effect and profile tables are written by {@code file} through the store,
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

            // A file from an earlier version, on either loader: what this one no longer has stands in nobody's way.
            var old = new com.electronwill.nightconfig.toml.TomlParser().parse(original);
            old.set(java.util.List.of("work", "jobs_per_worker"), 8);
            old.set(java.util.List.of("dropped", "some_ms"), 5);
            Files.writeString(file, new com.electronwill.nightconfig.toml.TomlWriter().writeToString(old), StandardCharsets.UTF_8);
            gm.dispatch().invoke(GM, "file", params(write, ot)).join();
            written = new com.electronwill.nightconfig.toml.TomlParser().parse(Files.readString(file, StandardCharsets.UTF_8));
            check(((Number) written.get(java.util.List.of("journal", "max_days"))).intValue() == next, "a setting that is gone stops no change: " + written);
            JsonObject told = gm.dispatch().invoke(GM, "file", params(write.replace("[journal]", "[work]\\njobs_per_worker = 9\\n[journal]"), ot)).join().getAsJsonObject();
            check(told.get("passed_over").toString().contains("work.jobs_per_scope holds in its place"), "and is named: " + told);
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

    /** The game master's own call to a file, as {@code who} (an agent, or a mind under it). */
    private static JsonObject file(GmServer gm, Caller who, String json) throws Exception {
        if (who.mind() != null) GmGameTests.mind(gm, who.mind());
        return gm.dispatch().invoke(who, "file", params(json)).join().getAsJsonObject();
    }

    /** The status of a refused file call (0: it ran). */
    private static int refused(GmServer gm, Caller who, String json) {
        if (who.mind() != null) GmGameTests.mind(gm, who.mind());
        try {
            gm.dispatch().invoke(who, "file", params(json)).join();
            return 0;
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            return e.status();
        } catch (java.util.concurrent.CompletionException e) {
            return e.getCause() instanceof ua.zentix.almighty.bridge.RpcException r ? r.status() : -1;
        }
    }

    /** Removes a test's file for good (the console is the owner). */
    private static void purge(GmServer gm, String path) {
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"purge\",\"path\":\"" + path + "\"}")).join();
        } catch (Exception ignored) {
            // Not there.
        }
    }

    private static final Caller HOST_MIND = GM.withMind("wp5-raid-host");
    private static final Caller OTHER_MIND = GM.withMind("wp5-companion");

    /**
     * The file tool says "every write is journaled and undoable": a mind's write is listed in its call's change, undo {change}
     * puts the earlier version back, and file {action: undo} walks back one version too; the version a read gives is a
     * write's base, and a stale base is a 409 with the current text.
     */
    @GameTest(template = "floor", batch = "gm_files_undo", timeoutTicks = 100)
    public static void aFileWriteIsUndoneWithItsChange(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/wp5-undo/state.json";
        try {
            JsonObject one = file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"{\\\"round\\\":1}\",\"base\":\"new\"}");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"{\\\"round\\\":2}\",\"base\":\"" + one.get("version").getAsString() + "\"}");
            long change = newest(gm, "file");
            check(refused(gm, OTHER_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"x\",\"base\":\"" + one.get("version").getAsString() + "\"}") == 409,
                    "a stale base is a conflict");
            JsonObject u = call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change)).getAsJsonObject();
            check(u.has("files") && u.getAsJsonObject("files").getAsJsonArray("restored").toString().contains(path), "the file restored: " + u);
            check(file(gm, OTHER_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString().equals("{\"round\":1}"),
                    "the earlier version is back");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"{\\\"round\\\":3}\"}");
            file(gm, HOST_MIND, "{\"action\":\"undo\",\"path\":\"" + path + "\"}");
            check(file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString().equals("{\"round\":1}"),
                    "file undo walks back one version");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /**
     * The file tool says "someone outside readers cannot read it, a mind included": a private file is unreadable to another
     * mind and to another agent, and list and search never show its name; its own reader reads it.
     */
    @GameTest(template = "floor", batch = "gm_files_private", timeoutTicks = 100)
    public static void aPrivateFileIsUnreadableToAnotherMindOrAgent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/wp5-raid/roles/bob.md";
        try {
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"wp5zebra: Bob is the traitor.\",\"readers\":[\"wp5-raid-host\"]}");
            check(refused(gm, OTHER_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}") == 404, "another mind cannot read it");
            check(refused(gm, HELPER, "{\"action\":\"read\",\"path\":\"" + path + "\"}") == 404, "another agent cannot read it");
            check(refused(gm, GM, "{\"action\":\"read\",\"path\":\"" + path + "\"}") == 404, "the agent the mind runs under cannot either");
            check(!file(gm, OTHER_MIND, "{\"action\":\"list\",\"path\":\"games/wp5-raid/\"}").toString().contains("bob.md"), "list hides its name");
            check(!file(gm, HELPER, "{\"action\":\"search\",\"query\":\"wp5zebra\"}").toString().contains("bob.md"), "search hides its name");
            check(file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString().contains("traitor"), "its reader reads it");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /**
     * file: "notes/, skills/, memory/ ... are the server's and outlive a world": what a mind writes here is read and
     * walked back on the next map, its change here still undoes, and a purge on the
     * next map leaves this world's journal nothing to bring back.
     */
    @GameTest(template = "floor", batch = "gm_files_next_world", timeoutTicks = 100)
    public static void theServersFilesOutliveAWorld(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path next = Files.createTempDirectory("almighty-next");
        var map = new ua.zentix.almighty.documents.FileTree(gm.files().dir(), next, "next");
        String memory = "memory/p3-ann/likes.md", skill = "skills/p3-raid.md", note = "notes/p3-house.md";
        try {
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + skill + "\",\"text\":\"---\\nname: p3-raid\\ndescription: a raid\\n---\\n1. Start.\"}");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + note + "\",\"text\":\"The house.\"}");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + memory + "\",\"text\":\"Boats.\"}");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + memory + "\",\"text\":\"Trains.\"}");
            long second = newest(gm, "file");
            for (String p : new String[] {skill, note, memory}) check(on(map, "read", p).has("world"), "read on the next map, which says whose it is: " + p);
            check(undoAs(gm, HOST_MIND, second) == 0 && on(map, "read", memory).get("text").getAsString().equals("Boats."), "undo {change} reaches the server's file");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + memory + "\",\"text\":\"\"}");
            long removed = newest(gm, "file");
            on(map, "undo", memory);
            check(file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + memory + "\"}").get("text").getAsString().equals("Boats."), "walked back on the next map");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + memory + "\",\"text\":\"\"}");
            on(map, "purge", memory);
            for (long c : new long[] {newest(gm, "file"), removed}) undoAs(gm, GM, c);
            check(refused(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + memory + "\"}") == 404, "forgotten on one map, no undo on another brings it back");
        } finally {
            for (String p : new String[] {skill, note, memory}) purge(gm, p);
            org.apache.commons.io.FileUtils.deleteQuietly(next.toFile());
        }
        h.succeed();
    }

    /**
     * file: "every write is journaled and undoable": also past the {@code DocumentStore.KEEP} versions {@code file undo}
     * walks back, as when one game saves its state all evening.
     */
    @GameTest(template = "floor", batch = "gm_files_many_writes", timeoutTicks = 200)
    public static void aLongChainOfWritesIsUndoneWhole(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/p3-long/state.json";
        int writes = ua.zentix.almighty.documents.DocumentStore.KEEP + 10;
        java.util.List<Long> changes = new java.util.ArrayList<>();
        try {
            for (int i = 0; i < writes; i++) {
                file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"round " + i + "\"}");
                changes.add(newest(gm, "file"));
            }
            for (int i = writes - 1; i > 0; i--) {
                check(undoAs(gm, HOST_MIND, changes.get(i)) == 0, "change " + i + " undoes");
                String now = file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString();
                check(now.equals("round " + (i - 1)), "back to round " + (i - 1) + ", not " + now);
            }
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /** A file call on another map's tree, as the server. */
    private static JsonObject on(ua.zentix.almighty.documents.FileTree tree, String action, String path) throws Exception {
        return tree.call(new ua.zentix.almighty.bridge.Args(params("{\"action\":\"%s\",\"path\":\"%s\"}", action, path), Caller.INTERNAL),
                ua.zentix.almighty.documents.FileAccess.Who.SERVER).join().getAsJsonObject();
    }

    /** The file tool says "skills/<name>.md ... that any mind can find and run later": a skill one mind saved, another finds by search. */
    @GameTest(template = "floor", batch = "gm_files_skill", timeoutTicks = 100)
    public static void aSkillFileIsFoundBySearch(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "skills/wp5-hide-and-seek.md";
        try {
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"---\\nname: wp5-hide-and-seek\\n"
                    + "description: wp5 hide and seek for a group, a seeker counts at spawn\\nparameters: players, area\\n---\\n1. Pick a seeker.\"}");
            JsonObject found = file(gm, OTHER_MIND, "{\"action\":\"search\",\"query\":\"wp5 hide seek\",\"path\":\"skills/\"}");
            check(found.toString().contains(path), "another mind finds it: " + found);
            JsonObject listed = file(gm, HELPER, "{\"action\":\"list\",\"path\":\"skills/\"}");
            check(listed.toString().contains("a seeker counts at spawn"), "listed with its description: " + listed);
            check(refused(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"skills/wp5-bare.md\",\"text\":\"Just steps.\"}") == 400,
                    "a skill without its front matter is refused");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /**
     * The file tool says "the server's own tables (rights/, policy)": the owner's tables are paths of the same tool and stay the
     * owner's: a mind or agent unasked writes no rights, effect or profile table and not the settings, readers do not
     * open one, and none is purged; the manual is read-only.
     */
    @GameTest(template = "floor", batch = "gm_files_tables", timeoutTicks = 100)
    public static void ownerTablesStayOwnerOnly(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        for (String path : new String[]{"rights/wp5.json", "effects/wp5.json", "profiles/wp5.toml", "settings.toml", "scripts/wp5.groovy"}) {
            check(refused(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"{}\"}") == 403, "a mind wrote " + path);
        }
        check(!java.nio.file.Files.exists(gm.files().dir().resolve("rights").resolve("wp5.json")), "nothing written");
        check(refused(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"rights/wp5.json\",\"text\":\"{}\",\"readers\":[\"all\"]}") == 400,
                "readers do not open a table");
        check(refused(gm, HOST_MIND, "{\"action\":\"purge\",\"path\":\"policy.toml\"}") == 400, "a table is not purged");
        check(file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"policy.toml\"}").has("version"), "a table reads with its version");
        // Game 07.12 (C): the mod's settings file is one of the tables a mind lists and searches, by its real reader.
        check(file(gm, HOST_MIND, "{\"action\":\"list\"}").toString().contains("\"settings.toml\""), "the root lists settings.toml");
        JsonObject found = file(gm, HOST_MIND, "{\"action\":\"search\",\"query\":\"quiet_s\"}");
        check(found.toString().contains("\"path\":\"settings.toml\""), "search finds a setting by its key: " + found);
        JsonObject inOne = file(gm, HOST_MIND, "{\"action\":\"search\",\"path\":\"settings.toml\",\"query\":\"quiet_s\"}");
        check(inOne.toString().contains("quiet_s"), "a search of one table searches it: " + inOne);
        JsonObject manual = file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"notes/almighty/game_master.md\"}");
        check(!manual.get("text").getAsString().isBlank(), "the manual: " + manual);
        check(refused(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"notes/almighty/game_master.md\",\"text\":\"x\"}") == 403,
                "the manual is read-only");
        h.succeed();
    }

    /** An undo as {@code who}; its status when refused (0: it ran). */
    private static int undoAs(GmServer gm, Caller who, long change) {
        if (who.mind() != null) GmGameTests.mind(gm, who.mind());
        try {
            gm.dispatch().invoke(who, "undo", params(String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change))).join();
            return 0;
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            return e.status();
        } catch (java.util.concurrent.CompletionException e) {
            return e.getCause() instanceof ua.zentix.almighty.bridge.RpcException r ? r.status() : -1;
        }
    }

    /**
     * The file tool says "someone outside readers cannot read it, a mind included": the journal's undo is no way
     * around a file's readers. Another mind's undo of the change that made a file private (its earlier metadata public)
     * is refused and the file stays unreadable to it; a writer of the file undoes it.
     */
    @GameTest(template = "floor", batch = "gm_files_undo_private", timeoutTicks = 100)
    public static void anUndoNeverOpensAPrivateFile(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/wp5-reveal/role.md";
        try {
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"A draft.\"}");
            file(gm, HOST_MIND, "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"Bob is the wolf.\",\"readers\":[\"wp5-raid-host\"]}");
            long closed = newest(gm, "file");
            check(undoAs(gm, OTHER_MIND, closed) == 403, "another mind's undo is refused");
            check(undoAs(gm, HELPER, closed) == 403, "another agent's too");
            check(refused(gm, OTHER_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}") == 404, "still private");
            check(undoAs(gm, HOST_MIND, closed) == 0, "its writer undoes it");
            check(file(gm, OTHER_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString().equals("A draft."),
                    "the earlier, open version is back");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /** A mind undoes its own changes one after the other, also across the write that tied a name to the player who joined meanwhile. */
    @GameTest(template = "floor", batch = "gm_files_undo_names", timeoutTicks = 100)
    public static void undosWalkBackAcrossTheWriteThatTiedAName(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "undo-names", path = "memory/undo-names/likes.md", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"%s\",\"subject\":\"" + name + "\"}";
        var before = gm.policies().current();
        net.minecraft.server.level.ServerPlayer p = null;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            file(gm, HOST_MIND, write.formatted("Boats."));
            long first = newest(gm, "file");
            p = GmGameTests.player(h, name, java.util.UUID.randomUUID());
            file(gm, HOST_MIND, write.formatted("Trains."));
            check(undoAs(gm, HOST_MIND, newest(gm, "file")) == 0, "its writer undoes it");
            check(file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("text").getAsString().equals("Boats."), "the earlier text is back");
            check(undoAs(gm, HOST_MIND, first) == 0, "and the change before");
            check(refused(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}") == 404, "the file is gone as if never written");
        } finally {
            gm.policies().set(before);
            if (p != null) h.getLevel().getServer().getPlayerList().remove(p);
            purge(gm, path);
        }
        h.succeed();
    }

    /**
     * file: "readers ... make a file private", through every undo: a text comes back, by its change or by {@code file undo},
     * only for who could read it while it was the file's, and never under other readers than it had.
     */
    @GameTest(template = "floor", batch = "gm_files_undo_readers", timeoutTicks = 100)
    public static void anUndoGivesAnEarlierTextOnlyToItsReadersOfThen(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/undo-readers/role.md", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"%s\"%s}";
        String undo = "{\"action\":\"undo\",\"path\":\"" + path + "\"}", read = "{\"action\":\"read\",\"path\":\"" + path + "\"}";
        try {
            file(gm, HOST_MIND, write.formatted("One.", ",\"readers\":[\"wp5-raid-host\"]"));
            long first = newest(gm, "file");
            check(undoAs(gm, HOST_MIND, first) == 0, "its writer takes the file back");
            check(refused(gm, OTHER_MIND, undo) == 404, "to anybody else it is a missing file");
            file(gm, HOST_MIND, undo);
            check(refused(gm, OTHER_MIND, read) == 404, "it comes back with its readers");
            file(gm, HOST_MIND, write.formatted("Two.", ""));
            long second = newest(gm, "file");
            file(gm, HOST_MIND, write.formatted("Two.", ",\"readers\":[\"all\"]"));
            long opened = newest(gm, "file");
            check(undoAs(gm, OTHER_MIND, second) == 403, "the text before was not that mind's to read");
            check(file(gm, OTHER_MIND, read).get("text").getAsString().equals("Two."), "it stays as it was");
            check(undoAs(gm, OTHER_MIND, opened) == 0 && refused(gm, OTHER_MIND, read) == 404, "taking the opening back closes the file");
            for (var e : gm.streams().stream("file/" + path, 0)) {
                if (e.get("type").getAsString().equals("undo")) check(e.has("meta") && e.get("meta").toString().contains("wp5-raid-host"), "its undo is news to its readers only: " + e);
            }
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /** events: "file/<path>" is each change of a file: undoing the call that wrote it changes it too, told to its readers alone. */
    @GameTest(template = "floor", batch = "gm_files_undo_heard", timeoutTicks = 100)
    public static void anUndoneChangeOfAFileIsHeard(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/undo-heard/score.json", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"%s\",\"readers\":[\"wp5-raid-host\"]}";
        try {
            file(gm, HOST_MIND, write.formatted("1"));
            long made = newest(gm, "file");
            String one = file(gm, HOST_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("version").getAsString();
            file(gm, HOST_MIND, write.formatted("2"));
            long after = gm.streams().last();
            check(undoAs(gm, HOST_MIND, newest(gm, "file")) == 0, "undone");
            var heard = gm.streams().stream("file/" + path, after);
            check(heard.size() == 1 && heard.get(0).getAsJsonObject().get("type").getAsString().equals("undo")
                    && heard.get(0).getAsJsonObject().get("version").getAsString().equals(one), "one event, with the version that is back: " + heard);
            check(undoAs(gm, HOST_MIND, made) == 0, "its making undone too");
            String events = "{\"streams\":[\"file/*\"],\"after\":" + after + "}";
            check(gm.dispatch().invoke(HOST_MIND, "events", params(events)).join().getAsJsonObject().getAsJsonArray("events").size() == 2, "its reader hears both");
            check(!gm.dispatch().invoke(HELPER, "events", params(events)).join().toString().contains("undo-heard"), "another agent hears of neither");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /** file: "and the server's own tables" are files too: a change of one is an event on file/<path>, by a call, a command or an undo. */
    @GameTest(template = "floor", batch = "gm_files_tables_heard", timeoutTicks = 100)
    public static void aChangeOfAnOwnersTableIsHeard(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String before = gm.norms().text();
        try {
            long after = gm.streams().last();
            gm.norms().write("Heard: be kind.", true, false);
            var heard = gm.streams().stream("file/norms.md", after);
            check(heard.size() == 1 && heard.get(0).getAsJsonObject().get("path").getAsString().equals("norms.md")
                    && !heard.toString().contains("be kind"), "the norms changed, without their text: " + heard);
            check(heard.get(0).getAsJsonObject().get("version").equals(file(gm, GM, "{\"action\":\"read\",\"path\":\"norms.md\"}").get("version")), "with the version a read gives");
            after = gm.streams().last();
            call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", newest(gm, "file norms.md")));
            check(gm.streams().stream("file/norms.md", after).size() == 1, "and were walked back");
            after = gm.streams().last();
            gm.norms().write("Heard: this map.", true, true);
            check(gm.streams().stream("file/world/norms.md", after).size() == 1, "this world's own by their own path");
        } finally {
            gm.norms().write("", true, true);
            if (!gm.norms().text().equals(before)) gm.norms().write(before, true, false);
        }
        h.succeed();
    }

    /** file: "every write is ... undoable": a file goes back whole or not at all, so its readers never come off a text written since. */
    @GameTest(template = "floor", batch = "gm_files_undo_whole", timeoutTicks = 100)
    public static void anUndoPutsAFileBackWholeOrNotAtAll(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "games/undo-whole/role.md", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"%s\"%s}";
        String read = "{\"action\":\"read\",\"path\":\"" + path + "\"}";
        try {
            file(gm, HOST_MIND, write.formatted("One.", ",\"readers\":[\"wp5-raid-host\"]"));
            long first = newest(gm, "file");
            file(gm, HOST_MIND, write.formatted("Two.", ""));
            undoAs(gm, HOST_MIND, first);
            check(refused(gm, OTHER_MIND, read) == 404, "the text written since keeps its readers");
            check(file(gm, HOST_MIND, read).get("text").getAsString().equals("Two."), "and stays");
            file(gm, HOST_MIND, write.formatted("Three.", ",\"readers\":[\"all\"]"));
            long opened = newest(gm, "file");
            file(gm, HOST_MIND, write.formatted("Three.", ",\"writers\":[\"wp5-raid-host\"]"));
            undoAs(gm, HOST_MIND, opened);
            check(file(gm, OTHER_MIND, read).get("text").getAsString().equals("Three."), "nor does a text come back under readers it did not have");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /** Memory page: "the server records who created it": also of a file whose creation was undone, so only its subject and the owner erase it. */
    @GameTest(template = "floor", batch = "gm_files_creator", timeoutTicks = 100)
    public static void aTextOverAnUndoneFileHasNoCreator(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "notes/undone-creator.md", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"x\"%s}";
        var bob = GmGameTests.player(h, "creatorbob", java.util.UUID.randomUUID());
        var before = gm.policies().current();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            file(gm, HOST_MIND, write.formatted(""));
            long made = newest(gm, "file");
            String ticket = GmDecideGameTests.ticket(h, gm, bob, "forget it");
            check(undoAs(gm, GM, made) == 0, "an open file's creation may be undone by another");
            file(gm, GM, write.formatted(""));
            check(refused(gm, GM, write.formatted(",\"subject\":\"creatorbob\"")) == 403, "it is not its creator");
            check(refused(gm, GM, "{\"action\":\"purge\",\"path\":\"" + path + "\",\"for\":\"" + ticket + "\"}") == 403, "nor is its purge that person's");
            check(!file(gm, GM, "{\"action\":\"read\",\"path\":\"" + path + "\"}").has("created_by"), "a text over another's kept ones has no creator");
        } finally {
            gm.policies().set(before);
            purge(gm, path);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /** Memory page: "Only that player or the owner changes whom a file is about": an undo of the change that said it does not either. */
    @GameTest(template = "floor", batch = "gm_files_undo_subject", timeoutTicks = 100)
    public static void anUndoDoesNotChangeWhomAFileIsAbout(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String path = "notes/undo-subject.md", write = "{\"action\":\"write\",\"path\":\"" + path + "\",\"text\":\"The raid.\"%s}";
        try {
            file(gm, HOST_MIND, write.formatted(""));
            file(gm, HOST_MIND, write.formatted(",\"subject\":\"Bob\""));
            long about = newest(gm, "file");
            check(undoAs(gm, OTHER_MIND, about) == 403 && undoAs(gm, HOST_MIND, about) == 403, "refused");
            check(file(gm, OTHER_MIND, "{\"action\":\"read\",\"path\":\"" + path + "\"}").get("subject").getAsString().equals("Bob"), "still about Bob");
        } finally {
            purge(gm, path);
        }
        h.succeed();
    }

    /**
     * Each file keeps its own earlier texts, so purging
     * one leaves the same words of another, and that file's change still undoes.
     */
    @GameTest(template = "floor", batch = "gm_files_purge_shared", timeoutTicks = 100)
    public static void aPurgeKeepsTextsOtherFilesStillNeed(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        try {
            file(gm, GM, "{\"action\":\"write\",\"path\":\"world/wp5-a.md\",\"text\":\"The same words.\"}");
            file(gm, GM, "{\"action\":\"write\",\"path\":\"world/wp5-b.md\",\"text\":\"The same words.\"}");
            file(gm, GM, "{\"action\":\"write\",\"path\":\"world/wp5-b.md\",\"text\":\"Changed.\"}");
            long change = newest(gm, "file");
            purge(gm, "world/wp5-a.md");
            check(refused(gm, GM, "{\"action\":\"read\",\"path\":\"world/wp5-a.md\"}") == 404, "a is gone");
            check(undoAs(gm, GM, change) == 0, "b's change undoes");
            check(file(gm, GM, "{\"action\":\"read\",\"path\":\"world/wp5-b.md\"}").get("text").getAsString().equals("The same words."),
                    "b's earlier text survived a's purge");
        } finally {
            purge(gm, "world/wp5-a.md");
            purge(gm, "world/wp5-b.md");
        }
        h.succeed();
    }

    /** The manual is rendered once and kept, but a role the owner writes or walks back shows at the next read. */
    @GameTest(template = "floor", batch = "gm_files_manual_role", timeoutTicks = 100)
    public static void theManualFollowsTheRole(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String read = "{\"action\":\"read\",\"path\":\"notes/almighty/game_master.md\"}";
        String before = call(gm, "file", read).getAsJsonObject().get("text").getAsString();
        gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"write\",\"path\":\"roles/gm.md\",\"text\":\"You are the lighthouse keeper.\"}")).join();
        try {
            check(call(gm, "file", read).toString().contains("lighthouse keeper"), "the new role is in the manual");
        } finally {
            gm.dispatch().invoke(Caller.INTERNAL, "file", params("{\"action\":\"undo\",\"path\":\"roles/gm.md\"}")).join();
        }
        check(call(gm, "file", read).getAsJsonObject().get("text").getAsString().equals(before), "and gone with its undo");
        h.succeed();
    }

    /**
     * file: "logs/ the server's log and the audit, read-only": the server's own latest.log, for whoever holds almighty.logs
     * (the owner); a member's request reads neither it nor the audit.
     */
    @GameTest(template = "floor", batch = "gm_files_logs", timeoutTicks = 200)
    public static void theServersLogIsReadByTheOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        String word = "wp5-log-" + java.util.UUID.randomUUID();
        org.slf4j.LoggerFactory.getLogger("almighty").info("a line to find: {}", word);
        String search = "{\"action\":\"search\",\"path\":\"logs/latest.log\",\"query\":\"" + word + "\"}";
        try {
            JsonObject found = call(gm, "file", search).getAsJsonObject();
            check(found.getAsJsonArray("files").size() == 1, "the line is found: " + found);
            JsonObject at = found.getAsJsonArray("files").get(0).getAsJsonObject();
            check(call(gm, "file", "{\"action\":\"read\",\"path\":\"logs/latest.log\",\"offset\":" + at.get("offset") + "}").getAsJsonObject().get("text").getAsString()
                    .lines().findFirst().orElse("").contains(word), "and read from there");
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\""));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            check(refused(gm, GM, search) == 403, "the agent on its own, below the owner");
            check(refused(gm, GM, "{\"action\":\"list\",\"path\":\"logs/almighty/\"}") == 403, "nor the audit");
        } finally {
            gm.policies().set(before);
        }
        h.succeed();
    }
}
