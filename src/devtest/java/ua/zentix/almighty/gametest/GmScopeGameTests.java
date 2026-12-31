package ua.zentix.almighty.gametest;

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
import ua.zentix.almighty.work.Job;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.loadNow;
import static ua.zentix.almighty.gametest.GmDecideGameTests.ticket;
import static ua.zentix.almighty.gametest.GmGameTests.at;

/**
 * The ownership tree (the scope tool's description): a stop removes the subtree's rule, job, bot and
 * area in one tick and leaves a sibling's; a call already in flight in a stopped scope places nothing; a pause freezes a
 * rule and a job until resume; a scope's undo reverts only its own changes; a person's {@code /gm stop} stops the
 * scopes that serve them and no one else's. Each test acts as its own agent: an agent's current scope is
 * server-wide.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmScopeGameTests {
    private GmScopeGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("scope-a", "a".repeat(32), "scope-f", "f".repeat(32), "scope-p", "p".repeat(32),
            "scope-u", "u".repeat(32), "scope-i", "i".repeat(32), "gm", "g".repeat(32)));

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller c, String method, String json, Object... args) {
        try {
            return gm.dispatch().invoke(c, method, params(json, args));
        } catch (RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    private static JsonObject now(CompletableFuture<JsonElement> f) {
        return GmGameTests.now(f).getAsJsonObject();
    }

    /** The newest build job of {@code agent}. */
    private static Job lastBuild(GmServer gm, String agent) {
        return gm.jobs().active().stream().filter(j -> j.agent().equals(agent) && j.kind().equals("build")).reduce((x, y) -> y).orElseThrow();
    }

    private static JsonObject rule(GmServer gm, String name) {
        for (JsonElement e : gm.rules().describe()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("name") && o.get("name").getAsString().equals(name)) return o;
        }
        return null;
    }

    /** One gold block at (x, 2, 2), built in the given scope. */
    private static String setBlock(GameTestHelper h, int x, String scope) {
        return String.format(java.util.Locale.ROOT, "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0,\"scope\":\"%s\"}",
                at(h, x, 2, 2), scope);
    }

    /** A 32×8×32 fill (8192 positions): it runs over several ticks. */
    private static String fill(GameTestHelper h, int x, int z, String extra) {
        return String.format(java.util.Locale.ROOT, "{\"ops\":[{\"op\":\"fill\",\"from\":%s,\"to\":%s,\"block\":\"minecraft:stone\"}],\"wait\":0%s}",
                at(h, x, 2, z), at(h, x + 31, 9, z + 31), extra);
    }

    /**
     * "stop is the hard off: ... its rules, jobs, bots, bot programs, areas, buttons and minds are removed in the same
     * tick": everything of war (and war/battle below it) goes before the next tick; peace, a sibling, keeps its own.
     */
    @GameTest(template = "floor", batch = "gm_scope_stop", timeoutTicks = 200)
    public static void stopRemovesTheSubtreeInOneTick(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller a = new Caller(AGENTS.get("scope-a"), "test");
        loadNow(h, 0, 0, 40, 40);
        BlockPos botAt = h.absolutePos(new BlockPos(3, 2, 3));
        BlockPos area = h.absolutePos(new BlockPos(1, 0, 1));
        now(as(gm, a, "scope.open", "{\"name\":\"war/battle\"}"));
        String peaceRule = "scope-peace-rule", battleRule = "scope-battle-rule";
        long battleArea = 0, peaceArea = 0;
        try {
            now(as(gm, a, "rule.add", "{\"on\":\"%s\",\"name\":\"%s\",\"then\":[" + Gt.EMIT + "]}", Gt.BREAK_EVENT, battleRule));
            as(gm, a, "build", fill(h, 8, 8, ""));
            Job battleJob = lastBuild(gm, "scope-a");
            check("agent:scope-a/war/battle".equals(battleJob.scope()), "the job joined the current scope: " + battleJob.describe());
            now(as(gm, a, "bot.spawn", "{\"name\":\"ScopeBotA\",\"pos\":[%d.5,%d,%d.5]}", botAt.getX(), botAt.getY(), botAt.getZ()));
            battleArea = now(as(gm, a, "area.prepare", "{\"from\":[%d,%d],\"to\":[%d,%d]}", area.getX(), area.getZ(), area.getX(), area.getZ()))
                    .get("id").getAsLong();
            now(as(gm, a, "scope.open", "{\"name\":\"peace\"}"));
            now(as(gm, a, "rule.add", "{\"on\":\"%s\",\"name\":\"%s\",\"then\":[" + Gt.EMIT + "]}", Gt.BREAK_EVENT, peaceRule));
            peaceArea = now(as(gm, a, "area.prepare", "{\"from\":[%d,%d],\"to\":[%d,%d]}", area.getX(), area.getZ(), area.getX(), area.getZ()))
                    .get("id").getAsLong();
            JsonObject list = now(as(gm, a, "scopes", "{}"));
            check(list.toString().contains("ScopeBotA") && list.toString().contains(battleRule), "the list names what runs: " + list);

            JsonObject r = now(as(gm, a, "scope.stop", "{\"name\":\"war\"}"));
            // The same tick: nothing ticked since the stop.
            check(rule(gm, battleRule) == null, "the battle's rule is gone: " + r);
            check(battleJob.state() == Job.State.CANCELLED, "the battle's job is cancelled: " + battleJob.describe());
            check(gm.bots().find("ScopeBotA") == null, "the battle's bot left");
            check(gm.areas().get(battleArea) == null, "the battle's area is released");
            check(rule(gm, peaceRule) != null && gm.areas().get(peaceArea) != null, "peace keeps its rule and area");
            check(!gm.scopes().fenced(a) && gm.scopes().current(a).equals("agent:scope-a/peace"), "the stopper goes on where it acts");
        } finally {
            if (gm.bots().find("ScopeBotA") != null) GmGameTests.call(h, "bot.remove", params("{\"name\":\"ScopeBotA\"}"));
            for (String name : List.of(peaceRule, battleRule)) if (rule(gm, name) != null) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", name));
            if (peaceArea > 0 && gm.areas().get(peaceArea) != null) gm.areas().get(peaceArea).release();
            gm.cancelJobs("scope-a", false);
        }
        h.succeed();
    }

    /**
     * The fence reaches calls already in flight: a build parsed on a bridge thread before the stop, whose world call
     * reaches the server thread after it, is refused 409 stopped and places nothing.
     */
    @GameTest(template = "floor", batch = "gm_scope_inflight", timeoutTicks = 200)
    public static void aBuildInFlightAfterTheStopPlacesNothing(GameTestHelper h) throws InterruptedException {
        GmServer gm = gm(h);
        Caller f = new Caller(AGENTS.get("scope-f"), "test");
        loadNow(h, 0, 0, 4, 4);
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        now(as(gm, f, "scope.open", "{\"name\":\"raid\"}"));
        AtomicReference<CompletableFuture<JsonElement>> call = new AtomicReference<>();
        // A bridge thread: the call parses there and queues its world call for the server thread, busy with this test.
        Thread bridge = new Thread(() -> call.set(as(gm, f, "build", "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0}",
                at(h, 2, 2, 2))));
        bridge.start();
        bridge.join(10_000);
        check(call.get() != null && !call.get().isDone(), "the build waits for the server thread");
        now(as(gm, f, "scope.stop", "{\"name\":\"raid\"}"));
        h.startSequence()
                .thenWaitUntil(() -> check(call.get().isDone(), "the queued call has not run yet"))
                .thenExecute(() -> {
                    Throwable cause = null;
                    try {
                        call.get().join();
                    } catch (CompletionException e) {
                        cause = e.getCause();
                    }
                    check(cause instanceof RpcException r && r.status() == 409 && r.code().equals("stopped"), "refused as stopped: " + cause);
                    check(!h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "nothing placed");
                })
                .thenSucceed();
    }

    /**
     * A call's own {@code scope} (a mind's host sets it per subagent) is where it acts. Two concurrent builds
     * in w/a and w/b each carry their own scope, a rule and a script job started in a join a, the script's own
     * {@code gm.call}s act in a too, and the principal's current scope never moves. {@code scope stop} of a cancels a's
     * build and removes a's rules in that tick while b's build runs on; a's later calls with effects are refused 409.
     * In-process (scripts are the owner's here), with per-call scopes only, so the server-wide current scope of
     * {@code agent:internal} is never touched. Not here: a confirmed call acting in its scope again (its stored
     * parameters keep {@code scope}; Confirmations).
     */
    @GameTest(template = "floor", batch = "gm_scope_percall", timeoutTicks = 10000)
    public static void eachCallActsInItsOwnScope(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller w = Caller.INTERNAL;
        String a = "agent:internal/scope-w/a", b = "agent:internal/scope-w/b";
        String before = gm.scopes().current(w);
        String ruleA = "scope-w-rule-a", ruleScript = "scope-w-script";
        AtomicReference<Job> script = new AtomicReference<>();
        Job[] builds = new Job[2];
        Runnable cleanUp = () -> {
            for (String name : List.of(ruleA, ruleScript)) if (rule(gm, name) != null) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", name));
            for (Job j : builds) if (j != null && !j.state().finished()) GmGameTests.call(h, "cancel", params("{\"id\":%d}", j.id()));
        };
        try {
            loadNow(h, 0, 0, 4, 4);
            now(as(gm, w, "rule.add", "{\"on\":\"tick:72000\",\"name\":\"%s\",\"then\":[" + Gt.EMIT + "],\"scope\":\"%s\"}", ruleA, a));
            builds[1] = gm.jobs().get(now(as(gm, w, "build", setBlock(h, 3, b))).get("id").getAsLong());
            check(b.equals(builds[1].scope()), "b's build acts in b: " + builds[1].describe());
            JsonObject r = rule(gm, ruleA);
            check(r != null && r.get("scope").getAsString().equals(a), "a's rule joined a: " + r);
            long id = now(as(gm, w, "script", "{\"code\":\"gm.call('rule.add', [on: 'tick:72000', name: '%s', then: [[say: [[to: 'out/gm-test', text: 'fired']]]]])\",\"wait\":0,\"scope\":\"%s\"}",
                    ruleScript, a)).get("id").getAsLong();
            script.set(gm.jobs().get(id));
            check(gm.scopes().current(w).equals(before), "per-call scopes never move the current scope");
            JsonObject listed = now(as(gm, w, "scopes", "{\"scope\":\"%s\",\"name\":\"%s\"}", b, b));
            check(b.equals(listed.get("current").getAsString()), "scopes reports the call's own scope: " + listed.get("current"));
        } catch (RuntimeException e) {
            cleanUp.run();
            throw e;
        }
        // Also when the script never ends: its rule would fire into later tests.
        h.runAtTickTime(9990, cleanUp);
        h.startSequence()
                // The script runs on a thread of its own, in real time.
                .thenWaitUntil(() -> GmGameTests.inRealTime(script.get().state() == Job.State.DONE && rule(gm, ruleScript) != null,
                        "the script ran: " + script.get().describe()))
                .thenExecute(() -> {
                    try {
                        check(rule(gm, ruleScript).get("scope").getAsString().equals(a), "the script's own gm.call acted in a: " + rule(gm, ruleScript));
                        // a is paused first, so its build is surely unfinished at the stop (no timing: a GameTest tick is not 50 ms).
                        now(as(gm, w, "scope.pause", "{\"name\":\"%s\"}", a));
                        builds[0] = gm.jobs().get(now(as(gm, w, "build", setBlock(h, 1, a))).get("id").getAsLong());
                        check(a.equals(builds[0].scope()), "a's build acts in a: " + builds[0].describe());
                        check(!builds[0].state().finished(), "a's paused build waits: " + builds[0].describe());
                        now(as(gm, w, "scope.stop", "{\"name\":\"%s\"}", a));
                        check(builds[0].state() == Job.State.CANCELLED, "a's build is cancelled in the stop's tick: " + builds[0].describe());
                        check(rule(gm, ruleA) == null && rule(gm, ruleScript) == null, "a's rules are gone");
                        check(builds[1].state() != Job.State.CANCELLED, "b's build is not touched: " + builds[1].describe());
                        try {
                            gm.dispatch().invoke(w, "build", params(fill(h, 8, 8, ",\"scope\":\"" + a + "\"")));
                            throw new GameTestAssertException("a call with effects in the stopped scope ran");
                        } catch (RpcException e) {
                            check(e.status() == 409 && e.code().equals("stopped"), "refused as stopped: " + e.getMessage());
                        }
                    } finally {
                        cleanUp.run();
                    }
                })
                .thenSucceed();
    }

    /** "pause freezes the scope's rules, jobs, ...; resume continues": a rule skips its fires and a build waits. */
    @GameTest(template = "floor", batch = "gm_scope_pause", timeoutTicks = 400)
    public static void pauseFreezesARuleAndAJobUntilResume(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller p = new Caller(AGENTS.get("scope-p"), "test");
        loadNow(h, 0, 0, 4, 4);
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        String name = "scope-pause-rule";
        now(as(gm, p, "scope.open", "{\"name\":\"game\"}"));
        now(as(gm, p, "rule.add", "{\"on\":\"%s\",\"name\":\"%s\",\"then\":[" + Gt.EMIT + "]}", Gt.JOIN_EVENT, name));
        now(as(gm, p, "scope.pause", "{\"name\":\"game\"}"));
        as(gm, p, "build", "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0}", at(h, 2, 2, 2));
        Job job = lastBuild(gm, "scope-p");
        long fired = rule(gm, name).get("fired").getAsLong();
        List<net.minecraft.world.entity.Entity> pigs = new java.util.ArrayList<>();
        pigs.add(h.spawn(Gt.PIG, 3, 2, 3));
        long[] before = {0};
        // The rule fires on every entity's arrival server-wide: removed when a step below fails too, or it would fire into
        // the changes of tests that run later (#682: GmUndoGameTests.dressedSummonStays). A timeout of the build's wait
        // has no hook here and still leaves it.
        Runnable cleanUp = () -> {
            GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", name));
            pigs.forEach(net.minecraft.world.entity.Entity::discard);
        };
        h.startSequence()
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        check(!job.state().finished() && !h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "the build waits: " + job.describe());
                        check(rule(gm, name).get("fired").getAsLong() == fired, "the paused rule skipped the pig's arrival");
                        before[0] = fired;
                        now(as(gm, p, "scope.resume", "{\"name\":\"game\"}"));
                        pigs.add(h.spawn(Gt.PIG, 4, 2, 3));
                    } catch (RuntimeException e) {
                        cleanUp.run();
                        throw e;
                    }
                })
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "the build continued after resume"))
                .thenExecute(() -> {
                    try {
                        check(rule(gm, name).get("fired").getAsLong() > before[0], "the rule fires again");
                    } finally {
                        cleanUp.run();
                    }
                })
                .thenSucceed();
    }

    /** The refusal of a call made for {@code ticket}'s player, or null when it ran. */
    private static RpcException refusal(GmServer gm, Caller c, String method, String scope, String ticket) {
        try {
            GmGameTests.now(gm.dispatch().invoke(c, method, params("{\"name\":\"%s\",\"for\":\"%s\"}", scope, ticket)));
            return null;
        } catch (RpcException e) {
            return e;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
    }

    /**
     * #755: whose a scope is, by the rule of cancel, undo and bot.remove: in one agent's tree nobody has another person's
     * work stopped, paused or resumed without {@code undo.any}; who a game was opened for stops all of it, others' part
     * included. {@code scope undo} asks it of each change.
     */
    @GameTest(template = "floor", batch = "gm_scope_whose", timeoutTicks = 10000)
    public static void aScopeIsStoppedByWhomItServes(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller c = new Caller(AGENTS.get("gm"), "test");
        ServerPlayer ann = player(h, "ws-ann", UUID.randomUUID()), bob = player(h, "ws-bob", UUID.randomUUID());
        BlockPos block = h.absolutePos(new BlockPos(2, 2, 2));
        loadNow(h, 0, 0, 6, 6);
        boolean[] over = {false};
        Runnable end = () -> {
            if (!over[0]) whoseOver(h, gm, before, ann, bob);
            over[0] = true;
        };
        // A wait that times out still cleans up.
        h.runAtTickTime(9990, end);
        String[] tickets = new String[2];
        try {
            GmDecideGameTests.byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"");
            for (String n : List.of("ws-ann", "ws-bob")) GmGameTests.call(h, "role", params("{\"player\":\"%s\",\"role\":\"builder\"}", n)).join();
            String a = tickets[0] = ticket(h, gm, ann, "a rule");
            tickets[1] = ticket(h, gm, bob, "a rule");
            now(as(gm, c, "rule.add", WHOSE_RULE, "ws-hers", a, "ws-task"));
            as(gm, c, "build", "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"for\":\"%s\",\"scope\":\"ws-task\",\"wait\":0}", at(h, 2, 2, 2), a);
        } catch (RuntimeException | Error failed) {
            end.run();
            throw failed;
        }
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(block).is(Blocks.GOLD_BLOCK)
                        && gm.jobs().active().stream().noneMatch(j -> j.scope() != null && j.scope().startsWith("agent:gm/ws-task/")), "built"))
                .thenExecute(() -> {
                    try {
                        whose(gm, c, tickets[0], tickets[1]);
                        undo.set(as(gm, c, "scope.undo", "{\"name\":\"ws-task\",\"for\":\"%s\"}", tickets[1]));
                    } catch (RuntimeException | Error failed) {
                        end.run();
                        throw failed;
                    }
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get() != null && undo.get().isDone(), "undo answered"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    boolean stays = h.getLevel().getBlockState(block).is(Blocks.GOLD_BLOCK);
                    h.getLevel().setBlockAndUpdate(block, Blocks.AIR.defaultBlockState());
                    end.run();
                    check(stays && r.getAsJsonArray("reverted").isEmpty() && r.getAsJsonArray("failed").toString().contains("made for someone else"), "her change stays: " + r);
                })
                .thenSucceed();
    }

    private static final String WHOSE_RULE = "{\"on\":\"tick\",\"every\":1000,\"name\":\"%s\",\"for\":\"%s\",\"scope\":\"%s\","
            + "\"then\":[{\"command\":\"time query daytime\"}]}";

    /** The calls of {@link #aScopeIsStoppedByWhomItServes}: {@code a} is Ann's ticket, {@code b} Bob's. */
    private static void whose(GmServer gm, Caller c, String a, String b) {
        // for-<name>, or by her id where the server's profile cache does not know a mock player.
        String hers = rule(gm, "ws-hers").get("scope").getAsString();
        check(hers.startsWith("agent:gm/ws-task/for-"), "her work sits in her scope: " + rule(gm, "ws-hers"));
        for (String scope : List.of(hers, "ws-task", "agent:gm")) {
            for (String method : List.of("scope.pause", "scope.resume", "scope.stop")) {
                RpcException e = refusal(gm, c, method, scope, b);
                check(e != null && e.status() == 403 && e.details().get("node").getAsString().equals("almighty.undo.any"), method + " " + scope + " for Bob: " + e);
            }
        }
        RpcException none = refusal(gm, c, "scope.stop", "ws-nothing", b);
        check(none != null && none.status() == 404, "no such scope: " + none);
        check(rule(gm, "ws-hers") != null && !gm.scopes().paused(hers), "her rule goes on");
        check(refusal(gm, c, "scope.pause", hers, a) == null && refusal(gm, c, "scope.resume", hers, a) == null
                && refusal(gm, c, "scope.stop", hers, a) == null && rule(gm, "ws-hers") == null, "her own work she stops");
        // A game opened for her, a player's work in it: she ends all of it, the player only their own part.
        now(as(gm, c, "scope.open", "{\"name\":\"ws-game\",\"for\":\"%s\",\"scope\":\"ws-task\"}", a));
        now(as(gm, c, "rule.add", WHOSE_RULE, "ws-game-hers", a, "ws-game"));
        now(as(gm, c, "rule.add", WHOSE_RULE, "ws-game-his", b, "ws-game"));
        RpcException e = refusal(gm, c, "scope.stop", "ws-game", b);
        check(e != null && e.status() == 403, "a player does not end her game: " + e);
        String his = rule(gm, "ws-game-his").get("scope").getAsString();
        check(refusal(gm, c, "scope.pause", his, b) == null && refusal(gm, c, "scope.resume", his, a) == null, "his part is his, and hers as the game's");
        RpcException budget = null;
        try {
            now(gm.dispatch().invoke(c, "scope.open", params("{\"name\":\"ws-game\",\"budget_usd\":1,\"for\":\"%s\",\"scope\":\"ws-task\"}", b)));
        } catch (RpcException x) {
            budget = x;
        } catch (java.util.concurrent.CompletionException x) {
            if (x.getCause() instanceof RpcException r) budget = r;
        }
        check(budget != null && budget.status() == 403, "nor sets its budget: " + budget);
        // Her ticket ran out: the agent that opened the game still pauses it, unasked.
        now(as(gm, c, "scope.pause", "{\"name\":\"ws-game\"}"));
        now(as(gm, c, "scope.resume", "{\"name\":\"ws-game\"}"));
        check(refusal(gm, c, "scope.stop", "ws-game", a) == null && rule(gm, "ws-game-hers") == null && rule(gm, "ws-game-his") == null, "she ends her game, his part included");
    }

    private static void whoseOver(GameTestHelper h, GmServer gm, Policy before, ServerPlayer... players) {
        for (String n : List.of("ws-hers", "ws-game-hers", "ws-game-his")) if (rule(gm, n) != null) GmGameTests.call(h, "rule.remove", params("{\"name\":\"%s\"}", n));
        GmDecideGameTests.restore(h, gm, before);
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    /** "undo reverts the scope's recorded changes": one scope's build goes back, its sibling's stays. */
    @GameTest(template = "floor", batch = "gm_scope_undo", timeoutTicks = 20_000)
    public static void undoOfAScopeRevertsOnlyItsChanges(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller u = new Caller(AGENTS.get("scope-u"), "test");
        loadNow(h, 0, 0, 6, 6);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), b = h.absolutePos(new BlockPos(4, 2, 4));
        now(as(gm, u, "scope.open", "{\"name\":\"one\"}"));
        as(gm, u, "build", "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"wait\":0}", at(h, 2, 2, 2));
        now(as(gm, u, "scope.open", "{\"name\":\"two\"}"));
        as(gm, u, "build", "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:diamond_block\"}],\"wait\":0}", at(h, 4, 2, 4));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(a).is(Blocks.GOLD_BLOCK) && h.getLevel().getBlockState(b).is(Blocks.DIAMOND_BLOCK)
                        && gm.jobs().active().stream().noneMatch(j -> j.agent().equals("scope-u")), "both builds done"))
                .thenExecute(() -> undo.set(as(gm, u, "scope.undo", "{\"name\":\"one\"}")))
                // A refused undo leaves the reference empty: fail the test with a check, not an NPE that stops every other test.
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get() != null && undo.get().isDone() && h.getLevel().getBlockState(a).isAir(), "scope one undone"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    check(r.getAsJsonArray("reverted").size() == 1, "one change reverted: " + r);
                    check(h.getLevel().getBlockState(b).is(Blocks.DIAMOND_BLOCK), "scope two's build stays");
                    h.getLevel().setBlockAndUpdate(b, Blocks.AIR.defaultBlockState());
                })
                .thenSucceed();
    }

    /**
     * "Take back what was done for Petya in the arena": of four changes the one built for him there and the one that gave something to
     * him there go back; what he had built outside, though in the arena's own chunk, and what another had there stay. The list with the
     * same words says so before. Then everything there for a third, naming no scope: what is others' stays, and is said.
     */
    @GameTest(template = "floor", batch = "gm_scope_undo_choice", timeoutTicks = 20_000)
    public static void anUndoTakesWhatWasDoneForOneInOnePlace(GameTestHelper h) {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller c = new Caller(AGENTS.get("gm"), "test");
        loadNow(h, 0, 0, 8, 8);
        ServerPlayer petya = player(h, "uc-petya", UUID.randomUUID()), olya = player(h, "uc-olya", UUID.randomUUID()), ivan = player(h, "uc-ivan", UUID.randomUUID());
        BlockPos stands = h.absolutePos(new BlockPos(2, 2, 2));
        petya.teleportTo(stands.getX() + 0.5, stands.getY(), stands.getZ() + 0.5);
        BlockPos in = h.absolutePos(new BlockPos(1, 2, 1)), out = h.absolutePos(new BlockPos(6, 2, 6)), hers = h.absolutePos(new BlockPos(3, 2, 3));
        Runnable end = () -> {
            for (BlockPos at : List.of(in, out, hers)) h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
            for (ServerPlayer p : List.of(petya, olya, ivan)) h.getLevel().getServer().getPlayerList().remove(p);
            GmDecideGameTests.restore(h, gm, before);
        };
        String build = "{\"ops\":[{\"op\":\"set\",\"pos\":%s,\"block\":\"minecraft:gold_block\"}],\"for\":\"%s\",\"wait\":0,\"scope\":\"uc\"}";
        String select = String.format(java.util.Locale.ROOT, "\"select\":{\"from\":%s,\"to\":%s,\"since\":600,\"where\":{\"any\":[{\"for\":\"uc-petya\"},{\"players\":{\"contains\":\"uc-petya\"}}]}}",
                at(h, 0, 1, 0), at(h, 4, 5, 4));
        AtomicReference<CompletableFuture<JsonElement>> list = new AtomicReference<>(), undo = new AtomicReference<>(), rest = new AtomicReference<>();
        String[] thirds = new String[1];
        try {
            GmDecideGameTests.byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"");
            for (String n : List.of("uc-petya", "uc-olya", "uc-ivan")) GmGameTests.call(h, "role", params("{\"player\":\"%s\",\"role\":\"builder\"}", n)).join();
            thirds[0] = ticket(h, gm, ivan, "a house");
            String his = ticket(h, gm, petya, "a house"), her = ticket(h, gm, olya, "a house");
            as(gm, c, "build", build, at(h, 1, 2, 1), his);
            as(gm, c, "build", build, at(h, 6, 2, 6), his);
            as(gm, c, "build", build, at(h, 3, 2, 3), her);
            as(gm, c, "command", "{\"commands\":[\"give uc-petya minecraft:apple 3\"],\"scope\":\"uc\"}").join();
        } catch (Exception | Error e) {
            end.run();
            throw new GameTestAssertException(String.valueOf(e));
        }
        h.startSequence()
                .thenWaitUntil(() -> check(List.of(in, out, hers).stream().allMatch(b -> h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK))
                        && gm.jobs().active().stream().noneMatch(j -> j.scope() != null && j.scope().startsWith("agent:gm/uc")), "built"))
                .thenExecute(() -> list.set(as(gm, Caller.INTERNAL, "scopes", "{\"name\":\"agent:gm\"," + select + "}")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(list.get().isDone(), "listed"))
                .thenExecute(() -> undo.set(as(gm, Caller.INTERNAL, "scope.undo", "{\"name\":\"agent:gm\"," + select + "}")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject said = list.get().join().getAsJsonObject(), r = undo.get().join().getAsJsonObject();
                    List<Boolean> gold = List.of(in, out, hers).stream().map(b -> h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK)).toList();
                    boolean apples = petya.getInventory().hasAnyMatching(x -> x.is(net.minecraft.world.item.Items.APPLE));
                    boolean right = gold.equals(List.of(false, true, true)) && !apples && said.get("count").getAsInt() == 2 && r.getAsJsonArray("reverted").size() == 2
                            && !said.toString().contains("acted") && !said.toString().contains("stood");
                    if (!right) end.run();
                    check(right, "his in the arena goes, the rest stays, as said before: " + gold + ", apples " + apples + ": " + said + ", " + r);
                    rest.set(as(gm, c, "scope.undo", "{\"select\":{\"from\":%s,\"to\":%s,\"since\":600},\"for\":\"%s\"}", at(h, 0, 1, 0), at(h, 8, 5, 8), thirds[0]));
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(rest.get().isDone(), "the rest undone"))
                .thenExecute(() -> {
                    List<Boolean> gold = List.of(in, out, hers).stream().map(b -> h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK)).toList();
                    end.run();
                    JsonObject r = rest.get().join().getAsJsonObject();
                    check(gold.equals(List.of(false, true, true)) && r.get("scope").getAsString().equals("agent:gm") && r.getAsJsonArray("reverted").isEmpty()
                            && r.getAsJsonArray("failed").size() == 2 && r.getAsJsonArray("failed").toString().contains("made for someone else"), "theirs stays, and is said: " + gold + ": " + r);
                })
                .thenSucceed();
    }

    /**
     * "list with the same select first shows what it would take": also of a rule whose change still collects its writes, which an
     * undo closes first. The list and the undo given its select name the same changes: the rule's and the summon in the box, not the one beside
     * it, nor what was made there since. The agent names no scope: its own tree.
     */
    @GameTest(template = "floor", batch = "gm_scope_undo_list", timeoutTicks = 20_000)
    public static void aListNamesWhatTheUndoTakes(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller c = new Caller(AGENTS.get("gm"), "test");
        loadNow(h, 0, 0, 6, 6);
        BlockPos block = h.absolutePos(new BlockPos(2, 2, 2));
        ServerPlayer by = player(h, "ul-by", UUID.randomUUID());
        by.teleportTo(block.getX() + 0.5, block.getY(), block.getZ() + 2.5);
        BlockPos later = h.absolutePos(new BlockPos(1, 2, 3));
        String select = String.format(java.util.Locale.ROOT, "{\"select\":{\"from\":%s,\"to\":%s,\"where\":{\"kind\":{\"in\":[\"rule\",\"command\"]}}}}", at(h, 0, 1, 0), at(h, 4, 5, 4));
        now(as(gm, c, "rule.add", "{\"on\":\"tick\",\"every\":72000,\"name\":\"ul-rule\",\"scope\":\"ul\",\"then\":[{\"command\":\"setblock %d %d %d minecraft:gold_block\"}]}",
                block.getX(), block.getY(), block.getZ()));
        for (int i : new int[] {3, 6}) {
            BlockPos at = h.absolutePos(new BlockPos(i, 2, i));
            as(gm, c, "command", "{\"commands\":[\"summon minecraft:armor_stand %d %d %d {Tags:[\\\"ul-%d\\\"]}\"],\"scope\":\"ul\"}", at.getX(), at.getY(), at.getZ(), i).join();
        }
        AtomicReference<CompletableFuture<JsonElement>> list = new AtomicReference<>(), undo = new AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> check(h.getLevel().getBlockState(block).is(Blocks.GOLD_BLOCK), "the rule placed it"))
                .thenExecute(() -> list.set(as(gm, c, "scopes", select)))
                .thenWaitUntil(() -> GmGameTests.inRealTime(list.get().isDone(), "listed"))
                .thenExecute(() -> {
                    check(h.getLevel().getBlockState(block).is(Blocks.GOLD_BLOCK), "a list undoes nothing");
                    as(gm, c, "command", "{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"],\"scope\":\"ul\"}", later.getX(), later.getY(), later.getZ()).join();
                    undo.set(as(gm, c, "scope.undo", "{\"select\":" + list.get().join().getAsJsonObject().get("select") + "}"));
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject said = list.get().join().getAsJsonObject(), r = undo.get().join().getAsJsonObject();
                    boolean gone = h.getLevel().getBlockState(block).isAir() && h.getLevel().getBlockState(later).is(Blocks.GOLD_BLOCK);
                    h.getLevel().getServer().getPlayerList().remove(by);
                    for (BlockPos at : List.of(block, later)) h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
                    List<String> stands = new java.util.ArrayList<>();
                    for (var stand : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.decoration.ArmorStand.class, new net.minecraft.world.phys.AABB(block).inflate(6))) {
                        for (int i : new int[] {3, 6}) if (stand.isAlive() && ua.zentix.almighty.platform.Mc.tags(stand).contains("ul-" + i)) stands.add("ul-" + i);
                        stand.discard();
                    }
                    if (rule(gm, "ul-rule") != null) GmGameTests.call(h, "rule.remove", params("{\"name\":\"ul-rule\"}"));
                    List<Long> told = new java.util.ArrayList<>(), taken = new java.util.ArrayList<>();
                    for (JsonElement e : said.getAsJsonArray("changes")) told.add(e.getAsJsonObject().get("id").getAsLong());
                    for (JsonElement e : r.getAsJsonArray("reverted")) taken.add(e.getAsLong());
                    check(!said.toString().contains("\"near\""), "who stood by is not told: " + said);
                    check(gone && stands.equals(List.of("ul-6")) && told.size() == 2 && told.equals(taken) && !said.toString().contains("\"open\""), "said before: " + said + ", taken: " + r + ", stand: " + stands);
                })
                .thenSucceed();
    }

    /**
     * "or only where another player stood would, and you may not see that": a mind without observe.players gave something to a player, and no
     * box tells it where they were, in it or not; with the right it does. Without observe.world there is no such list at all.
     */
    @GameTest(template = "floor", batch = "gm_scope_undo_stood", timeoutTicks = 20_000)
    public static void aBoxNeverTellsWhereOthersStood(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller c = new Caller(AGENTS.get("gm"), "test"), mind = c.withMind("us-blind"), blind = c.withMind("us-dark");
        ServerPlayer petya = player(h, "us-petya", UUID.randomUUID());
        BlockPos stands = h.absolutePos(new BlockPos(2, 2, 2));
        petya.teleportTo(stands.getX() + 0.5, stands.getY(), stands.getZ() + 0.5);
        String[] boxes = {String.format(java.util.Locale.ROOT, "{\"from\":%s,\"to\":%s}", at(h, 0, 1, 0), at(h, 4, 5, 4)),
                String.format(java.util.Locale.ROOT, "{\"from\":%s,\"to\":%s}", at(h, 5, 1, 5), at(h, 9, 5, 9)), "{\"dimension\":\"the_end\"}"};
        List<CompletableFuture<JsonElement>> told = new java.util.ArrayList<>(), seen = new java.util.ArrayList<>();
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        Runnable end = () -> {
            for (String n : List.of("us-blind", "us-dark")) gm.minds().close(n, "test");
            h.getLevel().getServer().getPlayerList().remove(petya);
        };
        h.runAtTickTime(19_990, end);
        now(as(gm, c, "mind.open", "{\"name\":\"us-blind\",\"brief\":\"You give apples.\",\"drop\":[\"observe.players\"]}"));
        now(as(gm, c, "mind.open", "{\"name\":\"us-dark\",\"brief\":\"You give apples.\",\"drop\":[\"observe.world\"]}"));
        as(gm, mind, "command", "{\"commands\":[\"give us-petya minecraft:apple 3\"]}").join();
        String refused = "";
        try {
            as(gm, blind, "scopes", "{\"select\":" + boxes[0] + "}").join();
        } catch (RuntimeException e) {
            refused = e.getMessage();
        }
        String why = refused;
        for (String box : boxes) {
            told.add(as(gm, mind, "scopes", "{\"select\":" + box + "}"));
            seen.add(as(gm, Caller.INTERNAL, "scopes", "{\"name\":\"mind:us-blind\",\"select\":" + box + "}"));
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(told.stream().allMatch(CompletableFuture::isDone) && seen.stream().allMatch(CompletableFuture::isDone), "listed"))
                .thenExecute(() -> undo.set(as(gm, mind, "scope.undo", "{\"select\":" + boxes[0] + "}")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get().isDone(), "answered"))
                .thenExecute(() -> {
                    boolean apples = petya.getInventory().hasAnyMatching(x -> x.is(net.minecraft.world.item.Items.APPLE));
                    end.run();
                    check(why.contains("observe.world"), "a list with a select says where: " + why);
                    java.util.Set<String> answers = new java.util.HashSet<>();
                    for (var f : told) {
                        JsonObject o = f.join().getAsJsonObject();
                        o.remove("select");
                        answers.add(o.toString());
                    }
                    check(answers.size() == 1 && answers.iterator().next().contains("\"count\":0") && answers.iterator().next().contains("\"undecided\":["), "every box the same answer: " + answers);
                    List<Integer> counts = seen.stream().map(f -> f.join().getAsJsonObject().get("count").getAsInt()).toList();
                    check(counts.equals(List.of(1, 0, 0)), "who may see is told: " + counts);
                    JsonObject r = undo.get().join().getAsJsonObject();
                    check(apples && r.getAsJsonArray("changes").isEmpty() && r.getAsJsonArray("undecided").size() == 1, "nor does an undo tell: " + r);
                })
                .thenSucceed();
    }

    /**
     * "What stayed because it changed since is counted in conflicts, and kept says which" (#753): a sword the scope gave and
     * the player has used stays with them, and the scope's undo says so, as an undo of that one change does.
     */
    @GameTest(template = "floor", batch = "gm_scope_undo_used", timeoutTicks = 10000)
    public static void undoOfAScopeCountsWhatStayed(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller i = new Caller(AGENTS.get("scope-i"), "test");
        ServerPlayer p = player(h, "scope-used", UUID.randomUUID());
        now(as(gm, i, "scope.open", "{\"name\":\"sword\"}"));
        as(gm, i, "command", "{\"commands\":[\"give scope-used minecraft:iron_sword\"]}").join();
        BlockPos pig = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().getServer().getCommands().performPrefixedCommand(h.getLevel().getServer().createCommandSourceStack().withSuppressedOutput(),
                "summon minecraft:pig " + pig.getX() + " " + pig.getY() + " " + pig.getZ() + " {NoAI:1b,Tags:[\"scope_used\"]}");
        as(gm, i, "command", "{\"commands\":[\"give scope-used minecraft:apple 3\",\"kill @e[tag=scope_used]\"]}").join();
        int slot = -1;
        for (int k = 0; k < p.getInventory().getContainerSize(); k++) if (p.getInventory().getItem(k).is(net.minecraft.world.item.Items.IRON_SWORD)) slot = k;
        check(slot >= 0, "the sword is given");
        p.getInventory().getItem(slot).setDamageValue(1);
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        h.startSequence()
                .thenExecute(() -> undo.set(as(gm, i, "scope.undo", "{\"name\":\"sword\"}")))
                .thenWaitUntil(() -> GmGameTests.inRealTime(undo.get() != null && undo.get().isDone(), "undone"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    check(p.getInventory().hasAnyMatching(x -> x.is(net.minecraft.world.item.Items.IRON_SWORD)), "the used sword stays: " + r);
                    check(!p.getInventory().hasAnyMatching(x -> x.is(net.minecraft.world.item.Items.APPLE)), "the apples go: " + r);
                    check(r.get("conflicts").getAsInt() == 1, "one thing stayed: " + r);
                    check(r.has("kept") && r.getAsJsonObject("kept").get("player_parts").getAsInt() == 1, "which: " + r);
                    check(r.has("missed") && r.getAsJsonObject("missed").getAsJsonArray("unrecorded").size() == 1, "the pig does not come back: " + r);
                    h.getLevel().getServer().getPlayerList().remove(p);
                })
                .thenSucceed();
    }

    /**
     * "A person's /gm stop stops every scope that serves them": Alex's companion's build stops and its next call meets
     * the fence until the host confirms the companion read the stop (Alex speaking again does not lift it before);
     * Bob's companion goes on.
     */
    @GameTest(template = "floor", batch = "gm_scope_gmstop", timeoutTicks = 200, skyAccess = true)
    public static void gmStopOfAStopsOnlyTheScopesServingA(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "scope-alex", UUID.randomUUID()), bob = player(h, "scope-bob", UUID.randomUUID());
        Caller gmAgent = new Caller(AGENTS.get("gm"), "test");
        // Each person's companion mind (their /gm line opens it on the default route and sets whom its root serves).
        Caller alexMind = gmAgent.withMind("companion-scope-alex"), bobMind = gmAgent.withMind("companion-scope-bob");
        gm.scopes().serve("mind:companion-scope-alex", alex.getUUID(), "scope-alex");
        gm.scopes().serve("mind:companion-scope-bob", bob.getUUID(), "scope-bob");
        Job a = null, b = null;
        try {
            gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID() + "\", \"" + bob.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            loadNow(h, 0, 0, 71, 31);
            ticket(h, gm, alex, "build a");
            ticket(h, gm, bob, "build b");
            as(gm, alexMind, "build", fill(h, 0, 0, ",\"for\":\"scope-alex\""));
            a = lastBuild(gm, "gm");
            as(gm, bobMind, "build", fill(h, 40, 0, ",\"for\":\"scope-bob\""));
            b = lastBuild(gm, "gm");
            Job alexJob = a, bobJob = b;
            check(alexJob != bobJob && "mind:companion-scope-alex".equals(alexJob.scope()) && "mind:companion-scope-bob".equals(bobJob.scope()),
                    "each build joined its mind's root: " + alexJob.describe() + " " + bobJob.describe());
            h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm stop");
            check(a.state() == Job.State.CANCELLED, "Alex's build stopped: " + a.describe());
            check(!b.state().finished(), "Bob's build goes on");
            try {
                gm.dispatch().invoke(alexMind, "build", params(fill(h, 0, 0, ",\"for\":\"scope-alex\"")));
                throw new GameTestAssertException("Alex's companion acted through the fence");
            } catch (RpcException e) {
                check(e.status() == 409 && e.code().equals("stopped"), "the fence: " + e.status() + " " + e.getMessage());
            }
            check(!gm.scopes().fenced(bobMind), "Bob's companion has no fence");
            // Through the fence: only the one short reply to the person who stopped it.
            now(gm.dispatch().invoke(alexMind, "say", params("{\"deliveries\":[{\"to\":\"to/scope-alex\",\"text\":\"Stopped.\"}]}")));
            try {
                gm.dispatch().invoke(alexMind, "say", params("{\"deliveries\":[{\"to\":\"to/scope-bob\",\"text\":\"boo\"}]}"));
                throw new GameTestAssertException("Alex's companion spoke to someone else through the fence");
            } catch (RpcException e) {
                check(e.status() == 409 && e.code().equals("stopped"), "a say to anyone else meets the fence: " + e.status() + " " + e.getMessage());
            }
            ticket(h, gm, alex, "hello again");
            check(gm.scopes().fenced(alexMind), "the companion has yet to read the stop: still fenced");
            String stop = null;
            gm.minds().quiet(() -> 0);   // the quiet window would hold a line just sent
            for (JsonElement e : now(as(gm, gmAgent, "host.poll", "{\"wait\":0}")).getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("kind").getAsString().equals("stop") && o.get("mind").getAsString().equals("companion-scope-alex")) stop = o.get("stop").getAsString();
            }
            check(stop != null, "the stop is an item for Alex's companion");
            now(as(gm, gmAgent, "host.stopped", "{\"mind\":\"companion-scope-alex\",\"stop\":\"%s\"}", stop));
            check(!gm.scopes().fenced(alexMind), "the host confirmed: the fence lifts");
        } finally {
            gm.policies().set(before);
            for (Job j : new Job[] {a, b}) if (j != null) gm.jobs().cancel(j.id());
            gm.minds().close("companion-scope-alex", "test");
            gm.minds().close("companion-scope-bob", "test");
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * A chunk the GM forced (forceload add, world/ForcedChunks) joins the scope of the call that forced it: the scope's
     * list names it, and stopping the scope unforces it in that tick, while a sibling scope's forced chunk stays.
     * Loaded first by the test, so the call forces at once.
     */
    @GameTest(template = "floor", batch = "gm_scope_forceload", timeoutTicks = 200)
    public static void stopUnforcesTheScopesChunks(GameTestHelper h) {
        GmServer gm = gm(h);
        Caller w = Caller.INTERNAL;
        String a = "agent:internal/scope-fl/a", b = "agent:internal/scope-fl/b";
        var level = h.getLevel();
        int x = 1_400_000, z = 1_400_000 + (int) (System.nanoTime() & 0xFFF) * 64;
        int cx = x >> 4, cz = z >> 4;
        long ka = Mc.chunkKey(cx, cz), kb = Mc.chunkKey(cx + 2, cz);
        try {
            for (int i = cx - 1; i <= cx + 3; i++) for (int j = cz - 1; j <= cz + 1; j++) level.getChunk(i, j);
            JsonElement ra = GmGameTests.now(as(gm, w, "command", "{\"commands\":[\"forceload add %d %d\"],\"scope\":\"%s\"}", x, z, a));
            JsonElement rb = GmGameTests.now(as(gm, w, "command", "{\"commands\":[\"forceload add %d %d\"],\"scope\":\"%s\"}", x + 32, z, b));
            check(Mc.forcedChunks(level).contains(ka) && Mc.forcedChunks(level).contains(kb), "both forced at once (loaded): " + ra + " " + rb);
            JsonObject list = now(as(gm, w, "scopes", "{\"name\":\"agent:internal/scope-fl\"}"));
            check(list.toString().contains("forced"), "the list names the forced chunks: " + list);
            now(as(gm, w, "scope.stop", "{\"name\":\"%s\"}", a));
            check(!Mc.forcedChunks(level).contains(ka), "a's chunk is unforced in the stop's tick");
            check(Mc.forcedChunks(level).contains(kb), "b's chunk stays forced");
        } finally {
            level.setChunkForced(cx, cz, false);
            level.setChunkForced(cx + 2, cz, false);
        }
        h.succeed();
    }
}
