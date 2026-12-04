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
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    @Test
    void aReplacedFileKeepsItsMode() throws IOException {
        Path f = dir.resolve("shared.json");
        AtomicFiles.write(f, "first");
        try {
            Files.setPosixFilePermissions(f, PosixFilePermissions.fromString("rw-rw-r--"));
        } catch (UnsupportedOperationException windows) {
            return;
        }
        AtomicFiles.write(f, "second");
        assertEquals("rw-rw-r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)), "the owner's mode stays");
        assertEquals("second", Files.readString(f));
    }

    @Test
    void aNewFileIsNotForcedOwnerOnly() throws IOException {
        Path f = dir.resolve("new.json");
        AtomicFiles.write(f, "x");
        String mode;
        try {
            mode = PosixFilePermissions.toString(Files.getPosixFilePermissions(f));
        } catch (UnsupportedOperationException windows) {
            return;
        }
        // The usual rw-r--r-- less the umask: never more, never executable.
        assertTrue(mode.matches("rw-[r-]--[r-]--"), mode);
        AtomicFiles.writeSecret(f, "s");
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(f)), "a secret is owner-only, whatever it was");
    }

    @Test
    void leftoversAreRemoved() throws IOException {
        Path f = dir.resolve("index.json");
        AtomicFiles.write(f, "[]");
        Files.writeString(dir.resolve("index.json123.tmp"), "half");
        Files.writeString(dir.resolve("other.json1.tmp"), "not ours");
        AtomicFiles.removeLeftovers(f);
        assertTrue(Files.exists(f));
        assertTrue(Files.notExists(dir.resolve("index.json123.tmp")));
        assertTrue(Files.exists(dir.resolve("other.json1.tmp")), "only the file's own leftovers");
    }
}
