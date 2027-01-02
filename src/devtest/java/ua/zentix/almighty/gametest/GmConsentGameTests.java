package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.ChatActions;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.xyz;

/**
 * Consent as rights on a real server (the {@code file} and {@code say} tool
 * descriptions: "a join button writes their grant, so the game may act on them until they leave"; "rights/grants/:
 * checked live, never beyond their own rights or the mind's, deleting it, its end or their /gm leave ends it at once").
 * A build battle's end: three participants granted {@code self.state} and {@code self.move} in zone {@code arena} to
 * mind {@code judge} by clicking its join button; none of them speaks; the judge puts all three in adventure mode and
 * teleports them. A non-participant is refused, and so is a participant once their grant ended or they left. The
 * judge runs at the host agent's member floor, where another player's game mode ({@code others.harm}) is the admin's,
 * so only consent lets it set theirs; an owner's deny of that kind to the agent stands above the consent.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmConsentGameTests {
    private GmConsentGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");
    private static final String JUDGE = "cg-judge";

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller c, String method, JsonObject p) {
        try {
            return gm.dispatch().invoke(c, method, p);
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static RpcException refused(CompletableFuture<JsonElement> f, String what) {
        try {
            f.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException(what + ": " + e.getCause());
        }
        throw new GameTestAssertException(what + ": it ran");
    }

    private static JsonObject commands(String... lines) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray c = new com.google.gson.JsonArray();
        for (String l : lines) c.add(l);
        p.add("commands", c);
        return p;
    }

    /**
     * A mind's call needs no for; it acts as whom its work carries and its result says so
     * ({@code as}): its owner before any line, the speaker of a line handed to its host, the weaker of two; for: null
     * changes nothing.
     */
    @GameTest(template = "floor", batch = "gm_default_for", timeoutTicks = 200)
    public static void aMindsCallSaysWhomItActsAs(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String mind = "df-companion";
        GmGameTests.mind(gm, mind);
        Caller c = GM.withMind(mind);
        try {
            String own = GmGameTests.now(as(gm, c, "status", new JsonObject())).getAsJsonObject().get("as").getAsString();
            check(own.startsWith("nobody (agent gm at its floor"), "no person owns it: the floor: " + own);
            UUID ann = UUID.randomUUID();
            Gt.answered(ann);
            gm.minds().line(mind, ann, "df_ann", 1, null, "how is the server?", null, null);
            lines(gm, mind);
            String one = GmGameTests.now(as(gm, c, "status", new JsonObject())).getAsJsonObject().get("as").getAsString();
            check(one.startsWith("df_ann ("), "as Ann: " + one);
            JsonObject none = new JsonObject();
            none.add("for", com.google.gson.JsonNull.INSTANCE);
            check(GmGameTests.now(as(gm, c, "status", none)).getAsJsonObject().get("as").getAsString().equals(one), "for: null changes nothing");
            UUID bo = UUID.randomUUID();
            Gt.answered(bo);
            gm.minds().line(mind, bo, "df_bo", 2, null, "me too", null, null);
            lines(gm, mind);
            String two = GmGameTests.now(as(gm, c, "status", new JsonObject())).getAsJsonObject().get("as").getAsString();
            check(two.startsWith("df_ann (") || two.startsWith("df_bo ("), "two people: the weaker (a tie: a person): " + two);
        } finally {
            gm.minds().close(mind, "test end");
        }
        h.succeed();
    }

    /**
     * A consent that runs out is heard by its two sides only: an event on its file's stream, a line to the person, a note to the
     * mind, which carries nobody's words: the mind may not name the person in {@code for} by it. Until then the right
     * is read by its sides, and by no other mind.
     */
    @GameTest(template = "floor", batch = "gm_consent_ended", timeoutTicks = 200)
    public static void aConsentThatRunsOutIsHeardByItsTwoSides(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<String> heard = new java.util.ArrayList<>();
        ServerPlayer ann = player(h, "ce_ann", UUID.randomUUID(), line -> heard.add(line.getString()));
        String judge = "ce-judge", other = "ce-other", path = "rights/grants/ce_ann/bb.json";
        Policy before = gm.policies().current();
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\"\nfloor = \"member\""));
            Nodes.refresh(h.getLevel().getServer());
            GmGameTests.mind(gm, judge);
            GmGameTests.mind(gm, other);
            GmGameTests.now(as(gm, GM.withMind(judge), "say", params("{\"deliveries\": [{\"to\": \"to/ce_ann\", \"text\": \"Join?\", \"buttons\": [{\"label\": \"Join\","
                    + " \"call\": {\"tool\": \"file\", \"args\": {\"action\": \"write\", \"path\": \"rights/grants/bb.json\", \"text\":"
                    + " \"{\\\"grantee\\\": \\\"ce-judge\\\", \\\"kinds\\\": [\\\"self.move\\\"], \\\"minutes\\\": 1}\"}}}]}]}")));
            h.getLevel().getServer().getCommands().performPrefixedCommand(ann.createCommandSourceStack(), "almighty act " + ChatActions.newest().id());
            check(gm.grants().of(ann.getUUID()).size() == 1, "her consent: " + gm.grants().all());
            long after = gm.streams().last(), now = System.currentTimeMillis();
            var ends = new ua.zentix.almighty.policy.rights.EndedRights(gm, now);
            ends.tick(now + 30_000);
            check(gm.streams().stream("file/" + path, after).isEmpty(), "not over yet");
            ends.tick(now + 90_000);
            ends.tick(now + 95_000);
            check(gm.streams().stream("file/" + path, after).size() == 1, "one end: " + gm.streams().stream("file/" + path, after));
            JsonObject events = params("{\"streams\":[\"file/*\"],\"after\":" + after + "}");
            check(GmGameTests.now(as(gm, GM.withMind(judge), "events", events.deepCopy())).toString().contains("\"end\""), "the mind it was given to hears it");
            check(!GmGameTests.now(as(gm, GM.withMind(other), "events", events.deepCopy())).toString().contains("ce_ann"), "another mind does not");
            check(heard.stream().anyMatch(l -> l.contains("ce-judge")), "she is told: " + heard);
            List<JsonObject> notes = gm.streams().stream("mind/" + judge, after);
            check(notes.size() == 1 && ua.zentix.almighty.stream.Words.of(notes.get(0)).isEmpty(), "a note by nobody: " + notes);
            JsonObject move = commands("tp ce_ann " + xyz(h.absolutePos(new BlockPos(2, 2, 2))));
            move.addProperty("for", "ce_ann");
            check(refused(as(gm, GM.withMind(judge), "command", move), "acting as her").status() == 403, "it may not act as her by the note");
        } finally {
            if (!gm.grants().of(ann.getUUID()).isEmpty()) GmGameTests.now(GmGameTests.call(h, "file", params("{\"action\":\"purge\",\"path\":\"" + path + "\"}")));
            gm.minds().close(judge, "test end");
            gm.minds().close(other, "test end");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(ann);
        }
        h.succeed();
    }

    /** The judge acts on its participants by their grants, never on others, never past a grant's end or a leave. */
    @GameTest(template = "floor", batch = "gm_consent", timeoutTicks = 200)
    public static void aJudgeActsOnParticipantsWhoGrantedItUntilTheyLeave(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        String dim = ua.zentix.almighty.world.Dims.id(h.getLevel());
        BlockPos lo = h.absolutePos(new BlockPos(0, -8, 0)), hi = h.absolutePos(new BlockPos(8, 12, 8));
        BlockPos stand = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(6, 2, 6));
        List<String> names = List.of("cg_a", "cg_b", "cg_c");
        List<ServerPlayer> them = new java.util.ArrayList<>();
        ServerPlayer outsider = null;
        Caller judge = GM.withMind(JUDGE);
        try {
            // The host agent's floor is member (self.state, self.move; others.harm, another player's mode, is the
            // admin's): the judge may set the mode of another player only by that player's consent.
            String owner = UUID.randomUUID().toString();
            java.util.function.Function<String, Policy> policy = deny -> {
                try {
                    return Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n"
                            + "[agents.gm]\nceiling = \"admin\"\nfloor = \"member\"\ndeny = [" + deny + "]\n"
                            + "[zones.arena]\ndim = \"" + dim + "\"\nfrom = [" + lo.getX() + ", " + lo.getY() + ", " + lo.getZ() + "]\nto = ["
                            + hi.getX() + ", " + hi.getY() + ", " + hi.getZ() + "]\n");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            gm.policies().set(policy.apply(""));
            for (String n : names) them.add(player(h, n, UUID.randomUUID()));
            outsider = player(h, "cg_d", UUID.randomUUID());
            Nodes.refresh(server);
            for (ServerPlayer p : them) GmGameTests.now(GmGameTests.call(h, "command", commands("tp " + ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " " + xyz(stand))));
            GmGameTests.now(GmGameTests.call(h, "command", commands("tp cg_d " + xyz(stand))));
            GmGameTests.mind(gm, JUDGE);

            // Before anyone joined: refused, and the refusal names the person who could allow it themselves.
            RpcException early = refused(as(gm, judge, "command", commands("gamemode adventure cg_a")), "no grant yet");
            check(early.status() == 403 && early.details().get("grant_from").toString().contains("cg_a"),
                    "refused, naming cg_a as who can allow it: " + early.getMessage() + " " + early.details());
            // Words never grant: the judge itself cannot write a grant in a participant's name.
            RpcException forged = refused(as(gm, judge, "file", params("{\"action\":\"write\",\"path\":\"rights/grants/cg_a/x.json\",\"text\":"
                    + "\"{\\\"grantee\\\":\\\"cg-judge\\\",\\\"kinds\\\":[\\\"self.state\\\"]}\"}")), "a mind writing a person's grant");
            check(forged.status() == 403, "a mind cannot grant for a person: " + forged.getMessage());

            // The join button: its call writes the clicker's grant (their own click, their consent), one file each.
            String join = "{\"deliveries\": [{\"to\": \"to/@a[name=!cg_d]\", \"text\": \"Build battle: join?\", \"buttons\": [{\"label\": \"Join\","
                    + " \"call\": {\"tool\": \"file\", \"args\": {\"action\": \"write\", \"path\": \"rights/grants/bb.json\", \"text\":"
                    + " \"{\\\"grantee\\\": \\\"cg-judge\\\", \\\"kinds\\\": [\\\"self.state\\\", \\\"self.move\\\"], \\\"zone\\\": \\\"arena\\\"}\"}}}]}]}";
            GmGameTests.now(as(gm, judge, "say", params(join)));
            String button = ChatActions.newest().id();
            for (ServerPlayer p : them) server.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "almighty act " + button);
            for (ServerPlayer p : them) {
                check(gm.grants().of(p.getUUID()).size() == 1, ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + "'s click wrote their grant: " + gm.grants().all().keySet());
                check(gm.grants().of(p.getUUID()).get(0).path().equals("rights/grants/" + ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + "/bb.json"),
                        "filed under its grantor: " + gm.grants().of(p.getUUID()).get(0).path());
            }

            // The battle ends; nobody speaks. The judge sets all three to adventure and teleports them out of the plots.
            for (ServerPlayer p : them) p.setGameMode(GameType.SURVIVAL);
            List<String> end = new java.util.ArrayList<>();
            for (String n : names) end.add("gamemode adventure " + n);
            for (String n : names) end.add("tp " + n + " " + xyz(out));
            GmGameTests.now(as(gm, judge, "command", commands(end.toArray(String[]::new))));
            for (ServerPlayer p : them) {
                check(p.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " in adventure: " + p.gameMode.getGameModeForPlayer());
                check(p.blockPosition().equals(out), ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " teleported: " + p.blockPosition());
            }

            // A non-participant: refused, and the call as a whole (the teleport beside it does not run either).
            RpcException other = refused(as(gm, judge, "command", commands("gamemode adventure cg_d", "tp cg_d " + xyz(out))), "a non-participant's mode");
            check(other.status() == 403, "a non-participant is refused: " + other.getMessage());
            check(outsider.blockPosition().equals(stand) && outsider.gameMode.getGameModeForPlayer() != GameType.ADVENTURE, "nothing ran on cg_d");

            // The owner's word stands above a player's consent: denying the kind to the agent refuses it for participants too.
            gm.policies().set(policy.apply("\"others.harm\""));
            RpcException denied = refused(as(gm, judge, "command", commands("gamemode survival cg_a")), "an owner's deny");
            check(denied.status() == 403, "an owner's deny holds over consent: " + denied.getMessage());
            check(them.get(0).gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "cg_a untouched");
            gm.policies().set(policy.apply(""));

            // A participant who left: /gm leave ends their consent at once; the others' stands.
            ServerPlayer c = them.get(2);
            server.getCommands().performPrefixedCommand(c.createCommandSourceStack(), "gm leave " + JUDGE);
            check(gm.grants().of(c.getUUID()).isEmpty(), "leaving removed cg_c's grant: " + gm.grants().all().keySet());
            RpcException left = refused(as(gm, judge, "command", commands("gamemode survival cg_c")), "a participant who left");
            check(left.status() == 403 && left.details().get("grant_from").toString().contains("cg_c"), "refused, naming cg_c: " + left.details());
            GmGameTests.now(as(gm, judge, "command", commands("gamemode survival cg_a")));
            check(them.get(0).gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "cg_a's grant still stands");

            // After its end the same call is refused at once.
            long now = System.currentTimeMillis();
            gm.grants().clock(() -> now + ua.zentix.almighty.policy.Grants.DEFAULT_MINUTES * 60_000 + 1);
            RpcException ended = refused(as(gm, judge, "command", commands("gamemode adventure cg_a")), "a grant past its end");
            check(ended.status() == 403, "past its end: refused: " + ended.getMessage());
        } finally {
            gm.grants().clock(null);
            purgeGrants(gm, them);
            if (gm.minds().close(JUDGE, "test") && gm.scopes().exists("mind:" + JUDGE)) gm.scopes().stop("mind:" + JUDGE, null, "test", false);
            gm.policies().set(before);
            for (ServerPlayer p : them) server.getPlayerList().remove(p);
            if (outsider != null) server.getPlayerList().remove(outsider);
        }
        h.succeed();
    }

    private static void purgeGrants(GmServer gm, List<ServerPlayer> them) throws RpcException {
        for (ServerPlayer p : them) {
            for (String g : gm.grants().leaving(p.getUUID(), null)) {
                gm.fileTree().call(new ua.zentix.almighty.bridge.Args(params("{\"action\":\"purge\",\"path\":\"%s\"}", g)),
                        ua.zentix.almighty.documents.FileAccess.Who.SERVER).join();
            }
        }
    }

    /** The lines the host is handed for {@code mind} so far. */
    private static List<JsonObject> lines(GmServer gm, String mind) {
        List<JsonObject> out = new java.util.ArrayList<>();
        gm.minds().quiet(() -> 0);   // the quiet window would hold a line just sent
        JsonObject r = GmGameTests.now(as(gm, GM, "host.poll", params("{\"wait\":0}"))).getAsJsonObject();
        for (JsonElement e : r.getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals(mind)) out.add(o);
        }
        return out;
    }

    /** Every line a mind has received so far (its stream), handed to the host first; acked or not. */
    private static List<JsonObject> received(GmServer gm, String mind) {
        lines(gm, mind);
        return gm.streams().stream("mind/" + mind, 0).stream().filter(e -> "line".equals(e.get("type").getAsString())).toList();
    }

    /**
     * The host's part: the mind's turns end (each handed delivery acked, the host says it is idle), then {@code p}
     * speaks: a new turn, acting for them alone.
     */
    private static void turn(GmServer gm, String mind, ServerPlayer p, String text) {
        JsonObject r = GmGameTests.now(as(gm, GM, "host.poll", params("{\"wait\":0}"))).getAsJsonObject();
        for (JsonElement e : r.getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("delivery") && o.has("mind") && o.get("mind").getAsString().equals(mind)) {
                GmGameTests.now(as(gm, GM, "host.ack", params("{\"mind\":\"%s\",\"delivery\":\"%s\"}", mind, o.get("delivery").getAsString())));
            }
        }
        GmGameTests.now(as(gm, GM, "host.report", params("{\"mind\":\"%s\",\"tasks\":[],\"spend_usd\":0,\"busy\":false}", mind)));
        say(gm, p, text);
        lines(gm, mind);
    }

    private static void say(GmServer gm, ServerPlayer p, String text) {
        check(gm.inbox().gm(p, text, "gm", () -> {}) == null, ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + "'s line accepted");
    }

    /**
     * A person's join is their consent to the game hearing them (the rule and file tool descriptions, the note
     * {@code compose_a_mode}): a builder starts a game, so its owner is the builder's companion acting for them (rules, but no
     * observe.lines, an admin's). It takes the lines of members who joined by their click on a join button (the game's,
     * or one their own companion offers when they ask in words; words never write a grant, not even on their ticket),
     * and of nobody else (403 naming the person who can allow it). /gm leave ends it at their next line, and a ticket
     * from before the leave cannot write it back; their take-back (/gm who release) outlasts a renewed join; stopping
     * the game's scope removes its claims.
     */
    @GameTest(template = "floor", batch = "gm_consent_join", timeoutTicks = 200)
    public static void aGameHearsTheMembersWhoJoinedItUntilTheyLeave(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        List<ServerPlayer> them = new java.util.ArrayList<>();
        UUID bossId = UUID.randomUUID();
        String host = ua.zentix.almighty.mind.Minds.companionName("jn_boss");
        String companionA = ua.zentix.almighty.mind.Minds.companionName("jn_a"), companionB = ua.zentix.almighty.mind.Minds.companionName("jn_b");
        Caller game = GM.withMind(host);
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]\n"
                    + "[agents.gm]\nceiling = \"admin\"\nfloor = \"member\"\n"));
            ServerPlayer boss = player(h, "jn_boss", bossId), a = player(h, "jn_a", UUID.randomUUID()), b = player(h, "jn_b", UUID.randomUUID());
            them.addAll(List.of(boss, a, b));
            check(gm.roles().set(bossId, "jn_boss", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test") == null, "jn_boss is a builder");
            Nodes.refresh(server);
            String claimA = "{\"on\":\"player/jn_a\",\"name\":\"jn-a\",\"claim\":true,\"priority\":10,\"for\":\"jn_boss\",\"then\":[{\"deliver\":\"mind/" + host + "\"}]}";
            String claimB = "{\"on\":\"player/jn_b\",\"name\":\"jn-b\",\"claim\":true,\"priority\":10,\"for\":\"jn_boss\",\"then\":[{\"deliver\":\"mind/" + host + "\"}]}";

            // The builder starts the game: their own companion owns it and acts for them.
            say(gm, boss, "start a game, I host it");
            check(received(gm, host).size() == 1, "the builder's line reached their companion: " + received(gm, host));

            // Not joined: the game may not take a member's lines, and the refusal names the member first.
            RpcException early = refused(as(gm, game, "rule.add", params(claimA)), "a claim before the join");
            check(early.status() == 403 && early.details().get("grant_from") != null && early.details().get("grant_from").toString().contains("jn_a")
                            && early.details().getAsJsonArray("who_can_allow").get(0).getAsString().equals("jn_a"),
                    "refused, naming jn_a first: " + early.getMessage() + " " + early.details());

            // jn_a asks in words: their companion may not write a grant on their line's ticket, but offers them a join button.
            say(gm, a, "I want to join the game");
            check(received(gm, companionA).size() == 1, "the line went to jn_a's companion: " + received(gm, companionA));
            String grantA = "{\"action\":\"write\",\"path\":\"rights/grants/game.json\",\"for\":\"jn_a\","
                    + "\"text\":\"{\\\"grantee\\\": \\\"" + host + "\\\", \\\"kinds\\\": [\\\"lines\\\"]}\"}";
            RpcException words = refused(as(gm, GM.withMind(companionA), "file", params(grantA)), "a grant on words");
            check(words.status() == 403, "words never write a grant: " + words.getMessage());
            String joinA = "{\"for\": \"jn_a\", \"deliveries\": [{\"to\": \"to/jn_a\", \"text\": \"Join the game?\", \"buttons\": [{\"label\": \"Join\","
                    + " \"call\": {\"tool\": \"file\", \"args\": {\"action\": \"write\", \"path\": \"rights/grants/game.json\", \"text\":"
                    + " \"{\\\"grantee\\\": \\\"" + host + "\\\", \\\"kinds\\\": [\\\"lines\\\"]}\"}}}]}]}";
            GmGameTests.now(as(gm, GM.withMind(companionA), "say", params(joinA)));
            server.getCommands().performPrefixedCommand(a.createCommandSourceStack(), "almighty act " + ChatActions.newest().id());
            check(gm.grants().of(a.getUUID()).size() == 1, "jn_a's click wrote their grant: " + gm.grants().all().keySet());

            GmGameTests.now(as(gm, game, "rule.add", params(claimA)));
            say(gm, a, "I am at the gate");
            List<JsonObject> heard = received(gm, host);
            check(heard.size() == 2 && heard.get(1).get("text").getAsString().equals("I am at the gate"), "the game heard jn_a: " + heard);
            check(received(gm, companionA).size() == 1, "jn_a's companion got nothing more");
            check(gm.minds().serves(host, a.getUUID()), "with jn_a's line in its work: the game acts for them");

            // jn_b joins by the game's button: their click writes their grant. The builder asks for it in a turn of
            // their own (while jn_a's words are in the game's work, it acts as jn_a, a member).
            turn(gm, host, boss, "let jn_b join");
            RpcException early2 = refused(as(gm, game, "rule.add", params(claimB)), "jn_b not joined yet");
            check(early2.status() == 403, "jn_b not joined: " + early2.getMessage());
            String join = "{\"for\": \"jn_boss\", \"deliveries\": [{\"to\": \"to/jn_b\", \"text\": \"The game starts: join?\", \"buttons\": [{\"label\": \"Join\","
                    + " \"call\": {\"tool\": \"file\", \"args\": {\"action\": \"write\", \"path\": \"rights/grants/game.json\", \"text\":"
                    + " \"{\\\"grantee\\\": \\\"" + host + "\\\", \\\"kinds\\\": [\\\"lines\\\"]}\"}}}]}]}";
            GmGameTests.now(as(gm, game, "say", params(join)));
            server.getCommands().performPrefixedCommand(b.createCommandSourceStack(), "almighty act " + ChatActions.newest().id());
            check(gm.grants().of(b.getUUID()).size() == 1, "jn_b's click wrote their grant: " + gm.grants().all().keySet());
            GmGameTests.now(as(gm, game, "rule.add", params(claimB)));
            say(gm, b, "ready");
            check(received(gm, host).size() == 4 && received(gm, host).get(3).get("text").getAsString().equals("ready"), "the game heard jn_b: " + received(gm, host));

            // jn_a leaves: their next line goes back to their companion; jn_b stays in the game.
            server.getCommands().performPrefixedCommand(a.createCommandSourceStack(), "gm leave " + host);
            check(gm.grants().of(a.getUUID()).isEmpty(), "leaving removed jn_a's grant");
            // The game read jn_a's words: it cannot write their join back (words never grant; a leave is final).
            RpcException back = refused(as(gm, game, "file", params(grantA)), "a join written back on old words");
            check(back.status() == 403 && gm.grants().of(a.getUUID()).isEmpty(), "a leave is final: " + back.getMessage());
            say(gm, a, "I left");
            check(received(gm, host).size() == 4, "the game no longer hears jn_a: " + received(gm, host));
            check(received(gm, companionA).size() == 2, "jn_a's companion hears them again: " + received(gm, companionA));
            say(gm, b, "still here");
            check(received(gm, host).size() == 5, "jn_b's lines still go to the game: " + received(gm, host));

            // jn_b takes their lines back from the game's claim but stays joined: renewing the join does not override that.
            check(gm.rules().claims().release("jn-b", b.getUUID(), "jn_b"), "jn_b took their lines back (/gm who release)");
            turn(gm, host, boss, "offer jn_b the join again");
            GmGameTests.now(as(gm, game, "say", params(join)));
            server.getCommands().performPrefixedCommand(b.createCommandSourceStack(), "almighty act " + ChatActions.newest().id());
            check(gm.grants().of(b.getUUID()).size() == 1, "jn_b's grant renewed: " + gm.grants().all().keySet());
            say(gm, b, "my own again");
            check(received(gm, host).size() == 6 && received(gm, companionB).size() == 1, "the take-back holds: " + received(gm, companionB));

            // The game stops: its scope's claims go with it, and jn_b's lines go to their own companion.
            gm.scopes().stop("mind:" + host, null, "test", false);
            check(!gm.rules().describe().toString().contains("\"jn-b\""), "the stop removed the game's claim: " + gm.rules().describe());
            say(gm, b, "the game ended?");
            check(received(gm, host).size() == 6, "the game hears nothing more");
            check(gm.minds().isLive(companionB) && received(gm, companionB).size() == 2, "jn_b's companion took the line: " + received(gm, companionB));
        } finally {
            for (String r : List.of("jn-a", "jn-b")) {
                try {
                    gm.dispatch().invoke(GM, "rule.remove", params("{\"name\":\"%s\"}", r));
                } catch (RpcException | RuntimeException ignored) {
                    // Not there.
                }
            }
            purgeGrants(gm, them);
            for (String m : List.of(host, companionA, companionB)) {
                if (gm.minds().close(m, "test") && gm.scopes().exists("mind:" + m)) gm.scopes().stop("mind:" + m, null, "test", false);
            }
            gm.roles().set(bossId, "jn_boss", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            for (ServerPlayer p : them) server.getPlayerList().remove(p);
        }
        h.succeed();
    }
}
