package ua.zentix.almighty.audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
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
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The change journal (plan 4.9, step 8): every block write made while a GM call or GM job runs — builds, commands,
 * functions, scripts alike — is recorded with its state before and after (and the block entity data before), in
 * {@code <world>/almighty/changes/<id>.bin}, appended as it happens, so a crash mid-build leaves an undoable change.
 * Undo is conflict-aware: a position goes back only if it still holds what the change put there. Entities and
 * inventories are not recorded (only block states and block entity data).
 *
 * <p>Recording is switched on per thread ({@link #current}) by the code that runs GM work, and read by the one hook
 * on {@code LevelChunk.setBlockState}; with nothing recording, the hook costs one volatile read. Server thread only,
 * except {@link #read} and the index, which are synchronized.
 */
public final class Journal {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    /** Positions kept over all changes; the oldest changes are dropped beyond it (like build snapshots). */
    public static final long MAX_POSITIONS = 4_000_000;

    /** Any change open on any thread: the hook's fast path. */
    private static final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    private static final ThreadLocal<Change> CURRENT = new ThreadLocal<>();

    public static boolean recording() {
        return open.get() > 0;
    }

    public static Change current() {
        return CURRENT.get();
    }

    /** Run with {@code change} recording on this thread (null: nothing recorded), restoring the previous one. */
    public static <T, E extends Exception> T with(Change change, ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        Change previous = CURRENT.get();
        if (change == null && previous == null) return work.get();
        CURRENT.set(change);
        try {
            return work.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    /** One change: the writes of one GM call and the jobs it started. */
    public final class Change {
        public final long id;
        public final String agent;
        public final String method;
        public final UUID requester;
        public final long time;
        private final Path file;
        private DataOutputStream out;
        private final Map<BlockState, Integer> palette = new IdentityHashMap<>();
        private final List<String> dims = new ArrayList<>();
        private long count;
        private int refs = 1;
        private boolean closed;
        /** A write to disk failed: nothing more is recorded, but the change still closes normally. */
        private boolean failed;
        /**
         * Block entity data saved just before its contents were cleared for a write at that position ({@link #cleared}):
         * the write's record takes it instead of the emptied entity, so an undo brings the chest back full.
         */
        private final Map<Long, CompoundTag> clearedTags = new java.util.HashMap<>();
        private final Map<Long, String> clearedDims = new java.util.HashMap<>();
        /** Where it wrote: dimension → {lo, hi} of every position it recorded (box holds, the recent changes view). */
        private final Map<String, int[][]> bounds = new LinkedHashMap<>();
        Change(long id, String agent, String method, UUID requester) {
            this.id = id;
            this.agent = agent;
            this.method = method;
            this.requester = requester;
            this.time = System.currentTimeMillis();
            this.file = dir.resolve(id + ".bin");
        }

        public long count() {
            return count;
        }

        /** Dimension → {lo, hi} of the positions written so far (a copy). */
        public Map<String, int[][]> bounds() {
            Map<String, int[][]> out = new LinkedHashMap<>();
            for (var e : bounds.entrySet()) out.put(e.getKey(), new int[][]{e.getValue()[0].clone(), e.getValue()[1].clone()});
            return out;
        }

        private void grow(String dim, BlockPos pos) {
            int[][] b = bounds.get(dim);
            if (b == null) {
                bounds.put(dim, new int[][]{{pos.getX(), pos.getY(), pos.getZ()}, {pos.getX(), pos.getY(), pos.getZ()}});
                return;
            }
            b[0][0] = Math.min(b[0][0], pos.getX());
            b[0][1] = Math.min(b[0][1], pos.getY());
            b[0][2] = Math.min(b[0][2], pos.getZ());
            b[1][0] = Math.max(b[1][0], pos.getX());
            b[1][1] = Math.max(b[1][1], pos.getY());
            b[1][2] = Math.max(b[1][2], pos.getZ());
        }

        /** A job continues this change: it ends when the call and every job of it have ended. */
        public Change retain() {
            refs++;
            return this;
        }

        public void release() {
            if (--refs > 0 || closed) return;
            closed = true;
            open.decrementAndGet();
            try {
                if (out != null) out.close();
            } catch (IOException e) {
                LOG.warn("Almighty journal: closing change {}: {}", id, e.toString());
            }
            out = null;
            ended(this);
        }

        /**
         * A container at {@code pos} is about to be emptied before a write there ({@code Clearable.tryClear} in
         * {@code /fill}, {@code /setblock}, {@code /clone} on 1.21.1; a build's own clear): keep its full data for that
         * write's record. Bounded: one entry per position, consumed by the write.
         */
        public void cleared(String dim, BlockPos pos, CompoundTag tag) {
            if (closed || failed || tag == null) return;
            long key = pos.asLong();
            if (clearedTags.containsKey(key) && dim.equals(clearedDims.get(key))) return;
            if (clearedTags.size() >= 65_536) return;
            clearedTags.put(key, tag);
            clearedDims.put(key, dim);
        }

        /** The data to record for a write at {@code pos}: what {@link #cleared} kept, else the entity as it is. */
        public CompoundTag before(String dim, BlockPos pos, CompoundTag now) {
            if (clearedTags.isEmpty()) return now;
            long key = pos.asLong();
            if (!dim.equals(clearedDims.get(key))) return now;
            clearedDims.remove(key);
            CompoundTag kept = clearedTags.remove(key);
            return kept != null ? kept : now;
        }

        /** The hook: one block write of this change. */
        public void record(String dim, BlockPos pos, BlockState before, BlockState after, CompoundTag tagBefore) {
            if (closed || failed) return;
            try {
                if (out == null) {
                    Files.createDirectories(dir);
                    out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file.toFile(), true), 1 << 16));
                    // Who and what, first in the file: after a crash the change is known even if the index never saw it end.
                    JsonObject head = new JsonObject();
                    head.addProperty("id", id);
                    head.addProperty("agent", agent);
                    head.addProperty("method", method);
                    if (requester != null) head.addProperty("requester", requester.toString());
                    head.addProperty("time", time);
                    out.writeByte(4);
                    out.writeUTF(head.toString());
                }
                int d = dims.indexOf(dim);
                if (d < 0) {
                    dims.add(dim);
                    d = dims.size() - 1;
                    out.writeByte(1);
                    out.writeUTF(dim);
                }
                int b = state(before), a = state(after);
                out.writeByte(tagBefore == null ? 2 : 3);
                out.writeByte(d);
                out.writeLong(pos.asLong());
                out.writeInt(b);
                out.writeInt(a);
                if (tagBefore != null) NbtIo.write(tagBefore, out);
                count++;
                total++;
                grow(dim, pos);
            } catch (IOException e) {
                LOG.error("Almighty journal: change {} cannot be written ({}); it will not be fully undoable", id, e.toString());
                failed = true;
            }
        }

        private int state(BlockState s) throws IOException {
            Integer i = palette.get(s);
            if (i != null) return i;
            int n = palette.size();
            palette.put(s, n);
            out.writeByte(0);
            NbtIo.write(NbtUtils.writeBlockState(s), out);
            return n;
        }

        /** Push buffered records to the file (tick end), so a crash loses at most one tick. */
        void flush() {
            try {
                if (out != null) out.flush();
            } catch (IOException e) {
                LOG.warn("Almighty journal: flushing change {}: {}", id, e.toString());
            }
        }
    }

    /** A change read back for undo: positions with their states, in write order. */
    public record Records(List<String> dims, int[] dim, long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tag, int size) {}

    private final Path dir;
    private final Map<Long, JsonObject> index = new LinkedHashMap<>();
    private final List<Change> active = new ArrayList<>();
    private long next = 1;
    private long total;

    public Journal(Path dir) {
        this.dir = dir;
        load();
    }

    /** Open a change for a call with effects (server or bridge thread). */
    public synchronized Change begin(String agent, String method, UUID requester) {
        return begin(agent, method, requester, null, null);
    }

    /**
     * As {@link #begin(String, String, UUID)}, with the requester's name and the agent's {@code summary} of the call
     * (null: none) kept in the index for the recent changes view ({@code changes}; the summary only for the same
     * requester, VISION V23).
     */
    public synchronized Change begin(String agent, String method, UUID requester, String player, String summary) {
        Change c = new Change(next++, agent, method, requester);
        JsonObject e = new JsonObject();
        e.addProperty("id", c.id);
        e.addProperty("agent", agent);
        e.addProperty("method", method);
        if (requester != null) e.addProperty("requester", requester.toString());
        if (player != null) e.addProperty("player", player);
        if (summary != null) e.addProperty("summary", summary);
        e.addProperty("time", c.time);
        e.addProperty("open", true);
        index.put(c.id, e);
        active.add(c);
        open.incrementAndGet();
        return c;
    }

    /** Told on the server thread when a change ends (its call and every job of it), before it leaves the index if empty. */
    public interface Ended {
        void ended(Change c, Map<String, int[][]> bounds);
    }

    private volatile Ended onEnd;

    public void onEnd(Ended listener) {
        this.onEnd = listener;
    }

    /** The box a change's work declared before it wrote (a build's plan), shown as its place while it is open. */
    public synchronized void where(long id, String dim, int[] lo, int[] hi) {
        JsonObject e = index.get(id);
        if (e != null) e.add("where", where(Map.of(dim, new int[][]{lo, hi})));
    }

    private static JsonArray where(Map<String, int[][]> bounds) {
        JsonArray out = new JsonArray();
        for (var b : bounds.entrySet()) {
            JsonObject w = new JsonObject();
            w.addProperty("dimension", b.getKey());
            JsonArray from = new JsonArray(), to = new JsonArray();
            for (int v : b.getValue()[0]) from.add(v);
            for (int v : b.getValue()[1]) to.add(v);
            w.add("from", from);
            w.add("to", to);
            out.add(w);
        }
        return out;
    }

    void ended(Change c) {
        Ended listener = onEnd;
        if (listener != null) {
            try {
                listener.ended(c, c.bounds());
            } catch (RuntimeException ex) {
                LOG.warn("Almighty journal: end listener for change {}: {}", c.id, ex.toString());
            }
        }
        endedInIndex(c);
    }

    private synchronized void endedInIndex(Change c) {
        active.remove(c);
        JsonObject e = index.get(c.id);
        if (e == null) return;
        if (!c.bounds.isEmpty()) e.add("where", where(c.bounds));
        if (c.count == 0) {
            // Nothing written: nothing on disk either (the index never saved it as open with records).
            index.remove(c.id);
            return;
        }
        e.remove("open");
        e.addProperty("positions", c.count);
        trim();
        dirty = true;
    }

    /** Changes kept at most (besides the position budget): one setblock per call must not grow the index without bound. */
    static final int MAX_CHANGES = 1000;
    private boolean dirty;
    private long savedAt;

    /** Tick end: flush what was recorded this tick; save the index at most every 5 seconds. */
    public synchronized void flush() {
        for (Change c : active) c.flush();
        long now = System.currentTimeMillis();
        if (dirty && now - savedAt >= 5_000) {
            savedAt = now;
            dirty = false;
            save();
        }
    }

    /** Server stop: close open changes (their files stay undoable). */
    public synchronized void stop() {
        for (Change c : new ArrayList<>(active)) {
            c.refs = 1;
            c.release();
        }
        save();
    }

    public synchronized JsonObject describe(long id) {
        JsonObject e = index.get(id);
        return e == null ? null : e.deepCopy();
    }

    /** The newest changes, newest first. */
    public synchronized JsonArray list(int limit) {
        return list(limit, e -> true);
    }

    /** The newest changes {@code keep} accepts, newest first (copies). */
    public synchronized JsonArray list(int limit, java.util.function.Predicate<JsonObject> keep) {
        List<JsonObject> all = new ArrayList<>(index.values());
        JsonArray out = new JsonArray();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            if (keep.test(all.get(i))) out.add(all.get(i).deepCopy());
        }
        return out;
    }

    /** Mark a change undone (its undo is a change of its own). */
    public synchronized void undone(long id, long by) {
        JsonObject e = index.get(id);
        if (e != null) {
            e.addProperty("undone_by", by);
            save();
        }
    }

    /** Read a change's records ({@code states}: block state from its saved form). */
    public Records read(long id, Function<CompoundTag, BlockState> states) throws IOException {
        Path f = dir.resolve(id + ".bin");
        List<String> dims = new ArrayList<>();
        List<BlockState> palette = new ArrayList<>();
        int cap = 1024, n = 0;
        int[] dim = new int[cap];
        long[] pos = new long[cap];
        BlockState[] before = new BlockState[cap], after = new BlockState[cap];
        CompoundTag[] tag = new CompoundTag[cap];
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
                            // A block whose mod is gone reads back as air: refuse rather than write air over the world.
                            if (st.isAir() && !name.endsWith("air")) {
                                throw new IOException("change " + id + " has a block that no longer exists: " + name);
                            }
                            palette.add(st);
                        }
                        case 1 -> dims.add(in.readUTF());
                        case 4 -> in.readUTF();
                        case 2, 3 -> {
                            if (n == cap) {
                                cap *= 2;
                                dim = java.util.Arrays.copyOf(dim, cap);
                                pos = java.util.Arrays.copyOf(pos, cap);
                                before = java.util.Arrays.copyOf(before, cap);
                                after = java.util.Arrays.copyOf(after, cap);
                                tag = java.util.Arrays.copyOf(tag, cap);
                            }
                            dim[n] = in.readUnsignedByte();
                            pos[n] = in.readLong();
                            int bi = in.readInt(), ai = in.readInt();
                            if (bi < 0 || bi >= palette.size() || ai < 0 || ai >= palette.size()) throw new IOException("change " + id + " is corrupt");
                            before[n] = palette.get(bi);
                            after[n] = palette.get(ai);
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
        return new Records(dims, dim, pos, before, after, tag, n);
    }

    private void trim() {
        long kept = 0;
        List<Long> ids = new ArrayList<>(index.keySet());
        for (int i = ids.size() - 1; i >= 0; i--) {
            JsonObject e = index.get(ids.get(i));
            kept += e.has("positions") ? e.get("positions").getAsLong() : 0;
            if ((kept > MAX_POSITIONS || ids.size() - i > MAX_CHANGES) && !e.has("open")) {
                index.remove(ids.get(i));
                try {
                    Files.deleteIfExists(dir.resolve(ids.get(i) + ".bin"));
                } catch (IOException ignored) {
                    // Gone already.
                }
            }
        }
        total = Math.min(kept, MAX_POSITIONS);
    }

    private void load() {
        Path f = dir.resolve("index.json");
        // No index yet (a crash before any change ended and the index was first saved): change files still count.
        if (!Files.isRegularFile(f)) {
            recover();
            return;
        }
        try {
            JsonArray a = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray();
            for (var el : a) {
                JsonObject e = el.getAsJsonObject();
                long id = e.get("id").getAsLong();
                if (e.has("open")) {
                    // Open at the last stop or crash: what reached the file is undoable.
                    e.remove("open");
                    e.addProperty("interrupted", true);
                }
                index.put(id, e);
                next = Math.max(next, id + 1);
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Almighty journal: cannot read {}; earlier changes cannot be undone: {}", f, e.toString());
        }
        recover();
    }

    /** Change files the index does not list (a crash before the change ended): listed again from their header. */
    private void recover() {
        if (!Files.isDirectory(dir)) return;
        try (var files = Files.newDirectoryStream(dir, "*.bin")) {
            for (Path f : files) {
                long id;
                try {
                    id = Long.parseLong(f.getFileName().toString().replace(".bin", ""));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (index.containsKey(id)) continue;
                try (DataInputStream in = new DataInputStream(Files.newInputStream(f))) {
                    if (in.readUnsignedByte() != 4) continue;
                    JsonObject head = JsonParser.parseString(in.readUTF()).getAsJsonObject();
                    head.addProperty("interrupted", true);
                    index.put(id, head);
                    next = Math.max(next, id + 1);
                } catch (IOException | RuntimeException e) {
                    LOG.warn("Almighty journal: {} has no readable header: {}", f, e.toString());
                }
            }
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot list {}: {}", dir, e.toString());
        }
    }

    private void save() {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("index.json.tmp");
            JsonArray a = new JsonArray();
            for (JsonObject e : index.values()) a.add(e);
            Files.writeString(tmp, GSON.toJson(a), StandardCharsets.UTF_8);
            Files.move(tmp, dir.resolve("index.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.toString());
        }
    }
}
