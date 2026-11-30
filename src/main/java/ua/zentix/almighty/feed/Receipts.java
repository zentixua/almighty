package ua.zentix.almighty.feed;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongFunction;
import java.util.function.LongSupplier;

/**
 * One receipt per request (plan 4.2, lead's P2/P11): the calls an agent makes with one ticket collect here, and the
 * player hears "Done for you: … [Undo]" once, when every job those calls started has finished and the request has
 * gone quiet ({@value #QUIET_MS} ms after its last call, or at once after the agent's reply to that player). A call
 * whose job failed or was cancelled is left out; a request with nothing left gives no receipt. Bookkeeping
 * ({@link #bookkeeping}) never makes one. Server thread only; pure bookkeeping so unit tests drive it with a clock.
 */
public final class Receipts {
    /** A request is done this long after its last call (when its jobs have finished). */
    static final long QUIET_MS = 5_000;
    /** A request that never settles (a job that never ends) is forgotten after this long. */
    static final long MAX_MS = 30 * 60_000;

    /** Calls that only look, prepare or tidy up: the player never asked for them, so they never make a receipt. */
    static final Set<String> BOOKKEEPING = Set.of("say", "area.prepare", "area.release", "notes", "pending", "events",
            "cancel", "job", "jobs", "areas", "audit", "changes", "rules", "event.types", "bots", "bot",
            "memory.keep_private", "memory.project", "memory.share", "memory.consolidate", "memory.backlog");

    public static boolean bookkeeping(String method) {
        return BOOKKEEPING.contains(method);
    }

    /** What a job looks like to the receipts: unknown (gone from history), still going, done, or ended otherwise. */
    public enum JobState { GONE, GOING, DONE, ENDED }

    /**
     * A call with effects: its method and parameters (facts and the exact call), its change, its jobs and the global
     * lane numbers of the settings it changed ({@code ua.zentix.almighty.world.GlobalLane}).
     */
    public record Call(String method, JsonObject params, long change, List<Long> jobs, List<Long> lanes) {}

    /** A finished request: the player, its calls that did their work, in order. */
    public record Done(UUID player, String ticket, List<Call> calls) {}

    private static final class Request {
        final UUID player;
        final List<Call> calls = new ArrayList<>();
        final long started;
        long last;
        boolean replied;

        Request(UUID player, long now) {
            this.player = player;
            this.started = now;
        }
    }

    private final LongSupplier clock;
    private final Map<String, Request> requests = new LinkedHashMap<>();

    public Receipts(LongSupplier clock) {
        this.clock = clock;
    }

    /** A call with effects made with {@code ticket} for {@code player} has returned; {@code result} its result. */
    public void call(String ticket, UUID player, String method, JsonObject params, JsonElement result, long change) {
        long now = clock.getAsLong();
        Request r = requests.computeIfAbsent(ticket, t -> new Request(player, now));
        // A reply stays a reply: calls after it join the same receipt if they come before its jobs are done.
        r.last = now;
        r.calls.add(new Call(method, params, change, jobs(result), lanes(result)));
    }

    /** The agent replied to the request's player with this ticket: its receipt goes as soon as its jobs are done. */
    public void replied(String ticket) {
        Request r = requests.get(ticket);
        if (r != null) r.replied = true;
    }

    /** Whether a request with this ticket waits for its receipt. */
    public boolean waiting(String ticket) {
        return requests.containsKey(ticket);
    }

    /**
     * Requests that are done now, removed from the waiting ones. {@code jobs} tells a job's state; {@code open} whether
     * a change still collects writes (its undo would be refused yet), so a receipt waits until [Undo] can work.
     */
    public List<Done> due(LongFunction<JobState> jobs, java.util.function.LongPredicate open) {
        long now = clock.getAsLong();
        List<Done> out = new ArrayList<>();
        for (Iterator<Map.Entry<String, Request>> it = requests.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Request r = e.getValue();
            if (now - r.started >= MAX_MS) {
                it.remove();
                continue;
            }
            if (!r.replied && now - r.last < QUIET_MS) continue;
            List<Call> kept = settled(r, jobs, open);
            if (kept == null) continue;
            it.remove();
            if (!kept.isEmpty()) out.add(new Done(r.player, e.getKey(), kept));
        }
        return out;
    }

    /** The calls of a request that did their work, or null while a job still runs or a change still collects writes. */
    private static List<Call> settled(Request r, LongFunction<JobState> jobs, java.util.function.LongPredicate open) {
        boolean going = false;
        List<Call> kept = new ArrayList<>();
        for (Call c : r.calls) {
            boolean ok = true;
            for (long id : c.jobs) {
                JobState s = jobs.apply(id);
                if (s == JobState.GOING) going = true;
                else if (s == JobState.ENDED) ok = false;
            }
            if (c.change > 0 && open.test(c.change)) going = true;
            if (ok) kept.add(c);
        }
        return going ? null : kept;
    }

    /** What the agent's closing reply ({@code say {done: true}}) found. */
    public enum Close { CLOSED, WORKING, NONE }

    /**
     * The agent's own reply closes its request (feedback F1, design 4.3: one line per request): when every job of the
     * request has finished, the request leaves the waiting ones and {@code closed} gets what it did (empty when
     * nothing), so the agent's line carries the [Undo] instead of the server's "Done for you". While work still runs the
     * server's receipt stays (it tells the player when the work ends): the agent cannot close what is not done.
     */
    public Close closeByReply(String ticket, LongFunction<JobState> jobs, java.util.function.LongPredicate open,
                              java.util.function.Consumer<Done> closed) {
        Request r = requests.get(ticket);
        if (r == null) return Close.NONE;
        List<Call> kept = settled(r, jobs, open);
        if (kept == null) {
            r.replied = true;
            return Close.WORKING;
        }
        requests.remove(ticket);
        closed.accept(new Done(r.player, ticket, kept));
        return Close.CLOSED;
    }

    /** The player left or stopped their requests: what waited for them gives no receipt. */
    public void forget(UUID player) {
        requests.values().removeIf(r -> r.player.equals(player));
    }

    /** Global lane numbers a command call's result carries: {@code global.lane} of each command's result (a by-effect function's {@code results}). */
    static List<Long> lanes(JsonElement result) {
        List<Long> out = new ArrayList<>();
        com.google.gson.JsonArray a = result instanceof com.google.gson.JsonArray arr ? arr
                : result instanceof JsonObject o && o.get("results") instanceof com.google.gson.JsonArray r ? r : null;
        if (a == null) return out;
        for (JsonElement el : a) {
            if (el instanceof JsonObject r && r.get("global") instanceof JsonObject g && g.get("lane") instanceof com.google.gson.JsonPrimitive n
                    && n.isNumber()) {
                out.add(n.getAsLong());
            }
        }
        return out;
    }

    /** Job ids a call's result names: a job's description ({@code id}, {@code kind}, {@code state}) or {@code jobs}. */
    static List<Long> jobs(JsonElement result) {
        List<Long> out = new ArrayList<>();
        if (!(result instanceof JsonObject o)) return out;
        if (o.has("kind") && o.has("state") && o.get("id") instanceof com.google.gson.JsonPrimitive id && id.isNumber()) {
            out.add(id.getAsLong());
        }
        if (o.get("jobs") instanceof com.google.gson.JsonArray a) {
            for (JsonElement j : a) if (j.isJsonPrimitive() && j.getAsJsonPrimitive().isNumber()) out.add(j.getAsLong());
        }
        return out;
    }
}
