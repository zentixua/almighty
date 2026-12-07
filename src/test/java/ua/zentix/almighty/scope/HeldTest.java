package ua.zentix.almighty.scope;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 06.12 P1: held work is told once per scope and person, while any of theirs is held there. */
class HeldTest {
    @Test
    void heldWorkIsToldOncePerScopeAndPerson() {
        Held held = new Held();
        List<Held.Item> told = new ArrayList<>();
        held.notice(told::add);
        UUID ann = UUID.randomUUID();
        held.hold(new Held.Item("rule", "guard", "agent:gm/for-ann", ann, "Ann", "no rules"));
        held.hold(new Held.Item("job", "7", "agent:gm/for-ann", ann, "Ann", "no build"));
        held.hold(new Held.Item("rule", "guard", "agent:gm/for-ann", ann, "Ann", "no rules any more"));
        assertEquals(1, told.size(), "two pieces in one scope, a reason updated: one notice");
        held.hold(new Held.Item("job", "8", "agent:gm/game", ann, "Ann", "no build"));
        assertEquals(2, told.size(), "another scope: told again");
        assertEquals(2, held.in("agent:gm/for-ann").size());
        assertEquals(3, held.in("agent:gm").size(), "a scope lists what is held below it");
        held.release("rule", "guard");
        held.hold(new Held.Item("rule", "guard", "agent:gm/for-ann", ann, "Ann", "no rules"));
        assertEquals(2, told.size(), "the job still held there: not told again");
        held.release("rule", "guard");
        held.release("job", "7");
        assertTrue(held.in("agent:gm/for-ann").isEmpty());
        held.hold(new Held.Item("job", "9", "agent:gm/for-ann", ann, "Ann", "no build"));
        assertEquals(3, told.size(), "all of it went on, then held anew: told anew");
    }
}
