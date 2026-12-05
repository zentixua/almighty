package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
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
import ua.zentix.almighty.feed.Requests;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Scaling X1 and X2 on a live server: a worker killed mid-request loses nothing (another takes the request, the
 * player gets one reply, the dead worker's late reply is refused); a restart keeps an open request (its ticket valid
 * again, not extended); a lease acts only for its own player. What the game masters remember is files (WP5,
 * {@code GmFilesGameTests}).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmRequestsGameTests {
    private GmRequestsGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static void gmCommand(GameTestHelper h, ServerPlayer p, String text) {
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
    }

    private static JsonObject call(GmServer gm, String method, JsonObject params) throws RpcException {
        return gm.dispatch().invoke(GM, method, params).join().getAsJsonObject();
    }

    /** Everyone is heard as a verified member (friends, proxy identity): the requests path, not the floor, is tested. */
    private static Policy friends(GameTestHelper h, GmServer gm) throws Policy.Invalid {
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        return before;
    }

    private static void restore(GameTestHelper h, GmServer gm, Policy before, ServerPlayer... players) {
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
        gm.policies().set(before);
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
    }

    /** Take every request queued now (a test starts from an empty queue). */
    private static void drain(GmServer gm) throws RpcException {
        for (int i = 0; i < 100; i++) {
            JsonObject r = call(gm, "requests.take", new JsonObject());
            if (r.get("request").isJsonNull()) return;
            if (!r.has("follow_up")) call(gm, "requests.done", params("{\"lease\":\"%s\"}", r.get("lease").getAsString()));
        }
    }

    /** X1: a worker killed mid-request; another takes it, the player gets one reply, the dead worker's late reply is refused. */
    @GameTest(template = "floor", batch = "gm_requests_killed", timeoutTicks = 100)
    public static void aKilledWorkersRequestIsTakenAgainAndAnsweredOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer ann = player(h, "x1-ann", UUID.randomUUID());
        try {
            drain(gm);
            gmCommand(h, ann, "build me a lighthouse by the bay");
            JsonObject a = call(gm, "requests.take", params("{\"worker\":\"a\"}"));
            check(a.get("player").getAsString().equals("x1-ann"), "worker a takes it: " + a);
            check(a.get("messages").toString().contains("build me a lighthouse"), "it carries the message: " + a);
            check(a.get("rights").getAsJsonObject().get("for").getAsString().equals("x1-ann")
                    && a.get("rights").getAsJsonObject().get("profile").getAsString().equals(gm.profile().name()), "with the player's rights and the world's profile (G45): " + a);
            String dead = a.get("lease").getAsString();
            // Worker a is killed: no heartbeat; its lease ends.
            gm.requests().tick(System.currentTimeMillis() + Requests.LEASE_MS + 1);
            JsonObject b = call(gm, "requests.take", params("{\"worker\":\"b\"}"));
            check(b.get("request").getAsString().equals(a.get("request").getAsString()), "worker b takes the same request: " + b);
            check(b.get("attempts").getAsInt() == 1, "one lease lost: " + b);
            String live = b.get("lease").getAsString();
            try {
                gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/x1-ann\",\"text\":\"On it!\"}],\"lease\":\"%s\"}", dead));
                throw new GameTestAssertException("the dead worker's late reply ran");
            } catch (RpcException e) {
                check(e.status() == 409 && e.code().equals("lease"), "refused as an ended lease: " + e.getMessage());
            }
            // G39: nor with the request's ticket beside its old lease, while worker b holds the request.
            try {
                gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/x1-ann\",\"text\":\"On it!\"}],\"for\":\"%s\",\"lease\":\"%s\"}",
                        a.get("ticket").getAsString(), dead));
                throw new GameTestAssertException("the dead worker's late reply with its ticket ran");
            } catch (RpcException e) {
                check(e.status() == 409 && e.code().equals("lease"), "refused: another lease holds it: " + e.getMessage());
            }
            call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/x1-ann\",\"text\":\"On it!\"}],\"lease\":\"%s\"}", live));
            check(call(gm, "requests.done", params("{\"lease\":\"%s\"}", live)).get("closed").getAsBoolean(), "closed");
            check(gm.requests().openFor(ann.getUUID()) == null, "nothing left open");
        } finally {
            restore(h, gm, before, ann);
        }
        h.succeed();
    }

    /**
     * VISION S4 ("If a worker fails, another picks it up and continues from what was already said, so nothing is lost or
     * repeated"): worker A takes Ann's request, tells her it is building under its lease, places a block and then its
     * lease lapses. Worker B's take carries what A did: the message A answered ({@code answered: 1}), A's line in the
     * notes ("you: Building the lighthouse now") and that A already acted ({@code acted: true}), so B checks the
     * world before doing it again.
     */
    @GameTest(template = "floor", batch = "gm_requests_taken_over", timeoutTicks = 100)
    public static void aTakenOverRequestCarriesWhatWasSaid(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer ann = player(h, "s4-ann", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            drain(gm);
            gmCommand(h, ann, "build me a lighthouse");
            JsonObject a = call(gm, "requests.take", params("{\"worker\":\"a\"}"));
            check(a.get("player").getAsString().equals("s4-ann") && !a.has("answered") && !a.has("acted"), "worker a takes it fresh: " + a);
            String lease = a.get("lease").getAsString();
            call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/s4-ann\",\"text\":\"Building the lighthouse now\"}],\"for\":\"%s\",\"lease\":\"%s\"}",
                    a.get("ticket").getAsString(), lease));
            gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"],\"lease\":\"%s\"}",
                    at.getX(), at.getY(), at.getZ(), lease)).join();
            check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.STONE), "worker a placed the block");
            // Worker a dies: no heartbeat; its lease ends.
            gm.requests().tick(System.currentTimeMillis() + Requests.LEASE_MS + 1);
            JsonObject b = call(gm, "requests.take", params("{\"worker\":\"b\"}"));
            check(b.get("request").getAsString().equals(a.get("request").getAsString()), "worker b takes the same request: " + b);
            check(b.has("answered") && b.get("answered").getAsInt() == 1, "the message a answered is marked: " + b);
            check(b.has("notes") && b.get("notes").toString().contains("you: Building the lighthouse now"), "what a said is in its notes: " + b);
            check(b.has("acted") && b.get("acted").getAsBoolean(), "and that a acted: " + b);
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", b.get("lease").getAsString()));
        } finally {
            h.getLevel().setBlockAndUpdate(at, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            restore(h, gm, before, ann);
        }
        h.succeed();
    }

    /** ADR-6 (E0.4): a request nobody took within the idle time is dropped, and its player is told in their language. */
    @GameTest(template = "floor", batch = "gm_requests_idle_drop", timeoutTicks = 100)
    public static void anIdleDropIsToldToThePlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer ann = player(h, "e04-ann", UUID.randomUUID());
        try {
            // A request whose message is older than the idle time (the server's clock is not moved: tests run side by
            // side on 26.x and their requests must not drop).
            long now = System.currentTimeMillis();
            gm.requests().message(ann.getUUID(), "e04-ann", "gm", new Requests.Message(null, "build me a mill", now - Requests.IDLE_MS - 1,
                    "gm", null, "minecraft:overworld", new int[] {0, 64, 0}), true, false);
            check(gm.requests().openFor(ann.getUUID()) != null, "the request is open");
            gm.requests().tick(now);
            check(gm.requests().openFor(ann.getUUID()) == null, "dropped after the idle time");
            gm.tellDrops();
            check(gm.inbox().toldAt(ann.getUUID(), "almighty.request.dropped.idle") > 0, "the player was told");
            check(gm.requests().describe().getAsJsonObject("dropped").get("idle").getAsLong() >= 1, "counted in status");
        } finally {
            restore(h, gm, before, ann);
        }
        h.succeed();
    }

    /** G69: a request dropped while its player was offline is told when they join next, once. */
    @GameTest(template = "floor", batch = "gm_requests_offline_drop", timeoutTicks = 100)
    public static void anOfflineDropIsToldAtTheNextJoin(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        UUID id = UUID.randomUUID();
        ServerPlayer ann = null;
        try {
            long now = System.currentTimeMillis();
            gm.requests().message(id, "g69-ann", "gm", new Requests.Message(null, "build me a mill", now - Requests.IDLE_MS - 1,
                    "gm", null, "minecraft:overworld", new int[] {0, 64, 0}), true, false);
            gm.requests().tick(now);
            gm.tellDrops();
            check(gm.inbox().toldAt(id, "almighty.request.dropped.idle") == 0, "nobody told while offline");
            // Joining runs the login hook (FeedListeners.onLogin), which tells the missed drop.
            ann = player(h, "g69-ann", id);
            if (gm.inbox().toldAt(id, "almighty.request.dropped.idle") == 0) gm.showKept(ann);
            long told = gm.inbox().toldAt(id, "almighty.request.dropped.idle");
            check(told > 0, "told at the join");
            gm.showKept(ann);
            check(gm.inbox().toldAt(id, "almighty.request.dropped.idle") == told, "told once");
        } finally {
            if (ann != null) restore(h, gm, before, ann);
            else restore(h, gm, before);
        }
        h.succeed();
    }

    /**
     * E0.3: a harness that works through requests and never reads events is not reported away: /gm, then
     * requests.take, and no away notice is pending for the player; a message nobody takes still awaits one. GameTest
     * has no bridge, so the test starts each message's away timer itself (no server-wide agents table is swapped:
     * tests run side by side on 26.x).
     */
    @GameTest(template = "floor", batch = "gm_requests_away", timeoutTicks = 100)
    public static void aTakenRequestGetsNoAwayNotice(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer ann = player(h, "e03-ann", UUID.randomUUID());
        ServerPlayer bob = player(h, "e03-bob", UUID.randomUUID());
        long later = System.currentTimeMillis() + 600_000;
        try {
            drain(gm);
            gmCommand(h, ann, "build me a well");
            gm.inbox().awaitPickup("gm", ann.getUUID(), later);
            JsonObject r = call(gm, "requests.take", new JsonObject());
            check(r.get("player").getAsString().equals("e03-ann"), "taken: " + r);
            check(!gm.inbox().awaitsPickup(ann.getUUID()), "taken: no away notice can follow");
            gm.inbox().awaitPickup("gm", bob.getUUID(), later);
            check(gm.inbox().awaitsPickup(bob.getUUID()), "a message nobody took still awaits one");
            gmCommand(h, ann, "with a roof");
            gm.inbox().awaitPickup("gm", ann.getUUID(), later);
            call(gm, "requests.heartbeat", params("{\"lease\":\"%s\"}", r.get("lease").getAsString()));
            check(!gm.inbox().awaitsPickup(ann.getUUID()), "a follow-up delivered by a heartbeat counts as taken");
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", r.get("lease").getAsString()));
            gm.inbox().taken("gm", bob.getUUID());
            drain(gm);
        } finally {
            restore(h, gm, before, ann, bob);
        }
        h.succeed();
    }

    /** X2: a lease acts only for its own player: another player's ticket is 400 wrong_requester, the lease alone is its player. */
    @GameTest(template = "floor", batch = "gm_requests_lease_binds", timeoutTicks = 100)
    public static void aLeaseCannotActForAnotherPlayer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer ann = player(h, "x2-ann", UUID.randomUUID()), bob = player(h, "x2-bob", UUID.randomUUID());
        try {
            drain(gm);
            gmCommand(h, ann, "hi, give me some light");
            gmCommand(h, bob, "my secret word is zebra");
            JsonObject taken = call(gm, "requests.take", new JsonObject());
            check(taken.get("player").getAsString().equals("x2-ann"), "the oldest first: " + taken);
            String lease = taken.get("lease").getAsString();
            JsonObject bobs = call(gm, "requests.take", new JsonObject());
            String bobTicket = bobs.get("ticket").getAsString();
            try {
                gm.dispatch().invoke(GM, "status", params("{\"lease\":\"%s\",\"for\":\"%s\"}", lease, bobTicket));
                throw new GameTestAssertException("a lease acted with another player's ticket");
            } catch (RpcException e) {
                check(e.status() == 400 && e.code().equals("wrong_requester"), "400 wrong_requester: " + e.status() + " " + e.getMessage());
            }
            JsonObject s = call(gm, "status", params("{\"lease\":\"%s\"}", lease));
            check(s.getAsJsonObject("rights").get("for").getAsString().equals("x2-ann"), "the lease alone acts as its player: " + s.get("rights"));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", bobs.get("lease").getAsString()));
        } finally {
            restore(h, gm, before, ann, bob);
        }
        h.succeed();
    }

    /** X1: a restart keeps an open request (its ticket minted again with its age, valid). */
    @GameTest(template = "floor", batch = "gm_requests_restart", timeoutTicks = 100)
    public static void aRestartKeepsAnOpenRequest(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path dir = Files.createTempDirectory("almighty-x1");
        UUID ann = UUID.randomUUID();
        long now = System.currentTimeMillis();
        String ticket = ua.zentix.almighty.policy.Tickets.newId();
        gm.tickets().mint(ticket, ann, "x1-restart", "gm", 0, true);
        Requests one = new Requests(System::currentTimeMillis, dir.resolve("requests.json"));
        one.message(ann, "x1-restart", "gm", new Requests.Message(ticket, "a bridge over the river", now, "gm", null, "minecraft:overworld",
                new int[] {0, 64, 0}), true, false);
        one.take("gm", null, "a", 0, (x, p) -> true);
        one.save(true);
        // The server restarts: new objects over the same files.
        Requests two = new Requests(System::currentTimeMillis, dir.resolve("requests.json"));
        check(two.load(gm.tickets()::restore) == 1, "the open request is back");
        JsonObject r = two.take("gm", null, "b", 0, (x, p) -> true);
        check(r != null && r.getAsJsonArray("messages").get(0).getAsJsonObject().get("text").getAsString().equals("a bridge over the river"),
                "taken again after the restart: " + r);
        String again = r.get("ticket").getAsString();
        check(!again.equals(ticket), "a fresh ticket id (none on disk)");
        var t = gm.tickets().check(again, "gm");
        check(t.player().equals(ann) && t.created() == now, "valid, for the player, with its first time (not extended)");
        h.succeed();
    }
}
