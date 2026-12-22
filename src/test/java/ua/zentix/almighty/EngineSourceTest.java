package ua.zentix.almighty;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the vendored walking engine ({@code engine/}, from Baritone) may touch, read from its source: no block or fluid
 * straight from the level, which would load a missing chunk on the server thread, and no class of the client, which a
 * dedicated server does not have. No file is exempt. The GameTests see the same at run time ({@code GmBotWalkGameTests}).
 */
class EngineSourceTest {
    private static final Path ROOT = root();

    private static Path root() {
        for (Path dir = Path.of("").toAbsolutePath(); dir != null; dir = dir.getParent()) {
            Path src = dir.resolve("src/main/java/ua/zentix/almighty/engine");
            if (Files.isDirectory(src)) return src;
        }
        throw new IllegalStateException("run from the project directory");
    }

    /**
     * A call that reads a chunk, on anything named as a level: {@code world}, {@code level()}, {@code ctx.world()}. Not
     * entity queries, which read only loaded sections, nor {@code getHeight()}, the dimension's own.
     */
    private static final Pattern WORLD_READ = Pattern.compile("\\b(?:world|level|serverLevel)(?:\\(\\))?\\s*\\.\\s*"
            + "(?:getBlockState|getFluidState|getBlockEntity|getChunk|getChunkAt|getHeight(?=\\(\\s*[^)\\s])|getHeightmapPos|hasChunk|hasChunkAt|isLoaded|isEmptyBlock|"
            + "noCollision|getBlockCollisions|getCollisions|clip|getBiome|getMaxLocalRawBrightness|getBrightness)\\b");
    private static final Pattern CLIENT = Pattern.compile("net\\.minecraft\\.client|com\\.mojang\\.blaze3d|\\bLocalPlayer\\b|\\bClientLevel\\b|\\bMinecraft\\.getInstance");

    @Test
    void readsNoLevelDirectly() throws IOException {
        assertEquals(List.of(), found(WORLD_READ));
        assertTrue(WORLD_READ.matcher("ctx.world().getBlockState(pos)").find() && WORLD_READ.matcher("level.getChunk(1, 2)").find(), "the pattern sees such reads");
        assertTrue(WORLD_READ.matcher("world.getHeight(type, x, z)").find() && !WORLD_READ.matcher("world.getHeight()").find(), "a column's height, not the dimension's");
    }

    @Test
    void namesNoClientClass() throws IOException {
        assertEquals(List.of(), found(CLIENT));
    }

    /** {@code Warm} loads every class of the engine ahead of the first walk; one left out would load in a tick. */
    @Test
    void warmsEveryClass() throws IOException {
        TreeSet<String> listed = new TreeSet<>(), there = new TreeSet<>();
        Matcher m = Pattern.compile("\"([\\w.]+)\"").matcher(code(ROOT.resolve("Warm.java")).split("CLASSES", 2)[1].split(";", 2)[0]);
        while (m.find()) listed.add(m.group(1));
        for (Path p : sources()) {
            String name = ROOT.relativize(p).toString().replace(java.io.File.separatorChar, '.');
            there.add(name.substring(0, name.length() - ".java".length()));
        }
        there.remove("Warm");
        assertEquals(there, listed);
    }

    private static List<String> found(Pattern pattern) throws IOException {
        List<String> found = new ArrayList<>();
        for (Path p : sources()) {
            Matcher m = pattern.matcher(code(p));
            while (m.find()) found.add(ROOT.relativize(p) + ": " + m.group());
        }
        return found;
    }

    private static List<Path> sources() throws IOException {
        try (Stream<Path> files = Files.walk(ROOT)) {
            return files.filter(f -> f.toString().endsWith(".java")).sorted().collect(Collectors.toList());
        }
    }

    /** The source without line comments and Javadoc; the code of other versions stays (Stonecutter's block comments begin with no star). */
    private static String code(Path p) throws IOException {
        return Files.readString(p).replaceAll("(?s)/\\*\\*.*?\\*/", " ").replaceAll("(?m)(?<!:)//.*$", " ");
    }
}
