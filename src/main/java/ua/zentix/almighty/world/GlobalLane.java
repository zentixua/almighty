package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.policy.Gate;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * The global lane: changes to settings the whole server shares — the time, the weather, a game
 * rule, the difficulty, the world border, any command the effect tables put in the {@code lane} — run one at a time on the server thread, each numbered here
 * in the order it ran. When a later change of the same kind by another request lands within {@code window} ms of an
 * earlier one, the earlier one is {@link Entry#overriddenBy overridden}: a note tells the mind
 * that made it ({@link #toNote}), and the server tells that player what holds now beside the request's receipt, or at once once the request has
 * been answered ({@link #answered}: its receipt went, the agent's closing reply, or a call that left no receipt waiting). Without this, two players
 * asking for day and night at once were each told their own wish (measured: 3 of 3).
 *
 * <p>Prior art: vanilla applies such commands in order and keeps only the last; nothing tells the earlier requester.
 * Server thread only; pure, so unit tests drive it with a clock.
 */
public final class GlobalLane {
    /** One global change: which setting ({@code kind}), the command that made it, for whom. */
    public static final class Entry {
        public final long seq;
        public final String kind;
        public final String command;
        /** The command as its parse reads it ({@code CommandWalk.signature}): equal means same setting, same value. */
        final String same;
        public final String owner;
        public final UUID requester;
        /** The ticket of the request it was made for ({@code for}), or null (unasked). */
        public final String ticket;
        public final String player;
        public final String agent;
        public final long time;
        /** The latest later change of the same kind by another owner within the window; null while none. */
        public Entry overriddenBy;
        /** Whether this request has been answered ({@link #answered}): a later override is a notice at once then. */
        public boolean told;
        /** The mind whose call made it and whose authority that call carried ({@code PersonLines.actors}); null: no mind. */
        public String mind;
        public List<Gate.Actor> by = List.of();

        Entry(long seq, String kind, String command, String same, String owner, UUID requester, String ticket, String player, String agent, long time) {
            this.seq = seq;
            this.kind = kind;
            this.command = command;
            this.same = same;
            this.owner = owner;
            this.requester = requester;
            this.ticket = ticket;
            this.player = player;
            this.agent = agent;
            this.time = time;
        }

        /** The later change as an agent reads it in a result: who, what, how long after. No request text. */
        public JsonObject describeLater() {
            Entry o = overriddenBy;
            JsonObject j = new JsonObject();
            if (o == null) return j;
            if (o.player != null) j.addProperty("player", o.player);
            j.addProperty("agent", o.agent);
            j.addProperty("command", o.command);
            j.addProperty("after_ms", o.time - time);
            return j;
        }
    }

    static final int KEPT = 256;
    private final LongSupplier clock;
    private final LongSupplier windowMs;
    private final Deque<Entry> entries = new ArrayDeque<>();
    private long next = 1;
    /** When a mind last had its note of a setting, by both. */
    private final Map<String, Long> noted = new HashMap<>();

    public GlobalLane(LongSupplier clockMillis, LongSupplier windowMs) {
        this.clock = clockMillis;
        this.windowMs = windowMs;
    }

    /**
     * A global change has run. Returns it, and marks earlier changes of the same kind by other owners within the
     * window as overridden by it; those the caller must tell ({@link Entry#overriddenBy}) are returned through {@code tell}.
     * {@code same}: the command as its parse reads it (literals and parsed values, {@code CommandWalk.signature}; #591).
     */
    public Entry changed(String kind, String command, String same, String owner, UUID requester, String ticket, String player, String agent,
                         List<Entry> tell) {
        long now = clock.getAsLong();
        Entry e = new Entry(next++, kind, command, same, owner, requester, ticket, player, agent, now);
        long window = windowMs.getAsLong();
        for (Entry before : entries) {
            if (!before.kind.equals(kind) || now - before.time > window) continue;
            if (before.owner.equals(owner)) {
                // The same owner's newer change stands for it: an older override no longer concerns them.
                before.overriddenBy = null;
                continue;
            }
            // Same setting, same value: nothing the earlier player was told became false.
            if (before.same.equals(same)) {
                before.overriddenBy = null;
                continue;
            }
            before.overriddenBy = e;
            if (before.told && tell != null) tell.add(before);
        }
        entries.addLast(e);
        while (entries.size() > KEPT) entries.removeFirst();
        return e;
    }

    /**
     * The request with {@code ticket} has been answered: its receipt went, the agent's closing reply went, or one of its
     * calls returned with no receipt left waiting (a request whose only effect was a setting makes none once the agent
     * closes it). Its changes are told from now on; returns those already overridden, to tell now. Each once.
     */
    public List<Entry> answered(String ticket) {
        List<Entry> out = new ArrayList<>();
        if (ticket == null) return out;
        for (Entry e : entries) {
            if (e.told || !ticket.equals(e.ticket)) continue;
            e.told = true;
            if (e.overriddenBy != null) out.add(e);
        }
        return out;
    }

    /** The earlier changes {@code by} overrides, newest first. */
    public List<Entry> overriddenBy(Entry by) {
        return entries.reversed().stream().filter(e -> e.overriddenBy == by).toList();
    }

    /**
     * The changes {@code by} overrides whose minds are to learn it by a note: a mind's newest, and of one setting at most once in
     * the window, since a note may start a turn (two minds that go on overriding each other would wake each other for ever).
     */
    public List<Entry> toNote(Entry by) {
        long now = clock.getAsLong(), window = windowMs.getAsLong();
        noted.values().removeIf(at -> now - at > window);
        List<Entry> out = new ArrayList<>();
        for (Entry e : overriddenBy(by)) {
            if (e.mind != null && !e.mind.equals(by.mind) && noted.putIfAbsent(e.mind + " " + e.kind, now) == null) out.add(e);
        }
        return out;
    }

    public Entry get(long seq) {
        for (Entry e : entries) if (e.seq == seq) return e;
        return null;
    }

    /** The latest changes, newest first ({@code time}: the clock's milliseconds, wall time on a server). */
    public JsonArray describe(int limit) {
        List<Entry> all = new ArrayList<>(entries);
        JsonArray out = new JsonArray();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            Entry e = all.get(i);
            JsonObject o = new JsonObject();
            o.addProperty("lane", e.seq);
            o.addProperty("global", e.kind);
            o.addProperty("command", e.command);
            o.addProperty("agent", e.agent);
            if (e.requester != null) o.addProperty("requester", e.requester.toString());
            if (e.player != null) o.addProperty("player", e.player);
            o.addProperty("time", e.time);
            if (e.overriddenBy != null) o.add("overridden_by", e.describeLater());
            out.add(o);
        }
        return out;
    }

    /** GameTest: nobody changed anything yet. */
    public void clear() {
        entries.clear();
        noted.clear();
    }
}
