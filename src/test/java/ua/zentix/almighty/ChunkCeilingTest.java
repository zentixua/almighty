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
    void ceilingIsHalfTheHeap() {
        long expected = Math.max(1500, Math.min(1_000_000, Runtime.getRuntime().maxMemory() / 2 / GmConfig.CHUNK_BYTES));
        assertEquals(expected, GmConfig.CHUNK_CEILING);
    }

    @Test
    void defaultStaysWithinTheCeiling() {
        assertTrue(GmConfig.MAX_CHUNKS.get() <= GmConfig.CHUNK_CEILING, "default " + GmConfig.MAX_CHUNKS.get());
    }
}
