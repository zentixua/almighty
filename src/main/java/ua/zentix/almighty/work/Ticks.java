package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The GM's share of each server tick: the tick budget ({@code work.ms_per_tick}, a quarter while the lag guard holds)
 * that queued world calls and jobs spend together, the queue of world calls from bridge threads ({@code GmServer.onMain}),
 * the pacing that waits out a call that ran past the tick length (BUG-329), the {@code lag} and {@code lag_guard} feed
 * events, and the jobs' clock. {@code GmServer} runs the tick's other work around it. Server thread, except
 * {@link #queue} and the jobs' clock.
 */
public final class Ticks {
    private static final Logger LOG = LogUtils.getLogger();

    private final GmServer gm;
    private final MinecraftServer server;
    private long lastTick;
    /** World calls from bridge threads, run at tick end under the GM budget ({@link #runWorldCalls}). */
    private final Queue<Runnable> worldCalls = new ConcurrentLinkedQueue<>();
    private final LagGuard lagGuard = new LagGuard();
    /** Ticks started per second of wall time: status {@code tps} and the lag guard read it (06.12 session, B3). */
    private final TickRate rate = new TickRate();
    /** A drain of world calls is queued with the server's task queue (runs between ticks). */
    private final java.util.concurrent.atomic.AtomicBoolean drainQueued = new java.util.concurrent.atomic.AtomicBoolean();
    /** World-call time spent since this tick started (server thread only). */
    private long usedThisTick;
    /** This tick's GM budget, ns ({@code work.ms_per_tick}, a quarter while the lag guard holds). */
    public long budgetNanos() {
        return budget();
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
    /**
     * Whether the server's measured tick time drives the lag guard: everywhere but a GameTest server. There ticks run
     * back to back with no tick length to keep, and a loaded CI machine read as lag would pause the rules and cut the
     * budget of every test running beside it (#682: a scope test's rule skipped its fires for 12 s on a slow runner).
     * The guard itself is tested by feeding readings ({@link #lagUpdate}, {@code GmCapsGameTests.lagGuardPausesGmRules}).
     */
    private final boolean measuredLag;

    public Ticks(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
        this.paced = server.isDedicatedServer() && !(server instanceof net.minecraft.gametest.framework.GameTestServer);
        this.measuredLag = !(server instanceof net.minecraft.gametest.framework.GameTestServer);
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

    /**
     * Tick end: the lag guard's reading, then world calls and jobs within one shared budget (the minimum while the lag
     * guard holds).
     */
    public void runGmWork(Jobs jobs) {
        // The measured rate too: time lost between ticks (main-thread tasks, chunk IO, other mods) is lag the average
        // tick time never shows (06.12 session, B3).
        if (measuredLag) {
            double mspt = rate.guardMspt(server.getAverageTickTimeNanos() / 1e6, server.tickRateManager().tickrate(), TickRate.SHORT_NANOS, System.nanoTime());
            lagUpdate(mspt, server.tickRateManager().millisecondsPerTick(), System.currentTimeMillis());
        }
        long budget = budget();
        runWorldCalls(Math.max(0, budget - usedThisTick), true);
        long jobsStart = System.nanoTime();
        jobs.tick(Math.max(0, budget - usedThisTick));
        // Jobs count too: calls answered between ticks get only what this tick left.
        usedThisTick += System.nanoTime() - jobsStart;
    }

    /**
     * The lag guard's reading (plan 4.11) at the end of a tick. On a change: a {@code lag_guard} event; while on, rules
     * made below the owner pause (F9), and the event names them with the live mobs the GM summoned, so the agent can
     * tell who to ask. Server thread.
     */
    public void lagUpdate(double mspt, double targetMspt, long now) {
        var defaults = ua.zentix.almighty.policy.Policy.Defaults.live();
        if (!lagGuard.update(mspt, targetMspt, now, defaults.lagMarginMs(), defaults.lagHoldSeconds() * 1000L)) return;
        JsonObject d = new JsonObject();
        // What the guard read: the average tick time, or the measured tick period while the server falls behind (B3).
        d.addProperty("tick_ms", Math.round(mspt * 100) / 100.0);
        guardChanged(d);
    }

    /**
     * A start after the server crashed or was killed ({@link LagGuard#crashedBefore}): the lag guard starts on, so a rule made
     * below the owner that brings back heavy work on {@code server/restart} (100 bots, mob waves) is paused instead of
     * stopping the server again, and GM work runs at its minimum until ticks stay healthy for {@code lag_hold_seconds}
     * (#654: no crash loop). Server thread.
     */
    public void afterCrash() {
        if (!lagGuard.trip()) return;
        JsonObject d = new JsonObject();
        d.addProperty("reason", "after_crash");
        guardChanged(d);
    }

    /** The guard changed: the {@code lag_guard} event (with {@code d}'s fields), paused rules, the log line. */
    private void guardChanged(JsonObject d) {
        var defaults = ua.zentix.almighty.policy.Policy.Defaults.live();
        d.addProperty("on", lagGuard.lagging());
        if (lagGuard.lagging() && defaults.lagPausesRules()) {
            JsonObject paused = gm.rules().pauseForLag();
            paused.entrySet().forEach(e -> d.add(e.getKey(), e.getValue()));
            long mobs = 0;
            for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                    if (e instanceof net.minecraft.world.entity.Mob && Mc.tags(e).stream().anyMatch(t -> t.startsWith("almighty.c"))) mobs++;
                }
            }
            d.addProperty("gm_mobs", mobs);
        }
        gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("lag_guard", d));
        LOG.info("Almighty: lag guard {} ({})", lagGuard.lagging()
                        ? "on: GM work at its minimum" + (defaults.lagPausesRules() ? ", rules made below the owner paused" : "") : "off",
                d.has("tick_ms") ? "tick " + d.get("tick_ms") + " ms, measured or average" : "the server crashed or was killed last time");
    }

    /** Ticks started per second over the last {@code window} nanoseconds (NaN before two ticks); any thread. */
    public double tps(long window) {
        return rate.tps(window, System.nanoTime());
    }

    /** Whether the lag guard holds GM work at its minimum. */
    public boolean lagging() {
        return lagGuard.lagging();
    }

    /** The GM budget per tick; a quarter of it while the lag guard holds, so builds and views slow down but go on. */
    private long budget() {
        return lagGuard.lagging() ? GmConfig.workNanosPerTick() / 4 : GmConfig.workNanosPerTick();
    }

    // ---- world calls ----

    /**
     * A world call from another thread: it runs between ticks while this tick's budget lasts, else at tick end. When
     * {@code stopped} (the server stopping meanwhile: the drain at stop may have missed it), it runs at once and fails fast.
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
     * Time used counts against this tick's GM budget.
     */
    private void runWorldCalls(long nanos, boolean atLeastOne) {
        if (worldCalls.isEmpty() || (!atLeastOne && nanos <= 0)) return;
        long start = System.nanoTime();
        if (paced && !pacer.ready(server.getTickCount())) return;
        long tick = server.tickRateManager().nanosecondsPerTick();
        Runnable call;
        while ((call = worldCalls.poll()) != null) {
            long t = System.nanoTime();
            call.run();
            long end = System.nanoTime();
            long wait = paced ? pacer.ran(t, end, tick, server.getTickCount()) : 0;
            if (end - t >= 1_000_000_000L) {
                LOG.info("Almighty: a call held the server thread {} ms; queued calls wait {} ticks so the server catches up",
                        (end - t) / 1_000_000L, wait);
            }
            if (end - start >= nanos || wait > 0) break;
        }
        usedThisTick += System.nanoTime() - start;
    }

    /** Between ticks: answer queued calls at once while this tick's budget lasts; the rest wait for tick end. */
    private void drainBetweenTicks() {
        drainQueued.set(false);
        runWorldCalls(budget() - usedThisTick, false);
    }
}
