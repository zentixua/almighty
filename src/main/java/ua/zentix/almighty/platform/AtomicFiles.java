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
 * writers of one file never share it. On POSIX a replaced file keeps its mode, a new one gets the usual mode (less the
 * umask), and a secret is readable by the server's OS user alone.
 */
public final class AtomicFiles {
    private AtomicFiles() {}

    private static final java.util.Set<java.nio.file.attribute.PosixFilePermission> OWNER_ONLY = PosixFilePermissions.fromString("rw-------");
    private static final java.util.Set<java.nio.file.attribute.PosixFilePermission> USUAL = PosixFilePermissions.fromString("rw-r--r--");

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
        Path tmp;
        try {
            // Created with its mode, so no other user can open it between creation and a later chmod: a secret is
            // owner-only (the umask can only take away), anything else gets the usual rw-r--r-- less the umask.
            tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp", PosixFilePermissions.asFileAttribute(secret ? OWNER_ONLY : USUAL));
        } catch (UnsupportedOperationException noPosix) {
            // Non-POSIX (Windows): the directory's default permissions.
            tmp = Files.createTempFile(dir, file.getFileName().toString(), ".tmp");
        }
        try {
            if (!secret && Files.exists(file)) {
                try {
                    // A mode the owner gave the file stays.
                    Files.setPosixFilePermissions(tmp, Files.getPosixFilePermissions(file));
                } catch (UnsupportedOperationException noPosix) {
                    // Nothing to keep.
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

    /** Temporary files a crash left beside {@code file} (its name, then anything, then {@code .tmp}): removed. */
    public static void removeLeftovers(Path file) {
        Path dir = file.toAbsolutePath().getParent();
        if (!Files.isDirectory(dir)) return;
        try (var stale = Files.newDirectoryStream(dir, file.getFileName() + "*.tmp")) {
            for (Path p : stale) Files.deleteIfExists(p);
        } catch (IOException | RuntimeException e) {
            // Left for the next start: they are only disk space.
        }
    }
}
