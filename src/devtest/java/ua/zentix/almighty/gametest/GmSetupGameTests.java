package ua.zentix.almighty.gametest;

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
import ua.zentix.almighty.mcp.signin.SignInCommand;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Setup;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmDecideGameTests.ticket;

/**
 * Setup by conversation (feedback F16) on the live server: the approve reply and every request carry the setup hint
 * until the owner answers; a profile that grants waits for the owner's click on the server's own summary (twice on a
 * server that verifies nobody), one that narrows and the house norms apply at once; a single-player host is the
 * owner and is asked nothing; a LAN world asks its host once, at the first guest.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSetupGameTests {
    private GmSetupGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The 202 of a call, or a failure if it ran. */
    private static RpcException waits(GmServer gm, String method, JsonObject p) {
        try {
            gm.dispatch().invoke(GM, method, p).join();
        } catch (RpcException e) {
            return e;
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
        throw new GameTestAssertException(method + " ran at once: " + p);
    }

    /** The profile that holds now, as the files say (not the last one read). */
    private static String profileOnDisk(GmServer gm) {
        return gm.profiles().world().profile();
    }

    /** A clean world.toml and policy around each test (the GameTest world is shared). */
    private interface Body {
        void run(GmServer gm, ServerPlayer owner, String ownerTicket) throws Exception;
    }

    private static void withOwner(GameTestHelper h, String policy, Body body) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "setup-owner", ownerId);
        try {
            gm.policies().set(Policy.parse(policy.replace("OWNER", ownerId.toString())));
            Files.deleteIfExists(gm.profiles().serverToml());
            Files.deleteIfExists(gm.profiles().worldToml());
            Files.deleteIfExists(gm.norms().file(false));
            Files.deleteIfExists(gm.norms().file(true));
            gm.profiles().reread();
            // Read now: the gate uses the last profile read (the tests' default until here).
            gm.profile();
            body.run(gm, owner, ticket(h, gm, owner, "let's set up the server"));
        } finally {
            Files.deleteIfExists(gm.norms().file(false));
            Files.deleteIfExists(gm.norms().file(true));
            // Back on the tests' default, read now: the gate uses the last profile read.
            GmGameTests.restoreProfile(h, gm);
            Nodes.host(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(owner);
        }
    }

    private static final String FRIENDS = "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"OWNER\"]";

    @GameTest(template = "floor", batch = "gm_setup_hint")
    public static void approveReplyCarriesSetupHint(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            check(SignInCommand.setupHint(gm).isEmpty(), "no hint on a world without open setup");
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", true, false));
            String hint = SignInCommand.setupHint(gm);
            check(hint.contains("two sentences") && hint.contains("survival-friends"), "approve reply: " + hint);
            JsonObject status = gm.dispatch().invoke(GM, "status", params("{}")).join().getAsJsonObject();
            check(status.has("setup") && status.getAsJsonObject("setup").get("hint").getAsString().contains("notes/almighty/setup.md"), "status: " + status.get("setup"));
            long seen = gm.streams().last();
            ticket(h, gm, owner, "hello");
            JsonObject page = gm.dispatch().invoke(GM, "events", params("{\"after\":%d}", seen)).join().getAsJsonObject();
            check(page.has("setup"), "the hint beside each request until setup is done: " + page.keySet());
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", false, false));
            gm.profiles().reread();
            check(SignInCommand.setupHint(gm).isEmpty() && gm.setup() == null, "done: no hint");
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_grant")
    public static void grantNeedsApplyClick(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            RpcException e = waits(gm, "file", params("{\"action\":\"write\",\"path\":\"world.toml\",\"text\":\"profile = \\\"creative-friends\\\"\","
                    + "\"summary\":\"nothing dangerous, just colours\",\"for\":\"%s\"}", t));
            check(e.status() == 202, "a granting profile waits for the owner's click, even asked by the owner: " + e.status() + " " + e.getMessage());
            check(profileOnDisk(gm).equals(ua.zentix.almighty.policy.Profiles.DEFAULT), "nothing applied before the click");
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            String shown = p.describe().toString();
            check(shown.contains("creative-friends") && shown.contains("from " + ua.zentix.almighty.policy.Profiles.DEFAULT), "the server's own question: " + shown);
            check(!shown.contains("nothing dangerous"), "the agent's words are not in the owner's question: " + shown);
            check(gm.decisions().decide(p.nonce(), owner, true).decided(), "the owner applies it");
            check(profileOnDisk(gm).equals("creative-friends"), "applied after the click: " + profileOnDisk(gm));
        });
        h.succeed();
    }

    /** A broken copy of the profile in use leaves the owner alone acting, so mending or removing it grants: the owner's click, as for any wider profile. */
    @GameTest(template = "floor", batch = "gm_setup_broken_copy")
    public static void mendingABrokenCopyWaitsForTheOwner(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            String name = ua.zentix.almighty.policy.Profiles.DEFAULT;
            Path copy = gm.profiles().ownerDir().resolve(name + ".toml");
            String good;
            try (var in = GmSetupGameTests.class.getResourceAsStream("/data/almighty/almighty/profiles/" + name + ".toml")) {
                good = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            Files.createDirectories(copy.getParent());
            try {
                Files.writeString(copy, "version = 2\n");
                gm.profiles().reread();
                check(gm.profile().name().equals("locked"), "never the template under it: " + gm.profile().name());
                JsonObject p = params("{\"action\":\"write\",\"path\":\"profiles/%s.toml\",\"text\":\"\",\"for\":\"%s\"}", name, t);
                check(waits(gm, "file", p).status() == 202, "removing it brings the template's rights back");
                p.addProperty("text", good);
                RpcException e = waits(gm, "file", p);
                check(e.status() == 202 && Files.readString(copy).equals("version = 2\n"), "nothing written before the click: " + e.getMessage());
                Confirmations.Pending asked = gm.decisions().confirmations().get(e.details().get("id").getAsString());
                check(gm.decisions().decide(asked.nonce(), owner, true).decided(), "the owner applies it");
                gm.profiles().reread();
                check(gm.profile().name().equals(name) && gm.profile().source().equals("config"), "mended after the click: " + gm.profile().name());
            } finally {
                Files.deleteIfExists(copy);
                gm.profiles().reread();
            }
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_restrict")
    public static void restrictAppliesAtOnce(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            Setup.write(gm.profiles().worldToml(), new Setup.World("creative-friends", true, false));
            gm.profiles().reread();
            gm.profile();
            JsonObject r = gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"world.toml\",\"text\":\"profile = \\\"survival-friends\\\"\",\"for\":\"%s\"}", t))
                    .join().getAsJsonObject();
            check(r.get("how").getAsString().contains("only restricts") && profileOnDisk(gm).equals("survival-friends"), "narrowing at once: " + r);
            check(gm.setup() == null, "the owner chose: setup done");
        });
        h.succeed();
    }

    /**
     * What the owner decides holds for the server: the choice lands in the config folder, the world's own one goes, and
     * a new world's empty folder reads the same profile with setup done. {@code world/world.toml} is this world's alone.
     */
    @GameTest(template = "floor", batch = "gm_setup_server")
    public static void theOwnersChoiceOutlivesTheWorld(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            Setup.write(gm.profiles().worldToml(), new Setup.World("creative-friends", false, false));
            gm.profiles().reread();
            gm.profile();
            String write = "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"%s\",\"for\":\"" + t + "\"}";
            JsonObject r = gm.dispatch().invoke(GM, "file", params(write, "world.toml", "profile = \\\"survival-friends\\\"")).join().getAsJsonObject();
            check(r.get("kept").getAsString().startsWith("with the server"), "the answer says how long it lasts: " + r);
            check(!Files.exists(gm.profiles().worldToml()) && profileOnDisk(gm).equals("survival-friends"), "the last word holds here: " + profileOnDisk(gm));
            var next = new ua.zentix.almighty.policy.Profiles.Loaded(gm.profiles().ownerDir(), gm.profiles().serverToml(),
                    gm.profiles().worldToml().resolveSibling("another-world").resolve("world.toml"));
            check(!next.fresh() && next.world().equals(new Setup.World("survival-friends", false, false)), "a new world is set up: " + next.world());
            r = gm.dispatch().invoke(GM, "file", params(write, "world/world.toml", "profile = \\\"public\\\"")).join().getAsJsonObject();
            check(r.get("kept").getAsString().startsWith("with this world only") && profileOnDisk(gm).equals("public"), "this world's own: " + r);
            check(next.world().profile().equals("survival-friends"), "no other world's");
            RpcException e = waits(gm, "file", params(write, "world/world.toml", ""));
            check(e.status() == 202, "back to a server's profile that grants more: the owner's click, " + e.getMessage());
            // Nothing new for this world, but more than the server's choice gives the others: the click too.
            Setup.write(gm.profiles().serverToml(), new Setup.World("public", false, false));
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", false, false));
            gm.profiles().reread();
            gm.profile();
            e = waits(gm, "file", params(write, "world.toml", "profile = \\\"survival-friends\\\""));
            check(e.status() == 202, "widening every other world: the owner's click, " + e.getMessage());
            // The same while nobody chose for the server: the others have the suggestion, less than this world's own.
            Files.delete(gm.profiles().serverToml());
            GmGameTests.useProfile(h, gm, "creative-friends");
            e = waits(gm, "file", params(write, "world.toml", "profile = \\\"creative-friends\\\""));
            check(e.status() == 202 && !Files.exists(gm.profiles().serverToml()), "this world's wide profile made everyone's: " + e.getMessage());
            // Undoing a server write brings this world's own choice back with it.
            JsonObject before = gm.dispatch().invoke(GM, "file", params(write, "world.toml", "profile = \\\"public\\\"")).join().getAsJsonObject();
            check(before.has("replaced") && profileOnDisk(gm).equals("public"), "replaced, and said so: " + before);
            var id = java.util.regex.Pattern.compile("undo \\{change: (\\d+)}").matcher(before.get("undo").getAsString());
            check(id.find(), "the answer names its change: " + before);
            gm.dispatch().invoke(GM, "undo", params("{\"change\":%s,\"for\":\"%s\"}", id.group(1), t)).join();
            check(!Files.exists(gm.profiles().serverToml()) && profileOnDisk(gm).equals("creative-friends"), "both levels back: " + profileOnDisk(gm));
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_norms")
    public static void normsApplyAtOnceSetupEndsWithTheProfile(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", true, false));
            gm.profiles().reread();
            JsonObject r = gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"norms.md\",\"text\":\"Survival with three friends, small pranks are fine.\",\"for\":\"%s\"}", t))
                    .join().getAsJsonObject();
            check(gm.norms().text().startsWith("Survival with three friends"), "norms at once: " + gm.norms().text());
            // G45: norms choose no rights, so setup stays open and the answer says the profile is still to choose.
            check(gm.setup() != null && r.has("setup") && r.get("setup").getAsString().contains("world.toml"), "setup still open after norms: " + r);
            check(profileOnDisk(gm).equals("survival-friends"), "the profile stays");
            gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"world.toml\",\"text\":\"profile = \\\"survival-friends\\\"\",\"for\":\"%s\"}", t)).join();
            check(gm.setup() == null, "keeping the same profile is the choice: setup done");
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_single")
    public static void singleplayerNoQuestions(GameTestHelper h) throws Exception {
        withOwner(h, "preset = \"public\"\nidentity = \"proxy\"", (gm, owner, t) -> {
            // Without the host rule the player is a guest: their summon is refused.
            RpcException e = waits(gm, "command", params("{\"commands\":[\"summon pig ~ ~ ~\"],\"for\":\"%s\"}", t));
            check(e.status() == 403 || e.status() == 202, "a guest's summon does not just run: " + e.status());
            Setup.write(gm.profiles().worldToml(), new Setup.World("singleplayer", false, false));
            gm.profiles().reread();
            check(gm.profile().name().equals("singleplayer") && gm.setup() == null, "singleplayer: no setup to do");
            Nodes.host(owner.getUUID());
            String t2 = ticket(h, gm, owner, "summon a pig");
            var r = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"summon pig ~ ~ ~\"],\"for\":\"%s\"}", t2)).join();
            check(r.toString().contains("\"ok\":true"), "the host is the owner: done at once, nothing asked: " + r);
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_lan")
    public static void lanFirstGuestAsksHostOnce(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, host, t) -> {
            ServerPlayer guest = player(h, "lan-guest", UUID.randomUUID());
            ServerPlayer second = player(h, "lan-second", UUID.randomUUID());
            try {
                long seen = gm.streams().last();
                gm.lanGuest(guest, host.getUUID(), false);
                gm.lanGuest(host, host.getUUID(), true);
                check(gm.streams().read(seen, 100, 0).getAsJsonArray("events").isEmpty(), "not on LAN, or the host: nothing");
                gm.lanGuest(guest, host.getUUID(), true);
                gm.lanGuest(second, host.getUUID(), true);
                var events = gm.streams().read(seen, 100, 0).getAsJsonArray("events");
                check(events.size() == 1, "asked once per world: " + events);
                JsonObject ev = events.get(0).getAsJsonObject();
                check(ev.get("type").getAsString().equals("setup") && ev.get("kind").getAsString().equals("lan_guest")
                        && ev.get("host").getAsString().equals("setup-owner") && ev.get("ask").getAsString().contains("friends"), "the event: " + ev);
                check(gm.profiles().world().lanAsked(), "remembered in world.toml");
            } finally {
                h.getLevel().getServer().getPlayerList().remove(guest);
                h.getLevel().getServer().getPlayerList().remove(second);
            }
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_offline")
    public static void offlineIdentityWideningNeedsSecondConfirm(GameTestHelper h) throws Exception {
        withOwner(h, "preset = \"friends\"\nidentity = \"offline\"\nowners = [\"OWNER\"]", (gm, owner, t) -> {
            RpcException e = waits(gm, "file", params("{\"action\":\"write\",\"path\":\"world.toml\",\"text\":\"profile = \\\"creative-friends\\\"\",\"for\":\"%s\"}", t));
            check(e.status() == 202, "asked: " + e.status());
            Confirmations.Pending first = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            gm.decisions().decide(first.nonce(), owner, true);
            check(profileOnDisk(gm).equals(ua.zentix.almighty.policy.Profiles.DEFAULT), "one click is not enough on a server that verifies nobody");
            Confirmations.Pending second = null;
            for (Confirmations.Pending p : gm.decisions().confirmations().waiting()) {
                if (p.describe().toString().contains("Second check")) second = p;
            }
            check(second != null, "a second question, naming the offline identity");
            gm.decisions().decide(second.nonce(), owner, true);
            check(profileOnDisk(gm).equals("creative-friends"), "applied after the second click: " + profileOnDisk(gm));
        });
        h.succeed();
    }
    /** A call's answer: the result, or the refusal or question (202) it ended with. */
    private static Object answer(GmServer gm, String method, JsonObject p) {
        try {
            return gm.dispatch().invoke(GM, method, p).join();
        } catch (RpcException e) {
            return e;
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
    }

    /**
     * Refused or asked (202) on today's rules (a member: level 0; that night ENOT was a builder, and was asked): a
     * question is cancelled at once, as by a player who moved on (at most 3 questions wait per player).
     */
    private static void askedAndCancelled(GmServer gm, ServerPlayer requester, Object answer, String what) {
        check(answer instanceof RpcException e && (e.status() == 202 || e.status() == 403), what + " refused or asked on today's rules: " + answer);
        if (((RpcException) answer).status() != 202) return;
        Confirmations.Pending p = gm.decisions().confirmations().get(((RpcException) answer).details().get("id").getAsString());
        gm.decisions().decide(p.nonce(), requester, false);
    }

}
