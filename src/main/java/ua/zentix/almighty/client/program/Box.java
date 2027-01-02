package ua.zentix.almighty.client.program;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import io.roastedroot.quickjs4j.core.Builtins;
import io.roastedroot.quickjs4j.core.Engine;
import io.roastedroot.quickjs4j.core.HostFunction;
import io.roastedroot.quickjs4j.core.JsonCodec;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import run.endive.runtime.ByteArrayMemory;
import run.endive.wasm.types.MemoryLimits;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * One running program: JavaScript in QuickJS, which is WebAssembly that runs in plain Java (QuickJs4J on Endive). The code has
 * memory of its own and one way out, a question in JSON ({@code program.js}); no Java class, file, process or socket has a name
 * in it. What it can do beside JavaScript itself are its {@link BoxPart}s.
 *
 * <p>It computes on a thread of its own and asks the thread that made this box (the client's), which answers in
 * {@link #serve}, for a share of each frame. So a program never races the game, and one that only computes never
 * holds it. Its limits: {@link #PAGES} of memory, {@link #TURN_MS} of computing without coming back for more, and
 * the game's time ({@link #HOLD_NS}). Knows nothing of Minecraft: tested without it.
 */
public final class Box {
    /** 64 KiB each: 32 MiB, the engine and the program together: room for a full HD frame (8 MB) and a copy of it. Taken as it is needed. */
    static final int PAGES = 512;
    /** Longest computing of one turn: from what woke the program to its asking for more. Its waits for answers do not count. */
    static final long TURN_MS = 2000;
    /** How long the game waits for a program's next question in one go: most come within microseconds. */
    static final long GAP_NS = 200_000;
    /** The game's time a program may hold with functions the game waits for: this much at once, a {@value #HOLD_SHARE}th of it lasting. */
    static final long HOLD_NS = 2_000_000_000L;
    static final int HOLD_SHARE = 4;
    /**
     * Objects of the game a program holds; past it the one longest unused is let go. One takes 400 to 700 bytes in the box, and
     * a program that hears every frame always has this many: about 26 of its 32 MiB stay its own.
     */
    public static final int MAX_HANDLES = 8192;
    /** Longest question, characters; the bytes among its arguments are not counted, the box's own memory bounds them. */
    static final int MAX_ASK = 1 << 20;
    /** Longest value one {@code emit} sends, and how many emits and log lines together go out a second. */
    static final int MAX_EMIT = 32_000, EMITS = 20;
    static final int MAX_EVENTS = 256, MAX_CALLS_DEEP = 8, MAX_HEARD = 100;
    /** Changes of its data that wait for it, characters. */
    static final int MAX_PATCHES = 1 << 20;
    /** Longest BigInt in digits: reading one takes the square of its length on the client thread, microseconds at this one. */
    static final int MAX_DIGITS = 2000;

    private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
    private static final Logger LOG = LoggerFactory.getLogger("almighty");

    /** Where what a program says goes. On the client thread. */
    interface Out {
        void emit(JsonElement value);

        void log(String line);

        /** Whether emits and lines go out at once, so their number a second is bounded. */
        default boolean limited() {
            return true;
        }

        /** How a message to the server names this program: a kept one by {@code name} and {@code rev}, a one-time run by {@code run}. */
        default JsonObject whose() {
            return new JsonObject();
        }

        /** The program listens to this event from now on; an exception refuses it. */
        default void hears(String event) {}
    }

    private final String name;
    private final Out out;
    private final Thread game = Thread.currentThread(), thread;
    private final Map<String, BoxPart> parts = new LinkedHashMap<>();
    private final LinkedBlockingQueue<Ask> asks = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<JsonObject> answers = new LinkedBlockingQueue<>();
    private volatile String ended;
    /** The engine's, while it runs: up to 32 MiB, and a listener the game never lets go of holds this box. */
    volatile ByteArrayMemory memory;
    private static Box active;

    // The program's clock: computed this turn, and since when it computes now (0: it waits).
    private volatile long computed, since;

    // Below: the client thread's.
    /** The question that waits for its answer; null while the program computes. */
    private Ask waiting;
    private boolean running, closed;
    private JsonElement result;
    private long wakeAt = Long.MAX_VALUE, held, heldAt = System.nanoTime(), rested, turnAt, emitSecond;
    /** Since when the game works on what the program asked last. */
    private long asked;
    /** The arguments of the {@link What#CALL} that waits, read as it came; or why they could not be. */
    private List<Object> args;
    private RuntimeException refused;
    private long waited;
    private int deep, serving, emitted, dropped;
    private long patches;
    /** The program's processor time as its turn began. */
    private long cpu;
    private final Set<String> events = new HashSet<>();
    private final Queue<Object[]> queue = new ConcurrentLinkedQueue<>();

    private final Handles handles = new Handles();
    private final Functions functions = new Functions();
    private long nextPromise = 1;

    /** Makes and starts a program. The thread that calls is the one that serves it. {@code data}: JSON. */
    Box(String name, String code, JsonElement data, List<Function<Box, BoxPart>> with, Out out) {
        this.name = name;
        this.out = out;
        List<String> js = new ArrayList<>(), scripts = new ArrayList<>();
        try {
            for (Function<Box, BoxPart> f : with) {
                BoxPart p = f.apply(this);
                parts.put(p.name(), p);
                scripts.addAll(p.scripts(code));
                js.add("__box.part(" + new JsonPrimitive(p.name()) + ", (call) => {" + p.js() + "\n});\n");
            }
        } catch (RuntimeException | LinkageError e) {
            stop("error: " + e);
        }
        String prelude = String.join("", js);
        // On the program's first line, so that its errors name its own lines.
        String program = "const __b = __box; delete globalThis.__box; __b.run(" + data + ", async () => {" + code + "\n});";
        thread = new Thread(() -> run(scripts, prelude, program), "almighty-program-" + name);
        thread.setDaemon(true);
        if (ended == null) thread.start();
    }

    private static volatile Thread warm;

    /**
     * Loads the engine's classes, compiles these scripts and lets Java compile what a program uses, once a session, on a thread of its own. Cold, a question takes a
     * hundred times as long, and an honest program could end at its limit: one that comes meanwhile waits.
     */
    static synchronized void warm(List<String> scripts) {
        if (warm != null) return;
        Thread t = new Thread(() -> {
            long[] n = {0};
            try (Engine e = engine(a -> {
                JsonObject o = new JsonObject();
                o.add("v", special("h", ++n[0]));
                return o;
            }, m -> { })) {
                script(e, PRELUDE);
                for (String s : scripts) script(e, s);
                e.exec(e.compileRaw(WARM.getBytes(StandardCharsets.UTF_8)));
            } catch (Throwable x) {
                LOG.warn("Almighty: the engine of client programs did not start", x);
            }
        }, "almighty-program-warm");
        t.setDaemon(true);
        t.start();
        warm = t;
    }

    public String name() {
        return name;
    }

    JsonObject whose() {
        return out.whose();
    }

    /** Why it ended, or null while it runs. */
    public String ended() {
        return ended;
    }

    /** The program whose call the game answers right now, or null. On the client thread. */
    static Box active() {
        return active;
    }

    /** Does what the program asked for later (a task it left in the game's queue) as its call: a window that opens is the program's. */
    public void as(Runnable work) {
        if (ended != null) return;
        Box before = active;
        active = this;
        try {
            work.run();
        } finally {
            active = before;
        }
    }

    /** Its first lines have run: it waits for events, or ended without an error ({@link #result}). */
    boolean running() {
        return running && ended == null;
    }

    /** {@link BoxPart#settled} of all its parts. */
    boolean settled() {
        for (BoxPart p : parts.values()) if (!p.settled()) return false;
        return true;
    }

    /** {@link BoxPart#news}, of the first part that has any. */
    @Nullable JsonObject news() {
        for (BoxPart p : parts.values()) if (p.news() instanceof JsonObject n) return n;
        return null;
    }

    /** What the program returned; null until then ({@code JsonNull} for nothing). */
    JsonElement result() {
        return result;
    }

    /** Whether the program listens to this event ({@code on(event, fn)}). */
    public boolean hears(String event) {
        return events.contains(event);
    }

    /** The names of the events it listens to. */
    Set<String> events() {
        return events;
    }

    /** Raises an event for {@code on(event, fn)}, the arguments as {@link BoxPart}'s values. Any thread; past {@value #MAX_EVENTS} waiting ones it is dropped. */
    public void event(String event, Object... args) {
        if (ended == null && queue.size() < MAX_EVENTS) queue.add(new Object[]{event, args});
    }

    /** New live data: a JSON Merge Patch. */
    void patch(JsonElement patch) {
        // Never dropped: the program's data would silently differ from the server's.
        if (ended != null) return;
        String text = patch.toString();
        if ((patches += text.length()) > MAX_PATCHES) stop("error: its data changed faster than it read the changes");
        else queue.add(new Object[]{"data", text});
    }

    /** Whether it waits for an event and none is on its way. */
    public boolean waits() {
        return ended == null && waiting != null && waiting.what == What.NEXT && queue.isEmpty();
    }

    /** Whether to raise what comes with every frame: it waits, and has rested as long as its last turn took, so it never holds more than half a core. */
    boolean rested() {
        return waits() && System.nanoTime() >= rested;
    }

    /** Ends the program and puts back what it changed. On the client thread. */
    public void stop(String why) {
        if (ended == null) ended = why;
        if (thread != null) thread.interrupt();
        if (serving == 0) close();
    }

    private void close() {
        if (closed) return;
        closed = true;
        List<BoxPart> all = new ArrayList<>(parts.values());
        for (int i = all.size() - 1; i >= 0; i--) {
            try {
                all.get(i).close();
            } catch (RuntimeException | LinkageError e) {
                LOG.warn("Almighty: program {}: {} did not close cleanly", name, all.get(i).name(), e);
            }
        }
        handles.clear();
        queue.clear();
    }

    // ---- the client thread's side

    /** Answers the program for at most {@code budget} nanoseconds (one call may overrun it). Returns the time it took. Nothing within its own call. */
    long serve(long budget) {
        if (serving > 0) return 0;
        long start = System.nanoTime();
        serving++;
        try {
            while (ended == null) {
                long left = budget - (System.nanoTime() - start);
                if (left <= 0) break;
                if (waiting == null) {
                    Ask a = asks.poll(Math.min(GAP_NS, left), TimeUnit.NANOSECONDS);
                    if (a == null) break;
                    take(a);
                } else if (waiting.what == What.NEXT) {
                    if (!turn()) break;
                } else {
                    answer();
                }
            }
            if (ended == null && overtime()) stop(timeout());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop("interrupted");
        } finally {
            serving--;
        }
        if (ended != null && serving == 0) close();
        return System.nanoTime() - start;
    }

    private static String timeout() {
        return "timeout: a turn computed for over " + TURN_MS + " ms";
    }

    /** Whether this turn computed for too long: by the processor's time, so a busy or cold machine ends no honest program. */
    private boolean overtime() {
        return computing() > TURN_MS * 1_000_000 && (cpu < 0 || cpu() - cpu > TURN_MS * 1_000_000);
    }

    /** The processor time of the program's thread, ns; -1 where Java does not count it. */
    private long cpu() {
        return THREADS.isThreadCpuTimeSupported() && THREADS.isThreadCpuTimeEnabled() ? THREADS.getThreadCpuTime(thread.threadId()) : -1;
    }

    private long computing() {
        // In this order: the program's thread first says it waits, then adds what it computed.
        long c = computed, s = since;
        return c + (s == 0 ? 0 : System.nanoTime() - s);
    }

    /** A question arrived. */
    private void take(Ask a) {
        waiting = a;
        args = null;
        refused = null;
        if (a.what == What.CALL) {
            // At once: until it is answered, a function or an object it names could be let go.
            try {
                List<Object> l = new ArrayList<>(a.args.size());
                for (JsonElement x : a.args) l.add(decode(x));
                args = l;
            } catch (RuntimeException e) {
                refused = e;
            }
        } else if (a.what == What.DEAD) {
            stop(a.text);
        } else if (a.what == What.NEXT) {
            running = true;
            long now = System.nanoTime();
            rested = turnAt == 0 ? 0 : now + computed;
            turnAt = 0;
            wakeAt = a.number < 0 ? Long.MAX_VALUE : now + (long) (Math.min(a.number, 1e9) * 1e6);
        }
    }

    /** Gives the waiting program what happened since; false when that is nothing. */
    private boolean turn() {
        if (queue.isEmpty() && System.nanoTime() < wakeAt) return false;
        JsonArray ev = new JsonArray();
        for (Object[] e; ev.size() < MAX_EVENTS && (e = queue.poll()) != null; ) {
            JsonArray one = new JsonArray();
            one.add((String) e[0]);
            if (e[1] instanceof String patch) {
                patches -= patch.length();
                one.add(patch);
            } else {
                Object[] with = (Object[]) e[1];
                try {
                    for (Object x : with) one.add(encode(x, 0));
                } catch (RuntimeException | StackOverflowError x) {
                    if (!e[0].equals("promise")) {
                        stop("error: event " + e[0] + ": " + said(x));
                        return true;
                    }
                    one = new JsonArray();
                    one.add("promise");
                    one.add((Long) with[0]);
                    one.add(JsonNull.INSTANCE);
                    one.add(said(x));
                }
            }
            ev.add(one);
        }
        JsonObject o = new JsonObject();
        o.add("ev", ev);
        computed = 0;
        cpu = cpu();
        turnAt = System.nanoTime();
        reply(o);
        return true;
    }

    private void reply(JsonObject o) {
        waiting = null;
        functions.free(o);
        handles.drop(o);
        answers.add(o);
    }

    private void answer() {
        Ask a = waiting;
        JsonObject o = new JsonObject();
        try {
            switch (a.what) {
                case ON -> {
                    if (events.size() >= MAX_HEARD) throw new IllegalArgumentException("at most " + MAX_HEARD + " events");
                    out.hears(a.text);
                    events.add(a.text);
                }
                case EMIT -> o.addProperty("v", emit(a));
                case LOG -> log(a.text);
                case DONE -> result = a.value;
                case END -> {
                    stop("error: " + a.text);
                    return;
                }
                case CALL -> {
                    BoxPart p = parts.get(a.text);
                    if (p == null) throw new IllegalArgumentException("no part " + a.text);
                    if (refused != null) throw refused;
                    Box before = active;
                    long beforeAsked = asked;
                    active = this;
                    asked = System.nanoTime();
                    try {
                        o.add("v", encode(p.call(a.op, args), 0));
                    } finally {
                        active = before;
                        asked = beforeAsked;
                    }
                }
                default -> throw new IllegalArgumentException("unexpected " + a.what);
            }
        } catch (Exception | LinkageError | StackOverflowError e) {
            o = new JsonObject();
            o.addProperty("err", said(e));
        }
        if (ended == null) reply(o);
    }

    /** Whether one more message may go out this second. */
    private boolean may() {
        long now = System.nanoTime();
        if (now - emitSecond > 1_000_000_000L) {
            emitSecond = now;
            emitted = 0;
        }
        if (emitted >= EMITS) return false;
        emitted++;
        return true;
    }

    private boolean emit(Ask a) {
        // Too many: the program hears false and may say it later.
        if (!may()) return false;
        out.emit(a.value);
        return true;
    }

    /** How long the game has waited for its functions in all, nanoseconds. On the client thread. */
    public long waited() {
        return waited;
    }

    /** The game waited for this program outside its functions: that counts like them ({@link #HOLD_NS}). On the client thread. */
    public void cost(long nanos) {
        held += nanos;
    }

    /** A line of the host's in the program's log. On the client thread. */
    public void say(String line) {
        if (ended == null) log(line);
    }

    private void log(String line) {
        if (out.limited() && !may()) {
            dropped++;
            return;
        }
        out.log(dropped == 0 ? line : "[" + dropped + " lines dropped] " + line);
        dropped = 0;
    }

    /** {@link BoxFunction#call}. */
    private Object callback(long id, Object... args) {
        if (Thread.currentThread() != game) throw new IllegalStateException("call it on the client thread, or use send");
        boolean own = serving > 0;
        long from = System.nanoTime();
        // What the program asked for may ask its function for ever: the end of the program is then the end of that call too.
        if (own && ended == null && from - asked >= HOLD_NS) stop("timeout: the game was busy with one call of the program's for over " + HOLD_NS / 1_000_000 + " ms");
        if (ended != null && own) throw new IllegalStateException("the program has ended");
        if (ended != null) return null;
        if (deep >= MAX_CALLS_DEEP) throw new IllegalStateException("functions of the program nested over " + MAX_CALLS_DEEP + " deep");
        if (deep == 0) held = Math.max(0, held - (from - heldAt) / HOLD_SHARE);
        deep++;
        serving++;
        try {
            // It may be in the middle of a turn: its next question, whatever it is, then waits until after this call.
            while (waiting == null) await(from);
            if (ended != null) return null;
            Ask before = waiting;
            List<Object> beforeArgs = this.args;
            RuntimeException beforeRefused = refused;
            boolean fresh = before.what == What.NEXT;
            if (fresh) {
                computed = 0;
                cpu = cpu();
            }
            JsonObject o = new JsonObject();
            o.addProperty("cb", id);
            JsonArray a = new JsonArray();
            for (Object x : args) a.add(encode(x, 0));
            o.add("a", a);
            reply(o);
            while (true) {
                while (waiting == null) await(from);
                if (ended != null) return null;
                if (waiting.what == What.RET || waiting.what == What.ERR) break;
                answer();
                if (ended != null) return null;
            }
            Ask got = waiting;
            waiting = before;
            this.args = beforeArgs;
            refused = beforeRefused;
            // Promises it left run in a turn of their own.
            if (fresh) wakeAt = Math.min(wakeAt, System.nanoTime());
            if (got.what == What.RET) return decode(got.value);
            if (own) throw new IllegalStateException(got.text);
            stop("error: " + got.text);
            return null;
        } catch (RuntimeException e) {
            // Its answer, or what it was called with, is no value. The game that called it must not hear of that.
            if (own) throw e;
            stop("error: " + said(e));
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop("interrupted");
            return null;
        } finally {
            deep--;
            serving--;
            if (deep == 0) {
                heldAt = System.nanoTime();
                if (!own) held += heldAt - from;
                waited += heldAt - from;
            }
            if (ended != null && serving == 0) close();
        }
    }

    /** Waits for the program's next question while the game stands still. */
    private void await(long from) throws InterruptedException {
        if (ended != null) return;
        long left = Math.min(Math.max(TURN_MS * 1_000_000 - computing(), 10_000_000), HOLD_NS - held - (System.nanoTime() - from));
        Ask a = left <= 0 ? null : asks.poll(left, TimeUnit.NANOSECONDS);
        if (a != null) {
            take(a);
        } else if (overtime()) {
            stop(timeout());
        } else if (System.nanoTime() - from + held >= HOLD_NS) {
            stop("timeout: the game waited too long for its functions, over a " + HOLD_SHARE + "th of the time: hear fewer of its events, or do less in each");
        }
        if (ended != null && waiting == null) waiting = Ask.dead(ended);
    }

    // ---- values, on the client thread

    private JsonElement encode(Object v, int level) {
        if (level > UiProtocol.MAX_DEPTH) throw new IllegalArgumentException("nested too deep");
        return switch (v) {
            case null -> JsonNull.INSTANCE;
            case Boolean b -> new JsonPrimitive(b);
            case Character c -> new JsonPrimitive(c);
            case CharSequence s -> new JsonPrimitive(s.toString());
            case byte[] b -> special("b", Base64.getEncoder().encodeToString(b));
            case BigInteger i -> special("i", i.toString());
            case Long l when Math.abs(l) > 1L << 53 || l == Long.MIN_VALUE -> special("i", l.toString());
            case Number n -> Double.isFinite(n.doubleValue()) ? new JsonPrimitive(n) : special("n", String.valueOf(n.doubleValue()));
            case List<?> l -> {
                JsonArray a = new JsonArray();
                for (Object x : l) a.add(encode(x, level + 1));
                yield a;
            }
            case Map<?, ?> m -> {
                JsonObject o = new JsonObject();
                for (Map.Entry<?, ?> e : m.entrySet()) o.add(String.valueOf(e.getKey()), encode(e.getValue(), level + 1));
                yield special("o", o);
            }
            case Functions.Fn f when f.box() == this -> special("f", f.id());
            case CompletionStage<?> s -> {
                long id = nextPromise++;
                s.whenComplete((x, e) -> {
                    if (ended == null) queue.add(new Object[]{"promise", new Object[]{id, e == null ? x : null, e == null ? null : said(e)}});
                });
                yield special("p", id);
            }
            case BoxPart.Handle h -> special("h", handles.id(h.value()));
            default -> special("h", handles.id(v));
        };
    }

    private static JsonObject special(String kind, Object v) {
        JsonObject o = new JsonObject();
        if (v instanceof JsonElement e) o.add(kind, e);
        else if (v instanceof Number n) o.addProperty(kind, n);
        else o.addProperty(kind, (String) v);
        return o;
    }

    private Object decode(JsonElement e) {
        if (e == null || e.isJsonNull()) return null;
        if (e instanceof JsonPrimitive p) return p.isBoolean() ? (Object) p.getAsBoolean() : p.isNumber() ? (Object) p.getAsDouble() : p.getAsString();
        if (e instanceof JsonArray a) {
            List<Object> l = new ArrayList<>(a.size());
            for (JsonElement x : a) l.add(decode(x));
            return l;
        }
        JsonObject o = e.getAsJsonObject();
        if (o.get("h") != null) return handles.get((long) o.get("h").getAsDouble());
        if (o.get("f") != null) return functions.of((long) o.get("f").getAsDouble());
        if (o.get("b") != null) return Base64.getDecoder().decode(o.get("b").getAsString());
        if (o.get("n") != null) return Double.valueOf(o.get("n").getAsString());
        if (o.get("i") != null) {
            String digits = o.get("i").getAsString();
            if (digits.length() > MAX_DIGITS) throw new IllegalArgumentException("a BigInt over " + MAX_DIGITS + " digits");
            BigInteger i = new BigInteger(digits);
            return i.bitLength() < 64 ? (Object) i.longValue() : i;
        }
        if (!(o.get("o") instanceof JsonObject m)) throw new IllegalArgumentException("not a value");
        Map<String, Object> map = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> x : m.entrySet()) map.put(x.getKey(), decode(x.getValue()));
        return map;
    }

    /** The objects behind the program's handles, the one used last at the end. */
    private static final class Handles {
        private final LinkedHashMap<Long, Object> byId = new LinkedHashMap<>(16, 0.75f, true);
        private final java.util.IdentityHashMap<Object, Long> ids = new java.util.IdentityHashMap<>();
        private long next = 1;

        long id(Object v) {
            if (v == null) throw new IllegalArgumentException("a handle to nothing");
            Long id = ids.get(v);
            if (id == null) {
                id = next++;
                ids.put(v, id);
            }
            byId.put(id, v);
            return id;
        }

        Object get(long id) {
            Object v = byId.get(id);
            if (v == null) throw new IllegalArgumentException("this object was let go, " + MAX_HANDLES + " others were used since: get it again. Of a long list take values, with game.table, or work through it in parts: list.stream().skip(n).limit(1000).toList()");
            return v;
        }

        /** Lets the oldest go, telling the program. At a reply, so an id is never dropped while it travels. */
        void drop(JsonObject reply) {
            if (byId.size() <= MAX_HANDLES) return;
            JsonArray gone = new JsonArray();
            var it = byId.entrySet().iterator();
            while (byId.size() > MAX_HANDLES) {
                var e = it.next();
                gone.add(e.getKey());
                ids.remove(e.getValue());
                it.remove();
            }
            reply.add("drop", gone);
        }

        void clear() {
            byId.clear();
            ids.clear();
        }
    }

    /** The program's functions Java holds: once Java's garbage collector took one, the program is told to let it go too. */
    private final class Functions {
        private final Map<Long, java.lang.ref.WeakReference<Fn>> live = new java.util.HashMap<>();
        private final java.lang.ref.ReferenceQueue<Fn> gone = new java.lang.ref.ReferenceQueue<>();
        private final Map<java.lang.ref.Reference<? extends Fn>, Long> refs = new java.util.IdentityHashMap<>();

        record Fn(Box box, long id) implements BoxFunction {
            @Override
            public Object call(Object... args) {
                return box.callback(id, args);
            }

            @Override
            public void send(Object... args) {
                if (box.ended == null && box.queue.size() < MAX_EVENTS) box.queue.add(new Object[]{"call", new Object[]{id, List.of(args)}});
            }
        }

        /** The same function is the same object while anyone holds it. */
        Fn of(long id) {
            var ref = live.get(id);
            Fn f = ref == null ? null : ref.get();
            if (f != null) return f;
            f = new Fn(Box.this, id);
            ref = new java.lang.ref.WeakReference<>(f, gone);
            live.put(id, ref);
            refs.put(ref, id);
            return f;
        }

        void free(JsonObject reply) {
            JsonArray a = null;
            for (java.lang.ref.Reference<? extends Fn> r; (r = gone.poll()) != null; ) {
                Long id = refs.remove(r);
                // The program may have passed it again since: then a newer reference stands there.
                if (id == null || live.get(id) != r) continue;
                live.remove(id);
                if (a == null) a = new JsonArray();
                a.add(id);
            }
            if (a != null) reply.add("free", a);
        }
    }

    // ---- the program's own thread

    private enum What { NEXT, CALL, ON, EMIT, LOG, DONE, END, RET, ERR, DEAD }

    /** One question of the program, read on its own thread. */
    private record Ask(What what, String text, String op, JsonArray args, JsonElement value, double number) {
        static Ask text(What w, String t) {
            return new Ask(w, t, null, null, null, 0);
        }

        static Ask value(What w, JsonElement v) {
            return new Ask(w, null, null, null, v, 0);
        }

        static Ask dead(String why) {
            return text(What.DEAD, why);
        }
    }

    /** Resources with JavaScript, compiled: QuickJS's bytecode, the same for every engine. Filled as they are first run. */
    private static final Map<String, byte[]> COMPILED = new java.util.concurrent.ConcurrentHashMap<>();

    private static void script(Engine e, String resource) {
        byte[] code = COMPILED.get(resource);
        if (code == null) {
            int at = e.compileRaw(source(resource).getBytes(StandardCharsets.UTF_8));
            COMPILED.put(resource, e.readCompiled(at));
            e.exec(at);
        } else {
            e.exec(e.writeCompiled(code));
        }
    }

    private void run(List<String> scripts, String prelude, String program) {
        String why;
        try (Engine e = engine(this::ask, m -> memory = m)) {
            Thread w = warm;
            if (w != null) w.join();
            script(e, PRELUDE);
            for (String s : scripts) script(e, s);
            // From here on it may ask: a part's side does as it starts.
            since = System.nanoTime();
            e.exec(e.compileRaw(prelude.getBytes(StandardCharsets.UTF_8)));
            e.exec(e.compileRaw(program.getBytes(StandardCharsets.UTF_8)));
            // Its run never ends by itself: no memory was left for the next turn, or it broke what the box's own words stand on.
            why = full() ? FULL : "the program broke the box it runs in";
        } catch (Throwable t) {
            why = reason(engineSaid(t));
        } finally {
            memory = null;
        }
        since = 0;
        asks.add(Ask.dead("error: " + why));
    }

    private static final String FULL = "out of memory: the program and what it holds are over the box's " + PAGES / 16 + " MiB";

    /** Whether the engine took all the memory it may: it gives none back, so a program that got that far has run out. */
    private boolean full() {
        ByteArrayMemory m = memory;
        return m != null && m.pages() >= PAGES;
    }

    /** What the program threw. Out of memory, the engine has none left for an error that says so, and throws null. */
    private String reason(String thrown) {
        if (!thrown.equals("null") && !thrown.equals("undefined")) return thrown;
        return full() ? FULL : "the program threw " + thrown + ", not an Error";
    }

    /** The program asks: hands it over and waits for the answer. A Java exception here unwinds the whole program: only for its end. */
    private JsonObject ask(String json) {
        long from = since;
        since = 0;
        computed += System.nanoTime() - from;
        JsonObject answer;
        try {
            asks.add(read(json));
            answer = answers.take();
        } catch (InterruptedException e) {
            throw new IllegalStateException("stopped");
        } catch (UiProtocol.Malformed | IllegalArgumentException | JsonParseException | IllegalStateException | ClassCastException | NullPointerException e) {
            answer = new JsonObject();
            answer.addProperty("err", said(e));
        }
        since = System.nanoTime();
        return answer;
    }

    private Ask read(String json) throws UiProtocol.Malformed {
        JsonObject o = json(json, Integer.MAX_VALUE).getAsJsonObject();
        int plain = json.length();
        if (o.has("part")) {
            JsonArray a = o.getAsJsonArray("a");
            for (JsonElement x : a) if (x instanceof JsonObject v && v.get("b") instanceof JsonPrimitive b) plain -= b.getAsString().length();
            within(plain, MAX_ASK);
            return new Ask(What.CALL, o.get("part").getAsString(), o.get("op").getAsString(), a, null, 0);
        }
        within(plain, MAX_ASK);
        if (o.has("next")) return new Ask(What.NEXT, null, null, null, null, o.get("next").getAsDouble());
        if (o.has("ret")) return Ask.value(What.RET, o.get("ret"));
        if (o.has("err")) return Ask.text(What.ERR, cut(reason(o.get("err").getAsString()), 2000));
        if (o.has("emit")) return Ask.value(What.EMIT, event(o.get("emit").getAsString()));
        if (o.has("log")) return Ask.text(What.LOG, cut(o.get("log").getAsString(), 2000));
        if (o.has("on")) return Ask.text(What.ON, cut(o.get("on").getAsString(), 100));
        if (o.has("done")) return Ask.value(What.DONE, json(o.get("done").getAsString(), MAX_ASK));
        if (o.has("end")) return Ask.text(What.END, cut(reason(o.get("end").getAsString()), 2000));
        throw new IllegalArgumentException("not a question");
    }

    private static JsonElement event(String text) throws UiProtocol.Malformed {
        if (text.length() > MAX_EMIT) {
            throw new IllegalArgumentException("too long: " + text.length() + " characters, an event has at most " + MAX_EMIT + ": hand it up as a file, await media.put('media/<name>', value), and emit its name");
        }
        return UiProtocol.json(text);
    }

    private static JsonElement json(String text, int max) throws UiProtocol.Malformed {
        within(text.length(), max);
        return UiProtocol.json(text);
    }

    private static void within(int length, int max) {
        if (length > max) throw new IllegalArgumentException("too long: " + length + " characters, at most " + max);
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String said(Throwable e) {
        Throwable t = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
        return cut(t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(), 500);
    }

    /** What ended the program inside the engine: QuickJS prints an error (name, message, stack) after its panic line. */
    private static String engineSaid(Throwable t) {
        String m = String.valueOf(t.getMessage());
        int at = m.indexOf("Err` value: ");
        if (at >= 0) m = m.substring(at + 12).split("\nnote: ")[0];
        else if (t instanceof StackOverflowError) m = "call stack exhausted";
        else if (m.startsWith("Failed to compile JS code")) m = m.substring(Math.max(0, m.lastIndexOf("\nstderr: ") + 9));
        return cut(m.strip().replace("function.mjs:", "line "), 2000);
    }

    private static Engine engine(Function<String, JsonObject> ask, Consumer<ByteArrayMemory> made) {
        return Engine.builder()
                .withJsonCodec(RAW)
                .withStdout(new Capped()).withStderr(new Capped())
                .withMemoryFactory(l -> {
                    ByteArrayMemory m = new ByteArrayMemory(new MemoryLimits(l.initialPages(), PAGES));
                    made.accept(m);
                    return m;
                })
                .addBuiltins(Builtins.builder("box").add(new HostFunction("ask", List.of(String.class), String.class,
                        a -> ask.apply((String) a.get(0)).toString())).build())
                .build();
    }

    /** Question and answer are JSON texts already: they pass as they are (the library's own codec needs Jackson). */
    private static final JsonCodec RAW = new JsonCodec() {
        @Override
        public String toJson(Object o, Class<?> type) {
            return String.valueOf(o);
        }

        @Override
        public List<Object> fromJsonArray(String json, List<Class<?>> types) {
            return types.isEmpty() ? List.of() : List.of(json);
        }
    };

    /** What the engine prints lies in Java's memory, outside the program's 32 MiB: the first 64 KiB are kept (an error's text). */
    private static final class Capped extends ByteArrayOutputStream {
        @Override
        public synchronized void write(byte[] b, int off, int len) {
            super.write(b, off, Math.min(len, Math.max(0, 65_536 - count)));
        }

        @Override
        public synchronized void write(int b) {
            if (count < 65_536) super.write(b);
        }
    }

    private static final String PRELUDE = "/almighty/program.js";
    /** Questions as a program's are, until a round of 1,500 takes less than 0.3 s, 10 s at most. */
    private static final String WARM = """
            __box.part('warm', () => undefined);
            for (const end = Date.now() + 10000; Date.now() < end;) {
              const from = Date.now();
              for (let i = 0; i < 500; i++) { const o = warm.it({ i, text: ['x'] }); warm.it(o, 'y'); emit({ i }); }
              if (Date.now() - from < 300) break;
            }
            """;

    private static String source(String resource) {
        try (InputStream in = Box.class.getResourceAsStream(resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
