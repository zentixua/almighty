package ua.zentix.almighty.world;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.CommandZones;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsistencyTest {
    private static List<String> words(String... literals) {
        return Consistency.words(new CommandZones.Shape(List.of(literals), false, null, null, List.of(), null, null, null, null));
    }

    /** What execute runs is the command; a word "run" of a command's own (a mod's /arena run) is not execute's. */
    @Test
    void theCommandItselfIsPastExecute() {
        assertEquals(List.of("fill"), words("fill"));
        assertEquals(List.of("team", "add"), words("execute", "as", "run", "execute", "at", "run", "team", "add"));
        assertEquals(List.of("arena", "run"), words("arena", "run"));
        assertEquals(List.of("arena", "run"), words("execute", "as", "run", "arena", "run"));
        assertEquals(List.of("execute", "run"), words("execute", "run"));
    }
}
