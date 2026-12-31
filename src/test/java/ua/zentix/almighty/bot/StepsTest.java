package ua.zentix.almighty.bot;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.flow.Flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A bot's program as given: a step is one action with its own fields. */
class StepsTest {
    private static Flow<Program.Leaf> parse(String json) throws RpcException {
        return Program.parse(JsonParser.parseString(json).getAsJsonArray());
    }

    /** Two actions in one step, or a field the action does not take, are refused: one of them would silently not happen. */
    @Test
    void aStepIsOneAction() throws RpcException {
        for (String[] bad : new String[][] {
                {"{\"look_at\": [1, 2, 3], \"click\": \"use\"}", "does not take click"},
                {"{\"wait\": 5, \"hold\": \"forward\"}", "hold does not go with wait"},
                {"{\"click\": \"use\", \"times\": 3}", "does not take times"},
                {"{\"walk_to\": [1, 2], \"speed\": 2}", "does not take speed"}}) {
            RpcException e = assertThrows(RpcException.class, () -> parse("[" + bad[0] + "]"), bad[0]);
            assertEquals(400, e.status());
            assertTrue(e.getMessage().startsWith("actions.0: " + bad[1]), e.getMessage());
        }
        assertEquals(6, parse("[{\"look_at\": \"Alex\"}, {\"click\": \"use\", \"at\": [1, 2, 3]}, {\"hold\": \"forward\", \"ticks\": 20}, {\"release\": \"all\"},"
                + "{\"pick\": \"minecraft:stone\", \"count\": 2}, {\"walk_to\": \"Alex\", \"follow\": true, \"sprint\": true, \"within\": 2, \"max_ticks\": 40}]").steps().size());
    }
}
