package ua.zentix.almighty.packs;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * G99 (hard-limits proposal): a GM pack may hold start-up data, which acts at the next start and is the owner's code
 * kind (docs/reference/permission-nodes.md, almighty.packs.write); what vanilla's reload replaces live is not.
 */
class StartUpDataTest {
    @Test
    void startUpDataIsTold() {
        for (String p : new String[]{"data/minecraft/dimension_type/overworld.json", "data/x/worldgen/biome/b.json",
                "data/minecraft/tags/worldgen/biome/is_ocean.json", "data/x/enchantment/e.json"}) {
            assertTrue(DataPacks.startUp(p), p);
        }
        for (String p : new String[]{"data/x/function/f.mcfunction", "data/x/recipe/r.json", "data/x/tags/block/b.json",
                "data/x/loot_table/l.json"}) {
            assertFalse(DataPacks.startUp(p), p);
        }
    }

    @Test
    void theFenceLetsStartUpDataThrough() {
        assertNull(DataPacks.fenced("{\"files\":{\"data/x/worldgen/biome/b.json\":\"{}\"}}"));
        assertTrue(DataPacks.fenced("{\"files\":{\"data/almighty/tags/block/never_build.json\":\"{}\"}}") != null);
    }
}
