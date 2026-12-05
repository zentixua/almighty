package ua.zentix.almighty.bridge;

import java.util.UUID;

/**
 * Who is making a call: the authenticated agent, the network address it came from, when the call carries a valid
 * ticket ({@code for}), the player who asked, and the worker the client named ({@link Bridge#WORKER_HEADER}; null:
 * none), which only keys the call rate. The bridge builds it from the request and the server's own ticket table,
 * never from parameters. {@link #INTERNAL} is an in-process call (GameTest, the server itself), not reachable over
 * the network. {@code mind} is the mind whose own token made the call (null: not a mind); the bridge resolves it from
 * the token, never from parameters.
 */
public record Caller(Agent agent, String address, UUID requester, String worker, String mind) {
    public static final Caller INTERNAL = new Caller(null, "internal", null);

    public Caller(Agent agent, String address, UUID requester, String worker) {
        this(agent, address, requester, worker, null);
    }

    public Caller(Agent agent, String address) {
        this(agent, address, null, null);
    }

    public Caller(Agent agent, String address, UUID requester) {
        this(agent, address, requester, null);
    }

    /** The agent's name, or {@code internal}. */
    public String name() {
        return agent == null ? Agents.RESERVED : agent.name();
    }

    /**
     * Who owns what this call creates: {@code mind:<name>} for a mind, else {@code agent:<name>} ({@code
     * agent:internal} in-process). The root of the caller's scope tree.
     */
    public String principal() {
        return mind != null ? "mind:" + mind : "agent:" + name();
    }

    public Caller withRequester(UUID player) {
        return new Caller(agent, address, player, worker, mind);
    }

    public Caller withWorker(String name) {
        return new Caller(agent, address, requester, name, mind);
    }

    public Caller withMind(String name) {
        return new Caller(agent, address, requester, worker, name);
    }
}
