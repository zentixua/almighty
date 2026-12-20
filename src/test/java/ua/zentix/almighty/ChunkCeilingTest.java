package ua.zentix.almighty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * work.max_chunks follows the heap (docs/reference/configuration.md): half of it at {@link GmConfig#CHUNK_BYTES} a
 * chunk, never below the default 1500.
 */
class ChunkCeilingTest {
    @Test
    void ceilingIsHalfTheHeapWithinItsBounds() {
        long half = Runtime.getRuntime().maxMemory() / 2 / GmConfig.CHUNK_BYTES;
        assertTrue(GmConfig.CHUNK_CEILING >= 1500 && GmConfig.CHUNK_CEILING <= 1_000_000, "ceiling " + GmConfig.CHUNK_CEILING);
        if (half >= 1500 && half <= 1_000_000) assertEquals(half, GmConfig.CHUNK_CEILING);
        assertTrue(GmConfig.MAX_CHUNKS.get() <= GmConfig.CHUNK_CEILING, "default " + GmConfig.MAX_CHUNKS.get());
    }
}
