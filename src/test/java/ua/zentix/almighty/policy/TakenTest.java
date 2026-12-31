package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** limits.md, Quotas: an amount on any effect kind, written beside the others in policy.toml and a profile. */
class TakenTest {
    private static Effect effect(String kind, Set<String> also, int others, int forks) {
        Map<UUID, String> who = new java.util.HashMap<>();
        for (int i = 0; i < others; i++) who.put(UUID.randomUUID(), "p" + i);
        return new Effect("x", true, List.of("x"), "x", kind, also, EffectTable.Target.OTHERS, who, false, "minecraft:overworld", List.of(),
                ContentLimits.Amounts.NONE, 0, forks, null);
    }

    @Test
    void aKindIsCountedForEachRunOrPlayer() {
        Taken t = Taken.of(List.of(effect("others.move", Set.of(), 5, 1), effect("others.move", Set.of("chat.all"), 5, 5), effect("read", Set.of(), 1, 9)));
        assertEquals(Map.of("others.move", 10L, "chat.all", 5L), t.times(), "tp @a is as many moves as execute as @a run tp @s; a look is none");
        assertEquals(Map.of("world.explosive", 3L), Taken.of(List.of(effect("world.explosive", Set.of(), 0, 3))).times());
        assertEquals(Map.of(), Taken.once("blocks", ContentLimits.Amounts.NONE, 0).times(), "blocks are counted as blocks");
    }

    private static String refused(String quotas) {
        return assertThrows(Policy.Invalid.class, () -> Policy.parse("preset = \"friends\"\n[quotas]\n" + quotas)).getMessage();
    }

    @Test
    void anOwnerWritesItInThePolicy() throws Exception {
        assertEquals(Map.of("others.move", 5L), Policy.parse("preset = \"friends\"\n[quotas]\n\"others.move\" = 5").numbers().kinds());
        assertTrue(refused("others.move = 5").contains("in quotes: \"others."), refused("others.move = 5"));
        assertTrue(refused("\"blocks\" = 5").contains("build_blocks"));
        assertTrue(refused("\"read\" = 5").contains("unknown key read"));
        assertTrue(refused("\"others.move\" = -1").contains("0 or more"));
    }

    @Test
    void raisingOrDroppingItIsAGrant() throws Exception {
        Policy none = Policy.parse("preset = \"friends\""), five = Policy.parse("preset = \"friends\"\n[quotas]\n\"others.move\" = 5"),
                nine = Policy.parse("preset = \"friends\"\n[quotas]\n\"others.move\" = 9");
        assertNull(PolicyEdits.grants(none, five), "a new bound only restricts");
        assertNull(PolicyEdits.grants(nine, five));
        assertNotNull(PolicyEdits.grants(five, nine));
        assertNotNull(PolicyEdits.grants(five, none));
    }
}
