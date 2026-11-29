package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /gm mute} is kept with the world, per player. */
class MutesTest {
    @Test
    void mutePersistsPerPlayer(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("almighty").resolve("mutes.json");
        UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
        Mutes m = new Mutes(file);
        assertTrue(m.set(alex, true));
        assertFalse(m.set(alex, true), "already muted");
        Mutes again = new Mutes(file);
        assertTrue(again.muted(alex));
        assertFalse(again.muted(bob));
        assertTrue(again.set(alex, false));
        assertFalse(new Mutes(file).muted(alex));
    }

    @Test
    void anUnreadableFileMutesNobody(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("mutes.json");
        Files.writeString(file, "{not json");
        assertFalse(new Mutes(file).muted(UUID.randomUUID()));
    }
}
