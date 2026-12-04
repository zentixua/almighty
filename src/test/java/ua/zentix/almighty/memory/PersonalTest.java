package ua.zentix.almighty.memory;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An act the GM did for one player alone is personal in the memory's log, read from the effects its commands were
 * decided on (here built as the reader makes them; read on a real server in {@code GmEffectsGameTests.factsAndPrivacyReadTheParse}).
 */
class PersonalTest {
    private static Effect fx(String path, String kind, EffectTable.Target target, Object... args) {
        Map<String, Effect.Arg> a = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i += 2) a.put((String) args[i], (Effect.Arg) args[i + 1]);
        return new Effect(path, true, List.of(path.split("\\.")), path, kind, Set.of(), target, Map.of(), false, "minecraft:overworld", List.of(),
                ua.zentix.almighty.policy.ContentLimits.Amounts.NONE, 0, 1, null, 0, 0, null, List.of(), true, false, Map.of(), false, a);
    }

    private static Effect.Arg who(boolean self, int entities, String... players) {
        return new Effect.Arg("@x", false, new Effect.Who(self, List.of(players), 0, entities));
    }

    private static final EffectTable.Target SELF = EffectTable.Target.SELF, OTHERS = EffectTable.Target.OTHERS, NONE = EffectTable.Target.NONE;

    @Test
    void onlyActsAimedAtTheRequesterArePersonal() {
        for (Effect e : new Effect[]{fx("give", "self.items", SELF, "targets", who(true, 0)), fx("kill", "self.state", SELF),
                fx("teleport", "self.move", SELF, "location", Effect.Arg.place(0, 64, 0)), fx("title", "chat.reply", SELF, "targets", who(true, 0))}) {
            assertTrue(Personal.personal(List.of(e)), e.command());
        }
        assertTrue(Personal.personal(List.of(fx("give", "self.items", SELF), fx("effect.give", "self.state", SELF))), "every command theirs");
        // Another player, other entities beside them, an execute over others, nothing aimed at them, or no effects read.
        for (Effect e : new Effect[]{fx("give", "others.give", OTHERS, "targets", who(false, 0, "Bob")),
                fx("kill", "self.state", SELF, "targets", who(true, 2)), fx("clear", "self.items", SELF, "execute.as", who(true, 0, "Bob")),
                fx("time.set", "world.shared", NONE), fx("setblock", "blocks", NONE), fx("say", "chat.all", SELF)}) {
            assertFalse(Personal.personal(List.of(e)), e.command());
        }
        assertFalse(Personal.personal(List.of(fx("give", "self.items", SELF), fx("give", "others.give", OTHERS))), "one command for another");
        assertFalse(Personal.personal((List<Effect>) null), "not a command call");
        assertFalse(Personal.personal(List.of()), "nothing read");
    }
}
