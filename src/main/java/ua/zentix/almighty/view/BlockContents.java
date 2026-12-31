package ua.zentix.almighty.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.Observe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What the blocks of a box keep: containers, signs and whatever a mod's block saves, read from its saved data as {@code data get
 * block} reads it, so a chest nobody has opened keeps its loot unrolled. Items are written short, by slot. Server thread.
 */
public final class BlockContents {
    static final int MAX_LISTED = 64;
    /** Characters of one block's data; more is read by itself. */
    static final int MAX_EACH = 6_000;

    private BlockContents() {}

    /** Whether the caller may read what the block at a place keeps; a refusal that holds for all of them is thrown. */
    public interface Allowed {
        boolean at(BlockPos pos) throws RpcException;
    }

    public static void read(ServerLevel level, int[] from, int[] to, Allowed allowed, JsonObject out) throws RpcException {
        int[] lo = new int[3], hi = new int[3];
        for (int a = 0; a < 3; a++) {
            lo[a] = Math.min(from[a], to[a]);
            hi[a] = Math.max(from[a], to[a]);
        }
        List<BlockEntity> found = new ArrayList<>();
        for (int cx = lo[0] >> 4; cx <= hi[0] >> 4; cx++) {
            for (int cz = lo[2] >> 4; cz <= hi[2] >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (BlockEntity e : chunk.getBlockEntities().values()) {
                    BlockPos p = e.getBlockPos();
                    if (p.getX() >= lo[0] && p.getX() <= hi[0] && p.getY() >= lo[1] && p.getY() <= hi[1] && p.getZ() >= lo[2] && p.getZ() <= hi[2]) found.add(e);
                }
            }
        }
        found.sort(Comparator.comparing(BlockEntity::getBlockPos));
        JsonArray list = new JsonArray();
        int withheld = 0, asked = 0;
        for (BlockEntity e : found) {
            if (asked++ == MAX_LISTED) break;
            if (!allowed.at(e.getBlockPos())) {
                withheld++;
                continue;
            }
            CompoundTag saved = e.saveWithFullMetadata(level.registryAccess());
            for (String own : new String[] {"id", "x", "y", "z"}) saved.remove(own);
            JsonElement data = brief(NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, saved));
            JsonObject o = new JsonObject();
            o.add("at", Observe.ints(e.getBlockPos().getX(), e.getBlockPos().getY(), e.getBlockPos().getZ()));
            o.addProperty("block", BuiltInRegistries.BLOCK.getKey(e.getBlockState().getBlock()).toString());
            int size = data.toString().length();
            if (size > MAX_EACH) o.addProperty("too_long", size + " characters: read parts of it with data get block");
            else o.add("data", data);
            list.add(o);
        }
        out.add("contents", list);
        if (withheld > 0) out.addProperty("contents_withheld", withheld + " in a claim where the one asking may not build");
        if (found.size() > MAX_LISTED) out.addProperty("contents_more", found.size() - MAX_LISTED);
    }

    /** Lists of items as {@code {"0": "minecraft:dirt x64"}}, by slot; one with components stays an object. The rest as it is. */
    static JsonElement brief(JsonElement e) {
        if (e.isJsonObject()) {
            JsonObject out = new JsonObject();
            for (var f : e.getAsJsonObject().entrySet()) out.add(f.getKey(), brief(f.getValue()));
            return out;
        }
        if (!e.isJsonArray()) return e;
        JsonArray list = e.getAsJsonArray();
        JsonObject slots = new JsonObject();
        for (JsonElement one : list) {
            if (!(one instanceof JsonObject item) || !item.has("Slot") || !item.has("id") || !item.has("count")) return each(list);
            JsonObject rest = item.deepCopy();
            String slot = rest.remove("Slot").getAsString();
            if (slots.has(slot)) return each(list);
            if (rest.size() == 2) slots.addProperty(slot, item.get("id").getAsString() + " x" + item.get("count").getAsString());
            else slots.add(slot, rest);
        }
        return list.isEmpty() ? list : slots;
    }

    private static JsonArray each(JsonArray list) {
        JsonArray out = new JsonArray();
        for (JsonElement one : list) out.add(brief(one));
        return out;
    }
}
