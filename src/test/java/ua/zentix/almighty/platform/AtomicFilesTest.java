package ua.zentix.almighty.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** {@link AtomicFiles}: a file is replaced whole or not at all, nothing is left beside it, and a secret is owner-only. */
class AtomicFilesTest {
    @TempDir
    Path dir;

    @Test
    void replacesWholeAndLeavesNothingBeside() throws IOException {
        Path f = dir.resolve("a/b/file.json");
        AtomicFiles.write(f, "first");
        AtomicFiles.write(f, "second ✓");
        assertEquals("second ✓", Files.readString(f, StandardCharsets.UTF_8));
        try (Stream<Path> files = Files.list(f.getParent())) {
            assertEquals(1, files.count(), "no temporary file is left");
        }
    }

    @Test
    void aFailedWriteKeepsTheOldFile() throws IOException {
        Path f = dir.resolve("file.txt");
        AtomicFiles.write(f, "kept");
        assertThrows(IOException.class, () -> AtomicFiles.write(f, false, out -> {
            out.write("half".getBytes(StandardCharsets.UTF_8));
            throw new IOException("disk full");
        }));
        assertEquals("kept", Files.readString(f));
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(1, files.count(), "the temporary file is removed");
        }
    }

    @Test
    void secretsAreOwnerOnly() throws IOException {
        Path f = dir.resolve("token");
        AtomicFiles.writeSecret(f, "s3cret\n");
        assertEquals("s3cret\n", Files.readString(f));
        try {
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)));
        } catch (UnsupportedOperationException windows) {
            // No POSIX permissions here: nothing to check.
        }
    }
}
