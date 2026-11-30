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
 * (player UUID, agent, feed event, time), valid {@value #TTL_MS} ms and never extended. A ticket says who asked; it
 * never raises rights (step 5 runs a ticketed call with at most the requester's rights). Unguessable: 128 random
 * bits. Thread-safe: minted on the server thread, checked on bridge threads.
 */
public final class Tickets {
    public static final long TTL_MS = 10 * 60_000;
    static final int MAX = 4096;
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
     * original time, so it ends when the first one would have (never extended); null when that time has passed.
     */
    public String restore(UUID player, String name, String agent, long created, boolean verified, boolean named) {
        if (created + TTL_MS < clockMillis.getAsLong()) return null;
        String id = newId();
        mint(id, player, name, agent, 0, verified, named, created);
        return id;
    }

    private Ticket mint(String id, UUID player, String name, String agent, long seq, boolean verified, boolean named, long created) {
        long now = clockMillis.getAsLong();
        if (byId.size() >= MAX) {
            byId.values().removeIf(t -> t.expires() < now);
            // Still full: drop the oldest, so a flood cannot grow the table.
            while (byId.size() >= MAX) {
                byId.values().stream().min(java.util.Comparator.comparingLong(Ticket::created))
                        .ifPresent(t -> byId.remove(t.id()));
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
        if (t == null) throw new RpcException(403, "ticket", "Unknown ticket (tickets end with a server restart): ask the player to repeat");
        if (t.expires() < clockMillis.getAsLong()) {
            byId.remove(id);
            throw new RpcException(403, "ticket", "The ticket expired (10 minutes): ask the player to repeat");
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
        return t == null || t.expires() < clockMillis.getAsLong() ? null : t;
    }

    /** End a ticket before its time (a chat button's ticket lives only for its one call). */
    public void forget(String id) {
        byId.remove(id);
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
