package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * The global lane (VISION V22, brief X3): changes to settings the whole server shares — the time, the weather, a game
 * rule, the difficulty, the world border, a rule by name — run one at a time on the server thread, each numbered here
 * in the order it ran. When a later change of the same kind by another request lands within {@code window} ms of an
 * earlier one, the earlier one is {@link Entry#overriddenBy overridden}: its call's result (after the settle), its
 * receipt, or a notice if the receipt has already gone tell that player what holds now. Without this, two players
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
        public final String owner;
        public final UUID requester;
        public final String player;
        public final String agent;
        public final long time;
        /** The latest later change of the same kind by another owner within the window; null while none. */
        public Entry overriddenBy;
        /** Whether this request's player has been told (its receipt has gone): a later override is a notice then. */
        public boolean told;

        Entry(long seq, String kind, String command, String owner, UUID requester, String player, String agent, long time) {
            this.seq = seq;
            this.kind = kind;
            this.command = command;
            this.owner = owner;
            this.requester = requester;
            this.player = player;
            this.agent = agent;
            this.time = time;
        }

        /** The later change as an agent reads it in a result: who, what, how long after. No request text (V23). */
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

    public GlobalLane(LongSupplier clockMillis, LongSupplier windowMs) {
        this.clock = clockMillis;
        this.windowMs = windowMs;
    }

    /**
     * A global change has run. Returns it, and marks earlier changes of the same kind by other owners within the
     * window as overridden by it; those the caller must tell ({@link #overridden}) are returned through {@code tell}.
     */
    public Entry changed(String kind, String command, String owner, UUID requester, String player, String agent, List<Entry> tell) {
        long now = clock.getAsLong();
        Entry e = new Entry(next++, kind, command, owner, requester, player, agent, now);
        long window = windowMs.getAsLong();
        for (Entry before : entries) {
            if (!before.kind.equals(kind) || now - before.time > window) continue;
            if (before.owner.equals(owner)) {
                // The same owner's newer change stands for it: an older override no longer concerns them.
                before.overriddenBy = null;
                continue;
            }
            // Same setting, same value: nothing the earlier player was told became false.
            if (normalize(before.command).equals(normalize(command))) {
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

    static String normalize(String command) {
        String c = command.strip();
        if (c.startsWith("/")) c = c.substring(1);
        if (c.startsWith("minecraft:")) c = c.substring("minecraft:".length());
        return c.replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT);
    }
}
