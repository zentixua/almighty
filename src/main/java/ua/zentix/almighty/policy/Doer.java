package ua.zentix.almighty.policy;

import ua.zentix.almighty.bridge.Caller;

import java.util.Set;
import java.util.UUID;

/**
 * Who stands behind what acts later or with no call of its own: a rule, a program of a bot or on a client, a job, a mob a change summoned. The
 * {@code agent}, the {@code player} it was asked for (null: nobody, the agent at its floor), the {@code mind} that made it (null: none) and
 * {@code via}, the other agents the request came through, each of which may make it less. Whoever makes a lasting thing keeps this with it,
 * and {@link Gate#rights(Doer)} is the one place that says what it may do, read at each use.
 */
public record Doer(String agent, UUID player, String mind, Set<String> via) {
    public Doer {
        via = via == null ? Set.of() : Set.copyOf(via);
    }

    /** An agent for a person (null: unasked), by nobody else's words. */
    public Doer(String agent, UUID player) {
        this(agent, player, null, Set.of());
    }

    /** Whoever a call acts for. */
    public static Doer of(Caller c) {
        return new Doer(c.name(), c.requester(), c.mind(), c.via());
    }
}
