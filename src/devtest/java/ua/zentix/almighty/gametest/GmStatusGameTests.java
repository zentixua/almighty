package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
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
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.work.Job;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * What a player sees of the GM's work for them: the "thinking" line after a message the agent took, the echo before
 * any notice, a progress bar only for the requester while their build runs, one receipt per request only once its
 * jobs are done, and {@code /gm stop} stopping only that player's work (the scope serving them).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmStatusGameTests {
    private GmStatusGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals("gm") && o.get("player").getAsString().equals(Mc.name(p.getGameProfile()))) {
                return o.get("ticket").getAsString();
            }
        }
        throw new GameTestAssertException("no /gm event");
    }

    private static String at(GameTestHelper h, int x, int y, int z) {
        BlockPos p = h.absolutePos(new BlockPos(x, y, z));
        return "[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]";
    }

    private static void loadNow(GameTestHelper h, int x1, int z1, int x2, int z2) {
        BlockPos a = h.absolutePos(new BlockPos(x1, 0, z1)), b = h.absolutePos(new BlockPos(x2, 0, z2));
        for (int cx = (Math.min(a.getX(), b.getX()) >> 4) - 1; cx <= (Math.max(a.getX(), b.getX()) >> 4) + 1; cx++) {
            for (int cz = (Math.min(a.getZ(), b.getZ()) >> 4) - 1; cz <= (Math.max(a.getZ(), b.getZ()) >> 4) + 1; cz++) {
                h.getLevel().getChunk(cx, cz);
            }
        }
    }

    /** A large fill (8192 positions) made for the ticket's player, or unasked with {@code ticket} null. */
    private static void build(GameTestHelper h, GmServer gm, String ticket, int x, int z) throws Exception {
        String forPart = ticket == null ? "" : ",\"for\":\"" + ticket + "\"";
        var f = gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"fill\",\"from\":%s,\"to\":%s,\"block\":\"minecraft:stone\"}],\"wait\":0%s}",
                at(h, x, 2, z), at(h, x + 31, 9, z + 31), forPart));
        if (f.isCompletedExceptionally()) {
            try {
                f.join();
            } catch (java.util.concurrent.CompletionException e) {
                throw new GameTestAssertException("build at " + x + "," + z + ": " + e.getCause());
            }
        }
    }

    private static List<Job> jobsFor(GmServer gm, UUID player) {
        return gm.jobs().active().stream().filter(j -> player.equals(j.requester())).toList();
    }

    private static Policy owners(UUID... ids) {
        StringBuilder s = new StringBuilder("preset = \"private\"\nidentity = \"proxy\"\nowners = [");
        for (int i = 0; i < ids.length; i++) s.append(i > 0 ? ", " : "").append('"').append(ids[i]).append('"');
        try {
            return Policy.parse(s.append("]").toString());
        } catch (Policy.Invalid e) {
            throw new GameTestAssertException("policy: " + e.getMessage());
        }
    }

    /**
     * G85: build, undo it and build again in one request: the receipt's group holds the builds still standing, never
     * the undo call, so [Undo] and /gm undo revert the request (an undo in the group would be refused as not the
     * player's own, or redo the first build).
     */
    /**
     * 06.12 session B3 (tools.json: status tps is measured): status {@code tps} and {@code tps_60s} are the ticks started
     * per second of wall time ({@code Ticks.tps}), never a value derived from mspt.
     */
    @GameTest(template = "floor", batch = "gm_status_tps", timeoutTicks = 200)
    public static void statusTpsIsMeasured(GameTestHelper h) {
        GmServer gm = gm(h);
        h.runAfterDelay(40, () -> {
            JsonObject s = ua.zentix.almighty.world.Observe.status(gm).getAsJsonObject();
            double measured = gm.ticks().tps(ua.zentix.almighty.work.TickRate.SHORT_NANOS);
            check(s.has("tps") && s.has("tps_60s"), "both windows: " + s);
            check(!Double.isNaN(measured) && measured > 0, "ticks counted: " + measured);
            // Read again a moment later: the two readings may differ by the ticks between them, not by a derivation.
            check(Math.abs(s.get("tps").getAsDouble() - measured) <= Math.max(2, measured * 0.2), "status reads the measured rate: " + s + " vs " + measured);
            h.succeed();
        });
    }

    @GameTest(template = "floor", batch = "gm_status_undo_in_request", timeoutTicks = 3000, skyAccess = true)
    public static void aRequestWithAnUndoIsUndoneWhole(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "status-undo", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ticket = ticket(h, gm, alex, "a gold block, no, a diamond one");
        long[] ids = new long[3];
        JsonElement first = gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0,\"for\":\"%s\"}",
                at(h, 4, 2, 4), ticket)).join();
        ids[0] = first.getAsJsonObject().get("change").getAsLong();
        h.startSequence()
                .thenWaitUntil(() -> h.assertBlockPresent(net.minecraft.world.level.block.Blocks.GOLD_BLOCK, new BlockPos(4, 2, 4)))
                .thenExecute(() -> {
                    try {
                        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0,\"for\":\"%s\"}", ids[0], ticket)).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException("undo: " + e);
                    }
                })
                .thenWaitUntil(() -> h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(4, 2, 4)))
                .thenExecute(() -> {
                    try {
                        ids[2] = gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:diamond_block\"}],\"wait\":0,\"for\":\"%s\"}",
                                at(h, 6, 2, 4), ticket)).join().getAsJsonObject().get("change").getAsLong();
                    } catch (Exception e) {
                        throw new GameTestAssertException("second build: " + e);
                    }
                })
                .thenWaitUntil(() -> h.assertBlockPresent(net.minecraft.world.level.block.Blocks.DIAMOND_BLOCK, new BlockPos(6, 2, 4)))
                .thenExecute(() -> {
                    // The agent's reply to the player: the receipt goes once the jobs are done, forming the request's group.
                    try {
                        gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/status-undo\",\"text\":\"done\"}],\"for\":\"%s\"}", ticket)).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException("reply: " + e);
                    }
                })
                .thenWaitUntil(() -> check(!gm.receipts().waiting(ticket), "the receipt is not sent yet"))
                .thenExecute(() -> {
                    check(gm.receiptSender().requestChanges(ids[2]).equals(java.util.List.of(ids[2])), "the group is the standing build alone: " + gm.receiptSender().requestChanges(ids[2]));
                    h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm undo");
                })
                .thenWaitUntil(() -> {
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(6, 2, 4));
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(4, 2, 4));
                })
                .thenExecute(() -> {
                    gm.policies().set(before);
                    h.getLevel().getServer().getPlayerList().remove(alex);
                })
                .thenSucceed();
    }

    /**
     * The receipt of a request of any size can be sent: a thousand calls with long Cyrillic parameters, and one function
     * of thousands of lines, each encode with the game's own packet codec (a string past 65,535 bytes disconnects the
     * player the receipt is for).
     */
    @GameTest(template = "floor", batch = "gm_status_long_receipt", timeoutTicks = 400)
    public static void aLongRequestsReceiptCanBeSent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID id = UUID.randomUUID();
        List<net.minecraft.network.chat.Component> heard = new java.util.ArrayList<>();
        ServerPlayer alex = player(h, "status-long", id, heard::add);
        heard.clear();
        int sent = gm.receiptSender().receiptsSent();
        for (int i = 0; i < 1000; i++) {
            gm.receipts().call("long-calls", id, "bot.act", params("{\"name\":\"b%d\",\"note\":\"%s\"}", i, "я".repeat(900)), null, 0);
        }
        JsonObject lines = new JsonObject();
        com.google.gson.JsonArray all = new com.google.gson.JsonArray();
        for (int i = 0; i < 9000; i++) all.add("say строка " + i);
        lines.add("lines", all);
        gm.receipts().call("long-function", id, "function", lines, null, 0);
        gm.receipts().replied("long-calls");
        gm.receipts().replied("long-function");
        h.startSequence()
                .thenWaitUntil(() -> check(gm.receiptSender().receiptsSent() >= sent + 2, "no receipts yet"))
                .thenExecute(() -> {
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    check(heard.size() >= 2, "both receipts reached the player: " + heard.size());
                    for (var line : heard) GmGameTests.encode(h, line);
                })
                .thenSucceed();
    }

    /**
     * A build made for Alex shows a progress bar to Alex alone; two builds and a reply for one request give one
     * receipt, and only after the jobs have finished; the bar goes when the work ends.
     */
    @GameTest(template = "floor", batch = "gm_status_bar", timeoutTicks = 3000, skyAccess = true)
    public static void barForTheRequesterAndOneReceiptAfterTheJob(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        // 1 ms per job clock reading for at most this test's time: a failure cannot leave it on for later tests.
        Object clock = Ticks.testClock(3000);
        ServerPlayer alex = player(h, "status-alex", UUID.randomUUID()), bob = player(h, "status-bob", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ticket = ticket(h, gm, alex, "build me a floor");
        check(gm.status().thinking(alex.getUUID()), "a message the agent took shows the thinking line");
        loadNow(h, 0, 0, 31, 31);
        int sent = gm.receiptSender().receiptsSent();
        build(h, gm, ticket, 0, 0);
        List<Job> mine = jobsFor(gm, alex.getUUID());
        check(mine.size() == 1, "one job for Alex: " + mine.size());
        Job job = mine.getFirst();
        var second = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<JsonElement>>();
        var reply = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<JsonElement>>();
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(!job.state().finished(), "the build is still running (sliced): " + job.describe());
                    check(!gm.status().thinking(alex.getUUID()), "work started: the thinking line stops");
                    var bar = gm.status().bar(alex.getUUID());
                    check(bar != null && bar.getPlayers().size() == 1 && bar.getPlayers().contains(alex), "Alex alone sees a bar");
                    check(gm.status().bar(bob.getUUID()) == null, "Bob has no bar");
                    check(bar.getName().getString().startsWith("Building"), "bar label: " + bar.getName().getString());
                    try {
                        // A second call and a reply for the same request: still no receipt while the build runs.
                        second.set(gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0,\"for\":\"%s\"}",
                                at(h, 20, 10, 20), ticket)));
                        reply.set(gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/status-alex\",\"text\":\"on it\"}],\"for\":\"%s\"}", ticket)));
                    } catch (Exception e) {
                        throw new GameTestAssertException("calls: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    check(reply.get().isDone() && !reply.get().isCompletedExceptionally(), "reply: " + reply.get());
                    check(second.get().isDone() && !second.get().isCompletedExceptionally(), "second build: " + second.get());
                    check(gm.receiptSender().receiptsSent() == sent, "no receipt while a job of the request runs");
                    check(gm.receipts().waiting(ticket), "the request waits for its receipt");
                })
                .thenWaitUntil(() -> check(job.state().finished(), "build still running"))
                .thenWaitUntil(() -> check(gm.receiptSender().receiptsSent() > sent, "no receipt yet; waiting " + gm.receipts().waiting(ticket)
                        + ", second " + second.get().join() + ", jobs " + gm.jobs().describe()))
                .thenExecuteAfter(11, () -> {
                    check(job.state() == Job.State.DONE, "build: " + job.describe());
                    check(gm.receiptSender().receiptsSent() == sent + 1, "one receipt per request: " + (gm.receiptSender().receiptsSent() - sent));
                    check(gm.status().bar(alex.getUUID()) == null, "the bar went with the job");
                    // The request's [Undo] covers both builds: /gm undo finds Alex's latest change, its request has two.
                    long newest = second.get().join().getAsJsonObject().get("change").getAsLong();
                    check(gm.receiptSender().requestChanges(newest).size() == 2, "the receipt's undo covers the request: " + gm.receiptSender().requestChanges(newest));
                    // E3.11: after a restart the group comes from the journal's index (a journal reopened on its folder
                    // reads it), so [Undo] and /gm undo still revert the whole request.
                    gm.journal().saveIndex();
                    java.util.List<Long> reopened = new ua.zentix.almighty.audit.Journal(h.getLevel().getServer()
                            .getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("almighty").resolve("changes")).groupOf(newest);
                    check(reopened != null && reopened.size() == 2, "the group in the reopened journal: " + reopened);
                    gm.receiptSender().forgetRequestGroups();
                    check(gm.receiptSender().requestChanges(newest).size() == 2, "the group after a restart: " + gm.receiptSender().requestChanges(newest));
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.STONE, new BlockPos(0, 2, 0));
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.GOLD_BLOCK, new BlockPos(20, 10, 20));
                    h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm undo");
                })
                .thenWaitUntil(() -> {
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(20, 10, 20));
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(0, 2, 0));
                    h.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, new BlockPos(31, 9, 31));
                })
                .thenExecute(() -> {
                    Ticks.releaseTestClock(clock);
                    gm.policies().set(before);
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    h.getLevel().getServer().getPlayerList().remove(bob);
                })
                .thenSucceed();
    }

    /**
     * {@code /gm stop} cancels Alex's build only: Bob's and the agent's own go on. The agent opened no scope: a call for
     * a player acts in the scope serving them ({@code agent:<gm>/for-<name>}), which their stop takes.
     */
    @GameTest(template = "floor", batch = "gm_status_stop", timeoutTicks = 400, skyAccess = true)
    public static void stopTouchesOnlyThatPlayersWork(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        // 1 ms per job clock reading for at most this test's time: a failure cannot leave it on for later tests.
        Object clock = Ticks.testClock(400);
        ServerPlayer alex = player(h, "stop-alex", UUID.randomUUID()), bob = player(h, "stop-bob", UUID.randomUUID());
        try {
            gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            String ta = ticket(h, gm, alex, "build a"), tb = ticket(h, gm, bob, "build b");
            // Apart: another owner's running build holds its box (GmConsistencyGameTests), and this test is about stop.
            loadNow(h, 0, 0, 71, 71);
            build(h, gm, ta, 0, 0);
            build(h, gm, tb, 40, 0);
            build(h, gm, null, 0, 40);
            Job a = jobsFor(gm, alex.getUUID()).getFirst(), b = jobsFor(gm, bob.getUUID()).getFirst();
            Job own = gm.jobs().active().stream().filter(j -> j.requester() == null && j.kind().equals("build")).reduce((x, y) -> y).orElseThrow();
            long after = gm.streams().last();
            h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm stop");
            check(a.state() == Job.State.CANCELLED, "Alex's build stopped: " + a.describe());
            check(!b.state().finished() && !own.state().finished(), "Bob's and the agent's builds go on");
            AtomicBoolean told = new AtomicBoolean();
            for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("type").getAsString().equals("gm_stop")) {
                    JsonObject removed = o.getAsJsonObject("removed");
                    told.set(removed.has("job") && removed.getAsJsonArray("job").size() == 1
                            && removed.getAsJsonArray("job").get(0).getAsString().equals(String.valueOf(a.id())));
                }
            }
            check(told.get(), "the agent reads what the player stopped");
            gm.jobs().cancel(b.id());
            gm.jobs().cancel(own.id());
        } finally {
            Ticks.releaseTestClock(clock);
            gm.scopes().heard(alex.getUUID());
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        // The cancelled builds' leases go at a later tick end: a test that counts GM tickets may run next.
        h.startSequence().thenWaitUntil(() -> check(GmTickets.count(h.getLevel()) == 0, "leases of the stopped builds released")).thenSucceed();
    }

    /** P3: the echo of a /gm line reaches the player before the "paused" notice; a paused agent shows no thinking line. */
    @GameTest(template = "floor", batch = "gm_status_echo")
    public static void echoComesBeforeTheNotice(GameTestHelper h) {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "echo-alex", UUID.randomUUID());
        String agent = ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get();
        try {
            gm.policies().set(owners(alex.getUUID()));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.pause().pause(agent);
            AtomicInteger echoed = new AtomicInteger();
            AtomicLong toldAtEcho = new AtomicLong(-1);
            boolean taken = gm.inbox().gm(alex, "hi", "gm", () -> {
                echoed.incrementAndGet();
                toldAtEcho.set(gm.inbox().toldAt(alex.getUUID(), "almighty.gm.paused"));
            });
            check(taken && echoed.get() == 1, "the message was accepted and echoed once");
            check(toldAtEcho.get() == 0, "no notice before the echo");
            check(gm.inbox().toldAt(alex.getUUID(), "almighty.gm.paused") > 0, "the paused notice came after it");
            check(!gm.status().thinking(alex.getUUID()), "a paused agent did not take it: no thinking line");
            check(ua.zentix.almighty.feed.GmCommand.submit(alex, "again", "voice"), "the voice entry takes it too");
        } finally {
            gm.pause().resume(agent);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    private static JsonObject call(GmServer gm, String method, JsonObject params) throws ua.zentix.almighty.bridge.RpcException {
        return gm.dispatch().invoke(GM, method, params).join().getAsJsonObject();
    }

    private static void removeAll(GameTestHelper h, GmServer gm, Policy before, ServerPlayer... players) {
        for (ServerPlayer p : players) {
            // Each player's companion mind closes with its tree, as mind close does.
            String mind = ua.zentix.almighty.mind.Minds.companionName(Mc.name(p.getGameProfile()));
            if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) {
                try {
                    gm.scopes().stop("mind:" + mind, null, "test", false);
                } catch (ua.zentix.almighty.bridge.RpcException e) {
                    throw new GameTestAssertException("stop: " + e);
                }
            }
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        gm.policies().set(before);
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
    }

    /** The host's poll now: the line items handed for {@code mind}, by delivery id. */
    private static List<String> handed(GmServer gm, String mind) {
        try {
            List<String> out = new java.util.ArrayList<>();
            gm.minds().quiet(() -> 0);   // the quiet window would hold a line just sent
            for (JsonElement e : gm.minds().host().poll(null, 0).getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals(mind)) out.add(o.get("delivery").getAsString());
            }
            return out;
        } catch (InterruptedException e) {
            throw new GameTestAssertException("poll: " + e);
        }
    }

    /**
     * gm-sessions WP3 (V2, V4): a person's line goes to their companion mind; "thinking" holds while the host has it, far
     * past the hold, and ends at the first say to them. A line no host takes ends with plain words, never silence.
     */
    @GameTest(template = "floor", batch = "gm_status_until_reply", timeoutTicks = 200)
    public static void thinkingLastsUntilReply(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "until-alex", UUID.randomUUID()), bob = player(h, "until-bob", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String mind = ua.zentix.almighty.mind.Minds.companionName("until-alex");
        ticket(h, gm, alex, "what is the best way to the nether fortress?");
        check(gm.minds().isLive(mind), "the default route opened Alex's companion");
        check(handed(gm, mind).size() == 1, "the host is handed Alex's line");
        check(gm.status().thinking(alex.getUUID()), "heard: thinking");
        // A minute and a half pass for Alex's line: the host still has it.
        gm.status().age(alex.getUUID(), 90_000);
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(alex.getUUID()), "a taken line keeps the status past the hold");
                    try {
                        gm.dispatch().invoke(GM.withMind(mind), "say", params("{\"deliveries\":[{\"to\":\"to/until-alex\",\"text\":\"Follow the bridges\"}],\"for\":\"until-alex\"}")).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException("say: " + e);
                    }
                    check(gm.status().line(alex.getUUID()) == null, "the first say to Alex ends the line");
                    // Bob speaks and no host takes his line: past the hold he is told plainly.
                    try {
                        ticket(h, gm, bob, "and a second thing");
                    } catch (InterruptedException e) {
                        throw new GameTestAssertException("bob: " + e);
                    }
                    gm.status().age(bob.getUUID(), 120_000);
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().line(bob.getUUID()) == null, "a line nobody took ended Bob's status: " + gm.status().line(bob.getUUID()));
                    check(gm.status().toldAt(bob.getUUID()) > 0, "and Bob was told plainly");
                    removeAll(h, gm, before, alex, bob);
                })
                .thenSucceed();
    }

    /** gm-sessions WP3: "busy · #N" only while a hold keeps lines back (the host's limit, a spent budget), by its reason. */
    @GameTest(template = "floor", batch = "gm_status_queued", timeoutTicks = 200)
    public static void queuedOnlyAtLimit(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer ann = player(h, "queue-ann", UUID.randomUUID()), bob = player(h, "queue-bob", UUID.randomUUID());
        gm.policies().set(owners(ann.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String annMind = ua.zentix.almighty.mind.Minds.companionName("queue-ann"), bobMind = ua.zentix.almighty.mind.Minds.companionName("queue-bob");
        ticket(h, gm, ann, "a tower please");
        ticket(h, gm, bob, "a bridge please");
        List<String> annLines = handed(gm, annMind);
        check(annLines.size() == 1, "Ann's line handed: " + annLines);
        var host = gm.minds().host();
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(ann.getUUID()) && gm.status().position(ann.getUUID()) == 0,
                            "taken with no hold: thinking, no place in line");
                    try {
                        // Each mind's own limit (a global one would hold the status lines of tests beside this one).
                        host.limit("limit", annMind, "max_live");
                        host.limit("limit", bobMind, "max_live");
                    } catch (Exception e) {
                        throw new GameTestAssertException("limit: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    int a = gm.status().position(ann.getUUID()), b = gm.status().position(bob.getUUID());
                    var capacity = ua.zentix.almighty.feed.Status.Line.QUEUED_CAPACITY;
                    check(gm.status().line(ann.getUUID()) == capacity && a >= 1, "Ann sees her place: " + a);
                    check(gm.status().line(bob.getUUID()) == capacity && b == a + 1, "Bob is next after her: " + b);
                    try {
                        gm.minds().set(bobMind, new ua.zentix.almighty.mind.Minds.Change(null, null, null, null, 0.01, null, null, null));
                        host.report(bobMind, new com.google.gson.JsonArray(), 0.02, false);
                    } catch (Exception e) {
                        throw new GameTestAssertException("budget: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().line(bob.getUUID()) == ua.zentix.almighty.feed.Status.Line.QUEUED_BUDGET, "budget: " + gm.status().line(bob.getUUID()));
                    try {
                        // The host works again: an ack or a busy report ends a mind's limit (an idle one lifts
                        // nothing: it follows a refused turn too, game 08.12); Bob's budget is raised.
                        host.ack(annMind, List.of(annLines.getFirst()));
                        gm.minds().set(bobMind, new ua.zentix.almighty.mind.Minds.Change(null, null, null, null, 0.0, null, null, null));
                        host.report(bobMind, new com.google.gson.JsonArray(), 0, true);
                    } catch (Exception e) {
                        throw new GameTestAssertException("lift: " + e);
                    }
                    check(handed(gm, bobMind).size() == 1, "the budget raised: Bob's line goes");
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(bob.getUUID()) && gm.status().position(bob.getUUID()) == 0, "the holds lifted: no place in line");
                    removeAll(h, gm, before, ann, bob);
                })
                .thenSucceed();
    }

    /**
     * 06.12 P4, the CI check on result sizes (ResultBudget, the status and job tool descriptions): on a running server,
     * each typical read fits its tool's budget whole (no cut), and status is concise by default: under 2,000
     * characters and a fraction of its detail. Not here: {@code minds} and {@code scopes}, which on a GameTest server
     * hold every earlier test's minds and scopes (their size measures the run, not a server); a list past its budget
     * is cut in shape ({@code ResultBudgetTest}).
     */
    @GameTest(template = "floor", batch = "gm_result_sizes")
    public static void typicalResultsFitTheirBudgets(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(0, 1, 0)), b = h.absolutePos(new BlockPos(4, 3, 4));
        String[][] calls = {
                {"status", "{}"}, {"jobs", "{}"}, {"events", "{\"after\":" + Math.max(0, gm.streams().last() - 50) + "}"},
                {"file", "{\"action\":\"list\",\"path\":\"notes/almighty/\"}"}, {"rules", "{}"},
                {"blocks", String.format(java.util.Locale.ROOT, "{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d]}", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ())}};
        for (String[] c : calls) {
            int size = ua.zentix.almighty.mcp.ResultBudget.GSON.toJson(gm.dispatch().invoke(GM, c[0], params(c[1])).join()).length();
            check(size <= ua.zentix.almighty.mcp.ResultBudget.budget(c[0]), c[0] + ": " + size + " characters over its budget");
        }
        int concise = ua.zentix.almighty.mcp.ResultBudget.GSON.toJson(gm.dispatch().invoke(GM, "status", params("{}")).join()).length();
        int detail = ua.zentix.almighty.mcp.ResultBudget.GSON.toJson(gm.dispatch().invoke(GM, "status", params("{\"detail\":true}")).join()).length();
        check(concise < 2_000 && concise * 2 < detail, "status concise " + concise + " characters, detail " + detail);
        h.succeed();
    }

    /**
     * #774: a request that only looked gives no receipt, whatever looked: a command that reads, a script that reads through
     * its tools or in {@code gm.sync}. One that changed what
     * the journal does not record does: a script of which another command failed, a boss bar.
     */
    @GameTest(template = "floor", batch = "gm_status_look", timeoutTicks = 1200)
    public static void aRequestThatOnlyLookedGivesNoReceipt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        UUID id = UUID.randomUUID();
        List<String> heard = new java.util.ArrayList<>();
        ServerPlayer alex = player(h, "status-look", id, c -> heard.add(GmConfirmGameTests.fallbacks(c)));
        Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            gm.policies().set(before);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "scoreboard objectives remove gm_look");
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "bossbar remove almighty:gm_look");
            server.getPlayerList().remove(alex);
        };
        List<java.util.concurrent.CompletableFuture<JsonElement>> calls = new java.util.ArrayList<>();
        List<String> tickets = new java.util.ArrayList<>();
        String[][] all = {
                {"command", "{\"commands\": [\"data get entity @s Pos\"]}"},
                {"script", "{\"code\": \"gm.command('data get entity @s Pos')\"}"},
                {"script", "{\"code\": \"gm.sync { it.overworld().players().size() }\"}"},
                {"script", "{\"code\": \"gm.command('scoreboard objectives add gm_look dummy', 'kill @e[type=minecraft:wither,distance=..1]')\", \"summary\": \"start the score\"}"},
                {"command", "{\"commands\": [\"bossbar set almighty:gm_look value 3\"], \"summary\": \"move the bar\"}"}};
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + id + "\"]\n[agents.gm]\nceiling = \"owner\"\n"));
            ua.zentix.almighty.policy.Nodes.refresh(server);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "bossbar add almighty:gm_look \"Look\"");
            for (String[] one : all) {
                String t = gm.tickets().mint(ua.zentix.almighty.policy.Tickets.newId(), id, "status-look", "gm", 0, true).id();
                JsonObject p = com.google.gson.JsonParser.parseString(one[1]).getAsJsonObject();
                p.addProperty("for", t);
                tickets.add(t);
                calls.add(gm.dispatch().invoke(GM, one[0], p));
            }
            heard.clear();
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(calls.stream().allMatch(java.util.concurrent.CompletableFuture::isDone), "the calls end"))
                .thenExecuteAfter(2, () -> {
                    try {
                        for (var c : calls) {
                            JsonElement r = c.join();
                            check(!ua.zentix.almighty.policy.Decisions.failed(r), "each ran: " + r);
                        }
                        check(tickets.stream().allMatch(gm.receipts()::waiting), "each waits to be told or dropped");
                        tickets.forEach(gm.receipts()::replied);
                    } catch (RuntimeException | AssertionError e) {
                        cleanup.run();
                        throw e;
                    }
                })
                .thenExecuteAfter(40, () -> {
                    try {
                        check(tickets.stream().noneMatch(gm.receipts()::waiting), "all are settled");
                        List<String> done = heard.stream().filter(l -> l.contains("Done for you")).toList();
                        check(done.size() == 2 && done.stream().anyMatch(l -> l.contains("start the score")) && done.stream().anyMatch(l -> l.contains("move the bar")), "only what did something is told: " + done);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }
}
