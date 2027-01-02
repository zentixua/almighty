package ua.zentix.almighty.bridge;

import ua.zentix.almighty.policy.Charges.Bill;
import ua.zentix.almighty.policy.Gate.Actor;

import java.util.UUID;

/**
 * Who is making a call: the authenticated agent, the network address it came from, and, when the call carries
 * a valid ticket ({@code for}), the player who asked. The bridge builds it from the request and the server's own ticket table,
 * never from parameters. {@link #INTERNAL} is an in-process call (GameTest, the server itself), not reachable over
 * the network. {@code mind} is the mind whose own token made the call (null: not a mind); the bridge resolves it from
 * the token, never from parameters. {@code scope} is where the call acts (null: its principal's current scope): a
 * call's {@code scope} parameter after {@code Dispatch} resolved it in the principal's own tree. It says where, never who:
 * rights still come from the token and the call's actors (game 07.12: a mind's workers each act in a scope of their own).
 * {@code acts} is whose request the call serves, every one of whom bounds it: worked out once ({@code Gate.designate} for a
 * mind's call, {@code Api.script} for an agent's script) and carried by whatever the call makes, so nothing that arrives
 * later changes it; what they may do is read live at each check. Null: not worked out (an agent's call goes by its ticket).
 * {@code bill}: what its commands take and from whose quotas, in place of its own (the sender's of a button that somebody who may more clicked), or null.
 */
public record Caller(Agent agent, String address, UUID requester, String mind, String scope, java.util.List<Actor> acts, Bill bill) {
    public static final Caller INTERNAL = new Caller(null, "internal", null);
    /** The address of a call the server makes for a program's maker as a player's client asks for it ({@code clients/MediaPuts}). */
    public static final String CLIENT = "client";
    /** The address of a call a rule makes, before its name: {@link #standing}. No network address looks so. */
    private static final String RULE = "rule:";

    public Caller(Agent agent, String address, UUID requester, String mind) {
        this(agent, address, requester, mind, null, null);
    }

    public Caller(Agent agent, String address, UUID requester, String mind, String scope, java.util.List<Actor> acts) {
        this(agent, address, requester, mind, scope, acts, null);
    }

    public Caller(Agent agent, String address) {
        this(agent, address, null);
    }

    public Caller(Agent agent, String address, UUID requester) {
        this(agent, address, requester, null);
    }

    /**
     * Whether standing work makes the call, at a moment nobody is there for: nobody is asked for a yes (it is refused), and no
     * receipt answers it.
     */
    public boolean standing() {
        return address != null && address.startsWith(RULE);
    }

    /** The rule whose call it is, or null. */
    public String rule() {
        return standing() ? address.substring(RULE.length()) : null;
    }

    /** The same caller for a call rule {@code name} makes by itself. */
    public Caller standing(String name) {
        return new Caller(agent, RULE + name, requester, mind, scope, acts, bill);
    }

    /**
     * The people who asked for it: those whose request a mind's call serves ({@link #acts}), else its requester, who for a mind is
     * only the weakest of those who bound it; none: nobody asked.
     */
    public java.util.Set<UUID> askers() {
        java.util.Set<UUID> out = new java.util.LinkedHashSet<>();
        if (acts == null || acts.isEmpty()) {
            if (requester != null) out.add(requester);
        } else for (Actor a : acts) if (a.person() != null) out.add(a.person());
        return out;
    }

    /** The other agents whose words the call is on, each of which bounds it. */
    public java.util.Set<String> via() {
        java.util.Set<String> out = new java.util.TreeSet<>();
        if (acts != null) for (Actor a : acts) out.addAll(a.via());
        return out;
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

    /**
     * Whose share of the agent's calls and jobs this one counts in ({@link CallRate}, {@code work/Jobs}): the scope it acts
     * in, a mind that names none its own; "" for an agent that names none. It says where, never who, so it is a matter of
     * fairness alone: a caller naming many scopes still meets the agent's own ceiling.
     */
    public String share() {
        return scope != null ? scope : mind != null ? principal() : "";
    }

    public Caller withRequester(UUID player) {
        return new Caller(agent, address, player, mind, scope, acts, bill);
    }

    public Caller withMind(String name) {
        return new Caller(agent, address, requester, name, scope, acts, bill);
    }

    public Caller withScope(String path) {
        return new Caller(agent, address, requester, mind, path, acts, bill);
    }

    /** This caller, serving this request ({@code acts}), recorded as {@code player}'s. */
    public Caller withActs(java.util.List<Actor> by, UUID player) {
        return new Caller(agent, address, player, mind, scope, by == null ? null : java.util.List.copyOf(by), bill);
    }

    /** This caller, what its commands take being {@code by} (null: what they are read to take, from its own quotas). */
    public Caller billed(Bill by) {
        return new Caller(agent, address, requester, mind, scope, acts, by);
    }
}
