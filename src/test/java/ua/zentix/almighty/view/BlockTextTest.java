package ua.zentix.almighty.view;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockTextTest {
    /** As many kinds as a box can hold have a sign each, none of them the signs of air and of what is not loaded. */
    @Test
    void everyKindOfAFullBoxHasASignOfItsOwn() {
        BlockText.Signs signs = new BlockText.Signs();
        assertEquals('s', signs.next("minecraft:stone"));
        assertEquals('S', signs.next("minecraft:sand"));
        Set<Character> seen = new HashSet<>(Set.of('s', 'S', '.', '?', '"'));
        for (int i = 2; i < BlockText.MAX_BLOCKS; i++) {
            char c = signs.next("mod:block_" + i);
            assertTrue(seen.add(c), "twice: " + c);
            assertFalse(Character.isSurrogate(c));
        }
    }
}
