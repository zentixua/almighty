package ua.zentix.almighty;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.rules.Declarative.Creator;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whose rules a caller lists and removes without undo.any ({@code rule list}, {@code rule.remove}): the same player, the
 * same agent unasked, and a mind's own rules whoever they were made for (06.12 session B9: a mind listed none of the
 * rules it had just made for its person, and could not remove them, unless it named that person).
 */
class RuleOwnershipTest {
    private final UUID alex = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @Test
    void aMindsOwnRulesAreItsOwn() {
        Creator madeForAlex = new Creator("gm", alex, "Alex").in("mind:companion/war");
        Creator unasked = new Creator("gm", null, null).in("mind:companion");
        assertTrue(Api.sameCreator(madeForAlex, unasked, "companion"), "the mind, unasked, owns the rule it made for Alex");
        assertTrue(Api.sameCreator(madeForAlex, new Creator("gm", bob, "Bob").in("mind:companion"), "companion"),
                "and while serving Bob");
        assertFalse(Api.sameCreator(madeForAlex, unasked.in("mind:judge"), "judge"), "another mind does not");
        assertFalse(Api.sameCreator(madeForAlex, new Creator("other", null, null).in("mind:companion"), "companion"),
                "a mind of the same name under another host agent does not");
        assertFalse(Api.sameCreator(Creator.OWNER, unasked, "companion"), "the owner's rules are nobody's below admin");
        // As before: the same player through any agent, the same agent unasked outside minds.
        assertTrue(Api.sameCreator(madeForAlex, new Creator("gm", alex, "Alex"), null));
        assertTrue(Api.sameCreator(new Creator("gm", null, null), new Creator("gm", null, null), null));
        assertFalse(Api.sameCreator(madeForAlex, new Creator("gm", null, null), null), "an agent unasked does not own Alex's rule");
    }
}
