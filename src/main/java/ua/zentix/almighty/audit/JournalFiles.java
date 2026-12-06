package ua.zentix.almighty.audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.platform.Mc;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The journal's on-disk format: a change file ({@code <id>.bin}, typed records appended as the change records, read back
 * for undo) and the index ({@code index.json}, one line per change). {@link Journal} keeps the changes, the index and
 * its lock; this class only encodes and decodes them.
 *
 * <p>Record types of a change file: 0 a block state of the palette, 1 a dimension, 2 a block write, 3 a block write
 * with block entity data before, 4 the header (who and what), 5 a player delta, 7 a summoned entity with the player it
 * was summoned at (6: the same without that player, still read), 8 what a build write left in a container, 9 a global
 * setting, 10 a block entity's data before an edit, 11 its data at the change's end.
 */
public final class JournalFiles {
    /** One line per change in the index ({@link #line}). */
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private JournalFiles() {}

    /**
     * A global setting a change set (record type 9, E3.2): its kind as the global lane names it, the fingerprint the
     * change left, and the vanilla commands that restore the value before ({@code world/Globals}).
     */
    public record Global(String kind, String after, List<String> restore) {}

    /**
     * An entity a change summoned: its dimension, UUID, what it held then ({@link Fingerprints#held}) and the player it
     * was summoned at ({@code Journal.nearest}; null if none).
     */
    public record Summoned(String dim, UUID id, int held, UUID at) {}

    /** A block entity a change edited (a slot, {@code data merge block}): its data before the change's first edit (E3.3). */
    public record Edited(String dim, long pos, CompoundTag before, CompoundTag after) {}

    /**
     * A change read back for undo: positions with their states, in write order ({@code size} of them); the player
     * deltas ({@link PlayerSnapshot.Delta}, still encoded) and summoned entities, in record order. A block whose mod is
     * gone (its saved name no longer in the registry) is a null state in {@code before}/{@code after}; {@code missing}
     * counts those positions by block name (hole 8, E0.10): the revert skips them as conflicts and reverts the rest.
     * {@code contents}: per dimension, what its last build write at a position left in a container (a hash; positions it
     * left empty are absent), for the revert's container rule (E3.1). {@code blockEntities}: block entities it edited
     * without writing their block (E3.3), their data before; {@code globals}: the global settings it changed, in
     * order (E3.2).
     */
    public record Records(List<String> dims, int[] dim, long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tag, int size,
                          List<CompoundTag> players, List<Summoned> entities, Map<String, Integer> missing,
                          Map<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> contents, List<Edited> blockEntities, List<Global> globals) {
        /** Whether anything in it can be undone. */
        public boolean empty() {
            return size == 0 && players.isEmpty() && entities.isEmpty() && blockEntities.isEmpty() && globals.isEmpty();
        }
    }

    // ---- Writing a change file (server thread, through the change's own stream) ----

    /** A change file opened for appending, with its header first (type 4): after a crash the change is known even if the index never saw it end. */
    static DataOutputStream append(Path file, long id, String agent, String method, UUID requester, String scope, long time) throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file.toFile(), true), 1 << 16));
        JsonObject head = new JsonObject();
        head.addProperty("id", id);
        head.addProperty("agent", agent);
        head.addProperty("method", method);
        if (requester != null) head.addProperty("requester", requester.toString());
        if (scope != null) head.addProperty("scope", scope);
        head.addProperty("time", time);
        out.writeByte(4);
        out.writeUTF(head.toString());
        return out;
    }

    /** A block state joining the file's palette (type 0); later records name it by its index. */
    static void state(DataOutputStream out, BlockState s) throws IOException {
        out.writeByte(0);
        NbtIo.write(NbtUtils.writeBlockState(s), out);
    }

    /** A dimension joining the file's list (type 1); later records name it by its index. */
    static void dim(DataOutputStream out, String dim) throws IOException {
        out.writeByte(1);
        out.writeUTF(dim);
    }

    /** One block write (type 2, or 3 with the block entity data before): palette indices of the states before and after. */
    static void block(DataOutputStream out, int dim, long pos, int before, int after, CompoundTag tagBefore) throws IOException {
        out.writeByte(tagBefore == null ? 2 : 3);
        out.writeByte(dim);
        out.writeLong(pos);
        out.writeInt(before);
        out.writeInt(after);
        if (tagBefore != null) NbtIo.write(tagBefore, out);
    }

    /** One player's delta, encoded (type 5). */
    static void player(DataOutputStream out, CompoundTag encoded) throws IOException {
        out.writeByte(5);
        NbtIo.write(encoded, out);
    }

    /** A summoned entity (type 7): its UUID, what it held, and the player it was summoned at (null: none). */
    static void summoned(DataOutputStream out, int dim, UUID id, int held, UUID at) throws IOException {
        out.writeByte(7);
        out.writeByte(dim);
        out.writeLong(id.getMostSignificantBits());
        out.writeLong(id.getLeastSignificantBits());
        out.writeInt(held);
        out.writeLong(at == null ? 0 : at.getMostSignificantBits());
        out.writeLong(at == null ? 0 : at.getLeastSignificantBits());
    }

    /** What a build write left in a container (type 8; 0: emptied). */
    static void left(DataOutputStream out, int dim, long pos, int contents) throws IOException {
        out.writeByte(8);
        out.writeByte(dim);
        out.writeLong(pos);
        out.writeInt(contents);
    }

    /** A global setting (type 9). */
    static void global(DataOutputStream out, String kind, String after, List<String> restore) throws IOException {
        out.writeByte(9);
        out.writeUTF(kind);
        out.writeUTF(after);
        out.writeByte(restore.size());
        for (String r : restore) out.writeUTF(r);
    }

    /** A block entity's data before the change's first edit there (type 10). */
    static void edited(DataOutputStream out, int dim, long pos, CompoundTag before) throws IOException {
        out.writeByte(10);
        out.writeByte(dim);
        out.writeLong(pos);
        NbtIo.write(before, out);
    }

    /** What an edited block entity holds at the change's end (type 11; null: gone). */
    static void editedAfter(DataOutputStream out, int dim, long pos, CompoundTag now) throws IOException {
        out.writeByte(11);
        out.writeByte(dim);
        out.writeLong(pos);
        out.writeBoolean(now != null);
        if (now != null) NbtIo.write(now, out);
    }

    // ---- Reading a change file ----

    /** Read change {@code id}'s records from {@code f} ({@code states}: block state from its saved form). A torn last record ends it. */
    static Records read(Path f, long id, Function<CompoundTag, BlockState> states) throws IOException {
        List<String> dims = new ArrayList<>();
        int cap = 1024, n = 0;
        int[] dim = new int[cap];
        long[] pos = new long[cap];
        BlockState[] before = new BlockState[cap], after = new BlockState[cap];
        CompoundTag[] tag = new CompoundTag[cap];
        List<CompoundTag> players = new ArrayList<>();
        List<Summoned> entities = new ArrayList<>();
        Map<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> contents = new java.util.HashMap<>();
        Map<String, Integer> missing = new java.util.TreeMap<>();
        List<Global> globals = new ArrayList<>();
        List<Edited> edits = new ArrayList<>();
        List<BlockState> palette = new ArrayList<>();
        List<String> paletteNames = new ArrayList<>();
        List<Integer> fileDims = new ArrayList<>();
        try (InputStream raw = Files.newInputStream(f); DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(raw))) {
            while (true) {
                int type;
                try {
                    type = in.readUnsignedByte();
                } catch (EOFException end) {
                    break;
                }
                try {
                    switch (type) {
                        case 0 -> {
                            CompoundTag t = NbtIo.read(in, NbtAccounter.unlimitedHeap());
                            String name = Mc.blockStateName(t);
                            BlockState st = states.apply(t);
                            // A block whose mod is gone reads back as air: never write air for it; its positions are
                            // skipped and named (null here, counted in missing below).
                            palette.add(st.isAir() && !name.endsWith("air") ? null : st);
                            paletteNames.add(name);
                        }
                        case 1 -> {
                            String d = in.readUTF();
                            int g = dims.indexOf(d);
                            if (g < 0) {
                                dims.add(d);
                                g = dims.size() - 1;
                            }
                            fileDims.add(g);
                        }
                        case 4 -> in.readUTF();
                        case 9 -> {
                            String gKind = in.readUTF(), gAfter = in.readUTF();
                            int gn = in.readUnsignedByte();
                            List<String> restore = new ArrayList<>();
                            for (int i = 0; i < gn; i++) restore.add(in.readUTF());
                            globals.add(new Global(gKind, gAfter, List.copyOf(restore)));
                        }
                        case 10 -> {
                            int d = in.readUnsignedByte();
                            long at = in.readLong();
                            CompoundTag before10 = NbtIo.read(in, NbtAccounter.unlimitedHeap());
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            edits.add(new Edited(dims.get(fileDims.get(d)), at, before10, null));
                        }
                        case 11 -> {
                            int d = in.readUnsignedByte();
                            long at = in.readLong();
                            CompoundTag after11 = in.readBoolean() ? NbtIo.read(in, NbtAccounter.unlimitedHeap()) : null;
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            String where = dims.get(fileDims.get(d));
                            for (int i = 0; i < edits.size(); i++) {
                                Edited e = edits.get(i);
                                if (e.pos() == at && e.dim().equals(where)) edits.set(i, new Edited(e.dim(), e.pos(), e.before(), after11));
                            }
                        }
                        case 8 -> {
                            int d = in.readUnsignedByte();
                            long at = in.readLong();
                            int hash = in.readInt();
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            var byPos = contents.computeIfAbsent(dims.get(fileDims.get(d)), x -> new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
                            if (hash == 0) byPos.remove(at);
                            else byPos.put(at, hash);
                        }
                        case 5 -> players.add(NbtIo.read(in, NbtAccounter.unlimitedHeap()));
                        case 6, 7 -> {
                            int d = in.readUnsignedByte();
                            long most = in.readLong(), least = in.readLong();
                            int held = in.readInt();
                            UUID at = null;
                            if (type == 7) {
                                long am = in.readLong(), al = in.readLong();
                                if (am != 0 || al != 0) at = new UUID(am, al);
                            }
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            entities.add(new Summoned(dims.get(fileDims.get(d)), new UUID(most, least), held, at));
                        }
                        case 2, 3 -> {
                            if (n == cap) {
                                cap *= 2;
                                dim = java.util.Arrays.copyOf(dim, cap);
                                pos = java.util.Arrays.copyOf(pos, cap);
                                before = java.util.Arrays.copyOf(before, cap);
                                after = java.util.Arrays.copyOf(after, cap);
                                tag = java.util.Arrays.copyOf(tag, cap);
                            }
                            int fd = in.readUnsignedByte();
                            if (fd >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            dim[n] = fileDims.get(fd);
                            pos[n] = in.readLong();
                            int bi = in.readInt(), ai = in.readInt();
                            if (bi < 0 || bi >= palette.size() || ai < 0 || ai >= palette.size()) throw new IOException("change " + id + " is corrupt");
                            before[n] = palette.get(bi);
                            after[n] = palette.get(ai);
                            if (before[n] == null) missing.merge(paletteNames.get(bi), 1, Integer::sum);
                            else if (after[n] == null) missing.merge(paletteNames.get(ai), 1, Integer::sum);
                            tag[n] = type == 3 ? NbtIo.read(in, NbtAccounter.unlimitedHeap()) : null;
                            n++;
                        }
                        default -> throw new IOException("unknown record " + type);
                    }
                } catch (EOFException torn) {
                    // A crash mid-write: everything before the torn record is undoable.
                    break;
                }
            }
        }
        return new Records(dims, dim, pos, before, after, tag, n, players, entities, missing, contents, edits, globals);
    }

    /** A change file's header (type 4, first in the file), or null if it does not start with one. */
    static JsonObject header(Path f) throws IOException {
        try (DataInputStream in = new DataInputStream(Files.newInputStream(f))) {
            if (in.readUnsignedByte() != 4) return null;
            return JsonParser.parseString(in.readUTF()).getAsJsonObject();
        }
    }

    // ---- The index ----

    /** The index's entries as saved, oldest first. */
    static JsonArray readIndex(Path f) throws IOException {
        return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray();
    }

    /** One index entry serialized as its line. */
    static String line(JsonObject entry) {
        return GSON.toJson(entry);
    }

    /** Write the index, one change per line ({@link #line}), replaced atomically. */
    static void writeIndex(Path f, List<String> entries) throws IOException {
        ua.zentix.almighty.platform.AtomicFiles.write(f, false, out -> {
            var w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8));
            w.write("[\n");
            for (int i = 0; i < entries.size(); i++) {
                w.write(entries.get(i));
                w.write(i < entries.size() - 1 ? ",\n" : "\n");
            }
            w.write("]\n");
            w.flush();
        });
    }
}
