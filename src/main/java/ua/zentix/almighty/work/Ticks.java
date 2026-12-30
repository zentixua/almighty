package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The GM's share of the server thread: the tick budget ({@code work.ms_per_tick}) that queued world calls and jobs spend
 * together however busy the server is, the time the server would otherwise sleep ({@link #idle}), the queue of world
 * calls from bridge threads ({@code GmServer.onMain}), the pacing that waits out a call that ran past the tick length
 * (BUG-329), the {@code lag} feed event, the measured tick rate (status {@code tps}) and the jobs' clock. Nothing here
 * reacts to lag: the budget is fixed, and idle time is only what the tick schedule leaves (Artem, 07.12 and 20.12.2026:
 * an automatic slow-down or pause on lag is abusable, a laggy server switching Almighty off). {@code GmServer} runs the tick's other work
 * around it. Server thread, except {@link #queue} and the jobs' clock.
 */
public final class Ticks {
    private static final Logger LOG = LogUtils.getLogger();

    private final GmServer gm;
    private final MinecraftServer server;
    private long lastTick;
    /** World calls from bridge threads, run at tick end under the GM budget ({@link #runWorldCalls}). */
    private final Queue<Runnable> worldCalls = new ConcurrentLinkedQueue<>();
    /** Ticks started per second of wall time: status {@code tps} reads it (06.12 session, B3). */
    private final TickRate rate = new TickRate();
    /** A drain of world calls is queued with the server's task queue (runs between ticks). */
    private final java.util.concurrent.atomic.AtomicBoolean drainQueued = new java.util.concurrent.atomic.AtomicBoolean();
    /** World-call time spent since this tick started (server thread only). */
    private long usedThisTick;
    /** The GM's own count of ticks: the server's, and those an empty 26.x server passes over once it paused itself ({@link #passed}). */
    private volatile int count;
    /** When the next server tick was due as the GM last worked at a tick's end: another time means that a tick passed without one. */
    private long nextTickAt;
    /** From a tick's start to the GM's work at its end: a server that waits then (a reload) has no idle time. */
    private boolean ticking = true;
    /** World calls or jobs run in idle time now: a call that itself waits for the server never starts others. */
    private boolean idling;
    /** The longest one turn in idle time takes: the server looks at its own tasks (packets, chunks) between turns. */
    private static final long SLICE = 2_000_000L;
    /** Left free before the next tick is due, so that the last turn never makes it late. */
    private static final long MARGIN = 2_000_000L;
    /** This tick's GM budget, ns ({@code work.ms_per_tick}). */
    public long budgetNanos() {
        return GmConfig.workNanosPerTick();
    }
    /** Server thread: waits out a world call that ran past the tick length (BUG-329). */
    private final Pacer pacer = new Pacer();
    /**
     * Whether queued calls are paced: only where vanilla's watchdog runs, a dedicated server (Fabric's GameTest server
     * reports itself dedicated, so it is named). GameTest and single-player have no watchdog, and on 26.x GameTests run
     * side by side: the server's own heavy ticks would hold the queue far past a test's timeout (BUG-329's CI run).
     */
    private final boolean paced;
    /** When this tick started (server thread): the server's own work in it ends where ours begins. */
    private long tickStartNanos;

    public Ticks(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
        this.paced = server.isDedicatedServer() && !(server instanceof net.minecraft.gametest.framework.GameTestServer);
    }

    // ---- the jobs' clock ----

    /**
     * The jobs' clock: real time plus an offset that only grows, so it never runs backwards. While a GameTest holds
     * the test clock ({@link #testClock}), each reading also adds 1 ms to the offset: GameTest ticks run without
     * pauses, so a job slices by readings, a few portions per tick, whatever the machine's speed. A hold ends when its
     * test releases it or at its end tick, so a failed test (whose cleanup never runs) cannot leave every later
     * test's jobs crawling, and concurrent tests never restore each other's clock (26.x runs batches side by side).
     */
    public static long jobNanos() {
        long now = System.nanoTime();
        if (TEST_HOLDS.isEmpty()) return now + TEST_OFFSET.get();
        int tick = testTick;
        TEST_HOLDS.values().removeIf(until -> until < tick);
        return now + (TEST_HOLDS.isEmpty() ? TEST_OFFSET.get() : TEST_OFFSET.addAndGet(1_000_000L));
    }

    private static final java.util.concurrent.atomic.AtomicLong TEST_OFFSET = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Map<Object, Integer> TEST_HOLDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile int testTick;

    /** GameTest: hold the 1 ms-per-reading job clock for at most {@code ticks} ticks; release it with the token. */
    public static Object testClock(int ticks) {
        Object token = new Object();
        TEST_HOLDS.put(token, testTick + ticks);
        return token;
    }

    public static void releaseTestClock(Object token) {
        TEST_HOLDS.remove(token);
    }

    /** Whether any test holds the clock now (expired holds dropped). */
    public static boolean testClockHeld() {
        int tick = testTick;
        TEST_HOLDS.values().removeIf(until -> until < tick);
        return !TEST_HOLDS.isEmpty();
    }

    /** Whether this hold is still live. */
    public static boolean testClockHeldBy(Object token) {
        testClockHeld();
        return TEST_HOLDS.containsKey(token);
    }

    // ---- the tick ----

    /** Tick start: a pause longer than {@code lag_ms} since the previous tick emits a {@code lag} event. */
    public void start() {
        count++;
        ticking = true;
        usedThisTick = 0;
        tickStartNanos = System.nanoTime();
        testTick = server.getTickCount();
        long now = System.nanoTime();
        rate.started(now);
        if (lastTick != 0) {
            long ms = (now - lastTick) / 1_000_000L;
            if (ms > GmConfig.LAG_MS.get()) {
                JsonObject d = new JsonObject();
                d.addProperty("ms", ms);
                gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("lag", d));
            }
        }
        lastTick = now;
    }

    /**
     * Tick end, first: the server's own work in this tick is done. One long tick (an autosave, a GC pause) counts as at
     * most two tick lengths: it never stretches the next wait.
     */
    public void serverWorkEnded() {
        if (tickStartNanos != 0) pacer.own(Math.min(System.nanoTime() - tickStartNanos, 2 * server.tickRateManager().nanosecondsPerTick()));
    }

    /** Tick end: world calls and jobs within one shared budget. */
    public void runGmWork(Jobs jobs) {
        long budget = budgetNanos();
        nextTickAt = server.getNextTickTime();
        runWorldCalls(Math.max(0, budget - usedThisTick), true);
        long jobsStart = System.nanoTime();
        jobs.tick(Math.max(0, budget - usedThisTick));
        // Jobs count too: calls answered between ticks get only what this tick left.
        usedThisTick += System.nanoTime() - jobsStart;
        ticking = false;
    }

    /** Ticks so far, those a paused server passed over included: what waits, leases and settles are counted in. Any thread. */
    public int count() {
        return count;
    }

    /**
     * The server has nothing to do before its next tick and is about to sleep ({@code mixin/MinecraftServerMixin}): queued
     * world calls, then jobs that have work, take one turn instead, never into the time of the next tick. True: something
     * was done, so the server looks at its own tasks again and asks once more; false: let it sleep.
     */
    public boolean idle(Jobs jobs) {
        // A single-player game its player paused stands still, the GM's work with it.
        if (idling || server.isPaused()) return false;
        idling = true;
        try {
            if (server.getNextTickTime() != nextTickAt) {
                passed();
                return true;
            }
            long start = System.nanoTime(), left = Math.min(SLICE, nextTickAt - MARGIN - start);
            if (left <= 0) return false;
            boolean called = runWorldCalls(left, false);
            left -= System.nanoTime() - start;
            if (left <= 0 || !jobs.work(left)) return called;
            // The next tick may save the chunks: what was written there is in the journal's files first.
            gm.journal().flushRecords();
            return true;
        } finally {
            idling = false;
        }
    }

    /** Whether the server is in a tick, not between two. Server thread. */
    public boolean ticking() {
        return ticking;
    }

    /** Whether the GM works in the server's idle time now: that takes nothing from a tick. Server thread. */
    public boolean idling() {
        return idling;
    }

    /** The server went round without a tick (an empty 26.x server): the GM's own tick runs here, so calls and jobs go on. */
    private void passed() {
        count++;
        usedThisTick = 0;
        // A pause is no lag.
        lastTick = System.nanoTime();
        gm.passedTick();
    }

    /** Ticks started per second over the last {@code window} nanoseconds (NaN before two ticks); any thread. */
    public double tps(long window) {
        return rate.tps(window, System.nanoTime());
    }

    // ---- world calls ----

    /**
     * A world call from another thread: it runs between ticks while this tick's budget lasts or the server is idle, else
     * at tick end. When {@code stopped} (the server stopping meanwhile: the drain at stop may have missed it), it runs at once and fails fast.
     */
    public void queue(Runnable call, java.util.function.BooleanSupplier stopped) {
        worldCalls.add(call);
        if (stopped.getAsBoolean()) {
            runQueued();
        } else if (drainQueued.compareAndSet(false, true)) {
            server.execute(this::drainBetweenTicks);
        }
    }

    /** Run every queued world call now (server stop). */
    public void runQueued() {
        for (Runnable call; (call = worldCalls.poll()) != null; ) call.run();
    }

    /**
     * Run queued world calls while {@code nanos} last; {@code atLeastOne} at tick end, so the queue always progresses,
     * except while it waits out a call that ran past the tick length ({@link Pacer}: the server catches up meanwhile,
     * so back-to-back heavy calls cannot push it behind its tick schedule until vanilla's watchdog stops it, BUG-329).
     * Time used counts against this tick's GM budget. True: at least one ran.
     */
    private boolean runWorldCalls(long nanos, boolean atLeastOne) {
        if (worldCalls.isEmpty() || (!atLeastOne && nanos <= 0)) return false;
        long start = System.nanoTime();
        if (paced && !pacer.ready(count)) return false;
        long tick = server.tickRateManager().nanosecondsPerTick();
        Runnable call;
        while ((call = worldCalls.poll()) != null) {
            long t = System.nanoTime();
            call.run();
            long end = System.nanoTime();
            long wait = paced ? pacer.ran(t, end, tick, count) : 0;
            if (end - t >= 1_000_000_000L) {
                LOG.info("Almighty: a call held the server thread {} ms; queued calls wait {} ticks so the server catches up",
                        (end - t) / 1_000_000L, wait);
            }
            if (end - start >= nanos || wait > 0) break;
        }
        // Between ticks the next one may save the chunks: what the calls wrote there is in the journal's files first.
        if (!atLeastOne) gm.journal().flushRecords();
        usedThisTick += System.nanoTime() - start;
        return true;
    }

    /** Between ticks: answer queued calls at once while this tick's budget lasts; the rest wait for tick end. */
    private void drainBetweenTicks() {
        drainQueued.set(false);
        runWorldCalls(budgetNanos() - usedThisTick, false);
    }
}
