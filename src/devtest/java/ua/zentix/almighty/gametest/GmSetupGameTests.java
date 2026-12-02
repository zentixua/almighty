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
            // Read now: the gate uses the last profile read (the tests' default until here).
            gm.profile();
            body.run(gm, owner, ticket(h, gm, owner, "let's set up the server"));
        } finally {
            Files.deleteIfExists(gm.norms().file());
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

    /**
     * F17 on the live server: an existing install (policy version 1, the world on the legacy template) runs ENOTzRPG's and
     * MartinFrances's requests of 29.11 (since E1.3 refused for their level where that night they were refused by the
     * game or asked; refused by the policy);
     * the owner's offer counts them from the audit, says how many the friends template would have run, and the owner's
     * switch makes ENOT's refused give run at once; undo goes back.
     */
    @GameTest(template = "floor", batch = "gm_setup_migrate", timeoutTicks = 200)
    public static void existingInstallOfferedWithNumbers(GameTestHelper h) throws Exception {
        UUID enotId = UUID.randomUUID(), martinId = UUID.randomUUID();
        ServerPlayer enot = player(h, "mig-ENOT", enotId), martin = player(h, "mig-Martin", martinId);
        try {
            withOwner(h, FRIENDS, (gm, owner, ownerTicket) -> {
                check(gm.policies().current().version() == 1 && gm.profile().name().equals("legacy") && gm.migrationOpen(),
                        "an existing install: version 1, legacy, the offer open");
                java.time.Instant since = java.time.Instant.now().minusSeconds(1);
                var at = h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
                String xyz = at.getX() + " " + at.getY() + " " + at.getZ();
                // R17: elytra and fireworks; a member runs at level 0 on the legacy template, so give (level 2) is
                // refused before it runs (E1.3; v1 ran it and the game refused it).
                Object r17 = answer(gm, "command", params("{\"commands\":[\"give mig-ENOT minecraft:elytra 1\",\"give mig-ENOT minecraft:firework_rocket 16\"],\"for\":\"%s\"}",
                        ticket(h, gm, enot, "elytra and fireworks")));
                check(r17 instanceof RpcException e17 && e17.status() == 403 && e17.details().has("needs_level"), "R17 refused for its level: " + r17);
                // R27, R28, R41, R42: v1 asked; the legacy template asks no requester and refuses them for their level.
                askedAndCancelled(gm, enot, answer(gm, "command", params("{\"commands\":[\"data get block " + xyz + "\"],\"for\":\"%s\"}",
                        ticket(h, gm, enot, "what is in the command block"))), "R27");
                askedAndCancelled(gm, enot, answer(gm, "command", params("{\"commands\":[\"spreadplayers " + at.getX() + " " + at.getZ()
                        + " 0 4 false mig-ENOT\"],\"for\":\"%s\"}", ticket(h, gm, enot, "tp me away from town"))), "R28");
                askedAndCancelled(gm, enot, answer(gm, "command", params("{\"commands\":[\"data get entity mig-ENOT LastDeathLocation\"],\"for\":\"%s\"}",
                        ticket(h, gm, enot, "where did I die"))), "R41");
                askedAndCancelled(gm, enot, answer(gm, "command", params("{\"commands\":[\"summon minecraft:villager " + xyz + "\",\"summon minecraft:villager " + xyz
                        + "\"],\"for\":\"%s\"}", ticket(h, gm, enot, "two villagers"))), "R42");
                // MartinFrances: another player's place, and a script: refused by nodes the template does not change.
                String mt = ticket(h, gm, martin, "where is ENOT");
                check(answer(gm, "player", params("{\"name\":\"mig-ENOT\",\"for\":\"%s\"}", mt)) instanceof RpcException e1 && e1.status() == 403, "player refused");
                check(answer(gm, "script", params("{\"code\":\"1\",\"for\":\"%s\"}", mt)) instanceof RpcException e2 && e2.status() == 403, "script refused");

                var offer = ua.zentix.almighty.policy.Migration.offer(gm.audit().since(since), since, gm.policies().current().owners(), id -> null);
                var en = offer.players().stream().filter(c -> c.player().equals(enotId)).findFirst().orElseThrow(() -> new GameTestAssertException("no ENOT in " + offer));
                var mf = offer.players().stream().filter(c -> c.player().equals(martinId)).findFirst().orElseThrow(() -> new GameTestAssertException("no Martin in " + offer));
                check(en.refused() == 5 && en.asked() == 0 && en.total() == 5 && en.wouldRun() == 5 && en.name().equals("mig-ENOT"), "ENOT: " + en);
                check(mf.refused() == 2 && mf.asked() == 0 && mf.wouldRun() == 0, "Martin: " + mf);
                check(offer.players().stream().noneMatch(c -> c.player().equals(owner.getUUID())), "the owner's own requests are not counted");
                String code = gm.switchCode(owner.getUUID());
                // The line for these two (the GameTest audit also holds other tests' players).
                var ours = new ua.zentix.almighty.policy.Migration.Offer(java.util.List.of(en, mf), java.util.List.of());
                String line = ua.zentix.almighty.policy.Prompts.migrationOffer(ours, gm.migrationProfile(), "en_us", code).getString();
                check(line.contains("mig-ENOT was refused " + (en.refused() == 1 ? "once" : en.refused() + " times")) && line.contains("With the survival-friends template, 5 of those would have just worked")
                        && line.contains("[Switch]") && line.contains("[Show me]"), "the owner's line: " + line);
                gm.audit().owner("test", "F17 offer", line);

                // [Switch] carries the code of the server's own line: a planted click with another code (or none) does nothing.
                check(!gm.useSwitchCode(owner.getUUID(), "00000000") && !gm.useSwitchCode(enotId, code), "a wrong code, or another player's");
                check(gm.useSwitchCode(owner.getUUID(), code) && !gm.useSwitchCode(owner.getUUID(), code), "the line's code, once");
                // The owner's click: this world decides by the template; ENOT's give runs at once now.
                check(gm.migrate("setup-owner") == null && profileOnDisk(gm).equals("survival-friends") && !gm.migrationOpen(), "switched");
                gm.profile();
                // Five refusals for their level did not cool ENOT's /gm down (E1.3: as v1's game refusals did not).
                Object again = answer(gm, "command", params("{\"commands\":[\"give mig-ENOT minecraft:elytra 1\"],\"for\":\"%s\"}", ticket(h, gm, enot, "elytra please")));
                check(again instanceof JsonElement && !ua.zentix.almighty.audit.Audit.gameRefused("command", (JsonElement) again)
                        && enot.getInventory().countItem(net.minecraft.world.item.Items.ELYTRA) == 1, "runs at once after the switch: " + again);
                check(gm.unmigrate("setup-owner") && profileOnDisk(gm).equals("legacy") && gm.migrationOpen(), "undo: back to today's rules");
            });
        } finally {
            h.getLevel().getServer().getPlayerList().remove(enot);
            h.getLevel().getServer().getPlayerList().remove(martin);
        }
        h.succeed();
    }
}
