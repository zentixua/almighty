package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.ContentLimits;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** E1.5: the owner's confirm_first is met by an effect kind, or by a command name written before kinds (aliases resolved). */
class ConfirmFirstTest {
    private static Effect effect(String command, List<String> path, String kind, Set<String> also) {
        return new Effect(command, true, path, path.get(0), kind, also, EffectTable.Target.OTHERS, Map.of(), false,
                "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
    }

    @Test
    void kindsAndCommandNamesMatch() {
        Effect tp = effect("tp Bob", List.of("teleport", "targets"), "others.move", Set.of());
        assertEquals("others.move", Effects.confirmFirst(Set.of("others.move"), List.of(tp)), "an effect kind");
        assertEquals("tp", Effects.confirmFirst(Set.of("tp"), List.of(tp)), "the name as typed");
        assertEquals("teleport", Effects.confirmFirst(Set.of("teleport"), List.of(tp)), "the alias resolved");
        Effect give = effect("minecraft:give Bob diamond", List.of("give"), "others.give", Set.of("spawn"));
        assertEquals("spawn", Effects.confirmFirst(Set.of("spawn"), List.of(tp, give)), "a kind beside the main one");
        assertEquals("give", Effects.confirmFirst(Set.of("give"), List.of(give)), "a namespaced command's name");
        Effect chained = effect("execute as @s run tp Bob", List.of("teleport", "targets"), "others.move", Set.of());
        assertEquals("tp", Effects.confirmFirst(Set.of("tp"), List.of(chained)), "a name under execute (review)");
        assertNull(Effects.confirmFirst(Set.of("world.rules", "build"), List.of(tp, give)), "nothing listed it");
        assertNull(Effects.confirmFirst(Set.of(), List.of(tp)));
    }
}
