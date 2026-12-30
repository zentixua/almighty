package ua.zentix.almighty.building;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PlacesTest {
    /** It answers as one map of all positions would, below zero and across sections too, also where a section was asked for before it had any. */
    @Test
    void answersAsOneMapWould() {
        Places places = new Places(-1);
        Map<Long, Integer> plain = new HashMap<>();
        Random random = new Random(7);
        for (int i = 0; i < 20_000; i++) {
            long pos = BlockPos.asLong(random.nextInt(48) - 24, random.nextInt(40) - 20, random.nextInt(48) - 24);
            assertEquals(plain.getOrDefault(pos, -1), places.get(pos));
            if (random.nextBoolean()) continue;
            Integer had = plain.put(pos, i);
            assertEquals(had == null ? -1 : had, places.put(pos, i));
        }
    }
}
