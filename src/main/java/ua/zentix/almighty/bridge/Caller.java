package ua.zentix.almighty.bridge;

import java.util.UUID;

/**
 * Who is making a call: the authenticated agent, the network address it came from, when the call carries a valid
 * ticket ({@code for}), the player who asked, and the worker the client named ({@link Bridge#WORKER_HEADER}; null:
 * none), which only keys the call rate. The bridge builds it from the request and the server's own ticket table,
 * never from parameters. {@link #INTERNAL} is an in-process call (GameTest, the server itself), not reachable over
 * the network. {@code mind} is the mind whose own token made the call (null: not a mind); the bridge resolves it from
 * the token, never from parameters. {@code scope} is where the call acts (null: its principal's current scope): a
 * call's {@code scope} parameter after {@code Dispatch} resolved it in the principal's own tree. It says where, never who:
 * rights still come from the token and the call's actors (game 07.12: a mind's workers each act in a scope of their own).
 * {@code asked} is the person an agent's running script acts for ({@code Api.script} sets it from the script's own ticket;
 * null: any other call): its calls are theirs for as long as it runs, with the rights they hold at each, and there is no
 * ticket in them that something else could use (#745).
 */
public record Caller(Agent agent, String address, UUID requester, String worker, String mind, String scope, Asked asked) {
    /** Whom a script was asked for. */
    public record Asked(UUID player, String name) {}

    public static final Caller INTERNAL = new Caller(null, "internal", null);

    public Caller(Agent agent, String address, UUID requester, String worker, String mind, String scope) {
        this(agent, address, requester, worker, mind, scope, null);
    }

    public Caller(Agent agent, String address, UUID requester, String worker, String mind) {
        this(agent, address, requester, worker, mind, null);
    }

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
        return new Caller(agent, address, player, worker, mind, scope, asked);
    }

    public Caller withWorker(String name) {
        return new Caller(agent, address, requester, name, mind, scope, asked);
    }

    public Caller withMind(String name) {
        return new Caller(agent, address, requester, worker, name, scope, asked);
    }

    public Caller withScope(String path) {
        return new Caller(agent, address, requester, worker, mind, path, asked);
    }

    /** This caller, acting for the person its script was asked for. */
    public Caller withAsked(Asked person) {
        return new Caller(agent, address, person == null ? requester : person.player(), worker, mind, scope, person);
    }
}
