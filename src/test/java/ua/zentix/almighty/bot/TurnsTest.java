package ua.zentix.almighty.bot;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.work.Budget;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #654: bots stay inside the tick budget whatever they do (bots.ms_per_tick, docs/features/bots.md): 100 moving bots
 * whose ticks each cost far more than the budget allows must not hold the server thread, and every bot still gets
 * its turn. A fake clock stands for the server thread's time.
 */
class TurnsTest {
    private static final long MS = 1_000_000L;

    /** 100 bots, each tick 1 ms, a 10 ms budget: at most the budget plus one bot's tick per server tick. */
    @Test
    void botTicksStayWithinTheBudgetUnderOverrun() {
        List<Integer> bots = IntStream.range(0, 100).boxed().toList();
        long[] clock = {0};
        Turns turns = new Turns();
        Set<Integer> ticked = new HashSet<>();
        int serverTicks = 0;
        while (ticked.size() < bots.size()) {
            serverTicks++;
            long start = clock[0];
            Budget budget = new Budget(() -> clock[0], 10 * MS);
            int ran = turns.run(bots, budget::left, b -> {
                clock[0] += MS;
                ticked.add(b);
            });
            assertTrue(clock[0] - start <= 11 * MS, "one server tick spent " + (clock[0] - start) / MS + " ms on bots");
            assertTrue(ran <= 10, ran + " bots in one tick");
            assertTrue(serverTicks <= 10, "every bot ticks within ten server ticks");
        }
        assertEquals(10, serverTicks);
    }

    /** One bot's tick past the whole budget: that bot alone runs, and the next tick goes on from the next bot. */
    @Test
    void onlyOneRunsWhenABotTickExceedsTheBudget() {
        List<Integer> bots = List.of(0, 1, 2);
        long[] clock = {0};
        Turns turns = new Turns();
        List<Integer> order = new ArrayList<>();
        for (int t = 0; t < 6; t++) {
            Budget budget = new Budget(() -> clock[0], MS);
            assertEquals(1, turns.run(bots, budget::left, b -> {
                clock[0] += 60_000 * MS;
                order.add(b);
            }));
        }
        assertEquals(List.of(0, 1, 2, 0, 1, 2), order);
    }

    /** Within the budget every bot ticks every tick, each once, as a player's connection does. */
    @Test
    void everyBotTicksEachTickWhenTheBudgetHolds() {
        List<Integer> bots = List.of(0, 1, 2, 3);
        Turns turns = new Turns();
        for (int t = 0; t < 3; t++) {
            List<Integer> order = new ArrayList<>();
            assertEquals(4, turns.run(bots, () -> true, order::add));
            assertEquals(4, new HashSet<>(order).size());
        }
        assertEquals(0, turns.run(List.of(), () -> true, b -> {}));
    }

    /** The list shrinking between ticks (a bot left) never skips past the end or fails. */
    @Test
    void aShrinkingListKeepsTurning() {
        Turns turns = new Turns();
        List<Integer> seen = new ArrayList<>();
        int[] budget = {0};
        turns.run(List.of(0, 1, 2, 3, 4), () -> budget[0]-- > 0, seen::add);
        budget[0] = 2;
        turns.run(List.of(0, 1, 2, 3, 4), () -> budget[0]-- > 0, seen::add);
        assertEquals(List.of(0, 1, 2, 3), seen);
        turns.run(List.of(0, 1), () -> false, seen::add);
        assertEquals(0, seen.get(seen.size() - 1));
    }
}
