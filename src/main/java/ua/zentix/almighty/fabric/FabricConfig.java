package ua.zentix.almighty.fabric;

import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.platform.Setting;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * One settings file on Fabric ({@code config/almighty-common.toml}, {@code config/almighty-client.toml}), the same file
 * NeoForge writes: sections, keys, comments and ranges from the declared {@link Setting}s. Missing or invalid values get
 * their default and the file is rewritten; values are read once at load (as NeoForge does for common config) and
 * {@link Setting#set} saves.
 */
final class FabricConfig {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");

    /** One loaded setting: where it is in the file and the value the game reads. */
    private record Bound(Setting<?> setting, List<String> path, java.util.concurrent.atomic.AtomicReference<Object> cell) {}

    /** The file as messages name it. */
    private final String name;
    private final CommentedFileConfig file;
    private final List<Bound> bound = new ArrayList<>();
    private long modified;

    /** Reads {@code path} and binds {@code settings} to it; one that cannot be read throws, and they stay unbound: at their defaults. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    FabricConfig(Path path, List<Setting<?>> settings) {
        name = "config/" + path.getFileName();
        ua.zentix.almighty.documents.Settings.tellUnknown(path, settings);
        file = CommentedFileConfig.builder(path).sync().preserveInsertionOrder().build();
        file.load();
        ua.zentix.almighty.documents.Settings.makeRoom(file, settings);
        boolean changed = false;
        for (Setting<?> s : settings) {
            List<String> key = path(s);
            Object raw = file.get(key);
            Object value = valid(s, raw);
            if (value == null) {
                value = s.fallback();
                file.set(key, value);
                changed = true;
                if (raw != null) LOG.warn("{}: {} = {} is invalid; using {}", name, String.join(".", key), raw, value);
            }
            String comment = comment(s);
            if (!comment.equals(file.getComment(key))) {
                file.setComment(key, comment);
                changed = true;
            }
            java.util.concurrent.atomic.AtomicReference<Object> cell = new java.util.concurrent.atomic.AtomicReference<>(
                    s.kind() == Setting.Kind.STRING_LIST ? List.copyOf((List<String>) value) : value);
            bound.add(new Bound(s, key, cell));
            ((Setting) s).bind(cell::get, v -> {
                cell.set(v);
                synchronized (file) {
                    // After a failed reload the in-memory file may be partial: never write it over the owner's file.
                    if (unreadable) return;
                    file.set(key, v instanceof List<?> l ? new ArrayList<>(l) : v);
                    file.save();
                }
            });
        }
        if (changed) file.save();
        modified = lastModified();
    }

    private long lastModified() {
        try {
            return java.nio.file.Files.getLastModifiedTime(file.getNioPath()).toMillis();
        } catch (java.io.IOException | RuntimeException e) {
            return 0;
        }
    }

    /** The last reload failed: the file on disk is the owner's to fix; nothing is saved over it until it loads. */
    private volatile boolean unreadable;

    /**
     * Server thread, now and then: an owner's edit of the file applies without a restart, as NeoForge's config watcher
     * does (the emergency switch {@code scripts.enabled} included). An invalid value keeps the current one.
     */
    void reloadIfChanged() {
        long now = lastModified();
        if (now == modified) return;
        modified = now;
        synchronized (file) {
            // A file with a mistake (or caught half-written) keeps the current values; never an exception in the tick.
            try {
                file.load();
                unreadable = false;
            } catch (RuntimeException e) {
                unreadable = true;
                LOG.error("{} cannot be read ({}); keeping the current settings until it is fixed", name, e.toString());
                return;
            }
            for (Bound b : bound) {
                Object raw = file.get(b.path());
                Object value = valid(b.setting(), raw);
                if (value == null) {
                    LOG.warn("{}: {} = {} is invalid; keeping {}", name, String.join(".", b.path()), raw, b.cell().get());
                    continue;
                }
                b.cell().set(value instanceof List<?> l ? List.copyOf(l) : value);
            }
        }
        ua.zentix.almighty.documents.Settings.tellUnknown(file.getNioPath(), bound.stream().<Setting<?>>map(Bound::setting).toList());
        LOG.info("{} reloaded", name);
    }

    private static List<String> path(Setting<?> s) {
        return s.section().isEmpty() ? List.of(s.key()) : List.of(s.section(), s.key());
    }

    private static String comment(Setting<?> s) {
        String text = " " + String.join("\n ", s.comment());
        return switch (s.kind()) {
            case INT, DOUBLE -> text + "\n Range: " + s.min() + " ~ " + s.max();
            default -> text;
        };
    }

    /** The value if it fits the setting (type and range), else null. */
    private static Object valid(Setting<?> s, Object raw) {
        if (raw == null) return null;
        return switch (s.kind()) {
            case BOOLEAN -> raw instanceof Boolean ? raw : null;
            case STRING -> raw instanceof String ? raw : null;
            case INT -> raw instanceof Number n && n.doubleValue() == n.intValue()
                    && n.intValue() >= s.min().intValue() && n.intValue() <= s.max().intValue() ? n.intValue() : null;
            case DOUBLE -> raw instanceof Number n && n.doubleValue() >= s.min().doubleValue() && n.doubleValue() <= s.max().doubleValue()
                    ? n.doubleValue() : null;
            case STRING_LIST -> raw instanceof List<?> l && l.stream().allMatch(s.element()) ? l : null;
        };
    }
}
