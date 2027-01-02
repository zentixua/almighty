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
@org.junit.jupiter.api.Tag("same-everywhere")
final class BoxTest {
    /** As on joining a server. */
    @org.junit.jupiter.api.BeforeAll
    static void warm() {
        Box.warm(BoxParts.SCRIPTS);
    }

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
            long end = System.nanoTime() + 300_000_000_000L; // for a program that hangs; no measure of a machine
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
                case "until" -> {
                    // As the game waits for a word of the program's: nothing but an exception ends it early.
                    while (!Boolean.TRUE.equals(((BoxFunction) args.get(0)).call())) Thread.onSpinWait();
                    yield "there";
                }
                case "cyclic" -> {
                    List<Object> l = new ArrayList<>();
                    l.add(l);
                    yield CompletableFuture.completedFuture(l);
                }
                case "again" -> box.serve(1_000_000);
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

    /** The server's files by name: text, JSON, bytes as they are, and the reason of one that does not come; the largest is read within a turn. */
    @Test
    void readsTheServersFiles() {
        byte[] all = new byte[MediaPart.MAX_READ];
        for (int i = 0; i < all.length; i++) all[i] = (byte) i;
        java.util.Map<String, byte[]> files = java.util.Map.of("media/a.json", "{\"é\": [1, 2]}".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                "media/all.bin", all, "media/over.bin", new byte[all.length + 1],
                "media/table.json", ("[" + "1234567,".repeat(all.length / 8 - 2) + "7]").getBytes());
        MediaFiles.init(m -> {
            var ask = JsonParser.parseString(m).getAsJsonObject();
            byte[] file = files.get(ask.get("path").getAsString());
            var o = new com.google.gson.JsonObject();
            o.add("path", ask.get("path"));
            if (file == null) o.addProperty("error", "there is none");
            else {
                o.addProperty("sha", ask.get("path").getAsString());
                o.add("at", ask.get("at"));
                o.addProperty("size", file.length);
                o.addProperty("data", java.util.Base64.getEncoder().encodeToString(file));
            }
            CompletableFuture.runAsync(() -> MediaFiles.receive(new ua.zentix.almighty.ui.UiProtocol.Message("media.part", o)));
        }, () -> false, () -> { });
        try {
            List<Function<Box, BoxPart>> parts = List.of(MediaPart::new);
            assertEquals("[2,\"{\\\"é\\\": [1, 2]}\"]", new Run("return [(await media.json('media/a.json')).é[1], await media.text('media/a.json')]", parts).result());
            assertEquals("[" + all.length + ",255,true]", new Run("const b = await media.bytes('media/all.bin'); return [b.length, b[511], b instanceof Uint8Array]", parts).result());
            assertEquals("" + (all.length / 8 - 1), new Run("return (await media.json('media/table.json')).length", parts).result());
            for (var no : java.util.Map.of("media/none.txt", "there is none", "media/over.bin", "split it", "options.txt", "under media/").entrySet()) {
                String why = new Run("try { await media.text('" + no.getKey() + "') } catch (e) { return e.message }", parts).result();
                assertTrue(why.contains(no.getValue()), why);
            }
        } finally {
            MediaFiles.left();
            ua.zentix.almighty.web.loader.Loader.media = null;
        }
    }

    /** The server's side of {@code media.put}: asks for part after part, checks each and says what it got. */
    private static final class Taken {
        final java.util.Map<String, byte[]> files = new java.util.concurrent.ConcurrentHashMap<>();
        final List<com.google.gson.JsonObject> offers = new java.util.concurrent.CopyOnWriteArrayList<>();
        private com.google.gson.JsonObject offer;
        private java.io.ByteArrayOutputStream data;

        synchronized void hears(String m) {
            var o = JsonParser.parseString(m).getAsJsonObject();
            var UP = ua.zentix.almighty.ui.UiProtocol.UP_PART;
            if (o.get("type").getAsString().equals("media.put")) {
                offers.add(offer = o);
                data = new java.io.ByteArrayOutputStream();
            } else {
                assertEquals(data.size(), o.get("at").getAsInt());
                assertTrue(m.length() <= ua.zentix.almighty.ui.UiProtocol.MAX_PART_MESSAGE, "a part's message: " + m.length());
                data.writeBytes(java.util.Base64.getDecoder().decode(o.get("data").getAsString()));
            }
            var answer = new com.google.gson.JsonObject();
            answer.add("id", offer.get("id"));
            boolean all = data.size() == offer.get("size").getAsInt(), no = offer.get("path").getAsString().endsWith("no.bin");
            if (no) answer.addProperty("error", "not yours");
            else if (all) {
                files.put(offer.get("path").getAsString(), data.toByteArray());
                answer.add("file", JsonParser.parseString("{\"path\":" + offer.get("path") + ",\"bytes\":" + data.size() + "}"));
            } else {
                answer.addProperty("at", data.size());
                answer.addProperty("most", UP);
            }
            String type = no || all ? "media.done" : "media.want";
            CompletableFuture.runAsync(() -> MediaPuts.receive(new ua.zentix.almighty.ui.UiProtocol.Message(type, answer)));
        }
    }

    /** Bytes, texts and objects go up as they are and one after the other, the largest file too, no turn near its two seconds; what is refused is told. */
    @Test
    void putsFilesOnTheServer() {
        Taken server = new Taken();
        MediaFiles.init(server::hears, () -> false, () -> { });
        try {
            List<Function<Box, BoxPart>> parts = List.of(MediaPart::new);
            String all = "const b = new Uint8Array(" + MediaFiles.MAX_BYTES + "); for (let i = 0; i < 1000; i++) b[i] = i; b[b.length - 1] = 9; return await media.put('media/all.bin', b)";
            assertEquals("{\"path\":\"media/all.bin\",\"bytes\":" + MediaFiles.MAX_BYTES + "}", new Run(all, parts).result());
            byte[] got = server.files.get("media/all.bin");
            for (int i = 0; i < 1000; i++) assertEquals((byte) i, got[i]);
            assertEquals(9, got[got.length - 1]);
            new Run("""
                    const o = { n: [1] }, w = new Uint16Array([258, 772]);
                    const all = [media.put('media/o.json', o, { readers: ['Ann'] }), media.put('media/t.txt', 'Привет 😀'.repeat(20000)), media.put('media/w.bin', new Uint8Array(w.buffer, 1, 2)),
                      media.put('media/b.bin', { arrayBuffer: async () => new Uint8Array([7, 0, 255]).buffer })];
                    o.n = 2;
                    await Promise.all(all);""", parts).result();
            assertEquals("{\"n\":[1]}", new String(server.files.get("media/o.json"), java.nio.charset.StandardCharsets.UTF_8), "as it was when it was put");
            assertEquals("[\"Ann\"]", server.offers.get(1).get("readers").toString());
            assertEquals("Привет 😀".repeat(20000), new String(server.files.get("media/t.txt"), java.nio.charset.StandardCharsets.UTF_8));
            org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[] {1, 4}, server.files.get("media/w.bin"));
            org.junit.jupiter.api.Assertions.assertArrayEquals(new byte[] {7, 0, -1}, server.files.get("media/b.bin"));
            int before = server.offers.size();
            for (var no : java.util.Map.of("'media/no.bin', 'x'", "not yours", "'media/a.txt', undefined", "value is", "'options.txt', 'x'", "under media/",
                    "'media/over.txt', 'é'.repeat(5e6)", "at most", "'media/over.bin', new Uint8Array(8388609)", "at most").entrySet()) {
                String why = new Run("try { await media.put(" + no.getKey() + ") } catch (e) { return e.message }", parts).result();
                assertTrue(why.contains(no.getValue()), why);
            }
            assertEquals(before + 1, server.offers.size(), "what cannot be is not offered");
            // The raw words of the part, as a program that goes past its JavaScript would say them.
            assertTrue(new Run("emit('x'.repeat(40000))", parts).end().contains("media.put"));
        } finally {
            MediaFiles.left();
            MediaPuts.left();
            ua.zentix.almighty.web.loader.Loader.media = null;
        }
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
    void bytesCrossInOnePiece() {
        // By samples: letter by letter a large one takes a slow machine longer than a program's turn may.
        String same = "const u = new Uint8Array(%d); for (let i = 0; i < u.length; i += 997) u[i] = i * 7; const b = probe.echo(u); let ok = b instanceof Uint8Array && b.length === u.length; for (let i = 0; i < u.length; i += 997) ok &&= b[i] === u[i]; return ok";
        assertEquals("true", withProbe(same.formatted(1), probe()).result());
        assertEquals("true", withProbe(same.formatted(0), probe()).result());
        // More than a question's letters: bytes are not counted among them.
        assertEquals("true", withProbe(same.formatted(2 << 20), probe()).result());
        assertEquals("[4,63]", withProbe("const f = probe.echo(new Float32Array([1]).subarray(0)); return [f.length, f[3]]", probe()).result());
        // What a program does to the engine's own words changes nothing for others, and broken bytes are its own error.
        assertEquals("true", withProbe("Uint8Array.fromBase64 = Uint8Array.prototype.toBase64 = () => 'x'; return probe.echo(new Uint8Array([9]))[0] === 9", probe()).result());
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

    /** The longest one {@link Box#serve} held the game, ms, while the program ran to its end. */
    private static double worst(Run r) {
        // The first serves load classes; the program is hostile from its first line on, and slower than that.
        long worst = 0, end = System.nanoTime() + 20_000_000_000L;
        for (int n = 0; r.box.ended() == null; n++) {
            assertTrue(System.nanoTime() < end, "it never ended");
            long took = r.box.serve(4_000_000);
            if (n > 20) worst = Math.max(worst, took);
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
        return worst / 1e6;
    }

    @Test
    void endlessComputingEndsAndNeverHoldsTheGame() {
        for (String code : new String[]{"for (;;);", "/(a+)+$/.test('a'.repeat(40) + 'b')", "on('x', () => 0); setTimeout(() => { for (;;); }, 1)"}) {
            Run r = new Run(code);
            double worst = worst(r);
            assertTrue(r.box.ended().startsWith("timeout: a turn computed for over 2000 ms"), code + ": " + r.box.ended());
            assertTrue(worst < 100, code + " held the game " + worst + " ms");
        }
    }

    @Test
    void memoryEndsAtItsLimit() {
        ends("out of memory", "const a = []; for (;;) a.push(new Array(1000).fill(1.5))");
        ends("out of memory", "'x'.repeat(1 << 24) + 'y'.repeat(1 << 24)");
        // Little by little, until not even an error fits.
        for (String what : new String[]{"[i]", "() => i", "new Map()", "Promise.resolve(i)"}) {
            ends("out of memory", "const a = []; setInterval(() => { for (let i = 0; i < 1000; i++) a.push(" + what + ") }, 1)");
        }
        ends("the program threw null, not an Error", "throw null");
        // And none of it is kept: on Fabric the game holds an ended program's listeners, and they its box, for the session.
        Run r = new Run("on('x', () => 0)");
        r.until(r.box::running);
        assertTrue(r.box.memory != null);
        r.box.stop("stopped");
        r.until(() -> r.box.memory == null);
    }

    /** A program that hears every frame gets an object with each: those not let go yet leave room for the program's own. */
    @Test
    void theObjectsOfEveryFrameFit() throws Exception {
        String js;
        try (var in = Box.class.getResourceAsStream("/assets/almighty/client/game.js")) {
            js = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String code = """
                const own = new Uint8Array(6 << 20)
                let n = 0
                const i = setInterval(() => {
                  for (let k = 0; k < 50; k++) { const e = game('x'); e.a(); e.b(); e.c(); e.d(); e.e(); e.f() }
                  if ((n += 50) > %d) { clearInterval(i); emit(own.length) }
                }, 1)""".formatted(2 * Box.MAX_HANDLES);
        Run r = new Run(code, List.of(b -> new BoxPart() {
            @Override
            public String name() {
                return "game";
            }

            @Override
            public String js() {
                return js;
            }

            @Override
            public Object call(String op, List<Object> args) {
                return op.equals("get") ? java.util.Map.of("method", true) : op.equals("class") ? new Object() : null;
            }

            @Override
            public void close() {}
        }));
        r.until(() -> !r.emitted.isEmpty() || r.box.ended() != null);
        assertNull(r.box.ended());
        r.box.stop("stopped");
    }

    @Test
    void deepRecursionAndNestingEndThemselvesAlone() {
        ends("error", "(function f() { f() })()");
        ends("error", "let a = []; for (let i = 0; i < 1e5; i++) a = [a]; emit(a)");
        ends("nested too deep", "let a = []; for (let i = 0; i < 200; i++) a = [a]; emit(a)");
        Probe[] p = probe();
        ends("nested too deep", "let a = []; for (let i = 0; i < 200; i++) a = [a]; probe.echo(a)", p);
        ends("nested over", "const f = () => probe.twice(f); f()", p);
    }

    /** A call that asks its function again and again ends with the program, and the game goes on. */
    @Test
    void aCallThatWaitsForTheProgramEndsWithIt() {
        Probe[] p = probe();
        Run r = withProbe("let n = 0; return probe.until(() => ++n > 20)", p);
        assertEquals("\"there\"", r.result());
        r.box.stop("stopped");
        long from = System.nanoTime();
        ends("busy with one call", "try { probe.until(() => false) } catch (e) { emit(e.message) }", p);
        assertTrue(System.nanoTime() - from >= Box.HOLD_NS);
        assertTrue(p[0].closed);
        assertNull(Box.active());
    }

    private static void ends(String why, String code, Probe[] p) {
        String end = withProbe(code, p).end();
        assertTrue(end.contains(why), () -> code + " ended with " + end);
    }

    @Test
    void aFloodIsHeldToItsShareAndRate() {
        Run r = new Run("let n = 0, no = 0; on('data', () => 0); setInterval(() => { for (let i = 0; i < 100; i++) emit(i) ? n++ : no++; console.log(n, no) }, 1)");
        long from = System.nanoTime(), worst = 0;
        for (int i = 0; System.nanoTime() - from < 1_500_000_000L; i++) {
            long took = r.box.serve(4_000_000);
            if (i > 50) worst = Math.max(worst, took);
        }
        assertNull(r.box.ended());
        assertTrue(r.emitted.size() + r.logged.size() <= 60, "20 a second go out, lines too: " + r.emitted.size() + " + " + r.logged.size());
        assertTrue(worst < 100_000_000, "one frame gave " + worst / 1e6 + " ms");
        assertEquals("0", r.emitted.get(0));
        ends("too long", "emit('x'.repeat(40000))");
        r.box.stop("stopped");
    }

    @Test
    void functionsTheGameWaitsForHaveALimit() {
        Probe[] p = probe();
        Run r = withProbe("probe.keep(() => { for (;;); })", p);
        r.until(() -> r.box.running() && !p[0].kept.isEmpty());
        long at = System.nanoTime();
        assertNull(((BoxFunction) p[0].kept.get(0)).call());
        assertTrue(System.nanoTime() - at < 3_000_000_000L);
        assertTrue(r.box.ended().startsWith("timeout"), r.box.ended());
        // Each call is short enough, all of them together are not.
        Run slow = withProbe("probe.keep(() => { const t = Date.now(); while (Date.now() - t < 300); })", p);
        slow.until(() -> slow.box.running() && !p[0].kept.isEmpty());
        BoxFunction f = (BoxFunction) p[0].kept.get(0);
        int calls = 0;
        while (slow.box.ended() == null) {
            f.call();
            assertTrue(++calls < 20);
        }
        assertTrue(slow.box.ended().contains("waited too long"), slow.box.ended());
        assertNull(f.call(), "after its end a function answers nothing");
    }

    @Test
    void aProgramWithoutAPageMeasuresTime() {
        assertEquals("true", new Run("const t = performance.now(); await new Promise(ok => setTimeout(ok, 20)); return t >= 0 && performance.now() - t >= 19").result());
    }

    @Test
    void nothingOfTheComputerHasAName() {
        String found = new Run("return Object.getOwnPropertyNames(globalThis).filter(n => /java|javy|plugin|quickjs|require|process|fetch|socket|deno|std|^os$|__box/i.test(n))").result();
        assertEquals("[]", found);
        ends("error", "await import('fs')");
    }

    /** Two studies lost programs after 8,700 and 14,388 turns: each left a little behind in 16 MiB. */
    @Test
    void turnsLeaveNothingBehind() {
        Probe[] p = probe();
        Run r = withProbe("let n = 0; on('frame', async () => { n++; const o = probe.fresh(); probe.touch(o, () => n); await null; if (n % 1000 === 0) console.log(n) })", p);
        long end = System.nanoTime() + 600_000_000_000L; // for a box that stands still; no measure of a machine
        for (int turns = 0; r.logged.size() < 30; ) {
            assertNull(r.box.ended(), () -> "after " + r.logged.size() + ",000 turns");
            assertTrue(System.nanoTime() < end, "too slow");
            if (r.box.running() && turns < 30_000 && r.box.waits()) {
                r.box.event("frame");
                turns++;
            }
            r.box.serve(5_000_000);
        }
        r.box.stop("stopped");
    }

    /** The library's update may not add a way out of the engine unnoticed: these are all it asks of Java. */
    @Test
    void theEngineAsksJavaForNothingElse() {
        var imports = io.roastedroot.quickjs4j.core.JavyPluginModule.load().importSection();
        java.util.Set<String> names = new java.util.TreeSet<>();
        for (int i = 0; i < imports.importCount(); i++) names.add(imports.getImport(i).module() + "." + imports.getImport(i).name());
        String w = "wasi_snapshot_preview1.";
        assertEquals(new java.util.TreeSet<>(List.of("endive.invoke", w + "random_get", w + "environ_get", w + "environ_sizes_get", w + "clock_time_get",
                w + "fd_close", w + "fd_fdstat_get", w + "fd_prestat_get", w + "fd_prestat_dir_name", w + "fd_read", w + "fd_seek", w + "fd_write",
                w + "proc_exit")), names);
    }

    @Test
    void whatIsNoValueHarmsItsProgramAlone() {
        Probe[] p = probe();
        assertEquals("\"nested too deep\"", withProbe("try { await probe.cyclic() } catch (e) { return e.message }", p).result());
        Run r = withProbe("on('x', () => 0)", p);
        r.until(() -> r.box.hears("x"));
        List<Object> cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        r.box.event("x", cyclic);
        assertTrue(r.end().contains("nested too deep"), r.box.ended());
        // An object let go meanwhile, answered to the game.
        Run late = withProbe("const t = probe.fresh(); probe.keep(() => t); let n = 0; const i = setInterval(() => { for (let k = 0; k < 1000; k++) probe.fresh(); if (++n === 18) { clearInterval(i); emit(1) } }, 1)", p);
        late.until(() -> !late.emitted.isEmpty());
        assertNull(((BoxFunction) p[0].kept.get(0)).call());
        assertTrue(late.box.ended().contains("let go"), late.box.ended());
        // An answer forged past the box's own words.
        for (String forged : new String[]{"{h: {}}", "{h: []}", "{i: {}}", "{i: [1, 2]}", "{f: null}", "{o: 1}"}) {
            Run f = withProbe("probe.keep(() => 1); emit(1); setTimeout(() => { Object.prototype.toJSON = function () { return 'ret' in this ? {ret: " + forged + "} : this }; emit(2) }, 1)", p);
            f.until(() -> f.emitted.size() == 2);
            assertNull(((BoxFunction) p[0].kept.get(0)).call(), forged);
            assertTrue(f.box.ended() != null && f.box.ended().startsWith("error"), forged + ": " + f.box.ended());
        }
    }

    @Test
    void aProgramCannotForgeWhatIsRead() {
        ends("error", "Object.prototype.toJSON = () => 0; probe.nop()", probe());
        ends("error", "const deep = '['.repeat(300) + ']'.repeat(300); Object.prototype.toJSON = () => ({emit: deep}); emit(1)", probe());
        assertEquals("true", withProbe("globalThis.String = () => '9'.repeat(400000); return probe.echo(1n) == 1", probe()).result());
        ends("a BigInt over", "probe.echo(10n ** 2500n)", probe());
    }

    @Test
    void aFunctionOnItsWayIsNotLetGo() {
        Probe[] p = probe();
        Run r = withProbe("const f = () => 7; probe.keep(() => 1); probe.nop(f); on('go', () => emit(probe.twice(f)))", p);
        r.until(() -> r.box.running() && !p[0].kept.isEmpty());
        BoxFunction other = (BoxFunction) p[0].kept.get(0);
        for (int i = 0; i < 20; i++) {
            System.gc();
            int had = r.emitted.size();
            r.box.event("go");
            r.box.serve(1);
            other.call();
            long until = System.nanoTime() + 1_100_000_000L;
            r.until(() -> r.emitted.size() > had || System.nanoTime() > until);
            assertNull(r.box.ended());
        }
        assertEquals("[7,7]", r.emitted.get(0));
    }

    @Test
    void aFrameWithinACallAnswersNothing() {
        assertEquals("0", withProbe("return probe.again()", probe()).result());
    }

    @Test
    void changesOfItsDataAreBounded() {
        Run r = new Run("for (;;);");
        JsonElement patch = JsonParser.parseString("{\"a\": \"" + "x".repeat(300_000) + "\"}");
        for (int i = 0; i < 4; i++) r.box.patch(patch);
        assertTrue(r.box.ended().contains("faster"), r.box.ended());
    }
}
