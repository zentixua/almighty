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

/** What recent calls were decided on is kept for their receipts, bounded by calls and by what each keeps. */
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
        JsonObject p = new JsonObject();
        p.addProperty("commands", "kill");
        assertEquals("kill (Alex)", Facts.english(Facts.of("command", p, d.facts(DecidedCalls.MAX + 10))));
    }

    @Test
    void aFunctionsLinesAddUp() {
        DecidedCalls d = new DecidedCalls();
        d.record(7, List.of(fx("give", "self.items", EffectTable.Target.SELF)), "Alex");
        d.record(7, List.of(fx("give", "others.give", EffectTable.Target.OTHERS)), "Alex");
        assertEquals(1, d.size(), "one call, its lines together");
        d.record(0, List.of(fx("give", "self.items", EffectTable.Target.SELF)), "Alex");
        assertEquals(1, d.size(), "no change, nothing kept");
    }

    /** #774: reads and chat are no act; one line that does more is, and so are commands nobody decided and any other call. */
    @Test
    void aCallActedOnlyWhenItDidMoreThanLook() {
        DecidedCalls d = new DecidedCalls();
        d.record(1, List.of(fx("data", Effect.READ, EffectTable.Target.NONE), fx("tellraw", "chat.reply", EffectTable.Target.SELF)), "Alex");
        d.done(1, true);
        assertFalse(d.acted(1));
        d.record(1, List.of(fx("playsound", "self.state", EffectTable.Target.SELF)), "Alex");
        assertFalse(d.acted(1), "decided, not yet run");
        d.done(1, true);
        assertTrue(d.acted(1));
        d.done(2, true);
        assertTrue(d.acted(2), "in-process commands are decided by nothing");
        assertNull(d.facts(2));
        d.done(3, false);
        assertTrue(d.acted(3));
        assertFalse(d.acted(4));
    }
}
