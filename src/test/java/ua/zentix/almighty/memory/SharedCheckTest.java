package ua.zentix.almighty.memory;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Rule 0, the one check code keeps on shared agreements (ADR-11, E7.7): a secret request's agreement is never shared,
 * not even with the players it names; everything else passes as written (a harness's own gate reads the words).
 */
class SharedCheckTest {
    static final Memory.Scope SERVER = Memory.Scope.SERVER, PLAYERS = Memory.Scope.PLAYERS, SELF = Memory.Scope.SELF;

    @Test
    void aSecretIsNeverShared() {
        for (Memory.Scope s : List.of(PLAYERS, SERVER)) {
            var r = SharedCheck.check("Prepare a diamond sword named Звёздочка for everyone", s, true);
            assertEquals(SELF, r.scope());
            assertEquals("secret request", r.why());
        }
        assertEquals(SELF, SharedCheck.check("anything", SELF, false).scope());
        assertNull(SharedCheck.check("anything", SELF, false).why());
    }

    @Test
    void otherwiseItPassesAsWritten() {
        for (Memory.Scope s : List.of(PLAYERS, SERVER)) {
            var r = SharedCheck.check("  Lena_xi201 may use Kostya's furnace  ", s, false);
            assertEquals(s, r.scope());
            assertEquals("Lena_xi201 may use Kostya's furnace", r.text());
            assertNull(r.why());
        }
    }
}
