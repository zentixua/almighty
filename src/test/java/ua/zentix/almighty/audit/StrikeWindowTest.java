package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Strike windows (feedback F8): an untagged blast belongs to the change whose window holds its centre, only within
 * the window's reach and lifetime and dimension, the newest window first; a revert closes the change's windows.
 */
class StrikeWindowTest {
    @Test
    void windowHoldsBlastsNearItForItsLifetime(@TempDir Path dir) {
        Journal j = new Journal(dir);
        j.strike(5, "minecraft:overworld", 100, 200);
        assertEquals(5, j.strikeAt("minecraft:overworld", 100 + Journal.STRIKE_REACH, 200));
        assertEquals(0, j.strikeAt("minecraft:overworld", 101 + Journal.STRIKE_REACH, 200), "beyond the reach");
        assertEquals(0, j.strikeAt("minecraft:the_nether", 100, 200), "another dimension");
        j.strike(7, "minecraft:overworld", 110, 200);
        assertEquals(7, j.strikeAt("minecraft:overworld", 105, 200), "the newest window wins");
        for (int t = 0; t <= Journal.STRIKE_TICKS; t++) j.flush();
        assertEquals(0, j.strikeAt("minecraft:overworld", 100, 200), "expired");
    }

    @Test
    void revertClosesTheWindow(@TempDir Path dir) {
        Journal j = new Journal(dir);
        j.strike(5, "minecraft:overworld", 0, 0);
        j.reverting(5, true);
        assertEquals(0, j.strikeAt("minecraft:overworld", 0, 0));
        j.strike(5, "minecraft:overworld", 0, 0);
        assertEquals(0, j.strikeAt("minecraft:overworld", 0, 0), "no new window while it is reverted");
    }

    /** A change that opened a window but wrote nothing stays listed and readable, so a later strike has a change to join. */
    @Test
    void anEmptyStrikeChangeIsKept(@TempDir Path dir) throws Exception {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "command", null);
        c.keep();
        c.release();
        JsonObject meta = j.describe(c.id);
        assertNotNull(meta, "kept in the index");
        assertEquals(0, meta.get("positions").getAsLong());
        assertEquals(0, j.read(c.id, t -> null).size());
        Journal.Change plain = j.begin("gm", "command", null);
        plain.release();
        assertEquals(null, j.describe(plain.id), "an empty change without a window is dropped as before");
    }

    /** The area of what a change's blast did later joins its own: chunks while few, then one box over both. */
    @Test
    void afterwardsAreasMerge() {
        long a = 1L | (2L << 32), b = 3L | (4L << 32);
        JsonArray have = JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"chunks\":[" + a + "],\"claimed\":[" + a + "]}]").getAsJsonArray();
        JsonArray more = JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"chunks\":[" + b + "]},{\"dim\":\"minecraft:the_nether\",\"chunks\":[" + a + "]}]").getAsJsonArray();
        JsonArray m = Journal.mergeAreas(have, more);
        assertEquals(2, m.size());
        JsonObject over = m.get(0).getAsJsonObject();
        assertEquals(2, over.getAsJsonArray("chunks").size());
        assertEquals(1, over.getAsJsonArray("claimed").size());
        JsonArray big = JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"box\":[-10,-10,0,0]}]").getAsJsonArray();
        JsonObject boxed = Journal.mergeAreas(have, big).get(0).getAsJsonObject();
        assertTrue(boxed.has("box") && !boxed.has("chunks"), boxed.toString());
        assertEquals("[-10,-10,1,2]", boxed.getAsJsonArray("box").toString());
    }
}
