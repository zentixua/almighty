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
 * whose job failed or was cancelled is left out, and so is one that turned out to only look (#774: a script that read
 * the biome); a request with nothing left gives no receipt. Bookkeeping ({@link #bookkeeping}) never makes one. A click
 * on a button ({@link #clicked}) is a request of one call that the player made themself: whatever it did is its answer,
 * so it is always told, as soon as its jobs are done: with a receipt, or that it did not work when they failed. Server
 * thread only; pure bookkeeping so unit tests drive it with a clock.
 */
public final class Receipts {
    /** A request is done this long after its last call (when its jobs have finished). */
    static final long QUIET_MS = 5_000;
    /** A request that never settles (a job that never ends) is forgotten after this long. */
    static final long MAX_MS = 30 * 60_000;

    /** Calls that only look, prepare or tidy up: the player never asked for them, so they never make a receipt. */
    static final Set<String> BOOKKEEPING = Set.of("say", "area.prepare", "area.release", "pending", "events",
            "cancel", "job", "jobs", "areas", "audit", "changes", "rules", "event.types", "bots", "bot",
            "scopes", "scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop",
            // WP5: the game masters' files (memory, game state, notes) are their notebook, not an act for the player; a
            // grant through the owner's tables has its own receipt (Decisions.grantReceipt).
            "file",
            // Run once on a client: its answer is the game master's, and nothing of it is kept to undo.
            "client.run");

    public static boolean bookkeeping(String method) {
        return BOOKKEEPING.contains(method);
    }

    /** Calls whose name does not say whether they change anything: what they ran does. */
    private static final Set<String> CODE = Set.of("command", "function", "script");

    /**
     * Whether a call of {@link #CODE} has to show that it did something ({@code acted}) to be told as done. A script by
     * name is the owner's own, asked for by that name: running it is the thing done.
     */
    static boolean mayOnlyLook(Call c) {
        return CODE.contains(c.method()) && c.change() > 0 && !(c.method().equals("script") && c.params().has("name") && !c.params().has("code"));
    }

    /** What a job looks like to the receipts: unknown (gone from history), still going, done, or ended otherwise. */
    public enum JobState { GONE, GOING, DONE, ENDED }

    /** A call with effects: its method and parameters (facts and the exact call), its change and its jobs. */
    public record Call(String method, JsonObject params, long change, List<Long> jobs) {}

    /**
     * A finished request: the player, its calls that did their work, in order; {@code click}: a button they clicked (with
     * no calls: its work failed or was stopped, and nobody but the server tells them).
     */
    public record Done(UUID player, String ticket, List<Call> calls, boolean click) {}

    private static final class Request {
        final UUID player;
        final List<Call> calls = new ArrayList<>();
        final long started;
        long last;
        boolean replied;
        boolean click;

        Request(UUID player, long now) {
            this.player = player;
            this.started = now;
        }
    }

    private final LongSupplier clock;
    private final Map<String, Request> requests = new LinkedHashMap<>();
    private java.util.function.Consumer<String> dropped = t -> {};

    public Receipts(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Told the ticket of each request that leaves without a receipt or a closing reply (forgotten, expired, nothing
     * left), so a setting it changed is told without one ({@code ua.zentix.almighty.world.GlobalLane#answered}).
     */
    public void onDropped(java.util.function.Consumer<String> dropped) {
        this.dropped = dropped;
    }

    /** A call with effects made with {@code ticket} for {@code player} has returned; {@code result} its result. */
    public void call(String ticket, UUID player, String method, JsonObject params, JsonElement result, long change) {
        long now = clock.getAsLong();
        Request r = requests.computeIfAbsent(ticket, t -> new Request(player, now));
        // A reply stays a reply: calls after it join the same receipt if they come before its jobs are done.
        r.last = now;
        r.calls.add(new Call(method, params, change, jobs(result)));
    }

    /** The one call of a button {@code player} clicked has returned: nobody replies to it, its receipt is the answer. */
    public void clicked(String ticket, UUID player, String method, JsonObject params, JsonElement result, long change) {
        call(ticket, player, method, params, result, change);
        Request r = requests.get(ticket);
        r.click = true;
        r.replied = true;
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
     * a change still collects writes (its undo would be refused yet), so a receipt waits until [Undo] can work;
     * {@code acted} whether what ran under an ended change did more than look ({@link #mayOnlyLook}).
     */
    public List<Done> due(LongFunction<JobState> jobs, java.util.function.LongPredicate open, java.util.function.LongPredicate acted) {
        long now = clock.getAsLong();
        List<Done> out = new ArrayList<>();
        for (Iterator<Map.Entry<String, Request>> it = requests.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Request r = e.getValue();
            if (now - r.started >= MAX_MS) {
                it.remove();
                dropped.accept(e.getKey());
                continue;
            }
            if (!r.replied && now - r.last < QUIET_MS) continue;
            List<Call> kept = settled(r, jobs, open, acted);
            if (kept == null) continue;
            it.remove();
            if (!kept.isEmpty()) out.add(new Done(r.player, e.getKey(), kept, r.click));
            else {
                dropped.accept(e.getKey());
                if (r.click) out.add(new Done(r.player, e.getKey(), kept, true));
            }
        }
        return out;
    }

    /** The calls of a request that did their work, or null while a job still runs or a change still collects writes. */
    private static List<Call> settled(Request r, LongFunction<JobState> jobs, java.util.function.LongPredicate open,
                                      java.util.function.LongPredicate acted) {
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
        if (going) return null;
        if (!r.click) kept.removeIf(c -> mayOnlyLook(c) && !acted.test(c.change()));
        return kept;
    }

    /** The player left or stopped their requests: what waited for them gives no receipt. */
    public void forget(UUID player) {
        for (var it = requests.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (!e.getValue().player.equals(player)) continue;
            it.remove();
            dropped.accept(e.getKey());
        }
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
