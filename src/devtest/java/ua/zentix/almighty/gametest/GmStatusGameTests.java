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
                    // The agent's closing reply is the receipt (design 4.3): the request's group is formed now.
                    try {
                        gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/status-undo\",\"text\":\"done\"}],\"for\":\"%s\",\"done\":true}", ticket)).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException("reply: " + e);
                    }
                })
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
     * Design 4.3: the agent's closing line ({@code say {done}}) is the request's receipt once its work is done: it
     * names the change its [Undo] reverts, and the server sends no "Done for you" of its own. A reply marked
     * {@code ask} counts as a question back in the player's friction.
     */
    @GameTest(template = "floor", batch = "gm_status_done", timeoutTicks = 400)
    public static void sayDoneIsTheReceipt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "done-alex", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ticket = ticket(h, gm, alex, "a gold block here please");
        int sent = gm.receiptSender().receiptsSent();
        JsonElement set = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"],\"for\":\"%s\"}",
                h.absolutePos(new BlockPos(1, 2, 1)).getX(), h.absolutePos(new BlockPos(1, 2, 1)).getY(), h.absolutePos(new BlockPos(1, 2, 1)).getZ(), ticket))
                .join();
        JsonObject said = gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/done-alex\",\"text\":\"Here is your gold block\"}],\"for\":\"%s\",\"done\":true}", ticket))
                .join().getAsJsonObject();
        check(said.get("request").getAsString().equals("closed"), "the work is done: this line is the receipt: " + said);
        check(said.has("undo_change"), "its [Undo] reverts the request's change: " + said + " after " + set);
        // An actionbar line cannot carry the [Undo]: that request keeps the server's own receipt.
        String ticket3 = ticket(h, gm, alex, "another gold block");
        BlockPos other = h.absolutePos(new BlockPos(2, 2, 1));
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"],\"for\":\"%s\"}",
                other.getX(), other.getY(), other.getZ(), ticket3)).join();
        JsonObject kept = gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/done-alex\",\"text\":\"done\",\"style\":\"actionbar\"}],\"for\":\"%s\",\"done\":true}", ticket3))
                .join().getAsJsonObject();
        check(kept.get("request").getAsString().equals("kept"), "an actionbar line is not the receipt: " + kept);
        String ticket2 = ticket(h, gm, alex, "build something");
        gm.dispatch().invoke(GM, "say", params("{\"deliveries\":[{\"to\":\"to/done-alex\",\"text\":\"Where: here or at spawn?\"}],\"for\":\"%s\",\"ask\":true}", ticket2)).join();
        h.runAfterDelay(30, () -> {
            check(gm.receiptSender().receiptsSent() == sent + 1, "one server receipt, for the kept request only: " + (gm.receiptSender().receiptsSent() - sent));
            JsonObject mine = null;
            for (var e : gm.inbox().friction().snapshot(3_600_000L).getAsJsonArray("players")) {
                if (e.getAsJsonObject().get("uuid").getAsString().equals(alex.getUUID().toString())) mine = e.getAsJsonObject();
            }
            check(mine != null && mine.get("ask_backs").getAsInt() == 1 && mine.has("done_ms"), "friction: " + mine);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.succeed();
        });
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

    /** Take and close every request queued now (requests are server-wide: a test starts from an empty queue). */
    private static void drain(GmServer gm) throws ua.zentix.almighty.bridge.RpcException {
        for (int i = 0; i < 100; i++) {
            JsonObject r = call(gm, "requests.take", new JsonObject());
            if (r.get("request").isJsonNull()) return;
            if (!r.has("follow_up")) call(gm, "requests.done", params("{\"lease\":\"%s\"}", r.get("lease").getAsString()));
        }
    }

    private static void removeAll(GameTestHelper h, GmServer gm, Policy before, ServerPlayer... players) {
        try {
            gm.requests().limit("gm", null, null, null, false);
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new GameTestAssertException("limit: " + e);
        }
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
        gm.policies().set(before);
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
    }

    /**
     * Brief X5 (V2, V4): "thinking" holds while a worker holds the request, far past the old 10 s, and ends at the
     * request's first say to that player; a public line for another request does not end it. A lease lost with no
     * new holder ends the line with plain words, never silence.
     */
    @GameTest(template = "floor", batch = "gm_status_until_reply", timeoutTicks = 200)
    public static void thinkingLastsUntilReply(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "until-alex", UUID.randomUUID()), bob = player(h, "until-bob", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        drain(gm);
        String ticket = ticket(h, gm, alex, "what is the best way to the nether fortress?");
        JsonObject taken = call(gm, "requests.take", new JsonObject());
        check(taken.get("player").getAsString().equals("until-alex"), "the worker takes Alex's request: " + taken);
        String lease = taken.get("lease").getAsString();
        check(gm.status().thinking(alex.getUUID()), "heard: thinking");
        // A minute and a half pass for Alex's line: the worker still holds the request.
        gm.status().age(alex.getUUID(), 90_000);
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(alex.getUUID()), "a held request keeps the line past the hold");
                    try {
                        // A public line answering no request of Alex's (another request's, with for) is not Alex's reply.
                        String other = ticket(h, gm, bob, "hello there");
                        call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi Bob\"}],\"for\":\"%s\"}", other));
                        check(gm.status().thinking(alex.getUUID()), "Bob's reply leaves Alex's line");
                        check(gm.status().line(bob.getUUID()) == null, "Bob's own line ended with his reply");
                        call(gm, "say", params("{\"deliveries\":[{\"to\":\"to/until-alex\",\"text\":\"Follow the bridges\"}],\"lease\":\"%s\"}", lease));
                    } catch (Exception e) {
                        throw new GameTestAssertException("calls: " + e);
                    }
                    check(gm.status().line(alex.getUUID()) == null, "the first say to Alex ends the line: " + ticket);
                    try {
                        call(gm, "requests.done", params("{\"lease\":\"%s\"}", lease));
                        drain(gm);
                        // Bob asks again; the worker taking it dies (no heartbeat), and nobody takes it over.
                        ticket(h, gm, bob, "and a second thing");
                        JsonObject b = call(gm, "requests.take", new JsonObject());
                        check(b.get("player").getAsString().equals("until-bob"), "taken: " + b);
                    } catch (Exception e) {
                        throw new GameTestAssertException("calls: " + e);
                    }
                    gm.requests().tick(System.currentTimeMillis() + ua.zentix.almighty.feed.Requests.LEASE_MS + 1);
                    gm.status().age(bob.getUUID(), ua.zentix.almighty.feed.Requests.LEASE_MS + 10_000);
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().line(bob.getUUID()) == null, "the lost lease ended Bob's line: " + gm.status().line(bob.getUUID()));
                    check(gm.status().toldAt(bob.getUUID()) > 0, "and Bob was told plainly");
                    try {
                        drain(gm);
                    } catch (Exception e) {
                        throw new GameTestAssertException("drain: " + e);
                    }
                    removeAll(h, gm, before, alex, bob);
                })
                .thenSucceed();
    }

    /** Brief X5: a request handed to the master lane says "on it" at once, holds while the master works, ends at done. */
    @GameTest(template = "floor", batch = "gm_status_handoff", timeoutTicks = 200)
    public static void handoffAcknowledgedAtOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "handoff-alex", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        drain(gm);
        ticket(h, gm, alex, "build me a castle on the hill");
        JsonObject talk = call(gm, "requests.take", params("{\"lane\":\"talk\"}"));
        call(gm, "requests.handoff", params("{\"lease\":\"%s\",\"lane\":\"master\",\"note\":\"castle\"}", talk.get("lease").getAsString()));
        check(gm.status().line(alex.getUUID()) == ua.zentix.almighty.feed.Status.Line.ON_IT, "on it at once: " + gm.status().line(alex.getUUID()));
        JsonObject master = call(gm, "requests.take", params("{\"lane\":\"master\"}"));
        check(master.get("player").getAsString().equals("handoff-alex"), "the master takes it: " + master);
        gm.status().age(alex.getUUID(), 120_000);
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(gm.status().line(alex.getUUID()) == ua.zentix.almighty.feed.Status.Line.ON_IT, "held while the master works");
                    try {
                        call(gm, "requests.done", params("{\"lease\":\"%s\"}", master.get("lease").getAsString()));
                    } catch (Exception e) {
                        throw new GameTestAssertException("done: " + e);
                    }
                    check(gm.status().line(alex.getUUID()) == null, "done ends the line");
                    removeAll(h, gm, before, alex);
                })
                .thenSucceed();
    }

    /** Brief X5: "busy, you're N-th" only while the harness says its owner's limits hold requests back. */
    @GameTest(template = "floor", batch = "gm_status_queued", timeoutTicks = 200)
    public static void queuedOnlyAtLimit(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer ann = player(h, "queue-ann", UUID.randomUUID()), bob = player(h, "queue-bob", UUID.randomUUID());
        gm.policies().set(owners(ann.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        drain(gm);
        ticket(h, gm, ann, "a tower please");
        ticket(h, gm, bob, "a bridge please");
        var queued = ua.zentix.almighty.feed.Status.Line.QUEUED;
        h.startSequence()
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(ann.getUUID()) && gm.status().position(ann.getUUID()) == 0,
                            "waiting with no limit reached: thinking, no place in line");
                    try {
                        call(gm, "requests.limit", params("{\"reached\":true,\"reason\":\"workers\"}"));
                    } catch (Exception e) {
                        throw new GameTestAssertException("limit: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    int a = gm.status().position(ann.getUUID()), b = gm.status().position(bob.getUUID());
                    check(gm.status().line(ann.getUUID()) == queued && a >= 1, "Ann sees her place: " + a);
                    check(gm.status().line(bob.getUUID()) == queued && b == a + 1, "Bob is next after her: " + b);
                    try {
                        call(gm, "requests.limit", params("{\"reached\":true,\"reason\":\"budget\"}"));
                    } catch (Exception e) {
                        throw new GameTestAssertException("limit: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().line(ann.getUUID()) == ua.zentix.almighty.feed.Status.Line.QUEUED_BUDGET, "budget: " + gm.status().line(ann.getUUID()));
                    try {
                        call(gm, "requests.limit", params("{\"reached\":false}"));
                    } catch (Exception e) {
                        throw new GameTestAssertException("limit: " + e);
                    }
                })
                .thenExecuteAfter(11, () -> {
                    check(gm.status().thinking(ann.getUUID()) && gm.status().position(bob.getUUID()) == 0, "the limit lifted: no place in line");
                    try {
                        drain(gm);
                    } catch (Exception e) {
                        throw new GameTestAssertException("drain: " + e);
                    }
                    removeAll(h, gm, before, ann, bob);
                })
                .thenSucceed();
    }
}
