package ua.zentix.almighty.script;

import org.codehaus.groovy.runtime.InvokerHelper;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The script deadline applies only during its call: the game invokes a closure supplied as a ticket comparator
 * ({@code TicketType.create}) after the deadline; a {@code TimeoutException} there would crash the world.
 */
class ScriptsTest {
    private static final long TIMEOUT_MS = 50;

    private static Scripts.Compiled compile(String code) throws Scripts.CompileError {
        return Scripts.compile("test", code, TIMEOUT_MS);
    }

    @Test
    void closureHandedToGameWorksAfterTheRun() throws Exception {
        try (Scripts.Compiled script = compile("{ a, b -> for (int i = 0; i < 3; i++) {}; a <=> b } as Comparator")) {
            Scripts.Result result = Scripts.run(script, Map.of());
            assertTrue(result.ok(), result.message());
            @SuppressWarnings("unchecked")
            Comparator<Object> order = (Comparator<Object>) result.value();
            Thread.sleep(3 * TIMEOUT_MS);
            assertEquals(-1, Integer.signum(order.compare(1, 2)));
        }
    }

    @Test
    void scriptObjectWorksAfterTheRun() throws Exception {
        try (Scripts.Compiled script = compile("""
                class Counter { int n; int next() { for (int i = 0; i < 3; i++) n++; n } }
                new Counter()""")) {
            Scripts.Result result = Scripts.run(script, Map.of());
            assertTrue(result.ok(), result.message());
            Thread.sleep(3 * TIMEOUT_MS);
            assertEquals(3, InvokerHelper.invokeMethod(result.value(), "next", null));
        }
    }

    @Test
    void runningScriptIsStillInterrupted() throws Exception {
        for (String code : new String[] {
                "while (true) {}",
                "[1].each { while (true) {} }",
                "def spin() { spin() }\nwhile (true) { try { spin() } catch (StackOverflowError e) {} }",
                "class Spin { void spin() { while (true) {} } }\nnew Spin().spin()",
        }) {
            try (Scripts.Compiled script = compile(code)) {
                Scripts.Result result = Scripts.run(script, Map.of());
                assertTrue(result.timedOut(), code + " → " + result.message());
            }
        }
        assertFalse(Scripts.expired(), "no deadline after the call");
    }

    /** Past its deadline by its own work, which it did whatever else ran on the machine. */
    @Test
    void aRunThatComputesPastItsDeadlineIsToldSo() throws Exception {
        try (Scripts.Compiled script = compile("work.run()\nwhile (true) {}")) {
            Runnable work = () -> {
                long start = ua.zentix.almighty.work.CpuTime.nanos();
                while (ua.zentix.almighty.work.CpuTime.nanos() - start < 2 * TIMEOUT_MS * 1_000_000L) Thread.onSpinWait();
            };
            assertTrue(Scripts.run(script, Map.of("work", work)).computedTooLong());
        }
    }

    /** Waiting holds the tick without computing: it ends too, at the latest one deadline later, and is told apart. */
    @Test
    void aRunThatOnlyWaitsIsInterrupted() throws Exception {
        try (Scripts.Compiled script = compile("while (true) pause.run()")) {
            Runnable pause = () -> java.util.concurrent.locks.LockSupport.parkNanos(5_000_000L);
            Scripts.Result result = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(20),
                    () -> Scripts.run(script, Map.of("pause", pause)));
            assertTrue(result.timedOut(), result.message());
            assertFalse(result.computedTooLong(), "it waited");
        }
    }

    /** A pause of the whole JVM (a collection the script asks for: every thread stands, this one uses no CPU) is not the script's time. */
    @Test
    void aPauseOfTheJvmDoesNotEndARun() throws Exception {
        // Long enough that the last collection, slow on a busy machine, still ends within the limit's second length.
        long limit = 10 * TIMEOUT_MS;
        try (Scripts.Compiled script = Scripts.compile("test", """
                long t = System.nanoTime()
                while (System.nanoTime() - t < 600_000_000L) System.gc()
                for (int i = 0; i < 3; i++) {}
                'done'""", limit)) {
            Scripts.Result result = Scripts.run(script, Map.of());
            assertTrue(result.ok(), result.message());
            assertTrue(result.nanos() > limit * 1_000_000L, "the pause was longer than the deadline: " + result.nanos());
        }
    }

    /** A rule triggered by a script command has its own deadline; afterward, the outer deadline applies again. */
    @Test
    void nestedRunHasItsOwnDeadline() throws Exception {
        try (Scripts.Compiled inner = compile("1 + 1");
             Scripts.Compiled outer = compile("assert nested.get().ok()\nwhile (true) {}")) {
            Supplier<Scripts.Result> nested = () -> Scripts.run(inner, Map.of());
            Scripts.Result result = Scripts.run(outer, Map.of("nested", nested));
            assertTrue(result.timedOut(), result.message());
        }
        try (Scripts.Compiled inner = compile("for (int i = 0; i < 3; i++) {}\n1 + 1");
             Scripts.Compiled outer = compile("pause.run()\nnested.get().ok()")) {
            // The outer deadline expired in Java code (not interrupted by the deadline); the nested run has its own and completes in time.
            Runnable pause = () -> {
                try {
                    Thread.sleep(2 * TIMEOUT_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            // Linked once first: a script's first run links Groovy calls (5-80 ms), which under load alone could
            // exceed the nested run's own 50 ms deadline, this one's too; this checks the deadline, not linking speed.
            for (int i = 0; i < 20 && !Scripts.run(inner, Map.of()).ok(); i++) { }
            Supplier<Scripts.Result> nested = () -> Scripts.run(inner, Map.of());
            Scripts.Result result = Scripts.run(outer, Map.of("pause", pause, "nested", nested));
            assertTrue(result.ok(), result.message());
            assertEquals(true, result.value());
        }
        assertFalse(Scripts.expired(), "no deadline after the call");
    }

    /** Text a script compiles while it runs passes the same guard, also when that text compiles more. */
    @Test
    void whatAScriptEvaluatesPassesItsGuard() throws Exception {
        for (String code : new String[] {"evaluate('new Timer(true).cancel()')", "def f = { evaluate('new Timer(true).cancel()') }; f()",
                "evaluate(\"evaluate('new Timer(true).cancel()')\")"}) {
            try (Scripts.Compiled script = compile(code)) {
                Scripts.Result result = Scripts.run(script, Map.of());
                assertFalse(result.ok(), code);
                assertTrue(result.message().contains("denied: ") && result.message().contains("outlives"), result.message());
            }
        }
        for (String code : new String[] {"new GroovyShell().evaluate('1')", "Eval.me('1')", "new GroovyClassLoader().parseClass('1')",
                "groovy.util.Eval.me('1')"}) {
            String why = ScriptGuard.check(code, true);
            assertTrue(why != null && why.contains("evaluate(text)"), code + ": " + why);
        }
    }

    @Test
    void aLoopInEvaluatedTextIsInterrupted() throws Exception {
        try (Scripts.Compiled script = compile("evaluate('while (true) {}')")) {
            Scripts.Result result = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(20),
                    () -> Scripts.run(script, Map.of()));
            assertTrue(result.timedOut(), result.message());
        }
    }

    /** What scripts use {@code evaluate} for: helpers kept elsewhere, sharing the script's variables, classes and imports. */
    @Test
    void evaluatedTextWorksAsPartOfTheScript() throws Exception {
        try (Scripts.Compiled script = Scripts.compile("test", """
                class Base { int one() { 1 } }
                total = 1
                def lib = evaluate('class Same { def f() { [1].collect { it + 1 } } }; [add: { n -> total += n }, same: { new Same().f() }, base: new Base().one()]')
                def other = evaluate('class Same { def f() { [1].collect { it + 10 } } }; [same: { new Same().f() }]')
                lib.add(4)
                println 'said'
                evaluate("println 'too'")
                [total, lib.same(), other.same(), lib.base, evaluate('Vec3.simpleName'), evaluate("${1 + 1} * 2")]
                """, 5000)) {
            Scripts.Result result = Scripts.run(script, Map.of());
            assertTrue(result.ok(), result.message());
            assertEquals("[5, [2], [11], 1, Vec3, 4]", String.valueOf(result.value()));
            assertEquals("said\ntoo\n", result.output().replace("\r", ""));
        }
    }

    /** Closed scripts do not add up: their classes, a closure's too, go with their loaders (Groovy may still know the last one). */
    @Test
    void closedScriptsAreFreed() throws Exception {
        var loaders = new java.util.ArrayList<java.lang.ref.WeakReference<Object>>();
        for (int i = 0; i < 20; i++) loaders.add(new java.lang.ref.WeakReference<>(ranAndClosed()));
        long held = loaders.size();
        for (int i = 0; i < 100 && held > 1; i++) {
            System.gc();
            Thread.sleep(20);
            held = loaders.stream().filter(l -> l.get() != null).count();
        }
        assertTrue(held <= 1, held + " of " + loaders.size() + " closed scripts are still held");
    }

    private static Object ranAndClosed() throws Exception {
        try (Scripts.Compiled script = compile("def n = 0; [1, 2].each { n += it }; n.toString()")) {
            Scripts.Result result = Scripts.run(script, Map.of("event", Map.of("a", 1)));
            assertEquals("3", result.value(), result.message());
            return script.loader();
        }
    }
}
