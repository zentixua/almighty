package ua.zentix.almighty.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Rays;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Blocks in a box as text: a "character to block" palette and layers from bottom to top; rows run north to south
 * (increasing z), characters west to east (increasing x). {@code '.'} is air, {@code '?'} an unloaded chunk. Layers alike
 * one above another are written once, with how many ({@code times}).
 * Building accepts the same format ({@code layers} operation): to copy a box including air, add
 * {@code ".": "minecraft:air"} to the palette. Server thread; the small box is read immediately.
 */
public final class BlockText {
    static final int MAX_EDGE = 64;
    static final int MAX_BLOCKS = 32_768;
    /** Palette characters: exclude '.', '?', space, quote and backslash (which would require JSON escaping). */
    static final String SYMBOLS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789#@%&*+=-~^:;!$<>/|()[]{},_'`";

    private BlockText() {}

    /** Whether a box is small enough to be written out; a larger one is counted ({@link BlockCount}). */
    public static boolean fits(int[] from, int[] to) {
        long blocks = 1;
        for (int a = 0; a < 3; a++) {
            long edge = Math.abs((long) from[a] - to[a]) + 1;
            if (edge > MAX_EDGE) return false;
            blocks *= edge;
        }
        return blocks <= MAX_BLOCKS;
    }

    public static JsonElement read(ServerLevel level, int[] from, int[] to, boolean properties) {
        int minX = Math.min(from[0], to[0]), minY = Math.min(from[1], to[1]), minZ = Math.min(from[2], to[2]);
        int sx = Math.abs(from[0] - to[0]) + 1, sy = Math.abs(from[1] - to[1]) + 1, sz = Math.abs(from[2] - to[2]) + 1;
        Map<String, Character> symbols = new LinkedHashMap<>();
        Signs signs = new Signs();
        Map<BlockState, Character> cache = new HashMap<>();
        Rays.Chunks chunks = new Rays.Chunks(level, 8);
        JsonArray layers = new JsonArray();
        JsonObject last = null;
        for (int y = minY; y < minY + sy; y++) {
            JsonArray rows = new JsonArray();
            for (int z = minZ; z < minZ + sz; z++) {
                StringBuilder row = new StringBuilder(sx);
                for (int x = minX; x < minX + sx; x++) {
                    BlockState state = chunks.state(x, y, z);
                    if (state == null || state.isAir()) {
                        row.append(state == null ? '?' : '.');
                        continue;
                    }
                    Character c = cache.get(state);
                    if (c == null) {
                        String name = properties ? BlockStateParser.serialize(state) : BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
                        c = symbols.computeIfAbsent(name, signs::next);
                        cache.put(state, c);
                    }
                    row.append(c.charValue());
                }
                rows.add(row.toString());
            }
            if (last != null && last.get("rows").equals(rows)) {
                last.addProperty("times", y - last.get("y").getAsInt() + 1);
                continue;
            }
            last = new JsonObject();
            last.addProperty("y", y);
            last.add("rows", rows);
            layers.add(last);
        }
        JsonObject palette = new JsonObject();
        symbols.forEach((name, c) -> palette.addProperty(String.valueOf(c), name));
        JsonObject out = new JsonObject();
        out.addProperty("dimension", Dims.id(level));
        JsonArray origin = new JsonArray();
        origin.add(minX);
        origin.add(minY);
        origin.add(minZ);
        out.add("origin", origin);
        JsonArray size = new JsonArray();
        size.add(sx);
        size.add(sy);
        size.add(sz);
        out.add("size", size);
        out.add("palette", palette);
        out.add("layers", layers);
        out.addProperty("legend", "layers from bottom to top, one with times standing for that many alike from its y up; rows are z from north to south; characters are x from west to east; '.' air, '?' not loaded");
        return out;
    }

    /** One sign per name: the first letter of the block's path where it is free (lowercase, then uppercase), else the next free one, past ASCII other letters. */
    static final class Signs {
        private final BitSet taken = new BitSet();
        private int ascii;
        private char letter = 'À';

        char next(String name) {
            char first = name.charAt(name.indexOf(':') + 1);
            for (char c : new char[] {Character.toLowerCase(first), Character.toUpperCase(first)}) if (SYMBOLS.indexOf(c) >= 0 && !taken.get(c)) return take(c);
            while (ascii < SYMBOLS.length() && taken.get(SYMBOLS.charAt(ascii))) ascii++;
            if (ascii < SYMBOLS.length()) return take(SYMBOLS.charAt(ascii));
            while (!Character.isLetter(letter)) letter++;
            return letter++;
        }

        private char take(char c) {
            taken.set(c);
            return c;
        }
    }
}
