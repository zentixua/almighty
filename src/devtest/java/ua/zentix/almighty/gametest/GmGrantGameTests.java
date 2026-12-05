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
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.policy.Role;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * F10, the owner's one-line grant: on a friends profile a request beyond the player's rights goes at once to the
 * owner online as one line; [Allow] runs it once, [Members, tonight] and [Members, always] also give the right to the
 * requester's role, so the owner is asked about that right once; [Deny] quiets it for the evening; rights above a
 * builder's are never offered as a grant; a public server names no one and asks no one. (The plan's names
 * {@code GmDecideGameTests.*} belong to lane E1's F5 class; these are the same promises in their own class.)
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmGrantGameTests {
    private GmGrantGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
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

    private static RpcException refused(GmServer gm, String method, JsonObject p) {
        try {
            // A refusal by effect (F5) comes through the call's future, decided on the server thread.
            gm.dispatch().invoke(GM, method, p).join();
        } catch (RpcException e) {
            return e;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
        throw new GameTestAssertException(method + " was allowed: " + p);
    }

    /** The world on {@code profile}, friends policy with {@code owner}; returns what world.toml held before (or null). */
    private static String setUp(GameTestHelper h, GmServer gm, String profile, UUID owner, String preset) throws Exception {
        Path toml = gm.profiles().worldToml();
        String before = Files.isRegularFile(toml) ? Files.readString(toml) : null;
        Files.createDirectories(toml.getParent());
        Files.writeString(toml, "profile = \"" + profile + "\"\n");
        gm.profiles().refresh(h.getLevel().getServer().getResourceManager(), Long.MAX_VALUE / 2);
        check(gm.profile().name().equals(profile), "the world's profile: " + gm.profile().name());
        gm.policies().set(Policy.parse("preset = \"" + preset + "\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]"));
        Nodes.refresh(h.getLevel().getServer());
        gm.decisions().confirmations().forgetHourForTests();
        return before;
    }

    private static void tearDown(GameTestHelper h, GmServer gm, String toml, Policy policy, ServerPlayer... players) throws Exception {
        Path file = gm.profiles().worldToml();
        if (toml == null) Files.deleteIfExists(file);
        else Files.writeString(file, toml);
        gm.profiles().refresh(h.getLevel().getServer().getResourceManager(), Long.MAX_VALUE - 1);
        gm.policies().set(policy);
        gm.roles().clearKind(Node.AREA);
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    private static String area(GameTestHelper h, String ticket) {
        var at = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
        return String.format(java.util.Locale.ROOT, "{\"from\":[%d,%d],\"to\":[%d,%d],\"wait\":0,\"for\":\"%s\"}", at.getX(), at.getZ(), at.getX(), at.getZ(), ticket);
    }

    /** The leases held now (ids), to give back the ones a test takes. */
    private static java.util.Set<Long> leases(GmServer gm) {
        java.util.Set<Long> out = new java.util.HashSet<>();
        for (JsonElement e : gm.areas().describe()) out.add(e.getAsJsonObject().get("id").getAsLong());
        return out;
    }

    /** Leases the test took (the owner's approved call, the friend's own once granted) are given back. */
    private static void releaseAreas(GmServer gm, java.util.Set<Long> before) {
        for (long id : leases(gm)) {
            if (before.contains(id)) continue;
            var lease = gm.areas().get(id);
            if (lease != null) lease.release();
        }
    }

    @GameTest(template = "floor", batch = "gm_grant_always", timeoutTicks = 200)
    public static void ownerAskedOnceThenGrantApplies(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "grant-owner", ownerId), friend = player(h, "grant-friend", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        java.util.Set<Long> held = leases(gm);
        try {
            String t = ticket(h, gm, friend, "keep this area loaded");
            RpcException e = refused(gm, "area.prepare", params(area(h, t)));
            check(e.status() == 403 && e.details().get("asked").getAsBoolean(), "refused and asked: " + e.details());
            check(e.details().get("asking").getAsString().equals("grant-owner"), "asked the owner: " + e.details());
            check(e.details().get("plain").getAsString().endsWith("Asked grant-owner."), "plain: " + e.details().get("plain"));
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(p.grantRole == Role.MEMBER && p.ownerAsk, "a grant to members is offered: " + p.grantRole);
            check(gm.decisions().promptedFor(p.id).contains(ownerId), "the owner got the line at once");
            String line = Prompts.adminQuestion(p, "en_us", false, true).getString();
            check(line.contains("[Members, tonight]") && line.contains("[Members, always]"), "the owner's line: " + line);
            check(!Prompts.adminQuestion(p, "en_us", false, false).getString().contains("tonight"), "an admin sees no grant buttons");
            // The same request again while it waits: merged, not a second line.
            RpcException again = refused(gm, "area.prepare", params(area(h, t)));
            check(again.details().get("id").getAsString().equals(p.id) && p.count() == 2, "merged: " + again.details());
            check(!gm.decisions().grant(p.nonce(), friend, true).decided(), "the asker cannot grant");
            var answer = gm.decisions().grant(p.nonce(), owner, true);
            check(answer.decided(), "the owner's [Members, always]: " + answer.log());
            check(gm.roles().kindHeld(Node.AREA, Role.MEMBER), "members hold area now");
            // Never asked again: the next such request of any member just runs.
            String t2 = ticket(h, gm, friend, "and this one");
            JsonObject ran = gm.dispatch().invoke(GM, "area.prepare", params(area(h, t2))).join().getAsJsonObject();
            check(ran.has("id"), "the friend's own request runs at once: " + ran);
            check(gm.roles().kindGrants().size() == 1 && gm.roles().kindGrants().get(0).until() == 0, "always: " + gm.roles().kindGrants());
        } finally {
            releaseAreas(gm, held);
            tearDown(h, gm, toml, policy, owner, friend);
        }
        h.succeed();
    }

    /**
     * E2.14, L4 (words never grant rights; owner words propose a row): with the owner's own ticket, the agent's proposed
     * row "members: world.explosive until 06:00" applies at once and its receipt names the server's own reading of it;
     * an undo of the call's change ([Undo]) takes the row back; the same proposal on the agent's own initiative waits for
     * the owner's click; a never-granted kind is refused.
     */
    @GameTest(template = "floor", batch = "gm_grant_words", timeoutTicks = 200)
    public static void ownersWordsProposeATimeBoundRow(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "words-owner", ownerId);
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        try {
            check(!gm.roles().effectHeld("world.explosive", Role.MEMBER), "members hold no explosives on survival-friends");
            String t = ticket(h, gm, owner, "raid tonight: members may use TNT until morning");
            JsonObject row = gm.dispatch().invoke(GM, "grant", params("{\"kind\":\"world.explosive\",\"role\":\"member\",\"until\":\"06:00\",\"for\":\"%s\"}", t))
                    .join().getAsJsonObject();
            check(gm.roles().effectHeld("world.explosive", Role.MEMBER), "applied at once from the owner's request: " + row);
            check(row.get("receipt").getAsString().contains("explosions (world.explosive) for members and up, until"), "the server's reading: " + row);
            check(row.has("change") && row.has("until"), "a change to undo and the end: " + row);
            check(gm.roles().kindGrants().stream().anyMatch(g -> g.node().equals("effect:world.explosive") && g.until() > 0
                    && g.by().contains("words-owner")), "a time-bound row with its source: " + gm.roles().kindGrants());
            gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"for\":\"%s\"}", row.get("change").getAsLong(), t)).join();
            check(!gm.roles().effectHeld("world.explosive", Role.MEMBER), "[Undo] takes the row back");
            RpcException asked = refused(gm, "grant", params("{\"kind\":\"world.explosive\",\"role\":\"member\",\"until\":\"06:00\"}"));
            check(asked.status() == 202 && !gm.roles().effectHeld("world.explosive", Role.MEMBER), "unasked: waits for the owner's click: " + asked.status());
            check(gm.decisions().confirmations().get(asked.details().get("id").getAsString()).text.contains("explosions (world.explosive) for members"),
                    "the owner sees the server's summary");
            // G128: a right lifted for a role is the owner's table: an admin holding policy.approve cannot approve it.
            check(gm.decisions().confirmations().get(asked.details().get("id").getAsString()).needed == Role.OWNER, "only an owner approves a grant");
            RpcException never = refused(gm, "grant", params("{\"kind\":\"others.harm\",\"role\":\"member\",\"always\":true,\"for\":\"%s\"}", t));
            check(never.status() == 403, "a never-granted kind: " + never.getMessage());
            // The proposal waiting for the owner is answered no, so it leaves nothing waiting for later tests.
            gm.decisions().confirmations().decide(gm.decisions().confirmations().get(asked.details().get("id").getAsString()),
                    ownerId, "words-owner", false, n -> true);
        } finally {
            gm.decisions().confirmations().forgetHourForTests();
            gm.roles().clearKey("effect:world.explosive");
            tearDown(h, gm, toml, policy, owner);
        }
        h.succeed();
    }

    /**
     * E2.7, ADR-2: with nobody online who could allow it, the ask is not a wait for nobody. The agent gets a 403 that
     * names who can allow it and says they are not online, the ask waits in their inbox, and the player's request is
     * closed with that line.
     */
    @GameTest(template = "floor", batch = "gm_grant_not_online", timeoutTicks = 200)
    public static void noDeciderOnlineSaysSoAndWaitsInTheInbox(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "away-owner", ownerId), friend = player(h, "away-friend", UUID.randomUUID()),
                second = player(h, "away-second", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        // The owner was seen this run, then left: named, but not online to decide.
        h.getLevel().getServer().getPlayerList().remove(owner);
        Nodes.refresh(h.getLevel().getServer());
        java.util.Set<Long> held = leases(gm);
        try {
            String t = ticket(h, gm, friend, "keep this area loaded");
            check(gm.requests().openFor(friend.getUUID(), "gm") != null, "the message opened a request");
            RpcException e = refused(gm, "area.prepare", params(area(h, t)));
            check(e.status() == 403 && e.details().get("not_online").getAsBoolean() && !e.details().get("asked").getAsBoolean(),
                    "refused, nobody online: " + e.details());
            check(e.details().getAsJsonArray("who_can_allow").toString().contains("away-owner"), "names who can allow it: " + e.details());
            check(e.details().get("plain").getAsString().contains("They are not online now"), "says they are not online: " + e.details().get("plain"));
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(p != null && p.kind == Confirmations.Kind.ADMIN, "the ask waits in the inbox");
            check(gm.decisions().promptedFor(p.id).isEmpty(), "nobody was prompted");
            check(e.details().get("request_closed").getAsBoolean() && gm.requests().openFor(friend.getUUID(), "gm") == null,
                    "the request is closed: " + e.details());
            // After a restart nobody has seen the owner yet: still said, as "the server owner" (review of E2.7).
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]"));
            Nodes.refresh(h.getLevel().getServer());
            String t2 = ticket(h, gm, second, "keep this area loaded too");
            RpcException unseen = refused(gm, "area.prepare", params(area(h, t2)));
            check(unseen.details().has("not_online") && unseen.details().get("plain").getAsString().contains("server owner"),
                    "an owner never seen this run: " + unseen.details());
        } finally {
            gm.decisions().digestSeen();
            releaseAreas(gm, held);
            tearDown(h, gm, toml, policy, friend, second);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_grant_tonight", timeoutTicks = 200)
    public static void tonightGrantExpires(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "night-owner", ownerId), friend = player(h, "night-friend", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        java.util.Set<Long> held = leases(gm);
        try {
            String t = ticket(h, gm, friend, "keep this area loaded");
            RpcException e = refused(gm, "area.prepare", params(area(h, t)));
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            long before = System.currentTimeMillis();
            check(gm.decisions().grant(p.nonce(), owner, false).decided(), "[Members, tonight]");
            var g = gm.roles().kindGrants();
            java.time.ZoneId zone = gm.policies().current().timezone() != null ? gm.policies().current().timezone() : java.time.ZoneId.systemDefault();
            long six = Decisions.tonightEnd(before, zone);
            check(g.size() == 1 && Math.abs(g.get(0).until() - six) < 60_000 && g.get(0).until() > before, "until the next 06:00: " + g);
            check(gm.roles().kindHeld(Node.AREA, Role.MEMBER), "held tonight (its expiry: RolesTest.kindGrantExpires)");
            gm.roles().clearKind(Node.AREA);
            check(!gm.roles().kindHeld(Node.AREA, Role.MEMBER), "the owner takes it back (/almighty grants clear)");
        } finally {
            releaseAreas(gm, held);
            tearDown(h, gm, toml, policy, owner, friend);
        }
        h.succeed();
    }

    /** [Deny] quiets that right from that player for the evening: the next refusal says so and asks no one. */
    @GameTest(template = "floor", batch = "gm_grant_no", timeoutTicks = 200)
    public static void noQuietsTheAskForTheEvening(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "no-owner", ownerId), friend = player(h, "no-friend", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        try {
            String t = ticket(h, gm, friend, "keep this area loaded");
            RpcException e = refused(gm, "area.prepare", params(area(h, t)));
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(gm.decisions().decide(p.nonce(), owner, false).decided(), "[Deny]");
            // The old line's [Members, always] clicked after the answer gives nothing (review of #152).
            check(!gm.decisions().grant(p.nonce(), owner, true).decided(), "a decided ask grants nothing");
            check(!gm.roles().kindHeld(Node.AREA, Role.MEMBER), "nothing given after [Deny]");
            RpcException later = refused(gm, "area.prepare", params(area(h, ticket(h, gm, friend, "please"))));
            check(!later.details().get("asked").getAsBoolean() && later.details().get("plain").getAsString().endsWith("said no to this tonight."),
                    "quiet tonight: " + later.details());
        } finally {
            tearDown(h, gm, toml, policy, owner, friend);
        }
        h.succeed();
    }

    /** A right above a builder's (here: creative bots, admin) may be allowed once, never given to a role. */
    @GameTest(template = "floor", batch = "gm_grant_admin", timeoutTicks = 200)
    public static void noGrantButtonAboveBuilder(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "adm-owner", ownerId), friend = player(h, "adm-friend", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        try {
            String t = ticket(h, gm, friend, "spawn a creative helper");
            RpcException e = refused(gm, "bot.spawn", params("{\"name\":\"AdmBot\",\"gamemode\":\"creative\",\"for\":\"%s\"}", t));
            check(e.details().get("asked").getAsBoolean(), "the owner is asked: " + e.details());
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(p.grantRole == null, "no grant offered above a builder's rights");
            String line = Prompts.adminQuestion(p, "en_us", false, true).getString();
            check(!line.contains("tonight") && !line.contains("always") && line.contains("[Allow]"), "only [Allow] [Deny]: " + line);
            check(!gm.decisions().grant(p.nonce(), owner, true).decided(), "a typed grant is refused too");
            check(!gm.roles().kindHeld(Node.BOTS_ADMIN, Role.MEMBER), "nothing given");
            gm.decisions().decide(p.nonce(), owner, false);
            // The owner's engine is never even asked about.
            RpcException code = refused(gm, "script", params("{\"code\":\"1\",\"for\":\"%s\"}", t));
            check(!code.details().has("asked"), "code is not asked: " + code.details());
        } finally {
            tearDown(h, gm, toml, policy, owner, friend);
        }
        h.succeed();
    }

    private static JsonObject commands(String ticket, String... commands) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        for (String c : commands) list.add(c);
        p.add("commands", list);
        p.addProperty("for", ticket);
        return p;
    }

    private static boolean allOk(JsonElement result) {
        for (JsonElement r : result.getAsJsonArray()) if (!r.getAsJsonObject().get("ok").getAsBoolean()) return false;
        return true;
    }

    /**
     * F10 on F5's kinds: a friend's command taking from another player ({@code others.take}, a builder's on
     * survival-friends) asks the owner; [Members, always] runs it once as the friend (their {@code @s}, as [Allow] does)
     * and gives the kind to members, so the next such request runs at once and is never asked again.
     */
    @GameTest(template = "floor", batch = "gm_grant_effect", timeoutTicks = 200)
    public static void effectKindAskedOnceThenGrantApplies(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "ek-owner", ownerId), friend = player(h, "ek-friend", UUID.randomUUID()),
                bob = player(h, "ek-bob", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        try {
            bob.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 5));
            String t = ticket(h, gm, friend, "take Bob's dirt and give me a diamond");
            RpcException e = refused(gm, "command", commands(t, "clear ek-bob minecraft:dirt 2", "give @s minecraft:diamond 1"));
            check(e.status() == 403 && e.details().get("asked").getAsBoolean() && e.details().get("asking").getAsString().equals("ek-owner"),
                    "refused by kind and the owner asked: " + e.details());
            check(bob.getInventory().countItem(net.minecraft.world.item.Items.DIRT) == 5, "nothing ran before the answer");
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(p.grantRole == Role.MEMBER && p.grantKinds != null && p.grantKinds.equals(java.util.List.of("others.take")),
                    "members may be given others.take: " + p.grantRole + " " + p.grantKinds);
            String line = Prompts.adminQuestion(p, "en_us", false, true).getString();
            check(line.contains("[Members, always]"), "the owner's line: " + line);
            check(!gm.decisions().grant(p.nonce(), friend, true).decided(), "the asker cannot grant");
            check(gm.decisions().grant(p.nonce(), owner, true).decided(), "[Members, always]");
            check(gm.roles().effectHeld("others.take", Role.MEMBER) && !gm.roles().effectHeld("others.take", Role.GUEST), "members hold others.take");
            // The asked call ran once, as the friend: their @s, not the owner's.
            check(bob.getInventory().countItem(net.minecraft.world.item.Items.DIRT) == 3, "ran once: " + bob.getInventory().countItem(net.minecraft.world.item.Items.DIRT));
            check(friend.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND) == 1
                    && owner.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND) == 0, "as the friend: @s is the asker, not the owner");
            String t3 = ticket(h, gm, friend, "and once more");
            check(allOk(gm.dispatch().invoke(GM, "command", commands(t3, "clear ek-bob minecraft:dirt 1")).join()), "now at once, nobody asked");
            check(bob.getInventory().countItem(net.minecraft.world.item.Items.DIRT) == 2, "ran at once");
        } finally {
            gm.roles().clearKey(ua.zentix.almighty.policy.Roles.EFFECT + "others.take");
            tearDown(h, gm, toml, policy, owner, friend, bob);
        }
        h.succeed();
    }

    /** Harm to others (an admin's kind) may be allowed once, never given to a role; a typed grant gives nothing. */
    @GameTest(template = "floor", batch = "gm_grant_effect_harm", timeoutTicks = 200)
    public static void harmNeverGrantedToARole(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "eh-owner", ownerId), friend = player(h, "eh-friend", UUID.randomUUID()),
                bob = player(h, "eh-bob", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        try {
            String t = ticket(h, gm, friend, "kill Bob");
            RpcException e = refused(gm, "command", commands(t, "kill eh-bob"));
            check(e.details().get("asked").getAsBoolean(), "the owner is asked: " + e.details());
            Confirmations.Pending p = gm.decisions().confirmations().get(e.details().get("id").getAsString());
            check(p.grantRole == null && p.grantKinds == null, "no grant offered for others.harm");
            check(!Prompts.adminQuestion(p, "en_us", false, true).getString().contains("always"), "only [Allow] [Deny]");
            check(!gm.decisions().grant(p.nonce(), owner, true).decided(), "a typed grant is refused");
            check(!gm.roles().effectHeld("others.harm", Role.MEMBER) && bob.isAlive(), "nothing given, nothing run");
            check(gm.decisions().decide(p.nonce(), owner, false).decided(), "[Deny]");
            RpcException later = refused(gm, "command", commands(ticket(h, gm, friend, "please"), "kill eh-bob"));
            check(!later.details().get("asked").getAsBoolean() && later.details().get("plain").getAsString().endsWith("said no to this tonight."),
                    "quiet tonight: " + later.details());
        } finally {
            tearDown(h, gm, toml, policy, owner, friend, bob);
        }
        h.succeed();
    }

    /** A public server's profile refuses: "staff", no names, nobody asked. */
    @GameTest(template = "floor", batch = "gm_grant_public", timeoutTicks = 200)
    public static void publicSaysStaffNoNames(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "pub-owner", ownerId), guest = player(h, "pub-guest", UUID.randomUUID());
        String toml = setUp(h, gm, "public", ownerId, "public");
        try {
            String t = ticket(h, gm, guest, "build me a house");
            RpcException e = refused(gm, "build", params("{\"ops\":[],\"for\":\"%s\"}", t));
            check(e.details().getAsJsonArray("who_can_allow").toString().equals("[\"staff\"]"), "staff: " + e.details());
            check(!e.details().has("asked") && !e.toString().contains("pub-owner") && !e.details().toString().contains("pub-owner"), "no names, no ask: " + e.details());
            check(gm.decisions().confirmations().waitingForAdmins().stream().noneMatch(p -> "pub-guest".equals(p.requesterName)), "nobody asked");
        } finally {
            tearDown(h, gm, toml, policy, owner, guest);
        }
        h.succeed();
    }

    /**
     * G52 (principle 3, layer 2): a granting policy.toml write and a granting role call made with the owner's ticket
     * apply at once, and the owner gets the server's own rendering of what they grant with [Undo] (as grant's receipt);
     * the undo of each call's change takes the grant back; a restricting write sends no receipt.
     */
    @GameTest(template = "floor", batch = "gm_grant_receipts", timeoutTicks = 200)
    public static void grantsOnATicketSendTheServersReceipt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy policy = gm.policies().current();
        UUID ownerId = UUID.randomUUID();
        java.util.List<String> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
        ServerPlayer owner = player(h, "rcpt-owner", ownerId, c -> heard.add(c.getString()));
        ServerPlayer friend = player(h, "rcpt-friend", UUID.randomUUID());
        String toml = setUp(h, gm, "survival-friends", ownerId, "friends");
        Path file = gm.files().dir().resolve("policy.toml");
        String fileBefore = Files.isRegularFile(file) ? Files.readString(file) : null;
        String base = "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]\n";
        try {
            // A restricting write first (smaller quotas): applied, no receipt.
            String t = ticket(h, gm, owner, "fewer blocks per hour, please");
            gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"policy.toml\",\"text\":%s,\"for\":\"%s\"}",
                    new com.google.gson.JsonPrimitive(base + "[quotas]\nbuild_blocks = 10\n"), t)).join();
            check(gm.policies().current().limits().buildBlocks() == 10, "the restricting write applied");
            check(heard.stream().noneMatch(l -> l.contains("Granted from your words")), "no receipt for a restriction: " + heard);
            // A granting write (larger quotas): applied at once, the receipt is the server's reading of the two files.
            String t2 = ticket(h, gm, owner, "let people build a lot more");
            JsonObject wrote = gm.dispatch().invoke(GM, "file", params("{\"action\":\"write\",\"path\":\"policy.toml\",\"text\":%s,\"for\":\"%s\"}",
                    new com.google.gson.JsonPrimitive(base + "[quotas]\nbuild_blocks = 99999\n"), t2)).join().getAsJsonObject();
            check(gm.policies().current().limits().buildBlocks() == 99999, "applied at once from the owner's request: " + wrote);
            String receipt = heard.stream().filter(l -> l.contains("Granted from your words") && l.contains("policy.toml")).findFirst().orElse(null);
            check(receipt != null && receipt.contains("larger quotas") && receipt.contains("rcpt-owner's words via gm"),
                    "the server's own rendering: " + heard);
            check(receipt.contains("Undo"), "with [Undo]: " + receipt);
            long change = gm.journal().list(5).asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(o -> o.get("method").getAsString().equals("file")).findFirst().orElseThrow().get("id").getAsLong();
            gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"for\":\"%s\"}", change, t2)).join();
            check(gm.policies().current().limits().buildBlocks() == 10, "[Undo] takes the grant back: " + gm.policies().current().limits().buildBlocks());
            // A granting role on the owner's ticket: the receipt names the role, the player and the end.
            heard.clear();
            String t3 = ticket(h, gm, owner, "make rcpt-friend a builder for an hour");
            JsonObject role = gm.dispatch().invoke(GM, "role", params("{\"player\":\"rcpt-friend\",\"role\":\"builder\",\"duration\":\"1h\",\"for\":\"%s\"}", t3))
                    .join().getAsJsonObject();
            check(Nodes.role(friend.getUUID()) == Role.BUILDER, "applied at once: " + role);
            String said = heard.stream().filter(l -> l.contains("Granted from your words")).findFirst().orElse(null);
            check(said != null && said.contains("the builder role for rcpt-friend, until") && said.contains("Undo"), "the role's receipt: " + heard);
            long roleChange = gm.journal().list(5).asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(o -> o.get("method").getAsString().equals("role")).findFirst().orElseThrow().get("id").getAsLong();
            gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"for\":\"%s\"}", roleChange, t3)).join();
            Nodes.refresh(h.getLevel().getServer());
            check(Nodes.role(friend.getUUID()) == Role.MEMBER, "[Undo] takes the role back: " + Nodes.role(friend.getUUID()));
        } finally {
            gm.roles().setUntil(friend.getUUID(), "rcpt-friend", null, 0, Role.OWNER, "test");
            if (fileBefore == null) Files.deleteIfExists(file);
            else Files.writeString(file, fileBefore);
            tearDown(h, gm, toml, policy, owner, friend);
        }
        h.succeed();
    }
}
