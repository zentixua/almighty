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
import ua.zentix.almighty.memory.Memory;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Scaling X1 and X2 on a live server: a worker killed mid-request loses nothing (another takes the request, the
 * player gets one reply, the dead worker's late reply is refused); a restart keeps an open request (its ticket valid
 * again, not extended) and the memory; a lease acts only for its own player; a secret request's act is the requester's
 * alone in every other player's context.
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

    private static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) n++;
        return n;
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
            check(a.get("context").getAsString().contains("build me a lighthouse"), "its context carries the message: " + a);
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
            String ctx = gm.memory().context(ann.getUUID(), "x1-ann", "lighthouse", null, null);
            check(count(ctx, "you: On it!") == 1, "the player got one reply:\n" + ctx);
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
     * context ("you: Building the lighthouse now") and that A already acted ({@code acted: true}), so B checks the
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
            check(b.get("context").getAsString().contains("you: Building the lighthouse now"), "what a said is in the context: " + b.get("context"));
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
            JsonObject found = call(gm, "memory.search", params("{\"query\":\"secret word zebra\",\"lease\":\"%s\"}", lease));
            check(!found.toString().contains("zebra"), "a lease searches only its player's memory: " + found);
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", bobs.get("lease").getAsString()));
        } finally {
            restore(h, gm, before, ann, bob);
        }
        h.succeed();
    }

    /** X1: a restart keeps an open request (its ticket minted again with its age, valid) and the memory. */
    @GameTest(template = "floor", batch = "gm_requests_restart", timeoutTicks = 100)
    public static void aRestartKeepsAnOpenRequestAndTheMemory(GameTestHelper h) throws Exception {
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
        Memory before = new Memory(dir.resolve("memory"), java.time.ZoneId::systemDefault);
        before.heard(ann, "x1-restart", "a bridge over the river", now);
        before.consolidate(ann, "x1-restart", List.of("builds near the river"), List.of(new Memory.AgreementIn(
                "the river bridge is x1-restart's", Memory.Scope.SERVER, List.of(), false)), List.of(), now);
        before.close();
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
        Memory after = new Memory(dir.resolve("memory"), java.time.ZoneId::systemDefault);
        String ctx = after.context(ann, "x1-restart", "bridge", null, null);
        check(ctx.contains("the river bridge is x1-restart's") && ctx.contains("builds near the river") && ctx.contains("a bridge over the river"),
                "the memory is back:\n" + ctx);
        after.close();
        h.succeed();
    }

    /**
     * V23: a secret request's act (marked by the agent through the contract, ADR-11: the server reads no words for it)
     * is the requester's alone: another player's context shows only that something private happened, never what or
     * where.
     */
    @GameTest(template = "floor", batch = "gm_requests_secret", timeoutTicks = 200)
    public static void aSecretRequestsActIsTheRequestersAlone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer cid = player(h, "x1-cid", UUID.randomUUID()), zed = player(h, "x1-zed", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        String dim = Mc.id(h.getLevel().dimension()).toString();
        int[] where = {at.getX(), at.getY(), at.getZ()};
        try {
            drain(gm);
            gmCommand(h, cid, "по секрету: сделай мне тайник под домом");
            JsonObject taken = call(gm, "requests.take", new JsonObject());
            check(!taken.has("private"), "the server reads no words for secrecy (E7.7): " + taken);
            String lease = taken.get("lease").getAsString();
            call(gm, "memory.keep_private", params("{\"kind\":\"secret\",\"lease\":\"%s\"}", lease));
            h.getLevel().getChunk(at);
            // Not joined: a build's answer may wait for a tick, and this is the server thread (Pitfalls).
            gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:chest\"}],\"wait\":0,"
                    + "\"summary\":\"a hidden stash\",\"lease\":\"%s\"}", at.getX(), at.getY(), at.getZ(), lease));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
        } finally {
            restore(h, gm, before, cid, zed);
        }
        UUID cidId = cid.getUUID(), zedId = zed.getUUID();
        h.succeedWhen(() -> {
            String theirs = gm.memory().context(cidId, "x1-cid", "stash", dim, where);
            check(theirs.contains("a hidden stash"), "the requester sees it:\n" + theirs);
            String others = gm.memory().context(zedId, "x1-zed", "stash тайник chest", dim, where);
            // Only x1-cid's own lines count: tests share the memory store and run side by side on 26.x, so another
            // test's chest may well turn up in the search.
            String place = String.format(Locale.ROOT, "%d %d %d", at.getX(), at.getY(), at.getZ());
            check(!others.contains("stash") && !others.contains(place)
                    && others.lines().filter(l -> l.contains("x1-cid")).allMatch(l -> l.contains("something private")),
                    "another player sees neither what nor where:\n" + others);
            check(others.contains("for x1-cid: something private"), "only that something private happened:\n" + others);
        });
    }

    /**
     * ADR-11 (E7.6): any harness marks its request private with keep_private on say and requests.done: the flag
     * rises (none never lowers it), rule 0 holds (a secret request's agreement for others is kept as the player's own).
     */
    @GameTest(template = "floor", batch = "gm_requests_keep_private", timeoutTicks = 100)
    public static void keepPrivateOnSayAndDoneOnlyRaises(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer dan = player(h, "e76-dan", UUID.randomUUID());
        try {
            drain(gm);
            gmCommand(h, dan, "build me a little shed by the lake");
            JsonObject taken = call(gm, "requests.take", new JsonObject());
            check(!taken.has("private"), "plain words: not flagged by the server: " + taken);
            String lease = taken.get("lease").getAsString(), request = taken.get("request").getAsString();
            call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"On it\"}],\"keep_private\":\"secret\",\"lease\":\"%s\"}", lease));
            check(gm.requests().flags(request).secret(), "say's keep_private raised it to secret");
            call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"Still on it\"}],\"keep_private\":\"none\",\"lease\":\"%s\"}", lease));
            check(gm.requests().flags(request).secret(), "none never lowers it");
            JsonObject shared = call(gm, "memory.share", params("{\"text\":\"e76_eve may use the shed\",\"players\":[\"e76_eve\"],"
                    + "\"lease\":\"%s\"}", lease));
            check(shared.has("result") && shared.get("result").getAsString().contains("not shared"), "rule 0: a secret request shares nothing: " + shared);
            try {
                gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"x\"}],\"keep_private\":\"maybe\",\"lease\":\"%s\"}", lease));
                throw new GameTestAssertException("an unknown keep_private ran");
            } catch (RpcException e) {
                check(e.status() == 400, "unknown value refused: " + e.getMessage());
            }
            call(gm, "requests.done", params("{\"lease\":\"%s\",\"keep_private\":\"prank\"}", lease));
            check(gm.requests().flags(request).prank() && gm.requests().flags(request).secret(), "done's keep_private raised prank too, secret kept");
        } finally {
            restore(h, gm, before, dan);
        }
        h.succeed();
    }

    /**
     * Scaling X6: what the GM records during a turn ({@code memory.share} with the request's lease) reaches the named
     * player's next request at once, nobody else's; the consolidator reads the backlog unasked, and a call answering a
     * player cannot; the reply language comes beside the request.
     */
    @GameTest(template = "floor", batch = "gm_requests_share", timeoutTicks = 100)
    public static void aSharedAgreementReachesTheNamedPlayerAtOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer kostya = player(h, "x6_kostya", UUID.randomUUID()), lena = player(h, "x6_lena", UUID.randomUUID()),
                zed = player(h, "x6_zed", UUID.randomUUID());
        try {
            drain(gm);
            gmCommand(h, kostya, "Lena can use my furnace any time");
            JsonObject taken = call(gm, "requests.take", new JsonObject());
            check("English".equals(taken.has("language") ? taken.get("language").getAsString() : null), "the reply language: " + taken);
            String lease = taken.get("lease").getAsString();
            JsonObject made = call(gm, "memory.share", params("{\"text\":\"x6_lena may use x6_kostya's furnace\",\"players\":[\"x6_lena\"],"
                    + "\"lease\":\"%s\"}", lease));
            check("players".equals(made.get("scope").getAsString()), "scoped to the named: " + made);
            boolean refused = false;
            try {
                call(gm, "memory.backlog", params("{\"lease\":\"%s\"}", lease));
            } catch (java.util.concurrent.CompletionException | RpcException e) {
                refused = true;
            }
            check(refused, "the consolidator's read is never a call answering a player");
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
            JsonObject backlog = call(gm, "memory.backlog", params("{\"player\":\"x6_kostya\"}"));
            check(backlog.getAsJsonArray("lines").toString().contains("furnace"), "the backlog holds his words: " + backlog);
            gmCommand(h, lena, "привет, можно мне печку?");
            gmCommand(h, zed, "hi, can I use a furnace?");
            for (int i = 0; i < 2; i++) {
                JsonObject t = call(gm, "requests.take", new JsonObject());
                String ctx = t.get("context").getAsString();
                if (t.get("player").getAsString().equals("x6_lena")) check(ctx.contains("may use x6_kostya's furnace"), "Lena's request carries it:\n" + ctx);
                else check(!ctx.contains("x6_kostya's furnace"), "nobody else's:\n" + ctx);
                call(gm, "requests.done", params("{\"lease\":\"%s\"}", t.get("lease").getAsString()));
            }
        } finally {
            drain(gm);
            restore(h, gm, before, kostya, lena, zed);
        }
        h.succeed();
    }

    /**
     * G7 (principle 6): an agreement the GM shared in a turn is undone with the change that wrote it, so the named
     * player's next request no longer carries it; the player's own {@code /gm undo} never picks such a change (it is
     * bookkeeping, not what the GM did for them).
     */
    @GameTest(template = "floor", batch = "gm_requests_share_undo", timeoutTicks = 100)
    public static void aSharedAgreementIsUndoneWithItsChange(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = friends(h, gm);
        ServerPlayer kostya = player(h, "g7_kostya", UUID.randomUUID()), lena = player(h, "g7_lena", UUID.randomUUID());
        try {
            drain(gm);
            gmCommand(h, kostya, "Lena can use my anvil any time");
            String lease = call(gm, "requests.take", new JsonObject()).get("lease").getAsString();
            call(gm, "memory.share", params("{\"text\":\"g7_lena may use g7_kostya's anvil\",\"players\":[\"g7_lena\"],"
                    + "\"lease\":\"%s\"}", lease));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
            var shares = gm.journal().list(5, e -> e.get("method").getAsString().equals("memory.share") && e.has("requester")
                    && e.get("requester").getAsString().equals(kostya.getUUID().toString()));
            check(shares.size() == 1, "the share is a change of its own: " + shares);
            long change = shares.get(0).getAsJsonObject().get("id").getAsLong();
            JsonObject latest = gm.journal().latestFor(kostya.getUUID());
            check(latest == null || latest.get("id").getAsLong() != change, "/gm undo never picks a memory change: " + latest);
            JsonObject undone = gm.dispatch().invoke(Caller.INTERNAL, "undo", params("{\"change\":%d,\"wait\":0}", change)).join().getAsJsonObject();
            check(undone.toString().contains("\"memory\"") && undone.toString().contains("\"removed\":[\"agreement"), "the undo says what went: " + undone);
            gmCommand(h, lena, "can I use the anvil?");
            JsonObject t = call(gm, "requests.take", new JsonObject());
            check(!t.get("context").getAsString().contains("g7_kostya's anvil"), "undone, Lena's request no longer carries it:\n" + t.get("context"));
            call(gm, "requests.done", params("{\"lease\":\"%s\"}", t.get("lease").getAsString()));
        } finally {
            drain(gm);
            restore(h, gm, before, kostya, lena);
        }
        h.succeed();
    }
}
