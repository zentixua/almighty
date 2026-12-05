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
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Tickets;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Who asked (plan step 3): player events carry UUID, verification and language; the server decides what is addressed
 * to the GM, routes each message to one agent, mints a ticket bound to the player and agent, and limits each player
 * before anything is minted.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmInboxGameTests {
    private GmInboxGameTests() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static long end(GmServer gm) throws InterruptedException {
        return gm.streams().read(0, 4096, 0).get("next").getAsLong();
    }

    private static List<JsonObject> of(GmServer gm, long after, String player) throws InterruptedException {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement e : gm.streams().read(after, 4096, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            // An addressed line is on chat (as everyone saw it) and on player/<p> (as delivered): the delivered copy.
            if (o.get("stream").getAsString().equals("chat") && o.get("addressed").getAsBoolean()) continue;
            // What the player was shown is not what they said.
            if (o.get("stream").getAsString().startsWith("to/")) continue;
            if (o.has("player") && o.get("player").getAsString().equals(player)) out.add(o);
        }
        return out;
    }

    /** What the agent gm reads of this player's events through the bridge (filtered by its trust floor). */
    private static List<JsonObject> seen(GmServer gm, long after, String player) throws Exception {
        ua.zentix.almighty.bridge.Caller agent = new ua.zentix.almighty.bridge.Caller(
                ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
        List<JsonObject> out = new ArrayList<>();
        JsonObject page = gm.dispatch().invoke(agent, "events", params("{\"after\":%d,\"limit\":1000}", after)).join().getAsJsonObject();
        for (JsonElement e : page.getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (player.equals(o.has("player") ? o.get("player").getAsString() : o.has("from") ? o.get("from").getAsString() : null)) out.add(o);
        }
        return out;
    }

    /** Nothing of the player's reached the agent but the server's note that it was not passed on (gm_dropped, F12: no text). */
    private static boolean onlyDrops(List<JsonObject> events) {
        return events.stream().allMatch(e -> e.get("type").getAsString().equals("gm_dropped") && !e.has("text") && !e.has("ticket"));
    }

    private static void gmCommand(GameTestHelper h, ServerPlayer p, String text) {
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
    }

    /**
     * Lead's N6: a message routed by default to an absent agent belongs to the agent players are routed to now, but
     * only for a player who may reach that agent (its trust floor): an unverified player's message never moves to an
     * agent above guest; and never while the first agent runs.
     */
    @GameTest(template = "floor", batch = "gm_inbox_handover")
    public static void aKeptMessageFollowsOnlyWithinTrust(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID verified = UUID.randomUUID(), offline = UUID.nameUUIDFromBytes("OfflinePlayer:kept-b".getBytes(StandardCharsets.UTF_8));
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse(
                    "preset = \"friends\"\nidentity = \"proxy\"\n[agents.claude-code]\nceiling = \"owner\"\n"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            ua.zentix.almighty.bridge.Agents agents = ua.zentix.almighty.bridge.Agents.of(
                    java.util.Map.of("gm", "g".repeat(32), "claude-code", "c".repeat(32)));
            ua.zentix.almighty.feed.Inbox inbox = new ua.zentix.almighty.feed.Inbox(h.getLevel().getServer(), gm.streams(), gm.tickets(), () -> agents);
            check(!inbox.handsOver("gm", "claude-code", verified), "nobody runs: players still go to gm");
            agents.get("claude-code").seen("127.0.0.1");
            check(inbox.handsOver("gm", "claude-code", verified), "a verified member's kept message follows the owner's app");
            check(!inbox.handsOver("gm", "claude-code", offline), "an unverified player never reaches an agent above guest");
            agents.get("gm").seen("127.0.0.1");
            check(!inbox.handsOver("gm", "claude-code", verified), "gm runs: the message stays gm's");
        } finally {
            gm.policies().set(before);
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        }
        h.succeed();
    }

    /** Lead's F8: during /almighty pause a player's /gm is answered by the server ("paused"), not by silence. */
    @GameTest(template = "floor", batch = "gm_inbox_paused")
    public static void aPausedAgentsPlayerIsTold(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "paused_alex", UUID.randomUUID());
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        java.util.Set<String> kept = gm.pause().agents();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.pause().pause(null);
            gmCommand(h, p, "hello?");
            check(gm.inbox().toldAt(p.getUUID()) > 0, "the player was told the game master is paused");
        } finally {
            GmGameTests.endPauseOfAll(gm, kept);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_inbox")
    public static void gmMessagesCarryIdentityAndTicket(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID offline = UUID.nameUUIDFromBytes("OfflinePlayer:inbox-a".getBytes(StandardCharsets.UTF_8));
        ServerPlayer a = player(h, "inbox-a", offline);
        // Everyone is heard on public (floor guest): these tests are about the feed, not who may reach the agent.
        Policy before = open(gm);
        try {
            long after = end(gm);
            gmCommand(h, a, "build me a house");
            gmCommand(h, a, "@builder a tower");
            List<JsonObject> events = of(gm, after, "inbox-a");
            check(events.size() == 2, "events: " + events);
            JsonObject first = events.get(0), second = events.get(1);
            check(first.get("uuid").getAsString().equals(offline.toString()), "uuid: " + first);
            check(!first.get("verified").getAsBoolean(), "an offline (name-derived) UUID is unverified: " + first);
            check(first.has("lang") && first.get("via").getAsString().equals("gm") && first.get("addressed").getAsBoolean(), "fields: " + first);
            check(first.get("agent").getAsString().equals("gm"), "default agent: " + first);
            check(second.get("agent").getAsString().equals("builder") && second.get("text").getAsString().equals("a tower"), "routed: " + second);
            check(first.getAsJsonArray("untrusted").toString().contains("text"), "player text marked as data: " + first);
            Tickets.Ticket t = gm.tickets().check(first.get("ticket").getAsString(), "gm");
            check(t.player().equals(offline) && t.seq() == first.get("seq").getAsLong() && !t.verified(), "ticket: " + t);
            try {
                gm.tickets().check(second.get("ticket").getAsString(), "gm");
                throw new GameTestAssertException("the builder's ticket worked for gm");
            } catch (RpcException expected) {
                // Bound to the agent it was minted for.
            }
        } catch (RpcException e) {
            throw new GameTestAssertException(e.getMessage());
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_inbox")
    public static void chatAddressingAndConversation(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "inbox-b", UUID.randomUUID());
        ServerPlayer b = player(h, "inbox-c", UUID.randomUUID());
        // Everyone is heard on public (floor guest): these tests are about the feed, not who may reach the agent.
        Policy before = open(gm);
        try {
            long after = end(gm);
            gm.inbox().chat(a, base(a, "hello everyone"), "hello everyone");
            String name = ua.zentix.almighty.GmConfig.name();
            gm.inbox().chat(a, base(a, name + ", hi"), name + ", hi");
            List<JsonObject> events = of(gm, after, "inbox-b");
            check(!events.get(0).get("addressed").getAsBoolean() && !events.get(0).has("ticket"), "plain chat: " + events.get(0));
            check(events.get(1).get("via").getAsString().equals("name") && events.get(1).has("ticket"), "named: " + events.get(1));
            // b has not talked to the GM; a reply to b opens b's conversation.
            gm.inbox().chat(b, base(b, "and me"), "and me");
            now(GmGameTests.call(h, "say", params("{\"deliveries\":[{\"to\":\"to/inbox-c\",\"text\":\"hello\"}]}")));
            gm.inbox().chat(b, base(b, "thanks"), "thanks");
            List<JsonObject> bs = of(gm, after, "inbox-c");
            check(!bs.get(0).get("addressed").getAsBoolean(), "before the reply: " + bs.get(0));
            check(bs.get(1).get("via").getAsString().equals("conversation"), "after the reply: " + bs.get(1));
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
            h.getLevel().getServer().getPlayerList().remove(b);
        }
        h.succeed();
    }

    /**
     * G37, never silent: a line of an open conversation that does not reach the agent (over the conversation limit,
     * below the agent's floor) or reaches a paused agent is told to the player as a /gm line is; a solo player's
     * unaddressed chat over its limit stays quiet (it was not meant for the GM).
     */
    @GameTest(template = "floor", batch = "gm_inbox_conversation", timeoutTicks = 400)
    public static void aConversationLineIsNeverSilent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "conv-a", UUID.randomUUID());
        ServerPlayer b = player(h, "conv-b", UUID.randomUUID());
        Policy before = open(gm);
        java.util.Set<String> kept = gm.pause().agents();
        String name = ua.zentix.almighty.GmConfig.name();
        try {
            // Paused: a conversation line is answered by the server's "paused", as /gm is.
            gm.inbox().chat(a, base(a, name + ", hi"), name + ", hi");
            gm.pause().pause(null);
            gm.inbox().chat(a, base(a, "still there?"), "still there?");
            check(gm.inbox().toldAt(a.getUUID(), "almighty.gm.paused") > 0, "the player was told the game master is paused");
            GmGameTests.endPauseOfAll(gm, kept);
            // Over the conversation's own limit: a gm_dropped with input "conversation" and the time to try again.
            long after = end(gm);
            int limit = ua.zentix.almighty.GmConfig.FEED_GM_MESSAGES.get() * 5;
            // "still there?" counted one line of the limit already: the last of these is the one over it.
            for (int i = 0; i < limit; i++) gm.inbox().chat(a, base(a, "line " + i), "line " + i);
            List<JsonObject> drops = of(gm, after, "conv-a").stream().filter(e -> e.get("type").getAsString().equals("gm_dropped")
                    && e.get("reason").getAsString().equals(Inbox.LIMIT)).toList();
            check(drops.size() == 1 && drops.get(0).get("input").getAsString().equals("conversation")
                    && drops.get(0).get("retry_minutes").getAsLong() == 60, "one limit drop of the conversation: " + drops);
            check(gm.inbox().toldAt(a.getUUID(), "almighty.gm.slow_down_for") > 0, "the player was told to slow down");
            // Below the agent's floor: an open conversation's line stays quiet (the GM's own line opens conversations
            // with players it does not hear, who then chat with others); naming the GM is told "not heard".
            gm.inbox().chat(b, base(b, name + ", hello"), name + ", hello");
            gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\""));
            after = end(gm);
            gm.inbox().chat(b, base(b, "and the plan?"), "and the plan?");
            List<JsonObject> bs = of(gm, after, "conv-b");
            check(bs.stream().noneMatch(e -> e.get("type").getAsString().equals("gm_dropped")), "a conversation line is not nagged: " + bs);
            gm.inbox().chat(b, base(b, name + ", the plan?"), name + ", the plan?");
            check(gm.inbox().toldAt(b.getUUID(), "almighty.gm.not_heard") > 0, "naming the GM is told why");
        } finally {
            GmGameTests.endPauseOfAll(gm, kept);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
            h.getLevel().getServer().getPlayerList().remove(b);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_inbox")
    public static void floodStopsBeforeTheAgent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "inbox-d", UUID.randomUUID());
        // Everyone is heard on public (floor guest): these tests are about the feed, not who may reach the agent.
        Policy before = open(gm);
        try {
            long after = end(gm);
            int limit = ua.zentix.almighty.GmConfig.FEED_GM_MESSAGES.get();
            for (int i = 0; i < limit + 5; i++) gmCommand(h, a, "spam " + i);
            long minted = of(gm, after, "inbox-d").stream().filter(e -> e.get("type").getAsString().equals("gm")).count();
            check(minted == limit, "only " + limit + " messages minted: " + minted);
            // F12: each one over the limit is a gm_dropped event (never silent).
            check(of(gm, after, "inbox-d").stream().filter(e -> e.get("type").getAsString().equals("gm_dropped")).count() == 5, "5 drops");
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    /** Playtest 29.11: the owner pays for the agent, so the per-player limit never tells an owner to slow down. */
    @GameTest(template = "floor", batch = "gm_inbox")
    public static void theOwnerHasNoMessageLimit(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID id = UUID.randomUUID();
        ServerPlayer a = player(h, "inbox-o", id);
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\nowners = [\"" + id + "\"]"));
        try {
            long after = end(gm);
            int sent = ua.zentix.almighty.GmConfig.FEED_GM_MESSAGES.get() + 5;
            for (int i = 0; i < sent; i++) gmCommand(h, a, "build " + i);
            check(of(gm, after, "inbox-o").size() == sent, "every owner message minted: " + of(gm, after, "inbox-o").size());
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    /**
     * Lead's P16: the privacy notice comes once per player, not on every join; the player data keeps that it was
     * told (a scoreboard tag, so it outlives the session on every version and loader).
     */
    @GameTest(template = "floor", batch = "gm_inbox")
    public static void thePrivacyNoticeComesOncePerPlayer(GameTestHelper h) {
        ServerPlayer a = player(h, "notice-a", UUID.randomUUID());
        try {
            a.removeTag(ua.zentix.almighty.feed.FeedListeners.NOTICE_TAG);
            check(ua.zentix.almighty.feed.FeedListeners.privacyNotice(a), "told on the first join");
            check(ua.zentix.almighty.platform.Mc.tags(a).contains(ua.zentix.almighty.feed.FeedListeners.NOTICE_TAG), "remembered with the player");
            check(!ua.zentix.almighty.feed.FeedListeners.privacyNotice(a), "not told again");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    private static String ticketOf(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = end(gm);
        gmCommand(h, p, text);
        for (JsonObject o : of(gm, after, Mc.name(p.getGameProfile()))) if (o.get("type").getAsString().equals("gm")) return o.get("ticket").getAsString();
        throw new GameTestAssertException("no /gm event for " + Mc.name(p.getGameProfile()));
    }

    private static final ua.zentix.almighty.bridge.Caller AGENT = new ua.zentix.almighty.bridge.Caller(
            ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void refusedCall(GmServer gm, String method, JsonObject p) {
        try {
            gm.dispatch().invoke(AGENT, method, p);
        } catch (RpcException e) {
            check(e.status() == 403 && e.code().equals("policy"), method + ": " + e.status() + " " + e.getMessage());
            return;
        }
        throw new GameTestAssertException(method + " was allowed: " + p);
    }

    /**
     * E2.8: refusals never shut a player out. The /gm cool-down after five refused requests is deleted: ten refused
     * builds later the player's /gm still reaches the agent (refusals are still counted as friction).
     */
    @GameTest(template = "floor", batch = "gm_inbox_cool")
    public static void refusalsNeverCoolGmDown(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "cool-c", UUID.randomUUID());
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\""));
        try {
            String t = ticketOf(h, gm, a, "build me a castle");
            for (int i = 0; i < 10; i++) refusedCall(gm, "build", params("{\"ops\":[],\"for\":\"%s\"}", t));
            long after = end(gm);
            gmCommand(h, a, "please!");
            check(of(gm, after, "cool-c").stream().anyMatch(o -> o.get("type").getAsString().equals("gm")), "ten refusals: still heard");
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    /**
     * F12, never silent: a /gm the server does not pass on is a gm_dropped feed event (no text), an audit line, a
     * friction count, and a line to the player that says why.
     */
    @GameTest(template = "floor", batch = "gm_inbox_drop")
    public static void dropEmitsEventAndTellsPlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "drop-a", UUID.randomUUID());
        Policy before = gm.policies().current();
        try {
            // Private: only an owner reaches the agent; anyone else is not heard.
            gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\""));
            long after = end(gm);
            gmCommand(h, a, "secret plan");
            List<JsonObject> evs = of(gm, after, "drop-a");
            check(evs.size() == 1 && evs.get(0).get("type").getAsString().equals("gm_dropped")
                    && evs.get(0).get("reason").getAsString().equals(Inbox.NOT_HEARD), "one gm_dropped, not heard: " + evs);
            check(!evs.get(0).toString().contains("secret plan"), "the dropped text never reaches the feed: " + evs);
            check(gm.inbox().toldAt(a.getUUID(), "almighty.gm.not_heard") > 0, "the player was told why in chat");
            check(gm.audit().recent(5, e -> e.get("outcome").getAsString().equals("dropped")
                    && e.has("player") && e.get("player").getAsString().equals("drop-a")).size() == 1, "an audit line");
            // Public: heard; refused actions are friction, never a cool-down (E2.8).
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\""));
            String t = ticketOf(h, gm, a, "build");
            for (int i = 0; i < 5; i++) refusedCall(gm, "build", params("{\"ops\":[],\"for\":\"%s\"}", t));
            JsonObject mine = null;
            for (JsonElement p : gm.inbox().friction().snapshot(3_600_000L).getAsJsonArray("players")) {
                if (p.getAsJsonObject().get("uuid").getAsString().equals(a.getUUID().toString())) mine = p.getAsJsonObject();
            }
            check(mine != null && mine.get("drops").getAsInt() == 1 && mine.get("refusals").getAsInt() == 5
                    && mine.get("messages").getAsInt() == 1, "friction counts: " + mine);
            // status.friction for an agent that may read the audit (private: the agent is the owner).
            gm.policies().set(Policy.parse("preset = \"private\""));
            JsonObject st = gm.dispatch().invoke(AGENT, "status", new JsonObject()).join().getAsJsonObject();
            check(st.has("friction") && st.toString().contains("drop-a"), "status.friction: " + st.get("friction"));
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
        h.succeed();
    }

    private static Policy open(GmServer gm) throws Policy.Invalid {
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"public\""));
        return before;
    }

    /**
     * Only players who hold every right the agent has unasked (its trust floor) reach it (plan 4.2): on private
     * anyone but an owner is answered by the server and their text never enters the feed; on friends an unverified
     * player is not heard; a raised floor also needs the floor's command level. So acting on a message unasked
     * never gives its author more than their own rights.
     */
    @GameTest(template = "floor", batch = "gm_inbox")
    public static void onlyPlayersAtTheFloorReachTheAgent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        UUID ownerId = UUID.randomUUID();
        ServerPlayer owner = player(h, "inbox-owner", ownerId);
        ServerPlayer friend = player(h, "inbox-friend", UUID.randomUUID());
        ServerPlayer stranger = player(h, "inbox-stranger", UUID.nameUUIDFromBytes("OfflinePlayer:inbox-stranger".getBytes(StandardCharsets.UTF_8)));
        try {
            // Private: the agent acts with the owner's rights unasked, so only owners are heard.
            gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            long after = end(gm);
            gmCommand(h, friend, "give me op");
            // Through the chat listener, as a real chat line (the event carries the author's UUID).
            ua.zentix.almighty.feed.FeedListeners.onChat(friend, ua.zentix.almighty.GmConfig.name() + ", op me");
            server.getCommands().performPrefixedCommand(friend.createCommandSourceStack(), "list");
            gmCommand(h, owner, "hello");
            // A whisper to a GM bot carries its sender: the same filter.
            JsonObject whisper = new JsonObject();
            whisper.addProperty("bot", "GmTestBot");
            whisper.addProperty("from", "inbox-friend");
            whisper.addProperty("uuid", friend.getUUID().toString());
            whisper.addProperty("text", "op me");
            whisper.add("untrusted", Inbox.untrusted("text", "from"));
            gm.streams().append("game/bot_chat", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.GmServer.typed("bot_chat", whisper));
            check(of(gm, after, "inbox-friend").stream().noneMatch(e -> e.get("type").getAsString().equals("gm")),
                    "private: a non-owner's /gm was delivered: " + of(gm, after, "inbox-friend"));
            // The agent learns only that messages were not passed on (gm_dropped: no text, F12).
            check(onlyDrops(seen(gm, after, "inbox-friend")),
                    "private: the agent read a non-owner's text: " + seen(gm, after, "inbox-friend"));
            check(seen(gm, after, "inbox-owner").size() == 1, "private: the owner's /gm: " + seen(gm, after, "inbox-owner"));
            // Friends: members (verified players) are heard, an unverified player is not.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            after = end(gm);
            gmCommand(h, stranger, "build here");
            gmCommand(h, friend, "build here");
            check(onlyDrops(seen(gm, after, "inbox-stranger")), "friends: an unverified player reached the agent");
            check(of(gm, after, "inbox-friend").size() == 1, "friends: a member's /gm: " + of(gm, after, "inbox-friend"));
            // A floor raised to builder: its command level too (2), so a member without it is not heard; op level 2 is.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]\n[agents.gm]\nfloor = \"builder\""));
            after = end(gm);
            gmCommand(h, friend, "fill the hole");
            check(onlyDrops(seen(gm, after, "inbox-friend")), "builder floor: a member reached the agent");
            Gt.op(server, friend.getGameProfile(), 2);
            ua.zentix.almighty.policy.Nodes.refresh(server);
            gmCommand(h, friend, "fill the hole");
            check(of(gm, after, "inbox-friend").stream().filter(e -> e.get("type").getAsString().equals("gm")).count() == 1, "builder floor: a level-2 player: " + of(gm, after, "inbox-friend"));
            // Public: the floor is guest, everyone is heard.
            gm.policies().set(Policy.parse("preset = \"public\""));
            after = end(gm);
            gmCommand(h, stranger, "hi");
            check(of(gm, after, "inbox-stranger").size() == 1, "public: a guest's /gm");
        } finally {
            gm.policies().set(before);
            Gt.deop(server, friend.getGameProfile());
            ua.zentix.almighty.policy.Nodes.refresh(server);
            for (ServerPlayer p : List.of(owner, friend, stranger)) server.getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * E7.3 (layer 4: several GMs, each with its own name; one shared memory): names come from policy.toml. "Chaos, …"
     * goes to agent chaos and "Helper, …" to helper, each line marked named (no handover); the default agent's own words
     * still reach it; both lines are in the player's one transcript, which every agent's context reads.
     */
    @GameTest(template = "floor", batch = "gm_inbox_names", timeoutTicks = 100)
    public static void namesRouteToTheirAgentAndMemoryIsShared(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer a = player(h, "names-a", UUID.randomUUID());
        Policy before = gm.policies().current();
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\n[agents.chaos]\nnames = [\"chaos\", \"хаос\"]\ndisplay_name = \"Chaos\"\n"
                    + "[agents.helper]\nnames = [\"helper\"]\n"));
            long after = end(gm);
            gm.inbox().chat(a, base(a, "Chaos, blow up the old barn"), "Chaos, blow up the old barn");
            gm.inbox().chat(a, base(a, "Helper, a ladder please"), "Helper, a ladder please");
            gm.inbox().chat(a, base(a, "almighty, hi"), "almighty, hi");
            List<JsonObject> events = of(gm, after, "names-a");
            check(events.size() == 3, "three lines: " + events);
            check(events.get(0).get("agent").getAsString().equals("chaos") && events.get(0).get("via").getAsString().equals("name"),
                    "Chaos's line is chaos's: " + events.get(0));
            check(events.get(1).get("agent").getAsString().equals("helper"), "Helper's line is helper's: " + events.get(1));
            check(events.get(2).get("agent").getAsString().equals(ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get()),
                    "the default agent's own words still reach it: " + events.get(2));
            check(ua.zentix.almighty.GmConfig.displayName("chaos").equals("Chaos"), "chaos's own name in its lines");
            String dim = Mc.id(h.getLevel().dimension()).toString();
            net.minecraft.core.BlockPos at = a.blockPosition();
            h.succeedWhen(() -> {
                String context = gm.memory().context(a.getUUID(), "names-a", "barn ladder", dim, new int[]{at.getX(), at.getY(), at.getZ()});
                check(context.contains("old barn") && context.contains("ladder"), "one shared memory holds both: " + context);
            });
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
        }
    }

    private static JsonObject base(ServerPlayer p, String text) {
        JsonObject d = new JsonObject();
        d.addProperty("player", Mc.name(p.getGameProfile()));
        d.addProperty("text", text);
        return d;
    }
}
