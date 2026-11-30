package ua.zentix.almighty.mcp;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The summary line of a command result (feedback F8a, answered by F8): an explosive command says once what its undo
 * covers, read from the result's {@code explosions} field, never from the command's text.
 */
class BriefTest {
    @Test
    void explosiveSaysWhatUndoCovers() {
        String line = Brief.of("command", JsonParser.parseString("[{\"command\":\"say hi\",\"ok\":true},"
                + "{\"command\":\"summon tnt\",\"ok\":true,\"explosions\":{\"undo\":true,\"within\":48,\"seconds\":120}}]"));
        assertEquals("All 2 commands ran. Its explosion damage within 48 blocks over the next 2 minutes is part of this change: undo reverts it.", line);
        String fn = Brief.of("function", JsonParser.parseString("{\"function\":\"2 lines\",\"ok\":true,\"explosions\":{\"undo\":false}}"));
        assertTrue(fn.endsWith("Explosion damage from it cannot be undone."), fn);
    }

    @Test
    void plainCommandSaysNothingOfExplosions() {
        String line = Brief.of("command", JsonParser.parseString("[{\"command\":\"summon tnt\",\"ok\":true}]"));
        assertEquals("The command ran.", line);
        assertFalse(line.contains("xplosion"));
    }
}
