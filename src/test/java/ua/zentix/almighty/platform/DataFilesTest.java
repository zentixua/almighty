package ua.zentix.almighty.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataFilesTest {
    @TempDir
    Path dir;

    private static void failed(String source, IOException e) {
        throw new AssertionError(source, e);
    }

    @Test
    void theOwnersFilesByNameOfTheirKindOnly() throws Exception {
        Files.writeString(dir.resolve("b.json"), "two");
        Files.writeString(dir.resolve("a.json"), "one");
        Files.writeString(dir.resolve("a.json.bak"), "not ours");
        Files.createDirectory(dir.resolve("c.json"));
        assertEquals(List.of(new DataFiles.DataFile("config:a.json", "a", null, "one"), new DataFiles.DataFile("config:b.json", "b", null, "two")),
                DataFiles.owners(dir, ".json", DataFilesTest::failed));
        assertEquals(List.of(), DataFiles.owners(dir.resolve("absent"), ".json", DataFilesTest::failed));
        assertEquals(List.of(), DataFiles.owners(null, ".json", DataFilesTest::failed));
    }

    @Test
    void anEditIsSeenOnceAndNoSoonerThanTheNextLook() throws Exception {
        DataFiles.Watch watch = new DataFiles.Watch(".json");
        Files.writeString(dir.resolve("a.json"), "one");
        assertTrue(watch.changed(null, dir, 10_000), "never read yet");
        assertFalse(watch.changed(null, dir, 20_000), "nothing changed");
        Files.writeString(dir.resolve("a.json"), "longer");
        assertFalse(watch.changed(null, dir, 21_000), "looked at less than two seconds ago");
        assertTrue(watch.changed(null, dir, 22_000));
        assertFalse(watch.changed(null, dir, 30_000));
        Files.delete(dir.resolve("a.json"));
        assertTrue(watch.changed(null, dir, 40_000), "a file that went");
    }
}
