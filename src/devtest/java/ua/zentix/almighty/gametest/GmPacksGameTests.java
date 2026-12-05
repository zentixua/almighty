package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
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
 * SHA-1 check) is the design's client test (docs/design/resource-pack-hosting.md); here the server's own sends are read.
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
            JsonObject list = gm.dispatch().invoke(GM, "pack", params("{\"action\":\"list\"}")).join().getAsJsonObject();
            check(list.getAsJsonArray("packs").size() == 1 && list.getAsJsonArray("packs").get(0).getAsJsonObject().get("for").getAsString().equals("all"),
                    "list: " + list);
            gm.dispatch().invoke(GM, "pack", params("{\"action\":\"remove\",\"name\":\"e66-all\"}")).join();
            check(last(packs.sentTo(bob.getUUID())).equals("pop " + all) && last(packs.sentTo(ann.getUUID())).equals("pop " + all), "remove pops it");

            // Not a pack: no pack.mcmeta.
            RpcException bad = refusal(gm, params("{\"action\":\"add\",\"name\":\"e66-bad\",\"files\":{\"a.txt\":\"x\"},\"players\":\"all\"}"));
            check(bad != null && bad.status() == 400 && bad.getMessage().contains("pack.mcmeta"), "a zip without pack.mcmeta: " + bad);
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
        long after = gm.streams().read(0, 4096, 0).get("next").getAsLong();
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
}
