package ua.zentix.almighty.memory;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An act the GM did for one player alone is personal in the memory's log (moved from the requester questions, E1.5). */
class PersonalTest {
    private static JsonObject cmd(String command) {
        JsonObject p = new JsonObject();
        p.addProperty("commands", command);
        return p;
    }

    @Test
    void onlyActsAimedAtTheRequesterArePersonal() {
        Personal.players(n -> n.equalsIgnoreCase("Bob") || n.equalsIgnoreCase("Jo") || n.equalsIgnoreCase(".Steve"));
        UUID me = UUID.randomUUID();
        try {
            for (String c : new String[] {"give @s diamond 1", "give Alex diamond 1", "effect give @s speed", "tp @s 0 64 0", "kill " + me}) {
                assertTrue(Personal.personal("command", cmd(c), "Alex", me), c);
            }
            // Another player in any spelling (quoted, short, Floodgate, a UUID), a selector, execute on, or not a self command.
            for (String c : new String[] {"give Bob diamond 1", "kill \"Bob\"", "clear Jo", "kill .Steve", "kill 69a79f4-44e9-4726-a5be-fca90e38aaf5",
                    "execute as @a run clear", "execute on passengers run kill @s", "time set day", "setblock 0 64 0 stone"}) {
                assertFalse(Personal.personal("command", cmd(c), "Alex", me), c);
            }
            assertFalse(Personal.personal("build", new JsonObject(), "Alex", me), "not a command");
        } finally {
            Personal.players(n -> true);
        }
    }
}
