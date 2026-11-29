package ua.zentix.almighty.fabric;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.platform.Setting;

import java.nio.file.Path;
import java.util.List;

/**
 * The client part's {@code config/almighty-client.toml} on Fabric (NightConfig, as {@link FabricConfig}): each
 * {@link ClientConfig} setting with its comment; a missing or mistyped value gets its default. Read at start;
 * {@link Setting#set} writes the file. Its own few lines rather than {@link FabricConfig}: that class holds the common
 * file's single static state (and its reload on the server tick); a client file needs neither.
 */
final class FabricClientConfig {
    private FabricClientConfig() {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    static void load(Path path) {
        CommentedFileConfig file = CommentedFileConfig.builder(path).sync().preserveInsertionOrder().build();
        try {
            file.load();
        } catch (RuntimeException e) {
            // An unreadable file: defaults this session, the owner's file stays as it is.
            return;
        }
        boolean changed = false;
        for (Setting<?> s : ClientConfig.ALL) {
            List<String> key = s.section().isEmpty() ? List.of(s.key()) : List.of(s.section(), s.key());
            Object raw = file.get(key);
            boolean fits = s.kind() == Setting.Kind.BOOLEAN ? raw instanceof Boolean : s.kind() == Setting.Kind.STRING && raw instanceof String;
            if (!fits) {
                file.set(key, s.fallback());
                changed = true;
            }
            String comment = " " + String.join("\n ", s.comment());
            if (!comment.equals(file.getComment(key))) {
                file.setComment(key, comment);
                changed = true;
            }
            ((Setting) s).bind(() -> file.get(key), v -> {
                synchronized (file) {
                    file.set(key, v);
                }
            });
        }
        if (changed) file.save();
        ClientConfig.save = () -> {
            synchronized (file) {
                file.save();
            }
        };
    }
}
