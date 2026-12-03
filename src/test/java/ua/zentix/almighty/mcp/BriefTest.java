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

    /** The memory study's E4: a share the server kept as the player's own says so first; a shared one has no line. */
    @Test
    void aShareKeptOwnSaysSo() {
        assertEquals("kept as this player's own agreement (personal fact); not shared", Brief.of("memory.share", JsonParser.parseString(
                "{\"agreement\":\"a1\",\"scope\":\"self\",\"result\":\"kept as this player's own agreement (personal fact); not shared\"}")));
        assertEquals(null, Brief.of("memory.share", JsonParser.parseString("{\"agreement\":\"a2\",\"scope\":\"players\"}")));
    }
}
