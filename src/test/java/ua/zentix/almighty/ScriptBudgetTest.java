package ua.zentix.almighty;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 06.12 session B2: a script run past its cap (a Java call the deadline cannot stop) is said in the result as
 * {@code over_budget}, with what to use instead; a run within its cap, or a few ms over by the clock's grain, is not.
 */
class ScriptBudgetTest {
    @Test
    void aRunPastItsCapIsSaid() {
        assertNull(Api.overBudget(900_000_000L, 1000), "within the cap");
        assertNull(Api.overBudget(1_040_000_000L, 1000), "a few ms over is the clock's grain");
        String over = Api.overBudget(26_900_000_000L, 10_000);
        assertNotNull(over);
        assertTrue(over.contains("26900 ms against its 10000 ms cap") && over.contains("job") && !over.contains("file"), over);
    }
}
