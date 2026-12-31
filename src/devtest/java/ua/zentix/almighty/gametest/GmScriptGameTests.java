package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
//? if >=26.1 {
/*import net.minecraft.world.entity.animal.pig.Pig;
*///?} else {
import net.minecraft.world.entity.animal.Pig;
//?}
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.rules.RuleSpec;
import ua.zentix.almighty.rules.Rules;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * GM scripts and rules in the world. Rules attach to the shared server bus: each test removes its rules in
 * {@code finally}, or a failed test would leave them handling subsequent tests' events.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmScriptGameTests {
    private GmScriptGameTests() {}

    /** Start a script (it runs on its own thread: its answer comes in a later tick). */
    private static java.util.concurrent.CompletableFuture<JsonElement> script(GameTestHelper h, String code, JsonObject args, String more) {
        JsonObject p = more == null ? new JsonObject() : com.google.gson.JsonParser.parseString(more).getAsJsonObject();
        p.addProperty("code", code);
        if (args != null) p.add("args", args);
        return call(h, "script", p);
    }

    /** A script's answer, once it came. */
    private static JsonObject answer(java.util.concurrent.CompletableFuture<JsonElement> f) {
        check(f.isDone(), "the script has not answered yet");
        return f.join().getAsJsonObject();
    }

    private static JsonObject rule(GameTestHelper h, String event, String name, String script, Object... more) {
        JsonObject p = new JsonObject();
        p.addProperty("on", event);
        p.addProperty("name", name);
        if (script != null) {
            JsonObject step = new JsonObject();
            step.addProperty("script", script);
            com.google.gson.JsonArray then = new com.google.gson.JsonArray();
            then.add(step);
            p.add("then", then);
        }
        for (int i = 0; i < more.length; i += 2) {
            Object v = more[i + 1];
            if (v instanceof Number n) p.addProperty((String) more[i], n);
            else if (v instanceof Boolean b) p.addProperty((String) more[i], b);
            else p.addProperty((String) more[i], String.valueOf(v));
        }
        return now(call(h, "rule.add", p)).getAsJsonObject();
    }

    /** The message from a method parameter-parse error (before the server thread). */
    private static String rejected(GameTestHelper h, String method, JsonObject params) {
        try {
            gm(h).dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, method, params);
        } catch (RpcException e) {
            return e.getMessage();
        }
        throw new GameTestAssertException(method + " accepted " + params);
    }

    private static void drop(GameTestHelper h, String... names) {
        GmServer gm = GmServer.of(h.getLevel().getServer());
        if (gm == null) return;
        for (String name : names) {
            JsonObject p = new JsonObject();
            p.addProperty("name", name);
            try {
                gm.rules().remove(new Args(p), c -> true);
            } catch (RpcException e) {
                // Already removed (limit), or never added.
            }
        }
    }

    private static long feedEnd(GmServer gm) {
        return gm.streams().last();
    }

    /** Feed event after {@code after} with this type and rule matching the predicate; null if absent. */
    private static JsonObject find(GmServer gm, long after, String type, Predicate<JsonObject> test) {
        JsonArray events;
        try {
            events = gm.streams().read(after, 4096, 0).getAsJsonArray("events");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GameTestAssertException("feed interrupted");
        }
        for (JsonElement e : events) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("type").getAsString().equals(type) && test.test(o)) return o;
        }
        return null;
    }

    private static boolean of(JsonObject event, JsonObject rule) {
        return event.has("rule") && event.get("rule").getAsLong() == rule.get("rule").getAsLong();
    }

    /**
     * 07.12b B, the rule tool description: a turned-off rule is listed once with state off and its reason; with detail
     * its script text comes back, without it no script body appears (top-level or in then). Who sees which rule is
     * unchanged by B (the test world's agents all hold undo.any, so it is not checked here).
     */
    private static void turnedOffRuleReadsBackWhole(GameTestHelper h, GmServer gm) {
        JsonArray concise = now(call(h, "rules", params("{\"query\":\"gm-test-throw\"}"))).getAsJsonArray();
        check(concise.size() == 1, "listed once: " + concise);
        JsonObject row = concise.get(0).getAsJsonObject();
        check(row.get("state").getAsString().equals("off") && row.has("reason"), "off with its reason: " + row);
        check(row.get("script").getAsBoolean() && !concise.toString().contains("throw new"), "no script body without detail: " + row);
        JsonObject full = now(call(h, "rules", params("{\"query\":\"gm-test-throw\",\"detail\":true}"))).getAsJsonArray().get(0).getAsJsonObject();
        check(full.get("then").toString().replace("\\u0027", "'").contains("throw new IllegalStateException('intentional')"), "detail: the text: " + full);
        JsonObject p = params("{\"on\":\"tick\",\"name\":\"gm-test-then-script\",\"limit\":100,\"every\":72000,"
                + "\"then\":[{\"script\":\"def secretBody = 1\"}]}");
        now(call(h, "rule.add", p));
        try {
            String thenRow = now(call(h, "rules", params("{\"query\":\"gm-test-then-script\"}"))).toString();
            check(thenRow.contains("\"script\":true") && !thenRow.contains("secretBody"), "then shows script: true: " + thenRow);
            check(now(call(h, "rules", params("{\"query\":\"gm-test-then-script\",\"detail\":true}"))).toString().contains("secretBody"),
                    "detail: then with its code");
        } finally {
            drop(h, "gm-test-then-script");
        }
    }

    private static JsonObject described(GmServer gm, String name) {
        for (JsonElement e : gm.rules().describe()) {
            JsonObject r = e.getAsJsonObject();
            if (r.has("name") && r.get("name").getAsString().equals(name)) return r;
        }
        return null;
    }

    /**
     * A script runs on its own thread and reaches the world through bridge methods (gm.command,
     * gm.call) and the owner's gm.sync block, whose value comes back as plain data (position {@code [x, y, z]}, block
     * string); {@code println} output and {@code gm.emit}. Errors return {@code ok: false} with a line number; parse
     * errors include text; a game class named outside gm.sync is refused before it runs; a refused call is an error the
     * script may catch. Unicode values exercise output and event serialization.
     */
    @GameTest(template = "floor", batch = "gm_script", timeoutTicks = 4000, skyAccess = true)
    public static void scriptsReachTheGame(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = feedEnd(gm);
        BlockPos p = h.absolutePos(new BlockPos(3, 2, 3));
        JsonObject args = new JsonObject();
        args.addProperty("x", p.getX());
        args.addProperty("y", p.getY());
        args.addProperty("z", p.getZ());
        var main = script(h, """
                def placed = gm.sync { server ->
                    def p = new BlockPos(args.x, args.y, args.z)
                    server.overworld().setBlock(p, Blocks.GOLD_BLOCK.defaultBlockState(), 3)
                    [pos: p, block: server.overworld().getBlockState(p)]
                }
                println "поставил"
                gm.emit([hello: 'мир', at: placed.pos])
                def refused = null
                try { gm.call('no.such.method', [:]) } catch (e) { refused = e.code }
                [pos: placed.pos, block: placed.block, n: 5, time: gm.command('time query daytime')[0].ok, refused: refused]
                """, args, "{\"sync_ms\":1000}");
        var npe = script(h, "def x = null\nx.foo()", null, null);
        JsonObject parse = answer(script(h, "def (", null, null));
        check(!parse.get("ok").getAsBoolean() && parse.get("error").getAsString().startsWith("Script failed to compile"), "parse: " + parse);
        // Refused before it runs, read from the parse (the deny list at the choke point; the compile checks it again).
        JsonObject outside = new JsonObject();
        outside.addProperty("code", "def s = Blocks.STONE\ngm.sync { server -> Blocks.DIRT }");
        check(rejected(h, "script", outside).contains("gm.sync"), "a game class outside gm.sync is refused");
        JsonObject inside = new JsonObject();
        inside.addProperty("code", "gm.sync { server -> Blocks.DIRT }");
        check(ua.zentix.almighty.policy.DenyList.reason("script", inside) == null, "inside gm.sync it is allowed");
        h.succeedWhen(() -> {
            JsonObject r = answer(main);
            check(r.get("ok").getAsBoolean(), "script: " + r);
            JsonObject value = r.getAsJsonObject("value");
            check(value.get("pos").toString().equals("[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]"), "position: " + value);
            check(value.get("block").getAsString().equals("minecraft:gold_block") && value.get("n").getAsInt() == 5, "value: " + value);
            check(value.get("time").getAsBoolean(), "gm.command: " + value);
            check(value.get("refused").getAsString().equals("not_found"), "a refused call is catchable with its code: " + value);
            check(r.get("output").getAsString().contains("поставил"), "output: " + r);
            check(r.get("calls").getAsInt() == 3, "its calls are counted: " + r);
            h.assertBlockPresent(Blocks.GOLD_BLOCK, new BlockPos(3, 2, 3));
            JsonObject emit = find(gm, after, "emit", e -> e.has("script"));
            check(emit != null && emit.getAsJsonObject("data").get("hello").getAsString().equals("мир"), "gm.emit: " + emit);
            JsonObject e = answer(npe);
            check(!e.get("ok").getAsBoolean() && e.get("line").getAsInt() == 2 && e.get("error").getAsString().contains("NullPointerException"),
                    "error: " + e);
        });
    }

    /**
     * 07.12b A, the script tool description: {@code gm.call} takes a tool's name and the tool's arguments, routed as the
     * MCP endpoint routes them ({@code area} prepare with {@code from}/{@code to} reaches {@code area.prepare} with
     * {@code from}/{@code to}; {@code status} with {@code player} answers that player); a wrong argument throws the
     * tool's own text; a name that is neither a tool nor a method throws a 404 naming the tools; a method no tool
     * reaches ({@code players}) still answers.
     */
    @GameTest(template = "floor", batch = "gm_script_tools", timeoutTicks = 2000)
    public static void aScriptCallsItsTools(GameTestHelper h) {
        var players = h.getLevel().getServer().getPlayerList();
        var tooler = GmGameTests.player(h, "gt-tooler", java.util.UUID.randomUUID());
        BlockPos p = h.absolutePos(new BlockPos(1, 2, 1));
        JsonObject args = new JsonObject();
        args.addProperty("x", p.getX());
        args.addProperty("z", p.getZ());
        var main = script(h, """
                def r = [:]
                def area = gm.call('area', [action: 'prepare', from: [args.x, args.z], to: [args.x, args.z]])
                r.area = area.id != null
                gm.call('area', [action: 'release', id: area.id])
                r.pos = gm.call('status', [player: 'gt-tooler']).pos
                try { gm.call('status', [nonsense: 1]) } catch (e) { r.bad = [status: e.status, message: e.message] }
                try { gm.call('rule.list') } catch (e) { r.missing = [status: e.status, message: e.message] }
                r.players = gm.call('players') != null
                try { gm.call('job', [id: 1, wait: true]) } catch (e) { r.typed = e.status }
                try { gm.call('script', [code: '1']) } catch (e) { r.nested = e.message }
                r
                """, args, null);
        h.succeedWhen(() -> {
            JsonObject r = answer(main);
            // The test server has one player slot, which other tests count on.
            if (players.getPlayer(tooler.getUUID()) != null) players.remove(tooler);
            check(r.get("ok").getAsBoolean(), "script: " + r);
            JsonObject v = r.getAsJsonObject("value");
            check(v.get("area").getAsBoolean(), "area prepare with from/to: " + v);
            check(v.get("pos").isJsonArray() && v.getAsJsonArray("pos").size() == 3, "status with player answers that player's position: " + v);
            JsonObject bad = v.getAsJsonObject("bad");
            check(bad.get("status").getAsInt() == 400 && bad.get("message").getAsString().contains("nonsense"), "the tool's own text: " + bad);
            JsonObject missing = v.getAsJsonObject("missing");
            check(missing.get("status").getAsInt() == 404 && missing.get("message").getAsString().contains("rule,"), "a 404 naming the tools: " + missing);
            check(v.get("players").getAsBoolean(), "a method no tool reaches: " + v);
            check(v.get("typed").getAsInt() == 400, "a wrongly typed argument is a 400 the script may catch: " + v);
            check(v.get("nested").getAsString().contains("does not start scripts"), "a script starts no script: " + v);
        });
    }

    /**
     * Game 08.12: what a script gives a call arrives whole. A 20 000-character text written with {@code gm.call('file')}
     * reads back unchanged (the bounds of a script's answer are for what the GM reads, never for what a call is given:
     * a settings text, two source files and a 1 001-op build were cut there; lists and maps: {@code JsonTest}).
     */
    @GameTest(template = "floor", batch = "gm_script_exact", timeoutTicks = 4000)
    public static void aScriptsCallArgumentsArriveWhole(GameTestHelper h) {
        var main = script(h, """
                def text = (0..<2000).collect { String.format('%09d', it) }.join('\\n') + '\\n'
                gm.call('file', [action: 'write', path: 'games/gt-exact/long.txt', text: text, base: 'new'])
                def back = gm.call('file', [action: 'read', path: 'games/gt-exact/long.txt']).text
                [sent: text.length(), read: back.length(), same: back == text]
                """, null, null);
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            JsonObject r = answer(main);
            JsonObject v = r.getAsJsonObject("value");
            check(r.get("ok").getAsBoolean(), "script: " + r);
            check(v.get("sent").getAsInt() == 20_000 && v.get("read").getAsInt() == 20_000 && v.get("same").getAsBoolean(),
                    "the text arrived whole: " + v);
        });
    }

    /**
     * The world never waits for a script. While one script spins on its own thread and another makes a hundred
     * world calls, the server keeps ticking, and the calls' time on the server thread stays within the tick budget
     * ({@code work.ms_per_tick}) in every tick ({@code tick_ms_max}: past the budget run only the call running when it ran out and the one call
     * tick end always runs, {@code call_ms_max} each).
     * Measured per script.
     */
    // GameTest ticks do not wait out 50 ms: the timeout is generous, the check counts ticks while the spin lasts.
    @GameTest(template = "floor", batch = "gm_script_budget", timeoutTicks = 40_000, skyAccess = true)
    public static void aLongScriptNeverRaisesATickAboveBudget(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        var spin = script(h, "long t = System.nanoTime(); while (System.nanoTime() - t < 1_000_000_000L) {}; Thread.currentThread().name", null, null);
        var calls = script(h, String.format(Locale.ROOT, """
                for (int i = 0; i < 100; i++) gm.command("setblock %d %d %d " + (i %% 2 == 0 ? 'stone' : 'air'))
                'called'
                """, p.getX(), p.getY(), p.getZ()), null, null);
        int start = h.getLevel().getServer().getTickCount();
        int[] spun = {-1};
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            if (spun[0] < 0 && spin.isDone()) spun[0] = h.getLevel().getServer().getTickCount() - start;
            check(spin.isDone() && calls.isDone(), "scripts still running");
            JsonObject s = answer(spin), c = answer(calls);
            check(s.get("ok").getAsBoolean() && c.get("ok").getAsBoolean() && c.get("calls").getAsInt() == 100, "scripts: " + s + ", " + c);
            check(s.get("value").getAsString().startsWith("Almighty script #"), "its code ran on its own thread: " + s);
            // A second of spinning: the old model held the server thread all that time (no tick at all).
            check(spun[0] >= 10, "the server ticked while it spun: " + spun[0] + " ticks");
            // A call starts only while the tick's budget lasts: past it run at most the call running then and tick end's one.
            double worst = c.get("tick_ms_max").getAsDouble(), call = c.get("call_ms_max").getAsDouble(), budget = gm.ticks().budgetNanos() / 1e6;
            check(worst <= budget + 2 * call + 2, "its calls' time per tick stayed within the budget: worst " + worst + " ms against "
                    + budget + " ms and its longest call " + call + " ms");
        });
    }

    /**
     * {@code script {path, args}}: the file's text runs as sent code would, one file uses another's through
     * {@code evaluate}, a missing file is the file tree's 404, a file changed since the caller's version does
     * not run, and the audit names the path and version, not the text.
     */
    @GameTest(template = "floor", batch = "gm_script_path", timeoutTicks = 4000, skyAccess = true)
    public static void aScriptRunsFromAFile(GameTestHelper h) throws RpcException {
        GmServer gm = gm(h);
        now(call(h, "file", params("{\"action\":\"write\",\"path\":\"games/gm-test-path/lib.groovy\",\"text\":\"[twice: { it * 2 }]\"}")));
        String version = now(call(h, "file", params("{\"action\":\"write\",\"path\":\"games/gm-test-path/run.groovy\",\"text\":"
                + "\"evaluate(gm.call('file', [action: 'read', path: 'games/gm-test-path/lib.groovy']).text).twice(args.n)\"}")))
                .getAsJsonObject().get("version").getAsString();
        try {
            gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "script", params("{\"path\":\"games/gm-test-path/none.groovy\"}"));
            throw new GameTestAssertException("a missing file ran");
        } catch (RpcException e) {
            check(e.status() == 404, "a missing file: " + e.status() + " " + e.getMessage());
        }
        check(rejected(h, "script", params("{\"path\":\"games/gm-test-path/run.groovy\",\"code\":\"1\"}")).contains("exactly one"), "one source");
        String run = "{\"path\":\"games/gm-test-path/run.groovy\"%s}";
        check(rejected(h, "script", params(run, "")).contains("version"), "the caller names the version it knows");
        now(call(h, "file", params("{\"action\":\"write\",\"path\":\"games/gm-test-path/run.groovy\",\"text\":\"'later'\"}")));
        check(rejected(h, "script", params(run, ",\"version\":\"" + version + "\"")).contains("not run"), "somebody's later text does not run");
        now(call(h, "file", params("{\"action\":\"undo\",\"path\":\"games/gm-test-path/run.groovy\"}")));
        check(rejected(h, "script", params(run, ",\"version\":\"" + version.substring(0, 10) + "\"")).contains("not run"), "a part of the version pins nothing");
        var f = call(h, "script", params("{\"path\":\"games/gm-test-path/run.groovy\",\"version\":\"" + version + "\",\"args\":{\"n\":21}}"));
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            JsonObject r = answer(f);
            check(r.get("ok").getAsBoolean() && r.get("value").getAsInt() == 42, "the file ran: " + r);
            String rows = gm.audit().recent(50, e -> e.get("method").getAsString().equals("script") && e.toString().contains("gm-test-path/run.groovy")
                    && e.get("outcome").getAsString().equals("ok")).toString();
            check(rows.contains(version) && !rows.contains("evaluate("), "the audit names the path and version: " + rows);
            for (String name : List.of("lib", "run")) now(call(h, "file", params("{\"action\":\"purge\",\"path\":\"games/gm-test-path/" + name + ".groovy\"}")));
        });
    }

    /**
     * {@code scripts.threads} counts scripts that compute: beside as many sleeping scripts as there are slots and one held
     * by a pause before its next call, another starts and ends at once; and a stop ends the waiting ones.
     */
    @GameTest(template = "floor", batch = "gm_script_slots", timeoutTicks = 40_000, skyAccess = true)
    public static void waitingScriptsTakeNoSlot(GameTestHelper h) {
        GmServer gm = gm(h);
        List<Long> waiting = new java.util.ArrayList<>();
        for (int i = 0; i < ua.zentix.almighty.GmConfig.SCRIPTS_THREADS.get(); i++) {
            waiting.add(now(call(h, "script", params("{\"code\":\"gm.sleep(600000)\",\"wait\":0,\"timeout_s\":120,\"scope\":\"gm-slots-asleep\"}")))
                    .getAsJsonObject().get("id").getAsLong());
        }
        waiting.add(now(call(h, "script", params("{\"code\":\"while (true) gm.call('status', [:])\",\"wait\":0,\"timeout_s\":120,\"scope\":\"gm-slots-held\"}")))
                .getAsJsonObject().get("id").getAsLong());
        java.util.concurrent.CompletableFuture<?>[] quick = {null};
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            if (quick[0] == null) {
                for (long id : waiting) {
                    check(gm.jobs().get(id).state() == ua.zentix.almighty.work.Job.State.RUNNING, "it started: " + gm.jobs().get(id).describe());
                }
                now(call(h, "scope.pause", params("{\"name\":\"gm-slots-held\"}")));
                quick[0] = script(h, "1 + 1", null, null);
            }
            check(quick[0].isDone(), "a script beside waiting ones has not answered yet");
            check(((JsonElement) quick[0].join()).getAsJsonObject().get("value").getAsInt() == 2, "it ran: " + quick[0].join());
            if (!stopped[0]) {
                stopped[0] = true;
                for (String scope : List.of("asleep", "held")) now(call(h, "scope.stop", params("{\"name\":\"gm-slots-" + scope + "\"}")));
            }
            check(Thread.getAllStackTraces().keySet().stream().noneMatch(t -> waiting.stream().anyMatch(id -> t.getName().equals("Almighty script #" + id))),
                    "the stopped scripts' threads ended");
        });
    }

    /**
     * What a script returned, printed or failed with is whatever it read: whoever ran it and the owner are told, by its job, the
     * list, its end in the stream and a rule on that end; another agent only that it ran.
     */
    @GameTest(template = "floor", batch = "gm_script_told", timeoutTicks = 2_000, skyAccess = true)
    public static void aScriptsResultIsItsCallers(GameTestHelper h) throws Exception {
        var guests = ua.zentix.almighty.policy.Policy.parse("preset = \"public\"");
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var agents = ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32), "other", "o".repeat(32)));
        var mine = new ua.zentix.almighty.bridge.Caller(agents.get("gm"), "test");
        var other = new ua.zentix.almighty.bridge.Caller(agents.get("other"), "test");
        long from = feedEnd(gm);
        List<Long> ids = new java.util.ArrayList<>();
        java.util.function.BiFunction<ua.zentix.almighty.bridge.Caller, String[], JsonElement> ask = (who, call) -> {
            try {
                return gm.dispatch().invoke(who, call[0], params(call[1])).join();
            } catch (RpcException e) {
                throw new GameTestAssertException(call[0] + ": " + e.getMessage());
            }
        };
        var owners = ua.zentix.almighty.policy.Policy.parse("preset = \"private\"");
        // One after the other: how many run at once is limited.
        java.util.function.Consumer<String> run = code -> {
            gm.policies().set(owners);
            ids.add(ask.apply(mine, new String[] {"script", "{\"code\":\"" + code + "\",\"wait\":0}"}).getAsJsonObject().get("id").getAsLong());
        };
        run.accept("println 'gem-printed'; 'gem-returned'");
        for (String who : List.of("gm", "other")) {
            try {
                gm.rules().add(ua.zentix.almighty.rules.RuleSpec.parse(new ua.zentix.almighty.bridge.Args(params("{\"on\":\"system\",\"name\":\"told-" + who
                        + "\",\"persist\":false,\"budget_ms\":50,\"when\":{\"type\":\"job\",\"output\":{\"contains\":\"gem\"}},\"then\":[{\"say\":[{\"to\":\"out/told-" + who + "\",\"text\":\"{output}\"}]}]}")),
                        new ua.zentix.almighty.rules.Declarative.Creator(who, null, null, "agent:" + who), false, System.currentTimeMillis()));
            } catch (RpcException e) {
                throw new GameTestAssertException(e.getMessage());
            }
        }
        Runnable ended = () -> GmGameTests.inRealTime(gm.jobs().get(ids.getLast()).state().finished(), "it ended");
        h.startSequence().thenWaitUntil(ended).thenExecute(() -> run.accept("println 'gem-printed'; throw new IllegalStateException('gem-thrown')"))
                .thenWaitUntil(ended).thenIdle(2).thenExecute(() -> {
            try {
                gm.policies().set(guests);
                for (var who : List.of(mine, other)) {
                    boolean own = who == mine;
                    String events = ask.apply(who, new String[] {"events", "{\"streams\":[\"system\"],\"after\":" + from + "}"}).toString();
                    String list = ask.apply(who, new String[] {"jobs", "{\"detail\":true}"}).toString();
                    String each = "";
                    for (long id : ids) {
                        each += ask.apply(who, new String[] {"job", "{\"id\":" + id + ",\"detail\":true}"});
                        check(events.contains("\"job\":" + id) && list.contains("\"id\":" + id), "that it ran is anyone's to see: " + events + list);
                    }
                    check(each.contains("\"state\":\"done\"") && each.contains("\"state\":\"failed\"") && each.contains("IllegalStateException"), "how it ended too: " + each);
                    for (String gem : List.of("gem-printed", "gem-returned", "gem-thrown")) {
                        check(each.contains(gem) == own, who.name() + ", job, " + gem + ": " + each);
                        check(list.contains(gem) == own, who.name() + ", jobs, " + gem + ": " + list);
                        check(events.contains(gem) == own, who.name() + ", events, " + gem + ": " + events);
                    }
                    check(!events.contains("@"), "the server's own record is not shown: " + events);
                    String told = gm.streams().read(List.of("out/told-" + who.name()), from, 100, 0, e -> e).toString();
                    check(told.contains("gem-printed") == own, "a rule of " + who.name() + "'s hears: " + told);
                }
                check(ask.apply(ua.zentix.almighty.bridge.Caller.INTERNAL, new String[] {"jobs", "{\"detail\":true}"}).toString().contains("gem-returned"), "the console reads all");
            } catch (InterruptedException e) {
                throw new GameTestAssertException("interrupted");
            } finally {
                gm.policies().set(before);
            }
            drop(h, "told-gm");
            drop(h, "told-other");
        }).thenSucceed();
    }

    /**
     * A stop always works. A spinning script with {@code timeout_s} is stopped at its time (its Groovy code checks the
     * stop at every loop); a script waiting in {@code gm.sleep} is ended by {@code cancel}, and its thread ends too.
     */
    @GameTest(template = "floor", batch = "gm_script_stop", timeoutTicks = 40_000, skyAccess = true)
    public static void stopAndTimeoutEndAScript(GameTestHelper h) {
        GmServer gm = gm(h);
        var timed = script(h, "while (true) {}", null, "{\"timeout_s\": 1}");
        JsonObject running = answer(script(h, "while (true) { gm.sleep(10) }", null, "{\"wait\": 0}"));
        long id = running.get("id").getAsLong();
        check(running.get("kind").getAsString().equals("script") && !running.has("ok"), "wait 0 answers the running job: " + running);
        boolean[] cancelled = {false};
        h.succeedWhen(() -> {
            GmGameTests.pace(10);
            if (!cancelled[0]) {
                check(gm.jobs().get(id).state() == ua.zentix.almighty.work.Job.State.RUNNING, "the script started");
                JsonObject c = new JsonObject();
                c.addProperty("id", id);
                now(call(h, "cancel", c));
                cancelled[0] = true;
            }
            JsonObject t = answer(timed);
            check(!t.get("ok").getAsBoolean() && t.get("state").getAsString().equals("failed") && t.get("error").getAsString().contains("timeout_s"),
                    "timed out: " + t);
            check(gm.jobs().get(id).state() == ua.zentix.almighty.work.Job.State.CANCELLED, "cancelled: " + gm.jobs().get(id).describe());
            boolean alive = Thread.getAllStackTraces().keySet().stream().anyMatch(th -> th.getName().equals("Almighty script #" + id));
            check(!alive, "the cancelled script's thread ended");
        });
    }

    /**
     * Undo reverts what a script did. Every world call of a script (commands, a fill, a summon) joins its one
     * change, so the result is whole (no undo_partial), and {@code undo {change}} puts every block back and removes what it
     * summoned.
     */
    @GameTest(template = "floor", batch = "gm_script_undo", timeoutTicks = 4000, skyAccess = true)
    public static void undoRevertsAScriptsChanges(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), b = h.absolutePos(new BlockPos(4, 3, 4));
        var f = script(h, String.format(Locale.ROOT, """
                gm.command('fill %d %d %d %d %d %d minecraft:stone')
                gm.call('command', [commands: ['setblock %d %d %d minecraft:gold_block']])
                gm.command('summon minecraft:marker %d %d %d {Tags:["gm_script_undo"]}')
                'done'
                """, a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), a.getX(), a.getY(), a.getZ(),
                b.getX(), b.getY(), b.getZ()), null, null);
        java.util.concurrent.CompletableFuture<?>[] undo = {null};
        h.succeedWhen(() -> {
            JsonObject r = answer(f);
            if (undo[0] == null) {
                check(r.get("ok").getAsBoolean() && !r.has("undo_partial") && r.get("calls").getAsInt() == 3, "script: " + r);
                check(h.getLevel().getBlockState(a).is(Blocks.GOLD_BLOCK) && h.getLevel().getBlockState(b).is(Blocks.STONE), "it wrote");
                check(h.getLevel().getEntities(Gt.MARKER, e -> Mc.tags(e).contains("gm_script_undo")).size() == 1, "it summoned");
                JsonObject u = new JsonObject();
                u.addProperty("change", r.get("change").getAsLong());
                u.addProperty("wait", 0);
                undo[0] = call(h, "undo", u);
            }
            check(h.getLevel().getBlockState(a).isAir() && h.getLevel().getBlockState(b).isAir(), "every block went back");
            check(h.getLevel().getEntities(Gt.MARKER, e -> Mc.tags(e).contains("gm_script_undo")).isEmpty(), "the summon was removed");
        });
    }

    /**
     * Rules run in the same tick as the event: a {@code highest}-priority guard cancels zombie spawning; another
     * rule tags a pig with a command as that entity. The same name replaces a rule; a removed rule no longer fires.
     * Event lookup and unknown-name errors.
     */
    @GameTest(template = "floor", batch = "gm_rules", skyAccess = true)
    public static void rulesReactInTheSameTick(GameTestHelper h) {
        GmServer gm = gm(h);
        try {
            long after = feedEnd(gm);
            BlockPos base = h.absolutePos(BlockPos.ZERO);
            String near = String.format(Locale.ROOT, "event.entity.blockPosition().closerThan(new BlockPos(%d, %d, %d), 32)",
                    base.getX(), base.getY(), base.getZ());
            JsonObject guard = rule(h, Gt.GUARD_EVENT, "gm-test-guard",
                    "if (EntityType.getKey(event.entity.type).path == 'zombie' && " + near + ") { event.canceled = true; gm.emit([blocked: event.entity]) }",
                    "priority", 100);
            rule(h, Gt.JOIN_EVENT, "gm-test-tag",
                    "if (EntityType.getKey(event.entity.type).path == 'pig' && " + near + ") gm.commandAs(event.entity, 'tag @s add gm_seen')");
            Gt.guarded(h, 4, 2, 4);
            Pig pig = h.spawn(Gt.PIG, 6, 2, 6);
            check(Mc.tags(pig).contains("gm_seen"), "pig is missing tag: " + Mc.tags(pig));
            JsonObject blocked = find(gm, after, "emit", e -> of(e, guard));
            check(blocked != null && blocked.getAsJsonObject("data").getAsJsonObject("blocked").get("type").getAsString().equals("minecraft:zombie"),
                    "guard did not record zombie: " + blocked);

            JsonObject replaced = rule(h, Gt.JOIN_EVENT, "gm-test-tag",
                    "if (EntityType.getKey(event.entity.type).path == 'pig' && " + near + ") gm.commandAs(event.entity, 'tag @s add gm_second')");
            long named = gm.rules().describe().asList().stream()
                    .filter(e -> e.getAsJsonObject().has("name") && e.getAsJsonObject().get("name").getAsString().equals("gm-test-tag")).count();
            check(named == 1 && described(gm, "gm-test-tag").get("rule").getAsLong() == replaced.get("rule").getAsLong(), "replacement by name: " + gm.rules().describe());
            Pig second = h.spawn(Gt.PIG, 8, 2, 8);
            check(Mc.tags(second).contains("gm_second") && !Mc.tags(second).contains("gm_seen"), "replaced rule: " + Mc.tags(second));
            drop(h, "gm-test-tag");
            Pig third = h.spawn(Gt.PIG, 10, 2, 10);
            check(Mc.tags(third).isEmpty(), "removed rule fired: " + Mc.tags(third));

            JsonObject query = new JsonObject();
            query.addProperty("query", Gt.BREAK_EVENT);
            JsonObject answer = now(call(h, "event.types", query)).getAsJsonObject();
            JsonArray types = answer.getAsJsonArray("types");
            check(answer.get("matched").getAsInt() == types.size(), "all of a few are shown: " + answer);
            query.addProperty("query", "");
            query.addProperty("limit", 3);
            answer = now(call(h, "event.types", query)).getAsJsonObject();
            check(answer.getAsJsonArray("types").size() == 3 && answer.get("matched").getAsInt() > 3, "how many there are is said: " + answer);
            var events = ua.zentix.almighty.platform.Platform.get().events();
            for (String part : new String[] {"Player$", "player.", "Break"}) check(events.matched(part) == events.search(part, 5_000).size(), part + ": counted as found");
            // A client's events are named on a server too; where their classes do not load there (1.21.1), that is said, not thrown.
            check(events.matched("ScreenEvent") == events.search("ScreenEvent", 5_000).size(), "a client's events are listed");
            try {
                events.resolve("ScreenEvent.Opening");
            } catch (RpcException e) {
                check(e.getMessage().startsWith("No event") || e.getMessage().startsWith("Event class"), "a client's event on a server: " + e.getMessage());
            }
            boolean found = false;
            for (JsonElement e : types) {
                JsonObject t = e.getAsJsonObject();
                found |= t.get("event").getAsString().equals(Gt.BREAK_EVENT) && t.get("cancellable").getAsBoolean()
                        && t.get("mod").getAsString().equals(Gt.BREAK_EVENT_MOD);
            }
            check(found, "event.types: " + types);
            // The fully qualified event name resolves to the same event as the short name.
            JsonObject full = rule(h, Gt.CHAT_EVENT_FULL, "gm-test-full", "return");
            JsonObject brief = rule(h, Gt.CHAT_EVENT, "gm-test-full", "return");
            check(full.get("event").getAsString().equals(Gt.CHAT_EVENT) && brief.get("event").getAsString().equals(Gt.CHAT_EVENT)
                    && full.get("mod").getAsString().equals(Gt.CHAT_EVENT_MOD), "full and short name: " + full + ", " + brief);
            drop(h, "gm-test-full");
            JsonObject unknown = new JsonObject();
            unknown.addProperty("on", "NoSuchEventAtAll");
            check(rejected(h, "rule.add", unknown).startsWith("No event"), "unknown event accepted");

            // Event from a GM command: rule commands execute immediately (not queued in the outer command),
            // and the same event they trigger does not run the rule again.
            BlockPos gold = h.absolutePos(new BlockPos(2, 2, 12)), spot = h.absolutePos(new BlockPos(3, 2, 12));
            rule(h, Gt.JOIN_EVENT, "gm-test-nested", String.format(Locale.ROOT, """
                    if (!event.entity.%7$s.contains('gm_nested') || (state.gmNested ?: 0) >= 3) return
                    state.gmNested = (state.gmNested ?: 0) + 1
                    gm.command('setblock %1$d %2$d %3$d gold_block', 'summon marker %4$d %5$d %6$d {Tags:["gm_nested"]}')
                    state.gmGold = event.level.getBlockState(new BlockPos(%1$d, %2$d, %3$d)).is(Blocks.GOLD_BLOCK)
                    """, gold.getX(), gold.getY(), gold.getZ(), spot.getX(), spot.getY(), spot.getZ(), Gt.SCRIPT_TAGS));
            JsonObject summon = new JsonObject();
            JsonArray commands = new JsonArray();
            commands.add(String.format(Locale.ROOT, "summon marker %d %d %d {Tags:[\"gm_nested\"]}", spot.getX(), spot.getY(), spot.getZ()));
            summon.add("commands", commands);
            now(call(h, "command", summon));
            int markers = h.getLevel().getEntities(Gt.MARKER, e -> Mc.tags(e).contains("gm_nested")).size();
            check(Integer.valueOf(1).equals(gm.state().get("gmNested")) && Boolean.TRUE.equals(gm.state().get("gmGold")) && markers == 2,
                    "rule inside command: runs " + gm.state().get("gmNested") + ", gold " + gm.state().get("gmGold") + ", tags " + markers);
        } finally {
            drop(h, "gm-test-guard", "gm-test-tag", "gm-test-nested", "gm-test-full");
            h.getLevel().getEntities(Gt.MARKER, e -> Mc.tags(e).contains("gm_nested")).forEach(Entity::discard);
        }
        h.succeed();
    }

    /**
     * Tick rule: {@code every} runs at most once every 5 ticks; {@code limit} removes it after three runs
     * ({@code rule.off}); a rule persisted with the world loads from the file and disappears from it when removed.
     * A rule's say marks its one fire on a stream (limit 1).
     */
    @GameTest(template = "floor", batch = "gm_rule_tick", timeoutTicks = 100, skyAccess = true)
    public static void tickRulesKeepPaceAndLimit(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = feedEnd(gm);
        Path store = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("rules.json");
        JsonObject every;
        try {
            // A wide budget: this test is about every and limit; a loaded machine
            // (parallel servers) must have no part in it (budget tests: below).
            every = rule(h, "tick", "gm-test-every", "(state.gmTicks = state.gmTicks ?: []) << server.tickCount",
                    "every", 5, "limit", 3, "persist", true, "budget_ms", 50);
            check(read(store).contains("gm-test-every"), "rule was not saved: " + read(store));
            Rules copy = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(), store);
            copy.load();
            JsonArray loaded = copy.describe();
            copy.stop();
            check(loaded.size() == 1 && loaded.get(0).getAsJsonObject().get("name").getAsString().equals("gm-test-every")
                    && loaded.get(0).getAsJsonObject().get("limit").getAsInt() == 3, "from file: " + loaded);
            JsonObject watch = new JsonObject();
            watch.addProperty("on", "tick");
            watch.addProperty("name", "gm-test-watch");
            watch.addProperty("limit", 1);
            watch.add("then", com.google.gson.JsonParser.parseString("[" + Gt.EMIT + "]"));
            now(call(h, "rule.add", watch));
        } catch (RuntimeException e) {
            drop(h, "gm-test-every", "gm-test-watch");
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> check(gm.state().get("gmTicks") instanceof List<?> l && l.size() == 3, "runs: " + gm.state().get("gmTicks")))
                .thenExecuteAfter(10, () -> {
                    List<?> ticks = (List<?>) gm.state().get("gmTicks");
                    check(ticks.size() == 3, "runs after limit: " + ticks);
                    for (int i = 1; i < ticks.size(); i++) {
                        check(((Number) ticks.get(i)).longValue() - ((Number) ticks.get(i - 1)).longValue() >= 5, "every 5: " + ticks);
                    }
                    check(described(gm, "gm-test-every") == null && described(gm, "gm-test-watch") == null, "after limit: " + gm.rules().describe());
                    JsonObject off = find(gm, after, "rule.off", e -> of(e, every));
                    check(off != null && off.get("reason").getAsString().contains("limit"), "rule.off: " + off);
                    check(Gt.fires(gm, after) == 1, "the limited rule said once: " + Gt.fires(gm, after));
                    check(!read(store).contains("gm-test-every"), "removed rule remains in file: " + read(store));
                })
                .thenSucceed();
    }

    /** Computes for {@code ms}, however busy the machine: a rule is charged for that, not for the time it held. */
    private static Runnable computes(int ms) {
        return () -> {
            long start = ua.zentix.almighty.work.CpuTime.nanos();
            while (ua.zentix.almighty.work.CpuTime.nanos() - start < ms * 1_000_000L) Thread.onSpinWait();
        };
    }

    /**
     * A rule disables itself: a run beyond its deadline (20 budgets, at least 50 ms) is interrupted (the first is
     * only an error: Groovy call linking may consume its time; the third after it disables it); average time above
     * {@code budget_ms} per tick disables it the third time (the first run, linking Groovy calls, does not count).
     * Errors enter the feed with a line number; {@value Rules#ERRORS_OFF} consecutive errors disable the rule.
     * A disabled rule remains visible with its reason.
     */
    @GameTest(template = "floor", batch = "gm_rule_budget", timeoutTicks = 100, skyAccess = true)
    public static void rulesTurnThemselvesOff(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = feedEnd(gm);
        JsonObject slow, heavy, failing;
        gm.state().put("gmTestSlow", computes(60));
        gm.state().put("gmTestHeavy", computes(15));
        try {
            slow = rule(h, "tick", "gm-test-slow", "state.gmTestSlow.run(); while (true) {}", "budget_ms", 1);
            heavy = rule(h, "tick", "gm-test-heavy", "state.gmTestHeavy.run()", "budget_ms", 0.5);
            failing = rule(h, "tick", "gm-test-throw", "throw new IllegalStateException('intentional')");
        } catch (RuntimeException e) {
            drop(h, "gm-test-slow", "gm-test-heavy", "gm-test-throw");
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> check(described(gm, "gm-test-slow").get("state").getAsString().equals("off")
                        && described(gm, "gm-test-heavy").get("state").getAsString().equals("off")
                        && described(gm, "gm-test-throw").get("state").getAsString().equals("off"), "rules are still running: " + gm.rules().describe()))
                .thenExecute(() -> {
                    try {
                        JsonObject slowOff = find(gm, after, "rule.off", e -> of(e, slow));
                        JsonObject slowCold = find(gm, after, "rule.error", e -> of(e, slow));
                        check(slowCold != null && slowCold.get("error").getAsString().contains("interrupted"), "first abort is not an error: " + slowCold);
                        check(slowOff != null && slowOff.get("reason").getAsString().contains("interrupted"), "long rule: " + slowOff);
                        check(described(gm, "gm-test-slow").get("fired").getAsInt() == 4, "long rule: runs " + described(gm, "gm-test-slow"));
                        JsonObject heavyOff = find(gm, after, "rule.off", e -> of(e, heavy));
                        check(heavyOff != null && heavyOff.get("reason").getAsString().contains("budget_ms")
                                && described(gm, "gm-test-heavy").get("fired").getAsInt() == 4, "heavy rule: " + heavyOff + ", " + described(gm, "gm-test-heavy"));
                        JsonObject error = find(gm, after, "rule.error", e -> of(e, failing));
                        check(error != null && error.get("error").getAsString().contains("intentional") && error.get("line").getAsInt() == 1,
                                "rule error: " + error);
                        JsonObject off = find(gm, after, "rule.off", e -> of(e, failing));
                        check(off != null && off.get("reason").getAsString().startsWith(Rules.ERRORS_OFF + " errors in a row"), "disabled after errors: " + off);
                        check(described(gm, "gm-test-throw").get("errors").getAsInt() == Rules.ERRORS_OFF, "errors: " + described(gm, "gm-test-throw"));
                        turnedOffRuleReadsBackWhole(h, gm);
                    } finally {
                        drop(h, "gm-test-slow", "gm-test-heavy", "gm-test-throw");
                        gm.state().keySet().removeAll(List.of("gmTestSlow", "gmTestHeavy"));
                    }
                })
                .thenSucceed();
    }

    /**
     * A saved rule that could not load (missing event, scripts disabled) remains in the file on the next save:
     * listed as {@code unloaded}, removable by name. Move corrupt files aside.
     */
    @GameTest(template = "floor", batch = "gm_rule_store", skyAccess = true)
    public static void savedRulesSurviveFailedLoad(GameTestHelper h) {
        Path dir = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty");
        Path store = dir.resolve("rules-store-test.json"), broken = dir.resolve("rules-broken-test.json");
        GmServer gm = gm(h);
        Rules rules = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(), store);
        try {
            Files.createDirectories(dir);
            Files.writeString(store, "{\"rules\": [{\"on\": \"NoSuchGmTestEvent\", \"name\": \"gm-test-lost\", \"persist\": true}]}");
            rules.load();
            JsonArray list = rules.describe();
            check(list.size() == 1 && list.get(0).getAsJsonObject().get("state").getAsString().equals("unloaded")
                    && list.get(0).getAsJsonObject().get("error").getAsString().startsWith("No event"), "unloaded: " + list);
            JsonObject p = new JsonObject();
            p.addProperty("on", "tick");
            p.addProperty("name", "gm-test-kept");
            p.addProperty("persist", true);
            p.add("then", com.google.gson.JsonParser.parseString("[" + Gt.EMIT + "]"));
            rules.add(RuleSpec.parse(new Args(p)));
            check(read(store).contains("gm-test-lost") && read(store).contains("gm-test-kept"), "after save: " + read(store));
            JsonObject r = new JsonObject();
            r.addProperty("name", "gm-test-lost");
            rules.remove(new Args(r), c -> true);
            check(!read(store).contains("gm-test-lost") && rules.describe().size() == 1, "removed: " + read(store));

            Files.writeString(broken, "{\"rules\": [");
            Rules other = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(), broken);
            other.load();
            check(!Files.exists(broken) && read(dir.resolve("rules-broken-test.json.bad")).equals("{\"rules\": ["), "corrupt file was not moved aside");
            Files.writeString(broken, "{}");
            new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(), broken).load();
            check(!Files.exists(broken) && read(dir.resolve("rules-broken-test.json.bad")).equals("{}"), "file without rules list was not moved aside");
        } catch (IOException | RpcException e) {
            throw new GameTestAssertException(e.toString());
        } finally {
            rules.stop();
        }
        h.succeed();
    }

    private static String read(Path p) {
        try {
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            throw new GameTestAssertException("cannot read " + p + ": " + e);
        }
    }

    /** Names a client-only class in a signature, as many mods' items and connections do. */
    public static class ClientNamed extends BlockPos {
        public ClientNamed() {
            super(1, 2, 3);
        }

        public void render(net.minecraft.client.Minecraft client) {}
    }

    /**
     * On the game's own class loader: a class with a client-only signature is read as far as it can be, and an unknown
     * property of a class a mixin gave an interface ({@code EntitySelectorAccess}) is said, not Mixin's error.
     */
    @GameTest(template = "floor", batch = "gm_script_classes")
    public static void scriptsReadModdedClasses(GameTestHelper h) throws Exception {
        try (var code = ua.zentix.almighty.script.Scripts.compile("test", "[e.above().y, e.x, e.getZ()]", 10_000)) {
            var r = ua.zentix.almighty.script.Scripts.run(code, java.util.Map.of("e", new ClientNamed()));
            check(r.ok() && List.of(3, 1, 3).equals(r.value()), "what is inherited works: " + r.message() + " " + r.value());
        }
        var selector = new net.minecraft.commands.arguments.selector.EntitySelectorParser(new com.mojang.brigadier.StringReader("@s"), true).parse();
        try (var code = ua.zentix.almighty.script.Scripts.compile("test", "e.yRot", 10_000)) {
            var r = ua.zentix.almighty.script.Scripts.run(code, java.util.Map.of("e", selector));
            check(r.message() != null && r.message().contains("No such property: yRot"), "the script's own mistake: " + r.message());
        }
        h.succeed();
    }

    /**
     * The thread rule (hard-limits proposal): a script call's own code runs on its own thread, so it may sleep, read and
     * write files and start a process (the engine is the owner's code kind); the guard refuses those only in rules and
     * inside gm.sync (DenyListTest.blockingWorkOffTheServerThread).
     */
    @GameTest(template = "floor", batch = "gm_script_blocking", timeoutTicks = 40_000)
    public static void aScriptCallMayDoBlockingWork(GameTestHelper h) {
        var f = script(h, "Thread.sleep(5); def t = File.createTempFile('almighty', '.txt'); t.text = 'written';"
                + " def back = t.text; t.delete(); back", null, null);
        h.succeedWhen(() -> {
            GmGameTests.pace(5);
            JsonObject r = answer(f);
            check(r.get("ok").getAsBoolean() && r.toString().contains("written"), "the script slept and used a file: " + r);
        });
    }
}
