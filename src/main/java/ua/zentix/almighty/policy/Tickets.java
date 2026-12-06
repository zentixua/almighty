package ua.zentix.almighty.policy;

import ua.zentix.almighty.bridge.RpcException;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Request tickets (plan 4.6): minted by the server only for a message a player addressed to the game master, bound to
 * (player UUID, agent, feed event, time). A ticket of a line delivered to a mind lives {@code [minds] ticket_minutes}
 * from the line (gm-sessions C4: the delivery is the authority for acting for its person; {@link #hold}); any other
 * ticket (a chat button's) lives {@value #TTL_MS} ms from its message, never extended. A ticket says who asked; it never
 * raises rights (the gate evaluates the requester's rights live at each call, so an old ticket never widens anything).
 * Unguessable: 128 random bits. Thread-safe: minted on the server thread, checked on bridge threads.
 */
public final class Tickets {
    public static final long TTL_MS = 10 * 60_000;
    /** The table's bound: a flood of lines cannot grow it; held tickets are dropped last. */
    static final int MAX = 32_768;
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * {@code named}: the player named the agent ({@code /gm @agent …}); such a ticket never moves to another agent.
     * A message routed by default may ({@link Handover}).
     */
    public record Ticket(String id, UUID player, String name, String agent, long seq, long created, boolean verified, boolean named) {
        public Ticket(String id, UUID player, String name, String agent, long seq, long created, boolean verified) {
            this(id, player, name, agent, seq, created, verified, true);
        }

        public long expires() {
            return created + TTL_MS;
        }
    }

    /**
     * Whether a ticket of a message routed by default may move to {@code agent} (lead's N6: the player was told the
     * message is kept; it belongs to whoever players are routed to now, if the agent it went to is away).
     */
    @FunctionalInterface
    public interface Handover {
        boolean test(Ticket ticket, String agent);
    }

    private volatile Handover handover;

    public void handover(Handover h) {
        this.handover = h;
    }

    private final LongSupplier clockMillis;
    private final Map<String, Ticket> byId = new ConcurrentHashMap<>();
    /** Tickets of lines delivered to a mind: they live until this time (epoch ms), whatever their own life. */
    private final Map<String, Long> held = new ConcurrentHashMap<>();

    public Tickets(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** A fresh unguessable id; bind it with {@link #mint} once the event has its sequence number. */
    public static String newId() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    public Ticket mint(String id, UUID player, String name, String agent, long seq, boolean verified) {
        return mint(id, player, name, agent, seq, verified, true);
    }

    public Ticket mint(String id, UUID player, String name, String agent, long seq, boolean verified, boolean named) {
        return mint(id, player, name, agent, seq, verified, named, clockMillis.getAsLong());
    }

    /**
     * A ticket minted again after a restart for a line delivered to a mind ({@code mind/Minds}): a fresh id, its
     * original time, held until {@code until}, so it lives no longer than the first one would have.
     */
    public String restore(UUID player, String name, String agent, long created, boolean verified, boolean named, long until) {
        String id = newId();
        mint(id, player, name, agent, 0, verified, named, created);
        held.put(id, until);
        return id;
    }

    /** The ticket's line was delivered to a mind: it lives until {@code until} (epoch ms), at least its own life. */
    public void hold(String id, long until) {
        if (id != null && byId.containsKey(id)) held.merge(id, until, Math::max);
    }

    private boolean alive(Ticket t, long now) {
        return t.expires() >= now || held.getOrDefault(t.id(), Long.MIN_VALUE) >= now;
    }

    private Ticket mint(String id, UUID player, String name, String agent, long seq, boolean verified, boolean named, long created) {
        long now = clockMillis.getAsLong();
        if (byId.size() >= MAX) {
            byId.values().removeIf(t -> !alive(t, now));
            held.values().removeIf(until -> until < now);
            // Still full: drop the oldest not held for a delivery, then the oldest, so a flood cannot grow the table.
            while (byId.size() >= MAX) {
                var oldest = byId.values().stream().filter(t -> !held.containsKey(t.id())).min(java.util.Comparator.comparingLong(Ticket::created))
                        .or(() -> byId.values().stream().min(java.util.Comparator.comparingLong(Ticket::created)));
                oldest.ifPresent(t -> {
                    byId.remove(t.id());
                    held.remove(t.id());
                });
            }
            own.keySet().removeIf(k -> !byId.containsKey(k));
        }
        Ticket t = new Ticket(id, player, name, agent, seq, created, verified, named);
        byId.put(id, t);
        return t;
    }

    /**
     * The ticket if it exists, has not expired and was minted for this agent (or, routed by default, is handed over to
     * it now: {@link Handover}, after which it is that agent's alone); otherwise 403 with the reason.
     */
    public Ticket check(String id, String agent) throws RpcException {
        Ticket t = byId.get(id);
        if (t == null) throw new RpcException(403, "ticket", "Unknown ticket (tickets end with a server restart unless their line was delivered to a mind): ask the player to repeat");
        if (!alive(t, clockMillis.getAsLong())) {
            byId.remove(id);
            own.remove(id);
            throw new RpcException(403, "ticket", "The ticket expired (its line is too old to act for): ask the player to repeat");
        }
        if (!t.agent().equals(agent)) {
            Handover h = handover;
            if (t.named() || h == null || !h.test(t, agent)) {
                throw new RpcException(403, "ticket", "The ticket was minted for agent " + t.agent());
            }
            Ticket moved = new Ticket(t.id(), t.player(), t.name(), agent, t.seq(), t.created(), t.verified(), false);
            // Another agent's check moved it in between: decide again on the ticket as it is now.
            return byId.replace(id, t, moved) ? moved : check(id, agent);
        }
        return t;
    }

    /** The ticket while it lives (no agent check, nothing changes); null once unknown or expired. */
    public Ticket peek(String id) {
        Ticket t = byId.get(id);
        return t == null || !alive(t, clockMillis.getAsLong()) ? null : t;
    }

    /** A click's own call: the mind whose button it was (null: an agent's) and the parameters the person clicked for. */
    private record Own(String mind, com.google.gson.JsonObject params) {}

    /** Tickets of a person's own act (their click on a button, run as them), not of a line a game master reads. */
    private final Map<String, Own> own = new ConcurrentHashMap<>();

    /**
     * Mark {@code id} as the person's own act, for exactly the call they clicked ({@code params}, the button's call,
     * sent by {@code mind}): that call is what they did themselves, so it may write their consent (a grant,
     * {@code policy/Grants}). Another call carrying the same ticket is not their act (another mind or agent that learned
     * the id while the click's call waited), nor is a line's ticket ever (words never grant rights).
     */
    public void own(String id, String mind, com.google.gson.JsonObject params) {
        if (byId.containsKey(id)) own.put(id, new Own(mind, params.deepCopy()));
    }

    /** Whether {@code id} is a live click ticket of a button {@code mind} sent ({@link #own}). */
    public boolean isOwnBy(String id, String mind) {
        Own o = id == null ? null : own.get(id);
        return o != null && java.util.Objects.equals(o.mind(), mind) && peek(id) != null;
    }

    /**
     * Whether a call with {@code params} is the person's own act under click ticket {@code id}: the ticket lives and
     * every parameter the button's call gave ({@code for} aside) is given the same.
     */
    public boolean isOwn(String id, com.google.gson.JsonObject params) {
        Own o = id == null ? null : own.get(id);
        if (o == null || peek(id) == null) return false;
        for (var e : o.params().entrySet()) {
            if (e.getKey().equals("for")) continue;
            if (!e.getValue().equals(params.get(e.getKey()))) return false;
        }
        return true;
    }

    /** End a ticket before its time (a chat button's ticket lives only for its one call). */
    public void forget(String id) {
        byId.remove(id);
        held.remove(id);
        own.remove(id);
    }

    public int size() {
        return byId.size();
    }
}
