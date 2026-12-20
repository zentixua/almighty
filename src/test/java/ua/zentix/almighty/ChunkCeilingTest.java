package ua.zentix.almighty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * work.max_chunks follows the heap (docs/reference/configuration.md): half of it at {@link GmConfig#CHUNK_BYTES} a
 * chunk, and its default never sits above that ceiling on a small heap.
 */
class ChunkCeilingTest {
    @Test
    void ceilingIsHalfTheHeap() {
        long expected = Math.max(9, Math.min(1_000_000, Runtime.getRuntime().maxMemory() / 2 / GmConfig.CHUNK_BYTES));
        assertEquals(expected, GmConfig.CHUNK_CEILING);
        assertTrue((long) GmConfig.CHUNK_CEILING * GmConfig.CHUNK_BYTES <= Math.max(9 * GmConfig.CHUNK_BYTES,
                Runtime.getRuntime().maxMemory() / 2), "the ceiling's chunks fit in half the heap");
    }

    @Test
    void defaultStaysWithinTheCeiling() {
        assertTrue(GmConfig.MAX_CHUNKS.get() <= GmConfig.CHUNK_CEILING, "default " + GmConfig.MAX_CHUNKS.get());
    }
}
