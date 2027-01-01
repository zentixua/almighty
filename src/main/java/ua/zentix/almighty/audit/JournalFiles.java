package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CodecException;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.ReportedException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.platform.Mc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * A change's file: typed records in the order the change made them, written with vanilla's own
 * buffer ({@link Writer}) and read back for undo ({@link #read}).
 *
 * <p>Record types: 0 a block state of the palette, 1 a dimension, 2 a block write, 3 a block write with block entity data
 * before, 4 a rule the change added or removed, 5 a player delta, 7 a summoned entity with the player it was summoned at, 8 what
 * a build write left in a container, 9 a global setting, 10 a block entity's data before an edit, 11 its data after the last one,
 * 12 where it summoned or changed a creature, 13 where a player it changed stood, 14 what it changed of a creature that is no player ({@link CreatureState.Delta}),
 * 15 a creature whose part an undo has settled: what it changed of that one is read no more.
 * A plain block write takes about 12 bytes.
 */
public final class JournalFiles {
    private JournalFiles() {}

    /**
     * A global setting a change set (record type 9): its kind as the global lane names it, the fingerprint the
     * change left, and the vanilla commands that restore the value before ({@code world/Globals}).
     */
    public record Global(String kind, String after, List<String> restore) {}

    /**
     * An entity a change summoned: its dimension, UUID, what it held then ({@link Fingerprints#held}) and the player it
     * was summoned at ({@code Journal.nearest}; null if none).
     */
    public record Summoned(String dim, UUID id, int held, UUID at) {}

    /** A block entity a change edited (a slot, {@code data merge block}): its data before the change's first edit. */
    public record Edited(String dim, long pos, CompoundTag before, CompoundTag after) {}

    /**
     * A change read back for undo: positions with their states, in write order ({@code size} of them); the player
     * deltas ({@link PlayerSnapshot.Delta}, still encoded), what it did to other {@code creatures} and summoned entities, in record order. A block whose mod is
     * gone (its saved name no longer in the registry) is a null state in {@code before}/{@code after}; {@code missing}
     * counts those positions by block name (hole 8): the revert skips them as conflicts and reverts the rest.
     * {@code contents}: per dimension, what its last build write at a position left in a container (a hash; positions it
     * left empty are absent), for the revert's container rule. {@code blockEntities}: block entities it edited
     * without writing their block, their data before; {@code globals}: the global settings it changed, in
     * order; {@code rules}: what it did to rules, in order ({@code rules/RuleUndo}); {@code acted}: where it summoned;
     * {@code stood}: where the players it changed stood, apart, since only who may see them is told by it.
     */
    public record Records(List<String> dims, int[] dim, long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tag, int size,
                          List<CompoundTag> players, List<CompoundTag> creatures, List<Summoned> entities, Map<String, Integer> missing,
                          Map<String, Long2IntOpenHashMap> contents, List<Edited> blockEntities, List<Global> globals,
                          List<JsonObject> rules, List<At> acted, List<Stood> stood) {
        /** Of a change that recorded nothing. */
        static final Records NONE = new Records(List.of(), new int[0], new long[0], new BlockState[0], new BlockState[0], new CompoundTag[0], 0,
                List.of(), List.of(), List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of());

        /** What it did to creatures alone. */
        Records ofCreatures() {
            return new Records(NONE.dims, NONE.dim, NONE.pos, NONE.before, NONE.after, NONE.tag, 0, List.of(), creatures, List.of(), Map.of(), Map.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        }

        /** Whether anything in it can be undone. */
        public boolean empty() {
            return size == 0 && players.isEmpty() && creatures.isEmpty() && entities.isEmpty() && blockEntities.isEmpty() && globals.isEmpty() && rules.isEmpty();
        }
    }

    /** Characters one text may have: a rule's script is the longest. */
    private static final int TEXT = 1 << 26;

    /** Writes one change's records into memory, from where they are taken to its file ({@link #take}). */
    static final class Writer {
        private final FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        /** What the file has named so far, by its number there. */
        private final Reference2IntOpenHashMap<BlockState> palette = new Reference2IntOpenHashMap<>();
        private final Object2IntOpenHashMap<String> dims = new Object2IntOpenHashMap<>();
        private long taken;

        Writer() {
            palette.defaultReturnValue(-1);
            dims.defaultReturnValue(-1);
        }

        /** Bytes of all records so far. */
        long size() {
            return taken + out.readableBytes();
        }

        /** Whether there are records since the last time. */
        boolean waiting() {
            return out.isReadable();
        }

        /** The records since the last time; null: none. */
        byte[] take() {
            if (!out.isReadable()) return null;
            byte[] records = new byte[out.readableBytes()];
            out.readBytes(records);
            out.clear();
            taken += records.length;
            return records;
        }

        private int state(BlockState s) {
            int i = palette.getInt(s);
            if (i >= 0) return i;
            palette.put(s, i = palette.size());
            out.writeByte(0).writeNbt(NbtUtils.writeBlockState(s));
            return i;
        }

        /** Begins a record that names a place. */
        private FriendlyByteBuf at(int type, String dim, long pos) {
            int d = dim(dim);
            return out.writeByte(type).writeVarInt(d).writeLong(pos);
        }

        private int dim(String dim) {
            int d = dims.getInt(dim);
            if (d >= 0) return d;
            dims.put(dim, d = dims.size());
            out.writeByte(1).writeUtf(dim);
            return d;
        }

        /** One block write, with the block entity data from before it (null: none). */
        void block(String dim, long pos, BlockState before, BlockState after, CompoundTag tagBefore) {
            int b = state(before), a = state(after);
            at(tagBefore == null ? 2 : 3, dim, pos).writeVarInt(b).writeVarInt(a);
            if (tagBefore != null) out.writeNbt(tagBefore);
        }

        /** A rule the change added or removed ({@code rules/RuleUndo}). */
        void rule(JsonObject action) {
            out.writeByte(4).writeUtf(action.toString(), TEXT);
        }

        /** One player's delta, encoded. */
        void player(CompoundTag encoded) {
            out.writeByte(5).writeNbt(encoded);
        }

        /** What was done to one creature, encoded. */
        void creature(CompoundTag encoded) {
            out.writeByte(14).writeNbt(encoded);
        }

        /** An undo needs no more of what was done to this creature. */
        void settled(UUID creature) {
            out.writeByte(15).writeUUID(creature);
        }

        /** A summoned entity: its UUID, what it held, and the player it was summoned at (null: none). */
        void summoned(String dim, UUID id, int held, UUID at) {
            int d = dim(dim);
            out.writeByte(7).writeVarInt(d).writeUUID(id).writeInt(held);
            out.writeNullable(at, (o, u) -> o.writeLong(u.getMostSignificantBits()).writeLong(u.getLeastSignificantBits()));
        }

        /** What a build write left in a container (0: emptied). */
        void left(String dim, long pos, int contents) {
            at(8, dim, pos).writeInt(contents);
        }

        void global(String kind, String after, List<String> restore) {
            out.writeByte(9).writeUtf(kind, TEXT).writeUtf(after, TEXT).writeVarInt(restore.size());
            for (String r : restore) out.writeUtf(r, TEXT);
        }

        /** A block entity's data before the change's first edit there. */
        void edited(String dim, long pos, CompoundTag before) {
            at(10, dim, pos).writeNbt(before);
        }

        /** Where the change summoned: the record of that names no place. */
        void acted(String dim, long pos) {
            at(12, dim, pos);
        }

        /** Where a player stood when the change did something to them. */
        void stood(String dim, long pos, UUID player) {
            at(13, dim, pos).writeUUID(player);
        }

        /** What the change's last edit of a block entity left in it. */
        void editedAfter(String dim, long pos, CompoundTag now) {
            at(11, dim, pos).writeNbt(now);
        }
    }

    /** One position of one dimension. */
    public record At(String dim, long pos) {}

    /** Where {@code player} stood. */
    public record Stood(String dim, long pos, UUID player) {}

    /**
     * Read change {@code id}'s records from {@code f} ({@code states}: block state from its saved form). A record a crash cut
     * ends it: everything before is undoable.
     */
    static Records read(Path f, long id, Function<CompoundTag, BlockState> states) throws IOException {
        return read(f, id, states, new int[1]);
    }

    /** Takes off change {@code id}'s file the record a crash cut, so that what is written after it is read. */
    static void mend(Path f, long id) throws IOException {
        int[] whole = new int[1];
        read(f, id, t -> net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(), whole);
        if (whole[0] == Files.size(f)) return;
        try (var file = java.nio.channels.FileChannel.open(f, java.nio.file.StandardOpenOption.WRITE)) {
            file.truncate(whole[0]);
        }
    }

    /** {@code whole}: how far its records are whole. */
    private static Records read(Path f, long id, Function<CompoundTag, BlockState> states, int[] whole) throws IOException {
        List<String> dims = new ArrayList<>(), names = new ArrayList<>();
        List<BlockState> palette = new ArrayList<>(), before = new ArrayList<>(), after = new ArrayList<>();
        IntArrayList dim = new IntArrayList();
        LongArrayList pos = new LongArrayList();
        List<CompoundTag> tags = new ArrayList<>(), players = new ArrayList<>(), creatures = new ArrayList<>();
        Set<String> settled = new HashSet<>();
        List<Summoned> entities = new ArrayList<>();
        Map<String, Integer> missing = new TreeMap<>();
        Map<String, Long2IntOpenHashMap> contents = new HashMap<>();
        Map<At, Edited> edits = new LinkedHashMap<>();
        List<Global> globals = new ArrayList<>();
        List<JsonObject> rules = new ArrayList<>();
        List<At> acted = new ArrayList<>();
        List<Stood> stood = new ArrayList<>();
        FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(Files.readAllBytes(f)));
        try {
            while (in.isReadable()) {
                whole[0] = in.readerIndex();
                int type = in.readByte();
                switch (type) {
                    case 0 -> {
                        CompoundTag t = nbt(in);
                        String name = Mc.blockStateName(t);
                        BlockState st = states.apply(t);
                        // A block whose mod is gone reads back as air: never write air for it; its positions are
                        // skipped and named (null here, counted in missing below).
                        palette.add(st.isAir() && !name.endsWith("air") ? null : st);
                        names.add(name);
                    }
                    case 1 -> dims.add(in.readUtf());
                    case 2, 3 -> {
                        int d = in.readVarInt();
                        long at = in.readLong();
                        int b = in.readVarInt(), a = in.readVarInt();
                        CompoundTag tag = type == 3 ? nbt(in) : null;
                        if (d >= dims.size() || b >= palette.size() || a >= palette.size()) throw new IOException("change " + id + " is corrupt");
                        dim.add(d);
                        pos.add(at);
                        before.add(palette.get(b));
                        after.add(palette.get(a));
                        tags.add(tag);
                        if (palette.get(b) == null) missing.merge(names.get(b), 1, Integer::sum);
                        else if (palette.get(a) == null) missing.merge(names.get(a), 1, Integer::sum);
                    }
                    case 4 -> rules.add(JsonParser.parseString(in.readUtf(TEXT)).getAsJsonObject());
                    case 5 -> players.add(nbt(in));
                    case 14 -> creatures.add(nbt(in));
                    case 15 -> settled.add(in.readUUID().toString());
                    case 7 -> entities.add(new Summoned(dims.get(in.readVarInt()), in.readUUID(), in.readInt(),
                            in.readNullable(o -> new UUID(o.readLong(), o.readLong()))));
                    case 8 -> {
                        var byPos = contents.computeIfAbsent(dims.get(in.readVarInt()), x -> new Long2IntOpenHashMap());
                        long at = in.readLong();
                        int hash = in.readInt();
                        if (hash == 0) byPos.remove(at);
                        else byPos.put(at, hash);
                    }
                    case 9 -> {
                        String kind = in.readUtf(TEXT), left = in.readUtf(TEXT);
                        List<String> restore = new ArrayList<>();
                        for (int n = in.readVarInt(); n > 0; n--) restore.add(in.readUtf(TEXT));
                        globals.add(new Global(kind, left, List.copyOf(restore)));
                    }
                    case 10 -> {
                        At at = new At(dims.get(in.readVarInt()), in.readLong());
                        edits.put(at, new Edited(at.dim(), at.pos(), nbt(in), null));
                    }
                    case 11 -> {
                        At at = new At(dims.get(in.readVarInt()), in.readLong());
                        CompoundTag now = nbt(in);
                        edits.computeIfPresent(at, (k, e) -> new Edited(k.dim(), k.pos(), e.before(), now));
                    }
                    case 12 -> acted.add(new At(dims.get(in.readVarInt()), in.readLong()));
                    case 13 -> stood.add(new Stood(dims.get(in.readVarInt()), in.readLong(), in.readUUID()));
                    default -> throw new IOException("unknown record " + type);
                }
            }
            whole[0] = in.readerIndex();
        } catch (IndexOutOfBoundsException | CodecException | ReportedException cut) {
            // The record a crash cut.
        }
        if (!settled.isEmpty()) creatures.removeIf(t -> settled.contains(CreatureState.id(t)));
        return new Records(dims, dim.toIntArray(), pos.toLongArray(), before.toArray(BlockState[]::new), after.toArray(BlockState[]::new),
                tags.toArray(CompoundTag[]::new), pos.size(), players, creatures, entities, missing, contents, List.copyOf(edits.values()), globals, rules, acted, stood);
    }

    private static CompoundTag nbt(FriendlyByteBuf in) {
        return (CompoundTag) in.readNbt(NbtAccounter.unlimitedHeap());
    }
}
