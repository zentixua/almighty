package ua.zentix.almighty.script;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The threads GM scripts run on, off the server thread. Prior art: CC:Tweaked's computer threads
 * ({@code computer_threads}) and its {@code TimeoutState} monitor. A script never runs on the server thread, so a long
 * or stuck script never freezes the world; it reaches the world only through bridge methods ({@link ScriptCalls}),
 * which run on the server thread inside the per-tick budget.
 *
 * <p>Each script gets its own thread. {@code scripts.threads} bounds how many <i>compute</i> when another wants to start:
 * a script in {@code gm.sleep}, waiting for a call's answer or held by a pause ({@link Worker#idle}) takes no slot, as a
 * CC:Tweaked computer that yields holds no thread. Once started a script never waits for a slot again, so a game loop
 * beside two long computations keeps its pace and nothing can deadlock or need a slot to end; the price is that more
 * may compute for a moment when several wake together, which the machine's cores share. How many may exist is bounded
 * by the job limits ({@code Jobs.admit}) and {@code live_scripts}. The JVM cannot kill a thread
 * ({@code Thread.stop} throws since JDK 20): a stop sets the script's flag (Groovy code checks it at every loop,
 * method and closure) and interrupts the thread (waits and sleeps end). A thread still running {@value #ABANDON_MS} ms
 * after its stop (CC:Tweaked: a soft abort at 7 s, a hard one 1.5 s later) is stuck in a Java call: it is abandoned,
 * said on the {@code server} stream once, and keeps its slot until it ends, so a stuck script costs one slot, never the
 * server. Server thread except {@link #slots}.
 */
public final class ScriptWorkers {
    private static final Logger LOG = LogUtils.getLogger();
    /** After a stop, how long a thread may take to notice it before it is abandoned (CC:Tweaked: 7 s + 1.5 s). */
    public static final long ABANDON_MS = 8_500;

    /** A script's thread: the flag its Groovy code checks ({@link Scripts#expired}). */
    static final class Worker extends Thread {
        volatile boolean stopped;
        volatile long stoppedAt;
        boolean abandoned;
        /** It waits (its own thread sets it, {@link ScriptWorkers#idle}): it takes no slot. */
        private volatile boolean idle;
        final ScriptJob job;
        ScriptWorkers workers;

        Worker(ScriptJob job, Runnable body) {
            super(body, "Almighty script #" + job.id());
            this.job = job;
            setDaemon(true);
        }
    }

    private final List<Worker> live = new ArrayList<>();
    private final java.util.function.IntSupplier slots;
    private final Consumer<JsonObject> abandoned;
    private final java.util.function.LongSupplier clock;

    /**
     * {@code slots}: how many scripts may compute when another starts (the owner's {@code scripts.threads}); {@code abandoned}
     * hears a thread given up after a stop (the {@code server} stream's {@code script_abandoned}).
     */
    public ScriptWorkers(java.util.function.IntSupplier slots, Consumer<JsonObject> abandoned) {
        this(slots, abandoned, System::nanoTime);
    }

    /** As above, with the clock the abandonment reads (a test's). */
    ScriptWorkers(java.util.function.IntSupplier slots, Consumer<JsonObject> abandoned, java.util.function.LongSupplier clock) {
        this.slots = slots;
        this.abandoned = abandoned;
        this.clock = clock;
    }

    /** Whether a script may start now. */
    synchronized boolean free() {
        live.removeIf(w -> !w.isAlive());
        return live.stream().filter(w -> !w.idle).count() < Math.max(1, slots.getAsInt());
    }

    /** Start {@code job}'s thread when a slot is free; false: every slot is taken (the job waits). Server thread. */
    synchronized boolean start(ScriptJob job, Runnable body) {
        if (!free()) return false;
        Worker w = new Worker(job, body);
        w.workers = this;
        live.add(w);
        job.worker = w;
        w.start();
        return true;
    }

    /** What a script's thread waits in: a sleep, a call's answer. */
    interface Wait<T, E extends Exception> {
        T get() throws InterruptedException, E;
    }

    /** Wait on the script's own thread without taking a slot meanwhile. */
    static <T, E extends Exception> T idle(Wait<T, E> wait) throws InterruptedException, E {
        Worker w = Thread.currentThread() instanceof Worker own ? own : null;
        if (w != null) w.idle = true;
        try {
            return wait.get();
        } finally {
            if (w != null) w.idle = false;
        }
    }

    /** Ask a script's thread to stop: its flag, then an interrupt (a sleep or a wait for a call ends). */
    void stop(Worker w) {
        if (w == null || w.stopped) return;
        w.stoppedAt = clock.getAsLong();
        w.stopped = true;
        w.interrupt();
    }

    /** Each tick: give up threads still running {@value #ABANDON_MS} ms after their stop (said once). Server thread. */
    public synchronized void tick() {
        long now = clock.getAsLong();
        for (var it = live.iterator(); it.hasNext(); ) {
            Worker w = it.next();
            if (!w.isAlive()) {
                it.remove();
                continue;
            }
            if (!w.stopped || w.abandoned || now - w.stoppedAt < ABANDON_MS * 1_000_000L) continue;
            w.abandoned = true;
            w.interrupt();
            w.job.abandoned();
            JsonObject d = new JsonObject();
            d.addProperty("job", w.job.id());
            d.addProperty("by", w.job.agent());
            StackTraceElement[] at = w.getStackTrace();
            if (at.length > 0) d.addProperty("in", at[0].toString());
            LOG.warn("Almighty: script job {} did not stop {} ms after it was told to; its thread is abandoned in {} and keeps a"
                    + " slot until it ends", w.job.id(), ABANDON_MS, at.length > 0 ? at[0] : "?");
            abandoned.accept(d);
        }
    }

    /** Threads alive now, waiting and abandoned ones included. */
    public synchronized int alive() {
        live.removeIf(w -> !w.isAlive());
        return live.size();
    }

    /** Server stop: tell every script to stop; daemon threads never hold the JVM. */
    public synchronized void stopAll() {
        for (Worker w : List.copyOf(live)) stop(w);
    }
}
