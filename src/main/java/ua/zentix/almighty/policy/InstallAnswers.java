package ua.zentix.almighty.policy;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * What the install command asked the owner, {@code config/almighty/install.json}: who plays and who owns the server. Taken in
 * once, as {@code policy.toml} is first written; a server that has its policy keeps it, whatever the file says.
 */
public final class InstallAnswers {
    private static final Logger LOG = LogUtils.getLogger();
    static final String FILE = "install.json";

    private InstallAnswers() {}

    /** {@code players}: {@code friends} or {@code anyone}; {@code owner}: null when it is not known. */
    private record Answers(String players, UUID owner) {}

    /**
     * Loads the policy of {@code dir}, a new one with the answers.
     *
     * @param checked whether anything checks who the players are: the server itself, or a login mod
     */
    public static void load(Policies policies, Path dir, boolean checked) {
        Path file = dir.resolve(FILE);
        Answers a = Files.exists(policies.file()) ? null : read(file);
        policies.load(a == null ? Policy.template(Policy.Preset.FRIENDS) : template(a, checked));
        try {
            if (Files.exists(policies.file())) Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("Almighty: could not remove {}: {}", file, e.toString());
        }
    }

    private static Answers read(Path file) {
        if (!Files.exists(file)) return null;
        try {
            return new Gson().fromJson(Files.readString(file), Answers.class);
        } catch (IOException | JsonParseException e) {
            LOG.warn("Almighty: {} cannot be read, so the policy starts with its defaults: {}", file, e.toString());
            return null;
        }
    }

    /**
     * Where nothing checks a name, anybody can join under the owner's: no owner is written, and friends are taken by
     * their names.
     */
    private static String template(Answers a, boolean checked) {
        boolean anyone = "anyone".equals(a.players());
        return Policy.template(anyone ? Policy.Preset.PUBLIC : Policy.Preset.FRIENDS, checked ? a.owner() : null,
                checked || anyone ? Identity.Mode.AUTO : Identity.Mode.OFFLINE);
    }
}
