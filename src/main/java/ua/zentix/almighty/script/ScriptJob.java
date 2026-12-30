package ua.zentix.almighty.script;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.stream.Words;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A {@code script} call as a job (P2, 06.12 review): the script runs on its own thread ({@link ScriptWorkers}), and this
 * job is its handle on the server thread. It waits for a free slot, shows progress ({@code calls}, {@code output} so
 * far) in {@code job}, holds its change open while the script runs (so the calls the script makes join it and one
 * undo reverts them all), and ends with the script's result. Cancel, a scope stop and its {@code timeout_s} stop the
 * script; a pause holds it before its next call. The server thread never runs the script's own code, so the world
 * never waits for it; only its calls and {@code gm.sync} blocks run there, each within the tick budget or its cap.
 */
public final class ScriptJob extends Job {
    private static final Logger LOG = LogUtils.getLogger();

    private final GmServer gm;
    private final Scripts.Compiled compiled;
    private final Map<String, Object> vars;
    /** Who the script's calls run as: the {@code script} call's caller, or the owner for an approved script. */
    private final Caller calls;
    private final long timeoutNanos;
    private final Scripts.Output output = new Scripts.Output();
    final ScriptCalls api;

    /** Its thread once started (server thread writes it; {@link ScriptWorkers#start}). */
    volatile ScriptWorkers.Worker worker;
    private volatile long started;
    private volatile Scripts.Result result;
    private volatile JsonElement value;
    private volatile boolean held;
    /** Since when it is held, and how long it was held before (server thread). */
    private long heldSince;
    private long heldTotal;
    private volatile boolean timedOut;
    private final AtomicLong count = new AtomicLong();
    /** The longest {@code gm.sync} block, ns (server thread). */
    private long syncMaxNanos;
    /** The script's own hold on its change, released once when its thread ends or is abandoned. */
    private Journal.Change change;
    private final AtomicBoolean changeReleased = new AtomicBoolean();

    /**
     * {@code owner}: whether {@code gm.sync} may now touch game objects; {@code syncMs}: the cap of each sync block;
     * {@code timeoutSeconds}: a stop after this long (0: none).
     */
    public ScriptJob(GmServer gm, Scripts.Compiled compiled, Map<String, Object> vars, Caller calls, java.util.function.BooleanSupplier owner, long syncMs, int timeoutSeconds) {
        super("script");
        this.gm = gm;
        this.compiled = compiled;
        this.vars = vars;
        this.calls = calls;
        this.timeoutNanos = timeoutSeconds * 1_000_000_000L;
        this.api = new ScriptCalls(gm, calls, this, owner, syncMs, data -> {
            JsonObject d = new JsonObject();
            d.addProperty("script", true);
            d.addProperty("job", id());
            d.add("data", data);
            Words.unknown(d, "data");
            // A script reads what anybody wrote: bound by its caller, as whatever the call says, and by an unknown author.
            java.util.List<Gate.Actor> by = new java.util.ArrayList<>(gm.actors(calls));
            by.add(Gate.Actor.FLOOR);
            Words.by(d, by);
            gm.streams().append("game/emit", ua.zentix.almighty.stream.Streams.Source.of(calls), GmServer.typed("emit", d));
        });
    }

    @Override
    public boolean effects() {
        // Its calls change the world: a pause of its agent or scope holds it (held), and it continues the call's change.
        return true;
    }

    /** Its work runs on its own thread: here it only looks for a free slot and for the script's end. */
    @Override
    protected boolean working() {
        return false;
    }

    @Override
    protected void step(Budget budget) {
        if (worker == null) {
            // Its change: the calls the script makes join it ({@code Dispatch.Around}), held open while its thread lives.
            Journal.Change c = Journal.current();
            if (c != null) {
                c.joinsCalls = true;
                change = c.retain();
            }
            if (!gm.scriptWorkers().start(this, this::body)) {
                // Every slot taken: wait (WAITING) and try again next tick.
                if (change != null) change.release();
                change = null;
                return;
            }
            started = System.nanoTime();
            running();
            return;
        }
        Scripts.Result r = result;
        if (r != null) {
            // Its change closes before the job answers, so an undo right after the result is never refused as running.
            releaseChange();
            if (timedOut) fail("Script ran past its timeout_s of " + timeoutNanos / 1_000_000_000L + " s and was stopped; what it did up to then stays");
            else if (r.ok()) finish();
            else if (r.brief() == null) fail(r.message());
            else fail(r.brief(), r.message());
            return;
        }
        if (worker.abandoned) {
            // Stopped by its timeout and stuck in a Java call past ABANDON_MS: the job ends; the thread keeps its slot.
            releaseChange();
            fail("Script ran past its timeout_s of " + timeoutNanos / 1_000_000_000L + " s and did not stop: its thread is stuck in a"
                    + " Java call and was given up (it keeps a script slot until that call returns); what it did up to then stays");
            return;
        }
        long now = System.nanoTime();
        if (timeoutNanos > 0 && !timedOut && now - started - heldNanos(now) > timeoutNanos) {
            timedOut = true;
            stopWorker();
        }
    }

    /** The script's own thread: run it as its caller, recording into its change; then close its classes. */
    private void body() {
        try {
            Scripts.Result r = Dispatch.as(calls, () -> Journal.with(change, () -> {
                Map<String, Object> all = new java.util.HashMap<>(vars);
                all.put("gm", api);
                return Scripts.run(compiled, all, 0, output);
            }));
            try {
                value = r.ok() ? Json.from(r.value()) : null;
            } catch (RuntimeException e) {
                r = new Scripts.Result(null, e, "its value cannot be read as data: " + e, 0, r.output(), r.nanos(), false);
            }
            result = r;
        } catch (RuntimeException | Error e) {
            result = new Scripts.Result(null, e, e.toString(), 0, output.toString(), 0, false);
            if (e instanceof VirtualMachineError v && !(v instanceof StackOverflowError)) throw e;
        } finally {
            compiled.close();
            gm.server().execute(this::releaseChange);
        }
    }

    /** Release the script's own hold on its change, once (server thread). */
    private void releaseChange() {
        if (change != null && changeReleased.compareAndSet(false, true)) change.release();
    }

    private void stopWorker() {
        ScriptWorkers.Worker w = worker;
        if (w != null) w.workers.stop(w);
    }

    @Override
    protected void held(boolean held) {
        long now = System.nanoTime();
        if (held && !this.held) heldSince = now;
        if (!held && this.held) heldTotal += now - heldSince;
        this.held = held;
    }

    /** Time spent paused so far (its timeout_s counts only running time). Server thread. */
    private long heldNanos(long now) {
        return heldTotal + (held ? now - heldSince : 0);
    }

    /**
     * Before each call and after a sleep (the script's thread): a stopped script ends here; a held one (a pause of its
     * agent or scope) waits until it is resumed.
     */
    void ready() {
        ScriptWorkers.Worker w = worker;
        while (true) {
            if (w != null && w.stopped) throw new ScriptCalls.Stopped();
            if (!held) return;
            try {
                ScriptWorkers.idle(() -> {
                    Thread.sleep(50);
                    return null;
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ScriptCalls.Stopped();
            }
        }
    }

    void called() {
        count.incrementAndGet();
    }

    /**
     * A {@code gm.sync} block took {@code nanos} on the server thread. Past its cap by more than 50 ms it held the tick
     * in a Java call the deadline cannot stop (06.12 session B2): said on the {@code server} stream, naming who ran it.
     */
    void synced(long nanos) {
        syncMaxNanos = Math.max(syncMaxNanos, nanos);
        long ms = Math.round(nanos / 1e6);
        if (ms <= compiled.timeoutMs() + 50) return;
        LOG.warn("Almighty: a gm.sync block of script job {} held the server thread {} ms against its {} ms cap", id(), ms, compiled.timeoutMs());
        JsonObject d = new JsonObject();
        d.addProperty("ms", ms);
        d.addProperty("cap_ms", compiled.timeoutMs());
        d.addProperty("job", id());
        d.addProperty("by", calls.mind() != null ? "mind:" + calls.mind() : agent());
        gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("script_overrun", d));
    }

    /** Its thread did not stop in time ({@link ScriptWorkers#tick}): its change closes now. Server thread. */
    void abandoned() {
        releaseChange();
    }

    @Override
    protected void release() {
        // Any end: a cancel or scope stop tells a still-running script to stop (it ends at its next check or call).
        if (worker == null) compiled.close();
        else if (result == null) stopWorker();
    }

    /** What it returned and printed: whatever it read. */
    @Override
    protected java.util.List<String> quotes() {
        return java.util.List.of("value", "output");
    }

    @Override
    protected void details(JsonObject out) {
        Scripts.Result r = result;
        out.addProperty("calls", count.get());
        if (r != null) {
            out.addProperty("ok", r.ok() && !timedOut);
            if (r.ok() && value != null) out.add("value", value);
            if (r.line() > 0) out.addProperty("line", r.line());
            if (!r.output().isEmpty()) out.addProperty("output", r.output());
            out.addProperty("ms", Math.round(r.nanos() / 1e4) / 100.0);
        } else {
            String text = output.toString();
            if (!text.isEmpty()) out.addProperty("output", text);
            if (worker != null) out.addProperty("ms", Math.round((System.nanoTime() - started) / 1e4) / 100.0);
            ScriptWorkers.Worker w = worker;
            if (w != null && w.abandoned) out.addProperty("abandoned", "its thread did not stop and was given up; it keeps a script slot until its Java call returns");
            if (worker == null && !state().finished()) out.addProperty("waiting", "every script slot (scripts.threads) is taken by a script that computes");
        }
        if (syncMaxNanos > 0) out.addProperty("sync_ms_max", Math.round(syncMaxNanos / 1e4) / 100.0);
        Journal.Change c = change;
        // The most its calls held the server thread in one tick: the GM budget bounds it (sync blocks aside).
        if (c != null && c.busiestTickNanos() > 0) out.addProperty("tick_ms_max", Math.round(c.busiestTickNanos() / 1e4) / 100.0);
        if (c != null && c.longestCallNanos() > 0) out.addProperty("call_ms_max", Math.round(c.longestCallNanos() / 1e4) / 100.0);
        if (c != null && c.heldOff() != null) {
            // G13: a command inside another request's hold did not run: said busy, naming the holder.
            out.addProperty("busy", c.heldOff() + ". Tell your player whose work is there and choose another place, or ask"
                    + " again after it is free; what the script did elsewhere stays (undo {change: " + c.id + "}).");
        }
    }
}
