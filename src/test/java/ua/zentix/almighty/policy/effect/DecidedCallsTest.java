package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Facts;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What recent calls were decided on is kept for their receipts and the memory, bounded by calls and by what each keeps. */
class DecidedCallsTest {
    private static Effect fx(String path, String kind, EffectTable.Target target) {
        return new Effect(path, true, List.of(path), path, kind, Set.of(), target, Map.of(), false, "minecraft:overworld", List.of(),
                ua.zentix.almighty.policy.ContentLimits.Amounts.NONE, 0, 1, null);
    }

    @Test
    void keepsTheNewestCallsAndEvictsAtItsBound() {
        DecidedCalls d = new DecidedCalls();
        for (long change = 1; change <= DecidedCalls.MAX + 10; change++) d.record(change, List.of(fx("kill", "self.state", EffectTable.Target.SELF)), "Alex");
        assertEquals(DecidedCalls.MAX, d.size());
        assertNull(d.facts(1), "the oldest went first");
        assertFalse(d.personal(1), "unknown is not personal");
        assertTrue(d.personal(DecidedCalls.MAX + 10));
        JsonObject p = new JsonObject();
        p.addProperty("commands", "kill");
        assertEquals("kill (Alex)", Facts.english(Facts.of("command", p, d.facts(DecidedCalls.MAX + 10))));
    }

    @Test
    void aFunctionsLinesAddUpAndOneForAnotherIsNotPersonal() {
        DecidedCalls d = new DecidedCalls();
        d.record(7, List.of(fx("give", "self.items", EffectTable.Target.SELF)), "Alex");
        assertTrue(d.personal(7));
        d.record(7, List.of(fx("give", "others.give", EffectTable.Target.OTHERS)), "Alex");
        assertFalse(d.personal(7), "a later line for another");
        d.record(0, List.of(fx("give", "self.items", EffectTable.Target.SELF)), "Alex");
        assertEquals(1, d.size(), "no change, nothing kept");
    }
}
