package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.world.GlobalLane;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The world stays consistent when several workers act at once (VISION V22, brief X3): two players' builds in one place
 * never silently overwrite each other (the second is refused as busy, naming the first; both undo cleanly), the same
 * player's requests never block each other, and when two requests set the time at once, each learns the true end
 * state (the earlier one's result and receipt name the later change).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmConsistencyGameTests {
    private GmConsistencyGameTests() {}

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
        throw new GameTestAssertException("no /gm event");
    }

    private static BlockPos abs(GameTestHelper h, int x, int y, int z) {
        return h.absolutePos(new BlockPos(x, y, z));
    }

    private static String at(GameTestHelper h, int x, int y, int z) {
        BlockPos p = abs(h, x, y, z);
        return "[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]";
    }

    private static void loadNow(GameTestHelper h, int x1, int z1, int x2, int z2) {
        BlockPos a = abs(h, x1, 0, z1), b = abs(h, x2, 0, z2);
        for (int cx = (Math.min(a.getX(), b.getX()) >> 4) - 1; cx <= (Math.max(a.getX(), b.getX()) >> 4) + 1; cx++) {
            for (int cz = (Math.min(a.getZ(), b.getZ()) >> 4) - 1; cz <= (Math.max(a.getZ(), b.getZ()) >> 4) + 1; cz++) {
                h.getLevel().getChunk(cx, cz);
            }
        }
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

    private static CompletableFuture<JsonElement> call(GmServer gm, String method, JsonObject params) {
        try {
            return gm.dispatch().invoke(GM, method, params);
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The refusal a call failed with (busy, policy …), or null if it did not fail. */
    private static RpcException refusal(CompletableFuture<JsonElement> f) {
        if (!f.isCompletedExceptionally()) return null;
        try {
            f.join();
            return null;
        } catch (CompletionException e) {
            return e.getCause() instanceof RpcException r ? r : null;
        }
    }

    private static String fill(GameTestHelper h, int x1, int y1, int z1, int x2, int y2, int z2, String block) {
        return "{\"op\":\"fill\",\"from\":" + at(h, x1, y1, z1) + ",\"to\":" + at(h, x2, y2, z2) + ",\"block\":\"" + block + "\"}";
    }

    private static boolean allDone(GmServer gm) {
        return gm.jobs().active().isEmpty();
    }

    /**
     * Alex's house is building; Bob's tower over the same ground is refused as busy, naming Alex's request and its box,
     * with nothing written; Bob's fill command there too. Alex's own second build over his house runs. Bob builds beside
     * it instead: his busy calls left no change.
     * Every change then undoes cleanly: no conflicts, the ground bare again.
     */
    @GameTest(template = "floor", batch = "gm_consistency_build", timeoutTicks = 3000, skyAccess = true)
    public static void overlappingBuildsOfTwoRequestersNeverOverwrite(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cons-alex", UUID.randomUUID()), bob = player(h, "cons-bob", UUID.randomUUID());
        // Holds for this test's owners only: on 26.x other tests run beside it (Consistency.testHolds).
        String[] held = {ua.zentix.almighty.world.Holds.owner(alex.getUUID(), "gm"), ua.zentix.almighty.world.Holds.owner(bob.getUUID(), "gm")};
        gm.consistency().testHolds(true, held);
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ta = ticket(h, gm, alex, "build me a house here"), tb = ticket(h, gm, bob, "a stone tower right where I stand");
        loadNow(h, 0, 0, 16, 16);
        var house = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\",\"summary\":\"a small oak house\"}",
                fill(h, 1, 2, 1, 6, 4, 6, "minecraft:oak_planks"), ta));
        check(!house.isCompletedExceptionally(), "Alex's house starts: " + house);
        var tower = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 4, 2, 4, 9, 6, 9, "minecraft:cobblestone"), tb));
        RpcException busy = refusal(tower);
        check(busy != null && busy.status() == 409 && busy.code().equals("busy"), "Bob's tower over Alex's house is busy: " + tower);
        JsonObject holder = busy.details().getAsJsonObject("holder");
        check(holder.get("player").getAsString().equals("cons-alex") && holder.get("what").getAsString().equals("build")
                && holder.get("running").getAsBoolean(), "the holder is named: " + holder);
        check(!holder.has("summary") && !busy.getMessage().contains("oak house"), "Alex's request stays private: " + busy.getMessage());
        BlockPos lo = abs(h, 1, 2, 1);
        check(holder.getAsJsonArray("from").get(0).getAsInt() == lo.getX(), "where: " + holder);
        var fillCmd = call(gm, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:stone\"],\"for\":\"%s\"}",
                lo.getX() + 2, lo.getY(), lo.getZ() + 2, lo.getX() + 3, lo.getY() + 1, lo.getZ() + 3, tb));
        RpcException cmdBusy = refusal(fillCmd);
        check(cmdBusy != null && cmdBusy.code().equals("busy"), "Bob's fill command there is busy too: " + fillCmd);
        // The same requester never blocks itself.
        var gold = call(gm, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0,\"for\":\"%s\"}",
                at(h, 3, 5, 3), ta));
        check(!gold.isCompletedExceptionally(), "Alex's own second build over his house runs: " + gold);
        var beside = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 9, 2, 9, 13, 6, 13, "minecraft:cobblestone"), tb));
        check(!beside.isCompletedExceptionally(), "Bob's tower beside: " + beside);
        AtomicReference<long[]> changes = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(allDone(gm), "builds finish"))
                .thenExecute(() -> {
                    check(h.getLevel().getBlockState(abs(h, 5, 3, 5)).is(Blocks.OAK_PLANKS), "no silent overwrite: Alex's house is whole where Bob asked");
                    check(h.getLevel().getBlockState(abs(h, 9, 6, 9)).is(Blocks.COBBLESTONE), "Bob's tower stands beside");
                    // Each player's own changes (changes {mine}): Bob's tower, Alex's house and gold block.
                    JsonArray bobs = call(gm, "changes", params("{\"for\":\"%s\",\"mine\":true}", tb)).join().getAsJsonArray();
                    JsonArray alexs = call(gm, "changes", params("{\"for\":\"%s\",\"mine\":true}", ta)).join().getAsJsonArray();
                    check(bobs.size() == 1 && alexs.size() == 2, "Bob's refused calls left no change: " + bobs + " / " + alexs);
                    long[] ids = {bobs.get(0).getAsJsonObject().get("id").getAsLong(), alexs.get(0).getAsJsonObject().get("id").getAsLong(),
                            alexs.get(1).getAsJsonObject().get("id").getAsLong()};
                    changes.set(ids);
                    // Each requester undoes their own; newest first.
                    for (long id : ids) {
                        JsonObject meta = gm.journal().describe(id);
                        String t = meta.get("requester").getAsString().equals(alex.getUUID().toString()) ? ta : tb;
                        call(gm, "undo", params("{\"change\":%d,\"wait\":0,\"for\":\"%s\"}", id, t));
                    }
                })
                .thenWaitUntil(() -> {
                    check(allDone(gm), "undos finish");
                    for (long id : changes.get()) check(gm.journal().describe(id).has("undone_by"), "change " + id + " undone");
                })
                .thenExecute(() -> {
                    for (BlockPos p : new BlockPos[]{abs(h, 1, 2, 1), abs(h, 5, 3, 5), abs(h, 3, 5, 3), abs(h, 9, 6, 9), abs(h, 13, 2, 13)}) {
                        check(h.getLevel().getBlockState(p).isAir(), "undone cleanly at " + p + ": " + h.getLevel().getBlockState(p));
                    }
                    gm.policies().set(before);
                    gm.consistency().testHolds(false, held);
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    h.getLevel().getServer().getPlayerList().remove(bob);
                })
                .thenSucceed();
    }

    /**
     * Two requests changing one global setting at once (E3 day_night): Alex asks for one world border size, Bob for
     * another, queued right after. Alex's result, after the settle, says Bob's size holds and that Bob's request set
     * it; the feed's global event names the change it overrides; Alex's receipt goes with the true end state (told);
     * Bob's own result names no later change. The world border stands in for the time: no other test touches it, while
     * tests running beside this one on 26.x set the time and weather. The settle counts server ticks, so Bob's call,
     * queued first, always lands before it, however fast GameTest ticks run.
     */
    @GameTest(template = "floor", batch = "gm_consistency_day_night", timeoutTicks = 6000, skyAccess = true)
    public static void dayAgainstNightEachLearnsTheTrueEndState(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cons-day", UUID.randomUUID()), bob = player(h, "cons-night", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ta = ticket(h, gm, alex, "a smaller world"), tb = ticket(h, gm, bob, "a bigger world");
        long feedAt = gm.feed().read(0, 4096, 0).get("next").getAsLong();
        int sent = gm.receiptsSent();
        // As two workers over the bridge: from another thread (the settle applies), both queued at once, in either order.
        var day = new CompletableFuture<JsonElement>();
        var night = new CompletableFuture<JsonElement>();
        String[] first = {null};
        long[] firstLane = {0};
        // #565: on a loaded runner the second call may reach the lane after the first's settle ended; then neither
        // names the other, and only that each result holds its own size is checked.
        boolean[] apart = {false};
        CompletableFuture.runAsync(() -> {
            call(gm, "command", params("{\"commands\":[\"worldborder set 59999000\"],\"for\":\"%s\"}", ta)).whenComplete((v, e) -> {
                if (e != null) day.completeExceptionally(e);
                else day.complete(v);
            });
            call(gm, "command", params("{\"commands\":[\"worldborder set 59999500\"],\"for\":\"%s\"}", tb)).whenComplete((v, e) -> {
                if (e != null) night.completeExceptionally(e);
                else night.complete(v);
            });
        });
        h.startSequence()
                .thenWaitUntil(() -> check(day.isDone() && night.isDone(), "both answer after the settle"))
                .thenExecute(() -> {
                    check(!day.isCompletedExceptionally() && !night.isCompletedExceptionally(), "both ran: " + day + " " + night);
                    JsonObject ga = day.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    JsonObject gbb = night.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    check(ga != null && gbb != null && ga.get("kind").getAsString().equals("worldborder"), "both are global changes: " + day.join());
                    // Two workers' calls reach the lane in either order (#565): the one that ran first learns the other's.
                    boolean alexFirst = ga.get("lane").getAsLong() < gbb.get("lane").getAsLong();
                    JsonObject g = alexFirst ? ga : gbb, gb = alexFirst ? gbb : ga;
                    String laterPlayer = alexFirst ? "cons-night" : "cons-day";
                    String laterCommand = alexFirst ? "worldborder set 59999500" : "worldborder set 59999000";
                    double laterSize = alexFirst ? 59_999_500 : 59_999_000;
                    first[0] = alexFirst ? "cons-day" : "cons-night";
                    firstLane[0] = g.get("lane").getAsLong();
                    if (!g.has("then") && g.getAsJsonObject("state").get("size").getAsDouble() != laterSize) {
                        check(gb.getAsJsonObject("state").get("size").getAsDouble() == laterSize, "apart, the later holds its own size: " + gb);
                        apart[0] = true;
                        return;
                    }
                    check(g.getAsJsonObject("state").get("size").getAsDouble() == laterSize, "the state now is the later size: " + g);
                    check(g.has("then") && g.getAsJsonObject("then").get("player").getAsString().equals(laterPlayer)
                            && g.getAsJsonObject("then").get("command").getAsString().equals(laterCommand), "the later change named: " + g);
                    check(!gb.has("then") && gb.getAsJsonObject("state").get("size").getAsDouble() == laterSize, "the later one holds: " + gb);
                    boolean overrides = false;
                    JsonArray events;
                    try {
                        events = gm.feed().read(feedAt, 100, 0).getAsJsonArray("events");
                    } catch (InterruptedException ex) {
                        throw new GameTestAssertException("feed: " + ex);
                    }
                    for (JsonElement e : events) {
                        JsonObject o = e.getAsJsonObject();
                        // Any of the overridden entries: other tests' global changes (no player) can sit in the lane too.
                        if (o.get("type").getAsString().equals("global") && o.has("overrides")) {
                            for (JsonElement over : o.getAsJsonArray("overrides")) {
                                if (over.getAsJsonObject().get("player") instanceof com.google.gson.JsonPrimitive who && who.getAsString().equals(first[0])) {
                                    overrides = true;
                                }
                            }
                        }
                    }
                    check(overrides, "the feed shows the later size overriding the first");
                    // The agents reply: the receipts go, Alex's with what holds now.
                    call(gm, "say", params("{\"text\":\"done\",\"to\":[\"cons-day\"],\"for\":\"%s\"}", ta));
                    call(gm, "say", params("{\"text\":\"done\",\"to\":[\"cons-night\"],\"for\":\"%s\"}", tb));
                })
                .thenWaitUntil(() -> check(apart[0] || gm.receiptsSent() >= sent + 2, "both receipts go: sent " + (gm.receiptsSent() - sent)
                        + ", waiting " + gm.receipts().waiting(ta) + "/" + gm.receipts().waiting(tb)))
                .thenExecute(() -> {
                    GlobalLane.Entry e = gm.consistency().lane().get(firstLane[0]);
                    check(apart[0] || e.told && e.overriddenBy != null && !first[0].equals(e.overriddenBy.player), "the first is told what holds now");
                    gm.policies().set(before);
                    h.getLevel().getServer().getCommands().performPrefixedCommand(h.getLevel().getServer().createCommandSourceStack(), "worldborder set 59999968");
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    h.getLevel().getServer().getPlayerList().remove(bob);
                })
                .thenSucceed();
    }

    /**
     * A request whose only effect is a time setting makes no receipt of its own once the agent closes it with its reply
     * ({@code say {done: true}}, as the runner's agents do): the live rerun of 01.12 left the overridden player untold.
     * Alex asks for one time, Bob for another right after; the agent's closing line to Alex is followed by the server's
     * own "After your request, Bob's request ran /time set …" line; Bob, whose change holds, hears none. Both times are
     * daytime: tests beside this one on 26.x read the light. Another test's later time set may be the one named.
     */
    @GameTest(template = "floor", batch = "gm_consistency_time_only", timeoutTicks = 6000, skyAccess = true)
    public static void timeOnlyRequestHearsWhatHoldsWithoutAReceipt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        GmRestoreGameTests.Heard alex = GmRestoreGameTests.heard(h, "cons-morning"), bob = GmRestoreGameTests.heard(h, "cons-noon");
        gm.policies().set(owners(alex.id(), bob.id()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ta = ticket(h, gm, alex.player(), "make it morning"), tb = ticket(h, gm, bob.player(), "make it noon");
        var morning = new CompletableFuture<JsonElement>();
        var noon = new CompletableFuture<JsonElement>();
        // As two workers over the bridge (the settle applies): both queued at once, in either order.
        CompletableFuture.runAsync(() -> {
            call(gm, "command", params("{\"commands\":[\"time set 1000\"],\"for\":\"%s\"}", ta)).whenComplete((v, e) -> {
                if (e != null) morning.completeExceptionally(e);
                else morning.complete(v);
            });
            call(gm, "command", params("{\"commands\":[\"time set 6000\"],\"for\":\"%s\"}", tb)).whenComplete((v, e) -> {
                if (e != null) noon.completeExceptionally(e);
                else noon.complete(v);
            });
        });
        AtomicReference<CompletableFuture<JsonElement>> closed = new AtomicReference<>();
        // Two workers' calls reach the lane in either order (#565): the one that ran first is told what holds.
        GmRestoreGameTests.Heard[] order = new GmRestoreGameTests.Heard[2];
        String[] firstReply = {null};
        long[] firstLane = {0};
        // #565: on a loaded runner the second call may reach the lane after the first's settle ended; then there is no
        // later change to name, and only what each call ran is checked (the overlap is pinned when it happens).
        boolean[] apart = {false};
        h.startSequence()
                .thenWaitUntil(() -> check(morning.isDone() && noon.isDone(), "both answer after the settle"))
                .thenExecute(() -> {
                    check(!morning.isCompletedExceptionally() && !noon.isCompletedExceptionally(), "both ran: " + morning + " " + noon);
                    JsonObject ga = morning.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    JsonObject gb = noon.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    boolean alexFirst = ga.get("lane").getAsLong() < gb.get("lane").getAsLong();
                    JsonObject g = alexFirst ? ga : gb;
                    order[0] = alexFirst ? alex : bob;
                    order[1] = alexFirst ? bob : alex;
                    firstLane[0] = g.get("lane").getAsLong();
                    firstReply[0] = alexFirst ? "It is morning now." : "It is noon now.";
                    if (!g.has("then")) {
                        apart[0] = true;
                        return;
                    }
                    check(order[0].lines().stream().noneMatch(c -> c.getString().contains("After your request")), "not told before the request is answered");
                    // The agent closes each request with its reply: no "Done for you" of the server's own.
                    var toAlex = call(gm, "say", params("{\"text\":\"It is morning now.\",\"to\":[\"cons-morning\"],\"for\":\"%s\",\"done\":true}", ta));
                    var toBob = call(gm, "say", params("{\"text\":\"It is noon now.\",\"to\":[\"cons-noon\"],\"for\":\"%s\",\"done\":true}", tb));
                    closed.set(alexFirst ? toAlex : toBob);
                })
                .thenWaitUntil(() -> check(apart[0] || order[0].lines().stream().anyMatch(c -> c.getString().contains("After your request")),
                        "the first hears what holds now: " + order[0].lines().stream().map(c -> c.getString()).toList()))
                .thenExecute(() -> {
                    if (apart[0]) {
                        gm.policies().set(before);
                        h.getLevel().getServer().getPlayerList().remove(alex.player());
                        h.getLevel().getServer().getPlayerList().remove(bob.player());
                        return;
                    }
                    JsonElement reply0 = closed.get().join();
                    check(reply0.getAsJsonObject().get("request").getAsString().equals("closed"), "the reply closed the first request: " + reply0);
                    check(order[0].lines().stream().noneMatch(c -> c.getString().contains("Done for you")), "no receipt of the server's own: the reply was it");
                    String told = order[0].lines().stream().map(c -> c.getString()).filter(t -> t.contains("After your request")).findFirst().orElseThrow();
                    GlobalLane.Entry e = gm.consistency().lane().get(firstLane[0]);
                    check(e.told && e.overriddenBy != null && told.contains(e.overriddenBy.command), "the line names the change that holds: " + told);
                    int reply = -1, notice = -1;
                    for (int i = 0; i < order[0].lines().size(); i++) {
                        String t = order[0].lines().get(i).getString();
                        if (reply < 0 && t.contains(firstReply[0])) reply = i;
                        if (notice < 0 && t.contains("After your request")) notice = i;
                    }
                    check(reply >= 0 && notice > reply, "the notice follows the agent's reply: " + order[0].lines().stream().map(c -> c.getString()).toList());
                    JsonElement later = order[1] == alex ? morning.join() : noon.join();
                    long laneB = later.getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global").get("lane").getAsLong();
                    if (gm.consistency().lane().get(laneB).overriddenBy == null) {
                        check(order[1].lines().stream().noneMatch(c -> c.getString().contains("After your request")), "the later change holds: no notice to them");
                    }
                    gm.policies().set(before);
                    h.getLevel().getServer().getPlayerList().remove(alex.player());
                    h.getLevel().getServer().getPlayerList().remove(bob.player());
                })
                .thenSucceed();
    }

    /**
     * The agent's own unasked work and the owner's override: the same agent unasked never blocks itself; a player's
     * request meets it as busy; the owner's own request passes with override.
     */
    @GameTest(template = "floor", batch = "gm_consistency_override", timeoutTicks = 2000, skyAccess = true)
    public static void sameOwnerPassesAndOnlyTheOwnerOverrides(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer owner = player(h, "cons-owner", UUID.randomUUID());
        String[] held = {ua.zentix.almighty.world.Holds.owner(owner.getUUID(), "gm"), ua.zentix.almighty.world.Holds.owner(null, "gm")};
        gm.consistency().testHolds(true, held);
        gm.policies().set(owners(owner.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String to = ticket(h, gm, owner, "a floor here");
        loadNow(h, 0, 0, 12, 12);
        var first = call(gm, "build", params("{\"ops\":[%s],\"wait\":0}", fill(h, 1, 2, 1, 4, 2, 4, "minecraft:stone")));
        check(!first.isCompletedExceptionally(), "unasked build: " + first);
        var again = call(gm, "build", params("{\"ops\":[%s],\"wait\":0}", fill(h, 2, 2, 2, 5, 2, 5, "minecraft:andesite")));
        check(!again.isCompletedExceptionally(), "the agent's own unasked work never blocks itself: " + again);
        var request = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 3, 2, 3, 6, 2, 6, "minecraft:dirt"), to));
        RpcException busy = refusal(request);
        check(busy != null && busy.code().equals("busy") && !busy.details().getAsJsonObject("holder").has("player"),
                "a request meets the agent's unasked work as busy: " + request);
        var forced = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\",\"override\":true}", fill(h, 3, 2, 3, 6, 2, 6, "minecraft:dirt"), to));
        check(!forced.isCompletedExceptionally(), "the owner's request overrides: " + forced);
        h.startSequence()
                .thenWaitUntil(() -> check(allDone(gm), "builds finish"))
                .thenExecute(() -> {
                    check(h.getLevel().getBlockState(abs(h, 3, 2, 3)).is(Blocks.DIRT), "the override wrote");
                    gm.policies().set(before);
                    gm.consistency().testHolds(false, held);
                    h.getLevel().getServer().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }

    private static String xyz(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    /**
     * On a world deciding by effect (survival-friends, two members): Alex's fill holds its box and Bob's overlapping
     * fill is busy; Bob's summon inside it is no block work and runs; time set reaches the lane; a function whose
     * second line meets the held box stops there as busy, its first line's weather already in the lane.
     */
    @GameTest(template = "floor", batch = "gm_consistency_by_effect", timeoutTicks = 400, skyAccess = true)
    public static void byEffectCommandsHoldBoxesAndReachTheLane(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cons-fx-alex", UUID.randomUUID()), bob = player(h, "cons-fx-bob", UUID.randomUUID());
        String[] held = {ua.zentix.almighty.world.Holds.owner(alex.getUUID(), "gm"), ua.zentix.almighty.world.Holds.owner(bob.getUUID(), "gm")};
        gm.consistency().testHolds(true, held);
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            loadNow(h, 0, 0, 12, 12);
            String ta = ticket(h, gm, alex, "a stone floor"), tb = ticket(h, gm, bob, "a dirt floor");
            BlockPos a1 = abs(h, 1, 2, 1), a2 = abs(h, 4, 2, 4), b1 = abs(h, 3, 2, 3), b2 = abs(h, 6, 2, 6);
            JsonElement floor = GmDecideGameTests.run(gm, GmDecideGameTests.commands(ta, "fill " + xyz(a1) + " " + xyz(a2) + " minecraft:stone"));
            check(GmDecideGameTests.allOk(floor), "Alex's fill runs: " + floor);
            RpcException busy = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(tb, "fill " + xyz(b1) + " " + xyz(b2) + " minecraft:dirt"));
            check(busy.status() == 409 && busy.code().equals("busy"), "Bob's fill over it is busy by effect too: " + busy.getMessage());
            check(h.getLevel().getBlockState(b1).is(Blocks.STONE), "nothing of Bob's written");
            BlockPos mid = abs(h, 2, 3, 2);
            JsonElement stand = GmDecideGameTests.run(gm, GmDecideGameTests.commands(tb, "summon minecraft:armor_stand " + xyz(mid)));
            check(GmDecideGameTests.allOk(stand), "a summon is no block work: not busy: " + stand);
            // Reaches the lane by effect too (whether a later change overrides it is the world-border test's: here, tests
            // beside this one on 26.x set the time as well).
            JsonObject day = GmDecideGameTests.run(gm, GmDecideGameTests.commands(ta, "time set day")).getAsJsonArray().get(0).getAsJsonObject();
            check(day.has("global") && day.getAsJsonObject("global").get("kind").getAsString().equals("time"), "time set by effect reaches the lane: " + day);
            JsonObject p = new JsonObject();
            JsonArray lines = new JsonArray();
            lines.add("weather rain");
            lines.add("fill " + xyz(b1) + " " + xyz(b2) + " minecraft:dirt");
            p.add("lines", lines);
            p.addProperty("for", tb);
            JsonObject fn = GmDecideGameTests.run(gm, "function", p).getAsJsonObject();
            check(!fn.get("ok").getAsBoolean() && fn.getAsJsonObject("stopped").get("status").getAsInt() == 409, "the function stops at the busy line: " + fn);
            check(fn.getAsJsonArray("results").get(0).getAsJsonObject().has("global"), "its weather line reached the lane: " + fn);
            check(h.getLevel().getBlockState(b1).is(Blocks.STONE), "still nothing of Bob's written");
            h.succeed();
        } finally {
            gm.consistency().testHolds(false, held);
            for (var stood : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.decoration.ArmorStand.class,
                    new net.minecraft.world.phys.AABB(abs(h, 0, 0, 0)).inflate(16))) stood.discard();
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
    }

    /**
     * E8.6 (ADR-12): conflicts are settled from effect kinds, so a datapack's commands join by their table entries
     * (the devtest's {@code effects/gametest.json}): its season command, of kind {@code world.shared} (in the tables'
     * {@code lane}), enters the lane keyed by its root, and Bob's later season over Alex's is an override; its paint command, of
     * kind {@code blocks} (in the tables' {@code holds}) with a {@code box} naming its place, is recorded at the command
     * and holds that place, so Bob's fill there is busy (a block command without a box is not recorded and holds nothing).
     */
    @GameTest(template = "floor", batch = "gm_consistency_data_kinds", timeoutTicks = 400, skyAccess = true)
    public static void dataKindsJoinTheLaneAndHold(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cons-dk-alex", UUID.randomUUID()), bob = player(h, "cons-dk-bob", UUID.randomUUID());
        String[] held = {ua.zentix.almighty.world.Holds.owner(alex.getUUID(), "gm"), ua.zentix.almighty.world.Holds.owner(bob.getUUID(), "gm")};
        gm.consistency().testHolds(true, held);
        var dispatcher = h.getLevel().getServer().getCommands().getDispatcher();
        dispatcher.register(net.minecraft.commands.Commands.literal("gmtestseason").then(net.minecraft.commands.Commands
                .argument("season", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(c -> 1)));
        dispatcher.register(net.minecraft.commands.Commands.literal("gmtestpaint").then(net.minecraft.commands.Commands
                .argument("at", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos()).executes(c -> {
                    c.getSource().getLevel().setBlockAndUpdate(net.minecraft.commands.arguments.coordinates.BlockPosArgument.getBlockPos(c, "at"),
                            Blocks.GOLD_BLOCK.defaultBlockState());
                    return 1;
                })));
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            loadNow(h, 0, 0, 12, 12);
            String ta = ticket(h, gm, alex, "make it winter"), tb = ticket(h, gm, bob, "make it summer");
            long seen = gm.feed().read(0, 4096, 0).get("next").getAsLong();
            JsonObject winter = GmDecideGameTests.run(gm, GmDecideGameTests.commands(ta, "gmtestseason winter")).getAsJsonArray().get(0).getAsJsonObject();
            check(winter.has("global") && winter.getAsJsonObject("global").get("kind").getAsString().equals("gmtestseason"),
                    "a datapack's global setting enters the lane: " + winter);
            JsonObject summer = GmDecideGameTests.run(gm, GmDecideGameTests.commands(tb, "gmtestseason summer")).getAsJsonArray().get(0).getAsJsonObject();
            check(summer.has("global"), "Bob's too: " + summer);
            boolean overrides = false;
            for (JsonElement e : gm.feed().read(seen, 200, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("type").getAsString().equals("global") && o.get("kind").getAsString().equals("gmtestseason")
                        && o.has("overrides") && o.getAsJsonArray("overrides").toString().contains("gmtestseason winter")) overrides = true;
            }
            check(overrides, "Bob's season overrides Alex's in the lane");
            // A lane key that is not a game rule is never run to read its state (review: setworldspawn would move the spawn).
            var spawn = ua.zentix.almighty.platform.Mc.spawnPos(h.getLevel().getServer().overworld());
            check(gm.consistency().state("setworldspawn").isJsonObject() && ua.zentix.almighty.platform.Mc.spawnPos(h.getLevel().getServer().overworld()).equals(spawn),
                    "reading setworldspawn's state leaves the spawn where it was");
            BlockPos spot = abs(h, 3, 2, 3);
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(ta, "gmtestpaint " + xyz(spot)))), "Alex paints");
            check(h.getLevel().getBlockState(spot).is(Blocks.GOLD_BLOCK), "painted");
            RpcException busy = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(tb, "fill " + xyz(spot) + " " + xyz(spot) + " minecraft:dirt"));
            check(busy.status() == 409 && busy.code().equals("busy"), "a datapack's blocks command holds its place: " + busy.getMessage());
            check(h.getLevel().getBlockState(spot).is(Blocks.GOLD_BLOCK), "nothing of Bob's written");
            h.succeed();
        } finally {
            gm.consistency().testHolds(false, held);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
    }

    /**
     * A busy build charges nothing (the box is claimed before the quota): with 4 blocks an hour, Bob's 3-block build over
     * Alex's is busy, and his 4-block build beside it still fits. A command whose later line throws at run time keeps
     * its earlier line's global change in the lane.
     */
    @GameTest(template = "floor", batch = "gm_consistency_quota", timeoutTicks = 400, skyAccess = true)
    public static void busyChargesNothingAndRunLinesStayInTheLane(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID ida = UUID.randomUUID(), idb = UUID.randomUUID();
        ServerPlayer alex = player(h, "cons-q-alex", ida), bob = player(h, "cons-q-bob", idb);
        String[] held = {ua.zentix.almighty.world.Holds.owner(ida, "gm"), ua.zentix.almighty.world.Holds.owner(idb, "gm")};
        gm.consistency().testHolds(true, held);
        try {
            gm.policies().set(Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[quotas]\nbuild_blocks = 4"));
            gm.roles().set(ida, "cons-q-alex", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.roles().set(idb, "cons-q-bob", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            loadNow(h, 0, 0, 12, 12);
            String ta = ticket(h, gm, alex, "two stones"), tb = ticket(h, gm, bob, "stones");
            var mine = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 1, 2, 1, 2, 2, 1, "minecraft:stone"), ta));
            check(!mine.isCompletedExceptionally(), "Alex builds: " + mine);
            RpcException busy = refusal(call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 0, 2, 1, 2, 2, 1, "minecraft:dirt"), tb)));
            check(busy != null && busy.code().equals("busy"), "Bob's build over it is busy: " + busy);
            var beside = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 5, 2, 5, 8, 2, 5, "minecraft:dirt"), tb));
            check(!beside.isCompletedExceptionally(), "the busy build charged nothing: 4 blocks still fit: " + refusal(beside));
            // A line that throws at run time (refused when it runs): the line before it is already in the lane.
            var shapes = new java.util.ArrayList<ua.zentix.almighty.policy.CommandZones.Shape>();
            var source = ua.zentix.almighty.act.CommandRunner.sourceFor(h.getLevel().getServer(), h.getLevel(),
                    net.minecraft.world.phys.Vec3.ZERO, ua.zentix.almighty.act.CommandRunner.As.GM);
            var dispatcher = h.getLevel().getServer().getCommands().getDispatcher();
            shapes.add(ua.zentix.almighty.policy.CommandZones.shape(dispatcher, source, "weather thunder", gm.effects().table()));
            shapes.add(ua.zentix.almighty.policy.CommandZones.shape(dispatcher, source, "weather clear", gm.effects().table()));
            java.util.List<String> lines = java.util.List.of("weather thunder", "weather clear");
            long laneBefore = gm.consistency().lane().describe(1).isEmpty() ? 0 : gm.consistency().lane().describe(1).get(0).getAsJsonObject().get("lane").getAsLong();
            try {
                gm.consistency().runRecorded(GM, new JsonObject(), shapes, lines, i -> {
                    if (i == 1) throw new IllegalArgumentException("denied: at run time");
                    return ua.zentix.almighty.act.CommandRunner.run(h.getLevel().getServer(), h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null,
                            java.util.List.of(lines.get(i)), true);
                });
                throw new GameTestAssertException("the second line should throw");
            } catch (IllegalArgumentException expected) {
                // Looked up among the newest (tests beside this one on 26.x may add their own changes meanwhile).
                boolean found = false;
                for (JsonElement el : gm.consistency().lane().describe(50)) {
                    JsonObject o = el.getAsJsonObject();
                    if (o.get("lane").getAsLong() > laneBefore && o.get("command").getAsString().equals("weather thunder")) found = true;
                }
                check(found, "the line that ran is in the lane: " + gm.consistency().lane().describe(5));
            }
            h.getLevel().getServer().getCommands().performPrefixedCommand(h.getLevel().getServer().createCommandSourceStack(), "weather clear");
            h.succeed();
        } finally {
            gm.consistency().testHolds(false, held);
            gm.roles().set(ida, "cons-q-alex", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.roles().set(idb, "cons-q-bob", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
    }

    /**
     * E0.12: the lane reports the weather a command set, not the rain level fading in (right after `weather thunder`
     * the level still reads clear for seconds). Read in the same tick as the command, so tests beside it on 26.x that
     * set the weather too cannot change it in between; the call's own result is checked as well, allowing a later
     * change by another owner (`then`).
     */
    @GameTest(template = "floor", batch = "gm_consistency_weather", timeoutTicks = 200)
    public static void theLaneReportsTheWeatherSetNotTheFadingRain(GameTestHelper h) throws Exception {
        GmServer gm = GmGameTests.gm(h);
        var server = h.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "weather clear");
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "weather thunder");
        JsonObject now = gm.consistency().state("weather").getAsJsonObject();
        check(now.get("weather").getAsString().equals("thunder"), "right after weather thunder: " + now);
        check(Mc.weather(server.overworld()).equals("thunder"), "Mc.weather: " + Mc.weather(server.overworld()));
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "weather clear");
        check(gm.consistency().state("weather").getAsJsonObject().get("weather").getAsString().equals("clear"), "after weather clear");
        java.util.concurrent.CompletableFuture<JsonElement> call = GmGameTests.call(h, "command", GmGameTests.params("{\"commands\":[\"weather thunder\"]}"));
        h.succeedWhen(() -> {
            check(call.isDone(), "the global answer settles");
            JsonObject g = call.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
            check(g != null && (g.getAsJsonObject("state").get("weather").getAsString().equals("thunder") || g.has("then")), "the call's result: " + g);
            // The test server never cycles the weather: leave it clear for the tests after this one.
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "weather clear");
        });
    }

    /**
     * G13: holds protect a request's box from a script and a bot too, not only builds and commands: a script's command
     * inside Alex's hold does not run (decided from its parse) and the result says busy; a bot's break there is refused.
     */
    @GameTest(template = "floor", batch = "gm_consistency_script_bot", timeoutTicks = 600, skyAccess = true)
    public static void scriptsAndBotsMeetHoldsToo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "g13-alex", UUID.randomUUID());
        String[] held = {ua.zentix.almighty.world.Holds.owner(alex.getUUID(), "gm"), ua.zentix.almighty.world.Holds.owner(null, "gm")};
        gm.consistency().testHolds(true, held);
        try {
            // The agent below the owner (the owner's own work passes holds, as a build's override does).
            gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID()
                    + "\"]\n[agents.gm]\nceiling = \"admin\"\n"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            String ta = ticket(h, gm, alex, "a stone floor here");
            loadNow(h, 0, 0, 16, 16);
            var floor = call(gm, "build", params("{\"ops\":[%s],\"wait\":0,\"for\":\"%s\"}", fill(h, 1, 2, 1, 6, 2, 6, "minecraft:stone"), ta));
            check(!floor.isCompletedExceptionally(), "Alex's floor starts: " + floor);
            BlockPos inside = abs(h, 3, 2, 3);
            // A script's or rule's command below the owner (its change is guarded, as GmServer marks them; a script below
            // the owner needs almighty.engine lowered, so the guarded change is opened here as the agent unasked).
            ua.zentix.almighty.audit.Journal.Change change = gm.journal().begin("gm", "script", null);
            change.guarded = true;
            com.google.gson.JsonArray ran;
            try {
                ran = ua.zentix.almighty.audit.Journal.with(change, () -> ua.zentix.almighty.act.CommandRunner.run(h.getLevel().getServer(),
                        h.getLevel(), net.minecraft.world.phys.Vec3.ZERO, null,
                        java.util.List.of(String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:gold_block", inside.getX(), inside.getY(), inside.getZ())), true));
            } finally {
                change.release();
            }
            JsonObject r0 = ran.get(0).getAsJsonObject();
            check(!r0.get("ok").getAsBoolean() && r0.get("busy").getAsString().contains("g13-alex") && change.heldOff() != null,
                    "the command inside Alex's hold did not run and says whose hold: " + r0);
            check(!h.getLevel().getBlockState(inside).is(Blocks.GOLD_BLOCK), "nothing was written inside the hold");
            JsonObject spawned = call(gm, "bot.spawn", params("{\"name\":\"GmTestG13\",\"pos\":[%d, %d, %d],\"gamemode\":\"survival\"}",
                    abs(h, 10, 2, 10).getX(), abs(h, 10, 2, 10).getY(), abs(h, 10, 2, 10).getZ())).join().getAsJsonObject();
            check(spawned.get("bot").getAsBoolean(), "bot.spawn: " + spawned);
            call(gm, "bot.act", params("{\"name\":\"GmTestG13\",\"actions\":[{\"wait\":150}],\"wait\":0}"));
            var bot = gm.bots().find("GmTestG13");
            String why = gm.bots().refusal(bot.player(), ua.zentix.almighty.bot.Bots.Act.BREAK, h.getLevel(), abs(h, 3, 2, 3), null);
            check(why != null && why.startsWith("Busy") && why.contains("g13-alex"), "the agent's bot breaking inside Alex's hold is refused: " + why);
            check(gm.bots().refusal(bot.player(), ua.zentix.almighty.bot.Bots.Act.BREAK, h.getLevel(), abs(h, 12, 2, 12), null) == null,
                    "beside the hold a bot may break");
        } finally {
            call(gm, "bot.remove", params("{\"name\":\"GmTestG13\"}"));
            gm.consistency().testHolds(false, held);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * VISION S3 ("the mod settles conflicts … orders what overlaps"), for one player's inventory: Alex's request clears
     * Bob's diamonds while Bob's own request gives him five, both sent at once by two workers. Both run, one after the
     * other on the server thread, and Bob's inventory is the end state of the order they ran in, read from what the clear
     * removed (it ran first: one, Bob keeps five; it ran last: six, Bob has none). Not pinned, because the mod does not do
     * it yet: an inventory is not in the global lane or a hold, so the earlier requester's result does not name the later
     * change the way a global setting's does ({@link #dayAgainstNightEachLearnsTheTrueEndState}).
     */
    @GameTest(template = "floor", batch = "gm_consistency_one_player", timeoutTicks = 400)
    public static void twoRequestsOnOnePlayerAreOrdered(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cons-clearer", UUID.randomUUID()), bob = player(h, "cons-holder", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        bob.getInventory().add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
        String ta = ticket(h, gm, alex, "take bob's diamonds"), tb = ticket(h, gm, bob, "give me five diamonds");
        var clear = new CompletableFuture<JsonElement>();
        var give = new CompletableFuture<JsonElement>();
        // As two workers over the bridge: both queued at once from another thread, in either order.
        CompletableFuture.runAsync(() -> {
            call(gm, "command", params("{\"commands\":[\"clear cons-holder minecraft:diamond\"],\"for\":\"%s\"}", ta)).whenComplete((v, e) -> {
                if (e != null) clear.completeExceptionally(e);
                else clear.complete(v);
            });
            call(gm, "command", params("{\"commands\":[\"give @s minecraft:diamond 5\"],\"for\":\"%s\"}", tb)).whenComplete((v, e) -> {
                if (e != null) give.completeExceptionally(e);
                else give.complete(v);
            });
        });
        h.startSequence()
                .thenWaitUntil(() -> check(clear.isDone() && give.isDone(), "both answer"))
                .thenExecute(() -> {
                    try {
                        check(!clear.isCompletedExceptionally() && !give.isCompletedExceptionally(), "both ran: " + clear + " " + give);
                        JsonObject c = clear.join().getAsJsonArray().get(0).getAsJsonObject();
                        JsonObject g = give.join().getAsJsonArray().get(0).getAsJsonObject();
                        check(c.get("ok").getAsBoolean() && g.get("ok").getAsBoolean(), "both ok: " + c + " " + g);
                        int removed = c.get("result").getAsInt();
                        int left = bob.getInventory().countItem(net.minecraft.world.item.Items.DIAMOND);
                        check(removed == 1 && left == 5 || removed == 6 && left == 0,
                                "Bob's diamonds are the end state of the order they ran in: the clear removed " + removed + ", Bob has " + left);
                    } finally {
                        gm.policies().set(before);
                        h.getLevel().getServer().getPlayerList().remove(alex);
                        h.getLevel().getServer().getPlayerList().remove(bob);
                    }
                })
                .thenSucceed();
    }
}
