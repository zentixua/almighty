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
 * (player UUID, agent, feed event, time). A ticket of a message in an open request ({@code feed/Requests}) lives as
 * long as that request (ADR-6: the request is the authority for a reply; {@link #hold}); once the request closes or is
 * dropped it falls back to its own life, as any other ticket (a chat button's): {@value #TTL_MS} ms from its message,
 * never extended (so a confirmation asked during the request can still run after it closes). A ticket says who asked; it never raises rights (the gate evaluates the requester's rights live at each
 * call, so an old ticket never widens anything). Unguessable: 128 random bits. Thread-safe: minted on the server
 * thread, checked on bridge threads.
 */
public final class Tickets {
    public static final long TTL_MS = 10 * 60_000;
    /** Above every open request's tickets ({@code Requests.MAX_OPEN} × {@code MAX_MESSAGES}) plus a flood of others. */
    static final int MAX = 32_768;
    /** The table's bound: {@link #MAX}, or more for an owner's higher request ceiling ({@link #capacity}). */
    private volatile int max = MAX;

    /** At least {@code n} tickets fit (the owner raised the request ceiling: every open request's tickets stay held). */
    public void capacity(int n) {
        max = Math.max(MAX, n);
    }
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
    /** Tickets of messages in open requests: they live while the request does, whatever their age. */
    private final java.util.Set<String> held = ConcurrentHashMap.newKeySet();
    /** A chat button's ticket and the one command the server built for it (see {@link #clickCommand}). */
    private final Map<String, String> clicks = new ConcurrentHashMap<>();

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
     * A ticket minted again after a restart for a request that was open ({@code feed/Requests}): a fresh id, its
     * original time, held at once, so it lives as long as the restored request (and, once released, no longer than
     * the first one would have).
     */
    public String restore(UUID player, String name, String agent, long created, boolean verified, boolean named) {
        String id = newId();
        mint(id, player, name, agent, 0, verified, named, created);
        held.add(id);
        return id;
    }

    /** The ticket's message joined an open request: it lives while the request does. */
    public void hold(String id) {
        if (id != null && byId.containsKey(id)) held.add(id);
    }

    /** The ticket's message left its request, or the request ended: back to the ticket's own life. */
    public void release(String id) {
        if (id != null) held.remove(id);
    }

    private boolean alive(Ticket t, long now) {
        return t.expires() >= now || held.contains(t.id());
    }

    private Ticket mint(String id, UUID player, String name, String agent, long seq, boolean verified, boolean named, long created) {
        long now = clockMillis.getAsLong();
        if (byId.size() >= max) {
            byId.values().removeIf(t -> !alive(t, now));
            // Still full: drop the oldest not held by a request, then the oldest, so a flood cannot grow the table.
            while (byId.size() >= max) {
                var oldest = byId.values().stream().filter(t -> !held.contains(t.id())).min(java.util.Comparator.comparingLong(Ticket::created))
                        .or(() -> byId.values().stream().min(java.util.Comparator.comparingLong(Ticket::created)));
                oldest.ifPresent(t -> {
                    byId.remove(t.id());
                    held.remove(t.id());
                });
            }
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
        if (t == null) throw new RpcException(403, "ticket", "Unknown ticket (tickets end with a server restart unless their request is open): ask the player to repeat");
        if (!alive(t, clockMillis.getAsLong())) {
            byId.remove(id);
            throw new RpcException(403, "ticket", "The ticket expired (its request is closed and its message is over 10 minutes old): ask the player to repeat");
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

    /** End a ticket before its time (a chat button's ticket lives only for its one call). */
    public void forget(String id) {
        byId.remove(id);
        held.remove(id);
        clicks.remove(id);
    }

    /**
     * Bind a chat button's ticket to the one command the server built from the button's own checked arguments (a
     * teleport of the clicking player: {@code ChatActions.TP}). Only that exact command, under that ticket, runs at
     * the teleport level ({@code GmServer.commandAs}); anything else under the ticket runs at the player's own level.
     */
    public void clickCommand(String id, String command) {
        clicks.put(id, command);
    }

    /** True when this ticket is a chat button's and {@code commands} is exactly the command bound to it. */
    public boolean isClickCommand(String id, java.util.List<String> commands) {
        String bound = clicks.get(id);
        return bound != null && commands.size() == 1 && bound.equals(commands.get(0)) && peek(id) != null;
    }

    public int size() {
        return byId.size();
    }
}
