package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * A GM job (build, undo, snapshot): steps on the server thread within the tick budget and, between ticks, in the time the
 * server would sleep ({@link Jobs}), so it may step many times in one tick; each work unit is bounded (tens of positions).
 * Completion uses {@link #done()}: the bridge waits for it, and the feed receives a {@code job} event (a view or a search
 * only when no call waited for it: {@link #announce}).
 */
public abstract class Job {
    private static final Logger LOG = LogUtils.getLogger();

    public enum State {
        /** Waiting for its chunks to load. */
        WAITING,
        RUNNING,
        DONE,
        FAILED,
        CANCELLED;

        public boolean finished() {
            return this == DONE || this == FAILED || this == CANCELLED;
        }

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final String kind;
    private final CompletableFuture<JsonObject> done = new CompletableFuture<>();
    private long id;
    private State state = State.WAITING;
    private String error;

    private String agent = "internal";
    /** The change its writes belong to (the call's), or null. */
    ua.zentix.almighty.audit.Journal.Change change;
    /** The id of that change, kept after the job ends: {@code undo {change}} reverts it (the one undo); 0: none. */
    long changeId;

    /** The change of the call or rule fire that started it, whether or not it writes into it, while it is in the queue; null: none. */
    ua.zentix.almighty.audit.Journal.Change call;
    /** A running script's call started it: its script asked for it, not the call the change is of. */
    boolean scripted;

    public long changeId() {
        return changeId;
    }
    /** Why its change is not fully undoable, kept once the change is released ({@code truncated}, {@code failed}). */
    String partial;
    private java.util.UUID requester;
    /** Whose share of its agent's jobs it counts in ({@code Caller.share}). */
    private String share = "";
    /** The scope it joined ({@code scope/Scopes}): its call's, or its rule's; null when submitted outside any. */
    String scope;

    /** The scope the job joined, or null. */
    public String scope() {
        return scope;
    }

    protected Job(String kind) {
        this.kind = kind;
    }

    void assign(long id, String agent, java.util.UUID requester, String share) {
        this.id = id;
        this.agent = agent;
        this.requester = requester;
        this.share = share;
        submitted();
    }

    /**
     * The right its requester must keep while it runs: re-checked about once a second and at every policy
     * or role change ({@link Jobs}); while they lack it the job is held in place. Null: nothing is re-checked (views,
     * area preparation, undo of what was recorded).
     */
    public ua.zentix.almighty.policy.Node needs() {
        return null;
    }

    /** Where it acts, for that re-check (a zone's grant or deny decides there); null: anywhere. */
    public ua.zentix.almighty.policy.rights.RightsTable.Place place() {
        return null;
    }

    /** The admin whose approval let its call run (an ask_admin answer): re-checked instead of the requester. */
    java.util.UUID approvedBy;

    /** The other agents whose words its call was on, each of which bounds it. */
    java.util.Set<String> via = java.util.Set.of();

    /** Whose rights it is re-checked by: the admin's who approved it, else its requester's. */
    public ua.zentix.almighty.policy.Doer doer() {
        String mind = ua.zentix.almighty.scope.ScopePaths.mind(scope);
        return approvedBy != null ? new ua.zentix.almighty.policy.Doer(agent, approvedBy, mind, java.util.Set.of()) : new ua.zentix.almighty.policy.Doer(agent, requester, mind, via);
    }

    /** Why it is held, or null. */
    public String heldFor() {
        return heldFor;
    }

    public java.util.UUID approvedBy() {
        return approvedBy;
    }

    /** Why it is held (its requester lost what it needs), or null; when its rights were last asked (Jobs' tick, the policy's change count). */
    String heldFor;
    /**
     * Whether it is re-checked: it held what it {@link #needs} when submitted. A build the gate admitted another way (a
     * profile deciding by effect, a consent, a zone grant the node check does not see) is not: only a loss is held.
     */
    boolean watched;
    long checkedTick = Long.MIN_VALUE, checkedChanges = -1;

    /**
     * Adopted ({@code /gm adopt}): it acts for {@code requester} on their own rights from now on (an admin's approval
     * no longer stands in for them); asked again at the next tick.
     */
    void adopt(java.util.UUID requester, java.util.UUID approvedBy) {
        this.requester = requester;
        this.approvedBy = approvedBy;
        this.via = java.util.Set.of();
        this.watched = true;
        this.checkedChanges = -1;
    }

    /** Whether the job changes the world (builds, undos): only such jobs freeze while their agent is paused. */
    public boolean effects() {
        return false;
    }

    /** The player whose request started the job (its ticket); null when the agent acted on its own. */
    public java.util.UUID requester() {
        return requester;
    }

    /** The agent whose call submitted the job ({@code internal} for scripts, rules and tests). */
    public String agent() {
        return agent;
    }

    /** Whose share of its agent's jobs it counts in ({@code Caller.share}). */
    String share() {
        return share;
    }

    /**
     * Told each tick whether the job is held by a pause (its agent's or its scope's) instead of stepping: a job whose
     * work runs elsewhere (a script's worker thread) waits on it. Server thread.
     */
    protected void held(boolean held) {}

    /** The job has received an id and entered the queue (server thread). */
    protected void submitted() {}

    public long id() {
        return id;
    }

    public String kind() {
        return kind;
    }

    public State state() {
        return state;
    }

    /** Future with the job description on completion (successful or otherwise). */
    public CompletableFuture<JsonObject> done() {
        return done;
    }

    /** Server ticks it has lived through; those it was held do not count. */
    private long ticks;

    final void ticked() {
        ticks++;
    }

    /** Server ticks it has lived through, not counting those it was held: what a wait is limited by. Steps are no measure of time. */
    protected final long ticks() {
        return ticks;
    }

    /**
     * A wait for chunks, which load by the clock while ticks may race (/tick sprint, a test server) or crawl: it has been
     * long enough only by both. Begins when made.
     */
    protected final class ChunkWait {
        /** Two minutes at the game's own pace. */
        public static final long TICKS = 2400;
        private final long tick = ticks, nanos = System.nanoTime();

        public ChunkWait() {}

        public boolean over() {
            return ticks - tick > TICKS && System.nanoTime() - nanos > TICKS * 50_000_000L;
        }
    }

    /**
     * Whether a step now has work to do. False: it can only look whether what it waits for has come (its chunks, a
     * script's end), so it steps once every tick, whatever the budget, and in between only when {@link #due} ({@link Jobs}). Asked often:
     * cheap, and without effects.
     */
    protected boolean working() {
        return true;
    }

    /**
     * Of a job that only looks ({@link #working} false): whether what it waits for has come, so its next step need not wait
     * for the tick's end. After that step it is due no more: it is asked again at once.
     */
    protected boolean due() {
        return false;
    }

    /** Work while time remains (at least one work unit). State changes use {@link #running}, {@link #finish}, {@link #fail}. */
    protected abstract void step(Budget budget);

    /** Release resources held by the job (chunk tickets); called once on any completion. */
    protected abstract void release();

    /** Description details: progress and result. */
    protected abstract void details(JsonObject out);

    /**
     * A result delivered only to the waiting call, not to the job list or feed (snapshot image): called once
     * on completion; the job can discard it immediately.
     */
    protected void payload(JsonObject out) {}

    /** What it answered is told no more, only how it ended. */
    protected final void withoutPayload() {
        if (done.isDone()) done.obtrudeValue(describe());
    }

    /** Whether its {@link #payload} was decided for its starter place by place (claims, zones): then it is theirs and the owner's alone. */
    public boolean payloadOwn() {
        return false;
    }

    /** The right a call other than its starter's needs to be answered its {@link #payload}; null: anyone's may. */
    public ua.zentix.almighty.policy.Node payloadNeeds() {
        return null;
    }

    /** How much the job retains in memory after completion (a view's image, in pixels); 0 means none. */
    public long retained() {
        return 0;
    }

    /**
     * How far the job is, from 0 to 1 (positions done of its total, for a player's progress bar); negative when the
     * job does not count its progress. Server thread.
     */
    public double progress() {
        return -1;
    }

    /** Whether to announce job completion in the feed (a {@code job} event). */
    public boolean announce() {
        return true;
    }

    /** Discard what it retains after completion (old images when space runs out). */
    public void dropRetained() {}

    /** Calls waiting on this job now ({@code GmServer.await}); at its end, whether none was. */
    private final java.util.concurrent.atomic.AtomicInteger waiting = new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean unwatched;

    /** A call waits on this job until {@code until} completes (its answer, or its wait running out). */
    public void awaited(java.util.concurrent.CompletableFuture<?> until) {
        waiting.incrementAndGet();
        until.whenComplete((v, e) -> waiting.decrementAndGet());
    }

    /** Whether no call was waiting when it ended (its end then reached nobody). */
    public boolean unwatched() {
        return unwatched;
    }

    protected final void running() {
        if (state == State.WAITING) state = State.RUNNING;
    }

    protected final void finish() {
        end(State.DONE, null);
    }

    protected final void fail(String message) {
        end(State.FAILED, message);
    }

    /** As {@link #fail(String)} with a message that may quote anybody (an exception's text); {@code brief} says as much without it. */
    protected final void fail(String brief, String message) {
        this.brief = brief;
        fail(message);
    }

    /** Why it failed without what {@link #error} may quote, or null when that quotes nobody. */
    private String brief;

    /** The fields of its {@link #details} that may hold somebody's words: a command and what it printed, what a script read. */
    protected java.util.List<String> quotes() {
        return java.util.List.of();
    }

    /** {@code told}, its {@link #describe} or its answer, as one it was not made for reads it: how it goes and ended, not what it read or printed. */
    public final JsonObject forOthers(JsonObject told) {
        JsonObject out = told.deepCopy();
        quotes().forEach(out::remove);
        if (brief != null) out.addProperty("error", brief);
        return out;
    }

    /** Its end as an event: {@link #describe}, saying which of it may be somebody's words ({@code stream/Words}) and who may read those. */
    final JsonObject ending() {
        JsonObject out = describe();
        java.util.List<String> quoted = new java.util.ArrayList<>(quotes());
        if (brief != null) {
            out.addProperty("reason", brief);
            quoted.add("error");
        }
        quoted.removeIf(f -> !out.has(f));
        return quoted.isEmpty() ? out : ua.zentix.almighty.stream.Words.readBy(ua.zentix.almighty.stream.Words.unknown(out, quoted.toArray(String[]::new)), requester);
    }

    final void cancel() {
        end(State.CANCELLED, null);
    }

    final void run(Budget budget) {
        try {
            step(budget);
        } catch (Throwable e) {
            // Never into the tick loop (GmServer.onMain does the same): a mod's broken command ends the job, not the server.
            if (e instanceof VirtualMachineError fatal && !(e instanceof StackOverflowError)) throw fatal;
            LOG.warn("GM job {} #{} failed", kind, id, e);
            fail(e.getClass().getSimpleName(), e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void end(State to, String message) {
        if (state.finished()) return;
        unwatched = waiting.get() == 0;
        state = to;
        error = message;
        release();
        JsonObject result = describe();
        if (to == State.DONE) payload(result);
        done.complete(result);
    }

    public JsonObject describe() {
        JsonObject out = new JsonObject();
        out.addProperty("id", id);
        out.addProperty("kind", kind);
        out.addProperty("agent", agent);
        if (scope != null) out.addProperty("scope", scope);
        if (changeId > 0) out.addProperty("change", changeId);
        String why = change != null ? change.partial() : partial;
        // Not "undo": a build's description uses that key for how it is undone.
        if (why != null) out.addProperty("undo_partial", ua.zentix.almighty.audit.Journal.partialWords(why));
        out.addProperty("state", heldFor != null && !state.finished() ? "held" : state.id());
        if (heldFor != null && !state.finished()) out.addProperty("held", heldFor);
        if (error != null) out.addProperty("error", error);
        details(out);
        return out;
    }
}
