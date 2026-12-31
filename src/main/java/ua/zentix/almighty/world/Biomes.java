package ua.zentix.almighty.world;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import ua.zentix.almighty.platform.Mc;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * The biomes of a section of 16 blocks as one text, for undo ({@link SharedSettings}): its 64 cells of 4 blocks in order, equal ones
 * together ({@code minecraft:plains*64}). Set back as vanilla's {@code /fillbiome} sets them, but all at once: that command takes one
 * biome and sends the chunk anew each time. Loaded chunks only; server thread.
 */
public final class Biomes {
    private Biomes() {}

    /** Begins the kind of a section's biomes, then its dimension and section coordinates, and the line that sets them, then the text. */
    static final String KIND = "biomes ";

    /** A box whose biomes a command may change. */
    public record Box(ServerLevel level, BlockPos lo, BlockPos hi) {}

    /** Each section of the box that is there, by kind. */
    static void read(Box box, BiConsumer<String, String> out) {
        ServerLevel level = box.level();
        int bottom = Math.max(box.lo().getY(), Mc.minBuildHeight(level)) >> 4, top = Math.min(box.hi().getY(), Mc.maxBuildHeight(level) - 1) >> 4;
        for (int x = box.lo().getX() >> 4; x <= box.hi().getX() >> 4; x++) {
            for (int z = box.lo().getZ() >> 4; z <= box.hi().getZ() >> 4; z++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) continue;
                for (int y = bottom; y <= top; y++) out.accept(KIND + Dims.id(level) + " " + x + " " + y + " " + z, text(section(chunk, y)));
            }
        }
    }

    /** What {@code kind} is now; null where its chunk is not loaded. */
    static String read(MinecraftServer server, String kind) {
        String[] of = kind.split(" ");
        LevelChunk chunk = chunk(server, of);
        return chunk == null ? null : text(section(chunk, Integer.parseInt(of[3])));
    }

    /** The chunk of a kind or a line; null: not loaded, or its dimension is gone. */
    public static LevelChunk chunk(MinecraftServer server, String[] of) {
        for (ServerLevel l : server.getAllLevels()) if (Dims.id(l).equals(of[1])) return l.getChunkSource().getChunkNow(Integer.parseInt(of[2]), Integer.parseInt(of[4]));
        return null;
    }

    /** Sets a section's biomes as {@code line} says; false: not there, or one of its biomes is gone (a mod's). */
    static boolean set(MinecraftServer server, String line) {
        String[] of = line.split(" ");
        LevelChunk chunk = chunk(server, of);
        if (chunk == null) return false;
        var registry = server.registryAccess().lookupOrThrow(Registries.BIOME);
        List<Holder<Biome>> cells = new java.util.ArrayList<>(64);
        for (String run : of[5].split(",")) {
            int star = run.lastIndexOf('*');
            var biome = registry.get(ResourceKey.create(Registries.BIOME, ResourceLocation.parse(run.substring(0, star))));
            if (biome.isEmpty()) return false;
            for (int n = Integer.parseInt(run.substring(star + 1)); n > 0; n--) cells.add(biome.get());
        }
        Mc.setBiomes(section(chunk, Integer.parseInt(of[3])), (x, y, z) -> cells.get((y & 3) << 4 | (z & 3) << 2 | x & 3));
        Mc.markUnsaved(chunk);
        ((ServerLevel) chunk.getLevel()).getChunkSource().chunkMap.resendBiomesForChunks(List.of(chunk));
        return true;
    }

    private static LevelChunkSection section(LevelChunk chunk, int y) {
        return chunk.getSection(chunk.getSectionIndexFromSectionY(y));
    }

    private static String text(LevelChunkSection section) {
        StringBuilder out = new StringBuilder();
        String last = null;
        int run = 0;
        for (int i = 0; i < 64; i++) {
            String biome = Mc.id(Mc.biome(section, i & 3, i >> 4, i >> 2 & 3).unwrapKey().orElseThrow()).toString();
            if (!biome.equals(last)) {
                if (last != null) out.append(last).append('*').append(run).append(',');
                last = biome;
                run = 0;
            }
            run++;
        }
        return out.append(last).append('*').append(run).toString();
    }
}
