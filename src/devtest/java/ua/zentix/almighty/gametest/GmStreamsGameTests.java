package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.Commands;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * C3 streams and C6 say on a live server: deliveries to different audiences in one tick, a line kept for an offline
 * player and shown at their join, vanilla selectors as audiences, game events on {@code game/<type>}, and who reads
 * which stream through {@code events}. Buttons: GmMarkupGameTests.aButtonRunsAsTheClickerWithinTheSendersRights.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmStreamsGameTests {
    private GmStreamsGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32), "spy", "s".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");
    private static final Caller SPY = new Caller(AGENTS.get("spy"), "test");

    private static boolean heard(List<Component> lines, String text) {
        for (Component c : lines) if (c.getString().contains(text)) return true;
        return false;
    }

    private static JsonArray read(GmServer gm, long after, String... streams) throws InterruptedException {
        return gm.streams().read(List.of(streams), after, 100, 0, Streams.ALL).getAsJsonArray("events");
    }

    /**
     * One say, several audiences, all delivered in the same tick: each person hears only their own line, each
     * line is on that person's {@code to/} stream, and a mind's note lands on {@code mind/<m>} with its delivery id.
     */
    @GameTest(template = "floor", batch = "gm_streams_audiences")
    public static void twoAudiencesInOneTick(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        GmGameTests.mind(gm, "scout");
        GmGameTests.mind(gm, "other");
        var server = h.getLevel().getServer();
        List<Component> toA = new ArrayList<>(), toB = new ArrayList<>();
        List<Integer> ticks = new ArrayList<>();
        ServerPlayer a = player(h, "wp1-ann", UUID.randomUUID(), c -> {
            toA.add(c);
            ticks.add(server.getTickCount());
        });
        ServerPlayer b = player(h, "wp1-ben", UUID.randomUUID(), c -> {
            toB.add(c);
            ticks.add(server.getTickCount());
        });
        try {
            long after = gm.streams().last();
            JsonObject r = gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-ann\", \"text\": \"for ann alone\"},"
                    + " {\"to\": \"to/wp1-ben\", \"text\": \"for ben alone\", \"as\": \"Old Hermit\"},"
                    + " {\"to\": \"mind/scout\", \"text\": \"watch the gate\"}, {\"to\": \"out/log\", \"text\": \"told both\"}]}")).join().getAsJsonObject();
            check(heard(toA, "for ann alone") && !heard(toA, "for ben alone"), "ann hears hers only: " + toA);
            check(heard(toB, "for ben alone") && !heard(toB, "for ann alone"), "ben hears his only: " + toB);
            check(heard(toB, "Old Hermit"), "a character speaks under its name: " + toB);
            check(ticks.stream().distinct().count() == 1, "all in one tick: " + ticks);
            JsonArray ds = r.getAsJsonArray("deliveries");
            check(ds.size() == 4, "one result per delivery: " + r);
            check(ds.get(0).getAsJsonObject().getAsJsonArray("received").get(0).getAsString().equals("wp1-ann"), "received: " + r);
            JsonArray ann = read(gm, after, "to/wp1-ann");
            check(ann.size() == 1 && ann.get(0).getAsJsonObject().get("text").getAsString().contains("for ann alone")
                    && ann.get(0).getAsJsonObject().getAsJsonObject("source").get("name").getAsString().equals("gm"),
                    "what ann was shown is on her to/ stream, sent by gm: " + ann);
            JsonArray note = read(gm, after, "mind/scout");
            check(note.size() == 1 && note.get(0).getAsJsonObject().get("type").getAsString().equals("note"), "the mind's note: " + note);
            String delivery = ds.get(2).getAsJsonObject().get("delivery").getAsString();
            check(delivery.equals("d" + note.get(0).getAsJsonObject().get("seq").getAsLong()), "delivery id d<seq>: " + r);
            check(read(gm, after, "out/log").size() == 1, "out/ is a stream too");
            check(read(gm, after, "to/wp1-ben").size() == 1, "and ben's line on his");
        } finally {
            server.getPlayerList().remove(a);
            server.getPlayerList().remove(b);
        }
        h.succeed();
    }

    /**
     * A line to an offline player is kept on {@code to/<p>} (kept: true) and shown when they join next, once
     * (replacing the receipts' kept lines and {@code kept_for_join}); a player the server never saw is a 404.
     */
    @GameTest(template = "floor", batch = "gm_streams_offline")
    public static void anOfflineLineIsShownAtJoin(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UUID id = UUID.randomUUID();
        ServerPlayer gone = player(h, "wp1-away", id);
        server.getPlayerList().remove(gone);
        long after = gm.streams().last();
        JsonObject r = gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-away\", \"text\": \"the bridge is fixed\"}]}"))
                .join().getAsJsonObject();
        check(r.getAsJsonArray("deliveries").get(0).getAsJsonObject().get("kept").getAsBoolean(), "kept for later: " + r);
        try {
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-never-seen\", \"text\": \"hi\"}]}")).join();
            check(false, "an unknown player is refused");
        } catch (java.util.concurrent.CompletionException e) {
            check(e.getCause() instanceof ua.zentix.almighty.bridge.RpcException x && x.status() == 404, "404: " + e.getCause());
        }
        List<Component> back = new ArrayList<>();
        ServerPlayer again = player(h, "wp1-away", id, back::add);
        try {
            check(heard(back, "the bridge is fixed"), "shown at join: " + back);
            JsonArray to = read(gm, after, "to/wp1-away");
            check(to.size() == 2 && to.get(1).getAsJsonObject().get("type").getAsString().equals("shown_at_join"), "marked shown: " + to);
            server.getPlayerList().remove(again);
            List<Component> third = new ArrayList<>();
            ServerPlayer once = player(h, "wp1-away", id, third::add);
            check(!heard(third, "the bridge is fixed"), "shown once: " + third);
            server.getPlayerList().remove(once);
        } finally {
            if (server.getPlayerList().getPlayer(id) != null) server.getPlayerList().remove(server.getPlayerList().getPlayer(id));
        }
        h.succeed();
    }

    /**
     * A line with a string past what a packet holds (65,535 bytes of UTF-8) is the sender's 400 and reaches nobody; the longest
     * allowed one encodes with the game's own codec, and so does a longer one already kept for the player's next join.
     */
    @GameTest(template = "floor", batch = "gm_streams_long")
    public static void aLineTooLongToSendIsRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<Component> heard = new ArrayList<>();
        UUID id = UUID.randomUUID();
        ServerPlayer p = player(h, "wp1-long", id, heard::add);
        try {
            heard.clear();
            String most = "я".repeat(32_767);
            for (String content : List.of("\"text\": \"" + most + "я\"", "\"component\": {\"text\": \"" + most + "я\"}",
                    "\"style\": \"title\", \"text\": \"" + most + "я\"")) {
                try {
                    gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-long\", \"text\": \"first\"}, {\"to\": \"to/wp1-long\", "
                            + content + "}]}")).join();
                    check(false, "too long, yet sent: " + content.substring(0, 30));
                } catch (java.util.concurrent.CompletionException e) {
                    check(e.getCause() instanceof ua.zentix.almighty.bridge.RpcException x && x.status() == 400 && x.getMessage().contains("65535"),
                            "400 with the limit: " + e.getCause());
                }
            }
            check(heard.isEmpty(), "a refused say sends none of its lines: " + heard.size());
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-long\", \"text\": \"" + most + "\"}]}")).join();
            // The limit is each string's, not the component's: a picture of many short parts is far longer in all.
            String parts = "{\"text\": \"█\", \"color\": \"#a1b2c3\"},".repeat(2500);
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-long\", \"component\": {\"text\": \"\", \"extra\": ["
                    + parts + "\"end\"]}}]}")).join();
            check(heard.size() == 2, "the longest line and a long component are said: " + heard.size());
            JsonObject notice = params("{\"key\": \"almighty.receipt.done\", \"args\": [\"" + most + most + "\"]}");
            gm.kept().keep(id, notice);
            gm.streams().append("to/wp1-long", ua.zentix.almighty.stream.Streams.Source.SERVER,
                    params("{\"type\": \"line\", \"uuid\": \"" + id + "\", \"kept\": true, \"text\": \"" + most + most + "\"}"));
            gm.kept().showKept(p);
            check(heard.size() == 4, "both kept lines are shown: " + heard.size());
            for (Component line : heard) GmGameTests.encode(h, line);
        } finally {
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * A player the server knows only by the name resolver (no kept {@code game/join}) counts as known once this
     * world holds their player data, never before: the resolver invents a profile for any name (26.x GameTest's mock
     * resolver, offline mode, a name Mojang knows). 1.21.1's GameTest server has no resolver: the name stays unknown.
     */
    @GameTest(template = "floor", batch = "gm_streams_playerdata")
    public static void aResolvedNameCountsOnlyWithPlayerData(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String name = "wp1-datonly";
        String to = "{\"deliveries\": [{\"to\": \"to/" + name + "\", \"text\": \"your plot is ready\"}]}";
        check(refused404(gm, to), "a resolved name with no player data is unknown");
        var resolved = ua.zentix.almighty.platform.Mc.cachedProfile(server, name);
        if (resolved == null) {
            h.succeed();
            return;
        }
        java.nio.file.Path dat = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_DATA_DIR)
                .resolve(ua.zentix.almighty.platform.Mc.id(resolved) + ".dat");
        java.nio.file.Files.createDirectories(dat.getParent());
        java.nio.file.Files.write(dat, new byte[0]);
        try {
            JsonObject r = gm.dispatch().invoke(GM, "say", params(to)).join().getAsJsonObject();
            check(r.getAsJsonArray("deliveries").get(0).getAsJsonObject().get("kept").getAsBoolean(), "kept once it has player data: " + r);
        } finally {
            java.nio.file.Files.deleteIfExists(dat);
        }
        h.succeed();
    }

    private static boolean refused404(GmServer gm, String params) throws Exception {
        try {
            gm.dispatch().invoke(GM, "say", params(params)).join();
            return false;
        } catch (java.util.concurrent.CompletionException e) {
            return e.getCause() instanceof ua.zentix.almighty.bridge.RpcException x && x.status() == 404;
        }
    }

    /** {@code to/@a[...]} is read by vanilla's selector parser; it reaches exactly the players it selects. */
    @GameTest(template = "floor", batch = "gm_streams_selector")
    public static void aSelectorPicksItsAudience(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        List<Component> tagged = new ArrayList<>(), other = new ArrayList<>();
        ServerPlayer q = player(h, "wp1-quest", UUID.randomUUID(), tagged::add);
        ServerPlayer p = player(h, "wp1-plain", UUID.randomUUID(), other::add);
        q.addTag("wp1_quest");
        try {
            JsonObject r = gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/@a[tag=wp1_quest]\", \"text\": \"the quest begins\"}]}"))
                    .join().getAsJsonObject();
            check(heard(tagged, "the quest begins"), "the tagged player hears it: " + tagged);
            check(!heard(other, "the quest begins"), "the other does not: " + other);
            JsonArray received = r.getAsJsonArray("deliveries").get(0).getAsJsonObject().getAsJsonArray("received");
            check(received.size() == 1 && received.get(0).getAsString().equals("wp1-quest"), "received: " + r);
            try {
                gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/@a[bogus=1]\", \"text\": \"x\"}]}")).join();
                check(false, "a bad selector is refused");
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                check(e.status() == 400, "400: " + e.getMessage());
            }
        } finally {
            server.getPlayerList().remove(q);
            server.getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** Game events land on {@code game/<type>}, stamped with the player as their source. */
    @GameTest(template = "floor", batch = "gm_streams_game")
    public static void aGameEventLandsOnItsStream(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        ServerPlayer p = player(h, "wp1-joiner", UUID.randomUUID());
        h.getLevel().getServer().getPlayerList().remove(p);
        JsonArray joins = read(gm, after, "game/join");
        check(joins.size() == 1 && joins.get(0).getAsJsonObject().get("player").getAsString().equals("wp1-joiner"), "join: " + joins);
        JsonObject source = joins.get(0).getAsJsonObject().getAsJsonObject("source");
        check(source.get("kind").getAsString().equals("player") && source.get("name").getAsString().equals("wp1-joiner"), "source: " + source);
        check(read(gm, after, "game/leave").size() == 1, "leave too");
        check(read(gm, after, "game/*").size() >= 2, "game/* reads both");
        // The host's limits are on system, with who reported them.
        long before = gm.streams().last();
        // One mind's limit (a global one would hold every person's status line).
        GmGameTests.mind(gm, "wp1-limited");
        gm.dispatch().invoke(GM, "host.limit", params("{\"reason\": \"model_limit\", \"mind\": \"wp1-limited\", \"detail\": \"rate limited\"}")).join();
        gm.minds().close("wp1-limited", "test");
        JsonArray limits = read(gm, before, "system");
        check(limits.size() == 1 && limits.get(0).getAsJsonObject().get("type").getAsString().equals("limit")
                && limits.get(0).getAsJsonObject().get("reason").getAsString().equals("model_limit")
                && limits.get(0).getAsJsonObject().getAsJsonObject("source").get("name").getAsString().equals("gm"), "limits on system: " + limits);
        h.succeed();
    }

    /**
     * C3 ACL through {@code events}: what a person was shown ({@code to/}) and their lines to another agent
     * ({@code player/}) are read by the sender, the agent they went to and holders of observe.lines, not by another
     * agent; a mind's inbox by that mind alone.
     */
    @GameTest(template = "floor", batch = "gm_streams_acl")
    public static void eventsReadsOnlyWhatTheCallerMay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        GmGameTests.mind(gm, "scout");
        GmGameTests.mind(gm, "other");
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID aliceId = UUID.randomUUID();
        ServerPlayer alice = player(h, "wp1-alice", aliceId);
        try {
            // gm at the owner floor (holds observe.lines), spy at the friends floor (member: it does not).
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID()
                    + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
            Nodes.refresh(server);
            long after = gm.streams().last();
            gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/wp1-alice\", \"text\": \"secret plan\"},"
                    + " {\"to\": \"mind/scout\", \"text\": \"for the scout\"}]}")).join();
            JsonObject line = new JsonObject();
            line.addProperty("type", "gm");
            line.addProperty("player", "wp1-alice");
            line.addProperty("uuid", aliceId.toString());
            line.addProperty("agent", "gm");
            line.addProperty("text", "only for gm");
            gm.streams().append("player/wp1-alice", Streams.Source.player("wp1-alice"), line);
            // A sender is matched by kind and name: a rule (or a player) named like the agent is not the agent.
            JsonObject byRule = new JsonObject();
            byRule.addProperty("type", "line");
            byRule.addProperty("text", "the rule's line");
            gm.streams().append("to/wp1-alice", Streams.Source.rule("spy"), byRule);
            gm.streams().append("mind/scout", Streams.Source.rule("spy"), byRule);
            String ask = String.format(java.util.Locale.ROOT, "{\"streams\": [\"to/*\", \"mind/*\", \"player/*\"], \"after\": %d}", after);
            JsonArray spy = gm.dispatch().invoke(SPY, "events", params(ask)).join().getAsJsonObject().getAsJsonArray("events");
            check(spy.isEmpty(), "another agent reads none of it: " + spy);
            JsonArray own = gm.dispatch().invoke(GM, "events", params(ask)).join().getAsJsonObject().getAsJsonArray("events");
            List<String> streams = new ArrayList<>();
            for (JsonElement e : own) streams.add(e.getAsJsonObject().get("stream").getAsString());
            check(streams.contains("to/wp1-alice") && streams.contains("player/wp1-alice") && streams.contains("mind/scout"),
                    "the sender reads what it sent and its own lines: " + streams);
            Caller scout = new Caller(AGENTS.get("spy"), "test", null, "scout");
            JsonArray inbox = gm.dispatch().invoke(scout, "events", params(ask)).join().getAsJsonObject().getAsJsonArray("events");
            check(inbox.size() == 2 && inbox.get(0).getAsJsonObject().get("stream").getAsString().equals("mind/scout") && inbox.get(1).getAsJsonObject().get("stream").getAsString().equals("mind/scout"), "the mind reads its inbox: " + inbox);
            Caller other = new Caller(AGENTS.get("spy"), "test", null, "other");
            check(gm.dispatch().invoke(other, "events", params(ask)).join().getAsJsonObject().getAsJsonArray("events").isEmpty(),
                    "another mind does not");
            // file/<path>: a change only to those who may read the file.
            long beforeFiles = gm.streams().last();
            gm.dispatch().invoke(GM.withMind("scout"), "file", params("{\"action\":\"write\",\"path\":\"games/wp1-secret.md\",\"text\":\"the traitor is Bob\",\"readers\":[\"scout\"]}")).join();
            gm.dispatch().invoke(GM.withMind("scout"), "file", params("{\"action\":\"write\",\"path\":\"games/wp1-open.md\",\"text\":\"the map\"}")).join();
            String files = String.format(java.util.Locale.ROOT, "{\"streams\": [\"file/*\"], \"after\": %d}", beforeFiles);
            List<String> spyFiles = new ArrayList<>(), scoutFiles = new ArrayList<>();
            for (JsonElement e : gm.dispatch().invoke(SPY, "events", params(files)).join().getAsJsonObject().getAsJsonArray("events")) {
                spyFiles.add(e.getAsJsonObject().get("stream").getAsString());
            }
            for (JsonElement e : gm.dispatch().invoke(scout, "events", params(files)).join().getAsJsonObject().getAsJsonArray("events")) {
                scoutFiles.add(e.getAsJsonObject().get("stream").getAsString());
            }
            check(spyFiles.equals(List.of("file/games/wp1-open.md")), "a private file's change is hidden from others: " + spyFiles);
            check(scoutFiles.equals(List.of("file/games/wp1-secret.md", "file/games/wp1-open.md")), "its reader sees both: " + scoutFiles);
            JsonObject page = gm.dispatch().invoke(SPY, "events", params(ask)).join().getAsJsonObject();
            check(page.get("next").getAsLong() == gm.streams().last(), "the cursor still passes what was hidden: " + page);
            // where: only what matches, of what the caller may read; the cursor passes the rest, hidden or not.
            String where = ask.substring(0, ask.length() - 1) + ", \"where\": {\"text\": {\"contains\": \"only for\"}}}";
            JsonObject found = gm.dispatch().invoke(GM, "events", params(where)).join().getAsJsonObject(), none = gm.dispatch().invoke(SPY, "events", params(where)).join().getAsJsonObject();
            check(found.getAsJsonArray("events").size() == 1 && found.getAsJsonArray("events").get(0).getAsJsonObject().get("text").getAsString().equals("only for gm")
                    && found.get("next").getAsLong() == gm.streams().last(), "found by its words: " + found);
            check(none.getAsJsonArray("events").isEmpty() && none.get("next").equals(found.get("next")) && none.get("dropped").equals(found.get("dropped")), "the filter tells nothing of what is hidden: " + none);
            for (String bad : new String[] {"games/*", "player", "system/rule.off"}) {
                try {
                    gm.dispatch().invoke(GM, "events", params("{\"streams\": [\"" + bad + "\"]}")).join();
                    throw new GameTestAssertException(bad + " was read");
                } catch (ua.zentix.almighty.bridge.RpcException e) {
                    check(e.status() == 400 && e.getMessage().contains(bad.split("/")[0]), bad + ": " + e.getMessage());
                }
            }
            // Without a cursor: the latest events, the older ones counted (those the caller may read: both files above, for the scout);
            // after 0 reads the log from its start.
            JsonObject latest = gm.dispatch().invoke(scout, "events", params("{\"streams\": [\"file/*\"], \"limit\": 1}")).join().getAsJsonObject();
            check(latest.getAsJsonArray("events").size() == 1 && latest.get("earlier").getAsInt() >= 1 && latest.get("next").getAsLong() == gm.streams().last()
                    && latest.getAsJsonArray("events").get(0).getAsJsonObject().get("seq").getAsLong() > beforeFiles, "the latest: " + latest);
            JsonObject first = gm.dispatch().invoke(scout, "events", params("{\"streams\": [\"file/*\"], \"after\": 0, \"limit\": 1}")).join().getAsJsonObject();
            check(!first.has("earlier") && first.get("next").getAsLong() < latest.get("next").getAsLong(), "from the start: " + first);
            // A line to the agent that the page leaves out is named, and does not count as read.
            JsonObject addressed = line.deepCopy();
            addressed.addProperty("addressed", true);
            long mine = gm.streams().append("player/wp1-alice", Streams.Source.player("wp1-alice"), addressed);
            gm.streams().append("player/wp1-alice", Streams.Source.player("wp1-alice"), line);
            JsonObject cut = gm.dispatch().invoke(GM, "events", params("{\"streams\": [\"player/*\"], \"limit\": 1}")).join().getAsJsonObject();
            check(cut.has("earlier_lines_after") && cut.get("earlier_lines_after").getAsLong() < mine, "the line is named: " + cut);
            check(GM.agent().readUpTo() < mine, "and not read: " + GM.agent().readUpTo() + ", the line " + mine);
            // The log is read a part at a time: more events than a part, and the page is still its end.
            JsonObject tick = new JsonObject();
            for (int i = 0; i < 2100; i++) gm.streams().append("game/wp1-many", Streams.Source.SERVER, tick);
            JsonObject end = gm.dispatch().invoke(GM, "events", params("{\"streams\": [\"player/*\", \"game/wp1-many\"], \"limit\": 3}")).join().getAsJsonObject();
            JsonArray last = end.getAsJsonArray("events");
            check(last.size() == 3 && last.get(2).getAsJsonObject().get("seq").getAsLong() == gm.streams().last() && end.get("next").getAsLong() == gm.streams().last()
                    && end.get("earlier").getAsInt() >= 2099 && end.get("earlier_lines_after").getAsLong() < mine, "the end of a long log: " + end);
        } finally {
            gm.policies().set(before);
            Nodes.refresh(server);
            server.getPlayerList().remove(alice);
        }
        h.succeed();
    }

    /** #679: a private line names the game master that speaks, a second agent by its own display name, now and when kept for a join. */
    @GameTest(template = "floor", batch = "gm_streams_speaker")
    public static void aPrivateLineNamesItsSpeaker(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        List<Component> heard = new ArrayList<>();
        Caller chaos = new Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("chaos", "c".repeat(32))).get("chaos"), "test");
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.chaos]\ndisplay_name = \"Chaos\"\n"
                    + "ceiling = \"owner\"\nfloor = \"owner\"\n"));
            ServerPlayer p = player(h, "wp1-two", id, heard::add);
            JsonObject say = params("{\"deliveries\": [{\"to\": \"to/wp1-two\", \"text\": \"boo\"}]}");
            gm.dispatch().invoke(chaos, "say", say).join();
            check(heard.stream().anyMatch(c -> GmConfirmGameTests.fallbacks(c).equals("Chaos \u2192 you: boo")), "said by its name: " + heard);
            server.getPlayerList().remove(p);
            heard.clear();
            gm.dispatch().invoke(chaos, "say", say).join();
            player(h, "wp1-two", id, heard::add);
            check(heard.stream().anyMatch(c -> GmConfirmGameTests.fallbacks(c).equals("Chaos \u2192 you: boo")), "kept with its name: " + heard);
        } finally {
            gm.policies().set(before);
            if (server.getPlayerList().getPlayer(id) != null) server.getPlayerList().remove(server.getPlayerList().getPlayer(id));
        }
        h.succeed();
    }

    /**
     * What players type is read by the game master without its free text, whatever the command is called: a login mod's
     * password reaches no stream, by any way of typing it, and what a typed argument read stays. The same for a rule on the
     * loader's command event, whose fields and script data come from the same function (NeoForge: Fabric has no such event).
     */
    @GameTest(template = "floor", batch = "gm_streams_typed")
    public static void aPasswordIsNeverReadWhateverItsCommand(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String secret = "hunter2-" + UUID.randomUUID();
        var string = com.mojang.brigadier.arguments.StringArgumentType.string();
        var word = com.mojang.brigadier.arguments.StringArgumentType.word();
        Gt.command(server, Commands.literal("gmt_enter").then(CommandTree.argument("password", com.mojang.brigadier.arguments.StringArgumentType.greedyString()).executes(c -> 1)));
        Gt.alias(server, "gmt_e", "gmt_enter");
        Gt.command(server, Commands.literal("gmt_account")
                .then(Commands.literal("change").then(CommandTree.argument("old", word).then(CommandTree.argument("new", string).executes(c -> 1))))
                .then(Commands.literal("pay").then(CommandTree.argument("sum", com.mojang.brigadier.arguments.IntegerArgumentType.integer())
                        .then(CommandTree.argument("note", word).executes(c -> 1)))));
        ServerPlayer p = player(h, "typed-ann", UUID.randomUUID());
        try {
            long after = gm.streams().last();
            //? if neoforge {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\":\"CommandEvent\",\"name\":\"typed-fields\",\"then\":[{\"say\":[{\"to\":\"out/typed\",\"text\":\"{command}\"}]}]}")).join();
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\":\"CommandEvent\",\"name\":\"typed-script\",\"then\":[{\"script\":\"gm.emit([typed: event])\"}]}")).join();
            //?}
            for (String typed : List.of(
                    // Understood whole: known by its shape.
                    "gmt_enter " + secret, "gmt_enter " + secret + " " + secret, "gmt_e " + secret, "execute as @s run gmt_enter " + secret,
                    "gmt_account change " + secret + " \"" + secret + " and more\"", "gmt_account pay 12 " + secret,
                    "kick @a[name=nobody-here] " + secret, "give @s minecraft:dirt 3", "setblock ~ ~10 ~ minecraft:air",
                    // Mistyped, one argument short, one too many: whatever stands there may be the password.
                    "gmt_entre " + secret, "gmt_account change " + secret, "gmt_account change a b " + secret, "gmt_account pay " + secret,
                    // A player's private words, as ever.
                    "msg typed-ann " + secret)) {
                server.getCommands().performPrefixedCommand(ua.zentix.almighty.platform.Mc.withLevel(p.createCommandSourceStack(), 4), typed);
            }
            List<String> seen = new ArrayList<>();
            for (JsonElement e : read(gm, after, "game/command")) seen.add(e.getAsJsonObject().get("command").getAsString());
            List<String> shown = List.of("gmt_enter <password>", "gmt_enter <password>", "gmt_e <password>", "execute as @s run gmt_enter <password>",
                    "gmt_account change <old> <new>", "gmt_account pay 12 <note>", "kick @a[name=nobody-here] <reason>", "give @s minecraft:dirt 3", "setblock ~ ~10 ~ minecraft:air");
            check(seen.equals(shown), "commands as the game master reads them: " + seen);
            //? if neoforge {
            List<String> filled = new ArrayList<>();
            for (JsonElement e : read(gm, after, "out/typed")) filled.add(e.getAsJsonObject().get("text").getAsString());
            check(filled.equals(shown), "a rule's fields: " + filled);
            check(read(gm, after, "game/emit").toString().contains("gmt_enter <password>"), "an event a script passes on: " + read(gm, after, "game/emit"));
            //?}
            String all = gm.streams().read(after, 1000, 0).toString();
            check(!all.contains(secret), "the password is in a stream: " + all);
        } finally {
            //? if neoforge {
            for (String rule : List.of("typed-fields", "typed-script")) gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"" + rule + "\"}")).join();
            //?}
            server.getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * Whoever joined under a name and has not logged in is not here ({@link ua.zentix.almighty.policy.Logins}): the client
     * part's channel takes no line of theirs, nothing kept or said for that person reaches them, they count as nobody
     * online, and neither their coming nor their going is told. Once logged in, all of it comes, once. A namesake's kept
     * lines stay the namesake's.
     */
    @GameTest(template = "floor", batch = "gm_streams_pending")
    public static void nobodyIsHereBeforeTheirLogin(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String name = "wp1-owner";
        UUID id = UUID.randomUUID();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable restore = () -> {
            Gt.LOGIN_PENDING.remove(id);
            gm.policies().set(before);
            ServerPlayer left = server.getPlayerList().getPlayer(id);
            if (left != null) server.getPlayerList().remove(left);
            Nodes.refresh(server);
        };
        List<Component> heard = new ArrayList<>();
        long after = gm.streams().last();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"offline\"\nowners = [\"" + id + "\"]"));
            Gt.loginMod();
            server.getPlayerList().remove(player(h, name, id));
            say(gm, name, "the vault code is kept");
            ServerPlayer namesake = player(h, name, UUID.randomUUID(), heard::add);
            server.getPlayerList().remove(namesake);
            check(!heard(heard, "the vault code"), "a namesake reads another's kept line: " + heard);
            // Back to the first one's name: the newest join is whom a line to an absent name means.
            server.getPlayerList().remove(player(h, name, id));
            say(gm, name, "the second code is kept");

            Gt.LOGIN_PENDING.add(id);
            after = gm.streams().last();
            ServerPlayer stranger = player(h, name, id, heard::add);
            Nodes.refresh(server);
            say(gm, name, "said while they stand there");
            ua.zentix.almighty.ui.UiChannel.receive(stranger, ASK);
            check(ua.zentix.almighty.feed.GmCommand.refusal(stranger, "let me in", "gm") != null, "a line of theirs is taken");
            check(!Nodes.onlineDeciders(ua.zentix.almighty.policy.Node.COMMAND, ua.zentix.almighty.policy.Role.ADMIN, null).contains(name), "they count as an owner online");
            server.getPlayerList().remove(stranger);
            check(heard.stream().noneMatch(c -> c.getString().contains("code") || c.getString().contains("said while")), "they read: " + heard);
            check(told(gm, after, name, "player/" + name, "game/join", "game/leave") == 0, "their line, join or leave was told");

            // A login mod in a version we do not know: a password player may be anybody, an account's UUID may not.
            check(ua.zentix.almighty.policy.Logins.UNSUPPORTED.pending(player(h, name + "2", UUID.nameUUIDFromBytes(new byte[1])))
                    && !ua.zentix.almighty.policy.Logins.UNSUPPORTED.pending(stranger), "who is let in unseen");
            server.getPlayerList().remove(server.getPlayerList().getPlayer(UUID.nameUUIDFromBytes(new byte[1])));

            ServerPlayer again = player(h, name, id, heard::add);
            Gt.LOGIN_PENDING.remove(id);
            long since = after;
            h.startSequence().thenIdle(2).thenExecute(() -> {
                try {
                    check(heard(heard, "the second code is kept") && heard(heard, "said while they stand there"), "kept lines after the login: " + heard);
                    check(told(gm, since, name, "game/join") == 1, "the join is told once");
                    ua.zentix.almighty.ui.UiChannel.receive(again, ASK);
                    check(told(gm, since, name, "player/" + name) == 1, "their line after the login");
                    server.getPlayerList().remove(again);
                    check(told(gm, since, name, "game/leave") == 1, "and their leaving");
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                } finally {
                    restore.run();
                }
            }).thenSucceed();
        } catch (Exception | Error e) {
            restore.run();
            throw e;
        }
    }

    //? if neoforge {
    /** A login mod stops waiting for somebody it throws out too: whoever is being disconnected never came, however long that takes. */
    @GameTest(template = "floor", batch = "gm_streams_thrown_out")
    public static void whoeverIsThrownOutNeverCame(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String name = "wp1-late";
        UUID id = UUID.randomUUID();
        Gt.loginMod();
        server.getPlayerList().remove(player(h, name, id));
        say(gm, name, "kept for the real one");
        long after = gm.streams().last();
        List<Component> heard = new ArrayList<>();
        Gt.LOGIN_PENDING.add(id);
        ServerPlayer stranger = player(h, name, id, heard::add);
        // As vanilla's disconnect begins; the client that reads nothing keeps it from going on.
        stranger.connection.getConnection().setReadOnly();
        Gt.LOGIN_PENDING.remove(id);
        h.startSequence().thenIdle(3).thenExecute(() -> {
            try {
                server.getPlayerList().remove(stranger);
                check(!heard(heard, "kept for the real one"), "they read: " + heard);
                check(told(gm, after, name, "game/join", "game/leave", "to/" + name) == 0, "a join, a leave or shown lines were told");
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }).thenSucceed();
    }
    //?}

    /**
     * Beside a login mod a name is a person only letter for letter, only once they logged in and only while one has it: names
     * in another case, and even the same one, are other people there. A right given by name never goes to a stranger.
     */
    @GameTest(template = "floor", batch = "gm_streams_names")
    public static void aNameIsOnePersonBesideALoginMod(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UUID ann = UUID.randomUUID(), twin = UUID.randomUUID(), namesake = UUID.randomUUID(), late = UUID.randomUUID();
        Gt.loginMod();
        try {
            // Within this one call: other tests run beside it on 26.x.
            ua.zentix.almighty.policy.Logins.check(ua.zentix.almighty.policy.Logins.Check.WORKS);
            server.getPlayerList().remove(player(h, "Names-Ann", ann));
            server.getPlayerList().remove(player(h, "names-ann", twin));
            check(ann.equals(ua.zentix.almighty.platform.Mc.id(gm.people().person("Names-Ann"))), "the one of this very name, though the other came last");
            check(gm.people().person("NAMES-ANN") == null, "no one of a name in another case");
            check(gm.people().knownPlayer("names-ann", null) != null && twin.equals(ua.zentix.almighty.platform.Mc.id(gm.people().knownPlayer("names-ann", null))), "a line is kept for whom it names");
            check(gm.people().taken("NAMES-ANN"), "nobody speaks as somebody in another case");
            server.getPlayerList().remove(player(h, "Names-Ann", namesake));
            check(gm.people().person("Names-Ann") == null && ann.equals(ua.zentix.almighty.platform.Mc.id(gm.people().person(ann.toString()))), "two of one name: only a UUID says who");
            Gt.LOGIN_PENDING.add(late);
            ServerPlayer stranger = player(h, "Names-Late", late);
            check(gm.people().person("Names-Late") == null, "a stranger who stands there is nobody");
            server.getPlayerList().remove(stranger);
            check(gm.people().person("Names-Late") == null, "nor is one who left without a login");
        } finally {
            ua.zentix.almighty.policy.Logins.check(ua.zentix.almighty.policy.Logins.Check.NONE);
            Gt.LOGIN_PENDING.remove(late);
            for (UUID id : List.of(ann, twin, namesake, late)) if (server.getPlayerList().getPlayer(id) != null) server.getPlayerList().remove(server.getPlayerList().getPlayer(id));
        }
        h.succeed();
    }

    /** What the client part sends from its long-text box. */
    private static final String ASK = "{\"type\":\"ask\",\"text\":\"make me rich\",\"via\":\"box\"}";

    /** Events of this player on these streams (others' tests run beside this one on 26.x). */
    private static int told(GmServer gm, long after, String name, String... streams) throws InterruptedException {
        int n = 0;
        for (JsonElement e : read(gm, after, streams)) if (name.equals(e.getAsJsonObject().get("player").getAsString())) n++;
        return n;
    }

    private static void say(GmServer gm, String name, String text) throws ua.zentix.almighty.bridge.RpcException {
        gm.dispatch().invoke(GM, "say", params("{\"deliveries\": [{\"to\": \"to/%s\", \"text\": \"%s\"}]}", name, text)).join();
    }
}
