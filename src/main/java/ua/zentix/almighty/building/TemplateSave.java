package ua.zentix.almighty.building;

import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntLinkedOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.platform.AtomicFiles;
import ua.zentix.almighty.world.Observe;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A box read into a vanilla structure template (build op {@code save}): the file a structure block's save writes, in the
 * world's {@code generated} folder, which {@code /place template} and structure blocks read too.
 *
 * <p>Vanilla's own way ({@code StructureTemplate.fillFromWorld}, then {@code save}) reads the whole box and writes the
 * file on the server thread in one tick; here {@link BuildJob} reads it in portions ({@link #read}) and the file is made
 * off the thread ({@link #write}), in the same format: positions and block states, block entities as
 * {@code saveWithId}, structure voids left out, and where it was asked for them the entities ({@link TemplateEntity}), a few in
 * each portion after the last block; else they are counted.
 *
 * <p>The format is a tree of tags, measured at 318 bytes a position (1.21.1), on the heap while the file is written and
 * whenever vanilla reads it. How large a box may be is the owner's {@code work.build_max_blocks}, as for any build.
 */
public final class TemplateSave {
    final ResourceLocation id;
    private final Path file;
    private final int[] lo, size;
    /** Per position (y, then z, then x): its state's number in {@link #palette} plus one; 0: left out. */
    private int[] states;
    private Reference2IntLinkedOpenHashMap<BlockState> palette = new Reference2IntLinkedOpenHashMap<>();
    private Int2ObjectOpenHashMap<CompoundTag> data = new Int2ObjectOpenHashMap<>();
    private final boolean withEntities;
    /** Those in the box as its last block was read, still to be saved, and those saved. */
    private List<Entity> waiting = List.of();
    private ListTag saved = new ListTag();
    private int left, kept;
    /** Its build ended without it (cancelled, failed): a file not begun is not written; one being written is finished. */
    volatile boolean dropped;
    private volatile boolean written;

    /** {@code lo} and {@code hi}: the box's lowest and highest corner. */
    TemplateSave(ResourceLocation id, Path file, int[] lo, int[] hi, boolean withEntities) {
        this.withEntities = withEntities;
        this.id = id;
        this.file = file;
        this.lo = lo.clone();
        this.size = new int[] {hi[0] - lo[0] + 1, hi[1] - lo[1] + 1, hi[2] - lo[2] + 1};
        this.states = new int[size[0] * size[1] * size[2]];
    }

    /**
     * Read one position of the box; with its last one (they come in this order) also list the loaded entities in it:
     * each box's in the portion that ends it, not all boxes' in one tick. Server thread.
     */
    void read(ServerLevel level, BlockPos pos, BlockState state, BlockEntity be) {
        int at = ((pos.getY() - lo[1]) * size[2] + pos.getZ() - lo[2]) * size[0] + pos.getX() - lo[0];
        if (at == states.length - 1) {
            AABB box = new AABB(lo[0], lo[1], lo[2], lo[0] + size[0], lo[1] + size[1], lo[2] + size[2]);
            // A rider is saved with what it rides; what only reaches into the box belongs beside it.
            List<Entity> there = level.getEntities((Entity) null, box, e -> !(e instanceof Player) && (!withEntities || !e.isPassenger() && box.contains(e.position())));
            if (withEntities) {
                waiting = new ArrayList<>(there);
                waiting.removeIf(e -> !TemplateEntity.stays(e));
            }
            left = there.size() - waiting.size();
        }
        if (state.is(Blocks.STRUCTURE_VOID)) return;
        int known = palette.getInt(state);
        if (known == 0) palette.put(state, known = palette.size() + 1);
        states[at] = known;
        if (be != null) data.put(at, data(be, level.registryAccess()));
    }

    /** Saves the next entity of the box; false: there is none. Server thread. */
    boolean readEntity() {
        if (waiting.isEmpty()) return false;
        Entity e = waiting.removeLast();
        if (e.isRemoved()) return true;
        CompoundTag nbt;
        try {
            nbt = TemplateEntity.save(e);
        } catch (RuntimeException broken) {
            // A mod's entity that cannot be saved: said as left out.
            left++;
            return true;
        }
        BlockPos block = e instanceof HangingEntity h ? h.getPos() : BlockPos.containing(e.position());
        CompoundTag entity = new CompoundTag();
        ListTag pos = new ListTag();
        for (double d : new double[] {e.getX() - lo[0], e.getY() - lo[1], e.getZ() - lo[2]}) pos.add(DoubleTag.valueOf(d));
        entity.put("pos", pos);
        entity.put("blockPos", ints(block.getX() - lo[0], block.getY() - lo[1], block.getZ() - lo[2]));
        entity.put("nbt", nbt);
        saved.add(entity);
        kept++;
        return true;
    }

    /** A block entity's data as a template holds it: vanilla's {@code saveWithId}, everything but where it stands. */
    static CompoundTag data(BlockEntity be, HolderLookup.Provider registries) {
        CompoundTag tag = be.saveWithFullMetadata(registries);
        for (String place : new String[] {"x", "y", "z"}) tag.remove(place);
        return tag;
    }

    /** Write the file; never over one that is there, since nothing would bring that back. Off the server thread. */
    void write() throws IOException {
        synchronized (TemplateSave.class) {
            if (dropped) return;
            if (Files.exists(file)) throw new FileAlreadyExistsException("template " + id + " exists by now");
            AtomicFiles.write(file, false, out -> NbtIo.writeCompressed(tag(), out));
            written = true;
        }
    }

    boolean written() {
        return written;
    }

    /** Let go of what was read: finished jobs stay in the history. */
    void clear() {
        states = null;
        palette = null;
        data = null;
        saved = null;
        waiting = List.of();
    }

    private CompoundTag tag() {
        ListTag blocks = new ListTag();
        for (int at = 0; at < states.length; at++) {
            if (states[at] == 0) continue;
            CompoundTag block = new CompoundTag();
            block.put("pos", ints(at % size[0], at / size[0] / size[2], at / size[0] % size[2]));
            block.putInt("state", states[at] - 1);
            CompoundTag nbt = data.get(at);
            if (nbt != null) block.put("nbt", nbt);
            blocks.add(block);
        }
        ListTag states = new ListTag();
        for (BlockState state : palette.keySet()) states.add(NbtUtils.writeBlockState(state));
        CompoundTag tag = new CompoundTag();
        tag.put("size", ints(size));
        tag.put("palette", states);
        tag.put("blocks", blocks);
        tag.put("entities", saved);
        return NbtUtils.addCurrentDataVersion(tag);
    }

    private static ListTag ints(int... values) {
        ListTag list = new ListTag();
        for (int v : values) list.add(IntTag.valueOf(v));
        return list;
    }

    /** What was saved, with the {@code origin} that puts it back in its place. */
    JsonObject describe() {
        JsonObject o = new JsonObject();
        o.addProperty("template", id.toString());
        o.add("origin", Observe.ints(lo));
        if (kept > 0) o.addProperty("entities", kept);
        if (left > 0) o.addProperty("entities_left_out", left);
        return o;
    }
}
