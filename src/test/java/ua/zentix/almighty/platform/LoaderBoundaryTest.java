package ua.zentix.almighty.platform;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The common core names no mod loader (contributing/architecture/core.md, "Common core and loaders"): only a loader's own package
 * ({@code neoforge/}, {@code fabric/}) and mod compatibility ({@code compat/}) mention {@code net.neoforged} or
 * {@code net.fabricmc}, so a new loader needs only its package and the {@link Platform}. The same scan pins the jar's
 * other promises about what it names: no other mod outside {@code compat/}, no required dependency on one, and no
 * registry entry a player would see.
 */
class LoaderBoundaryTest {
    private static final Path ROOT = root();

    /** The shared source: from the project directory, or from a Stonecutter node's ({@code versions/<node>}). */
    private static Path root() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path src = dir.resolve("src/main/java/ua/zentix/almighty");
            if (Files.isDirectory(src)) return src;
        }
        return Path.of("src/main/java/ua/zentix/almighty");
    }
    private static final Pattern LOADER = Pattern.compile("\\bnet\\.(neoforged|fabricmc)\\.");

    @Test
    void onlyLoaderPackagesNameALoader() throws IOException {
        assertTrue(Files.isDirectory(ROOT), "run from the project directory");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(ROOT)) {
            offenders = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> {
                        String top = ROOT.relativize(p).getName(0).toString();
                        return !top.equals("neoforge") && !top.equals("fabric") && !top.equals("compat");
                    })
                    .filter(p -> {
                        try {
                            return LOADER.matcher(Files.readString(p)).find();
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(p -> ROOT.relativize(p).toString())
                    .sorted().toList();
        }
        assertEquals(List.of(), offenders);
    }

    /** Packages the game, the JDK, the loaders and this mod ship: never another mod's. */
    private static final Pattern SHIPPED = Pattern.compile("(java|javax|jdk|sun|net\\.minecraft|com\\.mojang|net\\.neoforged|net\\.fabricmc"
            + "|ua\\.zentix|org\\.slf4j|com\\.google|org\\.joml|it\\.unimi|org\\.jetbrains|org\\.apache|io\\.netty)\\..*");
    private static final Pattern IMPORT = Pattern.compile("(?m)^import\\s+(?:static\\s+)?([a-z_][\\w]*(?:\\.[a-z_][\\w]*)*)\\.[A-Z]");
    private static final Pattern MOD_ID = Pattern.compile("\\bString\\s+MOD_ID\\s*=\\s*\"([a-z0-9_.-]+)\"");

    /**
     * VISION L1 and P9 ("Depends on no one": a compatibility module loads only when its mod is installed): only
     * {@code compat/<mod>} names another mod. Each module declares its mod's id ({@code MOD_ID}, what {@code Compat}
     * checks before loading it); the packages it imports beyond the game's are that mod's, and no file outside
     * {@code compat/} names one of them (as an import or a qualified name).
     */
    @Test
    void onlyCompatNamesAnotherMod() throws IOException {
        Path compat = ROOT.resolve("compat");
        Map<String, String> roots = new TreeMap<>();
        try (Stream<Path> dirs = Files.list(compat)) {
            for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                String text = readAll(dir);
                Matcher id = MOD_ID.matcher(text);
                assertTrue(id.find(), "compat/" + dir.getFileName() + " declares its mod's id (MOD_ID)");
                Set<String> packages = new TreeSet<>();
                Matcher m = IMPORT.matcher(text);
                while (m.find()) if (!SHIPPED.matcher(m.group(1) + ".").matches()) packages.add(m.group(1));
                assertTrue(!packages.isEmpty(), "compat/" + dir.getFileName() + " imports its mod");
                roots.put(id.group(1), commonPrefix(packages));
            }
        }
        assertTrue(roots.size() >= 4, "the compat modules: " + roots);
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java") && !ROOT.relativize(f).getName(0).toString().equals("compat")).toList()) {
                String text = Files.readString(p);
                for (var e : roots.entrySet()) {
                    if (Pattern.compile("(?<![\\w.])" + Pattern.quote(e.getValue()) + "\\.").matcher(text).find()) {
                        offenders.add(ROOT.relativize(p) + " names " + e.getKey() + " (" + e.getValue() + ")");
                    }
                }
            }
        }
        assertEquals(List.of(), offenders);
    }

    /**
     * VISION P9 ("Depends on no one. One jar"): the jar's metadata requires only the game, the loader, Java and (on
     * Fabric) the Fabric API, read with the formats' own parsers (NightConfig, Gson); a mod it works with is at most
     * optional. Owners and players install nothing beside the jar.
     */
    @Test
    void noRequiredModDependencies() throws IOException {
        Path project = ROOT;
        for (int i = 0; i < 6; i++) project = project.getParent();
        Path toml = project.resolve("src/main/templates/META-INF/neoforge.mods.toml");
        Path json = project.resolve("src/fabric/resources/fabric.mod.json");
        assertTrue(Files.isRegularFile(toml) && Files.isRegularFile(json), "the metadata templates: " + project);

        com.electronwill.nightconfig.core.Config mods = new com.electronwill.nightconfig.toml.TomlParser().parse(Files.readString(toml));
        List<com.electronwill.nightconfig.core.Config> deps = mods.get(List.of("dependencies", "almighty"));
        assertTrue(deps != null && !deps.isEmpty(), "neoforge.mods.toml lists its dependencies");
        Set<String> required = new TreeSet<>();
        for (com.electronwill.nightconfig.core.Config d : deps) {
            String type = d.get("type");
            if (!"optional".equals(type) && !"discouraged".equals(type) && !"incompatible".equals(type)) required.add(d.get("modId"));
        }
        assertEquals(Set.of("minecraft", "neoforge"), required, "NeoForge: only the game and the loader are required");

        com.google.gson.JsonObject fabric = com.google.gson.JsonParser.parseString(Files.readString(json)).getAsJsonObject();
        assertEquals(Set.of("minecraft", "fabricloader", "fabric-api", "java"), fabric.getAsJsonObject("depends").keySet(),
                "Fabric: only the game, the loader, its API and Java are required (others belong in suggests)");
        assertTrue(!fabric.has("recommends") || fabric.getAsJsonObject("recommends").size() == 0, "nothing recommended either");
    }

    /** Registry writes: a vanilla register call, a loader's deferred register or registry event. */
    private static final Pattern REGISTRY_WRITE = Pattern.compile("(\\bRegistry\\.register(?:ForHolder)?\\s*\\(|DeferredRegister\\b|RegisterEvent\\b)[^;]*;");

    /**
     * VISION Lim1 (new block, item and entity types exist only from startup) and AGENTS.md ("No custom blocks, items or
     * player-visible registry entries, the 26.x chunk ticket type aside"): the only registry write in the mod is the
     * GM's chunk ticket type, on each loader.
     */
    @Test
    void noPlayerVisibleRegistryEntries() throws IOException {
        List<String> writes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                Matcher m = REGISTRY_WRITE.matcher(Files.readString(p));
                while (m.find()) writes.add(ROOT.relativize(p) + ": " + m.group().replaceAll("\\s+", " "));
            }
        }
        List<String> others = writes.stream().filter(w -> !w.contains("TICKET_TYPE")).toList();
        assertEquals(List.of(), others, "registry writes other than the chunk ticket type");
        assertEquals(2, writes.size(), "the ticket type, once per loader: " + writes);
    }

    private static String readAll(Path dir) throws IOException {
        StringBuilder out = new StringBuilder();
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) out.append(Files.readString(p)).append('\n');
        }
        return out.toString();
    }

    /**
     * The mod's root: the package prefix its packages share, at most its first two parts ({@code dev.ftb} for ftbchunks
     * and ftblibrary, {@code xaero.pac}, {@code immersive_aircraft}), so another package of that mod counts too.
     */
    private static String commonPrefix(Set<String> packages) {
        String[] first = packages.iterator().next().split("\\.");
        int n = first.length;
        for (String p : packages) {
            String[] parts = p.split("\\.");
            int i = 0;
            while (i < Math.min(n, parts.length) && parts[i].equals(first[i])) i++;
            n = i;
        }
        assertTrue(n > 0, "one mod per compat module: " + packages);
        return String.join(".", java.util.Arrays.copyOf(first, Math.min(n, 2)));
    }
}
