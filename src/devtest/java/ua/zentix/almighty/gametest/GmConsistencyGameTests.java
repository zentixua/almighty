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
     * it instead. The recent changes view shows Bob where Alex's work is without Alex's words, and Bob's own with mine.
     * Every change then undoes cleanly: no conflicts, the ground bare again.
     */
    @GameTest(template = "floor", batch = "gm_consistency_build", timeoutTicks = 3000, skyAccess = true)
    public static void overlappingBuildsOfTwoRequestersNeverOverwrite(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        gm.consistency().holdSeconds(60);
        ServerPlayer alex = player(h, "cons-alex", UUID.randomUUID()), bob = player(h, "cons-bob", UUID.randomUUID());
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
                    JsonArray seen = call(gm, "changes", params("{\"for\":\"%s\",\"seconds\":600}", tb)).join().getAsJsonArray();
                    JsonObject alexs = null;
                    long[] ids = new long[3];
                    int n = 0;
                    for (JsonElement e : seen) {
                        JsonObject c = e.getAsJsonObject();
                        if (!c.has("id") || !c.get("method").getAsString().equals("build")) continue;
                        if (c.has("player") && c.get("player").getAsString().equals("cons-alex") && c.has("where") && alexs == null) {
                            alexs = c;
                        }
                        if (n < 3) ids[n++] = c.get("id").getAsLong();
                    }
                    check(n == 3, "three builds in the view: " + seen);
                    check(alexs != null && !alexs.has("summary") && !alexs.has("mine"), "Bob sees where Alex's work is, not Alex's words: " + alexs);
                    JsonArray mine = call(gm, "changes", params("{\"for\":\"%s\",\"mine\":true}", tb)).join().getAsJsonArray();
                    check(!mine.isEmpty(), "Bob's own: " + mine);
                    for (JsonElement e : mine) {
                        check(e.getAsJsonObject().get("requester").getAsString().equals(bob.getUUID().toString())
                                && e.getAsJsonObject().get("mine").getAsBoolean(), "mine keeps Bob's own: " + e);
                    }
                    JsonArray alexMine = call(gm, "changes", params("{\"for\":\"%s\",\"mine\":true}", ta)).join().getAsJsonArray();
                    check(alexMine.get(alexMine.size() - 1).getAsJsonObject().get("summary").getAsString().equals("a small oak house"),
                            "Alex sees his own words: " + alexMine);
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
                    gm.consistency().holdSeconds(0);
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    h.getLevel().getServer().getPlayerList().remove(bob);
                })
                .thenSucceed();
    }

    /**
     * Day against night at once (E3 day_night): Alex asks for day, Bob for night 0 ms later. Alex's result, after the
     * settle, says night holds and that Bob's request set it; the feed's global event names the day it overrides;
     * Alex's receipt goes with the true end state (told); Bob's own result names no later change.
     */
    @GameTest(template = "floor", batch = "gm_consistency_day_night", timeoutTicks = 6000, skyAccess = true)
    public static void dayAgainstNightEachLearnsTheTrueEndState(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        gm.consistency().holdSeconds(60);
        ServerPlayer alex = player(h, "cons-day", UUID.randomUUID()), bob = player(h, "cons-night", UUID.randomUUID());
        gm.policies().set(owners(alex.getUUID(), bob.getUUID()));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String ta = ticket(h, gm, alex, "make it day"), tb = ticket(h, gm, bob, "make it night");
        long feedAt = gm.feed().read(0, 4096, 0).get("next").getAsLong();
        int sent = gm.receiptsSent();
        // As two workers over the bridge: from another thread (the settle applies), day queued first, night right after.
        var day = new CompletableFuture<JsonElement>();
        var night = new CompletableFuture<JsonElement>();
        CompletableFuture.runAsync(() -> {
            call(gm, "command", params("{\"commands\":[\"time set day\"],\"for\":\"%s\"}", ta)).whenComplete((v, e) -> {
                if (e != null) day.completeExceptionally(e);
                else day.complete(v);
            });
            call(gm, "command", params("{\"commands\":[\"time set midnight\"],\"for\":\"%s\"}", tb)).whenComplete((v, e) -> {
                if (e != null) night.completeExceptionally(e);
                else night.complete(v);
            });
        });
        h.startSequence()
                .thenWaitUntil(() -> check(day.isDone() && night.isDone(), "both answer after the settle"))
                .thenExecute(() -> {
                    check(!day.isCompletedExceptionally() && !night.isCompletedExceptionally(), "both ran: " + day + " " + night);
                    JsonObject g = day.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    check(g != null && g.get("kind").getAsString().equals("time"), "Alex's result is a global change: " + day.join());
                    check(g.getAsJsonObject("state").get("phase").getAsString().equals("night"), "the state now is night: " + g);
                    check(g.has("then") && g.getAsJsonObject("then").get("player").getAsString().equals("cons-night")
                            && g.getAsJsonObject("then").get("command").getAsString().equals("time set midnight"), "Bob's later change named: " + g);
                    JsonObject gb = night.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global");
                    check(!gb.has("then") && gb.getAsJsonObject("state").get("phase").getAsString().equals("night"), "Bob's holds: " + gb);
                    check(gb.get("lane").getAsLong() > g.get("lane").getAsLong(), "the lane numbers them in the order they ran");
                    boolean overrides = false;
                    JsonArray events;
                    try {
                        events = gm.feed().read(feedAt, 100, 0).getAsJsonArray("events");
                    } catch (InterruptedException ex) {
                        throw new GameTestAssertException("feed: " + ex);
                    }
                    for (JsonElement e : events) {
                        JsonObject o = e.getAsJsonObject();
                        if (o.get("type").getAsString().equals("global") && o.has("overrides")
                                && o.getAsJsonArray("overrides").get(0).getAsJsonObject().get("player").getAsString().equals("cons-day")) {
                            overrides = true;
                        }
                    }
                    check(overrides, "the feed shows night overriding Alex's day");
                    // The recent changes view lists both, newest first.
                    JsonArray seen = call(gm, "changes", params("{\"seconds\":600}")).join().getAsJsonArray();
                    check(seen.get(0).getAsJsonObject().get("global").getAsString().equals("time")
                            && seen.get(0).getAsJsonObject().get("command").getAsString().equals("time set midnight"), "changes: " + seen);
                    // The agents reply: the receipts go, Alex's with what holds now.
                    call(gm, "say", params("{\"text\":\"done\",\"to\":[\"cons-day\"],\"for\":\"%s\"}", ta));
                    call(gm, "say", params("{\"text\":\"done\",\"to\":[\"cons-night\"],\"for\":\"%s\"}", tb));
                })
                .thenWaitUntil(() -> check(gm.receiptsSent() >= sent + 2, "both receipts go: sent " + (gm.receiptsSent() - sent)
                        + ", waiting " + gm.receipts().waiting(ta) + "/" + gm.receipts().waiting(tb)))
                .thenExecute(() -> {
                    long lane = day.join().getAsJsonArray().get(0).getAsJsonObject().getAsJsonObject("global").get("lane").getAsLong();
                    GlobalLane.Entry e = gm.consistency().lane().get(lane);
                    check(e.told && e.overriddenBy != null && "cons-night".equals(e.overriddenBy.player), "Alex is told what holds now");
                    gm.policies().set(before);
                    gm.consistency().holdSeconds(0);
                    h.getLevel().getServer().getPlayerList().remove(alex);
                    h.getLevel().getServer().getPlayerList().remove(bob);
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
        gm.consistency().holdSeconds(60);
        ServerPlayer owner = player(h, "cons-owner", UUID.randomUUID());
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
                    gm.consistency().holdSeconds(0);
                    h.getLevel().getServer().getPlayerList().remove(owner);
                })
                .thenSucceed();
    }
}
