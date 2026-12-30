package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Resource packs (E6.6): the state "active for whom" is a document, pushed to the players it names, popped by an undo of
 * the call that made it, pushed again when a player joins (vanilla re-sends nothing), and a pack is a row of the rights
 * table ({@code packs} admin, {@code packs.required} owner by default). What a real client does with the push (download,
 * SHA-1 check) is the design's client test (contributing/design/resource-pack-hosting.md); here the server's own sends are read.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmPacksGameTests {
    private GmPacksGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
    private static final String FILES = "{\"pack.mcmeta\":\"{\\\"pack\\\":{\\\"pack_format\\\":34,\\\"description\\\":\\\"%s\\\"}}\","
            + "\"assets/minecraft/lang/en_us.json\":\"{}\"}";

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static String last(List<String> l) {
        return l.isEmpty() ? "" : l.get(l.size() - 1);
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    /** A pack for one player: pushed to them alone; its call's undo pops it; on join it goes again; remove pops it. */
    @GameTest(template = "floor", batch = "gm_packs_state")
    public static void aPackFollowsItsDocument(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer ann = player(h, "pk-ann", UUID.randomUUID());
        ServerPlayer bob = player(h, "pk-bob", UUID.randomUUID());
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        try {
            JsonObject p = params("{\"action\":\"add\",\"name\":\"e66-quest\",\"files\":" + FILES + ",\"players\":[\"pk-ann\"],\"prompt\":\"A sound for the quest\"}", "quest");
            JsonObject added = gm.dispatch().invoke(GM, "pack", p).join().getAsJsonObject();
            String sha = added.get("sha1").getAsString();
            long change = newest(gm);
            check(sha.matches("[0-9a-f]{40}") && java.nio.file.Files.isRegularFile(packs.dir().resolve(sha + ".zip")), "stored under its SHA-1: " + added);
            check(last(packs.sentTo(ann.getUUID())).equals("push " + sha), "pushed to Ann: " + packs.sentTo(ann.getUUID()));
            check(packs.sentTo(bob.getUUID()).isEmpty(), "not to Bob: " + packs.sentTo(bob.getUUID()));
            // The same files make the same pack: a second add replaces it in place, nothing is pushed twice.
            gm.dispatch().invoke(GM, "pack", p).join();
            check(packs.sentTo(ann.getUUID()).size() == 1, "the same pack again pushes nothing: " + packs.sentTo(ann.getUUID()));

            // Undo of the change that made it: the document goes back and the pack is popped.
            JsonObject u = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", change)).join().getAsJsonObject();
            check(packs.active().isEmpty(), "undo emptied the packs: " + u);
            check(last(packs.sentTo(ann.getUUID())).equals("pop " + sha), "undo popped it: " + packs.sentTo(ann.getUUID()));

            // For everyone; a player who joins again gets it again (vanilla re-sends nothing).
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-all\",\"files\":" + FILES + ",\"players\":\"all\"}", "all")).join();
            String all = packs.active().get(0).sha1();
            check(last(packs.sentTo(bob.getUUID())).equals("push " + all), "everyone gets it: " + packs.sentTo(bob.getUUID()));
            int before = packs.sentTo(bob.getUUID()).size();
            packs.left(bob);
            packs.joined(bob);
            check(packs.sentTo(bob.getUUID()).size() == before + 1 && last(packs.sentTo(bob.getUUID())).equals("push " + all),
                    "pushed again on join: " + packs.sentTo(bob.getUUID()));
            // The client's answer is an event a rule can wait for, once: not while it downloads, nor for a pack nobody sent.
            long after = gm.streams().last();
            UUID id = UUID.nameUUIDFromBytes(("almighty:" + all).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (var answer : List.of(ServerboundResourcePackPacket.Action.ACCEPTED, ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED,
                    ServerboundResourcePackPacket.Action.SUCCESSFULLY_LOADED)) {
                bob.connection.handleResourcePackResponse(new ServerboundResourcePackPacket(UUID.randomUUID(), answer));
                bob.connection.handleResourcePackResponse(new ServerboundResourcePackPacket(id, answer));
            }
            List<JsonObject> told = gm.streams().stream("game/pack", after);
            check(told.size() == 1 && told.get(0).get("pack").getAsString().equals("e66-all") && told.get(0).get("state").getAsString().equals("loaded")
                    && told.get(0).get("player").getAsString().equals("pk-bob"), "one event, the pack loaded: " + told);
            JsonObject list = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"list\"}")).join().getAsJsonObject();
            check(list.getAsJsonArray("packs").size() == 1 && list.getAsJsonArray("packs").get(0).getAsJsonObject().get("for").getAsString().equals("all"),
                    "list: " + list);
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"remove\",\"name\":\"e66-all\"}")).join();
            check(last(packs.sentTo(bob.getUUID())).equals("pop " + all) && last(packs.sentTo(ann.getUUID())).equals("pop " + all), "remove pops it");

            // Files without pack.mcmeta get the running version's; a zip made elsewhere must have its own.
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-meta\",\"files\":{\"a.txt\":\"x\"},\"players\":\"all\"}")).join();
            JsonObject held = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"read\",\"name\":\"e66-meta\"}")).join().getAsJsonObject().getAsJsonObject("files");
            JsonObject meta = com.google.gson.JsonParser.parseString(held.get("pack.mcmeta").getAsString()).getAsJsonObject().getAsJsonObject("pack");
            check(meta.get("pack_format").getAsInt() >= 34 && held.get("a.txt").getAsString().equals("x"), "the pack's files, with a pack.mcmeta: " + held);
            RpcException bad = refusal(gm, params("{\"action\":\"add\",\"name\":\"e66-bad\",\"zip_base64\":\"UEsFBgAAAAAAAAAAAAAAAAAAAAAAAA==\",\"players\":\"all\"}"));
            check(bad != null && bad.status() == 400 && bad.getMessage().contains("pack.mcmeta"), "a zip without pack.mcmeta: " + bad);

            // keep: a second item joins the pack, its audience and prompt stay, null takes a file out, a picture shows its size.
            String b64 = java.util.Base64.getEncoder().encodeToString(new byte[40_000]);
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-meta\",\"keep\":true,\"files\":{\"b.png\":{\"base64\":\"" + b64 + "\"},\"a.txt\":null,\"c.txt\":\"c\"}}")).join();
            JsonObject kept = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-meta\",\"keep\":true,\"files\":{\"d.txt\":\"d\"}}")).join().getAsJsonObject();
            held = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"read\",\"name\":\"e66-meta\"}")).join().getAsJsonObject().getAsJsonObject("files");
            check(kept.get("for").getAsString().equals("all") && held.keySet().equals(java.util.Set.of("pack.mcmeta", "b.png", "c.txt", "d.txt"))
                    && held.getAsJsonObject("b.png").get("bytes").getAsString().equals("40000"), "added to the pack: " + kept + held);
            // Its prompt goes with an empty one, and a required pack is said to stay so.
            kept = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-meta\",\"keep\":true,\"required\":true,\"prompt\":\"Look\",\"files\":{\"c.txt\":\"x\"}}")).join().getAsJsonObject();
            check(kept.get("prompt").getAsString().equals("Look") && kept.get("required").getAsBoolean(), "a prompt: " + kept);
            check(status(gm, params("{\"action\":\"add\",\"name\":\"e66-meta\",\"keep\":true,\"files\":{\"c.txt\":\"x\"}}")) == 400, "required is said again");
            kept = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-meta\",\"keep\":true,\"required\":false,\"prompt\":\"\",\"files\":{\"c.txt\":null}}")).join().getAsJsonObject();
            check(!kept.has("prompt") && !kept.get("required").getAsBoolean(), "neither: " + kept);
            // A zip made by a common tool names its folders too: the next pack is still written.
            var folders = new java.io.ByteArrayOutputStream();
            try (var z = new java.util.zip.ZipOutputStream(folders)) {
                for (String entry : List.of("assets/", "assets/gt/", "pack.mcmeta")) {
                    z.putNextEntry(new java.util.zip.ZipEntry(entry));
                    if (entry.endsWith("a")) z.write("{\"pack\":{\"pack_format\":34,\"description\":\"\"}}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    z.closeEntry();
                }
            }
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-dirs\",\"players\":\"all\",\"zip_base64\":\""
                    + java.util.Base64.getEncoder().encodeToString(folders.toByteArray()) + "\"}")).join();

            // What a client could not show is in the answer (#745): it says so only in the player's own log.
            JsonObject broken = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"add\",\"name\":\"e66-broken\",\"players\":\"all\",\"files\":{"
                    + "\"a.txt\":\"y\",\"assets/gt/models/item/x.json\":\"{\\\"textures\\\":{\\\"layer0\\\":\\\"gt:item/none\\\"}}\"}}")).join().getAsJsonObject();
            check(broken.getAsJsonArray("problems").toString().contains("assets/gt/textures/item/none.png"), "problems: " + broken);
        } finally {
            for (var k : List.copyOf(packs.active())) {
                try {
                    packs.remove(k.name());
                } catch (RpcException ignored) {
                    // Gone already.
                }
            }
            packs.testBase(null);
            h.getLevel().getServer().getPlayerList().remove(ann);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.get("player").getAsString().equals(Mc.name(p.getGameProfile()))) {
                return o.get("ticket").getAsString();
            }
        }
        throw new GameTestAssertException("no /gm event for " + Mc.name(p.getGameProfile()));
    }

    /** The call's refusal, thrown at once (the gate) or by the method (a failed future); null when it ran. */
    private static RpcException refusal(GmServer gm, JsonObject p) {
        try {
            gm.dispatch().invoke(GM, "pack", p).join();
            return null;
        } catch (RpcException e) {
            return e;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
    }

    private static int status(GmServer gm, JsonObject p) {
        RpcException e = refusal(gm, p);
        return e == null ? 200 : e.status();
    }

    /** Rows: a member may not put packs on players; an admin may put an optional one, not a required one (the owner's). */
    @GameTest(template = "floor", batch = "gm_packs_rows")
    public static void packsAreRows(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID ownerId = UUID.randomUUID(), adminId = UUID.randomUUID();
        ServerPlayer owner = player(h, "pk-owner", ownerId);
        ServerPlayer admin = player(h, "pk-admin", adminId);
        ServerPlayer member = player(h, "pk-member", UUID.randomUUID());
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            check(gm.roles().set(adminId, "pk-admin", Role.ADMIN, null, Role.OWNER, "test") == null, "role");
            String mt = ticket(h, gm, member, "put a pack on everyone");
            String at = ticket(h, gm, admin, "put a pack on everyone");
            String ot = ticket(h, gm, owner, "put a required pack on everyone");
            String add = "{\"action\":\"add\",\"name\":\"e66-row\",\"files\":" + String.format(FILES, "row") + ",\"players\":\"all\"%s,\"for\":\"%s\"}";
            check(status(gm, params(String.format(add, "", mt))) == 403, "a member put a pack on everyone");
            check(status(gm, params(String.format(add, "", at))) == 200, "an admin puts an optional pack on everyone");
            check(status(gm, params("{\"action\":\"read\",\"name\":\"e66-row\",\"for\":\"%s\"}", mt)) == 403, "a member read a pack's files");
            check(status(gm, params("{\"action\":\"read\",\"name\":\"e66-row\",\"for\":\"%s\"}", at)) == 200, "an admin reads them");
            check(status(gm, params(String.format(add, ",\"required\":true", at))) == 403, "an admin put a required pack on everyone");
            // G115: the pack screen's prompt is the server's own voice: below the owner it may not speak as it.
            check(status(gm, params(String.format(add, ",\"prompt\":\"[Almighty] Accept to keep playing\"", at))) == 403, "an admin's prompt as the server");
            check(status(gm, params(String.format(add, ",\"prompt\":\"[Almighty] Accept to keep playing\"", ot))) == 200, "the owner's own prompt");
            check(status(gm, params(String.format(add, ",\"required\":true", ot))) == 200, "the owner puts a required one");
            check(packs.active().get(0).required(), "it is required: " + packs.active());
        } finally {
            for (var k : List.copyOf(packs.active())) packs.remove(k.name());
            packs.testBase(null);
            gm.roles().set(adminId, "pk-admin", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            for (ServerPlayer p : new ServerPlayer[] {owner, admin, member}) h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * #745, the script tool's promise ("as you, each checked against your rights"): the calls of a script an agent runs
     * for a person ({@code for}: their ticket) are that person's too. The owner's script puts a pack on players, which
     * the agent alone, at a member's floor, may not; it goes on for them once the line's ticket ended, and with what they
     * may do now, not what they could when they asked.
     */
    @GameTest(template = "floor", batch = "gm_packs_script", timeoutTicks = 2000)
    public static void aScriptsCallsAreForWhoAsked(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "pk-asker", ownerId);
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]\n[agents.gm]\nceiling = \"owner\""));
        String write = "gm.call('file', [action: 'write', path: 'packs/e66-script', text: '{\"players\":\"all\",\"files\":{\"a.txt\":\"x\"}}'])";
        String line = ticket(h, gm, owner, "make me a pack");
        JsonObject p = new JsonObject();
        // gm.sync goes with the owner's role too.
        p.addProperty("code", "gm.sync { 1 }; def out = []; for (int i = 0; i < 600; i++) { try { out << " + write + ".name } catch (e) { out << e.message; break }; gm.sleep(50) }; try { gm.sync { out << 'synced' } } catch (e) { out << e.message }; out");
        p.addProperty("for", line);
        p.addProperty("timeout_s", 60);
        // The first gm.sync of a server loads classes, which can take longer than the default cap.
        p.addProperty("sync_ms", 1000);
        var asked = gm.dispatch().invoke(GM, "script", p);
        Runnable restore = () -> {
            for (var k : List.copyOf(packs.active())) {
                try {
                    packs.remove(k.name());
                } catch (RpcException ignored) {
                    // Gone already.
                }
            }
            packs.testBase(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(owner);
        };
        h.onEachTick(() -> {
            if (!asked.isDone()) GmGameTests.pace(5);
            // However the script ended: its asker's policy must not stay for the tests after it.
            if (h.getTick() == 1990) restore.run();
        });
        Policy noOwner = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"");
        int[] step = {0};
        h.succeedWhen(() -> {
            if (step[0] == 0) {
                check(packs.active("e66-script") != null, "the owner's script writes a pack" + (asked.isDone() ? ", but ended: " + asked.join() : ""));
                // The line's ticket ends (its ten minutes, or a click's answer); the script goes on for the same person.
                gm.tickets().forget(line);
                try {
                    packs.remove("e66-script");
                } catch (RpcException e) {
                    throw new IllegalStateException(e);
                }
                step[0] = 1;
            }
            if (step[0] == 1) {
                check(packs.active("e66-script") != null, "it writes one after its line's ticket ended");
                // They are an owner no more: from here it may do what they may now, and no more.
                gm.policies().set(noOwner);
                step[0] = 2;
            }
            check(asked.isDone(), "the script ends");
            JsonObject r = asked.join().getAsJsonObject();
            restore.run();
            com.google.gson.JsonArray out = r.getAsJsonArray("value");
            check(out.get(out.size() - 1).getAsString().contains("gm.sync is the owner's"), "gm.sync once they are no owner: " + r);
            String last = out.get(out.size() - 2).getAsString();
            // Its calls carry no ticket: nothing in the audit to act as the person with.
            var rows = gm.audit().recent(50, e -> e.get("method").getAsString().equals("pack") && e.has("requester")
                    && e.get("requester").getAsString().equals(ownerId.toString()));
            check(!rows.isEmpty(), "the script's calls are recorded as the asker's");
            for (JsonElement e : rows) check(!e.getAsJsonObject().has("ticket") && !e.toString().contains("\\\"for\\\""), "a ticket in the audit: " + e);
            check(out.size() > 2 && last.contains("403") && last.contains("almighty.packs"), "refused with their present rights: " + r);
        });
    }

    /** A script the console allows ({@code ask_admin}) runs, and its calls hold what the member who asked may do, no more. */
    @GameTest(template = "floor", batch = "gm_packs_console", timeoutTicks = 4000)
    public static void aScriptTheConsoleAllowsIsStillTheAskers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer member = player(h, "pk-member2", UUID.randomUUID());
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\n[safety]\nask_admin = [\"script\"]"));
        JsonObject p = new JsonObject();
        p.addProperty("code", "try { gm.call('file', [action: 'write', path: 'packs/e66-console', text: '{\"players\":\"all\",\"files\":{\"a.txt\":\"x\"}}']).name } catch (e) { e.message }");
        p.addProperty("for", ticket(h, gm, member, "run this"));
        String id = null;
        try {
            gm.dispatch().invoke(GM, "script", p);
        } catch (RpcException e) {
            check(e.status() == 202, "a member's script waits for an admin: " + e.status() + " " + e.getMessage());
            id = e.details().get("id").getAsString();
        }
        check(id != null, "a member's script ran unasked");
        var waiting = gm.decisions().confirmations().get(id);
        check(gm.decisions().decide(waiting.nonce(), null, true).decided(), "the console allows it");
        Runnable restore = () -> {
            try {
                if (packs.active("e66-console") != null) packs.remove("e66-console");
            } catch (RpcException e) {
                throw new IllegalStateException(e);
            }
            packs.testBase(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(member);
        };
        h.onEachTick(() -> {
            if (waiting.state() == ua.zentix.almighty.policy.Confirmations.State.ALLOWED) GmGameTests.pace(5);
            if (h.getTick() == 3990 && waiting.state() == ua.zentix.almighty.policy.Confirmations.State.ALLOWED) restore.run();
        });
        h.succeedWhen(() -> {
            check(waiting.state() != ua.zentix.almighty.policy.Confirmations.State.ALLOWED, "the script runs");
            String r = String.valueOf(waiting.describe());
            boolean written = packs.active("e66-console") != null;
            restore.run();
            check(!written && r.contains("almighty.packs"), "the console's yes gave its calls more than the member has: " + r);
        });
    }

    /** A question about a script in a file is about its text then: a change of the file before the yes does not run. */
    @GameTest(template = "floor", batch = "gm_packs_path", timeoutTicks = 4000)
    public static void anAllowedScriptFileIsTheTextAskedAbout(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer member = player(h, "pk-member3", UUID.randomUUID());
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\"\n[safety]\nask_admin = [\"script\"]"));
        String file = "{\"action\":\"write\",\"path\":\"games/gm-test-asked/a.groovy\",\"text\":\"'%s'\"}";
        String version = gm.dispatch().invoke(Caller.INTERNAL, "file", params(file, "asked about")).join().getAsJsonObject().get("version").getAsString();
        String id = null;
        try {
            gm.dispatch().invoke(GM, "script", params("{\"path\":\"games/gm-test-asked/a.groovy\",\"version\":\"" + version + "\",\"for\":\"%s\"}", ticket(h, gm, member, "run it")));
        } catch (RpcException e) {
            check(e.status() == 202, "a member's script waits for an admin: " + e.status() + " " + e.getMessage());
            id = e.details().get("id").getAsString();
        }
        check(id != null, "a member's script ran unasked");
        gm.dispatch().invoke(Caller.INTERNAL, "file", params(file, "changed later")).join();
        var waiting = gm.decisions().confirmations().get(id);
        check(gm.decisions().decide(waiting.nonce(), null, true).decided(), "the console allows it");
        gm.policies().set(before);
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            check(waiting.state() != ua.zentix.almighty.policy.Confirmations.State.ALLOWED, "the script runs");
            String r = String.valueOf(waiting.describe());
            check(r.contains("asked about") && !r.contains("changed later"), "what ran: " + r);
            h.getLevel().getServer().getPlayerList().remove(member);
            GmGameTests.now(GmGameTests.call(h, "file", params("{\"action\":\"purge\",\"path\":\"games/gm-test-asked/a.groovy\"}")));
        });
    }

    /**
     * An approved script is the owner's code whoever runs it by name: an admin's run of it writes a required pack (the
     * owner's right), and {@code requester} says who asked. Carrying the asker's ticket would have made it the admin's.
     */
    @GameTest(template = "floor", batch = "gm_packs_approved", timeoutTicks = 2000)
    public static void anApprovedScriptStaysTheOwners(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer admin = player(h, "pk-approved", id);
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\""));
        check(gm.roles().set(id, "pk-approved", Role.ADMIN, null, Role.OWNER, "test") == null, "role");
        java.nio.file.Path file = gm.rightsDir().resolveSibling("scripts").resolve("e66-approved.groovy");
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, "[gm.call('file', [action: 'write', path: 'packs/e66-approved', "
                + "text: '{\"players\":\"all\",\"required\":true,\"files\":{\"a.txt\":\"x\"}}']).name, requester]");
        check(gm.files().scripts().approve("e66-approved", true) == null, "approved");
        String at = ticket(h, gm, admin, "run it");
        check(status(gm, params("{\"action\":\"add\",\"name\":\"e66-no\",\"players\":\"all\",\"required\":true,\"files\":{\"a.txt\":\"x\"},\"for\":\"" + at + "\"}")) == 403,
                "the admin alone may not require a pack");
        var run = gm.dispatch().invoke(GM, "script", params("{\"name\":\"e66-approved\",\"for\":\"" + at + "\"}"));
        Runnable restore = () -> {
            gm.files().scripts().approve("e66-approved", false);
            gm.roles().set(id, "pk-approved", null, null, Role.OWNER, "test");
            try {
                java.nio.file.Files.deleteIfExists(file);
                if (packs.active("e66-approved") != null) packs.remove("e66-approved");
            } catch (RpcException | java.io.IOException e) {
                throw new IllegalStateException(e);
            }
            packs.testBase(null);
            gm.policies().set(before);
            server.getPlayerList().remove(admin);
        };
        h.onEachTick(() -> {
            if (!run.isDone()) GmGameTests.pace(5);
            if (h.getTick() == 1990 && !run.isDone()) restore.run();
        });
        h.succeedWhen(() -> {
            check(run.isDone(), "the script runs");
            JsonObject r = run.join().getAsJsonObject();
            restore.run();
            check(r.has("value") && r.get("value").toString().equals("[\"e66-approved\",\"" + id + "\"]"), "the owner's code, asked by the admin: " + r);
        });
    }

    /**
     * #745, the rule tool's fields: an item an event carries shows what it was marked with ({@code data}, its
     * custom_data), and damage its weapon, so {@code when} tells the game master's own sword from every other sword.
     */
    @GameTest(template = "floor", batch = "gm_packs_mark")
    public static void aRuleKnowsItsItemByItsMark(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pk-sword", UUID.randomUUID());
        // One each: a second hit within half a second of the first would not count.
        var plain = h.spawn(Gt.ZOMBIE, 1, 2, 1);
        var zombie = h.spawn(Gt.ZOMBIE, 2, 2, 2);
        long after = gm.streams().last();
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"name\":\"gt-mark\",\"on\":\"" + Gt.DAMAGE_EVENT
                    + "\",\"when\":{\"source.weapon.data.gt_item\":\"storm\"},\"then\":[{\"command\":\"tag {entity.uuid} add gt_marked\"}," + Gt.EMIT + "]}")).join();
            var hand = net.minecraft.world.InteractionHand.MAIN_HAND;
            var sword = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD);
            p.setItemInHand(hand, sword.copy());
            Gt.hurt(plain, plain.damageSources().playerAttack(p), 1);
            check(Gt.fires(gm, after) == 0, "a plain sword fired the rule");
            var tag = new net.minecraft.nbt.CompoundTag();
            tag.putString("gt_item", "storm");
            sword.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(tag));
            p.setItemInHand(hand, sword);
            Gt.hurt(zombie, zombie.damageSources().playerAttack(p), 1);
            check(Gt.fires(gm, after) == 1, "the marked sword did not fire it once: " + Gt.fires(gm, after));
            // The rule's commands reach the target by its uuid, on every loader the same way.
            check(Mc.tags(zombie).contains("gt_marked"), "the hit one, by {entity.uuid}");
            // The same mark on a right click: itemStack.
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"name\":\"gt-mark\",\"on\":\"" + Gt.USE_EVENT
                    + "\",\"when\":{\"itemStack.data.gt_item\":\"storm\"},\"then\":[{\"command\":\"tag {entity.uuid} add gt_marked\"}," + Gt.EMIT + "]}")).join();
            p.gameMode.useItem(p, h.getLevel(), new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK), net.minecraft.world.InteractionHand.OFF_HAND);
            check(Gt.fires(gm, after) == 1, "a plain stick fired the rule");
            p.gameMode.useItem(p, h.getLevel(), sword, hand);
            check(Gt.fires(gm, after) == 2, "a right click with the marked sword did not fire it: " + Gt.fires(gm, after));
            check(Mc.tags(p).contains("gt_marked"), "the player, by {entity.uuid}");
        } finally {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"gt-mark\"}")).join();
            plain.discard();
            zombie.discard();
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * The manual's example ({@code notes/making_items.md}) as printed, on this version and loader: its script runs, the
     * pack has no problems, the item carries the mark, and a hit with it does the damage its rule adds.
     */
    @GameTest(template = "floor", batch = "gm_packs_note", timeoutTicks = 12000)
    public static void theNotesExampleWorks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "pk-note", UUID.randomUUID());
        var packs = gm.packs();
        packs.testBase("http://packs.test/");
        String note;
        try (var in = GmServer.class.getResourceAsStream("/data/almighty/almighty/notes/making_items.md")) {
            note = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        int from = note.indexOf("```groovy\n") + 10;
        JsonObject script = new JsonObject();
        script.addProperty("code", note.substring(from, note.indexOf("```", from)).replace("give Alex ", "give pk-note "));
        var run = gm.dispatch().invoke(Caller.INTERNAL, "script", script);
        Runnable restore = () -> {
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"lightning-sword\"}"));
                if (packs.active("items") != null) packs.remove("items");
            } catch (RpcException ignored) {
                // The script did not get that far.
            }
            packs.testBase(null);
            h.getLevel().getServer().getPlayerList().remove(p);
        };
        h.onEachTick(() -> {
            if (!run.isDone()) GmGameTests.pace(5);
            if (h.getTick() == 11990 && !run.isDone()) restore.run();
        });
        h.succeedWhen(() -> {
            check(run.isDone(), "the script runs");
            try {
                JsonObject r = run.join().getAsJsonObject();
                check(r.has("value") && r.getAsJsonObject("value").get("rule").getAsString().equals("lightning-sword")
                        && r.getAsJsonObject("value").get("problems").isJsonNull(), "the example: " + r);
                var sword = p.getMainHandItem();
                var mark = sword.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
                check(mark != null && mark.copyTag().toString().contains("lightning_sword"), "the item in hand: " + sword);
                // Only now: waiting for the script it would burn in the sun, and a hit just after is not counted.
                var zombie = h.spawn(Gt.ZOMBIE, 2, 2, 2);
                float before = zombie.getHealth();
                Gt.hurt(zombie, zombie.damageSources().playerAttack(p), 1);
                float now = zombie.getHealth();
                zombie.discard();
                check(before - now > 5, "the rule's damage: " + before + " -> " + now);
            } finally {
                restore.run();
            }
        });
    }
}
