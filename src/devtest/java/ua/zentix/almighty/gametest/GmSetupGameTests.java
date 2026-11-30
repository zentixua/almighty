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
import ua.zentix.almighty.mcp.signin.SignInCommand;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Setup;

import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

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

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.feed().read(0, 4096, 0).get("next").getAsLong();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.feed().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.get("player").getAsString().equals(Mc.name(p.getGameProfile()))) {
                return o.get("ticket").getAsString();
            }
        }
        throw new GameTestAssertException("no /gm event for " + Mc.name(p.getGameProfile()));
    }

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

    private static String profileOnDisk(GmServer gm) throws Exception {
        return Setup.world(gm.profiles().worldToml()).profile();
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
            Files.deleteIfExists(gm.profiles().worldToml());
            Files.deleteIfExists(gm.norms().file());
            gm.profiles().reread();
            body.run(gm, owner, ticket(h, gm, owner, "let's set up the server"));
        } finally {
            Files.deleteIfExists(gm.profiles().worldToml());
            Files.deleteIfExists(gm.norms().file());
            gm.profiles().reread();
            // Read now: the gate uses the last profile read, and the next test may be on legacy.
            gm.profile();
            Nodes.host(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(owner);
        }
    }

    private static final String FRIENDS = "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"OWNER\"]";

    /**
     * F17: an existing install (legacy, no setup pending) offers its owner one line with this server's own numbers:
     * a friend's request asked about today is counted, and how many would run on the friends profile; once a day; the
     * owner's own [Switch] (/almighty profile) puts the world on it, and legacy goes back.
     */
    @GameTest(template = "floor", batch = "gm_setup_migration")
    public static void existingInstallOfferedWithNumbers(GameTestHelper h) throws Exception {
        ServerPlayer[] friend = new ServerPlayer[1];
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            friend[0] = player(h, "setup-friend", UUID.randomUUID());
            check(gm.profile().name().equals("legacy") && !gm.profiles().world().setupPending(), "an existing install: legacy");
            String ft = GmDecideGameTests.ticket(h, gm, friend[0], "bread for the owner");
            // Today a member's summon is not theirs: a question, or a refusal for its level.
            RpcException asked = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(ft, "summon minecraft:villager ~ ~ ~ {NoAI:1b}"));
            check(asked.status() == 202 || asked.status() == 403, "today the summon meets the gate: " + asked.getMessage());
            var offer = ua.zentix.almighty.policy.MigrationOffer.of(gm.effects().recent());
            check(offer != null && offer.asked() >= 1 && offer.wouldRun() >= 1, "counted from the server's own record: " + offer);
            check(gm.migrationOffer(owner), "the owner is offered the switch");
            check(!gm.migrationOffer(owner), "once a day");
            check(!gm.migrationOffer(friend[0]), "never to a non-owner");
            var commands = h.getLevel().getServer().getCommands();
            commands.performPrefixedCommand(owner.createCommandSourceStack().withPermission(4), "almighty profile survival-friends");
            check(gm.profile().name().equals("survival-friends"), "the owner's click switched: " + gm.profile().name());
            // Now decided by effect: the same gift runs at once.
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(ft, "summon minecraft:villager ~ ~ ~ {NoAI:1b,Tags:[\"setup_mig\"]}"))),
                    "the summon runs at once on survival-friends");
            commands.performPrefixedCommand(h.getLevel().getServer().createCommandSourceStack().withSuppressedOutput(), "kill @e[tag=setup_mig]");
            commands.performPrefixedCommand(owner.createCommandSourceStack().withPermission(4), "almighty profile legacy");
            check(gm.profile().name().equals("legacy"), "back to legacy: " + gm.profile().name());
            // A friend cannot switch it (the command is the owner's).
            commands.performPrefixedCommand(friend[0].createCommandSourceStack().withPermission(4), "almighty profile creative-friends");
            check(gm.profile().name().equals("legacy"), "a non-owner operator cannot switch: " + gm.profile().name());
        });
        if (friend[0] != null) h.getLevel().getServer().getPlayerList().remove(friend[0]);
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_hint")
    public static void approveReplyCarriesSetupHint(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            check(SignInCommand.setupHint(gm).isEmpty(), "no hint on a world without open setup (existing installs)");
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", true, false));
            String hint = SignInCommand.setupHint(gm);
            check(hint.contains("two sentences") && hint.contains("survival-friends"), "approve reply: " + hint);
            JsonObject status = gm.dispatch().invoke(GM, "status", params("{}")).join().getAsJsonObject();
            check(status.has("setup") && status.getAsJsonObject("setup").get("hint").getAsString().contains("almighty:setup"), "status: " + status.get("setup"));
            long seen = gm.feed().read(0, 4096, 0).get("next").getAsLong();
            ticket(h, gm, owner, "hello");
            JsonObject page = gm.dispatch().invoke(GM, "events", params("{\"after\":%d}", seen)).join().getAsJsonObject();
            check(page.has("setup"), "the hint beside each request until setup is done: " + page.keySet());
            gm.profiles().setupDone();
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
            check(profileOnDisk(gm).equals("legacy"), "nothing applied before the click");
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            String shown = p.describe().toString();
            check(shown.contains("creative-friends") && shown.contains("from legacy"), "the server's own question: " + shown);
            check(!shown.contains("nothing dangerous"), "the agent's words are not in the owner's question: " + shown);
            check(gm.decisions().decide(p.nonce(), owner, true).decided(), "the owner applies it");
            check(profileOnDisk(gm).equals("creative-friends"), "applied after the click: " + profileOnDisk(gm));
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

    @GameTest(template = "floor", batch = "gm_setup_norms")
    public static void normsApplyAtOnce(GameTestHelper h) throws Exception {
        withOwner(h, FRIENDS, (gm, owner, t) -> {
            Setup.write(gm.profiles().worldToml(), new Setup.World("survival-friends", true, false));
            gm.dispatch().invoke(GM, "notes", params("{\"id\":\"server:norms\",\"text\":\"Survival with three friends, small pranks are fine.\",\"for\":\"%s\"}", t)).join();
            check(gm.norms().text().startsWith("Survival with three friends"), "norms at once: " + gm.norms().text());
            check(gm.setup() == null, "the owner described the server: setup done");
            check(profileOnDisk(gm).equals("survival-friends"), "the profile stays");
        });
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_setup_single")
    public static void singleplayerNoQuestions(GameTestHelper h) throws Exception {
        withOwner(h, "preset = \"friends\"\nidentity = \"proxy\"", (gm, owner, t) -> {
            // Without the host rule the player is a member: their summon is refused.
            RpcException e = waits(gm, "command", params("{\"commands\":[\"summon pig ~ ~ ~\"],\"for\":\"%s\"}", t));
            check(e.status() == 403 || e.status() == 202, "a member's summon does not just run: " + e.status());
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
                long seen = gm.feed().read(0, 4096, 0).get("next").getAsLong();
                gm.lanGuest(guest, host.getUUID(), false);
                gm.lanGuest(host, host.getUUID(), true);
                check(gm.feed().read(seen, 100, 0).getAsJsonArray("events").isEmpty(), "not on LAN, or the host: nothing");
                gm.lanGuest(guest, host.getUUID(), true);
                gm.lanGuest(second, host.getUUID(), true);
                var events = gm.feed().read(seen, 100, 0).getAsJsonArray("events");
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
            check(profileOnDisk(gm).equals("legacy"), "one click is not enough on a server that verifies nobody");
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
}
