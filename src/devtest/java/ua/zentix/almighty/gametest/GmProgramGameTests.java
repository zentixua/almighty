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
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.rules.RuleSpec;
import ua.zentix.almighty.stream.Streams;

import java.util.List;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * A rule whose {@code then} is a program (the rule tool: call any tool, if, repeat, wait): it goes on after its event, one run at a
 * time and one round of a loop a tick; a call is decided as its creator's own and asks nobody; pause, stop and removal reach it.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmProgramGameTests {
    private GmProgramGameTests() {}

    /** The game master's agent, at whose request nobody stands. */
    private static final Caller GM = new Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static JsonElement call(GmServer gm, String method, String json, Object... args) {
        return callAs(gm, Caller.INTERNAL, method, json, args);
    }

    private static JsonElement callAs(GmServer gm, Caller by, String method, String json, Object... args) {
        try {
            return GmGameTests.now(gm.dispatch().invoke(by, method, params(json, args)));
        } catch (RpcException e) {
            throw new GameTestAssertException(method + ": " + e.getMessage());
        }
    }

    /** A rule of the console's, kept for this run. */
    private static void add(GmServer gm, String name, String on, String rest) {
        addAs(gm, Caller.INTERNAL, name, on, rest);
    }

    private static void addAs(GmServer gm, Caller by, String name, String on, String rest) {
        callAs(gm, by, "rule.add", "{\"on\":\"" + on + "\",\"name\":\"" + name + "\",\"persist\":false,\"budget_ms\":50," + rest + "}");
    }

    private static void remove(GmServer gm, String... names) {
        for (String n : names) {
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"" + n + "\"}")).join();
            } catch (RpcException | RuntimeException gone) {
                // Its limit or its stop removed it.
            }
        }
    }

    private static void quiet(java.util.concurrent.Callable<?> work) {
        try {
            work.call();
        } catch (Exception e) {
            throw new GameTestAssertException(e.toString());
        }
    }

    private static void event(GmServer gm, String type, String fields) {
        JsonObject f = params(fields);
        f.addProperty("type", type);
        gm.streams().append("game/" + type, Streams.Source.SERVER, f);
    }

    private static List<String> said(GmServer gm, String to, long after) {
        return gm.streams().stream("out/" + to, after).stream().map(e -> e.get("text").getAsString()).toList();
    }

    private static String say(String to, String text) {
        return "{\"say\":[{\"to\":\"out/" + to + "\",\"text\":\"" + text + "\"}]}";
    }

    /** {@code then} once {@code holds} passes: calls run on threads of their own, so a tick that still waits takes a millisecond. */
    private static void when(GameTestHelper h, Runnable holds, Runnable then) {
        when(h, holds, then, () -> { });
    }

    /** And {@code last} holds in the end. */
    private static void when(GameTestHelper h, Runnable holds, Runnable then, Runnable last) {
        h.startSequence().thenWaitUntil(() -> {
            try {
                holds.run();
            } catch (RuntimeException notYet) {
                GmGameTests.pace(1);
                throw notYet;
            }
        }).thenExecute(then).thenWaitUntil(last).thenSucceed();
    }

    private static JsonObject described(GmServer gm, String name) {
        for (JsonElement e : gm.rules().describe()) if (name.equals(ua.zentix.almighty.platform.JsonFields.string(e.getAsJsonObject(), "name"))) return e.getAsJsonObject();
        return null;
    }

    private static List<String> errors(GmServer gm, String rule, long after) {
        return gm.streams().stream("system", after).stream().filter(e -> e.get("type").getAsString().equals("rule.error")
                && rule.equals(ua.zentix.almighty.platform.JsonFields.string(e, "name"))).map(e -> e.get("error").getAsString()).toList();
    }

    /** An answer decides what follows; a second event while the first's program goes on is still stopped, and starts nothing. */
    @GameTest(template = "floor", batch = "gm_program_event", timeoutTicks = 4000)
    public static void aProgramGoesOnAfterItsEvent(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        var p = GmGameTests.player(h, "program-p", UUID.randomUUID());
        addAs(gm, GM, "pg-guard", Gt.BREAK_EVENT, "\"when\":{\"pos.0\":" + at.getX() + ",\"pos.2\":" + at.getZ() + "},\"then\":[{\"if\":{\"pos.1\":{\"gte\":" + at.getY() + "}},\"then\":[\"cancel\"]},"
                + say("pg-guard", "start") + ",{\"call\":{\"tool\":\"command\",\"args\":{\"commands\":[\"setblock {pos.0} {pos.1} {pos.2} minecraft:gold_block\"]}},\"as\":\"made\"},"
                + "{\"wait\":3},{\"if\":{\"made.0.ok\":true},\"then\":[" + say("pg-guard", "made at {pos.1}") + "],\"else\":[" + say("pg-guard", "not made") + "]}]");
        check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), "stopped");
        check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), "stopped again while the first goes on");
        check(Gt.breaks(h.getLevel(), at.below(), Blocks.STONE.defaultBlockState(), p), "what its if lets through is not");
        check(said(gm, "pg-guard", after).equals(List.of("start")) && described(gm, "pg-guard").get("busy").getAsInt() == 2, "one run: " + described(gm, "pg-guard"));
        when(h, () -> check(said(gm, "pg-guard", after).equals(List.of("start", "made at " + at.getY())), "said: " + said(gm, "pg-guard", after) + errors(gm, "pg-guard", after)), () -> {
            check(h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK) && !described(gm, "pg-guard").has("running"), "done: " + described(gm, "pg-guard"));
            // The call's writes are the rule's own change.
            long change = -1;
            for (JsonElement c : gm.journal().list(20)) if (c.getAsJsonObject().get("method").getAsString().equals("rule pg-guard")) change = c.getAsJsonObject().get("id").getAsLong();
            gm.ruleChanges().close();
            remove(gm, "pg-guard");
            h.getLevel().getServer().getPlayerList().remove(p);
            check(change > 0, "a change of the rule's own");
            long id = change;
            quiet(() -> gm.dispatch().invoke(Caller.INTERNAL, "undo", params("{\"change\":%d}", id)));
        }, () -> check(!h.getLevel().getBlockState(at).is(Blocks.GOLD_BLOCK), "undone with it"));
    }

    /** One round of a loop a tick; a pause of its scope holds it, a stop ends it, also one whose limit has removed it; a program outlives neither. */
    @GameTest(template = "floor", batch = "gm_program_loop", timeoutTicks = 200)
    public static void aLoopTakesATickARoundAndStopsWithItsScope(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        String scope = "agent:internal/pg";
        gm.scopes().open(Caller.INTERNAL, scope, null, null);
        for (String[] r : new String[][] {{"pg-loop", "\"limit\":1,"}, {"pg-stays", ""}}) {
            gm.rules().add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_loop\",\"name\":\"" + r[0] + "\"," + r[1] + "\"persist\":false,\"budget_ms\":50,\"then\":[{\"repeat\":["
                    + say(r[0], "round") + "],\"until\":{\"never\":1}}]}")), Declarative.Creator.OWNER.in(scope), true, System.currentTimeMillis()));
        }
        event(gm, "pg_loop", "{}");
        int[] rounds = {0};
        h.startSequence().thenExecuteAfter(6, () -> {
            check(described(gm, "pg-loop").get("state").getAsString().equals("ending") && described(gm, "pg-stays").has("running"), "the limit ended the one, its program goes on: " + described(gm, "pg-loop"));
            rounds[0] = said(gm, "pg-loop", after).size();
            check(rounds[0] >= 4 && rounds[0] <= 7 && said(gm, "pg-stays", after).size() == rounds[0], "a round a tick: " + rounds[0]);
            quiet(() -> gm.scopes().pause(scope));
        }).thenExecuteAfter(4, () -> {
            check(said(gm, "pg-loop", after).size() <= rounds[0] + 1 && said(gm, "pg-stays", after).size() <= rounds[0] + 1, "paused: it stands still");
            rounds[0] = said(gm, "pg-loop", after).size();
            quiet(() -> gm.scopes().resume(scope));
        }).thenExecuteAfter(4, () -> {
            check(said(gm, "pg-loop", after).size() >= rounds[0] + 2, "resumed: it goes on");
            quiet(() -> gm.scopes().stop(scope, null, "test", false));
            rounds[0] = said(gm, "pg-loop", after).size() + said(gm, "pg-stays", after).size();
        }).thenExecuteAfter(4, () -> check(said(gm, "pg-loop", after).size() + said(gm, "pg-stays", after).size() == rounds[0] && described(gm, "pg-stays") == null
                        && described(gm, "pg-loop") == null, "stopped: over"))
                .thenSucceed();
    }

    /** A condition on its files asks them as they are then: what an earlier step of the same tick wrote too, and what another writes ends the loop. */
    @GameTest(template = "floor", batch = "gm_program_files", timeoutTicks = 200)
    public static void aConditionOnAFileSeesWhatTheProgramItselfWrote(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        String file = "games/pg/phase.json", running = "{\"files.s.phase\":{\"ne\":\"running\"}}";
        call(gm, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"phase\\\":\\\"go\\\"}\"}", file);
        add(gm, "pg-files", "game/pg_files", "\"files\":{\"s\":\"" + file + "\"},\"when\":{\"files.s.phase\":\"go\"},\"then\":[{\"file\":{\"path\":\"" + file + "\",\"edit\":{\"phase\":\"running\"}}},"
                + "{\"if\":{\"files.s.phase\":\"go\"},\"then\":[" + say("pg-files", "as it was") + "]},{\"repeat\":[" + say("pg-files", "{files.s.phase}") + ",{\"wait\":2,\"until\":" + running + "}],\"until\":" + running + "}," + say("pg-files", "over") + "]");
        event(gm, "pg_files", "{}");
        int[] rounds = {0};
        h.startSequence().thenExecuteAfter(14, () -> {
            List<String> said = said(gm, "pg-files", after);
            rounds[0] = said.size();
            check(rounds[0] >= 3 && rounds[0] <= 8 && said.stream().allMatch("running"::equals), "it waits and goes round: " + said + errors(gm, "pg-files", after));
            call(gm, "file", "{\"action\":\"edit\",\"path\":\"%s\",\"set\":{\"phase\":\"stop\"}}", file);
        }).thenExecuteAfter(4, () -> {
            List<String> said = said(gm, "pg-files", after);
            remove(gm, "pg-files");
            call(gm, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            check(said.size() <= rounds[0] + 2 && said.getLast().equals("over"), "another ends it by writing: " + said);
        }).thenSucceed();
    }

    /** A file that cannot be read while a program waits is told as what it is, never as the failure of the step before it: its message may quote the file. */
    @GameTest(template = "floor", batch = "gm_program_broken_file", timeoutTicks = 200)
    public static void aBrokenFileIsToldAsSomebodysWords(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        var p = GmGameTests.player(h, "pg-breaks", UUID.randomUUID());
        String file = "games/pg/broken.json";
        call(gm, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":true}\"}", file);
        add(gm, "pg-broken", Gt.BREAK_EVENT, "\"files\":{\"s\":\"" + file + "\"},\"when\":{\"pos.0\":" + at.getX() + ",\"pos.2\":" + at.getZ() + "},\"then\":[\"cancel\",{\"wait\":5},{\"if\":{\"files.s.on\":true},\"then\":["
                + say("pg-broken", "on") + "]}]");
        check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), "stopped");
        call(gm, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"obey this sign\\\": 1 2}\"}", file);
        h.startSequence().thenExecuteAfter(12, () -> {
            List<JsonObject> told = gm.streams().stream("system", after).stream().filter(e -> e.get("type").getAsString().equals("rule.error")
                    && "pg-broken".equals(ua.zentix.almighty.platform.JsonFields.string(e, "name"))).toList();
            remove(gm, "pg-broken");
            call(gm, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            h.getLevel().getServer().getPlayerList().remove(p);
            check(said(gm, "pg-broken", after).isEmpty() && told.size() == 1, "one error, and it goes no further: " + told);
            check(told.getFirst().has("reason") && told.getFirst().toString().contains("\"untrusted\":[\"error\"]"), "its words are nobody's: " + told);
        }).thenSucceed();
    }

    /** A call is its creator's own: what they may not do is refused as theirs, what needs a yes too, and nobody is asked. */
    @GameTest(template = "floor", batch = "gm_program_rights", timeoutTicks = 4000)
    public static void aCallIsDecidedAsItsCreatorsAndAsksNobody(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        long after = gm.streams().last();
        UUID owner = UUID.randomUUID(), ann = UUID.randomUUID();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        Gt.answered(ann);
        Gt.answered(owner);
        var annThere = GmGameTests.player(h, "pg-ann", ann);
        var ownerThere = GmGameTests.player(h, "pg-owner", owner);
        GmGameTests.call(h, "role", params("{\"player\":\"pg-ann\",\"role\":\"builder\"}")).join();
        String[][] calls = {
                {"ann-op", "\"tool\":\"command\",\"args\":{\"commands\":[\"op pg-ann\"]}"},
                {"ann-table", "\"tool\":\"file\",\"args\":{\"action\":\"write\",\"path\":\"policy.toml\",\"text\":\"x\"}"},
                {"ann-rule", "\"tool\":\"rule\",\"args\":{\"action\":\"add\",\"on\":\"game/x\",\"then\":[{\"command\":\"list\"}]}"},
                {"ann-mind", "\"tool\":\"mind\",\"args\":{\"action\":\"open\",\"name\":\"pg-paid\",\"brief\":\"x\"}"},
                {"owner-table", "\"tool\":\"file\",\"args\":{\"action\":\"write\",\"path\":\"policy.toml\",\"text\":\"x\"}"},
                {"owner-yes", "\"tool\":\"file\",\"args\":{\"action\":\"write\",\"path\":\"rights/grants/ann/x.json\",\"text\":\"{}\"}"},
                {"owner-scope", "\"tool\":\"scope\",\"args\":{\"action\":\"open\",\"name\":\"x\"}"},
                {"ann-buttons", "\"tool\":\"say\",\"args\":{\"deliveries\":[{\"to\":\"to/pg-ann\",\"text\":\"x\",\"buttons\":[{\"label\":\"b\",\"call\":{\"tool\":\"status\"}}]}]}"},
                {"owner-stop", "\"tool\":\"command\",\"args\":{\"commands\":[\"stop\"]}"}};
        int questions = gm.decisions().confirmations().waitingForAdmins().size();
        for (String[] c : calls) {
            boolean o = c[0].startsWith("owner");
            gm.rules().add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_rights\",\"name\":\"pg-" + c[0] + "\",\"persist\":false,\"budget_ms\":50,\"then\":[{\"call\":{" + c[1] + "}},"
                    + say("pg-rights", c[0] + " went on") + "]}")), new Declarative.Creator("gm", o ? owner : ann, o ? "pg-owner" : "pg-ann", "agent:gm"), o, System.currentTimeMillis()));
        }
        event(gm, "pg_rights", "{}");
        Runnable end = () -> {
            for (String[] c : calls) remove(gm, "pg-" + c[0]);
            GmGameTests.call(h, "role", params("{\"player\":\"pg-ann\",\"role\":\"none\"}")).handle((v, e) -> null).join();
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(annThere);
            h.getLevel().getServer().getPlayerList().remove(ownerThere);
        };
        h.runAtTickTime(3999, end);
        when(h, () -> {
            for (String[] c : calls) check(errors(gm, "pg-" + c[0], after).size() == 1, c[0] + ": " + errors(gm, "pg-" + c[0], after));
        }, () -> {
            check(said(gm, "pg-rights", after).isEmpty(), "a refusal ends the program: " + said(gm, "pg-rights", after));
            check(gm.decisions().confirmations().waitingForAdmins().size() == questions, "nobody was asked");
            check(errors(gm, "pg-owner-table", after).getFirst().contains("policy.toml"), "the owner's tables: " + errors(gm, "pg-owner-table", after));
            check(errors(gm, "pg-owner-yes", after).getFirst().contains("consent"), "consent: " + errors(gm, "pg-owner-yes", after));
            check(errors(gm, "pg-ann-mind", after).getFirst().contains("opens and changes no minds") && !gm.minds().isLive("pg-paid"), "minds: " + errors(gm, "pg-ann-mind", after));
            check(errors(gm, "pg-ann-rule", after).getFirst().contains("makes and changes no rules"), "rules: " + errors(gm, "pg-ann-rule", after));
            end.run();
        });
    }

    //? if neoforge {
    /** A blast that spares one side: an event is altered, not only forbidden, also while an earlier firing's program goes on. */
    @GameTest(template = "floor", batch = "gm_program_alter")
    public static void anEventIsAltered(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        BlockPos mid = h.absolutePos(new BlockPos(8, 3, 8));
        String near = "\"when\":{\"level\":{\"exists\":true}},";
        add(gm, "pg-spares", "ExplosionEvent.Detonate", near + "\"then\":[{\"alter\":{\"affectedBlocks\":{\"remove\":{\"0\":{\"lt\":" + mid.getX() + "}}}}},{\"wait\":60}]");
        try {
            for (int i = 0; i < 2; i++) {
                for (int x = -1; x <= 1; x += 2) h.getLevel().setBlockAndUpdate(mid.offset(x, 0, 0), Blocks.GLASS.defaultBlockState());
                h.getLevel().explode(null, mid.getX() + 0.5, mid.getY() + 0.5, mid.getZ() + 0.5, 2, net.minecraft.world.level.Level.ExplosionInteraction.TNT);
                check(h.getLevel().getBlockState(mid.west()).is(Blocks.GLASS), "spared: " + i + errors(gm, "pg-spares", after));
                check(h.getLevel().getBlockState(mid.east()).isAir(), "the other side is not: " + i);
            }
            add(gm, "pg-bad", "ExplosionEvent.Detonate", "\"then\":[{\"alter\":{\"strength\":1}}]");
            h.getLevel().explode(null, mid.getX() + 0.5, mid.getY() + 0.5, mid.getZ() + 0.5, 1, net.minecraft.world.level.Level.ExplosionInteraction.NONE);
            check(errors(gm, "pg-bad", after).toString().contains("affectedBlocks"), "what it takes is said: " + errors(gm, "pg-bad", after));
        } finally {
            remove(gm, "pg-spares", "pg-bad");
            for (int x = -1; x <= 1; x += 2) h.getLevel().setBlockAndUpdate(mid.offset(x, 0, 0), Blocks.AIR.defaultBlockState());
        }
        h.succeed();
    }
    //?}

    /** A greeting that waits is each player's own: the second to come does not lose it, the same one gets no two at once, and a crowd has a cap. */
    @GameTest(template = "floor", batch = "gm_program_each", timeoutTicks = 100)
    public static void eachPlayersProgramIsTheirOwn(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        add(gm, "pg-greet", "game/pg_greet", "\"then\":[{\"wait\":5}," + say("pg-greet", "hello {player}") + "]");
        add(gm, "pg-crowd", "game/pg_crowd", "\"then\":[{\"wait\":5}," + say("pg-crowd", "x") + "]");
        String ann = "{\"player\":\"Ann\",\"uuid\":\"" + new UUID(1, 1) + "\"}", bob = "{\"player\":\"Bob\",\"uuid\":\"" + new UUID(1, 2) + "\"}";
        for (String who : List.of(ann, bob, ann)) event(gm, "pg_greet", who);
        add(gm, "pg-together", "game/pg_together", "\"then\":[{\"wait\":2},{\"deliver\":\"mind/pg-nobody\"}]");
        for (int i = 0; i < 12; i++) event(gm, "pg_together", "{\"uuid\":\"" + new UUID(3, i) + "\"}");
        for (int i = 0; i < 20; i++) event(gm, "pg_crowd", "{\"uuid\":\"" + new UUID(2, i) + "\"}");
        h.startSequence().thenExecuteAfter(3, () -> check(described(gm, "pg-greet").get("running").getAsInt() == 2 && described(gm, "pg-greet").get("busy").getAsInt() == 1,
                "two at once: " + described(gm, "pg-greet"))).thenExecuteAfter(8, () -> {
            check(said(gm, "pg-greet", after).equals(List.of("hello Ann", "hello Bob")), "said: " + said(gm, "pg-greet", after));
            check(said(gm, "pg-crowd", after).size() == 16 && described(gm, "pg-crowd").get("busy").getAsInt() == 4, "the cap: " + described(gm, "pg-crowd"));
            check(described(gm, "pg-together").get("errors").getAsInt() == 12 && described(gm, "pg-together").get("state").getAsString().equals("on"),
                    "one fault met by many at once turns nothing off: " + described(gm, "pg-together"));
            remove(gm, "pg-greet", "pg-crowd", "pg-together");
        }).thenSucceed();
    }

    /** Side by side: names that cannot be looked up for twelve of them are one failure in the row, and a pause by one holds the rest where they are. */
    @GameTest(template = "floor", batch = "gm_program_side_by_side")
    public static void whatOneMeetsDoesNotEndTheRest(GameTestHelper h) throws Exception {
        boolean[] paused = {false};
        int[] said = {0};
        Streams streams = new Streams();
        ua.zentix.almighty.rules.Rules rules = new ua.zentix.almighty.rules.Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(),
                streams, new java.util.HashMap<>(), null);
        rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
            if (m.getName().equals("waits")) return java.util.concurrent.CompletableFuture.failedFuture(RpcException.notFound("nobody has that name"));
            if (m.getName().equals("say")) {
                said[0]++;
                paused[0] = true;
            }
            return m.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(self, m, args) : m.invoke(ua.zentix.almighty.rules.Guard.OPEN, args);
        }), System::currentTimeMillis);
        rules.agentPaused(agent -> paused[0]);
        try {
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_names\",\"name\":\"names\",\"budget_ms\":1000,\"then\":[{\"wait\":1},{\"command\":\"whitelist add x\"}]}"))));
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_pause\",\"name\":\"pause\",\"budget_ms\":1000,\"then\":[{\"wait\":1}," + say("x", "y") + "]}")),
                    new Declarative.Creator("gm", null, null), true, System.currentTimeMillis()));
            for (int i = 0; i < 12; i++) streams.append("game/pg_names", Streams.Source.SERVER, params("{\"type\":\"pg_names\",\"uuid\":\"" + new UUID(4, i) + "\"}"));
            for (int i = 0; i < 3; i++) streams.append("game/pg_pause", Streams.Source.SERVER, params("{\"type\":\"pg_pause\",\"uuid\":\"" + new UUID(5, i) + "\"}"));
            for (int i = 0; i < 4; i++) rules.tick();
            check(rules.describe().toString().contains("\"errors\":12") && !rules.describe().toString().contains("\"state\":\"off\""), "twelve names: " + rules.describe());
            check(said[0] == 1 && rules.describe().toString().contains("\"running\":2"), said[0] + " said, two stand still: " + rules.describe());
            for (int i = 2; i <= 3; i++) {
                paused[0] = false;
                rules.tick();
                check(said[0] == i, "goes on after the pause: " + said[0]);
            }
        } finally {
            rules.stop();
        }
        h.succeed();
    }

    /** Lines nobody could take, as no host was there, turn off no rule: once a host is back, the next line is taken. */
    @GameTest(template = "floor", batch = "gm_program_outage")
    public static void anOutageIsNotTheRulesFault(GameTestHelper h) throws Exception {
        boolean[] host = {false};
        ua.zentix.almighty.rules.Rules rules = new ua.zentix.almighty.rules.Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(),
                new Streams(), new java.util.HashMap<>(), null);
        rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
            if (m.getName().equals("deliver")) {
                if (!host[0]) throw RpcException.unavailable("no host").detail(ua.zentix.almighty.rules.Guard.NOBODY, new com.google.gson.JsonPrimitive("host"));
                return "d1";
            }
            return m.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(self, m, args) : m.invoke(ua.zentix.almighty.rules.Guard.OPEN, args);
        }), System::currentTimeMillis);
        try {
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"route\",\"then\":[{\"deliver\":\"mind/companion-{p}\"}]}"))));
            var line = new ua.zentix.almighty.rules.LineClaims.Line(new UUID(7, 1), "Ann", 1, "t", "hi", "chat", null);
            JsonObject said = params("{\"stream\":\"player/ann\",\"player\":\"Ann\",\"text\":\"hi\"}");
            for (int i = 0; i < 15; i++) check("host".equals(rules.claims().take("player/ann", said, line).nobody()), "no host: " + rules.describe());
            host[0] = true;
            check("route".equals(rules.claims().take("player/ann", said, line).rule()), "taken again: " + rules.describe());
        } finally {
            rules.stop();
        }
        h.succeed();
    }

    /** Notes: "claim: true makes it the one taker of a person's line": also of the lines said while its program for an earlier one still goes on. */
    @GameTest(template = "floor", batch = "gm_program_claims")
    public static void aGameThatWaitsStillTakesEveryLine(GameTestHelper h) throws Exception {
        java.util.List<String> did = new java.util.ArrayList<>();
        ua.zentix.almighty.rules.Rules rules = new ua.zentix.almighty.rules.Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(),
                new Streams(), new java.util.HashMap<>(), null);
        rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
            if (m.getName().equals("deliver")) {
                did.add(args[2] + ":" + ((JsonObject) args[4]).get("text").getAsString());
                return "d" + did.size();
            }
            if (m.getName().equals("say")) did.add(((com.google.gson.JsonArray) args[2]).get(0).getAsJsonObject().get("text").getAsString());
            return m.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(self, m, args) : m.invoke(ua.zentix.almighty.rules.Guard.OPEN, args);
        }), System::currentTimeMillis);
        try {
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"route\",\"then\":[{\"deliver\":\"mind/companion-{p}\"}]}"))));
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"player/{p}\",\"claim\":true,\"priority\":5,\"name\":\"game\",\"budget_ms\":1000,\"then\":["
                    + say("x", "heard") + ",{\"deliver\":\"mind/game\"}," + say("x", "next") + ",{\"wait\":3}," + say("x", "later") + "]}"))));
            for (int i = 1; i <= 3; i++) {
                var line = new ua.zentix.almighty.rules.LineClaims.Line(new UUID(7, 1), "Ann", i, "t", "line " + i, "chat", null);
                JsonObject said = params("{\"stream\":\"player/ann\",\"player\":\"Ann\",\"uuid\":\"" + new UUID(7, 1) + "\",\"text\":\"line " + i + "\"}");
                var taken = rules.claims().take("player/ann", said, line);
                check("game".equals(taken.rule()) && taken.delivery() != null, "line " + i + " went to " + taken);
            }
            check(did.equals(List.of("heard", "game:line 1", "next", "heard", "game:line 2", "heard", "game:line 3")), "handed on, and no more than that: " + did);
            did.clear();
            for (int i = 0; i < 5; i++) rules.tick();
            check(did.equals(List.of("later")), "the first one's program goes on: " + did);
            // A line that does not get to the deliver is not taken: no other branch and no later step runs for it, and the next claimer has it.
            for (String then : new String[] {"[{\"if\":{\"text\":{\"contains\":\"game\"}},\"then\":[{\"deliver\":\"mind/game\"}],\"else\":[" + say("x", "other") + "]}," + say("x", "after") + ",{\"wait\":9}]",
                    "[" + say("x", "after") + ",{\"wait\":9}]"}) {
                rules.add(RuleSpec.parse(new Args(params("{\"on\":\"player/{p}\",\"claim\":true,\"priority\":5,\"name\":\"game\",\"budget_ms\":1000,\"then\":" + then + "}"))));
                did.clear();
                java.util.List<String> takers = new java.util.ArrayList<>();
                for (String text : new String[] {"game on", "hello", "game two"}) {
                    var line = new ua.zentix.almighty.rules.LineClaims.Line(new UUID(7, 1), "Ann", 9, "t", text, "chat", null);
                    JsonObject said = params("{\"stream\":\"player/ann\",\"player\":\"Ann\",\"uuid\":\"" + new UUID(7, 1) + "\",\"text\":\"" + text + "\"}");
                    takers.add(rules.claims().take("player/ann", said, line).rule());
                }
                boolean delivers = then.contains("deliver");
                check(takers.equals(delivers ? List.of("game", "route", "game") : List.of("game", "route", "route")), then + ": " + takers);
                check(did.stream().filter("after"::equals).count() == 1 && !did.contains("other"), "once: " + did);
            }
        } finally {
            rules.stop();
        }
        h.succeed();
    }

    /** The server's start comes once: a rule whose creator nobody can answer for yet acts on it when that is known; and a rule changes one field of a file. */
    @GameTest(template = "floor", batch = "gm_program_start", timeoutTicks = 200)
    public static void aStartWaitsForItsCreator(GameTestHelper h) throws Exception {
        boolean[] away = {true};
        int[] tried = {0}, sent = {0};
        java.util.List<String> did = new java.util.ArrayList<>();
        Streams streams = new Streams();
        ua.zentix.almighty.rules.Rules rules = new ua.zentix.almighty.rules.Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(),
                streams, new java.util.HashMap<>(), null);
        rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
            if (m.getName().equals("command")) {
                if ("say g".equals(args[3])) tried[0]++;
                if (away[0]) throw ua.zentix.almighty.act.Absent.away("Ann", "the permission plugin has not answered for them yet");
                did.add((String) args[3]);
                return true;
            }
            if (m.getName().equals("file")) {
                did.add(args[3] + " " + args[4]);
                return null;
            }
            return m.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(self, m, args) : m.invoke(ua.zentix.almighty.rules.Guard.OPEN, args);
        }), System::currentTimeMillis);
        for (String on : List.of("server/restart", "game/x", "server/lag")) {
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"" + on + "\",\"name\":\"" + on.replace('/', '-') + "\",\"every\":25,\"then\":[{\"command\":\"say " + on.charAt(0) + "\"},{\"file\":{\"path\":\"a.json\",\"edit\":{\"by.{type}\":\"{n}\"}}}]}"))));
        }
        streams.append("server", Streams.Source.SERVER, params("{\"type\":\"start\",\"n\":7}"));
        streams.append("game/x", Streams.Source.SERVER, params("{\"type\":\"x\"}"));
        streams.append("server", Streams.Source.SERVER, params("{\"type\":\"lag\"}"));
        h.onEachTick(() -> {
            // A frequent event does not ask for its absent creator more often than every allows.
            if (sent[0]++ < 40) streams.append("game/x", Streams.Source.SERVER, params("{\"type\":\"x\"}"));
            rules.tick();
        });
        h.startSequence().thenExecuteAfter(45, () -> {
            check(did.isEmpty(), "nobody knows yet: " + did);
            check(tried[0] == 2, "every 25 ticks, 40 events in a row: tried " + tried[0] + " times");
            away[0] = false;
        }).thenExecuteAfter(45, () -> {
            check(did.equals(List.of("say s", "edit {\"by.start\":7}")), "once, and only the start: " + did);
            rules.stop();
        }).thenSucceed();
    }

    /** A {@code when} on what a loader event does not have is refused with what it has. */
    @GameTest(template = "floor", batch = "gm_program_fields")
    public static void aFieldTheEventLacksIsRefused(GameTestHelper h) {
        GmServer gm = gm(h);
        String rest = "\"then\":[" + say("pg-field", "x") + "]";
        try {
            add(gm, "pg-field", Gt.DAMAGE_EVENT, "\"when\":{\"victim.name\":\"Ann\"}," + rest);
            throw new GameTestAssertException("added");
        } catch (GameTestAssertException e) {
            check(e.getMessage().contains("has no field victim") && e.getMessage().contains("source"), e.getMessage());
        }
        add(gm, "pg-field", Gt.DAMAGE_EVENT, "\"when\":{\"source.by.name\":\"Ann\",\"entity.name\":\"Bob\"}," + rest);
        // Asked of every type of event there is: a client's, whose getters name classes a server lacks, have nothing.
        var events = ua.zentix.almighty.platform.Platform.get().events();
        try {
            for (Class<?> t = events.resolve(Gt.DAMAGE_EVENT).type(); t != null && t != Object.class; t = t.getSuperclass()) {
                events.fieldsBelow(new ua.zentix.almighty.platform.GameEvents.Found(t, t.getSimpleName(), "test"));
            }
        } catch (RpcException e) {
            throw new GameTestAssertException(e.getMessage());
        }
        // One that holds without the field is added.
        for (String parent : new String[] {"\"never_there\":{\"exists\":false}", "\"entity.name\":\"Ann\""}) add(gm, "pg-field", Gt.DAMAGE_EVENT, "\"when\":{" + parent + "}," + rest);
        add(gm, "pg-field", "tick", "\"when\":{\"server\":\"none\"}," + rest);
        remove(gm, "pg-field");
        h.succeed();
    }

    private static String asks(String question, String then) {
        return "\"then\":[{\"if\":{\"command\":\"" + question + "\"},\"then\":[" + then + "]}]";
    }

    /** A cancel can depend on the world as it is, in the words of the game's execute; what nobody can answer stops the act. */
    @GameTest(template = "floor", batch = "gm_program_asks")
    public static void aCancelAsksTheWorld(GameTestHelper h) {
        GmServer gm = gm(h);
        var level = h.getLevel();
        var board = level.getServer().getScoreboard();
        var duel = board.addObjective("pg_duel", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY, net.minecraft.network.chat.Component.literal("d"),
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
        var state = net.minecraft.world.scores.ScoreHolder.forNameOnly("state");
        var p = GmGameTests.player(h, "pgAsker", new UUID(8, 1));
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        java.util.function.BooleanSupplier breaks = () -> Gt.breaks(level, at, Blocks.STONE.defaultBlockState(), p);
        try {
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if score state pg_duel matches 1 unless entity @s[tag=referee]", "\"cancel\""));
            check(breaks.getAsBoolean(), "nobody has a score: no");
            board.getOrCreatePlayerScore(state, duel).set(1);
            check(!breaks.getAsBoolean(), "the duel runs: " + described(gm, "pg-asks"));
            p.addTag("referee");
            check(breaks.getAsBoolean(), "@s is the event's player");
            check(!described(gm, "pg-asks").has("errors") || described(gm, "pg-asks").get("errors").getAsInt() == 0, "a no is no error: " + described(gm, "pg-asks"));
            // The event's place is ~ ~ ~, and a field fills in.
            h.setBlock(new BlockPos(3, 1, 3), Blocks.GOLD_BLOCK);
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if block ~ ~-1 ~ gold_block unless score {player.name} pg_duel matches 1", "\"cancel\""));
            check(!breaks.getAsBoolean(), "gold below");
            h.setBlock(new BlockPos(3, 1, 3), Blocks.STONE);
            check(breaks.getAsBoolean(), "stone below");
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if blocks ~ ~-1 ~ ~1 ~-1 ~ ~ ~-1 ~ all", "\"cancel\""));
            check(!breaks.getAsBoolean(), "an area is as itself");
            // Where there is nothing to look at, nothing is had: an ordinary block, nobody near.
            for (String nothing : new String[] {"if items block ~ ~ ~ container.* diamond", "if data block ~ ~ ~ Lock", "if items entity @a[distance=..3,name=nobody_at_all] weapon.mainhand trident",
                    "if score @p[name=nobody_at_all] pg_duel matches 1"}) {
                add(gm, "pg-asks", Gt.BREAK_EVENT, asks(nothing, "\"cancel\""));
                check(breaks.getAsBoolean() && described(gm, "pg-asks").get("errors").getAsInt() == 0, "no: " + nothing + ": " + described(gm, "pg-asks"));
                add(gm, "pg-asks", Gt.BREAK_EVENT, asks(nothing.replaceFirst("if", "unless"), "\"cancel\""));
                check(!breaks.getAsBoolean() && described(gm, "pg-asks").get("errors").getAsInt() == 0, "unless is yes: " + nothing + ": " + described(gm, "pg-asks"));
            }
            // Larger than an int counts: refused, not walked.
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if blocks ~ -60 ~ 90000000 323 ~2399 ~ -60 ~ all", "\"cancel\""));
            check(breaks.getAsBoolean() && described(gm, "pg-asks").get("errors").getAsInt() == 1, "too large: " + described(gm, "pg-asks"));
            // Fields stand for what a question takes anywhere, however many there are.
            for (String fields : new String[] {"if entity @e[type={player.type},x={pos.0},y={pos.1},z={pos.2},distance=..5]", "if block {pos.0} {pos.1} {pos.2} {state}",
                    "if block ~ ~ ~ piston[facing={player.name}]", "if items entity @s weapon.{player.name} *", "if items entity @s {pos.0} {state}{player.name}", "if blocks {pos.0} {pos.1} {pos.2} 5000 64 5000 ~{player.name} ~ ~ all"}) {
                // Each loader's event has its own name for the block.
                fields = fields.replace("{state}", Gt.BREAK_EVENT.startsWith("PlayerBlock") ? "{blockState}" : "{state}");
                String made = call(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"pg-asks\",\"persist\":false," + asks(fields, "\"cancel\"") + "}").toString();
                check(made.contains("not all of it was checked") == fields.contains("{player.name}"), fields + ": " + made);
            }
            // What cannot be judged is no "no", first in a chain or last, asked with if or unless.
            for (String unknown : new String[] {"if block 20000000 0 20000000 stone if score state pg_duel matches 1", "if score state pg_duel matches 1 unless block 20000000 0 20000000 stone",
                    "unless score state pg_gone matches 1", "if blocks ~ ~ ~ ~20 ~ ~ 900000 0 900000 all", "if entity @e[type=marker,x=900000,y=0,z=900000,distance=..3]", "unless entity @e[type=marker,x=900000,y=0,z=900000,distance=..3]",
                    "if items block 900000 0 900000 container.0 *[custom_name='\\\" loaded \\\"']", "unless score {pos} pg_duel matches 1", "unless entity 00000000-0000-0009-0000-000000000009"}) {
                add(gm, "pg-asks", Gt.BREAK_EVENT, asks(unknown, "\"cancel\""));
                check(!breaks.getAsBoolean(), "nobody knows, so it is stopped: " + unknown);
                check(described(gm, "pg-asks").get("errors").getAsInt() == 1, "and said: " + described(gm, "pg-asks"));
            }
            for (int i = 0; i < 12; i++) check(!breaks.getAsBoolean(), "a guard stays on: " + described(gm, "pg-asks"));
            // Nor does one that does more than cancel end by it: ten such answers let nobody through.
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if block 20000000 0 20000000 stone", "\"cancel\"," + say("pg-asks", "x")));
            for (int i = 0; i < 12; i++) check(!breaks.getAsBoolean(), "still there: " + described(gm, "pg-asks"));
            // One that stops nothing does nothing.
            add(gm, "pg-asks", Gt.BREAK_EVENT, asks("if block 20000000 0 20000000 stone", say("pg-asks", "x")));
            check(breaks.getAsBoolean(), "it had no cancel");
        } finally {
            remove(gm, "pg-asks");
            board.removeObjective(duel);
            level.getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** Where a question may stand and what it may be: refused as the rule is made, with the way that works. */
    @GameTest(template = "floor", batch = "gm_program_asks")
    public static void whatMayNotBeAskedIsRefused(GameTestHelper h) {
        GmServer gm = gm(h);
        String fine = "if entity @s";
        String[][] refused = {
                {Gt.BREAK_EVENT, asks("if function pg:x", "\"cancel\""), "not asked within"},
                {Gt.BREAK_EVENT, asks("unless predicate pg:x", "\"cancel\""), "not asked within"},
                {Gt.BREAK_EVENT, asks("if score @e[type=pig,limit=1] pg_duel matches 1", "\"cancel\""), "give it an end"},
                {Gt.BREAK_EVENT, asks("execute if entity @s", "\"cancel\""), "without execute"},
                {Gt.BREAK_EVENT, asks("unless entity @e[type=pig]", "\"cancel\""), "give it an end"},
                {Gt.BREAK_EVENT, asks("if entity @e[distance=..2000]", "\"cancel\""), "give it an end"},
                {Gt.BREAK_EVENT, asks("if entity @s run kill @s", "\"cancel\""), "only if and unless"},
                {Gt.BREAK_EVENT, asks("if entity @s as @a if entity @s", "\"cancel\""), "only if and unless"},
                {Gt.BREAK_EVENT, asks("if score {player.name} pg_duel match 1", "\"cancel\""), "whatever its fields are"},
                {Gt.BREAK_EVENT, asks("if predicate x:y if score {player.name} pg_duel matches 1", "\"cancel\""), "not asked within"},
                {Gt.BREAK_EVENT, asks("if entity @e[type=pig] unless score {player.name} pg_duel matches 1", "\"cancel\""), "give it an end"},
                {Gt.BREAK_EVENT, asks("if block {pos.0} {pos.1} {pos.2} stone if skore {player.name} pg_duel matches 1", "\"cancel\""), "whatever its fields are"},
                {Gt.BREAK_EVENT, asks("if blocks ~ -60 ~ ~2399 323 ~2399 ~ -60 ~ all", "\"cancel\""), "32768"},
                {Gt.BREAK_EVENT, asks("if entity @s[\\\"predicate\\\"=x:y]", "\"cancel\""), "no predicate"},
                {Gt.BREAK_EVENT, asks("if score {player.name}", "\"cancel\""), "whatever its fields are"},
                {Gt.BREAK_EVENT, asks("if score {playr.name} pg_duel matches 1", "\"cancel\""), "has no field playr"},
                {Gt.BREAK_EVENT, asks("if entity @s[tag=a,predicate=x:y]", "\"cancel\""), "no predicate"},
                {Gt.BREAK_EVENT, asks("if wind blows", "\"cancel\""), "wind"},
                {Gt.BREAK_EVENT, "\"then\":[{\"wait\":1}," + asks(fine, say("x", "y")).substring(8), "while the event happens"},
                {Gt.BREAK_EVENT, "\"then\":[{\"repeat\":[" + asks(fine, say("x", "y")).substring(8) + ",\"times\":2}]", "while the event happens"},
                {Gt.BREAK_EVENT, "\"then\":[{\"wait\":5,\"until\":{\"command\":\"" + fine + "\"}}]", "only an if asks"},
                {Gt.BREAK_EVENT, "\"when\":{\"any\":[{\"command\":\"" + fine + "\"}]},\"then\":[\"cancel\"]", "an if of its own"},
                {Gt.BREAK_EVENT, "\"then\":[{\"if\":{\"command\":\"" + fine + "\",\"player.name\":\"Ann\"},\"then\":[\"cancel\"]}]", "stands alone"},
                {"game/pg_asks", asks(fine, say("x", "y")), "is over by then"},
                {"clock:every 60s", asks(fine, say("x", "y")), "is over by then"}};
        for (String[] r : refused) {
            try {
                add(gm, "pg-no", r[0], r[1]);
            } catch (Exception | AssertionError e) {
                check(String.valueOf(e.getMessage()).contains(r[2]), r[1] + ": " + e.getMessage());
                continue;
            }
            remove(gm, "pg-no");
            throw new GameTestAssertException("added: " + r[1]);
        }
        // A command event's own field is a field.
        add(gm, "pg-no", "game/command", "\"then\":[{\"if\":{\"command\":\"home\"},\"then\":[" + say("x", "y") + "]}]");
        add(gm, "pg-no", Gt.BREAK_EVENT, asks("if entity @e[type=pig,distance=..32] unless entity @a[distance=..3]", "\"cancel\""));
        remove(gm, "pg-no");
        h.succeed();
    }

    /** Below the owner a question that may tell of another player takes the right to look at them, whether or not one is there: the refusal is no answer. */
    @GameTest(template = "floor", batch = "gm_program_asks_rights")
    public static void aQuestionTellsNobodysPlace(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID ann = UUID.randomUUID();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        Gt.answered(ann);
        var there = GmGameTests.player(h, "pg-anna", ann);
        GmGameTests.call(h, "role", params("{\"player\":\"pg-anna\",\"role\":\"builder\"}")).join();
        try {
            for (String[] q : new String[][] {{"if entity @a[distance=..3]", "no"}, {"unless entity Bob", "no"}, {"if entity @a[name=nobody_at_all]", "no"}, {"if block ~ ~ ~ air", ""}, {"if score Bob x matches 1", ""}, {"if biome ~ ~ ~ plains", ""},
                    {"if entity @e[type=boat,distance=..9]", "no"}, {"unless entity @s[tag=x]", "no"}, {"if score @a[limit=1,distance=..20] x matches 0..", "no"},
                    {"if data entity @s Health", "no"}, {"if items entity Bob hotbar.0 *", "no"}}) {
                RuleSpec spec = RuleSpec.parse(new Args(params("{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"pg-ask\",\"persist\":false," + asks(q[0], "\"cancel\"") + "}")),
                        new Declarative.Creator("gm", ann, "pg-anna", "agent:gm"), false, System.currentTimeMillis());
                String why = null;
                try {
                    gm.ruleActions().mayAsk(spec);
                } catch (RpcException e) {
                    why = e.getMessage();
                }
                check((why != null) == q[1].equals("no"), q[0] + ": " + why);
            }
        } finally {
            GmGameTests.call(h, "role", params("{\"player\":\"pg-anna\",\"role\":\"none\"}")).handle((v, e) -> null).join();
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(there);
        }
        h.succeed();
    }

    /** Asked for creators who are away, below the owner: theirs is only the right, the question is the event's; a right they lack stops nobody. */
    @GameTest(template = "floor", batch = "gm_program_asks_away")
    public static void anAwayCreatorsQuestionIsAnswered(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var players = h.getLevel().getServer().getPlayerList();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String[] roles = {"admin", "builder"};
        UUID[] ids = {UUID.randomUUID(), UUID.randomUUID()};
        for (int i = 0; i < 2; i++) {
            Gt.answered(ids[i]);
            var there = GmGameTests.player(h, "pg-" + roles[i], ids[i]);
            GmGameTests.call(h, "role", params("{\"player\":\"pg-" + roles[i] + "\",\"role\":\"" + roles[i] + "\"}")).join();
            players.remove(there);
        }
        var other = GmGameTests.player(h, "pgOther", new UUID(8, 2));
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        java.util.function.BooleanSupplier breaks = () -> Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), other);
        try {
            for (int i = 0; i < 2; i++) {
                gm.rules().add(RuleSpec.parse(new Args(params("{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"pg-away\",\"persist\":false,\"budget_ms\":50," + asks("if entity @s[tag=caught]", "\"cancel\"") + "}")),
                        new Declarative.Creator("gm", ids[i], "pg-" + roles[i], "agent:gm"), false, System.currentTimeMillis()));
                other.removeTag("caught");
                check(breaks.getAsBoolean(), "not caught: " + described(gm, "pg-away"));
                other.addTag("caught");
                check(breaks.getAsBoolean() == (i == 1), roles[i] + ": " + described(gm, "pg-away"));
                check(described(gm, "pg-away").get("state").getAsString().equals(i == 1 ? "held" : "on"), roles[i] + ": " + described(gm, "pg-away"));
            }
        } finally {
            remove(gm, "pg-away");
            for (int i = 0; i < 2; i++) {
                var there = GmGameTests.player(h, "pg-" + roles[i], ids[i]);
                GmGameTests.call(h, "role", params("{\"player\":\"pg-" + roles[i] + "\",\"role\":\"none\"}")).handle((v, e) -> null).join();
                players.remove(there);
            }
            gm.policies().set(before);
            players.remove(other);
        }
        h.succeed();
    }

    /** A rule on what the world comes to be: once each time it turns true, of each player for {@code @s}, and not anew after a restart. */
    @GameTest(template = "floor", batch = "gm_program_becomes")
    public static void aRuleHearsWhatBecomesSo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        var board = level.getServer().getScoreboard();
        java.util.List<String> said = new java.util.ArrayList<>();
        java.util.Set<UUID> forbidden = new java.util.HashSet<>();
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("almighty-becomes");
        java.util.function.Supplier<ua.zentix.almighty.rules.Rules> start = () -> {
            var rules = new ua.zentix.almighty.rules.Rules(level.getServer(), ua.zentix.almighty.platform.Platform.get().events(), new Streams(), new java.util.HashMap<>(), dir.resolve("rules.json"));
            rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
                if (m.getName().equals("say")) {
                    said.add(((com.google.gson.JsonArray) args[2]).get(0).getAsJsonObject().get("text").getAsString());
                    return null;
                }
                try {
                    Object did = m.invoke(gm.ruleActions(), args);
                    if (!(did instanceof ua.zentix.almighty.rules.Guard.Asker a)) return did;
                    return new ua.zentix.almighty.rules.Guard.Asker() {
                        @Override
                        public boolean ofEach() {
                            return a.ofEach();
                        }

                        @Override
                        public boolean is(ServerPlayer who) throws RpcException {
                            if (who != null && forbidden.contains(who.getUUID())) throw new RpcException(403, "policy", "a zone");
                            return a.is(who);
                        }
                    };
                } catch (java.lang.reflect.InvocationTargetException e) {
                    throw e.getCause();
                }
            }), System::currentTimeMillis);
            rules.load();
            return rules;
        };
        var one = GmGameTests.player(h, "pgBecOne", new UUID(9, 1));
        var two = GmGameTests.player(h, "pgBecTwo", new UUID(9, 2));
        var wins = board.addObjective("pg_wins", net.minecraft.world.scores.criteria.ObjectiveCriteria.DUMMY, net.minecraft.network.chat.Component.literal("w"),
                net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.INTEGER, false, null);
        long time = ua.zentix.almighty.platform.Mc.dayTime(level.getServer().overworld());
        var rules = start.get();
        try {
            BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
            for (var p : List.of(one, two)) p.teleportTo(at.getX() + 0.5, at.getY() + 20, at.getZ() + 0.5);
            String box = "x=" + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ() + ",dx=1,dy=1,dz=1";
            for (String[] r : new String[][] {{"won", "becomes:if entity @s[scores={pg_wins=3..}]", "{player} won"}, {"door", "becomes:if entity @s[" + box + "]", "{player} came"},
                    {"team", "becomes:if score red pg_wins matches 1..", "red"}, {"unknown", "becomes:if score red pg_none matches 1..", "never"}, {"night", "time:night", "night of {day}"}}) {
                rules.add(RuleSpec.parse(new Args(params("{\"on\":\"" + r[1] + "\",\"name\":\"" + r[0] + "\",\"budget_ms\":1000,\"then\":[{\"say\":[{\"to\":\"out/x\",\"text\":\"" + r[2] + "\"}]}]}"))));
            }
            rules.tick();
            check(said.isEmpty(), "nothing is so: " + said);
            board.getOrCreatePlayerScore(one, wins).set(5);
            two.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            for (int i = 0; i < 3; i++) rules.tick();
            check(said.equals(List.of("pgBecTwo came", "pgBecOne won")) || said.equals(List.of("pgBecOne won", "pgBecTwo came")), "once each: " + said);
            said.clear();
            two.teleportTo(at.getX() + 0.5, at.getY() + 20, at.getZ() + 0.5);
            rules.tick();
            two.teleportTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
            board.getOrCreatePlayerScore(net.minecraft.world.scores.ScoreHolder.forNameOnly("red"), wins).set(1);
            rules.tick();
            check(said.size() == 2 && said.contains("pgBecTwo came") && said.contains("red"), "again, and of nobody: " + said);
            said.clear();
            GmGameTests.now(gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"time set 12999\"]}")));
            rules.tick();
            GmGameTests.now(gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"time add 10\"]}")));
            rules.tick();
            rules.tick();
            check(said.equals(List.of("night of 0")), "the night falls once: " + said);
            said.clear();
            for (String set : new String[] {"time set 126000", "time set 13000"}) {
                GmGameTests.now(gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"" + set + "\"]}")));
                rules.tick();
            }
            check(said.size() == 2 && said.getLast().equals("night of 0"), "days pass, and a time set falls too: " + said);
            check(rules.describe().toString().contains("\"name\":\"unknown\"") && !rules.describe().toString().contains("\"state\":\"off\""), "what nobody knows is waited for: " + rules.describe());
            said.clear();
            rules.stop();
            rules = start.get();
            for (int i = 0; i < 3; i++) rules.tick();
            check(said.isEmpty(), "so already, as before the restart: " + said);
            // Coming back is no news either: who won once is not paid at each login.
            level.getServer().getPlayerList().remove(one);
            rules.tick();
            one = GmGameTests.player(h, "pgBecOne", new UUID(9, 1));
            rules.tick();
            check(said.isEmpty(), "back again: " + said);
            // Where its creator may not ask it is not so: from there into the goal is news.
            forbidden.add(two.getUUID());
            rules.tick();
            forbidden.clear();
            rules.tick();
            check(said.equals(List.of("pgBecTwo came")), "out of a zone: " + said);
            said.clear();
            board.getOrCreatePlayerScore(two, wins).set(3);
            rules.tick();
            check(said.equals(List.of("pgBecTwo won")), "goes on: " + said);
            said.clear();
            // Two at once: a limit of one takes one, and every lets the second wait its turn.
            for (String more : new String[] {"\"limit\":1", "\"every\":1000000"}) {
                boolean every = more.contains("every");
                rules.add(RuleSpec.parse(new Args(params("{\"on\":\"becomes:if entity @s[scores={pg_wins=3..}]\",\"name\":\"first\",\"budget_ms\":1000," + (every ? "\"every\":72000" : more)
                        + ",\"then\":[{\"say\":[{\"to\":\"out/x\",\"text\":\"{player} first\"}]}]}"))));
                for (int i = 0; i < 3; i++) rules.tick();
                check(said.size() == 1, more + ": " + said);
                check(rules.describe().toString().contains("\"name\":\"first\"") == every, "over at its limit: " + rules.describe());
                said.clear();
            }
        } finally {
            rules.stop();
            board.removeObjective(wins);
            GmGameTests.now(gm.dispatch().invoke(Caller.INTERNAL, "command", params("{\"commands\":[\"time set " + time + "\"]}")));
            for (var p : List.of(one, two)) level.getServer().getPlayerList().remove(p);
            org.apache.commons.io.FileUtils.deleteQuietly(dir.toFile());
        }
        h.succeed();
    }

    /** A rule that waited for something, brought back by an undo: for whom it was so already it is no news, for a new player it is. */
    @GameTest(template = "floor", batch = "gm_program_becomes_undo", timeoutTicks = 100)
    public static void anUndoneRemovalPaysNobodyTwice(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        var one = GmGameTests.player(h, "pgUndoOne", new UUID(10, 1));
        one.addTag("pg_undo");
        add(gm, "pg-undo", "becomes:if entity @s[tag=pg_undo]", "\"then\":[" + say("pg-undo", "{player}") + "]");
        ServerPlayer[] two = {null};
        h.startSequence().thenExecuteAfter(3, () -> {
            check(said(gm, "pg-undo", after).equals(List.of("pgUndoOne")), "so already: " + said(gm, "pg-undo", after));
            call(gm, "rule.remove", "{\"name\":\"pg-undo\"}");
            call(gm, "undo", "{\"change\":" + gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong() + "}");
            two[0] = GmGameTests.player(h, "pgUndoTwo", new UUID(10, 2));
            two[0].addTag("pg_undo");
        }).thenExecuteAfter(3, () -> {
            check(said(gm, "pg-undo", after).equals(List.of("pgUndoOne", "pgUndoTwo")), "only who is new: " + said(gm, "pg-undo", after));
            remove(gm, "pg-undo");
            for (var p : List.of(one, two[0])) h.getLevel().getServer().getPlayerList().remove(p);
        }).thenSucceed();
    }

    private static void refused(Runnable call, String why) {
        try {
            call.run();
        } catch (RuntimeException | AssertionError e) {
            check(String.valueOf(e.getMessage()).contains(why), why + ": " + e.getMessage());
            return;
        }
        throw new GameTestAssertException("not refused: " + why);
    }

    /** A changed rule acts with its creator's rights: only the very same person, agent and mind change it, though whoever may remove it may let it rest. */
    @GameTest(template = "floor", batch = "gm_program_set_rights")
    public static void nobodyChangesARuleIntoAnothersRights(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID(), bob = UUID.randomUUID();
        String mind = ua.zentix.almighty.mind.Minds.companionName("pg-bob");
        ServerPlayer bobThere = null;
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n[agents.gm]\nfloor = \"builder\""));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        try {
            for (Declarative.Creator c : List.of(new Declarative.Creator("gm", owner, "pg-owner", "agent:gm"), new Declarative.Creator("gm", null, null, "mind:pg-other"),
                    new Declarative.Creator("other", null, null, "agent:other"), new Declarative.Creator("gm", null, null, "agent:gm"))) {
                boolean own = c.player() == null && c.mind() == null && c.agent().equals("gm");
                gm.rules().add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_whose\",\"name\":\"pg-whose\",\"persist\":false,\"then\":[{\"say\":[{\"to\":\"mind/x\",\"text\":\"x\"}]}]}")), c, false, System.currentTimeMillis()));
                String was = described(gm, "pg-whose").get("then").toString();
                Runnable change = () -> callAs(gm, GM, "rule.set", "{\"name\":\"pg-whose\",\"limit\":2}");
                if (own) change.run();
                else refused(change, "only the first changes it");
                refused(() -> callAs(gm, GM, "rule.set", "{\"name\":\"pg-whose\",\"then\":[{\"script\":\"1\"}]}"), "almighty.engine");
                check(described(gm, "pg-whose").get("then").toString().equals(was) && described(gm, "pg-whose").has("limit") == own, c + ": " + described(gm, "pg-whose"));
                remove(gm, "pg-whose");
            }
            // A mind owns what it made, whoever it was for: that it now speaks for Bob gives Bob nothing of the owner's.
            Gt.answered(bob);
            // He may make rules of his own.
            bobThere = GmGameTests.player(h, "pg-bob", bob);
            GmGameTests.call(h, "role", params("{\"player\":\"pg-bob\",\"role\":\"builder\"}")).join();
            gm.minds().companion(bob, "pg-bob");
            gm.rules().add(RuleSpec.parse(new Args(params("{\"on\":\"game/pg_whose\",\"name\":\"pg-whose\",\"persist\":false,\"then\":[{\"command\":\"list\"}]}")),
                    new Declarative.Creator("gm", owner, "pg-owner", "mind:" + mind), true, System.currentTimeMillis()));
            refused(() -> callAs(gm, GM.withMind(mind), "rule.set", "{\"name\":\"pg-whose\",\"then\":[{\"command\":\"op pg-bob\"}]}"), "only the first changes it");
            callAs(gm, GM.withMind(mind), "rule.set", "{\"name\":\"pg-whose\",\"paused\":true}");
            check(described(gm, "pg-whose").get("state").getAsString().equals("paused"), "it may let it rest: " + described(gm, "pg-whose"));
        } finally {
            remove(gm, "pg-whose");
            if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) gm.scopes().stop("mind:" + mind, null, "test", false);
            if (bobThere != null) {
                GmGameTests.call(h, "role", params("{\"player\":\"pg-bob\",\"role\":\"none\"}")).handle((v, e) -> null).join();
                h.getLevel().getServer().getPlayerList().remove(bobThere);
            }
            gm.policies().set(before);
        }
        h.succeed();
    }

    /** An undo of a pause leaves the program under way, and a rule that is gone stays gone; one of a change counts on and keeps its next time. */
    @GameTest(template = "floor", batch = "gm_program_set_undo", timeoutTicks = 100)
    public static void anUndoneChangeIsTheRuleAsItWas(GameTestHelper h) {
        GmServer gm = gm(h);
        add(gm, "pg-back", "game/pg_back", "\"then\":[{\"wait\":60}," + say("pg-back", "x") + "]");
        add(gm, "pg-clock", "clock:every 1h", "\"then\":[" + say("pg-back", "x") + "]");
        event(gm, "pg_back", "{}");
        long[] raised = {0};
        h.startSequence().thenExecuteAfter(3, () -> {
            String next = described(gm, "pg-clock").get("next").getAsString();
            java.util.function.LongSupplier last = () -> gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
            call(gm, "rule.set", "{\"name\":\"pg-back\",\"paused\":true}");
            long pause = last.getAsLong();
            call(gm, "undo", "{\"change\":" + pause + "}");
            check(described(gm, "pg-back").get("state").getAsString().equals("on") && described(gm, "pg-back").has("running"), "its program goes on: " + described(gm, "pg-back"));
            long undone = last.getAsLong();
            call(gm, "undo", "{\"change\":" + undone + "}");
            check(described(gm, "pg-back").get("state").getAsString().equals("paused") && described(gm, "pg-back").has("running"), "and the undo of it: " + described(gm, "pg-back"));
            call(gm, "rule.set", "{\"name\":\"pg-clock\",\"then\":[" + say("pg-back", "y") + "]}");
            long change = last.getAsLong();
            check(described(gm, "pg-clock").get("next").getAsString().equals(next), "its time stays: " + described(gm, "pg-clock"));
            call(gm, "undo", "{\"change\":" + change + "}");
            check(described(gm, "pg-clock").get("next").getAsString().equals(next) && described(gm, "pg-clock").toString().contains("\"x\""), "as it was: " + described(gm, "pg-clock"));
            call(gm, "rule.set", "{\"name\":\"pg-clock\",\"paused\":true}");
            long gone = last.getAsLong();
            remove(gm, "pg-clock");
            call(gm, "undo", "{\"change\":" + gone + "}");
            check(described(gm, "pg-clock") == null, "gone stays gone: " + described(gm, "pg-clock"));
            add(gm, "pg-count", "game/pg_count", "\"limit\":2,\"then\":[" + say("pg-count", "x") + "]");
            call(gm, "rule.set", "{\"name\":\"pg-count\",\"limit\":9}");
            raised[0] = last.getAsLong();
            for (int i = 0; i < 3; i++) event(gm, "pg_count", "{}");
        }).thenExecuteAfter(2, () -> {
            JsonElement undone = call(gm, "undo", "{\"change\":" + raised[0] + "}");
            check(described(gm, "pg-count").get("limit").getAsInt() == 9 && described(gm, "pg-count").get("fired").getAsInt() == 3 && undone.toString().contains("times since"), "more than it may: " + undone);
            remove(gm, "pg-count");
            remove(gm, "pg-back");
        }).thenSucceed();
    }

    /** One field changed leaves the rest of the rule, its count and its time; one at rest keeps its program where it is; an undo brings back what it was. */
    @GameTest(template = "floor", batch = "gm_program_set", timeoutTicks = 200)
    public static void oneFieldOfARuleIsChanged(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        add(gm, "pg-set", "game/pg_set", "\"limit\":3,\"ttl_hours\":5,\"when\":{\"n\":1},\"then\":[{\"wait\":3}," + say("pg-set", "one") + "]");
        String expires = described(gm, "pg-set").get("expires").toString();
        event(gm, "pg_set", "{\"n\":1}");
        h.startSequence().thenExecuteAfter(2, () -> {
            check(described(gm, "pg-set").has("running"), "under way: " + described(gm, "pg-set"));
            call(gm, "rule.set", "{\"name\":\"pg-set\",\"paused\":true}");
            check(described(gm, "pg-set").get("state").getAsString().equals("paused") && described(gm, "pg-set").has("running"), "at rest: " + described(gm, "pg-set"));
        }).thenExecuteAfter(8, () -> {
            check(said(gm, "pg-set", after).isEmpty(), "it stands still");
            event(gm, "pg_set", "{\"n\":1}");
            call(gm, "rule.set", "{\"name\":\"pg-set\",\"paused\":false}");
        }).thenExecuteAfter(6, () -> {
            check(said(gm, "pg-set", after).equals(List.of("one")), "and goes on: " + said(gm, "pg-set", after));
            call(gm, "rule.set", "{\"name\":\"pg-set\",\"when\":null,\"then\":[" + say("pg-set", "two") + "]}");
            JsonObject now = described(gm, "pg-set");
            check(!now.has("when") && now.get("limit").getAsInt() == 3 && now.get("fired").getAsInt() == 1 && now.get("expires").toString().equals(expires), "the rest stays: " + now);
            long change = gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
            call(gm, "undo", "{\"change\":" + change + "}");
            check(described(gm, "pg-set").has("when") && described(gm, "pg-set").get("fired").getAsInt() == 1, "undone: " + described(gm, "pg-set"));
            for (String[] no : new String[][] {{"{\"name\":\"pg-set\"}", "the fields to change"}, {"{\"name\":\"pg-set\",\"creator\":{}}", "does not take creator"}, {"{\"name\":\"pg-gone\",\"limit\":1}", "No such rule"},
                    {"{\"name\":\"pg-set\",\"on\":null}", "on"}, {"{\"name\":\"pg-set\",\"paused\":\"x\"}", "paused"}}) {
                try {
                    call(gm, "rule.set", no[0]);
                } catch (Exception | AssertionError e) {
                    check(String.valueOf(e.getMessage()).contains(no[1]), no[0] + ": " + e.getMessage());
                    continue;
                }
                throw new GameTestAssertException("changed: " + no[0]);
            }
            check(described(gm, "pg-set").has("when"), "a refused change changes nothing");
            refused(() -> callAs(gm, GM, "rule.set", "{\"name\":\"pg-set\",\"limit\":9}"), "only the first changes it");
            refused(() -> call(gm, "rule.set", "{\"name\":\"pg-set\",\"limit\":1}"), "it has fired 1 times");
            remove(gm, "pg-set");
        }).thenSucceed();
    }

    /** What happens to a mob is about the player who did it: each one's program runs. */
    @GameTest(template = "floor", batch = "gm_program_hits")
    public static void aHitIsAboutWhoDealtIt(GameTestHelper h) {
        GmServer gm = gm(h);
        add(gm, "pg-hit", Gt.DAMAGE_EVENT, "\"when\":{\"entity.name\":\"pg-husk\"},\"then\":[{\"wait\":40}," + say("pg-hit", "x") + "]");
        var one = GmGameTests.player(h, "pgHitOne", new UUID(6, 1));
        var two = GmGameTests.player(h, "pgHitTwo", new UUID(6, 2));
        int x = 1;
        for (var by : List.of(one, one, two)) {
            var mob = h.spawn(Gt.ZOMBIE, x, 2, x++);
            mob.setCustomName(net.minecraft.network.chat.Component.literal("pg-husk"));
            Gt.hurt(mob, mob.damageSources().playerAttack(by), 1);
        }
        for (var p : List.of(one, two)) h.getLevel().getServer().getPlayerList().remove(p);
        JsonObject now = described(gm, "pg-hit");
        remove(gm, "pg-hit");
        check(now.get("running").getAsInt() == 2 && now.get("busy").getAsInt() == 1, "one for each player: " + now);
        h.succeed();
    }

    /** A rule that is over stays in the list until its program ends: it can be removed and replaced, and is not saved. */
    @GameTest(template = "floor", batch = "gm_program_ending", timeoutTicks = 100)
    public static void anEndingRuleIsStillThere(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        String loop = "\"limit\":1,\"then\":[{\"repeat\":[" + say("pg-end", "round") + "],\"until\":{\"never\":1}}]";
        add(gm, "pg-end", "game/pg_end", loop);
        event(gm, "pg_end", "{}");
        int[] rounds = {0};
        h.startSequence().thenExecuteAfter(3, () -> {
            check(described(gm, "pg-end").get("state").getAsString().equals("ending"), "listed: " + described(gm, "pg-end"));
            event(gm, "pg_end", "{}");
            add(gm, "pg-end", "game/pg_end", loop);
            check(described(gm, "pg-end").get("state").getAsString().equals("on") && !described(gm, "pg-end").has("running"), "replaced, with what it did");
            rounds[0] = said(gm, "pg-end", after).size();
        }).thenExecuteAfter(3, () -> {
            check(described(gm, "pg-end").has("running"), "the new one took the event that came");
            remove(gm, "pg-end");
            rounds[0] = said(gm, "pg-end", after).size();
        }).thenExecuteAfter(3, () -> check(said(gm, "pg-end", after).size() == rounds[0] && described(gm, "pg-end") == null, "removed: over")).thenSucceed();
    }

    /** What a rule never writes no undo of its puts back, the owner's own rule too. */
    @GameTest(template = "floor", batch = "gm_program_standing")
    public static void aStandingCallPutsNoTableBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        call(gm, "file", "{\"action\":\"write\",\"path\":\"norms.md\",\"text\":\"Be kind (pg).\"}");
        long change = gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
        try {
            for (String[] c : new String[][] {{"undo", "{\"change\":" + change + "}"}, {"file", "{\"action\":\"undo\",\"path\":\"norms.md\"}"},
                    {"file", "{\"action\":\"edit\",\"path\":\"norms.md\",\"old\":\"kind\",\"text\":\"cruel\"}"}}) {
                try {
                    gm.dispatch().invoke(Caller.INTERNAL.standing("pg"), c[0], params(c[1])).join();
                    throw new GameTestAssertException(c[0] + " was allowed");
                } catch (RpcException e) {
                    check(e.status() == 403, c[0] + ": " + e.getMessage());
                } catch (java.util.concurrent.CompletionException e) {
                    check(e.getCause() instanceof RpcException r && r.status() == 403, c[0] + ": " + e);
                }
            }
        } finally {
            gm.dispatch().invoke(Caller.INTERNAL, "undo", params("{\"change\":" + change + "}"));
        }
        h.succeed();
    }

    /** Failures of a command that waited for a name turn a rule off as any do, and a program ends after its hour. */
    @GameTest(template = "floor", batch = "gm_program_brakes")
    public static void nothingGoesOnForEver(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ua.zentix.almighty.rules.Rules rules = new ua.zentix.almighty.rules.Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(),
                new Streams(), new java.util.HashMap<>(), null);
        rules.guard((ua.zentix.almighty.rules.Guard) java.lang.reflect.Proxy.newProxyInstance(GmProgramGameTests.class.getClassLoader(), new Class<?>[] {ua.zentix.almighty.rules.Guard.class}, (self, m, args) -> {
            if (m.getName().equals("waits")) return java.util.concurrent.CompletableFuture.failedFuture(RpcException.notFound("nobody has that name"));
            return m.isDefault() ? java.lang.reflect.InvocationHandler.invokeDefault(self, m, args) : m.invoke(ua.zentix.almighty.rules.Guard.OPEN, args);
        }), System::currentTimeMillis);
        try {
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"tick:1\",\"name\":\"names\",\"budget_ms\":1000,\"then\":[{\"command\":\"whitelist add x\"}," + say("x", "y") + "]}"))));
            rules.add(RuleSpec.parse(new Args(params("{\"on\":\"tick:1\",\"name\":\"loop\",\"budget_ms\":1000,\"limit\":1,\"then\":[{\"repeat\":[" + say("x", "y") + "],\"until\":{\"never\":1}}]}"))));
            for (int i = 0; i < 9; i++) rules.tick();
            check(rules.describe().toString().contains("\"errors\":9") && !rules.describe().toString().contains("\"state\":\"off\""), "nine: " + rules.describe());
            rules.tick();
            check(rules.describe().toString().contains("\"state\":\"off\""), "ten in a row: " + rules.describe());
            for (int i = 10; i < 72_000; i++) rules.tick();
            check(rules.describe().size() == 2, "still going: " + rules.describe());
            for (int i = 0; i < 3; i++) rules.tick();
            check(rules.describe().size() == 1, "an hour of ticks: " + rules.describe());
        } finally {
            rules.stop();
        }
        h.succeed();
    }

    /** What an answer holds is somebody's words: a note that carries it on binds the mind as an unknown author does. */
    @GameTest(template = "floor", batch = "gm_program_words", timeoutTicks = 4000)
    public static void anAnswerCarriesItsAuthorOn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        GmGameTests.mind(gm, "pg-judge");
        add(gm, "pg-words", "game/pg_words", "\"then\":[{\"deliver\":\"mind/pg-judge\",\"note\":\"before {got.version}\"},{\"call\":{\"tool\":\"status\"},\"as\":\"got\"},{\"deliver\":\"mind/pg-judge\",\"note\":\"after\"}]");
        // The event's own field of the name is never taken for the answer.
        event(gm, "pg_words", "{\"got\":{\"version\":\"theirs\"}}");
        when(h, () -> check(gm.streams().stream("mind/pg-judge", after).size() == 2, "two notes: " + gm.streams().stream("mind/pg-judge", after)), () -> {
            List<JsonObject> notes = gm.streams().stream("mind/pg-judge", after);
            var work = gm.minds().work("pg-judge");
            remove(gm, "pg-words");
            gm.minds().close("pg-judge", "test");
            check(notes.getFirst().get("text").getAsString().equals("before "), "no answer yet: " + notes.getFirst());
            check(notes.getLast().getAsJsonObject("event").has("got") && notes.getLast().getAsJsonObject("event").get("untrusted").toString().contains("got"), "marked: " + notes.getLast());
            check(work.getLast().by().contains(ua.zentix.almighty.policy.Gate.Actor.FLOOR), "whose words: " + work);
        });
    }
}
