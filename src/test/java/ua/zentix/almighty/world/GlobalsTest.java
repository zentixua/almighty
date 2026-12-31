package ua.zentix.almighty.world;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Many steps of one setting as one record ({@link Globals#then}): a rule that sets the time every tick leaves two, not a thousand. */
class GlobalsTest {
    private static Globals.Recorded time(String after, String... restore) {
        return new Globals.Recorded("time", after, List.of(restore));
    }

    @Test
    void theClockRunsOnBetweenTwoSteps() {
        // Set to 13000 at game time 100 (a record of its own); at 120, when it is 13020, to 1000; at 130, when it is 1010, to 5.
        Globals.Recorded second = Globals.then(time("13000/100"), time("13020/120", "time set 13020"), "1000/120");
        assertEquals(time("1000/120", "time set 13020"), second);
        assertEquals(time("5/130", "time set 13030"), Globals.then(second, time("1010/130", "time set 1010"), "5/130"), "ten ticks ran in between");
        assertEquals(time("5/130", "time set 13020"), Globals.then(second, time("1000/130", "time set 1000"), "5/130"), "none ran: the cycle is off");
        assertNull(Globals.then(second, time("7000/130", "time set 7000"), "5/130"), "somebody set it in between");
    }

    @Test
    void anotherSettingIsTheSameValueOrSomebodyElses() {
        var held = new Globals.Recorded("difficulty", "hard", List.of());
        var before = new Globals.Recorded("difficulty", "hard", List.of("difficulty hard"));
        assertEquals(new Globals.Recorded("difficulty", "easy", List.of("difficulty hard")), Globals.then(held, before, "easy"));
        assertNull(Globals.then(held, new Globals.Recorded("difficulty", "normal", List.of("difficulty normal")), "easy"));
    }
}
