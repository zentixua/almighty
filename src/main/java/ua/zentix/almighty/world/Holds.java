package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Box holds: block work made for one request holds the box it writes while it runs and
 * {@code hold} ms after it ends, so another request's block work there is refused as {@code busy} (409) naming the
 * holder, instead of silently overwriting a build its player was just told is done. Work of the same owner (the same
 * mind; for an agent's own calls, the same requester or the agent unasked) never blocks itself.
 *
 * <p>A hold is keyed by the journal change of the call that made it: a build, or a command whose kind holds in the
 * effect tables (fill, setblock, clone, a mod's block command by its table), declares its box before it
 * runs ({@link #take}); other block work (scripts, functions, commands that move with
 * {@code execute}) is held from the box its journal change actually wrote, once it ends ({@link #ended}). So nothing
 * the journal recorded escapes, though such undeclared work is checked only against holds, not held before it runs.
 *
 * <p>Prior art: chunk tickets and {@link Areas} leases keep chunks loaded, not who may write there; vanilla and the
 * loaders have no write lock on block boxes, and land-claim mods protect places per player for good, not per request
 * for a minute. So this is our own small table. Server thread only; pure so unit tests drive it with a clock.
 */
public final class Holds {
    /** Who holds a box, for what, where. {@code ended}: 0 while the work runs. */
    public static final class Hold {
        public final long change;
        public final String owner;
        public final UUID requester;
        public final String player;
        public final String agent;
        /** The mind whose work it is; null: an agent's own call. */
        public final String mind;
        public final String what;
        public final String dim;
        public int[] lo, hi;
        public final long since;
        public long ended;

        Hold(long change, String owner, UUID requester, String player, String agent, String mind, String what, String dim, int[] lo, int[] hi, long since) {
            this.change = change;
            this.owner = owner;
            this.requester = requester;
            this.player = player;
            this.agent = agent;
            this.mind = mind;
            this.what = what;
            this.dim = dim;
            this.lo = lo;
            this.hi = hi;
            this.since = since;
        }

        boolean meets(String d, int[] l, int[] h) {
            if (!dim.equals(d)) return false;
            for (int i = 0; i < 3; i++) if (h[i] < lo[i] || l[i] > hi[i]) return false;
            return true;
        }

        /** Whose work it is, as a refusal names it: the person it is for, and the mind doing it. */
        public String who() {
            String by = mind != null ? "mind " + mind : "agent " + agent;
            if (requester == null) return by + " (unasked)";
            return (player != null ? player : "a player") + "'s request" + (mind != null ? ", " + by : "");
        }

        /** Who holds which box, as every refusal begins. */
        public String where() {
            return who() + " (" + what + ") holds " + dim + " " + lo[0] + " " + lo[1] + " " + lo[2] + " .. " + hi[0] + " " + hi[1] + " " + hi[2];
        }

        /** The holder as a worker reads it in a {@code busy} refusal: no request text, only who, what and where. */
        public JsonObject describe(long now, long holdMs) {
            JsonObject o = new JsonObject();
            if (player != null) o.addProperty("player", player);
            o.addProperty("agent", agent);
            if (mind != null) o.addProperty("mind", mind);
            o.addProperty("what", what);
            o.addProperty("dimension", dim);
            o.add("from", box(lo));
            o.add("to", box(hi));
            if (change > 0) o.addProperty("change", change);
            o.addProperty("running", ended == 0);
            if (ended != 0) {
                o.addProperty("ended_seconds_ago", (now - ended) / 1000);
                o.addProperty("free_in_seconds", Math.max(1, (ended + holdMs - now + 999) / 1000));
            }
            return o;
        }
    }

    /**
     * The owner of work: the mind doing it ({@code Caller.principal}), whomever it serves: it knows its own work, and two
     * minds of one person do not know each other's. An agent's own calls: their requester, else the agent acting unasked.
     */
    public static String owner(String mind, UUID requester, String agent) {
        return mind != null ? "mind:" + mind : requester != null ? "player:" + requester : "agent:" + agent;
    }

    /** An undeclared change wider than this (x or z) is not held: see {@link #ended}. */
    static final int MAX_UNDECLARED_SIDE = 128;
    /**
     * Boxes one change may hold (a function of many setblocks): beyond, its further boxes are not held. One hold per
     * box, never their hull: two small fills far apart must not lock the land between them.
     */
    static final int MAX_BOXES_PER_CHANGE = 256;
    private final LongSupplier clock;
    private final LongSupplier holdMs;
    /** Whether a journal change is still open (its call or a job of it runs): a running hold is never dropped then. */
    private final java.util.function.LongPredicate open;
    private final List<Hold> holds = new ArrayList<>();

    public Holds(LongSupplier clockMillis, LongSupplier holdMs) {
        this(clockMillis, holdMs, change -> false);
    }

    public Holds(LongSupplier clockMillis, LongSupplier holdMs, java.util.function.LongPredicate open) {
        this.clock = clockMillis;
        this.holdMs = holdMs;
        this.open = open;
    }

    /** The first live hold meeting the box that belongs to another owner; null if the box is free for {@code owner}. */
    public Hold conflict(String owner, String dim, int[] lo, int[] hi) {
        prune();
        for (Hold h : holds) {
            if (!h.owner.equals(owner) && h.meets(dim, lo, hi)) return h;
        }
        return null;
    }

    /**
     * Hold a box for change {@code change} (0: none known) before its work runs: one hold per box (the same box again
     * is the same hold), at most {@value #MAX_BOXES_PER_CHANGE} per change. Null when holds are off or the change
     * holds as many boxes as it may.
     */
    public Hold take(long change, UUID requester, String player, String agent, String mind, String what, String dim, int[] lo, int[] hi) {
        if (holdMs.getAsLong() <= 0) return null;
        int mine = 0;
        if (change > 0) {
            for (Hold h : holds) {
                if (h.change != change) continue;
                if (h.dim.equals(dim) && java.util.Arrays.equals(h.lo, lo) && java.util.Arrays.equals(h.hi, hi)) return h;
                mine++;
            }
        }
        if (mine >= MAX_BOXES_PER_CHANGE) return null;
        Hold h = new Hold(change, owner(mind, requester, agent), requester, player, agent, mind, what, dim, lo.clone(), hi.clone(), clock.getAsLong());
        holds.add(h);
        return h;
    }

    /** A hold taken without a change (nothing to end it): its work has ended now. */
    public void endNow(Hold h) {
        if (h != null && h.ended == 0) h.ended = clock.getAsLong();
    }

    /**
     * Change {@code change} has ended (its call and every job). Its declared hold starts to run out; a change that
     * declared none but wrote blocks is held from {@code bounds} (dimension → [lo, hi]) for the same time.
     */
    public void ended(long change, UUID requester, String player, String agent, String mind, String what, Map<String, int[][]> bounds) {
        long now = clock.getAsLong();
        boolean declared = false;
        boolean wrote = bounds != null && !bounds.isEmpty();
        for (Iterator<Hold> it = holds.iterator(); it.hasNext(); ) {
            Hold h = it.next();
            if (h.change != change || change <= 0) continue;
            declared = true;
            // Refused or empty work (nothing written) leaves nothing to protect.
            if (!wrote) it.remove();
            else if (h.ended == 0) h.ended = now;
        }
        if (declared || bounds == null || bounds.isEmpty() || holdMs.getAsLong() <= 0) return;
        for (var e : bounds.entrySet()) {
            int[] lo = e.getValue()[0], hi = e.getValue()[1];
            // Scattered writes (one call writing far apart): their box would lock all the land between; not held.
            if (hi[0] - lo[0] >= MAX_UNDECLARED_SIDE || hi[2] - lo[2] >= MAX_UNDECLARED_SIDE) continue;
            Hold h = new Hold(change, owner(mind, requester, agent), requester, player, agent, mind, what, e.getKey(), e.getValue()[0], e.getValue()[1], now);
            h.ended = now;
            holds.add(h);
        }
    }

    /** Whether no hold is live (the per-command check's fast path). */
    public boolean empty() {
        prune();
        return holds.isEmpty();
    }

    /** Live holds, oldest first. */
    public JsonArray describe() {
        prune();
        long now = clock.getAsLong();
        JsonArray out = new JsonArray();
        for (Hold h : holds) out.add(h.describe(now, holdMs.getAsLong()));
        return out;
    }

    public long holdMs() {
        return holdMs.getAsLong();
    }

    /** GameTest: every box free again. */
    public void clear() {
        holds.clear();
    }

    private void prune() {
        long now = clock.getAsLong(), ms = holdMs.getAsLong();
        holds.removeIf(h -> h.ended != 0 && now - h.ended >= ms);
        // A hold whose change never ended and is no longer open (lost) goes after an hour: a stuck record must not lock
        // a place for good. A change still running (a long build) keeps its hold however long it takes.
        holds.removeIf(h -> h.ended == 0 && now - h.since > 3_600_000L && !(h.change > 0 && open.test(h.change)));
    }

    private static JsonArray box(int[] p) {
        JsonArray a = new JsonArray();
        for (int v : p) a.add(v);
        return a;
    }
}
