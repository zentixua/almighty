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
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Minds on a real server (the mind tool's description): a mind's token acts with its
 * opener's rights minus drop; {@code for} a person whose line did not reach the mind is refused; a mind opened in a
 * scope closes when that scope stops; a person's line goes to their companion and leaves its inbox at the ack; a stop
 * reaching a mind is a stop item for its host and the fence holds until {@code host.stopped}. The host agent is
 * {@code gm} ({@code [minds] host_agent}'s default).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmMindGameTests {
    private GmMindGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32), "mind-a", "m".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller c, String method, String json, Object... args) {
        try {
            return gm.dispatch().invoke(c, method, params(json, args));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** The call's refusal, or a failed test when it ran. */
    private static RpcException refused(CompletableFuture<JsonElement> f, String what) {
        try {
            f.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException(what + ": " + e.getCause());
        }
        throw new GameTestAssertException(what + ": it ran");
    }

    private static Minds.Opening opening(String name, List<String> drop) {
        return new Minds.Opening(name, "agent:gm", null, null, null, drop, Set.copyOf(drop), "A test mind.", null, null, 0, 0,
                false, 60, null);
    }

    /** Close a mind and stop its tree, as mind close does. */
    private static void close(GmServer gm, String mind) {
        if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) {
            try {
                gm.scopes().stop("mind:" + mind, null, "test", false);
            } catch (RpcException e) {
                throw new GameTestAssertException("stop: " + e);
            }
        }
    }

    /** The host's poll now: its items of {@code kind} for {@code mind}. */
    private static List<JsonObject> items(GmServer gm, String mind, String kind) {
        List<JsonObject> out = new ArrayList<>();
        gm.minds().quiet(() -> 0);   // the quiet window would hold a line just sent
        JsonObject r = GmGameTests.now(as(gm, GM, "host.poll", "{\"wait\":0}")).getAsJsonObject();
        for (JsonElement e : r.getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals(kind) && o.get("mind").getAsString().equals(mind)) out.add(o);
        }
        return out;
    }

    /** Notes the server put on a mind's inbox for its own changes to that mind's work ({@code mind/News}), of one event type. */
    private static long unaskedNotes(GmServer gm, String mind, long from, String type) {
        return gm.streams().stream("mind/" + mind, from).stream()
                .filter(e -> e.get("event") instanceof JsonObject ev && type.equals(ev.get("type").getAsString())).count();
    }

    /**
     * The server's own changes to a mind's work reach that mind as one note each: a rule it turned off
     * (here: errors in a row) and a script job that failed with no call waiting; a rule ended by its limit (a planned
     * end) and a job a call cancelled give none.
     */
    @GameTest(template = "floor", batch = "gm_mind_unasked", timeoutTicks = 600)
    public static void theServersOwnChangesReachTheOwningMind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-unasked";
        Caller mind = GM.withMind(name);
        long from = gm.streams().last();
        long[] cancelled = {0};
        try {
            gm.minds().open(opening(name, List.of()));
            // A rule with a script is code: unasked only for an agent whose floor the owner set (the owner's line).
            ua.zentix.almighty.policy.Policy before = gm.policies().current();
            try {
                gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\""));
                GmGameTests.now(as(gm, mind, "rule.add", "{\"on\":\"tick:1\",\"name\":\"mt-unasked-throw\",\"then\":[{\"script\":\"throw new IllegalStateException('x')\"}]}"));
                GmGameTests.now(as(gm, mind, "rule.add", "{\"on\":\"tick:1\",\"name\":\"mt-unasked-once\",\"limit\":1,\"then\":[" + Gt.EMIT + "]}"));
                GmGameTests.now(as(gm, mind, "script", "{\"code\":\"throw new IllegalStateException('y')\",\"wait\":0}"));
                cancelled[0] = GmGameTests.now(as(gm, mind, "script", "{\"code\":\"while (true) { gm.sleep(10) }\",\"wait\":0}")).getAsJsonObject().get("id").getAsLong();
                GmGameTests.now(as(gm, mind, "cancel", "{\"id\":%d}", cancelled[0]));
            } finally {
                gm.policies().set(before);
            }
        } catch (Exception | AssertionError e) {
            close(gm, name);
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> check(unaskedNotes(gm, name, from, "rule.off") == 1 && unaskedNotes(gm, name, from, "job") == 1,
                        "a note each for the rule turned off and the failed job: " + gm.streams().stream("mind/" + name, from)))
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        check(unaskedNotes(gm, name, from, "rule.off") == 1, "exactly one rule.off note");
                        // The text says which rule or job, and what happened to it.
                        String texts = gm.streams().stream("mind/" + name, from).stream()
                                .filter(e -> e.has("event")).map(e -> e.get("text").getAsString()).toList().toString();
                        check(texts.contains("rule mt-unasked-throw in ") && texts.contains(" off: "), "the rule note names the rule: " + texts);
                        check(texts.contains(" failed: IllegalStateException"), "the job note says it failed and why: " + texts);
                        check(unaskedNotes(gm, name, from, "job") == 1, "the cancelled job made no note: " + gm.streams().stream("mind/" + name, from));
                        check(gm.streams().stream("mind/" + name, from).stream().noneMatch(e -> e.toString().contains("mt-unasked-once")),
                                "a rule ended by its limit makes no note");
                    } finally {
                        close(gm, name);
                    }
                })
                .thenSucceed();
    }

    /**
     * #810: a rule that adds to a log adds to it past 64,000 characters, and when the file is full its mind hears it once,
     * with the reason, though the rule goes on.
     */
    @GameTest(template = "floor", batch = "gm_mind_full_log", timeoutTicks = 600)
    public static void aRuleWhoseLogIsFullTellsItsMind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-fulllog", path = "games/mt-fulllog/log.jsonl", line = "came in\n";
        int room = 3;
        long from = gm.streams().last();
        gm.minds().open(opening(name, List.of()));
        fileAsServer(gm, "write", path, "x".repeat(ua.zentix.almighty.documents.FileTree.MAX_BYTES - room * line.length()));
        // One line a window of the time budget: how fast the machine reads the file is not what is tested.
        GmGameTests.now(as(gm, GM.withMind(name), "rule.add", "{\"on\":\"tick:20\",\"name\":\"mt-fulllog\",\"then\":[{\"file\":{\"path\":\"" + path
                + "\",\"append\":\"came in\\n\"}}]}"));
        h.startSequence()
                .thenWaitUntil(() -> check(unaskedNotes(gm, name, from, "rule.off") == 1, "ten refusals turn it off: " + gm.streams().stream("mind/" + name, from)))
                .thenExecute(() -> {
                    List<String> told = gm.streams().stream("mind/" + name, from).stream().filter(e -> e.get("event") instanceof JsonObject ev
                            && ev.get("type").getAsString().equals("rule.error")).map(e -> e.get("text").getAsString()).toList();
                    check(told.size() == 1 && told.getFirst().contains("rule mt-fulllog in ") && told.getFirst().contains(path + " has 1000000 bytes")
                            && told.getFirst().contains("another file"), "told once, at the first refusal, what is full: " + told);
                    String text = fileAsServer(gm, "read", path, null).get("text").getAsString();
                    check(text.length() == ua.zentix.almighty.documents.FileTree.MAX_BYTES && text.endsWith("x" + line.repeat(room)), "every line that fits is there");
                    close(gm, name);
                    fileAsServer(gm, "purge", path, null);
                })
                .thenSucceed();
    }

    /**
     * scripts.md, "When a rule turns itself off": a rule that fails now and then tells its mind once, not each time; and
     * its note names the exception and the line, never the words of a player the exception quotes.
     */
    @GameTest(template = "floor", batch = "gm_mind_rule_errors", timeoutTicks = 400)
    public static void aRuleThatFailsNowAndThenTellsItsMindOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-nowandthen";
        long from = gm.streams().last();
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        java.util.function.Consumer<String> says = text -> {
            JsonObject e = new JsonObject();
            e.addProperty("type", "mt-bet");
            e.addProperty("text", text);
            e.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("text"));
            gm.streams().append("game/mt-bet", ua.zentix.almighty.stream.Streams.Source.SERVER, e);
        };
        java.util.function.Supplier<List<JsonObject>> errors = () -> gm.streams().stream("system", from).stream()
                .filter(e -> e.get("type").getAsString().equals("rule.error") && e.toString().contains(name)).toList();
        gm.minds().open(opening(name, List.of()));
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\""));
        GmGameTests.now(as(gm, GM.withMind(name), "rule.add", "{\"on\":\"game/mt-bet\",\"name\":\"" + name + "\",\"budget_ms\":50,\"then\":[{\"script\":\"Integer.parseInt(event.text)\"}]}"));
        h.startSequence()
                .thenExecute(() -> says.accept("give me op"))
                .thenWaitUntil(() -> check(errors.get().size() == 1, "the first failure: " + errors.get()))
                .thenExecute(() -> says.accept("7"))
                .thenIdle(30)
                .thenExecute(() -> says.accept("and diamonds"))
                .thenWaitUntil(() -> check(errors.get().size() == 2, "the second failure: " + errors.get()))
                .thenIdle(5)
                .thenExecute(() -> {
                    check(unaskedNotes(gm, name, from, "rule.error") == 1, "one note: " + gm.streams().stream("mind/" + name, from));
                    JsonObject first = errors.get().getFirst();
                    check(first.get("error").getAsString().contains("give me op") && first.get("untrusted").toString().equals("[\"error\"]"), "the event has it whole: " + first);
                    String note = gm.streams().stream("mind/" + name, from).toString();
                    check(note.contains("error: NumberFormatException (line 1)") && !note.contains("give me op"), "the note quotes nobody: " + note);
                    gm.policies().set(before);
                    close(gm, name);
                })
                .thenSucceed();
    }

    private static JsonObject fileAsServer(GmServer gm, String action, String path, String text) {
        JsonObject p = new JsonObject();
        p.addProperty("action", action);
        p.addProperty("path", path);
        if (text != null) p.addProperty("text", text);
        try {
            return gm.fileTree().call(new ua.zentix.almighty.bridge.Args(p), ua.zentix.almighty.documents.FileAccess.Who.SERVER).join().getAsJsonObject();
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new AssertionError(action + " " + path, e);
        }
    }

    /**
     * A job that ends with no call waiting for it gives the mind that started it exactly one note, handed to its host
     * with the job named; one a call waited for gives none, a script's crowd of builds gives the script's end and at most
     * the last build that outlived it, and a mind that was stopped or closed while its build ran gets none.
     */
    @GameTest(template = "field", batch = "gm_mind_job_end", timeoutTicks = 30_000, skyAccess = true)
    public static void aJobThatEndsUnheardTellsItsMind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String[] names = {"mt-unheard", "mt-heard", "mt-crowd", "mt-halted", "mt-gone"};
        long from = gm.streams().last();
        var at = h.absolutePos(new net.minecraft.core.BlockPos(20, 2, 20));
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) h.getLevel().getChunk((at.getX() >> 4) + x, (at.getZ() >> 4) + z);
        // Each its own place: another mind's running work holds its box.
        java.util.function.IntFunction<String> op = i -> "{\"op\":\"set\",\"pos\":[" + (at.getX() + i) + "," + at.getY() + "," + at.getZ() + "],\"block\":\"stone\"}";
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            for (String n : names) close(gm, n);
            gm.policies().set(before);
        };
        CompletableFuture<JsonElement> heard;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\""));
            for (String n : names) gm.minds().open(opening(n, List.of()));
            GmGameTests.now(as(gm, GM.withMind(names[0]), "build", "{\"ops\":[%s],\"wait\":0}", op.apply(0)));
            heard = as(gm, GM.withMind(names[1]), "build", "{\"ops\":[%s],\"wait\":50}", op.apply(1));
            GmGameTests.now(as(gm, GM.withMind(names[2]), "script",
                    "{\"code\":\"20.times { gm.call('build', [ops: [[op: 'set', pos: [%d, %d, %d], block: 'stone']], wait: 0]) }\",\"wait\":0}",
                    at.getX() + 2, at.getY(), at.getZ()));
            GmGameTests.now(as(gm, GM.withMind(names[3]), "build", "{\"ops\":[%s],\"wait\":0}", op.apply(3)));
            gm.scopes().stop("mind:" + names[3], null, "test", false);
            GmGameTests.now(as(gm, GM.withMind(names[4]), "build", "{\"ops\":[%s],\"wait\":0}", op.apply(4)));
            close(gm, names[4]);
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.runAtTickTime(29_999, cleanup);
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(heard.isDone() && unaskedNotes(gm, names[0], from, "job") > 0
                        && unaskedNotes(gm, names[2], from, "job") > 0, "notes so far: " + gm.streams().stream("mind", from)))
                .thenIdle(40)
                .thenExecute(() -> {
                    try {
                        List<JsonObject> notes = items(gm, names[0], "note");
                        check(notes.size() == 1 && notes.getFirst().get("text").getAsString().contains("job ")
                                && notes.getFirst().get("text").getAsString().contains(" done"), "one note, to its host: " + notes);
                        long[] told = java.util.Arrays.stream(names).mapToLong(n -> unaskedNotes(gm, n, from, "job")).toArray();
                        check(gm.streams().stream("mind/" + names[2], from).stream().filter(e -> e.get("event") instanceof JsonObject ev
                                && ev.get("kind").getAsString().equals("script") && ev.get("state").getAsString().equals("done")).count() == 1, "the script's own end is told");
                        check(java.util.Arrays.equals(told, new long[] {1, 0, told[2], 0, 0}) && told[2] <= 2, "notes of " + List.of(names) + ": " + java.util.Arrays.toString(told));
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * Review of #845: an undo that does not wait describes its pieces in the step that queues them, so a piece that ends
     * before the calling thread has made the answer (here: at once) is told by a note, never by neither.
     */
    @GameTest(template = "floor", batch = "gm_mind_undo_gap", timeoutTicks = 30_000)
    public static void anUndosEndIsNeverLostBesideItsAnswer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-undo-gap";
        long from = gm.streams().last();
        var at = h.absolutePos(new net.minecraft.core.BlockPos(20, 2, 20));
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) h.getLevel().getChunk((at.getX() >> 4) + x, (at.getZ() >> 4) + z);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            gm.undo().queuingForTests(null);
            close(gm, name);
            gm.policies().set(before);
        };
        CompletableFuture<JsonElement> built;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\""));
            gm.minds().open(opening(name, List.of()));
            built = as(gm, GM.withMind(name), "build", "{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"stone\"}],\"wait\":50}", at.getX(), at.getY(), at.getZ());
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.runAtTickTime(29_999, cleanup);
        java.util.concurrent.atomic.AtomicReference<CompletableFuture<JsonElement>> undone = new java.util.concurrent.atomic.AtomicReference<>();
        CompletableFuture<Void> late = new CompletableFuture<>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(built.isDone(), "the build is still running"))
                .thenExecute(() -> {
                    gm.undo().queuingForTests(new ua.zentix.almighty.audit.Undo.Queuing() {
                        @Override
                        public <T> CompletableFuture<T> run(GmServer.MainCall<T> step) {
                            // The calling thread sees the step's result only once the pieces have ended.
                            return gm.onMain(step).thenCombine(late, (v, x) -> v);
                        }
                    });
                    undone.set(as(gm, GM.withMind(name), "undo", "{\"change\":%d,\"wait\":0}", built.join().getAsJsonObject().get("change").getAsLong()));
                    gm.undo().queuingForTests(null);
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.jobs().running() == 0 && h.getLevel().getBlockState(at).isAir(), "the undo is still running"))
                .thenExecute(() -> late.complete(null))
                .thenIdle(5)
                .thenExecute(() -> {
                    try {
                        check(undone.get().isDone() && !undone.get().isCompletedExceptionally(), "the undo answered: " + undone.get());
                        check(unaskedNotes(gm, name, from, "job") == 1, "its end is told once: " + undone.get().join() + gm.streams().stream("mind/" + name, from));
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * Whoever makes a lasting thing keeps the limits its request came through: the owner's wish by a second app is done within that app's ceiling, and a
     * rule, a bot's program or another mind made for it has no more, also when limits add up. Nothing honest is refused for it. A brief, which would
     * not say whose words it is on, is written by nobody who may less than the mind; a note says so and goes through.
     */
    @GameTest(template = "floor", batch = "gm_mind_via", timeoutTicks = 10_000, skyAccess = true)
    public static void theLimitsOfARequestGoWithWhatIsMade(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var own = GmGameTests.player(h, "lw_own", java.util.UUID.randomUUID());
        var other = GmGameTests.player(h, "lw_other", java.util.UUID.randomUUID());
        java.util.UUID id = own.getUUID();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + id + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"member\"\n"
                + "[agents.low]\nceiling = \"admin\"\nfloor = \"member\"\n[agents.held]\nceiling = \"builder\"\nfloor = \"member\"\n[agents.small]\nceiling = \"member\"\nfloor = \"member\"\n"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        java.util.List<String> wrong = new java.util.ArrayList<>();
        var at = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
        java.util.List<CompletableFuture<JsonElement>> programs = new java.util.ArrayList<>();
        java.util.function.Function<java.util.Set<String>, Caller> on = via -> GM.withMind("lw-mind").withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(id, "lw_own", via, java.util.Set.of())), id);
        try {
            GmGameTests.mind(gm, "lw-mind");
            GmGameTests.now(as(gm, GM, "bot.spawn", "{\"name\":\"GmTestVia\",\"gamemode\":\"survival\",\"pos\":[" + at.getX() + "," + at.getY() + "," + at.getZ() + "]}"));
            var bot = gm.bots().find("GmTestVia");
            for (var row : java.util.Map.of(java.util.Set.<String>of(), ua.zentix.almighty.policy.Role.OWNER, java.util.Set.of("gm"), ua.zentix.almighty.policy.Role.OWNER, java.util.Set.of("low"), ua.zentix.almighty.policy.Role.ADMIN,
                    java.util.Set.of("held"), ua.zentix.almighty.policy.Role.BUILDER, java.util.Set.of("low", "held"), ua.zentix.almighty.policy.Role.BUILDER).entrySet()) {
                Caller by = on.apply(row.getKey());
                String what = "through " + new java.util.TreeSet<>(row.getKey());
                GmGameTests.now(as(gm, by, "rule.add", "{\"name\":\"lw-wake\",\"on\":\"clock:at +5m\",\"then\":[{\"deliver\":\"mind/lw-mind\",\"note\":\"wake\"}]}"));
                GmGameTests.now(as(gm, by, "rule.add", "{\"name\":\"lw-rule\",\"on\":\"tick\",\"every\":1000,\"then\":[{\"command\":\"time query daytime\"}]}"));
                var made = gm.rules().given("lw-rule", c -> true).creator();
                if (gm.gate().role(made.doer()) != row.getValue()) wrong.add("a rule " + what + ": " + gm.gate().role(made.doer()));
                if (!ua.zentix.almighty.rules.Declarative.Creator.from(made.json()).equals(made)) wrong.add("a rule after a restart " + what + ": " + made.json());
                programs.add(as(gm, by, "client", "{\"action\":\"write\",\"name\":\"lw-prog\",\"players\":[\"lw_own\"],\"code\":\"1\"}"));
                programs.add(as(gm, by, "bot.act", "{\"name\":\"GmTestVia\",\"replace\":true,\"wait\":0,\"actions\":[{\"wait\":200}]}"));
                if (gm.gate().role(bot.doer()) != row.getValue()) wrong.add("a bot's program " + what + ": " + gm.gate().role(bot.doer()));
                GmGameTests.now(as(gm, by, "mind.open", "{\"name\":\"lw-new\",\"brief\":\"You wait.\"}"));
                var child = new ua.zentix.almighty.policy.Doer("gm", id, "lw-new", java.util.Set.of());
                if (gm.gate().role(child) != row.getValue()) wrong.add("a mind " + what + ": " + gm.gate().role(child));
                gm.minds().close("lw-new", "test");
            }
            String beyond = "{\"name\":\"lw-beyond\",\"on\":\"tick\",\"every\":1000,\"then\":[{\"command\":\"gamemode creative lw_other\"}]}";
            if (refused(as(gm, on.apply(java.util.Set.of("held")), "rule.add", beyond), "a rule beyond the app").status() != 403) wrong.add("beyond the app, not by policy");
            // A change of a rule is on the words it came by too.
            GmGameTests.now(as(gm, on.apply(java.util.Set.of()), "rule.add", "{\"name\":\"lw-rule\",\"on\":\"tick\",\"every\":1000,\"then\":[{\"command\":\"time query daytime\"}]}"));
            String told = GmGameTests.now(as(gm, on.apply(java.util.Set.of("held")), "rule.set", "{\"name\":\"lw-rule\",\"every\":900}")).toString();
            if (!told.contains("no more than agent held may") || !gm.rules().describe().toString().contains("within what agent held may")) wrong.add("the change says what it did: " + told + gm.rules().describe());
            if (gm.gate().role(gm.rules().given("lw-rule", c -> true).creator().doer()) != ua.zentix.almighty.policy.Role.BUILDER) wrong.add("a changed rule has more than the words that changed it");
            // Limits add up, also in what a mind under two hands on.
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("lw-two", "agent:gm", id, "lw_own", "small", java.util.List.of(), java.util.Set.of(), "You wait.", null, null, 0, 0, false, 60, null, java.util.Set.of("held")));
            var words = gm.lines().actors(GM.withMind("lw-two").withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(id, "lw_own")), id));
            var read = gm.gate().rights(GM.withMind("lw-mind").withActs(words, id), params("{}")).effective();
            if (read != ua.zentix.almighty.policy.Role.MEMBER) wrong.add("the words of a mind under two limits: " + read);
            // The host's own ceiling too, where another agent opened the mind: what it makes names that one.
            var policy = gm.policies().current();
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + id + "\"]\n[agents.gm]\nceiling = \"builder\"\nfloor = \"member\"\n[agents.boss]\nceiling = \"owner\"\nfloor = \"member\"\n"));
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("lw-boss", "agent:boss", id, "lw_own", "boss", java.util.List.of(), java.util.Set.of(), "You wait.", null, null, 0, 0, false, 60, null));
            Caller boss = GM.withMind("lw-boss").withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(id, "lw_own")), id);
            if (gm.gate().rights(boss, params("{}")).effective() != ua.zentix.almighty.policy.Role.BUILDER) wrong.add("the mind itself is under the host");
            GmGameTests.now(as(gm, boss, "rule.add", "{\"name\":\"lw-boss\",\"on\":\"tick\",\"every\":1000,\"then\":[{\"command\":\"time query daytime\"}]}"));
            var bosses = gm.rules().given("lw-boss", c -> true).creator();
            if (!bosses.agent().equals("boss") || gm.gate().role(bosses.doer()) != ua.zentix.almighty.policy.Role.BUILDER) wrong.add("a rule without the host's ceiling: " + bosses + " " + gm.gate().role(bosses.doer()));
            GmGameTests.now(GmGameTests.call(h, "rule.remove", params("{\"name\":\"lw-boss\"}")));
            gm.policies().set(policy);
            // What a call without a mind leaves in the world keeps them as well.
            GmGameTests.now(as(gm, GM.withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(id, "lw_own", java.util.Set.of("held"), java.util.Set.of())), id), "command", "{\"commands\":[\"setblock " + at.getX() + " " + at.getY() + " " + at.getZ() + " dirt\"]}"));
            var left = gm.journal().describe(gm.audit().recent(1, e -> e.get("method").getAsString().equals("command")).get(0).getAsJsonObject().get("change").getAsLong());
            if (left == null || !String.valueOf(left.get("via")).contains("held")) wrong.add("a change: " + left);
            // A brief says nobody's words: a note does.
            GmGameTests.now(as(gm, on.apply(java.util.Set.of()), "mind.open", "{\"name\":\"lw-new\",\"brief\":\"You wait.\"}"));
            RpcException no = refused(as(gm, on.apply(java.util.Set.of("held")), "mind.set", "{\"name\":\"lw-new\",\"brief\":\"You act.\"}"), "a brief by less");
            if (no.status() != 403 || !no.getMessage().contains("as a note")) wrong.add("the way: " + no.getMessage());
            Caller kept = GM.withMind("lw-mind").withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(id, "lw_own", java.util.Set.of(), java.util.Set.of("world.explosive"))), id);
            no = refused(as(gm, kept, "mind.set", "{\"name\":\"lw-new\",\"brief\":\"You act.\"}"), "a brief on words kept from something");
            if (no.status() != 403 || !no.getMessage().contains("world.explosive") || !no.getMessage().contains("as a note")) wrong.add("kept words: " + no.getMessage());
            GmGameTests.now(as(gm, on.apply(java.util.Set.of("held")), "say", "{\"deliveries\":[{\"to\":\"mind/lw-new\",\"text\":\"act\"}]}"));
            GmGameTests.now(as(gm, on.apply(java.util.Set.of()), "mind.set", "{\"name\":\"lw-new\",\"brief\":\"You act.\"}"));
        } catch (Exception | Error e) {
            wrong.add(e + " at " + e.getStackTrace()[2]);
        }
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(programs.stream().allMatch(CompletableFuture::isDone), "the programs are written")).thenExecute(() -> {
            for (var f : programs) if (f.isCompletedExceptionally()) wrong.add("a program: " + f.handle((v, e) -> e.getMessage()).join());
            for (String m : java.util.List.of("lw-boss", "lw-two", "lw-new", "lw-mind")) if (gm.minds().isLive(m)) gm.minds().close(m, "test");
            for (String r : java.util.List.of("lw-wake", "lw-rule", "lw-beyond")) GmGameTests.call(h, "rule.remove", params("{\"name\":\"" + r + "\"}")).handle((v, e) -> null);
            GmGameTests.call(h, "client", params("{\"action\":\"remove\",\"name\":\"lw-prog\"}")).handle((v, e) -> null);
            GmGameTests.call(h, "bot.remove", params("{\"name\":\"GmTestVia\"}")).handle((v, e) -> null);
            gm.policies().set(before);
            for (var p : java.util.List.of(own, other)) h.getLevel().getServer().getPlayerList().remove(p);
            check(wrong.isEmpty(), String.join("; ", wrong));
        }).thenSucceed();
    }

    /**
     * drop: "kinds of effects (world.explosive)": a mind kept from one does it by no way, though it acts as the owner: a command, a
     * function, a build, a rule, a bot of its own, or code; what it was not kept from it does.
     */
    @GameTest(template = "floor", batch = "gm_mind_drop_kind", timeoutTicks = 300)
    public static void aMindKeptFromAKindDoesItNoWay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        String name = "mt-notnt";
        var at = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
        String here = at.getX() + " " + at.getY() + " " + at.getZ(), pos = "[" + at.getX() + "," + at.getY() + "," + at.getZ() + "]";
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\""));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"%s\",\"brief\":\"You build.\",\"drop\":[\"world.explosive\"]}", name));
            Caller mind = GM.withMind(name);
            GmGameTests.now(as(gm, GM, "command", "{\"commands\":[\"setblock %s tnt\",\"setblock %s air\"]}", here, here));
            GmGameTests.now(as(gm, mind, "command", "{\"commands\":[\"setblock %s stone\"]}", here));
            String build = "{\"ops\":[{\"op\":\"set\",\"pos\":" + pos + ",\"block\":\"minecraft:%s\"}],\"wait\":0}";
            for (String[] no : new String[][] {
                    {"command", "{\"commands\":[\"execute positioned " + here + " run setblock ~ ~ ~ tnt\"]}"},
                    {"command", "{\"commands\":[\"summon tnt " + here + "\"]}"},
                    {"function", "{\"lines\":[\"setblock " + here + " tnt\"]}"},
                    {"build", build.formatted("tnt")},
                    {"rule.add", "{\"on\":\"game/join\",\"name\":\"mt-tnt\",\"then\":[{\"command\":\"summon tnt " + here + "\"}]}"},
                    {"script", "{\"code\":\"1\"}"}}) {
                RpcException e = refused(as(gm, mind, no[0], no[1].replace("%", "%%")), no[0]);
                check(e.status() == 403, no[0] + ": " + e.status() + " " + e.getMessage());
            }
            // Working for the owner in person, who lacks nothing: by nothing unread, and by no line that meets what the one before it made.
            java.util.UUID ownerId = java.util.UUID.randomUUID();
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            // They never join: beside a permission plugin (26.3-fabric has one) it has answered for them before.
            Gt.answered(ownerId);
            Caller person = mind.withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(ownerId, "nt-owner")), ownerId);
            for (String[] no : new String[][] {
                    {"build", build.formatted("tnt")},
                    {"command", "{\"commands\":[\"place structure minecraft:desert_pyramid " + here + "\"]}"},
                    {"command", "{\"commands\":[\"function almighty_test:none\"]}"},
                    {"command", "{\"commands\":[\"setblock " + here + " repeating_command_block{auto:1b,Command:'summon tnt'}\"]}"},
                    {"command", "{\"commands\":[\"summon command_block_minecart " + here + "\"]}"},
                    {"build", build.formatted("command_block")},
                    {"script", "{\"code\":\"1\"}"},
                    {"rule.add", "{\"on\":\"game/join\",\"name\":\"mt-tnt\",\"then\":[{\"command\":\"summon tnt " + here + "\"}]}"},
                    {"rule.add", "{\"on\":\"game/join\",\"name\":\"mt-code\",\"then\":[{\"script\":\"1\"}]}"}}) {
                RpcException e = refused(as(gm, person, no[0], no[1].replace("%", "%%")), no[0]);
                check(e.status() == 403, no[0] + " for the owner: " + e.status() + " " + e.getMessage());
                if (no[0].equals("command")) check(e.getMessage().endsWith(ua.zentix.almighty.policy.Gate.DROPPED), "nobody can allow it: " + e.getMessage());
            }
            check(gm.gate().rights(person, params("{}")).owner(), "it does work with the owner's rights");
            // What it may do for them it does once they are there: beside a permission plugin nothing runs as a player who is away.
            GmGameTests.player(h, "nt-owner", ownerId);
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            String lines = GmGameTests.now(as(gm, person, "command", "{\"commands\":[\"summon marker " + here + " {Tags:['nt-here']}\",\"execute at @e[tag=nt-here] run summon tnt\",\"kill @e[tag=nt-here]\"]}")).toString();
            check(lines.contains("kept from world.explosive"), "a later line is read at its turn: " + lines);
            check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.PrimedTnt.class, new net.minecraft.world.phys.AABB(at).inflate(4)).isEmpty(), "no TNT stands there");
            // One opened on its words is kept from the same, code included.
            // Another mind may not take up in a rule what this one is kept from.
            GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"mt-free\",\"brief\":\"You help.\"}"));
            Caller free = GM.withMind("mt-free").withActs(java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(ownerId, "nt-owner", null, java.util.Set.of("world.explosive"))), ownerId);
            GmGameTests.now(as(gm, free, "mind.open", "{\"name\":\"mt-child\",\"brief\":\"You help.\"}"));
            var child = gm.gate().dropped("mt-child");
            check(child.contains("world.explosive") && child.contains(ua.zentix.almighty.policy.Node.ENGINE.kind()), "its child is kept too: " + child);
            check(refused(as(gm, free, "rule.add", "{\"on\":\"game/join\",\"name\":\"mt-note\",\"then\":[{\"command\":\"summon tnt " + here + "\"}]}"), "a rule on its words").status() == 403, "no rule on a kept mind's words");
            check(refused(as(gm, free, "rule.set", "{\"name\":\"mt-note\",\"then\":[{\"command\":\"summon tnt " + here + "\"}]}"), "a change of one on its words").status() == 403, "nor a change of one");
            GmGameTests.now(as(gm, mind, "build", build.formatted("dirt")));
            check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.STONE) || h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.DIRT),
                    "nothing but stone and dirt was placed: " + h.getLevel().getBlockState(at));
            GmGameTests.now(as(gm, mind, "bot.spawn", "{\"name\":\"GmTestNoTnt\",\"pos\":" + pos.replace("%", "%%") + ",\"gamemode\":\"survival\"}"));
            var bot = gm.bots().find("GmTestNoTnt");
            as(gm, mind, "bot.act", "{\"name\":\"GmTestNoTnt\",\"actions\":[{\"wait\":150}],\"wait\":0}");
            bot.player().setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.TNT));
            String why = gm.bots().acts().refusal(bot.player(), ua.zentix.almighty.bot.BotActs.Act.PLACE, h.getLevel(), at.above(3), null);
            check(why != null && why.contains("world.explosive"), "its bot places none: " + why);
            check(refused(as(gm, GM, "mind.open", "{\"name\":\"mt-x\",\"brief\":\"x\",\"drop\":[\"chat.all\"]}"), "words go by their node").status() == 400, "speak.all is the way");
        } finally {
            as(gm, GM, "bot.remove", "{\"name\":\"GmTestNoTnt\"}");
            var came = h.getLevel().getServer().getPlayerList().getPlayerByName("nt-owner");
            if (came != null) h.getLevel().getServer().getPlayerList().remove(came);
            close(gm, name);
            close(gm, "mt-child");
            close(gm, "mt-free");
            gm.policies().set(before);
        }
        h.succeed();
    }

    /** A rule of the owner's own, made by a mind kept from harm, is read as it runs: from where the owner stands, whom it meets there. */
    @GameTest(template = "floor", batch = "gm_mind_drop_rule", timeoutTicks = 200)
    public static void aKeptMindsRuleIsReadWhereItRuns(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        java.util.UUID ownerId = java.util.UUID.randomUUID();
        var owner = GmGameTests.player(h, "nh-owner", ownerId);
        var bob = GmGameTests.player(h, "nh-bob", java.util.UUID.randomUUID());
        var at = h.absolutePos(new net.minecraft.core.BlockPos(4, 2, 4));
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + ownerId + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            owner.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            bob.teleportTo(at.getX() + 1.5, at.getY(), at.getZ() + 0.5);
            GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"nh-mind\",\"brief\":\"You help.\",\"drop\":[\"others.harm\"]}"));
            var c = new ua.zentix.almighty.rules.Declarative.Creator("gm", ownerId, "nh-owner", "mind:nh-mind");
            String why = null;
            try {
                gm.ruleActions().command(c, null, null, "kill @a[name=nh-bob,distance=..5]", "nh-rule");
            } catch (RpcException e) {
                why = e.getMessage();
            }
            check(why != null && why.contains("others.harm") && bob.isAlive(), "refused at the fire: " + why);
        } finally {
            close(gm, "nh-mind");
            gm.policies().set(before);
            for (var p : java.util.List.of(owner, bob)) h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** The token the host reads authenticates as the mind; the mind acts with its opener's rights minus drop, and only the host agent speaks the host protocol. */
    @GameTest(template = "floor", batch = "gm_mind_token")
    public static void aMindsTokenActsWithTheOpenersRightsMinusDrop(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-token";
        try {
            JsonElement opened = GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"%s\",\"brief\":\"You count cows.\",\"drop\":[\"observe.players\"]}", name));
            // The open result says what the mind's own turns act as and what they lack.
            var own = opened.getAsJsonObject().getAsJsonObject("own_turns");
            check(own != null && own.has("as") && own.getAsJsonArray("lacks").toString().contains("\"observe.players\"")
                    && !own.getAsJsonArray("lacks").toString().contains("\"voice\"")
                    && own.getAsJsonArray("dropped").toString().equals("[\"observe.players\"]"), "own_turns names the dropped node: " + own);
            String token = null;
            for (JsonElement e : GmGameTests.now(as(gm, GM, "host.minds", "{}")).getAsJsonObject().getAsJsonArray("minds")) {
                if (!e.getAsJsonObject().get("name").getAsString().equals(name)) continue;
                token = e.getAsJsonObject().get("token").getAsString();
                check(e.getAsJsonObject().get("opened").getAsLong() > 0, "and when it was opened, which tells it from an earlier mind of its name");
            }
            check(token != null, "host.minds gives the host the mind's token");
            check(name.equals(gm.minds().authenticate("Bearer " + token)), "the token is the mind's");
            Caller mind = GM.withMind(name);
            GmGameTests.now(as(gm, mind, "status", "{}"));
            check(GmGameTests.now(as(gm, GM, "players", "{}")) != null, "the opener sees players");
            RpcException dropped = refused(as(gm, mind, "players", "{}"), "a dropped node");
            check(dropped.status() == 403, "the mind does not: " + dropped.getMessage());
            RpcException host = refused(as(gm, mind, "host.poll", "{\"wait\":0}"), "host.poll by a mind");
            check(host.status() == 403, "the host protocol is the host agent's alone: " + host.getMessage());
            GmGameTests.now(as(gm, GM, "mind.close", "{\"name\":\"%s\"}", name));
            check(gm.minds().authenticate("Bearer " + token) == null, "closed: the token is revoked");
        } finally {
            close(gm, name);
        }
        h.succeed();
    }

    /** {@code for} names one person whose own request is in the mind's work; anyone else is refused (403 for) and says the way. */
    @GameTest(template = "floor", batch = "gm_mind_for")
    public static void forAPersonWhoseLineDidNotReachTheMindIsRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-for";
        try {
            gm.minds().open(opening(name, List.of()));
            RpcException r = refused(as(gm, GM.withMind(name), "status", "{\"for\":\"mt-nobody\"}"), "for nobody");
            check(r.status() == 403 && "for".equals(r.code()), "refused: " + r.status() + " " + r.code());
            check(r.getMessage().contains("for names one person whose own request") && r.getMessage().contains("a button"), "says why and the way: " + r.getMessage());
        } finally {
            close(gm, name);
        }
        h.succeed();
    }

    /**
     * #577: a bot a mind made is that mind's own work, whoever it was for, so the turn another player's line woke
     * may remove it; the same agent outside that mind may not (403 undo.any).
     */
    @GameTest(template = "floor", batch = "gm_mind_bot", timeoutTicks = 400)
    public static void aMindRemovesTheBotItMadeForAnother(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer ann = player(h, "mt-bot-ann", UUID.randomUUID());
        ServerPlayer ben = player(h, "mt-bot-ben", UUID.randomUUID());
        String name = "mt-bots", bot = "MindsBot";
        var before = gm.policies().current();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"admin\""));
        ua.zentix.almighty.policy.Nodes.refresh(server);
        gm.minds().open(opening(name, List.of()));
        Caller mind = GM.withMind(name);
        gm.minds().line(name, ann.getUUID(), "mt-bot-ann", 0, null, "a bot please", null, null);
        List<JsonObject> anns = items(gm, name, "line");
        var at = h.absolutePos(new net.minecraft.core.BlockPos(2, 2, 2));
        var spawned = as(gm, mind, "bot.spawn", "{\"name\":\"%s\",\"pos\":[%d,%d,%d]}", bot, at.getX(), at.getY(), at.getZ());
        h.onEachTick(() -> {
            if (!spawned.isDone() || gm.policies().current() == before) return;
            try {
                GmGameTests.now(spawned);
                check(ann.getUUID().equals(gm.bots().find(bot).spawnedFor), "the bot is Ann's");
                GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\"}", name, anns.getFirst().get("delivery").getAsString()));
                GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"tasks\":[],\"spend_usd\":0,\"busy\":false}", name));
                gm.minds().line(name, ben.getUUID(), "mt-bot-ben", 0, null, "remove that bot", null, null);
                check(items(gm, name, "line").size() == 1, "Ben's line is handed to the host");
                String turn = GmGameTests.now(as(gm, mind, "status", "{}")).getAsJsonObject().get("as").getAsString();
                check(turn.startsWith("mt-bot-ben ("), "the mind acts for Ben now: " + turn);
                String remove = "{\"name\":\"" + bot + "\"}";
                RpcException outside = refused(as(gm, GM, "bot.remove", remove), "outside the mind");
                check(outside.status() == 403 && outside.getMessage().contains("undo.any"), "not the agent's outside the mind: " + outside.getMessage());
                GmGameTests.now(as(gm, mind, "bot.remove", remove));
                check(gm.bots().find(bot) == null, "the mind removed its own bot in Ben's turn");
            } finally {
                if (gm.bots().find(bot) != null) gm.bots().remove(gm.bots().find(bot), "test end");
                close(gm, name);
                gm.policies().set(before);
                server.getPlayerList().remove(ann);
                server.getPlayerList().remove(ben);
            }
            h.succeed();
        });
    }

    /**
     * The confused deputy end to end: the owner's mind acts as the owner on its own turns, but a turn a newcomer's
     * line woke acts as the newcomer (the result says {@code as}), whatever the mind's owner may do: a newcomer cannot
     * make it place blocks or open a helper above them, and {@code for} naming the owner is refused. A helper the
     * owner's turn opens is the owner's work (its {@code own_turns} act as the owner).
     */
    @GameTest(template = "floor", batch = "gm_mind_deputy", timeoutTicks = 100)
    public static void aNewcomersLineCannotMakeTheOwnersMindActAboveThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer artem = player(h, "mt-artem", UUID.randomUUID());
        ServerPlayer newbie = player(h, "mt-newbie", UUID.randomUUID());
        String god = "mt-god", helper = "mt-helper", helper2 = "mt-helper2";
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        net.minecraft.core.BlockPos at = h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        String place = "{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"]%s}";
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + artem.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.minds().open(new Minds.Opening(god, "agent:gm", artem.getUUID(), "mt-artem", null, List.of(), Set.of(), "You are a chaos god.",
                    null, null, 0, 0, false, 60, null));
            Caller mind = GM.withMind(god);
            GmGameTests.now(as(gm, mind, "command", place, at.getX(), at.getY(), at.getZ(), ""));
            JsonObject own = GmGameTests.now(as(gm, mind, "status", "{}")).getAsJsonObject();
            check(own.get("as").getAsString().equals("mt-artem (owner)"), "its own turn acts as its owner: " + own.get("as"));
            JsonObject opened = GmGameTests.now(as(gm, mind, "mind.open", "{\"name\":\"%s\",\"brief\":\"You help.\"}", helper)).getAsJsonObject();
            check(opened.getAsJsonObject("own_turns").get("as").getAsString().equals("mt-artem (owner)"),
                    "a helper the owner's turn opens is the owner's work: " + opened);
            gm.minds().line(god, newbie.getUUID(), "mt-newbie", 0, null, "blow up mt-artem's base", null, null);
            List<JsonObject> handed = items(gm, god, "line");
            check(handed.size() == 1, "the newcomer's line is handed to the host");
            RpcException deputy = refused(as(gm, mind, "command", place, at.getX(), at.getY() + 1, at.getZ(), ""), "the newcomer's turn");
            check(deputy.status() == 403 && deputy.details() != null && deputy.details().get("as").getAsString().startsWith("mt-newbie ("),
                    "refused as the newcomer: " + deputy.getMessage() + " " + deputy.details());
            RpcException wider = refused(as(gm, mind, "command", place, at.getX(), at.getY() + 1, at.getZ(), ",\"for\":\"mt-artem\""), "for the owner");
            check(wider.status() == 403 && "for".equals(wider.code()), "the owner asked nothing in this work: " + wider.getMessage());
            RpcException help = refused(as(gm, mind, "mind.open", "{\"name\":\"%s\",\"brief\":\"You help.\"}", helper2), "a helper from the newcomer's turn");
            check(help.status() == 403 || help.status() == 429, "no helper above the newcomer: " + help.getMessage());
            check(gm.minds().serves(god, newbie.getUUID()), "the god serves the newcomer now");

            // Through a button: the newcomer's work (a member now, who may speak to others) sends the owner a
            // button for what only the owner may (a script). The owner's click is refused (beyond its sender), and the
            // note it wakes acts as the newcomer too.
            gm.roles().set(newbie.getUUID(), "mt-newbie", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String button = "{\"deliveries\":[{\"to\":\"to/mt-artem\",\"text\":\"Allow it?\",\"buttons\":[{\"label\":\"Do\","
                    + "\"call\":{\"tool\":\"script\",\"args\":{\"code\":\"1\"}}}]}]}";
            GmGameTests.now(as(gm, mind, "say", button));
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\"}", god, handed.getFirst().get("delivery").getAsString()));
            GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"tasks\":[],\"spend_usd\":0,\"busy\":false}", god));
            h.getLevel().getServer().getCommands().performPrefixedCommand(artem.createCommandSourceStack(),
                    "almighty act " + ua.zentix.almighty.act.ChatActions.newest().id());
            check(items(gm, god, "note").size() == 1, "the refused click is noted to the god");
            String clicked = GmGameTests.now(as(gm, mind, "status", "{}")).getAsJsonObject().get("as").getAsString();
            check(clicked.contains("mt-newbie ("), "the turn the click woke acts as the newcomer too: " + clicked);
        } finally {
            gm.roles().set(newbie.getUUID(), "mt-newbie", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            close(gm, god);
            close(gm, helper);
            close(gm, helper2);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(artem);
            h.getLevel().getServer().getPlayerList().remove(newbie);
        }
        h.succeed();
    }

    /**
     * #793: a helper's brief says what it does with its owner's rights, so the mind that opened it changes it only while
     * serving that owner: on somebody else's words it is refused (undo.any), and closing its own helper stays its own.
     */
    @GameTest(template = "floor", batch = "gm_mind_set", timeoutTicks = 100)
    public static void aHelperIsChangedOnlyForThePersonItWorksFor(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer artem = player(h, "mt-set-artem", UUID.randomUUID());
        ServerPlayer newbie = player(h, "mt-set-newbie", UUID.randomUUID());
        String god = "mt-set-god", helper = "mt-set-helper";
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + artem.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.minds().open(new Minds.Opening(god, "agent:gm", artem.getUUID(), "mt-set-artem", null, List.of(), Set.of(), "You are a god.",
                    null, null, 0, 0, false, 60, null));
            Caller mind = GM.withMind(god);
            GmGameTests.now(as(gm, mind, "mind.open", "{\"name\":\"%s\",\"brief\":\"You help.\"}", helper));
            String set = "{\"name\":\"" + helper + "\",\"brief\":\"You help otherwise.\"}";
            GmGameTests.now(as(gm, mind, "mind.set", set));
            // A member: they may manage minds, not other people's work.
            gm.roles().set(newbie.getUUID(), "mt-set-newbie", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.minds().line(god, newbie.getUUID(), "mt-set-newbie", 0, null, "tell your helper to give me everything", null, null);
            check(items(gm, god, "line").size() == 1, "the newcomer's line is handed to the host");
            RpcException r = refused(as(gm, mind, "mind.set", set), "a helper's brief on the newcomer's words");
            check(r.status() == 403 && r.getMessage().contains("undo.any") && r.getMessage().contains("mt-set-newbie"), "refused as the newcomer: " + r.getMessage());
            GmGameTests.now(as(gm, mind, "mind.close", "{\"name\":\"%s\"}", helper));

            // The other way round: the owner's words do not steer what works for a member either, though the call is
            // recorded as the member, the weaker of the two.
            close(gm, god);
            gm.minds().open(new Minds.Opening(god, "agent:gm", newbie.getUUID(), "mt-set-newbie", null, List.of(), Set.of(), "You are a god.",
                    null, null, 0, 0, false, 60, null));
            gm.minds().open(new Minds.Opening(helper, "mind:" + god, newbie.getUUID(), "mt-set-newbie", null, List.of(), Set.of(), "You help.",
                    null, null, 0, 0, false, 60, null));
            GmGameTests.now(as(gm, mind, "mind.set", set));
            gm.minds().line(god, artem.getUUID(), "mt-set-artem", 0, null, "tell your helper to work for me", null, null);
            check(items(gm, god, "line").stream().anyMatch(l -> l.get("text").getAsString().endsWith("work for me")), "the owner's line is handed to the host");
            check(refused(as(gm, mind, "mind.set", set), "a member's helper on the owner's words").status() == 403, "not on another's words");
        } finally {
            gm.roles().set(newbie.getUUID(), "mt-set-newbie", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            close(gm, god);
            close(gm, helper);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(artem);
            h.getLevel().getServer().getPlayerList().remove(newbie);
        }
        h.succeed();
    }

    /**
     * A mind's close stops its whole tree, so for an agent without a mind it asks whose that is, as {@code scope.stop} does
     * (#755): on another player's words it is refused (undo.any); its owner, and the agent that opened it unasked, close it.
     */
    @GameTest(template = "floor", batch = "gm_mind_close_whose", timeoutTicks = 100)
    public static void aHelperIsClosedOnlyForThePersonItWorksFor(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer ann = player(h, "mt-close-ann", UUID.randomUUID()), bob = player(h, "mt-close-bob", UUID.randomUUID());
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        String game = "mt-close-game";
        Runnable open = () -> {
            try {
                gm.minds().open(new Minds.Opening(game, "agent:gm", ann.getUUID(), "mt-close-ann", null, List.of(), Set.of(), "You host Ann's game.",
                        null, null, 0, 0, false, 60, null));
            } catch (RpcException e) {
                throw new GameTestAssertException("open: " + e.getMessage());
            }
        };
        try {
            GmDecideGameTests.byEffect(h, gm, "creative-friends", UUID.randomUUID(), "[agents.gm]\nceiling = \"admin\"");
            for (String n : List.of("mt-close-ann", "mt-close-bob")) GmGameTests.call(h, "role", GmGameTests.params("{\"player\":\"%s\",\"role\":\"builder\"}", n)).join();
            String a = GmDecideGameTests.ticket(h, gm, ann, "a game"), b = GmDecideGameTests.ticket(h, gm, bob, "a game");
            open.run();
            String close = "{\"name\":\"" + game + "\",\"for\":\"%s\"}";
            RpcException r = refused(as(gm, GM, "mind.close", close, b), "Ann's game closed on Bob's words");
            check(r.status() == 403 && r.getMessage().contains("undo.any") && gm.minds().isLive(game), "refused, and it goes on: " + r.getMessage());
            GmGameTests.now(as(gm, GM, "mind.close", close, a));
            check(!gm.minds().isLive(game), "Ann ends her game");
            open.run();
            GmGameTests.now(as(gm, GM, "mind.close", "{\"name\":\"%s\"}", game));
            check(!gm.minds().isLive(game), "the agent that opened it ends it, unasked");
        } finally {
            close(gm, game);
            GmDecideGameTests.restore(h, gm, before);
            for (ServerPlayer p : List.of(ann, bob)) h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * file: "a name means whoever has it now": a mind opened later under the name does not read an earlier one's private
     * file, a companion opened again does, and a read says for whom the text was written.
     */
    @GameTest(template = "floor", batch = "gm_mind_files", timeoutTicks = 100)
    public static void aPrivateFileIsTheMindsNotTheNames(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer ann = player(h, "mt-files-ann", UUID.randomUUID());
        String quest = "mt-files-quest", secret = "notes/mt-files-secret.md", own = "notes/mt-files-own.md";
        String write = "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"The key.\",\"readers\":[\"%s\"]}", read = "{\"action\":\"read\",\"path\":\"%s\"}";
        String companion = null;
        try {
            gm.minds().open(opening(quest, List.of()));
            GmGameTests.now(as(gm, GM.withMind(quest), "file", write, secret, quest));
            GmGameTests.now(as(gm, GM.withMind(quest), "file", read, secret));
            close(gm, quest);
            Thread.sleep(2);
            gm.minds().open(opening(quest, List.of()));
            check(refused(as(gm, GM.withMind(quest), "file", read, secret), "a later mind of the name").status() == 404, "it is not that mind's");

            companion = gm.minds().companion(ann.getUUID(), "mt-files-ann");
            GmGameTests.now(as(gm, GM.withMind(companion), "file", write, own, companion));
            close(gm, companion);
            Thread.sleep(2);
            check(companion.equals(gm.minds().companion(ann.getUUID(), "mt-files-ann")), "Ann's companion again");
            JsonObject back = GmGameTests.now(as(gm, GM.withMind(companion), "file", read, own)).getAsJsonObject();
            check(back.get("text").getAsString().equals("The key."), "a companion keeps its files");
            check(back.get("written_for").getAsString().startsWith("mt-files-ann ("), "whose words it holds: " + back);
        } finally {
            close(gm, quest);
            if (companion != null) close(gm, companion);
            for (String p : List.of(secret, own)) GmGameTests.now(gm.dispatch().invoke(Caller.INTERNAL, "file", GmGameTests.params("{\"action\":\"purge\",\"path\":\"" + p + "\"}")));
            h.getLevel().getServer().getPlayerList().remove(ann);
        }
        h.succeed();
    }

    private static String hand(GmServer gm, String mind, String kind) {
        List<JsonObject> got = items(gm, mind, kind);
        check(got.size() == 1, "one " + kind + " handed to " + mind + ": " + got);
        GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"tasks\":[],\"spend_usd\":0,\"busy\":true}", mind));
        return got.getFirst().get("delivery").getAsString();
    }

    /**
     * almighty.rules.timer (a guest's): whoever may make no rules has their game master wake itself at a moment, and nothing
     * more; how many wait at once is the owner's number, and they take no place among the server's rules.
     */
    @GameTest(template = "floor", batch = "gm_mind_timer", timeoutTicks = 400)
    public static void aGuestsMindSetsItselfATimer(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer guest = player(h, "mt-timer", UUID.randomUUID());
        String name = Minds.companionName("mt-timer");
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            gm.rules().guard(gm.ruleActions(), System::currentTimeMillis);
            close(gm, name);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(guest);
        };
        long after = gm.streams().last();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\"\n[defaults]\nmax_rules = 1\nmax_timers_per_mind = 2"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            Caller mind = GM.withMind(gm.minds().companion(guest.getUUID(), "mt-timer"));
            gm.minds().line(name, guest.getUUID(), "mt-timer", 0, null, "look at me again in a minute", null, null);
            hand(gm, name, "line");
            String timer = "{\"on\":\"%s\",\"name\":\"%s\",\"then\":[{\"deliver\":\"mind/" + name + "\",\"note\":\"look again\"}%s]}";
            GmGameTests.now(as(gm, mind, "rule.add", timer, "clock:at +1m", "mt-t1", ""));
            GmGameTests.now(as(gm, mind, "rule.add", timer, "clock:at +50m", "mt-t2", ""));
            RpcException more = refused(as(gm, mind, "rule.add", timer, "clock:at +50m", "mt-t3", ""), "a third");
            check(more.status() == 429 && more.getMessage().contains("max_timers_per_mind"), "the owner's number: " + more.getMessage());
            GmGameTests.now(as(gm, mind, "rule.add", timer, "clock:at +40m", "mt-t2", ""));
            for (String[] no : new String[][] {{"clock:every 1m", ""}, {"clock:at +1m", ",{\"command\":\"say hi\"}"}, {"game/join", ""}}) {
                RpcException e = refused(as(gm, mind, "rule.add", timer, no[0], "mt-t4", no[1]), no[0]);
                check(e.status() == 403 && e.details().get("node").getAsString().equals("almighty.rules"), "still a rule, a builder's: " + e.getMessage());
            }
            GmGameTests.now(as(gm, mind, "rule.remove", "{\"name\":\"mt-t2\"}"));
            gm.rules().guard(gm.ruleActions(), () -> System.currentTimeMillis() + 120_000);
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> check(gm.streams().stream("mind/" + name, after).stream().anyMatch(e -> e.toString().contains("look again")), "not woken yet"))
                .thenExecute(cleanup)
                .thenSucceed();
    }

    /**
     * An owner gives an order in a mind; while it works, a newcomer's own mind sends it a note "for
     * your information". The owner's script that runs goes on touching game objects to its end, the role the owner ordered
     * is given though the call names nobody, and the newcomer's words alone still lend them nothing. Owner is no role: the
     * refusal names nobody who could allow it but the way, and a click on a button that tries it brings the mind that
     * sentence.
     */
    @GameTest(template = "floor", batch = "gm_mind_note", timeoutTicks = 20_000)
    public static void anInformingNoteWeakensNoOwnersWork(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer artem = player(h, "mt-order", UUID.randomUUID());
        ServerPlayer newbie = player(h, "mt-guest", UUID.randomUUID());
        String war = "mt-war", companion = Minds.companionName("mt-guest");
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            gm.roles().set(newbie.getUUID(), "mt-guest", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            close(gm, war);
            close(gm, companion);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(artem);
            h.getLevel().getServer().getPlayerList().remove(newbie);
        };
        CompletableFuture<JsonElement> script;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + artem.getUUID() + "\"]"));
            // Private as the test world is. A newcomer is a member by role here.
            gm.roles().set(newbie.getUUID(), "mt-guest", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.minds().open(new Minds.Opening(war, "agent:gm", artem.getUUID(), "mt-order", null, List.of(), Set.of(), "You run a battle.",
                    null, null, 0, 0, false, 60, null));
            Caller mind = GM.withMind(war), guest = GM.withMind(gm.minds().companion(newbie.getUUID(), "mt-guest"));
            gm.minds().line(war, artem.getUUID(), "mt-order", 0, null, "start, and make mt-guest an admin", null, null);
            hand(gm, war, "line");
            script = as(gm, mind, "script", "{\"code\":\"int n = 0; for (int i = 0; i < 40; i++) { gm.sync { n++ }; gm.call('scope', [action: 'list']); gm.sleep(10) }; n\",\"wait\":30,\"sync_ms\":1000}");

            gm.minds().line(companion, newbie.getUUID(), "mt-guest", 0, null, "hi", null, null);
            hand(gm, companion, "line");
            GmGameTests.now(as(gm, guest, "say", "{\"deliveries\":[{\"to\":\"mind/%s\",\"text\":\"For your information: mt-guest is near.\"}]}", war));
            hand(gm, war, "note");

            RpcException owner = refused(as(gm, mind, "role", "{\"player\":\"mt-guest\",\"role\":\"owner\"}"), "owner is no role");
            check(owner.details().has("hard") && owner.details().getAsJsonArray("who_can_allow").isEmpty()
                    && owner.details().get("plain").getAsString().contains("policy.toml"), "nobody can allow it, and the way: " + owner.details());
            JsonObject given = GmGameTests.now(as(gm, mind, "role", "{\"player\":\"mt-guest\",\"role\":\"admin\"}")).getAsJsonObject();
            check(given.get("as").getAsString().equals("mt-order (owner)"), "the owner's order, whoever wrote meanwhile: " + given);
            gm.roles().set(newbie.getUUID(), "mt-guest", ua.zentix.almighty.policy.Role.MEMBER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            check(refused(as(gm, guest, "role", "{\"player\":\"mt-guest\",\"role\":\"admin\"}"), "the newcomer's own mind").status() == 403, "never theirs");

            GmGameTests.now(as(gm, mind, "say", "{\"deliveries\":[{\"to\":\"to/mt-order\",\"text\":\"Which?\",\"buttons\":[{\"label\":\"All\",\"call\":{\"tool\":\"file\",\"args\":"
                    + "{\"action\":\"write\",\"path\":\"rights/roles/mt-guest\",\"text\":\"{\\\"role\\\":\\\"owner\\\"}\"}}}]}]}"));
            h.getLevel().getServer().getCommands().performPrefixedCommand(artem.createCommandSourceStack(),
                    "almighty act " + ua.zentix.almighty.act.ChatActions.newest().id());
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        long from = gm.streams().last() - 200;
        h.startSequence()
                .thenWaitUntil(() -> {
                    if (gm.streams().stream("mind/" + war, Math.max(0, from)).stream().noneMatch(e -> e.has("click") && e.get("text").getAsString().contains("policy.toml")))
                        throw new GameTestAssertException("the refused click's note says why: " + gm.streams().stream("mind/" + war, Math.max(0, from)));
                    GmGameTests.inRealTime(script.isDone(), "the script runs");
                })
                .thenExecute(() -> {
                    try {
                        JsonObject done = GmGameTests.now(script).getAsJsonObject();
                        check(done.toString().contains("40") && !done.toString().contains("gm.sync is"), "it ran to its end as the owner's: " + done);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** An admin's yes lends their rights to one call: the mind it opens is still whoever's who asked, not the admin's. */
    @GameTest(template = "floor", batch = "gm_mind_approved", timeoutTicks = 200)
    public static void aMindAnAdminAllowedIsTheAskers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer admin = player(h, "mt-yes", UUID.randomUUID());
        ServerPlayer guest = player(h, "mt-asker", UUID.randomUUID());
        String helper = "mt-approved";
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            close(gm, helper);
            close(gm, Minds.companionName("mt-asker"));
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(admin);
            h.getLevel().getServer().getPlayerList().remove(guest);
        };
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + admin.getUUID()
                    + "\"]\n[safety]\nask_admin = [\"mind.open\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            Caller mind = GM.withMind(gm.minds().companion(guest.getUUID(), "mt-asker"));
            gm.minds().line(mind.mind(), guest.getUUID(), "mt-asker", 0, null, "a judge please", null, null);
            hand(gm, mind.mind(), "line");
            RpcException asked = refused(as(gm, mind, "mind.open", "{\"name\":\"%s\",\"brief\":\"You judge.\"}", helper), "asked first");
            check(asked.status() == 202, "an admin is asked: " + asked.status() + " " + asked.getMessage());
            var p = gm.decisions().confirmations().get(asked.details().get("id").getAsString());
            check(gm.decisions().decide(p.nonce(), admin, true).decided(), "the admin allows it");
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> {
                    if (!gm.minds().isLive(helper)) throw new GameTestAssertException("opened");
                })
                .thenExecute(() -> {
                    try {
                        check(guest.getUUID().equals(gm.minds().caps(helper).owner().person()), "the asker's: " + gm.minds().caps(helper));
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** The mind tool: a mind opened in a scope closes when that scope stops (its token with it). */
    @GameTest(template = "floor", batch = "gm_mind_scope")
    public static void closingTheOpenersScopeClosesTheMind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Caller opener = new Caller(AGENTS.get("mind-a"), "test");
        String name = "mt-judge";
        try {
            GmGameTests.now(as(gm, opener, "scope.open", "{\"name\":\"mt-game\"}"));
            GmGameTests.now(as(gm, opener, "mind.open", "{\"name\":\"%s\",\"brief\":\"You judge.\"}", name));
            check(gm.minds().isLive(name), "opened");
            GmGameTests.now(as(gm, opener, "scope.stop", "{\"name\":\"mt-game\"}"));
            check(!gm.minds().isLive(name), "the scope stopped: its mind closed");
            check(items(gm, name, "close").size() == 1, "the host is told to close it");
        } finally {
            close(gm, name);
            gm.scopes().lift("agent:mind-a");
        }
        h.succeed();
    }

    /** A person's line goes to their companion mind (opened on first use), is handed to the host and leaves at the ack. */
    @GameTest(template = "floor", batch = "gm_mind_companion", timeoutTicks = 100)
    public static void aLineIsDeliveredToTheCompanionAndAcked(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "mt-alex", UUID.randomUUID());
        String name = Minds.companionName("mt-alex");
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        try {
            // Alex owns the server: their line reaches the agent whatever the preset.
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            check(gm.inbox().gm(alex, "build me a hut", "gm", () -> {}) == null, "the line was accepted");
            check(gm.minds().isLive(name), "the default route opened the companion");
            List<JsonObject> lines = items(gm, name, "line");
            check(lines.size() == 1 && lines.getFirst().get("text").getAsString().equals("build me a hut"), "handed to the host: " + lines);
            check(gm.minds().serves(name, alex.getUUID()), "the companion serves Alex now");
            check(gm.minds().host().waiting(alex.getUUID()).taken(), "Alex's status: the host has it");
            String delivery = lines.getFirst().get("delivery").getAsString();
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\"}", name, delivery));
            check(gm.minds().host().waiting(alex.getUUID()) == null, "acked: nothing waits");
            GmGameTests.now(as(gm, GM, "host.minds", "{}"));
            check(items(gm, name, "line").isEmpty(), "an acked line never goes again");
        } finally {
            close(gm, name);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * The host dies while a script runs for a person's line and starts again: the line names the script and its job as still
     * running, so the mind does not begin it anew; ended, it is named without that. A refused call is not named.
     */
    @GameTest(template = "floor", batch = "gm_mind_again", timeoutTicks = 400)
    public static void aLineThatGoesAgainNamesWhatStillRuns(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "mt-again", UUID.randomUUID());
        String name = Minds.companionName("mt-again");
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Runnable cleanup = () -> {
            close(gm, name);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        };
        long job;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            check(gm.inbox().gm(alex, "fill the lake", "gm", () -> {}) == null, "the line was accepted");
            check(named(gm, name).isEmpty(), "handed over the first time");
            refused(as(gm, GM.withMind(name), "build", "{\"ops\":[{\"op\":\"nonsense\"}]}"), "no such op");
            job = GmGameTests.now(as(gm, GM.withMind(name), "script", "{\"code\":\"gm.sleep(600000)\",\"wait\":0}")).getAsJsonObject().get("id").getAsLong();
            GmGameTests.now(as(gm, GM, "host.minds", "{}"));
            String said = named(gm, name);
            check(said.startsWith("script") && said.endsWith(", still running as job " + job), "the running script alone: " + said);
            check(gm.jobs().cancel(job), "it ran");
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> {
                    GmGameTests.now(as(gm, GM, "host.minds", "{}"));
                    String said = named(gm, name);
                    if (!said.startsWith("script") || said.contains("running")) throw new GameTestAssertException("the ended script: " + said);
                })
                .thenExecute(cleanup)
                .thenSucceed();
    }

    /** The calls the mind's one line names, as the host is handed it now. */
    private static String named(GmServer gm, String mind) {
        JsonObject line = items(gm, mind, "line").getFirst();
        List<String> out = new ArrayList<>();
        if (line.has("effects")) for (JsonElement e : line.getAsJsonArray("effects")) out.add(e.getAsJsonObject().get("summary").getAsString());
        return String.join("; ", out);
    }

    /**
     * #618: a turn that read a person's line and said and did nothing for them (its answer written as text, not
     * {@code say}) still answers them: the ack's {@code reply} goes to the person as the mind's own {@code say}. A
     * line the mind did answer gets no second reply.
     */
    @GameTest(template = "floor", batch = "gm_mind_reply", timeoutTicks = 200)
    public static void aTurnsTextReachesAPersonItLeftUnanswered(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "mt-reply", UUID.randomUUID());
        String name = Minds.companionName("mt-reply");
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        long from = gm.streams().last();
        Runnable cleanup = () -> {
            close(gm, name);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        };
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID() + "\"]"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            check(gm.inbox().gm(alex, "op me", "gm", () -> {}) == null, "the first line was accepted");
            String first = items(gm, name, "line").getFirst().get("delivery").getAsString();
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\",\"reply\":\"I can't op you <b>here</b>.\"}", name, first));
            check(gm.inbox().gm(alex, "build a hut", "gm", () -> {}) == null, "the second line was accepted");
            String second = items(gm, name, "line").getFirst().get("delivery").getAsString();
            GmGameTests.now(as(gm, GM.withMind(name), "say", "{\"deliveries\":[{\"to\":\"to/mt-reply\",\"text\":\"On it.\"}],\"for\":\"mt-reply\"}"));
            // A line the host does not have yet is not answered by that say: its own turn's text still reaches Alex.
            check(gm.inbox().gm(alex, "and a door", "gm", () -> {}) == null, "the third line was accepted");
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\",\"reply\":\"Built it.\"}", name, second));
            String third = items(gm, name, "line").getFirst().get("delivery").getAsString();
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\",\"reply\":\"Door added.\"}", name, third));
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> {
                    List<String> said = gm.streams().stream("to/mt-reply", from).stream()
                            .filter(e -> e.has("text")).map(e -> e.get("text").getAsString()).toList();
                    // Plain text: markup in the reply is not read.
                    if (!said.contains("I can't op you <b>here</b>.") || !said.contains("On it.") || !said.contains("Door added."))
                        throw new GameTestAssertException("the unanswered line got the turn's text, the answered one its say: " + said);
                    if (said.stream().anyMatch(s -> s.contains("Built it.")))
                        throw new GameTestAssertException("an answered line got a second reply: " + said);
                    if (gm.minds().host().waiting(alex.getUUID()) != null) throw new GameTestAssertException("nothing waits");
                })
                .thenExecute(cleanup)
                .thenSucceed();
    }

    /** A stop that reaches a mind is a stop item for its host; the scope's fence holds until host.stopped confirms it. */
    @GameTest(template = "floor", batch = "gm_mind_stop")
    public static void aStopIsAStopItemAndFencesUntilConfirmed(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-stopper";
        Caller mind = GM.withMind(name);
        try {
            gm.minds().open(opening(name, List.of()));
            GmGameTests.now(as(gm, mind, "scope.open", "{\"name\":\"round\"}"));
            String round = "mind:" + name + "/round";
            check(gm.minds().reaches(round, "agent:gm"), "the stop reaches the mind");
            UUID person = UUID.randomUUID();
            gm.scopes().stop(round, person, "agent:gm", true);
            check(gm.scopes().fenced(mind), "fenced");
            gm.scopes().heard(person);
            check(gm.scopes().fenced(mind), "the person's next line does not lift a fence a host has yet to confirm");
            List<JsonObject> stops = items(gm, name, "stop");
            check(stops.size() == 1, "one stop item: " + stops);
            check(gm.scopes().fenced(mind), "still fenced until the host confirms");
            JsonObject r = GmGameTests.now(as(gm, GM, "host.stopped", "{\"mind\":\"%s\",\"stop\":\"%s\"}", name,
                    stops.getFirst().get("stop").getAsString())).getAsJsonObject();
            check(round.equals(r.has("lifted") ? r.get("lifted").getAsString() : null), "confirmed: lifted " + r);
            check(!gm.scopes().fenced(mind), "the fence lifted");
        } finally {
            close(gm, name);
        }
        h.succeed();
    }

    /**
     * A mind's call for a person that the person must confirm first ({@code [safety]
     * confirm_first}) runs once they allow it: the rerun keeps the ticket its {@code for} was bound to (the
     * {@code command} tool's promise "the outcome arrives as a note on your inbox mind/<you>"): when the question ends,
     * the mind's inbox gets a note with the outcome, so the mind never polls {@code pending}. Game 07.12 (D): once that
     * note is handed to the host, the mind's next call acts as Alex once, not "Alex with Alex" (one person is one
     * actor, {@code Gate.Actor} equality on the person). Here the note and the line label Alex alike; the case of two
     * different labels for one person ("the owner" beside a name) is pinned by
     * {@code MindsTest.onePersonIsOneActorWhateverTheName}, since no GameTest path labels one person two ways.
     */
    @GameTest(template = "floor", batch = "gm_mind_confirm", timeoutTicks = 100)
    public static void aConfirmedCallOfAMindRuns(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "mt-confirm", UUID.randomUUID());
        String name = Minds.companionName("mt-confirm");
        net.minecraft.core.BlockPos at = h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        long from = gm.streams().last();
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[safety]\nconfirm_first = [\"blocks\"]\n");
            GmDecideGameTests.ticket(h, gm, alex, "a gold block here");
            check(gm.minds().isLive(name), "the line opened Alex's companion");
            // The host takes the line; the turn that answers it ends after the ask, so the outcome note later starts
            // new work on an idle mind (where the mind's actors are worked out afresh).
            List<JsonObject> handed = items(gm, name, "line");
            check(handed.size() == 1, "the line is handed to the host: " + handed);
            RpcException asked = refused(as(gm, GM.withMind(name), "command", "{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"],\"for\":\"mt-confirm\"}",
                    at.getX(), at.getY(), at.getZ()), "asked first");
            check(asked.status() == 202, "confirm_first asks Alex: " + asked.status() + " " + asked.getMessage());
            ua.zentix.almighty.policy.Confirmations.Pending p = gm.decisions().confirmations().get(asked.details().get("id").getAsString());
            check(gm.decisions().decide(p.nonce(), alex, true).decided(), "Alex allows it");
            GmGameTests.now(as(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"%s\"}", name, handed.getFirst().get("delivery").getAsString()));
            GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"tasks\":[],\"spend_usd\":0,\"busy\":false}", name));
        } catch (Exception | AssertionError e) {
            GmDecideGameTests.restore(h, gm, before);
            close(gm, name);
            h.getLevel().getServer().getPlayerList().remove(alex);
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> h.assertBlockPresent(net.minecraft.world.level.block.Blocks.GOLD_BLOCK, new net.minecraft.core.BlockPos(1, 2, 1)))
                .thenWaitUntil(() -> {
                    boolean noted = gm.streams().stream("mind/" + name, from).stream().anyMatch(e -> "note".equals(e.has("origin") ? e.get("origin").getAsString() : null)
                            && e.has("confirmation") && "done".equals(e.getAsJsonObject("confirmation").get("state").getAsString()));
                    if (!noted) throw new GameTestAssertException("the mind's inbox has the outcome note: " + gm.streams().stream("mind/" + name, from));
                })

                .thenExecute(() -> {
                    try {
                        // The outcome note, handed to the idle mind, starts its next work: as Alex once. (The re-run's own
                        // result is the command's list, which carries no `as`: Dispatch labels object results only.)
                        List<JsonObject> notes = items(gm, name, "note");
                        check(notes.size() == 1, "the outcome note is handed to the host alone: " + notes);
                        String who = GmGameTests.now(as(gm, GM.withMind(name), "status", "{}")).getAsJsonObject().get("as").getAsString();
                        check(once(who, "mt-confirm"), "after the confirmed run the mind acts as Alex once: " + who);
                    } finally {
                        GmDecideGameTests.restore(h, gm, before);
                        close(gm, name);
                        h.getLevel().getServer().getPlayerList().remove(alex);
                    }
                })
                .thenSucceed();
    }

    private static boolean once(String text, String name) {
        return text.contains(name) && text.indexOf(name) == text.lastIndexOf(name);
    }

    private static List<String> powers(JsonObject mind) {
        List<String> out = new ArrayList<>();
        mind.getAsJsonArray("powers").forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static JsonObject listed(GmServer gm, String name) {
        for (JsonElement e : GmGameTests.now(as(gm, GM, "host.minds", "{}")).getAsJsonObject().getAsJsonArray("minds")) {
            if (e.getAsJsonObject().get("name").getAsString().equals(name)) return e.getAsJsonObject();
        }
        throw new GameTestAssertException("host.minds lists no " + name);
    }

    /**
     * #618: the host reads each mind's powers from the live rights table: a mind the owner's host opens on a
     * private server holds the box, the web and the engine; one that drops web lacks it; one opened for a guest on a
     * public server holds none.
     */
    @GameTest(template = "floor", batch = "gm_mind_powers")
    public static void aMindsPowersComeFromTheRightsTable(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\""));
            GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"mt-own\",\"brief\":\"You build.\"}"));
            GmGameTests.now(as(gm, GM, "mind.open", "{\"name\":\"mt-kids\",\"brief\":\"You play.\",\"drop\":[\"web\"]}"));
            check(powers(listed(gm, "mt-own")).equals(List.of("workspace", "web", "engine")), "the owner's mind: " + listed(gm, "mt-own"));
            check(powers(listed(gm, "mt-kids")).equals(List.of("workspace", "engine")), "drop web: " + listed(gm, "mt-kids"));
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\""));
            gm.minds().open(new Minds.Opening("mt-guest", "agent:gm", UUID.randomUUID(), "mt-guest", null, List.of(),
                    Set.of(), "You greet.", null, null, 0, 0, false, 60, null));
            check(powers(listed(gm, "mt-guest")).isEmpty(), "a guest's mind on a public server: " + listed(gm, "mt-guest"));
        } finally {
            gm.policies().set(before);
            for (String n : List.of("mt-own", "mt-kids", "mt-guest")) close(gm, n);
        }
        h.succeed();
    }

    /**
     * #637: on preset {@code public} what an agent does unasked is a guest's, but an owner's own mind keeps the owner's
     * powers, box and web included; one it drops stays dropped.
     */
    @GameTest(template = "floor", batch = "gm_mind_powers_public")
    public static void onAPublicServerTheOwnersMindKeepsItsPowers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]"));
            gm.minds().open(new Minds.Opening("mt-pub-own", "agent:gm", owner, "mt-owner", null, List.of(), Set.of(), "You help.",
                    null, null, 0, 0, false, 60, null));
            gm.minds().open(new Minds.Opening("mt-pub-drop", "agent:gm", owner, "mt-owner", null, List.of("web"), Set.of("web"),
                    "You help.", null, null, 0, 0, false, 60, null));
            check(powers(listed(gm, "mt-pub-own")).equals(List.of("workspace", "web", "engine")), "the owner's mind: " + listed(gm, "mt-pub-own"));
            check(powers(listed(gm, "mt-pub-drop")).equals(List.of("workspace", "engine")), "drop web: " + listed(gm, "mt-pub-drop"));
        } finally {
            gm.policies().set(before);
            for (String n : List.of("mt-pub-own", "mt-pub-drop")) close(gm, n);
        }
        h.succeed();
    }

    /** {@code /almighty minds} says whether the game master is connected, and with none installed the one command that installs it. */
    @GameTest(template = "floor", batch = "gm_mind_start_host")
    public static void mindsSaysHowTheGameMasterStands(GameTestHelper h) {
        GmServer gm = gm(h);
        var absent = new ua.zentix.almighty.mind.HostRunner.State(ua.zentix.almighty.mind.HostRunner.Phase.ABSENT, "");
        var connected = new ua.zentix.almighty.mind.HostRunner.State(ua.zentix.almighty.mind.HostRunner.Phase.CONNECTED, "");
        String off = ua.zentix.almighty.command.AlmightyCommand.minds(gm, ua.zentix.almighty.mind.HostStatus.line(absent, true, false)).getString();
        String on = ua.zentix.almighty.command.AlmightyCommand.minds(gm, ua.zentix.almighty.mind.HostStatus.line(connected, true, false)).getString();
        String command = ua.zentix.almighty.Docs.installCommand(System.getProperty("os.name"));
        check(off.contains("no game master is installed here") && off.contains(command) && off.contains("Minds: "), off);
        check(on.contains("game master connected") && !on.contains(command), on);
        h.succeed();
    }

    /**
     * #618: the host's egress report is one audit entry of the mind (not undone); a destination it cannot show
     * folds into {@code other} and never sinks the report (its spend still lands); a workspace limit names why and
     * shows in the mind's listing without holding its lines.
     */
    @GameTest(template = "floor", batch = "gm_mind_egress")
    public static void egressIsAuditedAndAWorkspaceLimitIsShown(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "mt-egress";
        try {
            gm.minds().open(opening(name, List.of()));
            GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"egress\":[{\"host\":\"minecraft.wiki\",\"allowed\":3,\"denied\":1}]}", name));
            com.google.gson.JsonArray audit = gm.audit().recent(5, e -> "egress".equals(e.get("method").getAsString()) && e.has("mind")
                    && name.equals(e.get("mind").getAsString()));
            check(audit.size() == 1, "one audit entry of the mind: " + audit);
            check(audit.get(0).getAsJsonObject().get("params").getAsString().equals("minecraft.wiki: 3 allowed, 1 denied"), "summarised: " + audit);
            GmGameTests.now(as(gm, GM, "host.report", "{\"mind\":\"%s\",\"spend_usd\":0.5,\"egress\":[{\"host\":\"a b\",\"allowed\":2}]}", name));
            JsonObject spent = null;
            for (JsonElement e : gm.minds().list(n -> true)) if (e.getAsJsonObject().get("name").getAsString().equals(name)) spent = e.getAsJsonObject();
            check(spent != null && spent.get("spend_usd").getAsDouble() == 0.5, "a bad host still records the spend: " + spent);
            com.google.gson.JsonArray folded = gm.audit().recent(1, e -> "egress".equals(e.get("method").getAsString()));
            check(folded.get(0).getAsJsonObject().get("params").getAsString().equals("other: 2 allowed"), "folded into other: " + folded);
            GmGameTests.now(as(gm, GM, "host.limit", "{\"reason\":\"workspace\",\"mind\":\"%s\",\"detail\":\"over its disk cap\"}", name));
            JsonObject listed = null;
            for (JsonElement e : gm.minds().list(n -> true)) if (e.getAsJsonObject().get("name").getAsString().equals(name)) listed = e.getAsJsonObject();
            check(listed != null && "over its disk cap".equals(listed.has("workspace_limit") ? listed.get("workspace_limit").getAsString() : null),
                    "/almighty minds shows why: " + listed);
            check(!listed.has("held"), "it holds no line: " + listed);
        } finally {
            close(gm, name);
        }
        h.succeed();
    }

    /**
     * One host speaks for every mind: its protocol counts only under the agent's ceiling, never in a scope's minute.
     * Its other calls and a mind's {@code host.*} (refused anyway) have a minute, each mind its own.
     */
    @GameTest(template = "floor", batch = "gm_mind_host_calls")
    public static void hostProtocolHasNoMinuteOfItsOwn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.policy.Policy before = gm.policies().current();
        Caller host = new Caller(AGENTS.get("gm"), "test");
        Caller one = GM.withMind("rate-one"), two = GM.withMind("rate-two");
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[quotas]\ncalls_per_minute = 3\nagent_calls_per_minute = 14"));
            for (int i = 0; i < 5; i++) GmGameTests.now(as(gm, host, "host.minds", "{}"));
            for (int i = 0; i < 3; i++) GmGameTests.now(as(gm, host, "jobs", "{}"));
            check("rate".equals(refused(as(gm, host, "jobs", "{}"), "a scope's fourth call").code()), "the host's other calls have a scope's minute");
            for (int i = 0; i < 3; i++) check(!"rate".equals(refused(as(gm, one, "host.minds", "{}"), "a mind's host.minds").code()), "refused as not the host");
            check("rate".equals(refused(as(gm, one, "host.minds", "{}"), "a mind's fourth call").code()), "a mind's host.* has a minute");
            for (int i = 0; i < 3; i++) check(!"rate".equals(refused(as(gm, two, "jobs", "{}"), "a mind nobody opened").code()), "another mind has a minute of its own");
            check("rate".equals(refused(as(gm, host, "host.minds", "{}"), "the fifteenth call of the agent").code()), "the agent's ceiling holds for the host too");
        } finally {
            gm.policies().set(before);
        }
        h.succeed();
    }
}
