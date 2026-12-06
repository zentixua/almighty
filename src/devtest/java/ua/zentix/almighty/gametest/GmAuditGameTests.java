package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * The red button and the audit (plan step 4): a paused agent may only read, its jobs freeze in the queue until
 * resumed, other agents go on; every call with effects and every refusal lands in the audit with its agent.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmAuditGameTests {
    private GmAuditGameTests() {}

    // Its own agent name: 26.x runs batches side by side, and the audit window and the pause are server-wide.
    private static final Agents AGENTS = Agents.of(Map.of("audit-builder", "b".repeat(32), "gm", "g".repeat(32), "audit-stopper", "s".repeat(32)));
    private static final Caller STOPPER = new Caller(AGENTS.get("audit-stopper"), "test");
    private static final Caller BUILDER = new Caller(AGENTS.get("audit-builder"), "test");
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller c, String method, JsonObject p) throws RpcException {
        return gm.dispatch().invoke(c, method, p);
    }

    @GameTest(template = "floor", batch = "gm_audit", timeoutTicks = 400)
    public static void pauseFreezesOneAgent(GameTestHelper h) throws RpcException {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        // Not joined: its wait completes off the server thread (joining here would deadlock the tick).
        as(gm, BUILDER, "build", params(
                "{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:gold_block\"}],\"wait\":0}", at.getX(), at.getY(), at.getZ()));
        long job = 0;
        for (JsonElement j : gm.jobs().describe()) job = Math.max(job, j.getAsJsonObject().get("id").getAsLong());
        check(gm.jobs().get(job).agent().equals("audit-builder"), "job agent: " + gm.jobs().get(job).agent());
        gm.pause("audit-builder");
        try {
            try {
                as(gm, BUILDER, "command", params("{\"commands\":[\"say hi\"]}"));
                throw new GameTestAssertException("a paused agent ran a command");
            } catch (RpcException e) {
                check(e.status() == 423, "paused: " + e.status());
            }
            as(gm, BUILDER, "status", new JsonObject()).join();
            // A view runs as a job too, but has no effects: a paused agent can still look.
            as(gm, BUILDER, "map", params("{\"center\":[%d,%d],\"size\":16,\"wait\":0}", at.getX(), at.getZ()));
            as(gm, GM, "command", params("{\"commands\":[\"say still here\"]}")).join();
            // This agent's own lines: the audit window is server-wide, and other tests' refused reads are audited too.
            var audit = gm.audit().recent(20, e -> e.has("agent") && e.get("agent").getAsString().equals("audit-builder")).toString();
            check(audit.contains("\"outcome\":\"paused\""), "refusal audited: " + audit);
            check(!audit.contains("\"method\":\"status\""), "a successful read is not audited: " + audit);
        } catch (RuntimeException | RpcException e) {
            // A failed check or call must not leave the agent paused: its build would wait for the rest of the run, holding
            // the job queue's first turn and its chunks (other tests then see jobs that never slice, GM tickets left).
            gm.pause().resume("audit-builder");
            throw e;
        }
        long id = job;
        h.runAfterDelay(20, () -> {
            boolean frozen, looked = false;
            try {
                frozen = !gm.jobs().get(id).state().finished() && h.getLevel().getBlockState(at).isAir();
                for (JsonElement j : gm.jobs().describe()) {
                    JsonObject o = j.getAsJsonObject();
                    if (o.get("agent").getAsString().equals("audit-builder") && !o.get("kind").getAsString().equals("build")) {
                        looked = !o.get("state").getAsString().equals("queued") && !o.get("state").getAsString().equals("waiting");
                    }
                }
            } finally {
                // Resume first, whatever happens: the agent must not stay paused for the batches after this one.
                gm.pause().resume("audit-builder");
            }
            check(frozen, "frozen while paused");
            check(looked, "the paused agent's view ran: " + gm.jobs().describe());
            h.succeedWhen(() -> {
                check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK),
                        String.format(Locale.ROOT, "resumed build not done: %s", gm.jobs().get(id).state()));
                // The build's audit line is written when its call returns (after its wait, off the server thread).
                String log = gm.audit().recent(50, e -> true).toString();
                check(log.contains("\"agent\":\"audit-builder\",\"address\":\"test\",\"method\":\"build\"") && log.contains("\"job\":" + id),
                        "build audited with its job: " + log);
            });
        });
    }

    /**
     * Hard rule 2 (E0.8): the owner can always undo, a pause of all included. The owner's undo (`/almighty undo`, the
     * console: an internal caller) is not an agent's, so its revert job runs while every agent is paused. The pause of all
     * lasts within this one call on the server thread (the job queue ticked here by hand), so batches running side by
     * side (26.x) never see it; `/almighty undo` itself reads the change off the server thread, so the test calls the
     * revert it starts.
     */
    @GameTest(template = "floor", batch = "gm_audit_owner_undo", timeoutTicks = 100)
    public static void ownersUndoRunsDuringPauseOfAll(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:diamond_block\"]}", at.getX(), at.getY(), at.getZ()))
                .get(1, java.util.concurrent.TimeUnit.SECONDS);
        check(h.getLevel().getBlockState(at).is(Blocks.DIAMOND_BLOCK), "placed");
        JsonObject newest = gm.journal().list(1).get(0).getAsJsonObject();
        long change = newest.get("method").getAsString().equals("command") ? newest.get("id").getAsLong() : -1;
        check(change > 0, "the command's change: " + gm.journal().list(5));
        java.util.Set<String> kept = gm.pause().agents();
        gm.pause().pause(null);
        try {
            gm.undo().revert(change, null, new JsonObject(), 0);
            for (int i = 0; i < 200 && !h.getLevel().getBlockState(at).isAir(); i++) gm.jobs().tick(5_000_000L);
            check(h.getLevel().getBlockState(at).isAir(), "the owner's undo froze during a pause of all: " + gm.jobs().describe());
        } finally {
            GmGameTests.endPauseOfAll(gm, kept);
        }
        h.succeed();
    }

    /**
     * Hard rule 2 (E0.9): `/almighty stop <agent>` ends what that agent does now, through the scope stop of its root.
     * Its build running across ticks is cancelled and its change closes, so `/almighty undo` reverts what it wrote; its
     * rule is removed; its bot leaves and so its program ends. One agent is stopped, not every agent: batches running
     * side by side (26.x) go on.
     */
    @GameTest(template = "floor", batch = "gm_audit_stop", timeoutTicks = 400)
    public static void stopEndsJobsRulesAndBots(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Object clock = Ticks.testClock(400);
        BlockPos from = h.absolutePos(new BlockPos(2, 2, 2)), to = h.absolutePos(new BlockPos(13, 3, 13));
        for (int cx = (Math.min(from.getX(), to.getX()) >> 4) - 1; cx <= (Math.max(from.getX(), to.getX()) >> 4) + 1; cx++)
            for (int cz = (Math.min(from.getZ(), to.getZ()) >> 4) - 1; cz <= (Math.max(from.getZ(), to.getZ()) >> 4) + 1; cz++)
                h.getLevel().getChunk(cx, cz);
        BlockPos botAt = h.absolutePos(new BlockPos(15, 2, 15));
        String bot = "GmStopBot";
        java.util.function.Supplier<Integer> stone = () -> {
            int n = 0;
            for (BlockPos p : BlockPos.betweenClosed(from, to)) if (h.getLevel().getBlockState(p).is(Blocks.STONE)) n++;
            return n;
        };
        CompletableFuture<JsonElement> program;
        long job = 0;
        try {
            GmGameTests.now(as(gm, STOPPER, "bot.spawn", params("{\"name\":\"%s\",\"pos\":[%d.5,%d,%d.5]}", bot, botAt.getX(), botAt.getY(), botAt.getZ())));
            program = as(gm, STOPPER, "bot.act", params("{\"name\":\"%s\",\"actions\":[{\"wait\":300}],\"wait\":50}", bot));
            as(gm, STOPPER, "rule.add", params("{\"on\":\"%s\",\"name\":\"stop-rule\",\"then\":[" + Gt.EMIT + "]}", Gt.BREAK_EVENT)).get(1, java.util.concurrent.TimeUnit.SECONDS);
            as(gm, STOPPER, "build", params("{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0}",
                    from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ()));
            for (JsonElement j : gm.jobs().describe()) {
                JsonObject o = j.getAsJsonObject();
                if (o.get("agent").getAsString().equals("audit-stopper") && o.get("kind").getAsString().equals("build")) job = Math.max(job, o.get("id").getAsLong());
            }
            check(job > 0, "the build's job: " + gm.jobs().describe());
        } catch (Exception | Error e) {
            Ticks.releaseTestClock(clock);
            gm.stop("audit-stopper");
            gm.pause().resume("audit-stopper");
            throw e;
        }
        long id = job;
        long[] change = {-1};
        h.startSequence()
                .thenWaitUntil(() -> check(stone.get() > 0, "the build has not started"))
                .thenExecute(() -> {
                    JsonObject r;
                    try {
                        check(!gm.jobs().get(id).state().finished() && stone.get() < 288, "the build finished before the stop: " + gm.jobs().get(id).describe());
                        // The running job names its change (the journal list is server-wide: other batches add to it).
                        JsonObject running = gm.jobs().get(id).describe();
                        if (running.has("change")) change[0] = running.get("change").getAsLong();
                        r = gm.stop("audit-stopper");
                    } finally {
                        Ticks.releaseTestClock(clock);
                    }
                    check(gm.jobs().get(id).state().finished(), "the build still runs after the stop: " + gm.jobs().get(id).describe());
                    JsonObject removed = r.getAsJsonObject("removed");
                    check(removed.has("job") && removed.has("rule") && removed.get("rule").toString().contains("stop-rule")
                            && removed.has("bot") && removed.get("bot").toString().contains(bot), "stop: " + r);
                    boolean listed = false;
                    for (JsonElement e : gm.rules().describe()) {
                        JsonObject o = e.getAsJsonObject();
                        listed |= o.has("name") && o.get("name").getAsString().equals("stop-rule");
                    }
                    check(!listed, "the agent's rule is gone");
                    JsonObject meta = change[0] > 0 ? gm.journal().describe(change[0]) : null;
                    check(meta != null && !meta.has("open"), "the cancelled build's change is still open: " + meta);
                    check(change[0] > 0, "the build's change: " + gm.journal().list(5));
                    ua.zentix.almighty.command.UndoCommands.undo(h.getLevel().getServer().createCommandSourceStack(), (int) change[0], "en_us");
                })
                .thenWaitUntil(() -> {
                    check(program.isDone(), "the bot's program still runs");
                    check(stone.get() == 0, "not reverted yet: " + stone.get());
                    check(gm.journal().describe(change[0]).has("undone_by"), "marked undone");
                })
                .thenExecute(() -> {
                    JsonObject p = program.join().getAsJsonObject();
                    check(!p.get("state").getAsString().equals("done"), "the bot's program ran to its end: " + p);
                    try {
                        as(gm, STOPPER, "command", params("{\"commands\":[\"say hi\"]}"));
                        throw new GameTestAssertException("a stopped agent ran a command");
                    } catch (RpcException e) {
                        check(e.status() == 423, "stopped means paused: " + e.status());
                    }
                    gm.pause().resume("audit-stopper");
                    check(!gm.pause().paused("audit-stopper"), "resume lifts the pause");
                    if (gm.bots().find(bot) != null) GmGameTests.call(h, "bot.remove", params("{\"name\":\"%s\"}", bot));
                })
                .thenSucceed();
    }

    /**
     * G61, principle 2 (the owner can always stop the GM): a verified owner from policy.toml who is not an operator
     * pauses and resumes an agent from the game; a player who is no owner cannot.
     */
    @GameTest(template = "floor", batch = "gm_audit_owner_stop", timeoutTicks = 100)
    public static void aPolicyOwnerStopsTheGmWithoutOp(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        java.util.UUID ownerId = java.util.UUID.randomUUID();
        net.minecraft.server.level.ServerPlayer owner = GmGameTests.player(h, "g61-owner", ownerId);
        net.minecraft.server.level.ServerPlayer guest = GmGameTests.player(h, "g61-guest", java.util.UUID.randomUUID());
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        String agent = "audit-g61";
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            var commands = h.getLevel().getServer().getCommands();
            commands.performPrefixedCommand(guest.createCommandSourceStack(), "almighty pause " + agent);
            check(!gm.pause().paused(agent), "a player who is no owner cannot pause the GM");
            commands.performPrefixedCommand(owner.createCommandSourceStack(), "almighty pause " + agent);
            check(gm.pause().paused(agent), "the policy owner paused it without op");
            commands.performPrefixedCommand(owner.createCommandSourceStack(), "almighty resume " + agent);
            check(!gm.pause().paused(agent), "and resumed it");
        } finally {
            gm.pause().resume(agent);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(owner);
            h.getLevel().getServer().getPlayerList().remove(guest);
        }
        h.succeed();
    }
}
