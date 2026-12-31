package ua.zentix.almighty.script;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Caller;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A script call's code runs on its own thread. Game objects only inside {@code gm.sync} (read from
 * the parse), a stop reaches a spinning script at its next loop, and a thread stuck in a Java call after its stop is
 * abandoned and keeps its slot until it ends (CC:Tweaked's monitor), so a stuck script costs one slot, never the server.
 */
class ScriptThreadsTest {
    @Test
    void gameObjectsOnlyInsideSync() {
        for (String code : new String[] {"Blocks.STONE", "new BlockPos(0, 0, 0)", "BlockPos p = null", "net.minecraft.world.level.block.Blocks.AIR",
                "(ServerPlayer) x", "Component.literal('a')"}) {
            String why = ScriptGuard.check(code, true);
            assertNotNull(why, code);
            assertTrue(why.contains("gm.sync"), why);
            assertNull(ScriptGuard.check(code), "a rule's script runs on the server thread: " + code);
        }
        String far = ScriptGuard.check("def n = 1\ndef b = Blocks.STONE\ngm.sync { server -> b }", true);
        assertTrue(far != null && far.startsWith("line 2: "), "the line is named, for the names inside the block are right: " + far);
        String imported = ScriptGuard.check("def n = 1\nimport java.nio.file.Files as F");
        assertTrue(imported != null && imported.startsWith("line 2: "), "an import's too: " + imported);
        for (String code : new String[] {"gm.sync { server -> Blocks.STONE }", "gm.sync { s, g -> new BlockPos(1, 2, 3) }",
                "def n = gm.call('status', [:]); gm.command('say hi'); n", "def m = [x: 1]; m.x + 1"}) {
            assertNull(ScriptGuard.check(code, true), code);
        }
        // The accident guard still applies inside a sync block (it runs on the server thread).
        assertNotNull(ScriptGuard.check("gm.sync { server -> server.overworld().getChunk(0, 0) }", true));
    }

    /**
     * Game 07.12 (E): a method the script's {@code gm} lacks ({@code gm.player('Alex')}, a rule's) answers with the form a
     * script may use, {@code gm.call('player')}, or with the tools there are, not a bare {@code MissingMethodException}.
     */
    @Test
    void aMissingMethodNamesTheCallForm() throws Exception {
        ScriptCalls calls = new ScriptCalls(null, Caller.INTERNAL, null, () -> false, 50, e -> { });
        ScriptCalls.CallError e = org.junit.jupiter.api.Assertions.assertThrows(ScriptCalls.CallError.class, () -> calls.methodMissing("player", new Object[0]));
        assertTrue(e.getMessage().contains("gm.call('player')") && e.getMessage().contains("gm.sync"), e.getMessage());
        try (Scripts.Compiled code = Scripts.compile("test", "gm.ships().collect { it.name() }", 50, true)) {
            Scripts.Result r = Scripts.run(code, Map.of("gm", calls), 0, new Scripts.Output());
            assertTrue(r.message() != null && r.message().contains("entities") && !r.message().contains("gm.call('ships')"), "no such tool: those there are, through Groovy's dispatch: " + r.message());
        }
        try (Scripts.Compiled code = Scripts.compile("test", "gm.call('status', player: 'Alex')", 50, true)) {
            Scripts.Result r = Scripts.run(code, Map.of("gm", calls), 0, new Scripts.Output());
            assertTrue(r.message() != null && r.message().contains("gm.call takes") && r.message().contains("[player: 'Alex']"),
                    "a method gm has, with arguments that fit none of its forms, names its forms: " + r.message());
        }
    }

    /**
     * On its own thread a script call's evaluated text follows the script's rules: no game class outside {@code gm.sync},
     * and files only while no {@code gm.sync} was compiled before it.
     */
    @Test
    void evaluatedTextFollowsTheThreadItRunsOn() throws Exception {
        assertTrue(own("evaluate('Blocks.STONE')").message().contains("gm.sync"), "a game class off the server thread");
        assertTrue(own("evaluate(\"new File('.').exists()\")").ok(), "a file, on its own thread");
        assertTrue(own("if (false) gm.sync { 1 }; evaluate(\"new File('.').exists()\")").message().contains("denied: file"), "one gm.sync: the whole script keeps the rules");
        assertTrue(own("evaluate('if (false) gm.sync { 1 }'); evaluate(\"new File('.').exists()\")").message().contains("denied: file"), "in any part");
        try (Scripts.Compiled sync = Scripts.compile("test", "evaluate('Vec3.simpleName')", 5000, true)) {
            assertEquals("Vec3", Scripts.run(sync, Map.of()).value(), "not a script's thread (a gm.sync block): game classes may be named");
        }
    }

    /** Run {@code code} on a script's own thread. */
    private static Scripts.Result own(String code) throws Exception {
        ScriptWorkers workers = new ScriptWorkers(() -> 1, d -> { });
        try (Scripts.Compiled script = Scripts.compile("test", code, 50, true)) {
            Scripts.Result[] result = {null};
            ScriptJob job = new ScriptJob(null, script, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            assertTrue(workers.start(job, () -> result[0] = Scripts.run(script, Map.of(), 0, new Scripts.Output())));
            job.worker.join(20_000);
            assertNotNull(result[0], code);
            return result[0];
        }
    }

    @Test
    void syncIsReadFromTheParse() {
        assertTrue(ScriptGuard.syncs("gm.sync { server -> 1 }"));
        assertTrue(ScriptGuard.syncs("def f = { gm.sync { s -> 2 } }; f()"));
        assertFalse(ScriptGuard.syncs("// gm.sync { }\n'gm.sync'"), "a comment or a string is not a call");
        assertFalse(ScriptGuard.syncs("gm.call('status', [:])"));
    }

    @Test
    void aStopReachesASpinningScript() throws Exception {
        ScriptWorkers workers = new ScriptWorkers(() -> 1, d -> { });
        try (Scripts.Compiled spin = Scripts.compile("test", "long n = 0; while (true) { n++ }", 50, true)) {
            ScriptJob job = new ScriptJob(null, spin, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            Scripts.Result[] result = {null};
            CountDownLatch done = new CountDownLatch(1);
            assertTrue(workers.start(job, () -> {
                result[0] = Scripts.run(spin, Map.of(), 0, new Scripts.Output());
                done.countDown();
            }));
            assertFalse(done.await(200, TimeUnit.MILLISECONDS), "no deadline on its own thread: it runs until stopped");
            workers.stop(job.worker);
            assertTrue(done.await(5, TimeUnit.SECONDS), "the stop reached it at its loop");
            assertTrue(result[0].message().contains("stopped"), result[0].message());
        }
    }

    @Test
    void aStuckThreadIsAbandonedAndKeepsItsSlot() throws Exception {
        AtomicLong now = new AtomicLong();
        List<JsonObject> told = new ArrayList<>();
        ScriptWorkers workers = new ScriptWorkers(() -> 1, told::add, now::get);
        CountDownLatch release = new CountDownLatch(1);
        try (Scripts.Compiled code = Scripts.compile("test", "1", 50, true)) {
            ScriptJob job = new ScriptJob(null, code, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            // A Java call that ignores interrupts: what no stop can end.
            assertTrue(workers.start(job, () -> {
                while (true) {
                    try {
                        if (release.await(10, TimeUnit.SECONDS)) return;
                    } catch (InterruptedException e) {
                        // Ignored, as a stuck Java call would.
                    }
                }
            }));
            ScriptJob second = new ScriptJob(null, code, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            assertFalse(workers.start(second, () -> { }), "one slot, taken");
            workers.stop(job.worker);
            now.addAndGet((ScriptWorkers.ABANDON_MS - 1) * 1_000_000L);
            workers.tick();
            assertTrue(told.isEmpty(), "not yet");
            now.addAndGet(2_000_000L);
            workers.tick();
            assertEquals(1, told.size(), "abandoned, said once");
            workers.tick();
            assertEquals(1, told.size(), "said once");
            assertEquals(1, workers.alive(), "the abandoned thread keeps its slot");
            assertFalse(workers.start(second, () -> { }), "so the pool is still full");
            release.countDown();
            job.worker.join(5000);
            assertEquals(0, workers.alive(), "its slot frees when it ends");
            assertTrue(workers.start(second, () -> { }));
        } finally {
            release.countDown();
        }
    }

    /** A script that waits takes no slot; one that computes does; a started one goes on whatever computes beside it. */
    @Test
    void aWaitingScriptTakesNoSlotAndNeverWaitsForOne() throws Exception {
        ScriptWorkers workers = new ScriptWorkers(() -> 1, d -> { });
        CountDownLatch answer = new CountDownLatch(1), end = new CountDownLatch(1), went = new CountDownLatch(1);
        try (Scripts.Compiled code = Scripts.compile("test", "1", 50, true)) {
            ScriptJob waits = new ScriptJob(null, code, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            ScriptJob computes = new ScriptJob(null, code, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            ScriptJob third = new ScriptJob(null, code, Map.of(), Caller.INTERNAL, () -> false, 50, 0);
            assertTrue(workers.start(waits, () -> {
                try {
                    ScriptWorkers.idle(() -> answer.await(30, TimeUnit.SECONDS));
                    went.countDown();
                    end.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    // The test is over.
                }
            }));
            long deadline = System.nanoTime() + 5_000_000_000L;
            boolean started = false;
            while (!started && System.nanoTime() < deadline) {
                started = workers.start(computes, () -> {
                    try {
                        end.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        // The test is over.
                    }
                });
                if (!started) Thread.sleep(5);
            }
            assertTrue(started, "the one slot is free while the first script waits");
            assertFalse(workers.start(third, () -> { }), "the second computes: the slot is taken");
            answer.countDown();
            assertTrue(went.await(5, TimeUnit.SECONDS), "a started script goes on without waiting for the slot");
            assertFalse(workers.start(third, () -> { }), "both compute");
        } finally {
            answer.countDown();
            end.countDown();
        }
    }

    /** #745: a refusal a script does not catch ends it with its message alone, so the message names who can allow it. */
    @Test
    void anUncaughtRefusalNamesWhoCanAllowIt() {
        com.google.gson.JsonArray who = new com.google.gson.JsonArray();
        who.add("Olga");
        var e = new ScriptCalls.CallError("file", new ua.zentix.almighty.bridge.RpcException(403, "policy", "Not allowed: almighty.packs").detail("who_can_allow", who));
        assertTrue(e.getMessage().contains("Not allowed: almighty.packs") && e.getMessage().contains("can allow it: Olga"), e.getMessage());
    }
}
