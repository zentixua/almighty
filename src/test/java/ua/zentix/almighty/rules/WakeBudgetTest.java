package ua.zentix.almighty.rules;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** E5.4: a rule's wakes over a sliding hour; the 11th within an hour with a budget of 10 is refused (the rule turns off). */
class WakeBudgetTest {
    @Test
    void theEleventhWakeInAnHourIsRefused() {
        WakeBudget b = new WakeBudget();
        for (int i = 0; i < 10; i++) assertTrue(b.take(1_000L * i, 10), "wake " + (i + 1));
        assertFalse(b.take(20_000L, 10), "the 11th within the hour");
        assertEquals(10, b.used(20_000L), "a refused wake is not counted");
        assertTrue(b.take(WakeBudget.HOUR_MS + 500L, 10), "an hour after the first, one slot is free again");
        assertFalse(new WakeBudget().take(0, 0), "a budget of 0: no wake at all");
    }
}
