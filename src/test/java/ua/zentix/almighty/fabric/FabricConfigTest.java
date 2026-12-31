package ua.zentix.almighty.fabric;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.platform.Setting;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The loading of the settings file on Fabric: a file from another version, or with a plain value where a section belongs, never keeps the server from starting. */
class FabricConfigTest {
    @Test
    void whatNobodyKnowsStopsNoStart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("almighty-common.toml");
        Files.writeString(file, "journal = 5\n[work]\njobs_per_worker = 8\njobs_per_scope = 9\n[dropped]\nsome_ms = 5\n");
        try {
            new FabricConfig(file, GmConfig.ALL);
            assertEquals(9, GmConfig.JOBS_PER_SCOPE.get());
            String now = Files.readString(file);
            assertTrue(now.contains("jobs_per_worker = 8") && now.contains("max_days") && !now.contains("journal = 5"), now);
        } finally {
            for (Setting<?> s : GmConfig.ALL) unbind(s);
        }
    }

    private static <T> void unbind(Setting<T> s) {
        s.bind(s::fallback, v -> { });
    }
}
