package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.Mc;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * The change journal (plan 4.9, step 8): undo reverts exactly what the GM's own operations recorded, and they record it
 * at the operation itself, never through a hook on the game: a build's writes ({@code BuildJob}), a command's box, the
 * entities it spawned and the slots of the players its item commands target ({@code CommandRecord}), global settings
 * (the lane, {@code world/GlobalChanges}). Each write goes into {@code <world>/almighty/changes/<id>.bin} with its state
 * before and after (and the block entity data before), appended as it happens, so a crash mid-build leaves an undoable
 * change. Undo is conflict-aware: a position goes back only while it holds what the change put there. What no operation
 * records (explosions, fire and fluids spreading, entities killed or moved, a script's own Java edits, a GM datapack's
 * functions) is not undone; the effect tables say {@code undoable: none} or {@code partial} and the change says so.
 *
 * <p>The change recording on this thread is {@link #current} (set by the code that runs GM work, {@link #with}).
 * Server thread only, except {@link #read} and the index, which are synchronized.
 */
public final class Journal {
    private static final Logger LOG = LogUtils.getLogger();
    /**
     * Twice the positions one change records at most: beyond half of it a change is truncated (E0.11), so undoing one
     * change never reads more than 2 million positions (about 36 MB).
     */
    public static final long MAX_POSITIONS = 4_000_000;
    /** Block entities one change saves before edits at most (E3.3); beyond, its undo is partial. */
    static final int EDITED_MAX = 4096;
    /** Scores one change records at most ({@link Change#score}): an undo sets them back in one tick, by a few commands
     * each (GmUndoGameTests logs the time: about 35 ms for a thousand). */
    static final int SCORES_MAX = 1000;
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

    /** How old a change may grow before it is dropped (ms). */
    public long maxAge() {
        return maxAgeMs;
    }

    /** Changes open on any thread ({@code status}). */
    private static final java.util.concurrent.atomic.AtomicInteger open = new java.util.concurrent.atomic.AtomicInteger();
    private static final ThreadLocal<Change> CURRENT = new ThreadLocal<>();

    public static Change current() {
        return CURRENT.get();
    }

    /**
     * A block entity the GM's own operation is about to replace ({@code Mc.replaceBlockEntity}: an undo putting data
     * back): while a change records on this thread, its data now goes into the change once per position (record type
     * 10), so an undo of the undo puts it back.
     */
    public static void beforeEdit(net.minecraft.world.level.block.entity.BlockEntity be) {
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

    /** How to read a block entity's data now (dimension → position → data or null), set by the server (E3.3). */
    private static volatile Function<String, Function<Long, CompoundTag>> reader;

    public static void reader(Function<String, Function<Long, CompoundTag>> read) {
        reader = read;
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
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** One change: the writes of one GM call and the jobs it started. */
    public final class Change {
        public final long id;
        public final String agent;
        public final String method;
        public final UUID requester;
        /**
         * The scope this change's call acts in ({@code scope/Scopes}; null: none, a test's own change): its index entry
         * and file header carry it, so {@code scope undo} finds the scope's changes, and a stop of that scope refuses
         * what the call still tries on the server thread.
         */
        public final String scope;
        /** The stop count when the change began ({@code Scopes.seq}): a stop after it fences the call (in memory only). */
        public volatile long scopeSeq;
        /**
         * G13: this change's commands are checked against other owners' holds before each runs (a script call's or a
         * rule's below the owner, {@code act/CommandRunner}): one whose box meets another's hold does not run, and the
         * first such refusal is kept here for the call to answer busy.
         */
        public volatile boolean guarded;
        /** Opened for a rule's fires, not for a call: nobody asked for the jobs they start ({@code work/Jobs}). */
        public volatile boolean fires;
        /** Whether its mind was told that a job of it failed: the first failure is told at once ({@code work/Jobs}). */
        public final java.util.concurrent.atomic.AtomicBoolean failureTold = new java.util.concurrent.atomic.AtomicBoolean();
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

        /** Whether some of its writes are not in its file. */
        boolean lost() {
            return failed || truncated;
        }

        /** Why this change is not fully undoable ({@code failed}, {@code truncated}), or null. */
        public String partial() {
            return failed ? "failed" : truncated ? "truncated" : unrecorded ? "unrecorded" : scripted ? "script" : unrestorable ? "effects" : null;
        }

        /** One of its commands has an effect undo does not fully bring back (its table entry's {@code undoable}, G59). */
        private boolean unrestorable;

        /** A script ran in it: what its own code edited is not recorded, only its commands (its undo is partial). */
        private boolean scripted;

        public void scripted() {
            scripted = true;
        }

        /** A command of this change ran an effect the tables mark {@code none} or {@code partial}: its undo is partial (G59). */
        public void unrestorable() {
            unrestorable = true;
        }

        /** It changed what the journal does not record (objectives, teams, boss bars, E3.2; what execute store or summon wrote, a write too large to copy; a script's or rule's global setting, G51): its undo is partial. */
        public void unrecorded() {
            unrecorded = true;
        }

        /** A global setting this change set: recorded so its undo puts the value before back (record type 9, E3.2). */
        public void global(String kind, String after, List<String> restore) {
            if (closed || failed) return;
            try {
                open();
                JournalFiles.global(out, kind, after, restore);
                count++;
            } catch (IOException e) {
                failed(e);
            }
        }

        /** Scores its commands changed, as they left them; {@code restore}: what the first record does not hold, empty: nothing. */
        private final Map<String, ua.zentix.almighty.world.Globals.Recorded> scores = new LinkedHashMap<>();

        /**
         * A command of this change turned one score ({@code before}: its value and what sets it back) into {@code after}
         * (#576). A rule counts one score over and over: the first step is recorded at once (a crash leaves a score that went on
         * as a conflict, never unsaid), all that follow it as one record at the end. Past {@link #SCORES_MAX} scores the change
         * is partial.
         */
        public void score(ua.zentix.almighty.world.Globals.Recorded before, String after) {
            String kind = before.kind();
            var held = scores.get(kind);
            if (held != null && held.after().equals(before.after())) {
                scores.put(kind, new ua.zentix.almighty.world.Globals.Recorded(kind, after, held.restore().isEmpty() ? before.restore() : held.restore()));
                return;
            }
            if (held == null && scores.size() >= SCORES_MAX) {
                unrecorded();
                return;
            }
            // The first step, or the first since somebody else changed it.
            rest(held);
            global(kind, after, before.restore());
            scores.put(kind, new ua.zentix.almighty.world.Globals.Recorded(kind, after, List.of()));
        }

        /** The steps of a score after its first, as one record. */
        private void rest(ua.zentix.almighty.world.Globals.Recorded score) {
            if (score != null && !score.restore().isEmpty()) global(score.kind(), score.after(), score.restore());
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
                JournalFiles.edited(out, d, pos.asLong(), before);
                count++;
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
                        JournalFiles.editedAfter(out, e.getKey(), at, now);
                    } catch (IOException x) {
                        failed(x);
                        return;
                    }
                }
            }
        }
        /** Where it wrote: dimension → {lo, hi} of every position it recorded (box holds, world/Holds). */
        private final Map<String, int[][]> bounds = new LinkedHashMap<>();
        /** Kept in the index though it wrote no record: what it did is listed beside it (documents, actions). */
        private boolean keep;
        private boolean keptForHistory;

        /** Keep it, and start its file now: a crash before its first record still lists it. */
        void keepNow() {
            keptForHistory = !keep;
            keep = true;
            try {
                open();
                out.flush();
            } catch (IOException e) {
                failed(e);
            }
        }

        /** Keep this change though its call writes no record (its documents or actions are listed beside it). */
        public void keep() {
            keep = true;
        }

        Change(long id, String agent, String method, UUID requester, String scope) {
            this.id = id;
            this.agent = agent;
            this.method = method;
            this.requester = requester;
            this.scope = scope;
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

        /**
         * The calls a script makes through {@code gm.call} join this change ({@code GmServer}'s {@code Dispatch.Around}):
         * one change, one undo, for everything the script did (P2, 06.12 review).
         */
        public volatile boolean joinsCalls;
        /**
         * Server-thread time of the calls joined into it: the tick now, its time so far, the busiest tick's and the
         * longest single call (ns).
         */
        private int callTick = Integer.MIN_VALUE;
        private long callTickNanos, callTickMax, callMax;

        /**
         * A joined call's world work took {@code nanos} on the server thread in {@code tick} ({@code shared}: of the tick's
         * own time, not of idle time). Server thread.
         */
        public void onServer(int tick, long nanos, boolean shared) {
            callMax = Math.max(callMax, nanos);
            if (!shared) return;
            if (tick != callTick) {
                callTick = tick;
                callTickNanos = 0;
            }
            callTickNanos += nanos;
            callTickMax = Math.max(callTickMax, callTickNanos);
        }

        /**
         * The most server-thread time its joined calls took from one tick, ns (idle time between ticks aside). The GM budget bounds it: a queued call starts
         * only while the tick's budget lasts, so a tick holds at most the budget plus the call running when it ran out
         * and the one call tick end always runs ({@link #longestCallNanos}).
         */
        public long busiestTickNanos() {
            return callTickMax;
        }

        /** Its longest single joined call, ns: what one call costs a tick however small the budget. */
        public long longestCallNanos() {
            return callMax;
        }

        /**
         * A job continues this change: it ends when the call and every job of it have ended. Synchronized: a script's
         * worker thread joins its calls while the server thread releases others.
         */
        public synchronized Change retain() {
            refs++;
            return this;
        }

        /** {@link #retain}, or null when the change has already ended (a script's call after its script was stopped). */
        public synchronized Change tryRetain() {
            if (closed) return null;
            refs++;
            return this;
        }

        public synchronized void release() {
            if (--refs > 0 || closed) return;
            scores.values().forEach(this::rest);
            closed = true;
            open.decrementAndGet();
            // What each block entity it edited holds at its end: an undo puts the data before back only while that
            // still stands there, so nothing taken or added since is duplicated or lost (E3.3).
            afterEdits();
            try {
                if (out != null) out.close();
            } catch (IOException e) {
                LOG.warn("Almighty journal: closing change {}: {}", id, e.toString());
            }
            out = null;
            ended(this);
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
                JournalFiles.left(out, d, pos.asLong(), contents);
            } catch (IOException e) {
                failed(e);
            }
        }

        private void open() throws IOException {
            if (out != null) return;
            Files.createDirectories(dir);
            out = JournalFiles.append(file, id, agent, method, requester, scope, time);
        }

        private int dim(String dim) throws IOException {
            int d = dims.indexOf(dim);
            if (d < 0) {
                dims.add(dim);
                d = dims.size() - 1;
                JournalFiles.dim(out, dim);
            }
            return d;
        }

        private void failed(IOException e) {
            LOG.error("Almighty journal: change {} cannot be written ({}); it will not be fully undoable", id, e.toString());
            failed = true;
        }

        /** One block write of this change, recorded by the operation that made it ({@code BuildJob}, {@code CommandRecord}). */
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
                JournalFiles.block(out, d, pos.asLong(), b, a, tagBefore);
                touched(d, pos.getX() >> 4, pos.getZ() >> 4);
                if (writtenCount < WRITTEN_MAX && written.computeIfAbsent(d, k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(pos.asLong())) writtenCount++;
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
                JournalFiles.player(out, encoded);
                players.add(delta.player());
                count++;
            } catch (IOException e) {
                failed(e);
            }
        }

        /**
         * An entity this change's command spawned ({@code CommandRecord}): tagged {@link #summonTag} (a vanilla scoreboard tag,
         * saved with the entity) and recorded, so an undo can discard it; one summoned with a name is listed in the index
         * too ({@link #summonedFor}), unless the command chose its UUID ({@code ownId}). Server thread.
         */
        public void summoned(String dim, net.minecraft.world.entity.Entity entity, boolean ownId) {
            if (closed || failed) return;
            try {
                open();
                entity.addTag(summonTag(id));
                int d = dim(dim);
                // The player it was summoned at (nearest within Part.NEAR, not a bot): theirs to restore (F7).
                UUID at = nearest(entity);
                int held = Fingerprints.held(entity);
                JournalFiles.summoned(out, d, entity.getUUID(), held, at);
                if (requester != null && entity.hasCustomName() && !ownId) list(id, entity.getUUID(), held);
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
            JournalFiles.state(out, s);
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

        /** Whether it meets the chunks {@code minX, minZ} to {@code maxX, maxZ} of {@code d}. */
        public boolean meets(String d, int minX, int minZ, int maxX, int maxZ) {
            if (!dim.equals(d)) return false;
            if (chunks == null) return box[0] <= maxX && box[2] >= minX && box[1] <= maxZ && box[3] >= minZ;
            for (long c : chunks) {
                var p = Mc.chunkPos(c);
                if (Mc.chunkX(p) >= minX && Mc.chunkX(p) <= maxX && Mc.chunkZ(p) >= minZ && Mc.chunkZ(p) <= maxZ) return true;
            }
            return false;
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
     * ({@code built}, found when the files are read); and the entities summoned at them ({@link JournalFiles.Summoned#at}).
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

    /** How {@link #summonTag} begins. */
    static final String SUMMON_TAG = "almighty.c";

    /** The scoreboard tag of entities summoned by change {@code id}. */
    public static String summonTag(long id) {
        return SUMMON_TAG + id;
    }

    /** The change id in an entity's tags ({@link #summonTag}), or 0 (G110: what a change summoned and its blows). */
    public static long changeOf(net.minecraft.world.entity.Entity e) {
        if (e == null) return 0;
        for (String t : Mc.tags(e)) {
            if (!t.startsWith(SUMMON_TAG)) continue;
            try {
                return Long.parseLong(t.substring(SUMMON_TAG.length()));
            } catch (NumberFormatException ignored) {
                // Someone else's tag that only looks like ours.
            }
        }
        return 0;
    }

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
            grow(e, b);
            dirty = true;
        }
    }

    /** Open a change for a call with effects (server or bridge thread). */
    public Change begin(String agent, String method, UUID requester) {
        return begin(agent, method, requester, null);
    }

    /** Open a change acting in {@code scope} (null: none), which its index entry names. */
    public Change begin(String agent, String method, UUID requester, String scope) {
        return begin(agent, method, requester, scope, null, null);
    }

    /**
     * As {@link #begin(String, String, UUID, String)}, made by {@code mind} (null: an agent's own call) for the delivered
     * line {@code delivery} (gm-sessions C4, null: none): its index entry names both.
     */
    public synchronized Change begin(String agent, String method, UUID requester, String scope, String mind, String delivery) {
        Change c = new Change(next++, agent, method, requester, scope);
        JsonObject e = new JsonObject();
        e.addProperty("id", c.id);
        e.addProperty("agent", agent);
        e.addProperty("method", method);
        if (requester != null) e.addProperty("requester", requester.toString());
        if (scope != null) e.addProperty("scope", scope);
        if (mind != null) e.addProperty("mind", mind);
        if (delivery != null) e.addProperty("delivery", delivery);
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
        if (c.count == 0 && !c.keep && !c.failed) {
            // Nothing written: nothing on disk either (the index never saved it as open with records).
            // but for a rollback that gave its rows back: its file was begun first (keepNow).
            drop(c.id);
            return;
        }
        // A change whose first write already failed recorded nothing, yet its call wrote: it stays listed as failed
        // (E0.11: an undo lost without a word is the one thing the journal must not do).
        if (c.count == 0 && !c.failed) {
            // Kept though it recorded nothing (its documents or actions are listed beside it): an empty file reads as no records.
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
        if (c.scripted) e.addProperty("script", true);
        if (c.partial() != null) e.addProperty("undo", "partial");
    }

    /** What {@code failed} or {@code truncated} means for an undo, in plain words (call results and job descriptions). */
    public static String partialWords(String why) {
        return switch (why) {
            case "truncated" -> "it wrote more positions than the journal keeps for one change: undo puts back only the first ones it recorded";
            case "unrecorded" -> "it changed what the journal does not record (objectives, teams, boss bars, what execute store or execute summon wrote, a write too large to copy, or a script's or rule's global setting such as time, weather or a game rule): undo does not put that back";
            case "script" -> "a script ran: undo puts back what its commands recorded, not what its own code changed in the world";
            case "effects" -> "some of its commands change what undo does not bring back (an advancement, a spawn point, a recipe, a biome, a placed structure or feature; each command's undoable says which): undo restores the rest";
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
        for (Change c : active) records += c.count;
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

    /**
     * What was recorded so far reaches the files. Whoever writes blocks between ticks calls it before the next tick, which may
     * save them: after a crash the journal knows every block the world has.
     */
    public synchronized void flushRecords() {
        for (Change c : active) c.flush();
    }

    /** Tick end: flush what was recorded this tick; save the index at most every 5 seconds. */
    public synchronized void flush() {
        flushRecords();
        // The age bound holds on a quiet server too (pruning otherwise runs as changes end).
        if (++pruneTicks >= PRUNE_TICKS) {
            pruneTicks = 0;
            trim(0);
        }
        long now = System.currentTimeMillis();
        if ((dirty || pending) && now - savedAt >= 5_000) {
            savedAt = now;
            save();
        }
    }

    /** Write the index now and wait for it (tests; otherwise at most every 5 s at tick end and at stop). */
    public void saveIndex() {
        written(save());
    }

    /** Server stop: close open changes (their files stay undoable). */
    public synchronized void stop() {
        for (Change c : new ArrayList<>(active)) {
            c.refs = 1;
            c.release();
        }
        written(save());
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
            // Where it wrote and whom it named is for the server's own lookups (F7), not for agents' listings.
            e.remove("area");
            e.remove("named");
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

    /**
     * Entities listed changes summoned with a name for a requester, by UUID: the change, whose index entry holds what
     * each had then ({@code named}). About 50 bytes each, counted in the journal's size as the rest of the entry is.
     */
    private final Map<UUID, Long> named = new java.util.HashMap<>();

    private synchronized void list(long id, UUID entity, int held) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (!e.has("named")) e.add("named", new JsonObject());
        e.getAsJsonObject("named").addProperty(entity.toString(), held);
        named.put(entity, id);
        touch(id);
    }

    /** Whether a change lists {@code entity} as summoned with a name ({@link #summonedFor}). */
    synchronized boolean lists(UUID entity) {
        return named.containsKey(entity);
    }

    /** A player changed {@code entity} ({@link Fingerprints#touching}): from now on it is someone's, as any named mob. */
    synchronized void unlist(UUID entity) {
        Long id = named.remove(entity);
        if (id == null) return;
        index.get(id).getAsJsonObject("named").remove(entity.toString());
        touch(id);
    }

    /** A change left the index: what it listed is someone's again. */
    private void unlistAll(JsonObject change) {
        if (change != null && change.get("named") instanceof JsonObject n) for (String u : n.keySet()) named.remove(UUID.fromString(u));
    }

    /**
     * Whether a change made for {@code requester} summoned {@code e} with a name, and no player's click and no other items
     * changed it since. The index alone decides, by UUID, never the entity's tags: anyone who may {@code /tag} a mob can
     * write or remove those. Costs a map lookup, and for an entity
     * that is listed one {@link Fingerprints#held} (0.5 µs measured on a villager with empty hands).
     */
    public boolean summonedFor(net.minecraft.world.entity.Entity e, UUID requester) {
        int held;
        synchronized (this) {
            Long id = requester == null ? null : named.get(e.getUUID());
            if (id == null || !madeFor(index.get(id), requester)) return false;
            held = index.get(id).getAsJsonObject("named").get(e.getUUID().toString()).getAsInt();
        }
        return !Fingerprints.changed(e, held);
    }

    /**
     * Whether change {@code c} took back another change, so that undoing it is a redo. A rollback of a logging mod's rows
     * ({@link HistoryUndo}) comes from the same method and is a change like any other.
     */
    public static boolean isUndo(JsonObject c) {
        String method = c.has("method") ? c.get("method").getAsString() : "";
        return (method.equals("undo") || method.equals("scope.undo")) && !(c.get("history") instanceof JsonObject h && !h.has("given"));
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
            if (!madeFor(c, player) || isUndo(c) || c.has("undone_by")) continue;
            // What the GM wrote in its files (WP5) is bookkeeping, never "what it did for me": undone by undo {change} or
            // file {action: undo}, not by the player's own undo of their latest change.
            if (c.get("method").getAsString().equals("file")) continue;
            // A rule's change collects writes for up to a minute: it is not the player's latest yet.
            if (c.has("open") && c.get("method").getAsString().startsWith("rule ")) continue;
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
            save();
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

    /**
     * What change {@code id} did to a logging mod's rows ({@link HistoryUndo}), kept in its index entry; null: nothing
     * after all, and a change kept only for that goes. {@code wait}: until it is on disk (never on the server thread),
     * so that a crash right after finds it.
     */
    public void history(long id, JsonObject history, boolean wait) {
        java.util.concurrent.Future<?> written = history(id, history);
        // Not under the lock: the server thread takes it every tick, and would wait for the disk too.
        if (wait && written != null) written(written);
    }

    private synchronized java.util.concurrent.Future<?> history(long id, JsonObject history) {
        JsonObject e = index.get(id);
        if (e == null) return null;
        if (history != null) {
            e.add("history", history);
        } else {
            e.remove("history");
            for (Change c : active) {
                if (c.id == id && c.keptForHistory) c.keep = false;
            }
            if (!e.has("open") && e.get("method").getAsString().equals("undo") && e.get("positions").getAsLong() == 0) {
                bytes -= bytesOf(e);
                drop(id);
                dirty = true;
            }
        }
        touch(id);
        return save();
    }

    /** Take a change off the list, with its file. */
    private void drop(long id) {
        unlistAll(index.remove(id));
        lines.remove(id);
        try {
            Files.deleteIfExists(dir.resolve(id + ".bin"));
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot delete change {}: {}", id, e.toString());
        }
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
    public JournalFiles.Records read(long id, Function<CompoundTag, BlockState> states) throws IOException {
        return JournalFiles.read(dir.resolve(id + ".bin"), id, states);
    }

    /** Records a listed change holds (positions, summoned entities, players). */
    private static long count(JsonObject e) {
        long n = e.has("positions") ? e.get("positions").getAsLong() : 0;
        n += e.has("entities") ? e.get("entities").getAsLong() : 0;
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
            unlistAll(e);
            lines.remove(id);
            bytes -= bytesOf(e);
            if (old) byAge++;
            else if (over) bySize++;
            else byCount++;
            try {
                Files.deleteIfExists(dir.resolve(id + ".bin"));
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
        // A crash mid-save leaves its temporary file behind; the index itself is whole either way.
        ua.zentix.almighty.platform.AtomicFiles.removeLeftovers(f);
        // No index yet (a crash before any change ended and the index was first saved): change files still count.
        if (!Files.isRegularFile(f)) {
            recover();
            return;
        }
        try {
            for (var el : JournalFiles.readIndex(f)) {
                JsonObject e = el.getAsJsonObject();
                long id = e.get("id").getAsLong();
                if (e.has("open")) {
                    // Open at the last stop or crash: what reached the file is undoable.
                    e.remove("open");
                    e.addProperty("interrupted", true);
                }
                if (e.get("history") instanceof JsonObject h && !e.has("undone_by") && !h.get("state").getAsString().equals("done")) {
                    // A rollback of a logging mod's rows cut off by the stop: said in the list and in the log.
                    h.addProperty("half_done", HistoryUndo.halfDone(id));
                    LOG.warn("Almighty: a rollback of the world's history was cut off when the server stopped, and is half done: {}", HistoryUndo.halfDone(id));
                }
                index.put(id, e);
                if (e.get("named") instanceof JsonObject n) for (String u : n.keySet()) named.put(UUID.fromString(u), id);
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
                try {
                    JsonObject head = JournalFiles.header(f);
                    if (head == null) continue;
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

    /** Serialize what changed and hand the index to the writer thread; the result is done once it is on disk. */
    private synchronized java.util.concurrent.Future<?> save() {
        if (dirty) {
            lines.clear();
            for (var en : index.entrySet()) lines.put(en.getKey(), JournalFiles.line(en.getValue()));
        } else {
            for (long id : touched) {
                JsonObject e = index.get(id);
                if (e != null) lines.put(id, JournalFiles.line(e));
            }
        }
        List<String> out = new ArrayList<>(lines.values());
        dirty = false;
        pending = false;
        touched.clear();
        return WRITER.submit(() -> write(out));
    }

    private static void written(java.util.concurrent.Future<?> written) {
        try {
            written.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.getCause().toString());
        }
    }

    /** The writer thread (saves run in order, one at a time). */
    private void write(List<String> entries) {
        try {
            JournalFiles.writeIndex(dir.resolve("index.json"), entries);
        } catch (IOException e) {
            LOG.warn("Almighty journal: cannot save the index: {}", e.toString());
        }
    }
}
