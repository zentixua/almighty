package ua.zentix.almighty.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The owner's rules as files (gm-sessions WP4): {@code data/<namespace>/almighty/rules/*.json} from the jar and
 * datapacks (the mod ships {@code default-route.json}: the default route of people's lines), then the owner's
 * {@code config/almighty/rules/*.json}; a file of the same name replaces an earlier one, so the owner overrides the
 * default route by writing {@code config/almighty/rules/default-route.json} (an empty {@code {"rules": []}} removes it).
 * A file is one rule object or {@code {"rules": [...]}}; a rule without a name is named after its file. They are the
 * owner's rules: no TTL, never saved to {@code rules.json}, read again when the data or the folder changes. The same
 * signature check as the rights defaults ({@code MethodDefaults}).
 */
final class RuleFiles {
    private static final Logger LOG = LogUtils.getLogger();
    static final String DIR = "almighty/rules";

    private Object seen;
    private String ownerSeen = "";
    private long checkedAt;

    /** The rules by name when the sources changed since the last read (checked at most every 2 s), else null. */
    Map<String, JsonObject> changed(ResourceManager resources, Path ownerDir, long now) {
        if (checkedAt != 0 && now - checkedAt < 2000 && resources == seen) return null;
        checkedAt = now;
        String owner = signature(ownerDir);
        if (resources == seen && owner.equals(ownerSeen)) return null;
        seen = resources;
        ownerSeen = owner;
        return read(resources, ownerDir);
    }

    /** Every source now: by file name, a later source replacing an earlier one; the rules by name. */
    static Map<String, JsonObject> read(ResourceManager resources, Path ownerDir) {
        Map<String, String> files = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        if (resources != null) {
            Map<ResourceLocation, Resource> found = new TreeMap<>(java.util.Comparator.comparing(ResourceLocation::toString));
            found.putAll(resources.listResources(DIR, f -> f.getPath().endsWith(".json")));
            for (var e : found.entrySet()) {
                String path = e.getKey().getPath();
                String file = path.substring(path.lastIndexOf('/') + 1);
                try (BufferedReader reader = e.getValue().openAsReader()) {
                    files.put(file, reader.lines().collect(java.util.stream.Collectors.joining("\n")));
                    sources.put(file, e.getKey().toString());
                } catch (IOException ex) {
                    LOG.warn("Almighty rules: {}: {}", e.getKey(), ex.getMessage());
                }
            }
        }
        for (Path f : list(ownerDir)) {
            String file = f.getFileName().toString();
            try {
                files.put(file, Files.readString(f, StandardCharsets.UTF_8));
                sources.put(file, "config/almighty/rules/" + file);
            } catch (IOException ex) {
                LOG.warn("Almighty rules: {}: {}", f, ex.getMessage());
            }
        }
        Map<String, JsonObject> out = new LinkedHashMap<>();
        for (var e : files.entrySet()) {
            String base = e.getKey().substring(0, e.getKey().length() - ".json".length());
            try {
                JsonElement root = JsonParser.parseString(e.getValue());
                List<JsonElement> list = root.isJsonObject() && root.getAsJsonObject().get("rules") instanceof com.google.gson.JsonArray a
                        ? a.asList() : List.of(root);
                for (JsonElement r : list) {
                    if (!r.isJsonObject()) throw new IllegalStateException("a rule is an object");
                    JsonObject rule = r.getAsJsonObject().deepCopy();
                    if (!rule.has("name")) rule.addProperty("name", list.size() == 1 ? base : base + "-" + out.size());
                    rule.addProperty("file", sources.get(e.getKey()));
                    out.put(rule.get("name").getAsString(), rule);
                }
            } catch (RuntimeException ex) {
                LOG.warn("Almighty rules: {} is not a rule file: {}", sources.get(e.getKey()), ex.getMessage());
            }
        }
        return out;
    }

    private static List<Path> list(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(".json") && Files.isRegularFile(f)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** The folder's files with their sizes and times: a changed file changes it. */
    private static String signature(Path dir) {
        StringBuilder out = new StringBuilder();
        for (Path f : list(dir)) {
            try {
                out.append(f.getFileName()).append(':').append(Files.size(f)).append(':').append(Files.getLastModifiedTime(f).toMillis()).append(';');
            } catch (IOException e) {
                out.append(f.getFileName()).append(":?;");
            }
        }
        return out.toString();
    }
}
