package ua.zentix.almighty.platform;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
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

    /**
     * The packs' files, in the order of their ids (the top pack's where several have one). One that cannot be read goes to
     * {@code failed} without its text, and the others are still read.
     */
    public static List<DataFile> packs(ResourceManager resources, String dir, String ext, BiConsumer<DataFile, IOException> failed) {
        List<DataFile> out = new ArrayList<>();
        Map<ResourceLocation, Resource> found = new TreeMap<>(resources.listResources(dir, f -> f.getPath().endsWith(ext)));
        found.forEach((id, r) -> {
            String path = id.getPath(), name = path.substring(dir.length() + 1, path.length() - ext.length());
            try (var in = r.openAsReader()) {
                out.add(new DataFile(id.toString(), name, r.sourcePackId(), in.lines().collect(Collectors.joining("\n"))));
            } catch (IOException e) {
                failed.accept(new DataFile(id.toString(), name, r.sourcePackId(), null), e);
            } catch (UncheckedIOException e) {
                // A file that opens and breaks on the way (a damaged zip): lines() cannot throw the checked one.
                failed.accept(new DataFile(id.toString(), name, r.sourcePackId(), null), e.getCause());
            }
        });
        return out;
    }

    /** The owner's files in {@code dir} by name, none when the folder is absent; {@code failed} as for {@link #packs}, for the folder too. */
    public static List<DataFile> owners(Path dir, String ext, BiConsumer<DataFile, IOException> failed) {
        List<Path> files;
        try {
            files = list(dir, ext);
        } catch (IOException e) {
            failed.accept(new DataFile("config:" + dir.getFileName(), "", null, null), e);
            return List.of();
        }
        List<DataFile> out = new ArrayList<>();
        for (Path f : files) {
            String file = f.getFileName().toString(), name = file.substring(0, file.length() - ext.length());
            try {
                out.add(new DataFile("config:" + file, name, null, Files.readString(f, StandardCharsets.UTF_8)));
            } catch (IOException e) {
                failed.accept(new DataFile("config:" + file, name, null, null), e);
            }
        }
        return out;
    }

    private static List<Path> list(Path dir, String ext) throws IOException {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(ext) && Files.isRegularFile(f)).sorted().toList();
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

        /**
         * What {@code load} reads when the files changed, null when they did not. A load that throws counts as not done: the
         * next call tries again. The owner's folder is looked at no oftener than every {@value #LOOK_MS} ms.
         */
        public <T> T ifChanged(ResourceManager now, Path dir, long millis, Supplier<T> load) {
            if (lookedAt != 0 && millis - lookedAt < LOOK_MS && now == resources) return null;
            String there = signature(dir);
            if (lookedAt == 0 || now != resources || !there.equals(owners)) {
                T read = load.get();
                resources = now;
                owners = there;
                lookedAt = millis;
                return read;
            }
            lookedAt = millis;
            return null;
        }

        private String signature(Path dir) {
            StringBuilder out = new StringBuilder();
            try {
                for (Path f : list(dir, ext)) {
                    out.append(f.getFileName()).append(':').append(Files.size(f)).append(':').append(Files.getLastModifiedTime(f).toMillis()).append(';');
                }
            } catch (IOException e) {
                out.append('?');   // a file on its way out, or a folder that cannot be read
            }
            return out.toString();
        }
    }
}
