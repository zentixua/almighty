package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.ContentLimits;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** E1.5, E1.6: the owner's confirm_first (and ask_admin) is met by an effect kind, or by a command name written before kinds (aliases resolved). */
class ConfirmFirstTest {
    private static Effect effect(String command, List<String> path, String kind, Set<String> also) {
        return new Effect(command, true, path, path.get(0), kind, also, EffectTable.Target.OTHERS, Map.of(), false,
                "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
    }

    /** Only effect kinds match (PURGE-345: a command name is a mistake the policy names, never matched). */
    @Test
    void kindsMatch() {
        Effect tp = effect("tp Bob", List.of("teleport", "targets"), "others.move", Set.of());
        assertEquals("others.move", Effects.listed(Set.of("others.move"), List.of(tp)), "an effect kind");
        assertNull(Effects.listed(Set.of("tp", "teleport"), List.of(tp)), "command names do not match");
        Effect give = effect("minecraft:give Bob diamond", List.of("give"), "others.give", Set.of("spawn"));
        assertEquals("spawn", Effects.listed(Set.of("spawn"), List.of(tp, give)), "a kind beside the main one");
        assertNull(Effects.listed(Set.of("world.rules", "build"), List.of(tp, give)), "nothing listed it");
        assertNull(Effects.listed(Set.of(), List.of(tp)));
    }
}
