package ua.zentix.almighty.platform;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** {@link Uuids#parse}: a UUID as written, or null, never an exception. */
class UuidsTest {
    @Test
    void parses() {
        UUID id = UUID.fromString("a1a1a1a1-0000-4000-8000-a1a1a1a1a1a1");
        assertEquals(id, Uuids.parse(id.toString()));
        assertEquals(id, Uuids.parse(" " + id + "\n"), "blanks around it");
        assertEquals(new UUID(0, 1), Uuids.parse("0-0-0-0-1"), "groups without leading zeros, as the game reads them");
        assertNull(Uuids.parse("Steve"));
        assertNull(Uuids.parse(""));
        assertNull(Uuids.parse(null));
    }
}
