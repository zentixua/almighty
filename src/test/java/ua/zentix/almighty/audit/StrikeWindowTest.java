package ua.zentix.almighty.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
}
