package ua.zentix.almighty.mcp;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The summary line of a result. An explosive command's line promises no undo of its blasts: explosions are not
 * undoable (its result's {@code undoable} says {@code none}), so the line is the plain one.
 */
class BriefTest {
    @Test
    void explosiveCommandPromisesNoUndo() {
        String line = Brief.of("command", JsonParser.parseString("[{\"command\":\"say hi\",\"ok\":true},"
                + "{\"command\":\"summon tnt\",\"ok\":true,\"undoable\":\"none\"}]"));
        assertEquals("All 2 commands ran.", line);
        assertFalse(line.contains("undo"));
        assertEquals("The function ran (2 lines).", Brief.of("function", JsonParser.parseString("{\"function\":\"2 lines\",\"ok\":true}")));
    }

    /** While the logging mod is still writing, "nothing logged" is not the whole truth. */
    @Test
    void aLogStillBeingWrittenIsSaid() {
        assertEquals("Nothing logged there in that time; the newest may be missing.", Brief.of("history",
                JsonParser.parseString("{\"entries\":[],\"incomplete\":\"the newest may be missing\"}")));
    }
}
