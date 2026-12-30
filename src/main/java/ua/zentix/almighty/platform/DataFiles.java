package ua.zentix.almighty.platform;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/**
 * The files a table of the mod is read from (effects, rights defaults, profiles, rules, notes): one folder in every pack,
 * {@code data/<namespace>/<dir>/}, and beside it the owner's own folder in {@code config/almighty/}. Vanilla's reload listeners
 * know only the packs, and a folder of the owner's changes without a {@code /reload}.
 */
public final class DataFiles {
    private DataFiles() {}

    /**
     * One file. {@code source}: the resource's id, or {@code config:<file>} for the owner's; {@code name}: its path under
     * the folder without the extension; {@code pack}: the pack it came from, null for the owner's.
     */
    public record DataFile(String source, String name, String pack, String text) {}

    /** The packs' files, in the order of their ids (the top pack's where several have one); an unreadable one goes to {@code failed}. */
    public static List<DataFile> packs(ResourceManager resources, String dir, String ext, BiConsumer<String, IOException> failed) {
        List<DataFile> out = new ArrayList<>();
        Map<ResourceLocation, Resource> found = new TreeMap<>(resources.listResources(dir, f -> f.getPath().endsWith(ext)));
        found.forEach((id, r) -> {
            try (var in = r.openAsReader()) {
                String path = id.getPath();
                out.add(new DataFile(id.toString(), path.substring(dir.length() + 1, path.length() - ext.length()), r.sourcePackId(),
                        in.lines().collect(Collectors.joining("\n"))));
            } catch (IOException e) {
                failed.accept(id.toString(), e);
            }
        });
        return out;
    }

    /** The owner's files in {@code dir} by name; none when the folder is absent or unreadable. */
    public static List<DataFile> owners(Path dir, String ext, BiConsumer<String, IOException> failed) {
        List<DataFile> out = new ArrayList<>();
        for (Path f : list(dir, ext)) {
            String file = f.getFileName().toString();
            try {
                out.add(new DataFile("config:" + file, file.substring(0, file.length() - ext.length()), null, Files.readString(f, StandardCharsets.UTF_8)));
            } catch (IOException e) {
                failed.accept("config:" + file, e);
            }
        }
        return out;
    }

    private static List<Path> list(Path dir, String ext) {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(ext) && Files.isRegularFile(f)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Whether the files may read differently than last time: a {@code /reload} makes a new manager, an edit another size or time. */
    public static final class Watch {
        private static final long LOOK_MS = 2_000;
        private final String ext;
        private Object resources;
        private String owners = "";
        private long lookedAt;

        public Watch(String ext) {
            this.ext = ext;
        }

        /** The owner's folder is looked at no oftener than every {@value #LOOK_MS} ms. */
        public boolean changed(ResourceManager now, Path dir, long millis) {
            if (lookedAt != 0 && millis - lookedAt < LOOK_MS && now == resources) return false;
            lookedAt = millis;
            String there = signature(dir);
            if (now == resources && there.equals(owners)) return false;
            resources = now;
            owners = there;
            return true;
        }

        private String signature(Path dir) {
            StringBuilder out = new StringBuilder();
            for (Path f : list(dir, ext)) {
                out.append(f.getFileName()).append(':');
                try {
                    out.append(Files.size(f)).append(':').append(Files.getLastModifiedTime(f).toMillis());
                } catch (IOException e) {
                    out.append('?');
                }
                out.append(';');
            }
            return out.toString();
        }
    }
}
