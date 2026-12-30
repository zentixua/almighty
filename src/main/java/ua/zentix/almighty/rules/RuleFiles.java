package ua.zentix.almighty.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.DataFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    private final DataFiles.Watch watch = new DataFiles.Watch(".json");

    /** The rules by name when the sources changed since the last read (checked at most every 2 s), else null. */
    Map<String, JsonObject> changed(ResourceManager resources, Path ownerDir, long now) {
        return watch.ifChanged(resources, ownerDir, now, () -> read(resources, ownerDir));
    }

    /** Every source now: by file name, a later source replacing an earlier one; the rules by name. */
    static Map<String, JsonObject> read(ResourceManager resources, Path ownerDir) {
        Map<String, String> files = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        java.util.function.BiConsumer<DataFiles.DataFile, IOException> failed = (f, e) -> LOG.warn("Almighty rules: {}: {}", f.source(), e.getMessage());
        if (resources != null) {
            var packs = DataFiles.packs(resources, DIR, ".json", failed);
            packs.sort(java.util.Comparator.comparing(DataFiles.DataFile::source));
            for (var f : packs) {
                String file = f.name().substring(f.name().lastIndexOf('/') + 1);
                files.put(file, f.text());
                sources.put(file, f.source());
            }
        }
        for (var f : DataFiles.owners(ownerDir, ".json", failed)) {
            files.put(f.name(), f.text());
            sources.put(f.name(), "config/almighty/rules/" + f.name() + ".json");
        }
        Map<String, JsonObject> out = new LinkedHashMap<>();
        for (var e : files.entrySet()) {
            String base = e.getKey();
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
}
