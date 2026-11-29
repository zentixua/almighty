package ua.zentix.almighty.voice;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;

/**
 * The owner's speech-to-text key file, {@code config/almighty/voice.key}: {@code <provider> <key>} on one line (a bare
 * key means ElevenLabs), owner-only permissions (600), handled as agent tokens are ({@code bridge/Token}): written
 * atomically, restricted before the secret is written, never logged.
 */
public final class VoiceKey {
    public static final String FILE = "voice.key";

    /** A loaded key: the provider and the secret. */
    public record Loaded(String provider, Secret secret) {}

    private VoiceKey() {}

    /** The key in the file; null when there is none or it is unreadable (the reason is logged without the key). */
    public static Loaded read(Path file) {
        if (!Files.isRegularFile(file)) return null;
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            Voice.LOG.warn("Almighty voice: cannot read {}: {}", file, e.getClass().getSimpleName());
            return null;
        }
        String provider = ElevenLabs.ID;
        String key = text;
        int space = text.indexOf(' ');
        if (space > 0) {
            provider = text.substring(0, space).strip().toLowerCase(java.util.Locale.ROOT);
            key = text.substring(space + 1);
        }
        Secret s = Secret.of(key);
        if (s == null || !provider.equals(ElevenLabs.ID)) {
            Voice.LOG.warn("Almighty voice: {} holds no usable key (expected '{} <key>')", file, ElevenLabs.ID);
            return null;
        }
        return new Loaded(provider, s);
    }

    /** Write the key (owner-only, atomic). */
    public static void write(Path file, String provider, Secret secret) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.deleteIfExists(tmp);
        Files.createFile(tmp);
        try {
            Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Non-POSIX (Windows): the directory's default permissions.
        }
        Files.writeString(tmp, provider + " " + secret.reveal() + "\n", StandardCharsets.UTF_8);
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    public static void clear(Path file) throws IOException {
        Files.deleteIfExists(file);
    }
}
