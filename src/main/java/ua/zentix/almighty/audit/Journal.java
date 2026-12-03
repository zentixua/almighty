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
import java.util.ArrayDeque;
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
 * Undo is conflict-aware: a position goes back only if it still holds what the change put there. Besides blocks, a
 * change records what its call did to players ({@link PlayerSnapshot}: inventory slots, effects, experience, game mode,
 * place) and the entities it summoned (tagged {@code almighty.c<change>}, {@link #summonTag}), so undo discards them
 * (in loaded chunks) and puts players back (feedback F6); entities its commands moved or rewrote ({@link EntitySnapshots},
 * G53), living entities it killed (E3.4) and block entity edits (E3.3) too. Item drops are not recorded.
 *
 * <p>Recording is switched on per thread ({@link #current}) by the code that runs GM work, and read by the one hook
 * on {@code LevelChunk.setBlockState}; with nothing recording, the hook costs one volatile read. Server thread only,
 * except {@link #read} and the index, which are synchronized.
 */
public final class Journal {
    private static final Logger LOG = LogUtils.getLogger();
    /** One line per change in the index ({@link #save}). */
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    /**
     * Twice the positions one change records at most: beyond half of it a change is truncated (E0.11), so undoing one
     * change never reads more than 2 million positions (about 36 MB).
     */
    public static final long MAX_POSITIONS = 4_000_000;
    /** Block entities one change saves before edits at most (E3.3); beyond, its undo is partial. */
    static final int EDITED_MAX = 4096;
    /** Written positions a change remembers for {@link Change#covers}; beyond, every position counts as covered. */
    static final int WRITTEN_MAX = 65_536;
    /** The position budget of this journal ({@link #MAX_POSITIONS}; smaller only in tests, on a journal of their own). */
    private volatile long budget = MAX_POSITIONS;
    /**
     * Bytes kept on disk over all changes (their files and index entries; owner setting {@code journal.max_mb}): the
     * oldest changes are dropped beyond it, and one change records at most half of it (E3.7; 4 million positions are
     * about 73 MB).
     */
    private volatile long maxBytes = 256L << 20;
    /** Age kept (owner setting {@code journal.max_days}): older changes are dropped (E3.7). */
    private volatile long maxAgeMs = 30L * 24 * 3600 * 1000;

    /** Tests: a smaller position budget for this journal (never the server's own: other tests share it). */
    public void budget(long positions) {
        this.budget = positions;
    }

    /** The owner's bounds ({@code journal.max_mb}, {@code journal.max_days}); applied at the next prune. */
    public void limits(long maxBytes, long maxAgeMs) {
        this.maxBytes = Math.max(1, maxBytes);
        this.maxAgeMs = Math.max(1, maxAgeMs);
    }

    /** Any change open on any thread: the hook's fast path. */
    private static final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    private static final ThreadLocal<Change> CURRENT = new ThreadLocal<>();

    public static boolean recording() {
        return open.get() > 0;
    }

    public static Change current() {
        return CURRENT.get();
    }

    /**
     * The hooks' entry ({@code mixin/BlockEntityEditMixin}): a block entity is about to be edited. While GM work records
     * on this thread, its data before goes into the change once per position (E3.3); otherwise one volatile read.
     */
    public static void beforeEdit(net.minecraft.world.level.block.entity.BlockEntity be) {
        if (!recording()) return;
        Change c = CURRENT.get();
        if (c == null || !(be.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        String dim = Mc.id(level.dimension()).toString();
        if (c.covers(dim, be.getBlockPos())) return;
        try {
            c.beforeEdit(dim, be.getBlockPos(), be.saveWithFullMetadata(level.registryAccess()));
        } catch (RuntimeException e) {
            c.unrecorded();
            LOG.warn("Almighty journal: could not keep a block entity at {} before its edit: {}", be.getBlockPos(), e.toString());
        }
    }

    /**
     * A block entity reports a change ({@code setChanged}, after the edit): one no before-hook saw and no block write
     * covers (a mod's container, an item handler) makes the change's undo partial (E3.3).
     */
    public static void changed(net.minecraft.world.level.block.entity.BlockEntity be) {
        if (!recording()) return;
        Change c = CURRENT.get();
        if (c == null || !(be.getLevel() instanceof net.minecraft.server.level.ServerLevel level)) return;
        if (!c.writtenFull() && !c.covers(Mc.id(level.dimension()).toString(), be.getBlockPos())) c.unrecorded();
    }

    /** How to read a block entity's data now (dimension → position → data or null), set by the server (E3.3). */
    private static volatile Function<String, Function<Long, CompoundTag>> reader;

    public static void reader(Function<String, Function<Long, CompoundTag>> read) {
        reader = read;
    }

    /** Make {@code change} the one recording on this thread (an explosion, a fire tick); returns the one before. */
    public static Change enter(Change change) {
        Change previous = CURRENT.get();
        CURRENT.set(change);
        return previous;
    }

    /** Back to {@code previous} after {@link #enter}. */
    public static void exit(Change previous) {
        if (previous == null) {
            CURRENT.remove();
            // A break whose call threw left its frame open: it never gathers later, unrelated items (G12).
            BREAKING.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    /** Run with {@code change} recording on this thread (null: nothing recorded), restoring the previous one. */
    public static <T, E extends Exception> T with(Change change, ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        Change previous = CURRENT.get();
        if (change == null && previous == null) return work.get();
        CURRENT.set(change);
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
                // A death whose die threw left its record half done: never let it gather later, unrelated drops (E3.4).
                DYING.remove();
                EntitySnapshots.clear();
                BREAKING.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /**
     * A global setting a change set (record type 9, E3.2): its kind as the global lane names it, the fingerprint the
     * change left, and the vanilla commands that restore the value before ({@code world/Globals}).
     */
    public record Global(String kind, String after, List<String> restore) {}

    /** One change: the writes of one GM call and the jobs it started. */
    public final class Change {
        public final long id;
        public final String agent;
        public final String method;
        public final UUID requester;
        /**
         * G13: this change's commands are checked against other owners' holds before each runs (a script call's or a
         * rule's below the owner, {@code act/CommandRunner}): one whose box meets another's hold does not run, and the
         * first such refusal is kept here for the call to answer busy.
         */
        public volatile boolean guarded;
        private volatile String heldOff;

        /** The first command this change was kept from (another owner's hold), or null. */
        public String heldOff() {
            return heldOff;
        }

        public void heldOff(String why) {
            if (heldOff == null) heldOff = why;
        }
        public final long time;
        private final Path file;
        private DataOutputStream out;
        private final Map<BlockState, Integer> palette = new IdentityHashMap<>();
        private final List<String> dims = new ArrayList<>();
        private long count;
        /** Block writes alone (the index's {@code positions}); {@link #count} also counts player deltas and entities. */
        private long blocks;
        private int entities;
        /** Chunks written, per dimension index (the index's {@code area}: who a change touched, F7); bounded. */
        private final Map<Integer, java.util.Set<Long>> chunks = new java.util.HashMap<>();
        private final Map<Integer, int[]> boxes = new java.util.HashMap<>();
        /** Players whose state this change altered (the index's {@code players}, newest first in {@code changes}). */
        private final java.util.LinkedHashSet<UUID> players = new java.util.LinkedHashSet<>();
        /** Players nearest to where its entities were summoned (the index's {@code near}, F7); bounded. */
        private final java.util.LinkedHashSet<UUID> near = new java.util.LinkedHashSet<>();
        private int refs = 1;
        private boolean closed;
        /** A write to disk failed: nothing more is recorded, but the change still closes normally (index: {@code failed}). */
        private boolean failed;
        /**
         * It reached the journal's whole position budget alone: later writes are not recorded, so its undo reverts only
         * the first positions up to the budget (index: {@code truncated}; E0.11, never deleted silently).
         */
        private boolean truncated;
        /** It changed what the journal does not record ({@link #unrecorded}). */
        private boolean unrecorded;
        /** Entities its commands targeted, kept before their first touch (G53, {@link EntitySnapshots}); bounded. */
        private final Map<UUID, EntitySnapshots.Snap> snaps = new LinkedHashMap<>();
        /** Kept entities a command touched since its bracket last ended: their state after is read when it ends. */
        private final java.util.Set<UUID> touched = new java.util.LinkedHashSet<>();
        /** Entities it recorded as moved or rewritten (a later record of the same one counts once). */
        private final java.util.Set<UUID> movedIds = new java.util.HashSet<>();
        private long snapBytes;
        /** Entities it left moved or rewritten (the index's {@code moved}). */
        private int moved;
        /**
         * Positions whose block entity it saved before an edit ({@link #beforeEdit}), per dimension index, with that
         * data until a block write there takes it as its own data before (then the write's undo restores it).
         */
        private final Map<Integer, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<CompoundTag>> edited = new java.util.HashMap<>();
        private int editedCount;
        /** Positions its block writes touched, per dimension index, up to {@link #WRITTEN_MAX} ({@link #covers}). */
        private final Map<Integer, it.unimi.dsi.fastutil.longs.LongOpenHashSet> written = new java.util.HashMap<>();
        private int writtenCount;
        /** Positions this change's build writes left a full container at ({@link #left}): an emptying later is recorded. */
        private final java.util.Set<String> leftFull = new java.util.HashSet<>();

        /** Why this change is not fully undoable ({@code failed}, {@code truncated}), or null. */
        public String partial() {
            return failed ? "failed" : truncated ? "truncated" : unrecorded ? "unrecorded" : unrestorable ? "effects" : null;
        }

        /** One of its commands has an effect undo does not fully bring back (its table entry's {@code undoable}, G59). */
        private boolean unrestorable;

        /** A command of this change ran an effect the tables mark {@code none} or {@code partial}: its undo is partial (G59). */
        public void unrestorable() {
            unrestorable = true;
        }

        /** It changed what the journal does not record (a killed item or vehicle, E3.4; scores, teams, boss bars, E3.2; a mod's container or item handler, E3.3; a script's or rule's global setting, G51): its undo is partial. */
        public void unrecorded() {
            unrecorded = true;
        }

        /** A living entity it killed and the drops of that death (record type 12, E3.4). */
        void killed(Dying k) {
            if (closed || failed) return;
            try {
                open();
                int d = dim(k.dim);
                out.writeByte(12);
                out.writeByte(d);
                out.writeLong(k.uuid.getMostSignificantBits());
                out.writeLong(k.uuid.getLeastSignificantBits());
                out.writeDouble(k.x);
                out.writeDouble(k.y);
                out.writeDouble(k.z);
                NbtIo.write(k.entity, out);
                for (List<UUID> list : List.of(k.drops, k.orbs)) {
                    out.writeInt(list.size());
                    for (UUID u : list) {
                        out.writeLong(u.getMostSignificantBits());
                        out.writeLong(u.getLeastSignificantBits());
                    }
                }
                for (int h : k.dropped) out.writeInt(h);
                count++;
                idle = 0;
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * An entity one of its commands targets, before that command runs (G53): its place, rotation and data, once per
         * change (record type 15). Beyond {@link EntitySnapshots#MAX_PER_CHANGE} entities or
         * {@link EntitySnapshots#MAX_BYTES} its undo is partial.
         */
        void entityBefore(net.minecraft.world.entity.Entity e) {
            if (closed || failed) return;
            if (snaps.containsKey(e.getUUID())) {
                touched.add(e.getUUID());
                return;
            }
            if (snaps.size() >= EntitySnapshots.MAX_PER_CHANGE || snapBytes >= EntitySnapshots.MAX_BYTES) {
                unrecorded = true;
                return;
            }
            CompoundTag data;
            try {
                data = EntitySnapshots.data(e);
            } catch (RuntimeException x) {
                unrecorded = true;
                LOG.warn("Almighty journal: could not keep entity {} before a command: {}", e.getUUID(), x.toString());
                return;
            }
            try {
                open();
                String where = EntitySnapshots.dim(e);
                int d = dim(where);
                int start = out.size();
                out.writeByte(15);
                out.writeByte(d);
                out.writeLong(e.getUUID().getMostSignificantBits());
                out.writeLong(e.getUUID().getLeastSignificantBits());
                out.writeDouble(e.getX());
                out.writeDouble(e.getY());
                out.writeDouble(e.getZ());
                out.writeFloat(e.getYRot());
                out.writeFloat(e.getXRot());
                NbtIo.write(data, out);
                snapBytes += out.size() - start;
                snaps.put(e.getUUID(), new EntitySnapshots.Snap(where, e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot(), EntitySnapshots.print(data)));
                touched.add(e.getUUID());
                acted(e.getUUID(), id);
                idle = 0;
            } catch (IOException x) {
                failed(x);
            }
        }

        /**
         * Where each entity a command touched stands and what it holds when that command's bracket ends, when that differs
         * from before (type 16, G53; a later record for the same entity replaces an earlier one when read). Read at the
         * command's end, never at the change's: a rule's or pack's change stays open a minute, and what an entity does by
         * itself meanwhile (walks, picks up loot, trades) is not the change's (review of #458).
         */
        /** Targets the change's commands removed without their dying (G89), recorded as removed at the bracket's end. */
        private final java.util.Set<UUID> removed = new java.util.HashSet<>();

        /** Whether this change kept {@code who} whole before a command touched it (G53); if so, notes its removal. */
        boolean keeps(UUID who) {
            if (!snaps.containsKey(who)) return false;
            removed.add(who);
            return true;
        }

        void afterEntities() {
            Function<UUID, net.minecraft.world.entity.Entity> find = EntitySnapshots.finder;
            if (touched.isEmpty() || find == null || out == null) {
                touched.clear();
                return;
            }
            List<UUID> now = new ArrayList<>(touched);
            touched.clear();
            for (UUID who : now) {
                EntitySnapshots.Snap b = snaps.get(who);
                if (b == null) continue;
                var s = Map.entry(who, b);
                net.minecraft.world.entity.Entity e;
                int print;
                String where;
                try {
                    e = find.apply(s.getKey());
                    // Removed without dying by this command (/kill of an item frame, an armour stand, a minecart; G89): kept
                    // as removed, so undo summons it again from the data kept before. Dying: the death's own record (E3.4).
                    if ((e == null || e.isRemoved()) && removed.remove(who)) {
                        try {
                            out.writeByte(16);
                            out.writeByte(dim(b.dim()));
                            out.writeLong(who.getMostSignificantBits());
                            out.writeLong(who.getLeastSignificantBits());
                            out.writeDouble(b.x());
                            out.writeDouble(b.y());
                            out.writeDouble(b.z());
                            out.writeInt(EntitySnapshots.REMOVED);
                            count++;
                            if (movedIds.add(who)) moved++;
                        } catch (IOException x) {
                            failed(x);
                            return;
                        }
                        continue;
                    }
                    // Gone otherwise, or dying (killed: the death's own record brings it back, E3.4).
                    if (e == null || e.isRemoved() || EntitySnapshots.dying(e)) continue;
                    print = EntitySnapshots.print(EntitySnapshots.data(e));
                    where = EntitySnapshots.dim(e);
                } catch (RuntimeException x) {
                    unrecorded = true;
                    continue;
                }
                if (where.equals(b.dim()) && print == b.print() && e.getX() == b.x() && e.getY() == b.y() && e.getZ() == b.z()
                        && e.getYRot() == b.yaw() && e.getXRot() == b.pitch()) {
                    continue;
                }
                try {
                    int d = dim(where);
                    out.writeByte(16);
                    out.writeByte(d);
                    out.writeLong(s.getKey().getMostSignificantBits());
                    out.writeLong(s.getKey().getLeastSignificantBits());
                    out.writeDouble(e.getX());
                    out.writeDouble(e.getY());
                    out.writeDouble(e.getZ());
                    out.writeInt(print);
                    count++;
                    if (movedIds.add(who)) moved++;
                } catch (IOException x) {
                    failed(x);
                    return;
                }
            }
        }

        /** A global setting this change set: recorded so its undo puts the value before back (record type 9, E3.2). */
        public void global(String kind, String after, List<String> restore) {
            if (closed || failed) return;
            try {
                open();
                out.writeByte(9);
                out.writeUTF(kind);
                out.writeUTF(after);
                out.writeByte(restore.size());
                for (String r : restore) out.writeUTF(r);
                count++;
                idle = 0;
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * A block entity is about to be edited without its block being written (a container slot, {@code data merge
         * block}; E3.3): its data before the change's first edit there, once per position (record type 10). An undo
         * puts it back by replacing the entity, so nothing added since survives a merge.
         */
        public void beforeEdit(String dim, BlockPos pos, CompoundTag before) {
            if (closed || failed || truncated) return;
            if (editedCount >= EDITED_MAX) {
                unrecorded = true;
                return;
            }
            try {
                open();
                int d = dim(dim);
                if (!edited.computeIfAbsent(d, k -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()).containsKey(pos.asLong())) {
                    edited.get(d).put(pos.asLong(), before);
                    editedCount++;
                } else {
                    return;
                }
                out.writeByte(10);
                out.writeByte(d);
                out.writeLong(pos.asLong());
                NbtIo.write(before, out);
                count++;
                idle = 0;
            } catch (IOException e) {
                failed(e);
            }
        }

        /** Whether this change saved {@code pos}'s block entity before an edit, or wrote its block (then the write holds it). */
        public boolean covers(String dim, BlockPos pos) {
            int d = dims.indexOf(dim);
            if (d < 0) return false;
            var e = edited.get(d);
            var w = written.get(d);
            return e != null && e.containsKey(pos.asLong()) || w != null && w.contains(pos.asLong());
        }

        /** Whether its written positions outgrew what it remembers: then an uncovered {@code setChanged} says nothing. */
        boolean writtenFull() {
            return writtenCount >= WRITTEN_MAX;
        }

        /** The block entities it edited (dimension index → position → data before), for their after-records at its end. */
        private void afterEdits() {
            Function<String, Function<Long, CompoundTag>> read = Journal.reader;
            if (edited.isEmpty() || read == null || out == null) return;
            for (var e : edited.entrySet()) {
                Function<Long, CompoundTag> inDim = read.apply(dims.get(e.getKey()));
                for (long at : e.getValue().keySet()) {
                    CompoundTag now;
                    try {
                        now = inDim.apply(at);
                    } catch (RuntimeException x) {
                        now = null;
                    }
                    try {
                        out.writeByte(11);
                        out.writeByte(e.getKey());
                        out.writeLong(at);
                        out.writeBoolean(now != null);
                        if (now != null) NbtIo.write(now, out);
                    } catch (IOException x) {
                        failed(x);
                        return;
                    }
                }
            }
        }
        /**
         * Block entity data saved just before its contents were cleared for a write at that position ({@link #cleared}):
         * the write's record takes it instead of the emptied entity, so an undo brings the chest back full.
         */
        private final Map<Long, CompoundTag> clearedTags = new java.util.HashMap<>();
        private final Map<Long, String> clearedDims = new java.util.HashMap<>();
        /** Where it wrote: dimension → {lo, hi} of every position it recorded (box holds, world/Holds). */
        private final Map<String, int[][]> bounds = new LinkedHashMap<>();
        /** What a closed change's sources did afterwards (an explosion, fire): appended in a file of its own (F8). */
        public final boolean afterwards;
        /** Flushes since this afterwards-change last recorded or was entered ({@link #flush} closes idle ones). */
        private int idle;
        /** Kept in the index though it wrote nothing: it opened a strike window ({@link #strike}). */
        private boolean keep;

        /** Keep this change though its call writes nothing (a strike window points at it). */
        public void keep() {
            keep = true;
        }

        Change(long id, String agent, String method, UUID requester) {
            this(id, agent, method, requester, dir.resolve(id + ".bin"), false);
        }

        Change(long id, String agent, String method, UUID requester, Path file, boolean afterwards) {
            this.id = id;
            this.agent = agent;
            this.method = method;
            this.requester = requester;
            this.time = System.currentTimeMillis();
            this.file = file;
            this.afterwards = afterwards;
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
            // What each block entity it edited holds at its end: an undo puts the data before back only while that
            // still stands there, so nothing taken or added since is duplicated or lost (E3.3).
            afterEdits();
            afterEntities();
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

        /**
         * What a build write left in a container at {@code pos} (a hash of its contents; 0: none): record type 8 (E3.1).
         * An undo puts such a container back only while it still holds exactly that, so a chest someone filled since
         * stays, while one the change itself filled (an undo that brought it back full) is no conflict.
         */
        public void left(String dim, BlockPos pos, int contents) {
            if (closed || failed || truncated) return;
            // Only what carries something: a container left full, or emptied again after this change filled it there.
            String key = dim + "|" + pos.asLong();
            if (contents != 0) leftFull.add(key);
            else if (!leftFull.remove(key)) return;
            try {
                open();
                int d = dim(dim);
                out.writeByte(8);
                out.writeByte(d);
                out.writeLong(pos.asLong());
                out.writeInt(contents);
            } catch (IOException e) {
                failed(e);
            }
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

        private void open() throws IOException {
            if (out != null) return;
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

        private int dim(String dim) throws IOException {
            int d = dims.indexOf(dim);
            if (d < 0) {
                dims.add(dim);
                d = dims.size() - 1;
                out.writeByte(1);
                out.writeUTF(dim);
            }
            return d;
        }

        private void failed(IOException e) {
            LOG.error("Almighty journal: change {} cannot be written ({}); it will not be fully undoable", id, e.toString());
            failed = true;
        }

        /**
         * A player (a bot) broke the block at {@code pos} during this change (record type 13, E3.6): its drops went to
         * whoever picks them up, so an undo leaves it broken rather than make it twice.
         */
        public void mined(String dim, BlockPos pos) {
            if (closed || failed) return;
            try {
                open();
                int d = dim(dim);
                out.writeByte(13);
                out.writeByte(d);
                out.writeLong(pos.asLong());
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * Everything one finished break spawned (record type 14, G12): its items (entity, item-and-components hash,
         * count) and experience orbs (entity, value). Written only when the break returned, so a position without it
         * has drops nobody knows, and an undo leaves it mined (fail closed).
         */
        void broke(Breaking br) {
            if (closed || failed) return;
            try {
                open();
                int d = dim(br.dim);
                out.writeByte(14);
                out.writeByte(d);
                out.writeLong(br.pos);
                out.writeInt(br.items.size());
                for (var it : br.items) {
                    out.writeLong(it.uuid().getMostSignificantBits());
                    out.writeLong(it.uuid().getLeastSignificantBits());
                    out.writeInt(it.hash());
                    out.writeInt(it.count());
                }
                out.writeInt(br.orbs.size());
                for (var o : br.orbs) {
                    out.writeLong(o.uuid().getMostSignificantBits());
                    out.writeLong(o.uuid().getLeastSignificantBits());
                    out.writeInt(o.count());
                }
            } catch (IOException e) {
                failed(e);
            }
        }

        /** The hook: one block write of this change. */
        public void record(String dim, BlockPos pos, BlockState before, BlockState after, CompoundTag tagBefore) {
            if (closed || failed) return;
            // Half the budget: a truncated change still leaves room for the changes after it, so it is not the first one
            // the next small change evicts.
            if (blocks >= budget / 2 || out != null && out.size() >= maxBytes / 2) {
                if (!truncated) LOG.warn("Almighty journal: change {} wrote over {} positions ({} bytes); the rest is not recorded and its undo is partial",
                        id, blocks, out == null ? 0 : out.size());
                truncated = true;
                return;
            }
            try {
                open();
                int d = dim(dim);
                // A block entity this change edited before writing its block: the write's data before is the entity's data
                // before that edit, so its undo puts back what stood there before the change (E3.3).
                var editedHere = edited.get(d);
                if (editedHere != null) {
                    CompoundTag first = editedHere.get(pos.asLong());
                    if (first != null) {
                        tagBefore = first;
                        editedHere.put(pos.asLong(), null);
                    }
                }
                int b = state(before), a = state(after);
                out.writeByte(tagBefore == null ? 2 : 3);
                out.writeByte(d);
                out.writeLong(pos.asLong());
                out.writeInt(b);
                out.writeInt(a);
                if (tagBefore != null) NbtIo.write(tagBefore, out);
                touched(d, pos.getX() >> 4, pos.getZ() >> 4);
                if (writtenCount < WRITTEN_MAX && written.computeIfAbsent(d, k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(pos.asLong())) writtenCount++;
                // Fire this change lit, and any fluid it poured: their spreading, burning, what the flow washes away and
                // the fire lava lights belong to the change too (F8, G54, G67).
                if (after.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock
                        || after.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
                    lit(dim, pos.asLong(), id);
                } else if (!after.getFluidState().isEmpty() || after.getBlock() instanceof net.minecraft.world.level.block.FallingBlock) {
                    // G119: a falling block (sand, gravel, concrete powder) falls on a later tick, as a fluid flows.
                    wet(dim, pos.asLong(), id);
                }
                // A strike snapshot of this change skips what the change recorded itself (F8b).
                if (!tracked.isEmpty()) track(id, pos.asLong());
                idle = 0;
                count++;
                blocks++;
                grow(dim, pos);
            } catch (IOException e) {
                failed(e);
            }
        }

        /** A chunk this change wrote in: kept as a set up to {@link #AREA_CHUNKS} chunks per dimension, then as a box. */
        private void touched(int d, int cx, int cz) {
            int[] box = boxes.get(d);
            if (box == null) boxes.put(d, new int[] {cx, cz, cx, cz});
            else {
                box[0] = Math.min(box[0], cx);
                box[1] = Math.min(box[1], cz);
                box[2] = Math.max(box[2], cx);
                box[3] = Math.max(box[3], cz);
            }
            java.util.Set<Long> set = chunks.computeIfAbsent(d, k -> new java.util.HashSet<>());
            if (set.size() <= AREA_CHUNKS) set.add(Mc.chunkKey(cx, cz));
        }

        /** What this change's call did to one player ({@link PlayerSnapshot}), encoded. Server thread. */
        public void player(PlayerSnapshot.Delta delta, CompoundTag encoded) {
            if (closed || failed) return;
            try {
                open();
                out.writeByte(5);
                NbtIo.write(encoded, out);
                players.add(delta.player());
                count++;
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * The hook on a fresh entity (a summon, a script's spawn): tagged {@link #summonTag} (a vanilla scoreboard tag,
         * saved with the entity) and recorded, so an undo can discard it. Server thread.
         */
        public void summoned(String dim, net.minecraft.world.entity.Entity entity) {
            if (closed || failed) return;
            try {
                open();
                entity.addTag(summonTag(id));
                int d = dim(dim);
                // The player it was summoned at (nearest within Part.NEAR, not a bot): theirs to restore (F7).
                UUID at = nearest(entity);
                out.writeByte(7);
                out.writeByte(d);
                UUID u = entity.getUUID();
                out.writeLong(u.getMostSignificantBits());
                out.writeLong(u.getLeastSignificantBits());
                out.writeInt(held(entity));
                out.writeLong(at == null ? 0 : at.getMostSignificantBits());
                out.writeLong(at == null ? 0 : at.getLeastSignificantBits());
                if (at != null && near.size() < 64) near.add(at);
                count++;
                entities++;
            } catch (IOException e) {
                failed(e);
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

    /** Whether a chunk ({@code dim}, chunk key) is claimed against strangers now (server thread); null: no claims. */
    private volatile java.util.function.BiPredicate<String, Long> claimedNow;

    public void claims(java.util.function.BiPredicate<String, Long> claimed) {
        this.claimedNow = claimed;
    }

    /** Chunks per dimension a change's index entry lists one by one; more are listed as their box. */
    static final int AREA_CHUNKS = 64;

    /**
     * Where a change wrote blocks, from its index entry: per dimension, either its chunks or (more than
     * {@link #AREA_CHUNKS}) their bounding box in chunk coordinates.
     */
    public record Area(String dim, long[] chunks, int[] box, java.util.Set<Long> claimed) {
        /** Whether chunk ({@code cx}, {@code cz}) of {@code dim} is in it. */
        public boolean contains(String d, int cx, int cz) {
            if (!dim.equals(d)) return false;
            if (chunks != null) {
                long k = Mc.chunkKey(cx, cz);
                for (long c : chunks) if (c == k) return true;
                return false;
            }
            return cx >= box[0] && cz >= box[1] && cx <= box[2] && cz <= box[3];
        }

        /** Each chunk of it (a box visits every chunk inside: callers bound it). */
        public void forEach(java.util.function.BiConsumer<Integer, Integer> chunk) {
            if (chunks != null) {
                for (long c : chunks) {
                    var p = Mc.chunkPos(c);
                    chunk.accept(Mc.chunkX(p), Mc.chunkZ(p));
                }
                return;
            }
            for (int x = box[0]; x <= box[2]; x++) for (int z = box[1]; z <= box[3]; z++) chunk.accept(x, z);
        }

        /** Chunks in it. */
        public long size() {
            return chunks != null ? chunks.length : ((long) box[2] - box[0] + 1) * ((long) box[3] - box[1] + 1);
        }

        /** The areas an index entry lists. */
        public static List<Area> of(JsonObject meta) {
            List<Area> out = new ArrayList<>();
            if (meta == null || !meta.has("area")) return out;
            for (var el : meta.getAsJsonArray("area")) {
                JsonObject a = el.getAsJsonObject();
                if (a.has("chunks")) {
                    JsonArray cs = a.getAsJsonArray("chunks");
                    long[] ks = new long[cs.size()];
                    for (int i = 0; i < ks.length; i++) ks[i] = cs.get(i).getAsLong();
                    java.util.Set<Long> claimed = new java.util.HashSet<>();
                    if (a.has("claimed")) for (var k : a.getAsJsonArray("claimed")) claimed.add(k.getAsLong());
                    out.add(new Area(a.get("dim").getAsString(), ks, null, claimed));
                } else {
                    JsonArray b = a.getAsJsonArray("box");
                    out.add(new Area(a.get("dim").getAsString(), null, new int[] {b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt(), b.get(3).getAsInt()},
                            java.util.Set.of()));
                }
            }
            return out;
        }
    }

    /**
     * One player's part of a change (a victim's restore, F7): their player delta; block writes in {@code claim}
     * (dimension → chunk keys of a claim they belong to, claimed when written, where the requester may not build);
     * block positions where the change overwrote exactly what their own earlier changes {@code own} left
     * ({@code built}, found when the files are read); and the entities summoned at them ({@link Summoned#at}).
     */
    public record Part(UUID player, Map<String, java.util.Set<Long>> claim, List<Long> own, Map<String, java.util.Set<Long>> built) {
        /** How far from a player a summon counts as "at" them. */
        public static final double NEAR = 32;

        public Part(UUID player, Map<String, java.util.Set<Long>> claim, List<Long> own) {
            this(player, claim, own, new java.util.HashMap<>());
        }

        public boolean block(String d, long pos) {
            java.util.Set<Long> in = claim.get(d);
            if (in != null && in.contains(Mc.chunkKey(BlockPos.getX(pos) >> 4, BlockPos.getZ(pos) >> 4))) return true;
            java.util.Set<Long> b = built.get(d);
            return b != null && b.contains(pos);
        }
    }

    /** The scoreboard tag of entities summoned by change {@code id}. */
    public static String summonTag(long id) {
        return "almighty.c" + id;
    }

    /**
     * An entity a change summoned: its dimension, UUID, what it held then ({@link #held}) and the player it was
     * summoned at ({@link #nearest}; null if none).
     */
    public record Summoned(String dim, UUID id, int held, UUID at) {}

    /** The online player (not a bot) nearest to {@code e}, within {@link Part#NEAR} blocks; null if none. */
    static UUID nearest(net.minecraft.world.entity.Entity e) {
        UUID best = null;
        double d = Part.NEAR * Part.NEAR;
        for (net.minecraft.world.entity.player.Player p : e.level().players()) {
            if (p instanceof ua.zentix.almighty.bot.BotPlayer || p.isSpectator()) continue;
            double dd = p.distanceToSqr(e);
            if (dd <= d) {
                d = dd;
                best = p.getUUID();
            }
        }
        return best;
    }

    /** Every slot {@code /item} can reach on an entity (vanilla's own slot names), but a player's ender chest and cursor. */
    private static volatile int[] entitySlots;

    private static int[] entitySlots() {
        int[] s = entitySlots;
        if (s != null) return s;
        java.util.TreeSet<Integer> all = new java.util.TreeSet<>();
        net.minecraft.world.inventory.SlotRanges.singleSlotNames().filter(n -> !n.startsWith("enderchest.") && !n.startsWith("player."))
                .forEach(n -> all.addAll(net.minecraft.world.inventory.SlotRanges.nameToIds(n).slots()));
        s = all.stream().mapToInt(Integer::intValue).toArray();
        entitySlots = s;
        return s;
    }

    /**
     * A fingerprint of the items an entity holds (equipment, a frame's item, a horse's saddle and chest, a villager's
     * inventory, a minecart's contents), through vanilla's slot access ({@code Entity.getSlot}, as {@code /item}).
     * An undo leaves a summoned entity whose fingerprint changed since: a player dressed the armour stand or loaded
     * the donkey, and discarding it would destroy their items.
     */
    public static int held(net.minecraft.world.entity.Entity e) {
        int h = 1;
        for (int slot : entitySlots()) {
            net.minecraft.world.entity.SlotAccess a = e.getSlot(slot);
            net.minecraft.world.item.ItemStack st = a == null ? net.minecraft.world.item.ItemStack.EMPTY : a.get();
            h = 31 * h + (st.isEmpty() ? 0 : net.minecraft.world.item.ItemStack.hashItemAndComponents(st) * 31 + st.getCount());
        }
        return h;
    }

    /**
     * A change read back for undo: positions with their states, in write order ({@code size} of them); the player
     * deltas ({@link PlayerSnapshot.Delta}, still encoded) and summoned entities, in record order. A block whose mod is
     * gone (its saved name no longer in the registry) is a null state in {@code before}/{@code after}; {@code missing}
     * counts those positions by block name (hole 8, E0.10): the revert skips them as conflicts and reverts the rest.
     * {@code contents}: per dimension, what its last build write at a position left in a container (a hash; positions it
     * left empty are absent), for the revert's container rule (E3.1). {@code blockEntities}: block entities it edited
     * without writing their block (E3.3), their data before; {@code globals}: the global settings it changed, in
     * order (E3.2); {@code killed}: living entities it killed (E3.4); {@code mined}: positions a bot broke during it,
     * left broken by an undo (E3.6); {@code moved}: entities its commands moved or rewrote (G53), in record order.
     */
    public record Records(List<String> dims, int[] dim, long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tag, int size,
                          List<CompoundTag> players, List<Summoned> entities, Map<String, Integer> missing,
                          Map<String, it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap> contents, List<Edited> blockEntities, List<Global> globals,
                          List<Killed> killed, Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> mined, List<MinedBreak> breaks,
                          List<EntitySnapshots.Moved> moved) {
        /** Whether anything in it can be undone. */
        public boolean empty() {
            return size == 0 && players.isEmpty() && entities.isEmpty() && blockEntities.isEmpty() && globals.isEmpty() && killed.isEmpty()
                    && moved.isEmpty();
        }
    }

    /** A break of a block a bot broke (G12): its position and every item and orb it spawned. */
    public record MinedBreak(String dim, long pos, List<Drop> items, List<Drop> orbs) {}

    /** A block entity a change edited (a slot, {@code data merge block}): its data before the change's first edit (E3.3). */
    public record Edited(String dim, long pos, CompoundTag before, CompoundTag after) {}

    /** A living entity a change killed: its data as it died and the items and orbs its death dropped (E3.4). */
    public record Killed(String dim, UUID uuid, double x, double y, double z, CompoundTag entity, List<UUID> drops, List<Integer> dropped, List<UUID> orbs) {}

    /** A death a change is recording on this thread: its drops are gathered while it runs ({@link #dying}). */
    public static final class Dying {
        final Change change;
        final String dim;
        final UUID uuid;
        final double x, y, z;
        final CompoundTag entity;
        final List<UUID> drops = new ArrayList<>();
        /** What each drop held as it spawned (its item and count, {@link #held}): an undo needs it still exactly so. */
        final List<Integer> dropped = new ArrayList<>();
        final List<UUID> orbs = new ArrayList<>();

        Dying(Change change, String dim, net.minecraft.world.entity.Entity dying, CompoundTag entity) {
            this.change = change;
            this.dim = dim;
            this.uuid = dying.getUUID();
            this.x = dying.getX();
            this.y = dying.getY();
            this.z = dying.getZ();
            this.entity = entity;
        }

        /** An item or orb this death drops: tagged and remembered, so an undo can take it back. */
        public void dropped(net.minecraft.world.entity.Entity drop) {
            drop.addTag(killTag(change.id));
            if (drop instanceof net.minecraft.world.entity.ExperienceOrb) {
                orbs.add(drop.getUUID());
            } else {
                drops.add(drop.getUUID());
                dropped.add(dropHeld(drop));
            }
        }
    }

    /**
     * Breaks in progress on this thread inside GM work, innermost last (G12, {@code mixin/ServerPlayerGameModeMixin}
     * around {@code ServerPlayerGameMode.destroyBlock}): what spawns while one runs, in its change, is its drop.
     * Scoped to the break call itself, so a rule's nested change or the bot's later steps never add to it.
     */
    private static final ThreadLocal<java.util.ArrayDeque<Breaking>> BREAKING = ThreadLocal.withInitial(java.util.ArrayDeque::new);

    /** One break's drops as they spawn, and the breaker's inventory and experience before it. */
    public static final class Breaking {
        final Change change;
        final String dim;
        final long pos;
        final List<Drop> items = new ArrayList<>(), orbs = new ArrayList<>();
        final net.minecraft.world.entity.player.Player breaker;
        final Map<Integer, Integer> had;
        final int xp;

        Breaking(Change change, String dim, long pos, net.minecraft.world.entity.player.Player breaker) {
            this.change = change;
            this.dim = dim;
            this.pos = pos;
            this.breaker = breaker;
            this.had = breaker == null ? Map.of() : counts(breaker.getInventory());
            this.xp = breaker == null ? 0 : breaker.totalExperience;
        }
    }

    /**
     * An inventory as item type → count: by type, not components, so a tool worn by the break itself (its damage is a
     * component) is no gain. {@link #typeKey} keys it.
     */
    public static Map<Integer, Integer> counts(net.minecraft.world.entity.player.Inventory inv) {
        Map<Integer, Integer> out = new java.util.HashMap<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) out.merge(typeKey(st), st.getCount(), Integer::sum);
        }
        return out;
    }

    /** An item's type as a stable key (its registry name's hash): what a held drop is matched by. */
    public static int typeKey(net.minecraft.world.item.ItemStack st) {
        return net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).toString().hashCode();
    }

    /** Drops that never lay on the ground (a mod's auto-pickup): no entity, taken from the breaker by item type. */
    public static final UUID HELD = new UUID(0, 0);
    /** More drops than this in one break: not written, so the position stays mined (the reader's own bound). */
    private static final int MAX_DROPS = 4096;

    /** A drop of a break: its entity and what it held (items: hash and count; orbs: value in {@code count}). */
    public record Drop(UUID uuid, int hash, int count) {}

    /** A player starts breaking the block at {@code pos} (HEAD of {@code destroyBlock}); returns whether a frame opened. */
    public static boolean breaking(String dim, BlockPos pos, net.minecraft.world.entity.player.Player breaker) {
        if (!recording()) return false;
        Change c = CURRENT.get();
        if (c == null || c.closed) return false;
        BREAKING.get().addLast(new Breaking(c, dim, pos.asLong(), breaker));
        return true;
    }

    /**
     * G108: a block destroyed with its drops inside GM work by anything but a player's break (a command's {@code setblock
     * … destroy} or {@code fill … destroy}, a block a rule breaks): recorded as mined (type 13) with its drops (type 14),
     * as a bot's break is, so an undo puts it back only once every drop is taken back and never makes a container's
     * contents twice. Its own call's {@link #destroyed} closes the frame it opened. A player's break already has its own.
     */
    public static void destroying(String dim, BlockPos pos) {
        DESTROYING.get().addLast(opened(dim, pos));
    }

    /** {@code destroyBlock} returned: closes the frame its own {@link #destroying} opened, none other. */
    public static void destroyed(BlockPos pos, boolean broke) {
        Boolean opened = DESTROYING.get().pollLast();
        if (Boolean.TRUE.equals(opened)) broken(pos, broke);
    }

    /** Per nested {@code destroyBlock} call on this thread, whether it opened a frame. */
    private static final ThreadLocal<java.util.ArrayDeque<Boolean>> DESTROYING = ThreadLocal.withInitial(java.util.ArrayDeque::new);

    private static boolean opened(String dim, BlockPos pos) {
        if (dim == null || !recording()) return false;
        Change c = CURRENT.get();
        if (c == null || c.closed) return false;
        Breaking top = BREAKING.get().peekLast();
        if (top != null && top.pos == pos.asLong() && top.change == c) return false;
        c.mined(dim, pos);
        BREAKING.get().addLast(new Breaking(c, dim, pos.asLong(), null));
        return true;
    }

    /**
     * The break at {@code pos} returned; {@code broke}: the block really went. Only the frame {@link #breaking} opened
     * for it is closed (none opened outside GM work).
     */
    public static void broken(BlockPos pos, boolean broke) {
        var stack = BREAKING.get();
        Breaking br = stack.peekLast();
        if (br == null || br.pos != pos.asLong() || br.change != CURRENT.get()) return;
        stack.removeLast();
        if (!broke) return;
        // What went straight into the breaker (a mod's auto-pickup, experience paid to the player) is a drop too, held.
        if (br.breaker != null) {
            Map<Integer, Integer> now = counts(br.breaker.getInventory());
            for (var e : now.entrySet()) {
                int gained = e.getValue() - br.had.getOrDefault(e.getKey(), 0);
                if (gained > 0) br.items.add(new Drop(HELD, e.getKey(), gained));
            }
            int xp = br.breaker.totalExperience - br.xp;
            if (xp > 0) br.orbs.add(new Drop(HELD, 0, xp));
        }
        if (br.items.size() > MAX_DROPS || br.orbs.size() > MAX_DROPS) return;
        br.change.broke(br);
    }

    /** {@code mixin/ServerLevelMixin}: an item or orb spawned inside the innermost break of the change running here. */
    public static void spawnedDrop(net.minecraft.world.entity.Entity e) {
        Breaking br = BREAKING.get().peekLast();
        if (br == null || br.change != CURRENT.get()) return;
        if (e instanceof net.minecraft.world.entity.item.ItemEntity item && !item.getItem().isEmpty()) {
            br.items.add(new Drop(e.getUUID(), net.minecraft.world.item.ItemStack.hashItemAndComponents(item.getItem()), item.getItem().getCount()));
        } else if (e instanceof net.minecraft.world.entity.ExperienceOrb orb) {
            br.orbs.add(new Drop(e.getUUID(), 0, orb.getValue()));
        }
    }

    /** Deaths recording on this thread, innermost last (a death listener can kill another entity inside a die). */
    private static final ThreadLocal<java.util.ArrayDeque<Dying>> DYING = ThreadLocal.withInitial(java.util.ArrayDeque::new);

    /** What a dropped item entity holds (its item, components and count; 0 for anything else): picked up or merged since, it differs. */
    public static int dropHeld(net.minecraft.world.entity.Entity e) {
        if (!(e instanceof net.minecraft.world.entity.item.ItemEntity item)) return 0;
        net.minecraft.world.item.ItemStack st = item.getItem();
        return st.isEmpty() ? 0 : net.minecraft.world.item.ItemStack.hashItemAndComponents(st) * 31 + st.getCount();
    }

    /** The tag a kill's drops carry ({@code almighty.k<change>}). */
    public static String killTag(long change) {
        return "almighty.k" + change;
    }

    /** The death recording on this thread, or null ({@code mixin/ServerLevelMixin} tags its drops). */
    public static Dying dying() {
        return DYING.get().peekLast();
    }

    /**
     * A living entity is about to die ({@code mixin/LivingEntityDeathMixin}, HEAD of {@code die}): inside GM work its data
     * goes into the change when the death ends, with the drops it made (E3.4). {@code saved} is its data now.
     */
    public static void dies(String dim, net.minecraft.world.entity.Entity dying, java.util.function.Supplier<CompoundTag> saved) {
        if (!recording()) return;
        Change c = CURRENT.get();
        if (c == null || c.closed) return;
        // One this change summoned: its undo discards it anyway, and bringing it back would add what never stood there.
        if (Mc.tags(dying).contains(summonTag(c.id))) return;
        try {
            DYING.get().addLast(new Dying(c, dim, dying, saved.get()));
        } catch (RuntimeException e) {
            c.unrecorded();
            LOG.warn("Almighty journal: could not keep a dying entity: {}", e.toString());
        }
    }

    /**
     * The death of {@code entity} ended (RETURN of {@code die}): its record goes into the change if it really died
     * ({@code dead}: a mod may cancel the death inside {@code die}). Only its own entry is taken.
     */
    public static void died(net.minecraft.world.entity.Entity entity, boolean dead) {
        var stack = DYING.get();
        Dying d = stack.peekLast();
        if (d == null || !d.uuid.equals(entity.getUUID())) return;
        stack.removeLast();
        if (dead) d.change.killed(d);
    }

    /** Something that is not a living entity was killed inside GM work (an item, a minecart): its undo is partial (E3.4). */
    public static void killedUnrecorded(net.minecraft.world.entity.Entity entity) {
        if (!recording()) return;
        Change c = CURRENT.get();
        // A target the change kept whole before its command (G53) comes back from that copy (G89): recorded. Never a
        // container (a chest or hopper minecart, a chest boat): its removal spills what it holds before this hook runs,
        // and its copy would make every item twice (review of #502).
        boolean holds = entity instanceof net.minecraft.world.Container;
        if (c != null && (holds || !c.keeps(entity.getUUID()))) c.unrecorded();
    }

    /**
     * The hooks' entry ({@code mixin/EntitySelectorMixin}, {@code mixin/CommandSourceStackMixin}): a command resolved
     * these entities as its targets. Inside GM work, a command that may change them keeps each non-player one once per
     * change before it runs (G53, {@link EntitySnapshots}); otherwise one volatile read.
     */
    /** The outermost command bracket on this thread ended: the change recording here reads what it touched (G53). */
    static void entitiesTouchedEnded() {
        Change c = CURRENT.get();
        if (c != null && !c.closed) c.afterEntities();
    }

    public static void targeted(List<? extends net.minecraft.world.entity.Entity> entities) {
        if (!recording() || entities.isEmpty()) return;
        for (net.minecraft.world.entity.Entity e : entities) targeted(e);
    }

    public static void targeted(net.minecraft.world.entity.Entity e) {
        if (!recording() || e == null || CURRENT.get() == null || !EntitySnapshots.touching()) return;
        snapshot(e);
    }

    /** Keep {@code e} in the change recording on this thread, whatever command runs (an undo's replacement, G53). */
    static void snapshot(net.minecraft.world.entity.Entity e) {
        Change c = CURRENT.get();
        if (c == null || c.closed || c.afterwards || e instanceof net.minecraft.server.level.ServerPlayer || e.isRemoved()
                || !(e.level() instanceof net.minecraft.server.level.ServerLevel)) {
            return;
        }
        // One this change summoned: its undo discards it anyway.
        if (Mc.tags(e).contains(summonTag(c.id))) return;
        c.entityBefore(e);
    }

    private final Path dir;
    private final LinkedHashMap<Long, JsonObject> index = new LinkedHashMap<>();
    private final List<Change> active = new ArrayList<>();
    private long next = 1;
    /** Bytes the listed changes take ({@link #bytesOf}: files and index entries), kept as they end and drop. */
    private long bytes;
    /** Changes dropped by age and by size since start, and those not yet in the owner's log ({@link #trim}). */
    private long droppedAge, droppedSize, droppedCount, unloggedAge, unloggedSize;
    private long droppedLogAt;
    private int pruneTicks;

    public Journal(Path dir) {
        this(dir, 256L << 20, 30L * 24 * 3600 * 1000);
    }

    /** A journal with the owner's bounds ({@link #limits}), applied already to what the directory holds. */
    public Journal(Path dir, long maxBytes, long maxAgeMs) {
        this.dir = dir;
        limits(maxBytes, maxAgeMs);
        load();
        sized();
        trim(0);
    }

    /** The bytes of every listed change, measured once for entries an older index kept without them. */
    private void sized() {
        for (var en : index.entrySet()) {
            JsonObject e = en.getValue();
            if (e.has("bytes")) {
                bytes += bytesOf(e);
                continue;
            }
            long b = fileBytes(dir.resolve(en.getKey() + ".bin")) + e.toString().length();
            for (int k = 1; Files.isRegularFile(dir.resolve(en.getKey() + "." + k + ".bin")); k++) b += fileBytes(dir.resolve(en.getKey() + "." + k + ".bin"));
            grow(e, b);
            dirty = true;
        }
    }

    /** Open a change for a call with effects (server or bridge thread). */
    public synchronized Change begin(String agent, String method, UUID requester) {
        Change c = new Change(next++, agent, method, requester);
        JsonObject e = new JsonObject();
        e.addProperty("id", c.id);
        e.addProperty("agent", agent);
        e.addProperty("method", method);
        if (requester != null) e.addProperty("requester", requester.toString());
        e.addProperty("time", c.time);
        e.addProperty("open", true);
        index.put(c.id, e);
        touch(c.id);
        active.add(c);
        open.incrementAndGet();
        return c;
    }

    /**
     * Told on the server thread when a change ends (its call and every job of it), before it leaves the index if empty
     * (box holds, {@code world/Holds}).
     */
    public interface Ended {
        void ended(Change c, Map<String, int[][]> bounds);
    }

    private volatile Ended onEnd;

    public void onEnd(Ended listener) {
        this.onEnd = listener;
    }

    void ended(Change c) {
        Ended listener = onEnd;
        // An afterwards-change (F8: a blast's or fire's later writes) is no work of a request: it holds nothing.
        if (listener != null && !c.afterwards) {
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
        if (c.afterwards && extensions.get(c.id) == c) extensions.remove(c.id);
        JsonObject e = index.get(c.id);
        if (e == null) {
            // Trimmed away while its afterwards still wrote: that file goes too (F8 review).
            if (c.afterwards) {
                try {
                    Files.deleteIfExists(c.file);
                } catch (IOException ignored) {
                    // Gone already.
                }
            }
            return;
        }
        if (c.afterwards) {
            if (c.count == 0) {
                try {
                    Files.deleteIfExists(c.file);
                } catch (IOException ignored) {
                    // Nothing in it anyway.
                }
                return;
            }
            // Added to the change it continues: undo reads its file after the change's own.
            e.addProperty("positions", (e.has("positions") ? e.get("positions").getAsLong() : 0) + c.blocks);
            if (c.entities > 0) e.addProperty("entities", (e.has("entities") ? e.get("entities").getAsLong() : 0) + c.entities);
            e.addProperty("afterwards", e.has("afterwards") ? e.get("afterwards").getAsInt() + 1 : 1);
            flagPartial(e, c);
            // Who the blast or fire touched counts as the change's (F7's victim list and restore read these).
            JsonArray more = area(c);
            if (more != null) e.add("area", mergeAreas(e.has("area") ? e.getAsJsonArray("area") : new JsonArray(), more));
            union(e, "near", c.near);
            union(e, "players", c.players);
            grow(e, fileBytes(c.file));
            trim(c.id);
            touch(c.id);
            return;
        }
        if (c.count == 0 && !c.keep && !c.failed) {
            // Nothing written: nothing on disk either (the index never saved it as open with records). Entities kept
            // before a command that left them as they were (G53) are all its file holds.
            index.remove(c.id);
            lines.remove(c.id);
            if (!c.snaps.isEmpty()) {
                try {
                    Files.deleteIfExists(c.file);
                } catch (IOException ignored) {
                    // Pruned with the rest later.
                }
            }
            return;
        }
        // A change whose first write already failed recorded nothing, yet its call wrote: it stays listed as failed
        // (E0.11: an undo lost without a word is the one thing the journal must not do).
        if (c.count == 0 && !c.failed) {
            // A strike window points at it: its (empty) file must exist, as later files are read after it.
            try {
                c.open();
                c.out.close();
            } catch (IOException ex) {
                LOG.warn("Almighty journal: change {}: {}", c.id, ex.toString());
            }
            c.out = null;
        }
        e.remove("open");
        e.addProperty("positions", c.blocks);
        flagPartial(e, c);
        if (c.entities > 0) e.addProperty("entities", c.entities);
        if (c.moved > 0) e.addProperty("moved", c.moved);
        if (!c.near.isEmpty()) {
            JsonArray ns = new JsonArray();
            for (UUID u : c.near) ns.add(u.toString());
            e.add("near", ns);
        }
        JsonArray area = area(c);
        if (area != null) e.add("area", area);
        if (!c.players.isEmpty()) {
            JsonArray ps = new JsonArray();
            for (UUID u : c.players) ps.add(u.toString());
            e.add("players", ps);
        }
        // Its file and its index entry, counted once now (later writes to the entry are small: undone, restored).
        grow(e, fileBytes(c.file) + e.toString().length());
        trim(c.id);
        touch(c.id);
    }

    /** Add {@code more} bytes to a listed change's size and the journal's total. */
    private void grow(JsonObject e, long more) {
        e.addProperty("bytes", bytesOf(e) + more);
        bytes += more;
    }

    private static long bytesOf(JsonObject e) {
        return e.has("bytes") ? e.get("bytes").getAsLong() : 0;
    }

    private static long fileBytes(Path f) {
        try {
            return Files.isRegularFile(f) ? Files.size(f) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /** A change that is not fully undoable says so in the index ({@code failed}, {@code truncated}; E0.11). */
    private static void flagPartial(JsonObject e, Change c) {
        if (c.failed) e.addProperty("failed", true);
        if (c.truncated) e.addProperty("truncated", true);
        if (c.unrecorded) e.addProperty("unrecorded", true);
        if (c.unrestorable) e.addProperty("unrestorable", true);
        if (c.partial() != null) e.addProperty("undo", "partial");
    }

    /** What {@code failed} or {@code truncated} means for an undo, in plain words (call results and job descriptions). */
    public static String partialWords(String why) {
        return switch (why) {
            case "truncated" -> "it wrote more positions than the journal keeps for one change: undo puts back only the first ones it recorded";
            case "unrecorded" -> "it killed or removed what the journal does not record (an item, a vehicle), changed scores, teams, boss bars or a mod's container, or a script's or rule's command changed a global setting (time, weather, a game rule, difficulty, the world border): undo does not put that back";
            case "effects" -> "some of its commands change what undo does not bring back (an advancement, a spawn point, a recipe, a biome; each command's undoable says which): undo restores the rest";
            default -> "its journal could not be written to disk: undo puts back only what was written before that";
        };
    }

    /**
     * The journal's usage ({@code status}): bytes kept and the bound, the oldest change's time and the age bound,
     * changes listed and still open, records kept, and what the bounds dropped since start (E0.11, E3.7).
     */
    public synchronized JsonObject pressure() {
        JsonObject o = new JsonObject();
        long records = 0, oldest = 0;
        for (JsonObject e : index.values()) {
            records += count(e);
            if (e.has("time") && (oldest == 0 || e.get("time").getAsLong() < oldest)) oldest = e.get("time").getAsLong();
        }
        for (Change c : active) if (!c.afterwards) records += c.count;
        o.addProperty("bytes", bytes);
        o.addProperty("max_bytes", maxBytes);
        o.addProperty("used_percent", Math.round(100.0 * bytes / maxBytes));
        if (oldest > 0) o.addProperty("oldest", java.time.Instant.ofEpochMilli(oldest).toString());
        o.addProperty("max_days", maxAgeMs / (24 * 3600 * 1000.0));
        o.addProperty("records", records);
        o.addProperty("max_change_positions", budget / 2);
        o.addProperty("changes", index.size());
        o.addProperty("open", open.get());
        if (droppedAge > 0) o.addProperty("dropped_by_age", droppedAge);
        if (droppedSize > 0) o.addProperty("dropped_by_size", droppedSize);
        if (droppedCount > 0) o.addProperty("dropped_by_count", droppedCount);
        o.addProperty("max_changes", MAX_CHANGES);
        long partial = index.values().stream().filter(e -> e.has("undo")).count();
        if (partial > 0) o.addProperty("partial", partial);
        return o;
    }

    /** The chunks (or, beyond {@link #AREA_CHUNKS}, the chunk box) a change wrote in, per dimension; null if none. */
    private JsonArray area(Change c) {
        if (c.boxes.isEmpty()) return null;
        JsonArray area = new JsonArray();
        for (var b : c.boxes.entrySet()) {
            JsonObject a = new JsonObject();
            a.addProperty("dim", c.dims.get(b.getKey()));
            java.util.Set<Long> set = c.chunks.get(b.getKey());
            if (set != null && set.size() <= AREA_CHUNKS) {
                JsonArray cs = new JsonArray(), claimed = new JsonArray();
                String dim = c.dims.get(b.getKey());
                set.stream().sorted().forEach(k -> {
                    cs.add(k);
                    if (claimedNow != null && claimedNow.test(dim, k)) claimed.add(k);
                });
                a.add("chunks", cs);
                // Chunks some claim kept strangers out of when the change ended: only those can be a victim's claim.
                if (!claimed.isEmpty()) a.add("claimed", claimed);
            } else {
                JsonArray box = new JsonArray();
                for (int v : b.getValue()) box.add(v);
                a.add("box", box);
            }
            area.add(a);
        }
        return area;
    }

    /** Two {@code area} lists of one change merged per dimension: chunks while they stay few, else their box. */
    static JsonArray mergeAreas(JsonArray have, JsonArray more) {
        Map<String, JsonObject> by = new LinkedHashMap<>();
        for (JsonArray list : List.of(have, more)) {
            for (var el : list) {
                JsonObject a = el.getAsJsonObject();
                String dim = a.get("dim").getAsString();
                JsonObject m = by.get(dim);
                if (m == null) {
                    by.put(dim, a.deepCopy());
                    continue;
                }
                if (m.has("chunks") && a.has("chunks")) {
                    java.util.TreeSet<Long> cs = new java.util.TreeSet<>(), claimed = new java.util.TreeSet<>();
                    for (JsonObject x : List.of(m, a)) {
                        x.getAsJsonArray("chunks").forEach(k -> cs.add(k.getAsLong()));
                        if (x.has("claimed")) x.getAsJsonArray("claimed").forEach(k -> claimed.add(k.getAsLong()));
                    }
                    if (cs.size() <= AREA_CHUNKS) {
                        JsonArray ca = new JsonArray(), cl = new JsonArray();
                        cs.forEach(ca::add);
                        claimed.forEach(cl::add);
                        m.add("chunks", ca);
                        if (!cl.isEmpty()) m.add("claimed", cl);
                        continue;
                    }
                }
                int[] b1 = box(m), b2 = box(a);
                JsonArray box = new JsonArray();
                box.add(Math.min(b1[0], b2[0]));
                box.add(Math.min(b1[1], b2[1]));
                box.add(Math.max(b1[2], b2[2]));
                box.add(Math.max(b1[3], b2[3]));
                JsonObject n = new JsonObject();
                n.addProperty("dim", dim);
                n.add("box", box);
                by.put(dim, n);
            }
        }
        JsonArray out = new JsonArray();
        by.values().forEach(out::add);
        return out;
    }

    /** An area entry's chunk box {min x, min z, max x, max z}. */
    private static int[] box(JsonObject a) {
        if (a.has("box")) {
            JsonArray b = a.getAsJsonArray("box");
            return new int[] {b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt(), b.get(3).getAsInt()};
        }
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (var k : a.getAsJsonArray("chunks")) {
            // Vanilla's packing (Mc.chunkKey): x in the low 32 bits, z in the high.
            int x = (int) k.getAsLong(), z = (int) (k.getAsLong() >>> 32);
            b[0] = Math.min(b[0], x);
            b[1] = Math.min(b[1], z);
            b[2] = Math.max(b[2], x);
            b[3] = Math.max(b[3], z);
        }
        return b;
    }

    private static void union(JsonObject e, String key, java.util.Collection<UUID> more) {
        if (more.isEmpty()) return;
        java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
        if (e.has(key)) e.getAsJsonArray(key).forEach(u -> all.add(u.getAsString()));
        more.forEach(u -> all.add(u.toString()));
        JsonArray a = new JsonArray();
        all.forEach(a::add);
        e.add(key, a);
    }

    /** Open afterwards-changes by change id (F8). */
    private final Map<Long, Change> extensions = new java.util.HashMap<>();
    /** Ticks an afterwards-change stays open without a write (then the next blast opens a new file). */
    static final int EXTENSION_IDLE_TICKS = 100;

    /**
     * The change that records what change {@code id}'s sources do after the call ended (TNT it primed exploding, fire
     * it lit spreading): the same id, agent and requester, written to {@code <id>.<k>.bin} beside the change's own file
     * and read after it by {@link #read}, so an undo reverts it with the rest. Null if the change is gone, undone, or
     * being reverted. Server thread.
     */
    public synchronized Change extend(long id) {
        Change ext = extensions.get(id);
        // Only a write keeps it open (each record resets idle): a GM lava pool random-ticks without writing, and an
        // afterwards-change held open by that would keep every journal hook off its fast path (review of #458).
        if (ext != null && !ext.closed) return ext;
        // Still running (a build of the call goes on): its own file takes the writes.
        for (Change a : active) if (a.id == id && !a.afterwards && !a.closed) return a;
        JsonObject e = index.get(id);
        if (e == null || e.has("undone_by") || e.has("open") || reverting.contains(id)) return null;
        int k = 1;
        while (Files.isRegularFile(dir.resolve(id + "." + k + ".bin"))) k++;
        UUID requester = e.has("requester") ? UUID.fromString(e.get("requester").getAsString()) : null;
        Change c = new Change(id, e.get("agent").getAsString(), e.get("method").getAsString(), requester, dir.resolve(id + "." + k + ".bin"), true);
        extensions.put(id, c);
        active.add(c);
        open.incrementAndGet();
        return c;
    }

    /** Changes being reverted: their sources record nothing more (their fire stops being theirs). */
    private final java.util.Set<Long> reverting = new java.util.HashSet<>();

    /**
     * A revert of change {@code id} starts ({@code true}; server thread: its afterwards-file is closed, so the revert
     * reads every write so far) or ends: what its sources do meanwhile is not recorded.
     */
    public synchronized void reverting(long id, boolean on) {
        if (on) {
            reverting.add(id);
            Change c = extensions.remove(id);
            if (c != null) {
                c.refs = 1;
                c.release();
            }
            for (var m : fires.values()) m.values().removeIf(v -> v == id);
            fires.values().removeIf(java.util.Map::isEmpty);
            litCount = fires.values().stream().mapToInt(java.util.Map::size).sum();
            for (var e : wets.entrySet()) {
                var u = wetUntil.get(e.getKey());
                var it = e.getValue().long2LongEntrySet().fastIterator();
                while (it.hasNext()) {
                    var en = it.next();
                    if (en.getLongValue() == id) {
                        u.remove(en.getLongKey());
                        it.remove();
                    }
                }
            }
            wetCount = wets.values().stream().mapToInt(java.util.Map::size).sum();
            strikes.removeIf(st -> st.id() == id);
        } else {
            reverting.remove(id);
        }
    }

    /**
     * Fire lit and lava poured by a change (F8, G54): per dimension, position → change id; bounded ({@link #MAX_LIT} in
     * all, the oldest of a dimension forgotten first). Keyed by long positions per dimension, never by strings: the lava
     * hooks ask on every lava tick in the world once any GM lava exists (review of #458).
     */
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap> fires = new java.util.HashMap<>();
    private volatile int litCount;
    static final int MAX_LIT = 65_536;
    /** Dimension names by their key (interned by the game), so a lookup builds no string. */
    private final Map<Object, String> dimNames = new java.util.concurrent.ConcurrentHashMap<>();

    synchronized void lit(String dim, long pos, long id) {
        if (reverting.contains(id)) return;
        var m = fires.computeIfAbsent(dim, d -> new it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap());
        if (!m.containsKey(pos)) litCount++;
        m.put(pos, id);
        if (litCount > MAX_LIT) {
            m.removeFirstLong();
            litCount--;
        }
    }

    /**
     * Water and other fluids a change poured (G67): their flow is the change's only for {@link #WET_MS} after it was
     * written, never for weeks (a still source or a waterlogged block never ticks out, and water's flow later, as a
     * player digs beside a GM fountain, must not swallow that player's drops); bounded on their own ({@link #MAX_WET}),
     * so a flood never pushes lava or fire out of {@link #fires} (review of #476). Insertion order is expiry order.
     */
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap> wets = new java.util.HashMap<>();
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap> wetUntil = new java.util.HashMap<>();
    private volatile int wetCount;
    private volatile long wetOldest = Long.MAX_VALUE;
    static final int MAX_WET = 16_384;
    static final long WET_MS = 120_000;

    synchronized void wet(String dim, long pos, long id) {
        if (reverting.contains(id)) return;
        var m = wets.computeIfAbsent(dim, d -> new it.unimi.dsi.fastutil.longs.Long2LongLinkedOpenHashMap());
        var u = wetUntil.computeIfAbsent(dim, d -> new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap());
        long until = System.currentTimeMillis() + WET_MS;
        if (!m.containsKey(pos)) wetCount++;
        m.putAndMoveToLast(pos, id);
        u.put(pos, until);
        wetOldest = Math.min(wetOldest, until);
        if (wetCount > MAX_WET) {
            u.remove(m.firstLongKey());
            m.removeFirstLong();
            wetCount--;
        }
    }

    /**
     * G118: entities a change's commands acted on (moved, rewrote: its entity snapshots), for {@link #WET_MS} after: what
     * they do to players then (a zombie teleported onto Bob biting him) is that change's blow. Bounded as fluids are.
     */
    private final java.util.LinkedHashMap<UUID, long[]> acted = new java.util.LinkedHashMap<>();
    private volatile boolean anyActed;

    synchronized void acted(UUID uuid, long id) {
        acted.remove(uuid);
        acted.put(uuid, new long[]{id, System.currentTimeMillis() + WET_MS});
        if (acted.size() > MAX_WET) acted.remove(acted.keySet().iterator().next());
        anyActed = true;
    }

    /** The change that acted on this entity within its window, or 0. */
    public long actedOn(UUID uuid) {
        if (!anyActed) return 0;
        synchronized (this) {
            long now = System.currentTimeMillis();
            var it = acted.values().iterator();
            while (it.hasNext() && it.next()[1] <= now) it.remove();
            anyActed = !acted.isEmpty();
            long[] v = acted.get(uuid);
            return v == null ? 0 : v[0];
        }
    }

    /** Forget fluids past their window (oldest first in each dimension). */
    private synchronized void dryOut(long now) {
        long oldest = Long.MAX_VALUE;
        for (var e : wets.entrySet()) {
            var m = e.getValue();
            var u = wetUntil.get(e.getKey());
            while (!m.isEmpty() && u.get(m.firstLongKey()) <= now) {
                u.remove(m.firstLongKey());
                m.removeFirstLong();
                wetCount--;
            }
            if (!m.isEmpty()) oldest = Math.min(oldest, u.get(m.firstLongKey()));
        }
        wetOldest = oldest;
    }

    private String dimName(net.minecraft.server.level.ServerLevel level) {
        return dimNames.computeIfAbsent(level.dimension(), k -> Mc.id(level.dimension()).toString());
    }

    /** The change that lit the fire or poured the lava at this position, or null (server thread). */
    public synchronized Long litAt(net.minecraft.server.level.ServerLevel level, long pos) {
        if (litCount > 0) {
            var m = fires.get(dimName(level));
            if (m != null && m.containsKey(pos)) return m.get(pos);
        }
        if (wetCount > 0) {
            long now = System.currentTimeMillis();
            if (now >= wetOldest) dryOut(now);
            var w = wets.get(dimName(level));
            if (w != null && w.containsKey(pos) && wetUntil.get(dimName(level)).get(pos) > now) return w.get(pos);
        }
        return null;
    }

    /** Whether any change's fire or lava is known (the lava hooks' fast path: lava ticks everywhere in the Nether). */
    public boolean anyLit() {
        if (wetCount > 0 && System.currentTimeMillis() >= wetOldest) dryOut(System.currentTimeMillis());
        return litCount > 0 || wetCount > 0;
    }

    /** The fire or lava at this position is gone (its tick ended without it there). */
    public synchronized void out(net.minecraft.server.level.ServerLevel level, long pos) {
        var m = fires.get(dimName(level));
        if (m != null && m.containsKey(pos)) {
            m.remove(pos);
            litCount--;
        }
        var w = wets.get(dimName(level));
        if (w != null && w.containsKey(pos)) {
            w.remove(pos);
            wetUntil.get(dimName(level)).remove(pos);
            wetCount--;
        }
    }

    /**
     * Strike windows (feedback F8): a GM call whose commands the effect reader classifies {@code world.explosive}
     * (a summoned explosive, a mod strike a table names) opens a window around each place it acts at; an explosion
     * whose source carries no change tag (a mod's delayed strike, a projectile its own tick spawns) and whose centre
     * lies in an open window records into that change, as a tagged one does. Horizontal reach and lifetime are bounded
     * ({@link #STRIKE_REACH}, {@link #STRIKE_TICKS}); so is the number of windows, the oldest dropped first. Within
     * a window any untagged blast counts as the strike's, a player's own TNT too: its crater then comes back with
     * the strike's undo (conflict-aware, so nothing built since is overwritten).
     */
    public static final int STRIKE_REACH = 48;

    /**
     * Positions each change with a strike snapshot recorded through the write hook ({@link StrikeShots}): its diff
     * skips them, so one destroyed block is never two records (a revert would then count the second as a conflict).
     * Bounded per change; beyond it the diff may record a position twice, which a revert reports as a conflict only.
     */
    private final Map<Long, it.unimi.dsi.fastutil.longs.LongOpenHashSet> tracked = new java.util.concurrent.ConcurrentHashMap<>();
    static final int MAX_TRACKED = 1 << 20;

    /** Start tracking change {@code id}'s recorded positions (a snapshot of it was taken). */
    public void trackPositions(long id) {
        tracked.computeIfAbsent(id, k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet());
    }

    private void track(long id, long pos) {
        var set = tracked.get(id);
        if (set != null && set.size() < MAX_TRACKED) set.add(pos);
        // Any change's write while a snapshot is open: never another strike's to take (F8b review).
        synchronized (anyRecorded) {
            if (anyRecorded.size() < MAX_TRACKED) anyRecorded.add(pos);
        }
    }

    /** Positions any change recorded through the hook while some strike snapshot was open (F8b). */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet anyRecorded = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** Whether any change recorded {@code pos} while a snapshot was open. */
    public boolean recordedByAny(long pos) {
        synchronized (anyRecorded) {
            return anyRecorded.contains(pos);
        }
    }

    /** No snapshot is open any more: forget. */
    public void clearRecordedByAny() {
        synchronized (anyRecorded) {
            anyRecorded.clear();
        }
    }

    /** What change {@code id} recorded itself so far (empty if untracked); tracking goes on. */
    public it.unimi.dsi.fastutil.longs.LongSet tracked(long id) {
        var set = tracked.get(id);
        return set == null ? it.unimi.dsi.fastutil.longs.LongSets.EMPTY_SET : set;
    }

    /** What change {@code id} recorded itself (empty if untracked); tracking ends. */
    public it.unimi.dsi.fastutil.longs.LongOpenHashSet takeTracked(long id) {
        var set = tracked.remove(id);
        return set == null ? new it.unimi.dsi.fastutil.longs.LongOpenHashSet() : set;
    }
    public static final int STRIKE_TICKS = 2400;
    static final int MAX_STRIKES = 256;

    private record Strike(long id, String dim, int x, int z, long until) {}

    private final ArrayDeque<Strike> strikes = new ArrayDeque<>();
    private long ticks;

    /** Opens a strike window for change {@code id} around {@code (x, z)} in {@code dim} (server thread). */
    public synchronized void strike(long id, String dim, int x, int z) {
        if (reverting.contains(id)) return;
        while (strikes.size() >= MAX_STRIKES) strikes.pollFirst();
        strikes.addLast(new Strike(id, dim, x, z, ticks + STRIKE_TICKS));
    }

    /** The newest change whose strike window holds this point, or 0 (server thread). */
    public synchronized long strikeAt(String dim, double x, double z) {
        for (var it = strikes.descendingIterator(); it.hasNext(); ) {
            Strike s = it.next();
            if (s.until() < ticks || !s.dim().equals(dim)) continue;
            if (Math.abs(x - (s.x() + 0.5)) <= STRIKE_REACH && Math.abs(z - (s.z() + 0.5)) <= STRIKE_REACH) return s.id();
        }
        return 0;
    }

    /**
     * Changes listed at most, a safety bound beside age and bytes: restore lists, summon caps and {@code status} walk
     * the index on the server thread, so its length stays bounded (one busy rule's minute changes: about 14 days).
     */
    public static final int MAX_CHANGES = 20_000;
    /** Ticks between age prunes when no change ends (one minute at 20 TPS). */
    private static final int PRUNE_TICKS = 1200;
    /**
     * The index is saved as one serialized line per change, each serialized again only when the change was touched
     * ({@link #touch}), and written by a thread of its own: tens of thousands of changes (the age and byte bounds keep
     * more than the old 1000) cost the server thread about a millisecond per save, not a full serialization (E3.7).
     * {@code dirty}: any entry may have changed (serialize all again); {@code pending}: only the touched ones, removals
     * and new entries.
     */
    private boolean dirty = true;
    private boolean pending;
    private final java.util.TreeSet<Long> touched = new java.util.TreeSet<>();
    /** The serialized entries in the index's order (ids ascending: a new id is appended). */
    private final LinkedHashMap<Long, String> lines = new LinkedHashMap<>();
    private static final java.util.concurrent.ThreadPoolExecutor WRITER = new java.util.concurrent.ThreadPoolExecutor(0, 1, 30,
            java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                Thread t = new Thread(r, "Almighty journal index");
                t.setDaemon(true);
                return t;
            });
    private long savedAt;

    /** A listed change's entry changed: its line is serialized again at the next save. */
    private void touch(long id) {
        touched.add(id);
        pending = true;
    }

    /** Tick end: flush what was recorded this tick; save the index at most every 5 seconds. */
    public synchronized void flush() {
        ticks++;
        while (!strikes.isEmpty() && strikes.peekFirst().until() < ticks) strikes.pollFirst();
        for (Change c : active) c.flush();
        // Afterwards-changes idle for a while close (their file stays; a later blast opens the next one).
        for (Change c : new ArrayList<>(extensions.values())) {
            if (++c.idle > EXTENSION_IDLE_TICKS && CURRENT.get() != c) {
                c.refs = 1;
                c.release();
            }
        }
        // The age bound holds on a quiet server too (pruning otherwise runs as changes end).
        if (++pruneTicks >= PRUNE_TICKS) {
            pruneTicks = 0;
            trim(0);
        }
        long now = System.currentTimeMillis();
        if ((dirty || pending) && now - savedAt >= 5_000) {
            savedAt = now;
            save(false);
        }
    }

    /** Write the index now and wait for it (tests; otherwise at most every 5 s at tick end and at stop). */
    public synchronized void saveIndex() {
        save(true);
    }

    /** Server stop: close open changes (their files stay undoable). */
    public synchronized void stop() {
        for (Change c : new ArrayList<>(active)) {
            c.refs = 1;
            c.release();
        }
        save(true);
    }

    public synchronized JsonObject describe(long id) {
        JsonObject e = index.get(id);
        return e == null ? null : e.deepCopy();
    }

    /** The newest changes, newest first. */
    public synchronized JsonArray list(int limit) {
        return list(limit, e -> true);
    }

    /** The newest changes that {@code which} keeps, newest first. */
    public synchronized JsonArray list(int limit, java.util.function.Predicate<JsonObject> which) {
        List<JsonObject> all = new ArrayList<>(index.values());
        JsonArray out = new JsonArray();
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            if (!which.test(all.get(i))) continue;
            JsonObject e = all.get(i).deepCopy();
            // Where it wrote is for the server's own lookups (F7), not for agents' listings.
            e.remove("area");
            out.add(e);
        }
        return out;
    }

    /** Every change's index entry, newest first, with its area (server lookups; copies). */
    public synchronized List<JsonObject> entries() {
        List<JsonObject> out = new ArrayList<>(index.size());
        for (JsonObject e : index.values()) out.addFirst(e.deepCopy());
        return out;
    }

    /**
     * The summon tags of the changes made for {@code requester}'s requests, or, with none, the agent's own unasked
     * ones (F9's live caps), without copying the index.
     */
    public synchronized java.util.Set<String> summonTags(UUID requester, String agent) {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (JsonObject c : index.values()) {
            boolean ours = requester != null ? madeFor(c, requester)
                    : !c.has("requester") && c.has("agent") && c.get("agent").getAsString().equals(agent);
            if (ours) out.add(summonTag(c.get("id").getAsLong()));
        }
        return out;
    }

    /** Whether a change was made for {@code player}'s request. */
    public static boolean madeFor(JsonObject change, UUID player) {
        return change.has("requester") && change.get("requester").getAsString().equals(player.toString());
    }

    /**
     * A player's latest change ({@code /gm undo}, {@code undo {change: "latest"}}): the newest made for their request
     * that is not itself an undo and not undone; a rule's change still collecting its writes is passed over (the one
     * before it is their latest). Null if none. A returned change may still be {@code open} (running).
     */
    public synchronized JsonObject latestFor(UUID player) {
        List<JsonObject> all = new ArrayList<>(index.values());
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject c = all.get(i);
            if (!madeFor(c, player) || c.get("method").getAsString().equals("undo") || c.has("undone_by")) continue;
            // What the GM noted for the player (memory.share, G7) is bookkeeping, never "what it did for me": undone by
            // undo {change}, not by the player's own undo of their latest change.
            if (c.get("method").getAsString().startsWith("memory.")) continue;
            // A rule's or a bot's change collects writes for up to a minute (E3.6): it is not the player's latest yet.
            if (c.has("open") && (c.get("method").getAsString().startsWith("rule ") || c.get("method").getAsString().startsWith("bot "))) continue;
            return c.deepCopy();
        }
        return null;
    }

    /** Mark a change undone (its undo is a change of its own). */
    public synchronized void undone(long id, long by) {
        JsonObject e = index.get(id);
        if (e != null) {
            e.addProperty("undone_by", by);
            touch(id);
            save(false);
        }
    }

    /**
     * Whether change {@code id}'s summoned entities were already discarded ({@code player} null), or that player's
     * part was already put back ({@link #markRestored}): a revert that runs again never takes a count back twice.
     */
    public synchronized boolean restored(long id, UUID player) {
        JsonObject e = index.get(id);
        if (e == null) return false;
        if (player == null) return e.has("entities_undone");
        if (!e.has("restored")) return false;
        for (var u : e.getAsJsonArray("restored")) if (u.getAsString().equals(player.toString())) return true;
        return false;
    }

    /**
     * Slots ({@code "<player>:<slot>"}) a victim's restore of change {@code id} already took back from other players
     * (the items the change gave them): a later undo leaves them, or it would take the items twice.
     */
    public synchronized java.util.Set<String> takenSlots(long id) {
        JsonObject e = index.get(id);
        java.util.Set<String> out = new java.util.HashSet<>();
        if (e != null && e.has("taken")) for (var t : e.getAsJsonArray("taken")) out.add(t.getAsString());
        return out;
    }

    /** G89: removed targets of change {@code id} already summoned back by an earlier revert (never twice). */
    public synchronized java.util.Set<String> summonedBack(long id) {
        JsonObject e = index.get(id);
        java.util.Set<String> out = new java.util.HashSet<>();
        if (e != null && e.has("summoned_back")) for (var t : e.getAsJsonArray("summoned_back")) out.add(t.getAsString());
        return out;
    }

    public synchronized void markSummonedBack(long id, UUID who) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (!e.has("summoned_back")) e.add("summoned_back", new JsonArray());
        e.getAsJsonArray("summoned_back").add(who.toString());
        touch(id);
    }

    /** Whether change {@code id} is undone (its own summons gone): a target it summoned never comes back after that. */
    public synchronized boolean undone(long id) {
        JsonObject e = index.get(id);
        return e != null && e.has("undone_by");
    }

    public synchronized void markTaken(long id, java.util.Collection<String> slots) {
        JsonObject e = index.get(id);
        if (e == null || slots.isEmpty()) return;
        if (!e.has("taken")) e.add("taken", new JsonArray());
        for (String t : slots) e.getAsJsonArray("taken").add(t);
        touch(id);
    }

    /**
     * The changes of one request, newest first, that its receipt's [Undo] reverts together, kept in the index so the
     * button undoes the whole request after a restart too (E3.11): the newest change holds the list ({@code group}),
     * every member names it ({@code group_of}), so the index grows by the group's size, not its square.
     */
    public synchronized void group(List<Long> ids) {
        if (ids.size() < 2) return;
        long key = ids.get(0);
        JsonObject head = index.get(key);
        if (head == null) return;
        JsonArray a = new JsonArray();
        ids.forEach(a::add);
        head.add("group", a);
        for (long id : ids) {
            JsonObject e = index.get(id);
            if (e != null) e.addProperty("group_of", key);
            touch(id);
        }
    }

    /** The request group change {@code id} belongs to ({@link #group}), newest first, or null; changes since dropped are left out. */
    public synchronized List<Long> groupOf(long id) {
        JsonObject e = index.get(id);
        if (e == null || !e.has("group_of")) return null;
        JsonObject head = index.get(e.get("group_of").getAsLong());
        if (head == null || !head.has("group")) return null;
        List<Long> out = new ArrayList<>();
        for (var g : head.getAsJsonArray("group")) if (index.containsKey(g.getAsLong())) out.add(g.getAsLong());
        return out;
    }

    /** Mark change {@code id}'s summoned entities discarded ({@code player} null) or one player's part put back. */
    public synchronized void markRestored(long id, UUID player) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (player == null) e.addProperty("entities_undone", true);
        else {
            if (!e.has("restored")) e.add("restored", new JsonArray());
            e.getAsJsonArray("restored").add(player.toString());
        }
        touch(id);
    }

    /** Read a change's records ({@code states}: block state from its saved form). */
    public Records read(long id, Function<CompoundTag, BlockState> states) throws IOException {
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
        Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> mined = new java.util.HashMap<>();
        List<MinedBreak> breaks = new ArrayList<>();
        List<Killed> killed = new ArrayList<>();
        List<Global> globals = new ArrayList<>();
        List<Edited> edits = new ArrayList<>();
        List<EntitySnapshots.Moved> moved = new ArrayList<>();
        Map<UUID, Object[]> kept = new java.util.HashMap<>();
        // The change's own file, then what happened afterwards ({@link #extend}: explosions, fire), each file with
        // its own palette and dimensions.
        for (int k = 0; ; k++) {
        Path f = dir.resolve(k == 0 ? id + ".bin" : id + "." + k + ".bin");
        if (k > 0 && !Files.isRegularFile(f)) break;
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
                        case 15 -> {
                            int d = in.readUnsignedByte();
                            UUID who = new UUID(in.readLong(), in.readLong());
                            double ex = in.readDouble(), ey = in.readDouble(), ez = in.readDouble();
                            float yaw = in.readFloat(), pitch = in.readFloat();
                            CompoundTag body = NbtIo.read(in, NbtAccounter.unlimitedHeap());
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            kept.put(who, new Object[] {dims.get(fileDims.get(d)), ex, ey, ez, yaw, pitch, body});
                        }
                        case 16 -> {
                            int d = in.readUnsignedByte();
                            UUID who = new UUID(in.readLong(), in.readLong());
                            double ax = in.readDouble(), ay = in.readDouble(), az = in.readDouble();
                            int print = in.readInt();
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            Object[] b = kept.get(who);
                            if (b != null) {
                                moved.removeIf(m -> m.uuid().equals(who));
                                moved.add(new EntitySnapshots.Moved((String) b[0], who, (double) b[1], (double) b[2], (double) b[3], (float) b[4],
                                        (float) b[5], (CompoundTag) b[6], dims.get(fileDims.get(d)), ax, ay, az, print));
                            }
                        }
                        case 13 -> {
                            int d = in.readUnsignedByte();
                            long at = in.readLong();
                            if (d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                            mined.computeIfAbsent(dims.get(fileDims.get(d)), x -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(at);
                        }
                        case 14 -> {
                            int d = in.readUnsignedByte();
                            long at = in.readLong();
                            List<List<Drop>> two = new ArrayList<>();
                            for (int l = 0; l < 2; l++) {
                                int nd = in.readInt();
                                if (nd < 0 || nd > 4096 || d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                                List<Drop> list = new ArrayList<>();
                                for (int i = 0; i < nd; i++) {
                                    UUID u = new UUID(in.readLong(), in.readLong());
                                    int hash = l == 0 ? in.readInt() : 0;
                                    list.add(new Drop(u, hash, in.readInt()));
                                }
                                two.add(List.copyOf(list));
                            }
                            breaks.add(new MinedBreak(dims.get(fileDims.get(d)), at, two.get(0), two.get(1)));
                        }
                        case 12 -> {
                            int d = in.readUnsignedByte();
                            UUID who = new UUID(in.readLong(), in.readLong());
                            double kx = in.readDouble(), ky = in.readDouble(), kz = in.readDouble();
                            CompoundTag body = NbtIo.read(in, NbtAccounter.unlimitedHeap());
                            List<List<UUID>> lists = new ArrayList<>();
                            for (int l = 0; l < 2; l++) {
                                int nd = in.readInt();
                                if (nd < 0 || nd > 4096 || d >= fileDims.size()) throw new IOException("change " + id + " is corrupt");
                                List<UUID> list = new ArrayList<>();
                                for (int i = 0; i < nd; i++) list.add(new UUID(in.readLong(), in.readLong()));
                                lists.add(List.copyOf(list));
                            }
                            List<Integer> held = new ArrayList<>();
                            for (int i = 0; i < lists.get(0).size(); i++) held.add(in.readInt());
                            killed.add(new Killed(dims.get(fileDims.get(d)), who, kx, ky, kz, body, lists.get(0), List.copyOf(held), lists.get(1)));
                        }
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
        }
        return new Records(dims, dim, pos, before, after, tag, n, players, entities, missing, contents, edits, globals, killed, mined, List.copyOf(breaks),
                List.copyOf(moved));
    }

    /** Records a listed change holds (positions, summoned entities, players). */
    private static long count(JsonObject e) {
        long n = e.has("positions") ? e.get("positions").getAsLong() : 0;
        n += e.has("entities") ? e.get("entities").getAsLong() : 0;
        n += e.has("moved") ? e.get("moved").getAsLong() : 0;
        return n + (e.has("players") ? e.getAsJsonArray("players").size() : 0);
    }

    /**
     * Drop the oldest changes beyond the owner's bounds, by age ({@code journal.max_days}) and by bytes
     * ({@code journal.max_mb}); never an open change, {@code ending} (the change ending now) nor the newest (E0.11: one
     * that alone outgrows the bound was truncated while it recorded, and says so). Changes are listed oldest first, so
     * this stops at the first one young enough while the bytes fit: its cost is the changes it drops. Never silent:
     * {@code status} counts what was dropped and the owner's log says so, at most once an hour (E3.7).
     */
    private void trim(long ending) {
        if (index.isEmpty()) return;
        long now = System.currentTimeMillis();
        long newest = index.lastEntry().getKey();
        int byAge = 0, bySize = 0, byCount = 0;
        for (var it = index.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            long id = en.getKey();
            JsonObject e = en.getValue();
            boolean old = e.has("time") && now - e.get("time").getAsLong() > maxAgeMs;
            boolean over = bytes > maxBytes;
            boolean many = index.size() > MAX_CHANGES;
            if (!old && !over && !many) break;
            if (e.has("open") || id == ending || id == newest) continue;
            it.remove();
            lines.remove(id);
            bytes -= bytesOf(e);
            if (old) byAge++;
            else if (over) bySize++;
            else byCount++;
            try {
                Files.deleteIfExists(dir.resolve(id + ".bin"));
                for (int k = 1; Files.deleteIfExists(dir.resolve(id + "." + k + ".bin")); k++) {
                    // Its later explosions and fire too.
                }
            } catch (IOException ignored) {
                // Gone already.
            }
        }
        if (byAge + bySize + byCount == 0) return;
        pending = true;
        droppedAge += byAge;
        droppedSize += bySize;
        droppedCount += byCount;
        unloggedSize += byCount;
        unloggedAge += byAge;
        unloggedSize += bySize;
        if (now - droppedLogAt >= 3_600_000L) {
            droppedLogAt = now;
            JsonObject oldest = index.isEmpty() ? null : index.firstEntry().getValue();
            LOG.info("Almighty journal: dropped {} changes older than {} days and {} beyond {} MB or " + MAX_CHANGES + " changes; the oldest undoable change is now from {} (journal.max_days, journal.max_mb)",
                    unloggedAge, String.format(java.util.Locale.ROOT, "%.1f", maxAgeMs / 86_400_000.0), unloggedSize, maxBytes >> 20,
                    oldest == null || !oldest.has("time") ? "now" : java.time.Instant.ofEpochMilli(oldest.get("time").getAsLong()));
            unloggedAge = 0;
            unloggedSize = 0;
        }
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

    /** Serialize what changed and hand the index to the writer thread; {@code wait}: until it is on disk (stop, tests). */
    private void save(boolean wait) {
        if (dirty) {
            lines.clear();
            for (var en : index.entrySet()) lines.put(en.getKey(), GSON.toJson(en.getValue()));
        } else {
            for (long id : touched) {
                JsonObject e = index.get(id);
                if (e != null) lines.put(id, GSON.toJson(e));
            }
        }
        List<String> out = new ArrayList<>(lines.values());
        dirty = false;
        pending = false;
        touched.clear();
        var written = WRITER.submit(() -> write(out));
        if (!wait) return;
        try {
            written.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.getCause().toString());
        }
    }

    /** The writer thread: one change per line, replaced atomically (saves run in order, one at a time). */
    private void write(List<String> entries) {
        try {
            Files.createDirectories(dir);
            Path tmp = dir.resolve("index.json.tmp");
            try (var w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                w.write("[\n");
                for (int i = 0; i < entries.size(); i++) {
                    w.write(entries.get(i));
                    w.write(i < entries.size() - 1 ? ",\n" : "\n");
                }
                w.write("]\n");
            }
            Files.move(tmp, dir.resolve("index.json"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.toString());
        }
    }
}
