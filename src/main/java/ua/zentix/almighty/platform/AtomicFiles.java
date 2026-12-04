package ua.zentix.almighty.platform;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * A file replaced whole or not at all: written to a temporary file beside it, then renamed over it, so a crash or a
 * full disk mid-write never leaves half a file. The JDK has no atomic write of its own, and vanilla's
 * {@code Util.safeReplaceFile} (level.dat) keeps a backup copy beside each file and is several renames, not one; so
 * every file the mod saves goes through here. The temporary name is unique ({@link Files#createTempFile}), so two
 * writers of one file never share it; on POSIX it is created readable by the server's OS user alone, and the saved
 * file keeps that.
 */
public final class AtomicFiles {
    private AtomicFiles() {}

    /** What goes into the file, written to the stream (closed afterwards). */
    @FunctionalInterface
    public interface Body {
        void writeTo(OutputStream out) throws IOException;
    }

    public static void write(Path file, String text) throws IOException {
        write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void write(Path file, byte[] bytes) throws IOException {
        write(file, false, out -> out.write(bytes));
    }

    /** Readable by the server's OS user alone (where the file system has POSIX permissions): tokens, keys, sign-ins. */
    public static void writeSecret(Path file, String text) throws IOException {
        write(file, true, out -> out.write(text.getBytes(StandardCharsets.UTF_8)));
    }

    public static void write(Path file, boolean secret, Body body) throws IOException {
        Path dir = file.toAbsolutePath().getParent();
        Files.createDirectories(dir);
        Path tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        try {
            if (secret) {
                try {
                    // Restricted before anything is written: the secret never sits in a world-readable file.
                    Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException ignored) {
                    // Non-POSIX (Windows): the directory's default permissions.
                }
            }
            try (OutputStream out = Files.newOutputStream(tmp)) {
                body.writeTo(out);
            }
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                // Some container volumes have no atomic rename: a plain replace still saves the file.
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
