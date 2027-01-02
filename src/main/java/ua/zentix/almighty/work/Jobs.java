package ua.zentix.almighty.work;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * GM job queue: jobs that have work ({@link Job#working}) run in submission order while time remains, at server tick end
 * and in the time the server would sleep ({@link Ticks}); the first gets at least one work unit, so the queue progresses
 * even in a heavy tick. The others only look whether what they wait for has come, once every tick, whatever the budget, and at once when they know that it has.
 * Completed jobs enter history (last {@value #HISTORY}); what views retain (images) totals at most {@value #RETAINED}
 * pixels. Undo is the journal's: by the change a job wrote into, which outlives the job here. Server thread only.
 */
public final class Jobs {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("Almighty");
    static final int HISTORY = 50;
    /** Retained payloads after completion (views' images, in pixels) at most this much in all. */
    static final long RETAINED = 4_000_000L;

    private final ua.zentix.almighty.stream.Streams streams;
    private final LongSupplier clock;
    private final List<Job> active = new ArrayList<>();
    private final Deque<Job> history = new ArrayDeque<>();
    private long nextId = 1;

    public Jobs(ua.zentix.almighty.stream.Streams streams, LongSupplier clock) {
        this.streams = streams;
        this.clock = clock;
    }

    /**
     * Jobs that wait without running: their agent paused by the owner, or their scope paused ({@code scope pause});
     * never null. Only jobs with effects freeze.
     */
    private java.util.function.Predicate<Job> paused = j -> false;

    public void paused(java.util.function.Predicate<Job> paused) {
        this.paused = paused;
    }

    /** Why a job's requester lacks what it {@link Job#needs} now, or null when they hold it (the gate, set by the server). */
    @FunctionalInterface
    public interface Lacks {
        String of(Job job);
    }

    private Lacks lacks = j -> null;
    private ua.zentix.almighty.scope.Held held = new ua.zentix.almighty.scope.Held();
    private long ticks;

    /** Live rights: what a running build's requester lacks, and where held work is listed and told. */
    public void rights(Lacks lacks, ua.zentix.almighty.scope.Held held) {
        this.lacks = lacks;
        this.held = held;
    }

    /**
     * Whether {@code job} is held: its requester held what it needs at submission and lacks it now, asked about once a second and at every policy or
     * role change. Held work waits in place (as a paused one) and goes on when the rights come back or it is adopted;
     * the person and the admins are told once ({@link ua.zentix.almighty.scope.Held}).
     */
    private boolean held(Job job) {
        if (!job.watched) return false;
        long changes = ua.zentix.almighty.policy.Policies.CHANGES.get();
        if (ticks - job.checkedTick >= 20 || job.checkedChanges != changes) {
            job.checkedTick = ticks;
            job.checkedChanges = changes;
            String why = lacks.of(job);
            if (why != null && !why.equals(job.heldFor)) {
                job.heldFor = why;
                LOG.info("Job {} held in {}: {}", job.id(), job.scope, why);
                held.hold(new ua.zentix.almighty.scope.Held.Item("job", String.valueOf(job.id()), job.scope, job.requester(), null, why));
            } else if (why == null && job.heldFor != null) {
                job.heldFor = null;
                held.release("job", String.valueOf(job.id()));
            }
        }
        return job.heldFor != null;
    }

    /**
     * {@code /gm adopt}: the held jobs in {@code path} and below act for {@code person} from now on, each only
     * if they hold what it needs. Server thread. {@code adopted}: ids; {@code refused}: id and why.
     */
    public JsonObject adopt(String path, java.util.UUID person) {
        JsonArray adopted = new JsonArray(), refused = new JsonArray(), scopes = new JsonArray();
        for (Job job : active) {
            if (job.heldFor == null || job.scope == null || !ua.zentix.almighty.scope.ScopePaths.within(job.scope, path)) continue;
            java.util.UUID before = job.requester(), approved = job.approvedBy;
            java.util.Set<String> via = job.via;
            job.adopt(person, null);
            String why = lacks.of(job);
            if (why != null) {
                job.adopt(before, approved);
                job.via = via;
                JsonObject o = new JsonObject();
                o.addProperty("job", job.id());
                o.addProperty("why", why);
                refused.add(o);
                continue;
            }
            job.heldFor = null;
            held.release("job", String.valueOf(job.id()));
            adopted.add(job.id());
            if (!scopes.contains(new com.google.gson.JsonPrimitive(job.scope))) scopes.add(job.scope);
        }
        JsonObject out = new JsonObject();
        out.add("adopted", adopted);
        out.add("refused", refused);
        out.add("scopes", scopes);
        return out;
    }

    /** The scope a job submitted now joins ({@code Scopes.here}); none until the server sets it. */
    private java.util.function.Supplier<String> scope = () -> null;
    /** Told the server tick time each job used ({@code Scopes.ticks}). */
    private java.util.function.ObjLongConsumer<String> spent = (s, n) -> { };

    public void scopes(java.util.function.Supplier<String> scope, java.util.function.ObjLongConsumer<String> spent) {
        this.scope = scope;
        this.spent = spent;
    }

    /**
     * The most jobs one share of an agent ({@code Caller.share}: the scope a call acts in) may have waiting or running (a
     * map loop queued images unbounded). Counted per share, as the call rate is ({@code bridge/CallRate}): many
     * conversations share one token, and each holds one job while it waits; at 32 per token, 50 building at once got 429.
     */
    public static final int MAX_PER_SCOPE = 32;
    /** The most jobs all of one agent's shares may have together: 8 × the bound of one, still bounded memory. */
    public static final int MAX_PER_AGENT = 256;
    /** The owner's bounds ({@code work.jobs_per_scope}, {@code work.jobs_per_agent}): the defaults above until set. */
    private volatile int perScope = MAX_PER_SCOPE, perAgent = MAX_PER_AGENT;

    public void bounds(int perScope, int perAgent) {
        this.perScope = Math.max(1, perScope);
        this.perAgent = Math.max(1, perAgent);
    }

    /**
     * Before making a job for the calling agent: 429 when its share already has {@value #MAX_PER_SCOPE} in the
     * queue, or the agent {@value #MAX_PER_AGENT}.
     */
    public void admit() throws ua.zentix.almighty.bridge.RpcException {
        ua.zentix.almighty.bridge.Caller by = ua.zentix.almighty.bridge.Dispatch.current();
        if (by.agent() == null) return;
        admit(by.name(), by.share());
    }

    void admit(String agent, String share) throws ua.zentix.almighty.bridge.RpcException {
        int own = 0, mine = 0;
        for (Job j : active) {
            if (!j.agent().equals(agent)) continue;
            own++;
            if (j.share().equals(share)) mine++;
        }
        if (mine >= perScope) {
            throw new ua.zentix.almighty.bridge.RpcException(429, "jobs", (share.isEmpty() ? "" : "Scope " + share + " of ") + "agent " + agent
                    + " has " + mine + " jobs waiting or running: let some end or cancel some");
        }
        if (own >= perAgent) {
            throw new ua.zentix.almighty.bridge.RpcException(429, "jobs", "Agent " + agent + " has " + own
                    + " jobs waiting or running across all its scopes: let some end or cancel some");
        }
    }

    public <J extends Job> J submit(J job) {
        ua.zentix.almighty.bridge.Caller by = ua.zentix.almighty.bridge.Dispatch.current();
        job.via = by.via();
        return submit(job, by.name(), by.requester(), by.share());
    }

    <J extends Job> J submit(J job, String agent, java.util.UUID requester) {
        return submit(job, agent, requester, "");
    }

    <J extends Job> J submit(J job, String agent, java.util.UUID requester, String share) {
        job.assign(nextId++, agent, requester, share);
        // A call an admin approved (ask_admin) runs on their rights: the build keeps asking for theirs.
        ua.zentix.almighty.policy.Confirmations.Pending approved = ua.zentix.almighty.policy.Confirmations.running();
        if (approved != null && approved.kind == ua.zentix.almighty.policy.Confirmations.Kind.ADMIN) job.approvedBy = approved.decider;
        job.scope = scope.get();
        job.watched = job.needs() != null && lacks.of(job) == null;
        ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
        job.call = c;
        job.scripted = c != null && c.joinsCalls;
        if (c != null) c.jobs.add(job.id());
        if (c != null && job.effects()) {
            job.change = c.retain();
            job.changeId = c.id;
        }
        active.add(job);
        return job;
    }

    /** Which agent's jobs go first when several agents have work (rotates every time). */
    private long turn;

    /**
     * One tick: every job that only looks takes its look (a build before it would otherwise keep a script from starting
     * or ending), then those with work go on for {@code nanos} ({@link #work}).
     */
    public void tick(long nanos) {
        ticks++;
        Budget look = null;
        for (Job job : List.copyOf(active)) {
            boolean frozen = frozen(job);
            job.held(frozen);
            if (frozen || job.state().finished()) continue;
            job.ticked();
            if (job.working()) continue;
            if (look == null) look = new Budget(clock, 0);
            run(job, look);
        }
        // Also ends the jobs whose look was their last.
        work(nanos);
    }

    /**
     * Whether a job is frozen in place: a paused agent's builds and undos (resume continues them, cancel ends them), and
     * held ones. Views and area preparation go on, so the paused agent can still look.
     */
    private boolean frozen(Job job) {
        return job.effects() && (paused.test(job) || held(job));
    }

    /**
     * Those whose wait is over take their look ({@link Job#due}), then the jobs that have work go on for no more than
     * {@code nanos}; false: there was neither. One agent: its jobs in submission
     * order, the first at least one unit. Several agents: each gets an equal share and at least one unit for
     * its first job, the first turn rotating, so one agent's huge build never starves another's; time a share leaves
     * unused goes to the jobs in order.
     */
    public boolean work(long nanos) {
        Budget budget = new Budget(clock, nanos);
        boolean looked = false;
        for (Job job : List.copyOf(active)) {
            // Many scripts may end together: the rest have their turn next.
            if (looked && !budget.left()) break;
            if (job.state().finished() || frozen(job) || job.working() || !job.due()) continue;
            run(job, new Budget(clock, 0));
            looked = true;
        }
        List<Job> working = new ArrayList<>();
        java.util.LinkedHashSet<String> agents = new java.util.LinkedHashSet<>();
        for (Job job : active) {
            if (job.state().finished() || frozen(job) || !job.working()) continue;
            working.add(job);
            agents.add(job.agent());
        }
        if (agents.size() == 1) {
            boolean first = true;
            for (Job job : working) {
                if (first || budget.left()) run(job, budget);
                first = false;
            }
        } else if (!working.isEmpty()) {
            List<String> order = new ArrayList<>(agents);
            java.util.Collections.rotate(order, -(int) (turn++ % order.size()));
            long share = nanos / order.size();
            for (String agent : order) {
                Budget mine = new Budget(clock, share);
                boolean first = true;
                for (Job job : working) {
                    if (!job.agent().equals(agent)) continue;
                    if (first || mine.left()) run(job, mine);
                    first = false;
                }
            }
            for (Job job : working) {
                if (!budget.left()) break;
                if (!job.state().finished() && job.working()) run(job, budget);
            }
        }
        active.removeIf(job -> {
            if (!job.state().finished()) return false;
            ended(job);
            return true;
        });
        return looked || !working.isEmpty();
    }

    /** Whether there is any job; a frozen build too, whose chunks are held all the while. */
    public boolean goingOn() {
        return !active.isEmpty();
    }

    private void run(Job job, Budget budget) {
        long start = System.nanoTime();
        ua.zentix.almighty.audit.Journal.with(job.change, () -> {
            job.run(budget);
            return null;
        });
        if (job.scope != null) spent.accept(job.scope, System.nanoTime() - start);
    }

    /** A job left the queue: its share of the change ends. */
    private static void releaseChange(Job job) {
        if (job.change != null) {
            job.partial = job.change.partial();
            job.change.release();
            job.change = null;
        }
    }

    public Job get(long id) {
        for (Job job : active) if (job.id() == id) return job;
        for (Job job : history) if (job.id() == id) return job;
        return null;
    }

    /** Cancel a job; false if already finished. */
    public boolean cancel(long id) {
        for (Job job : active) {
            if (job.id() == id) {
                job.cancel();
                active.remove(job);
                ended(job);
                return true;
            }
        }
        return false;
    }

    /** Jobs waiting or running, in submission order (a copy). */
    public List<Job> active() {
        return List.copyOf(active);
    }

    /** Cancel every waiting or running job whose scope {@code in} accepts (a scope's stop); their ids. */
    public List<String> cancelIn(java.util.function.Predicate<String> in) {
        List<Job> hit = new ArrayList<>();
        for (Job job : active) if (in.test(job.scope)) hit.add(job);
        List<String> ids = new ArrayList<>();
        for (Job job : hit) if (cancel(job.id())) ids.add(String.valueOf(job.id()));
        return ids;
    }

    /** Waiting and running jobs by id, with the scope each joined (a scope's list). */
    public java.util.Map<String, String> scoped() {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Job job : active) if (job.scope != null) out.put(String.valueOf(job.id()), job.scope);
        return out;
    }

    /** Server shutdown: cancel every job and release their tickets. */
    public void cancelAll() {
        // A copy: a job may cancel another it waits for as it ends.
        for (Job job : List.copyOf(active)) job.cancel();
        active.clear();
    }

    public int running() {
        return active.size();
    }

    public JsonArray describe() {
        return describe(job -> true);
    }

    /** Every job, whole where {@code whole} says so, else {@link Job#forOthers}. */
    public JsonArray describe(java.util.function.Predicate<Job> whole) {
        JsonArray out = new JsonArray();
        for (Job job : active) out.add(whole.test(job) ? job.describe() : job.forOthers(job.describe()));
        for (Job job : history.reversed()) out.add(whole.test(job) ? job.describe() : job.forOthers(job.describe()));
        return out;
    }

    /**
     * Whether a job's end is news to the mind it belongs to ({@code mind/News}): no call was waiting for it, and it
     * failed or is done (whoever cancels a job knows it). The job a call answered with is always told. A crowd is told
     * as one: of several such jobs (the pieces of an undo) the last to end speaks for all, and what a script started
     * speaks only when it outlives the script and the rest. Before that only the first that failed is told. What a
     * rule's fire started is nobody's call: only the first failure.
     */
    private boolean news(Job job) {
        if (!job.unwatched() || job.state() == Job.State.CANCELLED) return false;
        if (job.call == null) return true;
        boolean firstFailure = job.state() == Job.State.FAILED && job.call.failureTold.compareAndSet(false, true);
        return firstFailure || !job.call.fires
                && active.stream().noneMatch(j -> j != job && j.call == job.call && (job.scripted || !j.scripted));
    }

    private void ended(Job job) {
        boolean news = news(job);
        if (job.call != null) job.call.jobs.remove(job.id());
        job.call = null;
        if (job.heldFor != null) held.release("job", String.valueOf(job.id()));
        releaseChange(job);
        history.addLast(job);
        while (history.size() > HISTORY) history.removeFirst().dropRetained();
        long retained = 0;
        for (Job j : history) retained += j.retained();
        for (Job old : history) {
            if (retained <= RETAINED) break;
            retained -= old.retained();
            old.dropRetained();
        }
        if (!job.announce()) return;
        JsonObject event = job.ending();
        event.addProperty("job", event.remove("id").getAsLong());
        if (news) event.addProperty("unasked", true);
        streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.GmServer.typed("job", event));
    }
}
