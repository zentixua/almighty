package ua.zentix.almighty.client.program;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The box of a client program: its words, its parts, its limits. The test's thread is the client's. */
final class BoxTest {
    /** A program of the test, served as the frames of a game would, and what it said. */
    private static final class Run implements Box.Out {
        final List<String> emitted = new ArrayList<>(), logged = new ArrayList<>();
        final Box box;

        Run(String code, List<Function<Box, BoxPart>> parts) {
            box = new Box("test", code, JsonParser.parseString("{\"gold\": 5, \"list\": {\"a\": 1, \"b\": 2}}"), parts, this);
        }

        Run(String code) {
            this(code, List.of());
        }

        @Override
        public void emit(JsonElement value) {
            emitted.add(value.toString());
        }

        @Override
        public void log(String line) {
            logged.add(line);
        }

        /** Serves it as frames would, until this holds. */
        Run until(BooleanSupplier done) {
            long end = System.nanoTime() + 20_000_000_000L;
            while (!done.getAsBoolean()) {
                assertTrue(System.nanoTime() < end, () -> "in 20 s not there; ended: " + box.ended() + ", emitted " + emitted + ", logged " + logged);
                box.serve(5_000_000);
                Thread.onSpinWait();
            }
            return this;
        }

        String end() {
            until(() -> box.ended() != null);
            return box.ended();
        }

        String result() {
            until(() -> box.result() != null || box.ended() != null);
            assertNull(box.ended());
            return box.result().toString();
        }
    }

    /** A part for tests: what it was asked, and an answer to each question. */
    private static final class Probe implements BoxPart {
        final Box box;
        final List<Object> kept = new ArrayList<>();
        final List<String> log = new ArrayList<>();
        final Object thing = new Object();
        final CompletableFuture<String> later = new CompletableFuture<>();
        boolean closed;
        String js = "";

        Probe(Box box) {
            this.box = box;
        }

        @Override
        public String name() {
            return "probe";
        }

        @Override
        public String js() {
            return js;
        }

        @Override
        public Object call(String op, List<Object> args) throws Exception {
            log.add(op);
            return switch (op) {
                case "echo" -> args.get(0);
                case "keep" -> kept.add(args.get(0));
                case "thing" -> thing;
                case "fresh" -> new Object();
                case "live" -> new Handle(kept);
                case "later" -> later;
                case "twice" -> {
                    BoxFunction f = (BoxFunction) args.get(0);
                    yield List.of(f.call(1), f.call(2));
                }
                case "refuse" -> throw new IllegalArgumentException("not this one");
                default -> null;
            };
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** The program ends by itself, for this reason. */
    private static void ends(String why, String code) {
        String end = new Run(code).end();
        assertTrue(end.contains(why), () -> code + " ended with " + end);
    }

    private static Probe[] probe() {
        return new Probe[1];
    }

    private static Run withProbe(String code, Probe[] out) {
        return new Run(code, List.of(b -> out[0] = new Probe(b)));
    }

    @Test
    void emits() {
        Run r = new Run("emit(1); emit({a: [1, 'x'], none: undefined})");
        r.until(() -> r.emitted.size() == 2);
        assertEquals(List.of("1", "{\"a\":[1,\"x\"]}"), r.emitted);
        r.until(r.box::running);
        assertNull(r.box.ended(), "a program with nothing left to do still runs: its data may change");
    }

    @Test
    void returnsAValueOnce() {
        assertEquals("7", new Run("return data.gold + 2").result());
        assertEquals("null", new Run("").result());
        assertEquals("[3]", new Run("await null; return await new Promise(ok => setTimeout(() => ok([3]), 20))").result());
        assertEquals("5000", new Run("let n = 0; for (let i = 0; i < 5000; i++) { await null; n++ } return n").result());
    }

    @Test
    void dataIsLive() {
        Run r = new Run("on('data', d => emit(d)); emit('up')");
        r.until(() -> r.emitted.size() == 1);
        r.box.patch(JsonParser.parseString("{\"gold\": 6, \"list\": {\"a\": null}}"));
        r.until(() -> r.emitted.size() == 2);
        assertEquals("{\"gold\":6,\"list\":{\"b\":2}}", r.emitted.get(1));
    }

    @Test
    void eventsReachTheirHandlers() {
        Run r = new Run("on('key:G', () => emit('g')); on('frame', dt => emit(dt)); setInterval(() => console.log('tick', {a: 1}), 5)");
        r.until(() -> r.logged.size() > 2);
        assertTrue(r.box.hears("frame") && r.box.hears("key:G") && !r.box.hears("tick"));
        assertEquals("tick {\"a\":1}", r.logged.get(0));
        r.box.event("frame", 16.5);
        r.box.event("key:G");
        r.until(() -> r.emitted.size() == 2);
        assertEquals(List.of("16.5", "\"g\""), r.emitted);
    }

    @Test
    void valuesCrossUnchanged() {
        Probe[] p = probe();
        String values = "[null, true, 1.5, -3, 'é\u2028\"', [1, [2]], {a: {h: 1, f: 2}, o: 3}, NaN, Infinity, 9007199254740993n, 123456789012345678901234567890n]";
        Run r = withProbe("const show = v => JSON.stringify(v, (k, x) => typeof x === 'bigint' ? x + 'n' : Number.isNaN(x) ? 'NaN' : x === Infinity ? 'Inf' : x);"
                + "const v = " + values + "; const back = probe.echo(v); return show(v) === show(back) ? 'same' : show(back)", p);
        assertEquals("\"same\"", r.result());
    }

    @Test
    void handlesAreTheObjects() {
        Probe[] p = probe();
        Run r = withProbe("const t = probe.thing(); probe.keep(t); probe.keep([probe.live()]); return [t === probe.thing(), probe.echo(t) === t, Object.keys(t).length]", p);
        assertEquals("[true,true,0]", r.result());
        assertSame(p[0].thing, p[0].kept.get(0));
        assertSame(p[0].kept, ((List<?>) p[0].kept.get(1)).get(0));
    }

    @Test
    void aPartsOwnJavaScriptShapesItsHandles() {
        Run r = new Run("const o = game('x'); return [o.name, game('x') === o, String(o)]", List.of(b -> new BoxPart() {
            final Object thing = new Object();

            @Override
            public String name() {
                return "game";
            }

            @Override
            public String js() {
                return "call.wrap = h => new Proxy(h, {get: (t, n) => n === Symbol.toPrimitive ? () => 'thing' : call('get', h, n)}); return n => call('class', n);";
            }

            @Override
            public Object call(String op, List<Object> args) {
                if (op.equals("get")) assertSame(thing, args.get(0));
                return op.equals("class") ? thing : args.get(1) + "!";
            }

            @Override
            public void close() {}
        }));
        assertEquals("[\"name!\",true,\"thing\"]", r.result());
    }

    @Test
    void functionsArePassed() {
        Probe[] p = probe();
        Run r = withProbe("const f = x => probe.echo(x) * 10; probe.keep(f); probe.keep(f); on('go', () => emit('gone')); return probe.twice(f)", p);
        assertEquals("[10,20]", r.result());
        BoxFunction f = (BoxFunction) p[0].kept.get(0);
        assertSame(f, p[0].kept.get(1), "one function, one object");
        assertEquals(40.0, f.call(4), "called by the game between the program's turns");
        f.send(5);
        r.box.event("go");
        r.until(() -> !r.emitted.isEmpty());
    }

    @Test
    void refusalsAreCaught() {
        Probe[] p = probe();
        assertEquals("\"Error: not this one\"", withProbe("try { probe.refuse() } catch (e) { return String(e) }", p).result());
        assertEquals("\"Error: inner\"", withProbe("try { probe.twice(() => { throw new Error('inner') }) } catch (e) { return 'Error: ' + e.message.split('\\n')[0].slice(7) }", p).result());
    }

    @Test
    void aFutureIsAPromise() {
        Probe[] p = probe();
        Run r = withProbe("on('x', () => 0); return await probe.later()", p);
        r.until(() -> r.box.running());
        p[0].later.completeAsync(() -> "done");
        assertEquals("\"done\"", r.result());
    }

    @Test
    void anErrorEndsItAndPutsThingsBack() {
        Probe[] p = probe();
        Run r = withProbe("const a = 1;\nmissing()", p);
        assertTrue(r.end().startsWith("error: ReferenceError: missing is not defined"), r.box.ended());
        assertEquals(1, r.box.ended().lines().skip(1).count(), "its own line alone: " + r.box.ended());
        assertTrue(r.box.ended().contains("line 2:"), r.box.ended());
        assertTrue(p[0].closed);
        ends("expecting ';'", "this is not JavaScript");
        ends("TypeError", "setTimeout(() => null.x, 1)");
        ends("Error: late", "setTimeout(async () => { await null; throw new Error('late') }, 1)");
        Run stopped = withProbe("emit(1)", p);
        stopped.until(() -> stopped.box.running());
        stopped.box.stop("stopped");
        assertTrue(p[0].closed);
        assertEquals("stopped", stopped.box.ended());
    }
}
