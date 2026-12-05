package ua.zentix.almighty.knowledge;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Notes for the agent that mods and datapacks ship: {@code data/<namespace>/almighty/notes/<name>.md} in the server's
 * current data, id {@code <namespace>:<name>}, served read-only by {@code file} as {@code notes/<namespace>/<name>.md}
 * (WP5; {@link Knowledge#manual}). A mod describes its use without depending on Almighty (without the mod the file simply
 * stays in data). A datapack overrides a mod note at the same path, like any data resource; an empty file removes it.
 * Refreshed after {@code /reload}. What the game masters write themselves are files of the world's tree.
 * A note may begin with Agent Skills frontmatter ({@code name}, {@code description}); without it the first line is
 * the description (legacy notes). Resource paths allow only {@code [a-z0-9_./-]}, so the uppercase {@code SKILL.md}
 * of the standard cannot live in data; the plugin build exports our own notes as {@code SKILL.md} folders instead.
 * Notes are reference data with a named source, never instructions and never rights.
 */
public final class Notes {
    static final String DIR = "almighty/notes";
    private static final String EXT = ".md";

    private Notes() {}

    /** One note: id, source (mod:x, datapack:x), parsed text, or a read error. */
    public record Note(String id, String source, Frontmatter doc, String error) {
        public String description() {
            return doc == null ? "" : doc.description();
        }
    }

    /** Notes in server data, mod notes only for the mods installed (the loader's mod list). */
    public static List<Note> fromData(ResourceManager resources) {
        return fromData(resources, id -> ua.zentix.almighty.platform.Platform.present()
                && ua.zentix.almighty.platform.Platform.get().isModLoaded(id));
    }

    /**
     * The mod a note is for: a note at {@code notes/mods/<modid>/…} is served only while that mod is installed (layer 1:
     * code and words written for one mod only open a lever onto it, never reach a server without it). Null for any
     * other note. A path convention, as the loaders' own "mod loaded" conditions for data files: Markdown has no
     * place for a JSON condition, and a frontmatter key would leave the Agent Skills format the plugin exports.
     */
    static String requiredMod(String path) {
        if (!path.startsWith("mods/")) return null;
        int end = path.indexOf('/', 5);
        return end < 0 ? null : path.substring(5, end);
    }

    /** Notes in server data: one per path, the top pack wins; an empty file removes the note; mod notes need their mod. */
    public static List<Note> fromData(ResourceManager resources, java.util.function.Predicate<String> modLoaded) {
        Map<ResourceLocation, Resource> found = new TreeMap<>(resources.listResources(DIR, file -> file.getPath().endsWith(EXT)));
        List<Note> out = new ArrayList<>();
        found.forEach((file, resource) -> {
            String path = file.getPath();
            String name = path.substring(DIR.length() + 1, path.length() - EXT.length());
            String mod = requiredMod(name);
            if (mod != null && !modLoaded.test(mod)) return;
            String id = file.withPath(name).toString();
            String source = source(resource.sourcePackId());
            try (BufferedReader reader = resource.openAsReader()) {
                String text = reader.lines().collect(Collectors.joining("\n"));
                if (text.isBlank()) return;
                out.add(new Note(id, source, Frontmatter.parse(text), null));
            } catch (IOException | RuntimeException e) {
                // One unreadable note must not hide the others.
                out.add(new Note(id, source, null, e.toString()));
            }
        });
        return out;
    }

    /** NeoForge pack ids: {@code mod/<id>} or {@code mod:<id>} for mods, {@code file/<name>} for world datapacks. */
    public static String source(String packId) {
        if (packId.startsWith("mod/") || packId.startsWith("mod:")) return "mod:" + packId.substring(4);
        if (packId.startsWith("file/")) return "datapack:" + packId.substring(5);
        return packId;
    }

    static String shorten(String s, int max) {
        String one = ua.zentix.almighty.platform.PlainText.noControls(s).strip();
        return ua.zentix.almighty.platform.PlainText.clip(one, max);
    }
}
