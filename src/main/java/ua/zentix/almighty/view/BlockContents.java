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
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Observe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * What the blocks of a box keep, beside the box as text ({@link BlockText}): containers, signs and whatever a mod's block saves, read
 * from its saved data as {@code data get block} reads it, so a chest nobody has opened keeps its loot unrolled. Items are written
 * short, by slot. A job, one block after another: a barrel of full shulker boxes takes milliseconds to save, and what was
 * saved is written out off the server thread.
 */
public final class BlockContents extends Job {
    static final int MAX_LISTED = 64;
    /** Characters of one block's data; more is read by itself. */
    static final int MAX_EACH = 6_000;

    /** Why the caller may not read what the block at a place keeps; null: they may. */
    public interface Allowed {
        String refusal(BlockPos pos) throws RpcException;
    }

    private record Kept(BlockPos at, String block, CompoundTag saved) {}

    private final ServerLevel level;
    private final int[] lo = new int[3], hi = new int[3];
    private final boolean properties;
    private final Allowed allowed;
    private final Map<String, Integer> withheld = new LinkedHashMap<>();
    private List<BlockPos> found;
    private List<Kept> kept = new ArrayList<>();
    private int next, unloaded;
    private JsonObject text;
    private CompletableFuture<JsonArray> written;

    public BlockContents(ServerLevel level, int[] from, int[] to, boolean properties, Allowed allowed) {
        super("contents");
        this.level = level;
        this.properties = properties;
        this.allowed = allowed;
        for (int a = 0; a < 3; a++) {
            lo[a] = Math.min(from[a], to[a]);
            hi[a] = Math.max(from[a], to[a]);
        }
    }

    @Override
    protected void step(Budget budget) {
        running();
        if (found == null) {
            text = BlockText.read(level, lo, hi, properties);
            find();
        }
        while (written == null) {
            if (next == Math.min(found.size(), MAX_LISTED)) {
                List<Kept> all = kept;
                kept = null;
                written = CompletableFuture.supplyAsync(() -> written(all));
                return;
            }
            try {
                read(found.get(next++));
            } catch (RpcException e) {
                fail(e.code(), e.getMessage());
                return;
            }
            if (!budget.left()) return;
        }
        if (!written.isDone()) return;
        if (written.isCompletedExceptionally()) {
            fail("internal", "What the blocks hold cannot be written out: " + written.exceptionNow());
            return;
        }
        finish();
    }

    /** Nothing to do but to wait for what is written out. */
    @Override
    protected boolean working() {
        return written == null || written.isDone();
    }

    private void find() {
        found = new ArrayList<>();
        for (int cx = lo[0] >> 4; cx <= hi[0] >> 4; cx++) {
            for (int cz = lo[2] >> 4; cz <= hi[2] >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                // Those a chunk that never ticked still has as saved data, too.
                for (BlockPos p : chunk.getBlockEntitiesPos()) {
                    if (p.getX() >= lo[0] && p.getX() <= hi[0] && p.getY() >= lo[1] && p.getY() <= hi[1] && p.getZ() >= lo[2] && p.getZ() <= hi[2]) found.add(p.immutable());
                }
            }
        }
        found.sort(Comparator.naturalOrder());
    }

    private void read(BlockPos at) throws RpcException {
        // It may have gone since the first look.
        LevelChunk chunk = level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4);
        if (chunk == null) {
            unloaded++;
            return;
        }
        BlockEntity e = chunk.getBlockEntity(at);
        if (e == null) return;
        String refusal = allowed.refusal(at);
        if (refusal != null) {
            withheld.merge(refusal, 1, Integer::sum);
            return;
        }
        kept.add(new Kept(at, BuiltInRegistries.BLOCK.getKey(e.getBlockState().getBlock()).toString(), e.saveWithFullMetadata(level.registryAccess())));
    }

    private static JsonArray written(List<Kept> all) {
        JsonArray list = new JsonArray();
        for (Kept k : all) {
            for (String own : new String[] {"id", "x", "y", "z"}) k.saved().remove(own);
            JsonElement data = brief(NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, k.saved()));
            JsonObject o = new JsonObject();
            o.add("at", Observe.ints(k.at().getX(), k.at().getY(), k.at().getZ()));
            o.addProperty("block", k.block());
            int size = data.toString().length();
            if (size > MAX_EACH) o.addProperty("too_long", size + " characters: read parts of it with data get block");
            else o.add("data", data);
            list.add(o);
        }
        return list;
    }

    /** The call that waited has it. */
    @Override
    public boolean announce() {
        return unwatched();
    }

    /** One that was stopped keeps nothing of what it read. */
    @Override
    protected void release() {
        if (state() == State.DONE) return;
        kept = null;
        text = null;
        written = null;
    }

    @Override
    protected void details(JsonObject out) {
        if (found != null) out.addProperty("blocks_with_data", found.size());
    }

    /** Claims and zones were asked for one person: anybody else asks for the box themselves. */
    @Override
    public boolean payloadOwn() {
        return true;
    }

    @Override
    protected void payload(JsonObject out) {
        for (var e : text.entrySet()) out.add(e.getKey(), e.getValue());
        out.add("contents", written.join());
        if (!withheld.isEmpty()) {
            JsonObject why = new JsonObject();
            withheld.forEach(why::addProperty);
            out.add("contents_withheld", why);
        }
        if (unloaded > 0) out.addProperty("contents_not_loaded", unloaded);
        if (found.size() > MAX_LISTED) out.addProperty("contents_more", (found.size() - MAX_LISTED) + " more: read a smaller box");
        text = null;
        written = null;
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
