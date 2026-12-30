package ua.zentix.almighty.platform;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataFilesTest {
    @TempDir
    Path dir;

    private static void failed(DataFiles.DataFile f, IOException e) {
        throw new AssertionError(f.source(), e);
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

    /** A file of a damaged zip opens and breaks on the way: the others are read, and it is named once. */
    @Test
    void aFileThatBreaksWhileReadDoesNotHideTheOthers() {
        InputStream broken = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("damaged");
            }
        };
        var pack = new PathPackResources(new PackLocationInfo("file/p", Component.literal("p"), PackSource.DEFAULT, Optional.empty()), dir);
        Map<ResourceLocation, Resource> files = Map.of(
                ResourceLocation.parse("x:almighty/t/a.json"), new Resource(pack, () -> broken),
                ResourceLocation.parse("x:almighty/t/b.json"), new Resource(pack, () -> new ByteArrayInputStream("two\n".getBytes(StandardCharsets.UTF_8))));
        ResourceManager packs = (ResourceManager) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ResourceManager.class},
                (self, method, args) -> files);
        List<DataFiles.DataFile> bad = new ArrayList<>();
        assertEquals(List.of(new DataFiles.DataFile("x:almighty/t/b.json", "b", "file/p", "two")),
                DataFiles.packs(packs, "almighty/t", ".json", (f, e) -> {
                    assertEquals("damaged", e.getMessage());
                    bad.add(f);
                }));
        assertEquals(List.of(new DataFiles.DataFile("x:almighty/t/a.json", "a", "file/p", null)), bad);
    }

    @Test
    void anEditIsSeenOnceAndNoSoonerThanTheNextLook() throws Exception {
        DataFiles.Watch watch = new DataFiles.Watch(".json");
        Files.writeString(dir.resolve("a.json"), "one");
        assertThrows(IllegalStateException.class, () -> watch.ifChanged(null, dir, 9_999, () -> {
            throw new IllegalStateException();
        }));
        assertTrue(changed(watch, 10_000), "never read yet: the load above failed");
        assertFalse(changed(watch, 20_000), "nothing changed");
        Files.writeString(dir.resolve("a.json"), "longer");
        assertFalse(changed(watch, 21_000), "looked at less than two seconds ago");
        assertTrue(changed(watch, 22_000));
        assertFalse(changed(watch, 30_000));
        Files.delete(dir.resolve("a.json"));
        assertTrue(changed(watch, 40_000), "a file that went");
    }

    private boolean changed(DataFiles.Watch watch, long now) {
        return watch.ifChanged(null, dir, now, () -> "read") != null;
    }
}
