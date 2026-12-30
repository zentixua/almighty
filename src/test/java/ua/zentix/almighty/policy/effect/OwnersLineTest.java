package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Tickets;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The owner's line (hard limits, EffectDecisions.asked): a call is a person's request only when its ticket and every
 * voice riding with it carry one. A mind turn that mixes the owner's line with nobody's words (a rule's note, a named
 * mob's death message) is not the owner's request, so the owner's kinds stay refused.
 */
class OwnersLineTest {
    private static final Tickets.Ticket OWNER = new Tickets.Ticket("t1", UUID.randomUUID(), "Owner", "gm", 1, 0, true);

    private static Gate.Rights rights(Tickets.Ticket t, List<Gate.Rights> with) {
        return new Gate.Rights("gm", Role.OWNER, Role.OWNER, t, null, with, null);
    }

    @Test
    void aPersonsLineAlone() {
        assertTrue(EffectDecisions.asked(rights(OWNER, List.of())));
    }

    @Test
    void nobodysWordsRidingWithTheOwnersLine() {
        assertFalse(EffectDecisions.asked(rights(OWNER, List.of(rights(null, List.of())))));
        assertTrue(EffectDecisions.asked(rights(OWNER, List.of(rights(OWNER, List.of())))));
    }

    @Test
    void noTicket() {
        assertFalse(EffectDecisions.asked(rights(null, List.of())));
    }
}
