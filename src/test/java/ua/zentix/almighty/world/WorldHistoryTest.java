package ua.zentix.almighty.world;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rows a query names. */
class WorldHistoryTest {
    private static final WorldHistory.Query BOX = new WorldHistory.Query("minecraft:overworld", new BlockPos(-3, -61, 5), new BlockPos(2, -57, 9),
            Instant.EPOCH, Instant.ofEpochSecond(9), new UUID(1, 2), "tnt");

    /** {@code without}: every other position of the box once, none of the places, and the rest of the query as it was. */
    @Test
    void withoutLeavesOutExactlyThePlaces() {
        Random random = new Random(7);
        for (int n = 0; n < 200; n++) {
            Set<Long> places = new HashSet<>();
            for (int k = n % 12; k > 0; k--) {
                // Some lie outside the box.
                places.add(BlockPos.asLong(-4 + random.nextInt(8), -62 + random.nextInt(7), 4 + random.nextInt(7)));
            }
            List<WorldHistory.Query> boxes = BOX.without(places);
            assertTrue(boxes.size() <= 6 * places.size() + 1, boxes.size() + " boxes for " + places.size());
            Set<Long> seen = new HashSet<>();
            for (WorldHistory.Query q : boxes) {
                assertEquals(new WorldHistory.Query(BOX.dim(), q.from(), q.to(), BOX.since(), BOX.until(), BOX.player(), BOX.source()), q);
                for (BlockPos p : BlockPos.betweenClosed(q.from(), q.to())) assertTrue(seen.add(p.asLong()), "twice: " + p);
            }
            Set<Long> wanted = new HashSet<>();
            for (BlockPos p : BlockPos.betweenClosed(BOX.from(), BOX.to())) if (!places.contains(p.asLong())) wanted.add(p.asLong());
            assertEquals(wanted, seen);
        }
    }

    @Test
    void withoutNothingIsTheSameQueryAndWithoutItsOnlyPlaceIsNone() {
        assertEquals(List.of(BOX), BOX.without(List.of()));
        BlockPos p = BOX.from();
        assertEquals(List.of(), BOX.at(p).without(List.of(p.asLong())));
    }
}
