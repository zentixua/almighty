package ua.zentix.almighty.building;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.audit.Fingerprints;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;

import java.util.Arrays;

/**
 * Build or undo in portions between ticks. First await full chunks for the box and its neighbor ring
 * ({@link Areas} lease: background loading without ticking), then place positions in portions of {@value #UNIT}
 * while tick time remains.
 *
 * <p>Place each position as {@code /fill} does ({@code FillCommand}): first {@code getBlockEntity} initializes a
 * fresh chunk's pending block entity (otherwise replacement would leave its data under the new block), snapshot
 * the old block and block entity data, {@code Clearable.tryClear} (chest contents do not spill, nor loot nobody has rolled yet),
 * {@code BlockInput.place} with {@code UPDATE_CLIENTS}; after the portion, call {@code blockUpdated} for its
 * positions (26.x, as its {@code /fill}: also {@code UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS}, then
 * {@code updateNeighboursOnBlockSet} with the old state, which also runs the old block's removal updates).
 * The snapshot of all changed positions enables undo ({@code undo}), which is itself the same kind
 * of job with its own snapshot. Writes carry {@code UPDATE_SUPPRESS_DROPS}: a neighbour a write breaks (a door's
 * other half, a torch on a removed wall) drops no item (lead's F4); a block broken by the knock-on shape update of a
 * write (a lantern under a removed ceiling, where vanilla clears that flag) drops nothing only where an undo would put
 * it back ({@code CommandRecord.restores}, {@code mixin/BlockMixin}, lead's N9). An undo's own places hear nothing of its
 * writes until all of them are done ({@link #holdsBack}). Undo does not restore entities.
 *
 * <p>A structure template's blocks ({@link Cell#state}) are written as an undo writes: exactly the state and data saved,
 * without shape updates among themselves, and only where the world differs. A box being saved ({@link Cell#save}) is read
 * in the same portions; its file is written off the thread once the last position is done ({@link #save}).
 */
public final class BuildJob extends Job {
    /** Placement flags, as {@code /fill}. */
    //? if >=26.1 {
    /*private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_BLOCK_ENTITY_SIDEEFFECTS | Block.UPDATE_SUPPRESS_DROPS;
    *///?} else {
    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS;
    //?}

    @Override
    public ua.zentix.almighty.policy.Node needs() {
        // A build acts for its requester to the end; a revert puts back what was recorded and is never held.
        return kind().equals("build") ? ua.zentix.almighty.policy.Node.BUILD : null;
    }

    @Override
    public ua.zentix.almighty.policy.rights.RightsTable.Place place() {
        return new ua.zentix.almighty.policy.rights.RightsTable.Place(dim, new int[]{bounds[0], bounds[1], bounds[2]},
                new int[]{bounds[3], bounds[4], bounds[5]});
    }

    @Override
    public boolean effects() {
        return true;
    }

    static final int UNIT = 32;

    /**
     * A revert's positions: previous states and block entity data in change order (from the journal), and the order they go
     * back in. Made off the server thread ({@link #of}): two million positions take a third of a second.
     */
    public static final class Snapshot {
        private long[] pos = new long[256];
        private int[] state = new int[256];
        private final Int2ObjectOpenHashMap<CompoundTag> nbt = new Int2ObjectOpenHashMap<>();
        /** For a journal revert: the state each position must still hold to be reverted (conflict-aware undo). */
        private int[] expect;
        private int size;

        /** The contents (hash) each write left in a container, by index, from the journal's records; absent: left none. */
        private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap contents = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();

        private final int[] bounds = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        /** The write order ({@link #bottomUp}). */
        private int[] order;
        /**
         * By position: the index of the next write there, or, once the last one is done, {@code BACK - } its index. Kept until
         * the last piece ends ({@link BuildJob#release}).
         */
        private final Places pending = new Places(NONE);
        /** By index: the write at the same position that follows it (an earlier one of the change); -1: none. */
        private int[] following;

        private Snapshot() {}

        /**
         * One piece of a change: the first {@code n} of its writes, oldest first: what each position held {@code before} (with
         * its block entity's data, {@code tags}) and {@code after} it. {@code contents}: what the last write at a position left
         * in a container there, by position; null: none. Any thread.
         */
        public static Snapshot of(long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] tags, int n,
                                  it.unimi.dsi.fastutil.longs.Long2IntMap contents) {
            Snapshot s = new Snapshot();
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            // What a write left in a container belongs to the last write at that position only (a change may write a
            // position twice: an earlier write's revert must not expect the last write's contents).
            it.unimi.dsi.fastutil.longs.LongOpenHashSet lastAt = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            boolean[] last = new boolean[n];
            for (int i = n - 1; i >= 0; i--) last[i] = lastAt.add(pos[i]);
            for (int i = 0; i < n; i++) {
                p.set(pos[i]);
                if (last[i] && contents != null && contents.containsKey(pos[i])) s.contents.put(s.size, contents.get(pos[i]));
                // No new block (its mod is gone, the owner forced the revert): the world loads it as air, so air is what the
                // change left there; anything built since is a conflict as usual.
                s.add(p, before[i], tags[i], Block.getId(after[i] == null ? net.minecraft.world.level.block.Blocks.AIR.defaultBlockState() : after[i]));
                int[] c = {p.getX(), p.getY(), p.getZ()};
                for (int a = 0; a < 3; a++) {
                    s.bounds[a] = Math.min(s.bounds[a], c[a]);
                    s.bounds[a + 3] = Math.max(s.bounds[a + 3], c[a]);
                }
            }
            s.order = s.bottomUp();
            s.following = new int[n];
            // A position written twice goes back through its latest write first (bottomUp).
            for (int i = 0; i < n; i++) s.following[i] = s.pending.put(s.pos[i], i);
            return s;
        }

        /** {@code s} and {@code tag}: what the position held before; {@code now}: the state id the write left there. */
        void add(BlockPos p, BlockState s, CompoundTag tag, int now) {
            if (size == pos.length) {
                pos = Arrays.copyOf(pos, size * 2);
                state = Arrays.copyOf(state, size * 2);
            }
            if (expect == null) expect = new int[pos.length];
            else if (expect.length < pos.length) expect = Arrays.copyOf(expect, pos.length);
            pos[size] = p.asLong();
            state[size] = Block.getId(s);
            expect[size] = now;
            if (tag != null) nbt.put(size, tag);
            size++;
        }

        /**
         * The order a revert writes in (#587): lowest position first, and at one height in the reverse of the change's
         * order, so a position written twice goes back to what it held first. Bottom up, a block that needs support (a
         * rail, redstone wire, a torch) finds it already there: placed first, redstone wire checks its support at once
         * and removes itself, which would lose it. A stable counting sort by height: linear in the positions.
         */
        int[] bottomUp() {
            int[] order = new int[size];
            if (size == 0) return order;
            int min = Integer.MAX_VALUE, max = Integer.MIN_VALUE;
            for (int i = 0; i < size; i++) {
                int y = BlockPos.getY(pos[i]);
                min = Math.min(min, y);
                max = Math.max(max, y);
            }
            int[] start = new int[max - min + 2];
            for (int i = 0; i < size; i++) start[BlockPos.getY(pos[i]) - min + 1]++;
            for (int k = 1; k < start.length; k++) start[k] += start[k - 1];
            for (int i = size - 1; i >= 0; i--) order[start[BlockPos.getY(pos[i]) - min]++] = i;
            return order;
        }
    }

    private final ServerLevel level;
    private final String dim;
    //? if >=26.1
    /*private BlockState lastOld;*/
    private final Areas areas;
    private final int[] bounds;
    /** Build uses a plan; a revert uses the snapshot it restores ({@link Snapshot#bottomUp}). Both are released when the job ends. */
    private BuildPlan<Cell> plan;
    private Snapshot restore;
    private final long total;
    private final BuildPlan.Placement<Cell> cursor = new BuildPlan.Placement<>();
    private Areas.Lease lease;
    private ChunkWait wait = new ChunkWait();
    private long placed, unchanged, kept, done, conflicts;
    /** The journal change this job reverts (0: none). */
    private long revertOf;
    /** Where a revert met what someone changed since. */
    private it.unimi.dsi.fastutil.longs.LongOpenHashSet conflictAt;
    /**
     * A piece of a revert that must wait for the piece reverting later writes ({@link #after}): pieces are undone in
     * the reverse order they were made (a block next to a piece edge may rewrite itself when its neighbour changes),
     * each bottom up ({@link Snapshot#bottomUp}).
     */
    private BuildJob after;
    /** The piece that runs after this one ({@link #after}), and the first of them all. */
    private BuildJob next, first = this;

    /** Start only after {@code job} has finished, and fail if it did not complete (revert pieces in order). */
    public void after(BuildJob job) {
        this.after = job;
        this.first = job.first;
        job.next = this;
    }
    /** The snapshot index being written now, and how far the revert's write order has come ({@link Snapshot#bottomUp}). */
    private int restoreAt, step;
    private static final int NONE = -1, BACK = -2;
    /**
     * What each place of this piece did not hear ({@link #holdsBack}): a bit per side its shape follows, and {@link #NEIGHBOUR}.
     * By section, then by the place in it: one map of two million places takes 0.4 s to grow once, in one tick.
     */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<it.unimi.dsi.fastutil.shorts.Short2ByteLinkedOpenHashMap> missed =
            new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<>();
    private static final int NEIGHBOUR = 1 << 6, EVERYTHING = (1 << 7) - 1;
    /** Every place is written: the last piece tells them all what they missed ({@link #settle}). */
    private boolean settling;
    /** Every place of the plan or the revert is written. */
    private boolean written;
    /** The operation of the plan that lays a template now, whose places are held ({@link #holdsBack}); {@link #NONE}: none. */
    private int template = NONE;
    /** The plan's next position is in the cursor already: it belongs to the operation after a template, which settles first. */
    private boolean ahead;
    /** Positions whose block was broken during this revert before their own write ({@link #dropsNothing}); null: none. */
    private it.unimi.dsi.fastutil.longs.LongOpenHashSet popped;

    private BuildJob(String kind, ServerLevel level, Areas areas, int[] bounds,
                     BuildPlan<Cell> plan, Snapshot restore) {
        super(kind);
        this.level = level;
        this.dim = Mc.id(level.dimension()).toString();
        this.areas = areas;
        this.bounds = bounds;
        this.plan = plan;
        this.restore = restore;
        this.total = plan != null ? plan.size() : restore.size;
    }

    /** The structure templates this build saves, and the file work once every position is read. */
    private java.util.Collection<TemplateSave> saves = java.util.List.of();
    private java.util.concurrent.CompletableFuture<Void> saving;
    /** Entities the templates it lays down hold, and blocks written without the data their template has: neither is written. */
    private int entitiesLeft, dataLeft;

    /**
     * Build from a plan; acquire chunks immediately (no lease capacity is a call error). {@code saves}: the templates its
     * {@code save} operations read into; {@code entitiesLeft}: entities in the templates it lays down.
     */
    public static BuildJob build(ServerLevel level, Areas areas, BuildPlan<Cell> plan, java.util.Collection<TemplateSave> saves, int entitiesLeft) throws RpcException {
        BuildJob job = new BuildJob("build", level, areas, plan.bounds(), plan, null);
        job.saves = saves;
        job.entitiesLeft = entitiesLeft;
        job.lease(areas);
        return job;
    }

    /**
     * Revert a journal change in {@code level} (plan 4.9; the one undo, E3.1): positions bottom up ({@link Snapshot#bottomUp}); each
     * goes back to its earlier state only while it still holds the block the change put there (any state of it: wire
     * power, a door opened), and a container only while it holds what the change's write left in it
     * ({@code contents}, the journal's record by position; null: none), otherwise it is a conflict and left.
     */
    public static BuildJob revert(ServerLevel level, Areas areas, long change, Snapshot s) throws RpcException {
        BuildJob job = new BuildJob("revert", level, areas, s.bounds, null, s);
        job.revertOf = change;
        job.lease(areas);
        return job;
    }

    private boolean strict;
    private it.unimi.dsi.fastutil.longs.LongOpenHashSet boxesBack;

    /**
     * A container goes back only while it holds exactly what the change left in it: one that was emptied or taken away is a
     * conflict too, and so is any that holds something where the change left none. For a rollback and its undo ({@code
     * audit/HistoryUndo}), where the same items could otherwise be put in a second time.
     */
    public BuildJob strict() {
        strict = true;
        boxesBack = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        return this;
    }

    /** With {@link #strict}: the containers that held what the change left in them, and were put back. Once it ended. */
    public it.unimi.dsi.fastutil.longs.LongSet boxesBack() {
        return boxesBack;
    }

    /** The positions left as they are, since they changed. Once it ended. */
    public it.unimi.dsi.fastutil.longs.LongSet conflicts() {
        return conflictAt == null ? it.unimi.dsi.fastutil.longs.LongSets.EMPTY_SET : conflictAt;
    }

    /** With {@link #strict}: whether the step here would put items into a container. */
    private boolean fills(BlockPos pos) {
        CompoundTag tag = strict ? restore.nbt.get(restoreAt) : null;
        return tag != null && BlockEntity.loadStatic(pos, Block.stateById(restore.state[restoreAt]), tag, level.registryAccess())
                instanceof net.minecraft.world.Container box && Fingerprints.contents(level.registryAccess(), box) != 0;
    }

    private void lease(Areas areas) throws RpcException {
        lease = areas.acquire(level, kind(), bounds[0], bounds[2], bounds[3], bounds[5], 0);
    }

    @Override
    protected void submitted() {
        lease.owner(kind() + " #" + id());
    }

    /** Not while it waits for an earlier piece, its chunks or its files. */
    @Override
    protected boolean working() {
        if (after != null && !after.state().finished() || saving != null) return false;
        return state() == State.RUNNING || lease.isReady();
    }

    @Override
    protected void step(Budget budget) {
        if (after != null) {
            if (!after.state().finished()) return;
            if (after.state() != State.DONE) {
                fail("An earlier piece of this revert (job #" + after.id() + ") did not complete: " + after.state().name().toLowerCase(java.util.Locale.ROOT));
                return;
            }
            after = null;
            wait = new ChunkWait();
        }
        if (state() == State.WAITING) {
            if (!lease.isReady()) {
                String refusal = lease.refusal();
                if (refusal != null) {
                    fail(refusal);
                } else if (wait.over()) {
                    fail("Chunks did not load within " + ChunkWait.TICKS + " ticks: " + lease.ready() + " of " + lease.chunks() + " ready");
                }
                return;
            }
            running();
        }
        if (saving == null) slices(budget);
        else if (saving.isDone()) saved();
    }

    /** Every position is read: the files are written off the server thread, the job waiting for them. */
    private void save() {
        java.util.Collection<TemplateSave> files = saves;
        var templates = Mc.templates(level.getServer());
        saving = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                for (TemplateSave s : files) s.write();
            } catch (java.io.IOException e) {
                throw new java.util.concurrent.CompletionException(e);
            } finally {
                // Here, not in the job, which a cancel may have ended: vanilla remembers that a name had no template, and
                // must look again.
                for (TemplateSave s : files) {
                    s.clear();
                    templates.remove(s.id);
                }
            }
        }, Mc.ioPool());
    }

    private void saved() {
        try {
            saving.join();
            finish();
        } catch (java.util.concurrent.CompletionException e) {
            fail("The place was not saved: " + e.getCause());
        }
    }

    /**
     * The build or revert writing now, for {@link #holdsBack}; null outside a portion. Server thread only, and set for no
     * longer than one portion: a plain field, since every neighbour update of the game reads it.
     */
    private static BuildJob writing;

    private void slices(Budget budget) {
        do {
            if (!settling) {
                writing = this;
                try {
                    ua.zentix.almighty.audit.CommandRecord.writing(this::dropsNothing, () -> writeSlices(budget));
                } finally {
                    writing = null;
                }
            }
            // At once, as part of the last write: whoever sees a small undo's blocks back finds the undo ended too.
            if (settling) settle(budget);
        } while (budget.left() && state() == State.RUNNING && saving == null);
    }

    /**
     * Whether the block at {@code pos} does not hear now that something beside it changed ({@code mixin/NeighborUpdaterMixin}):
     * the running revert writes there. Between its first write and its last a revert's places stand as they stood at no
     * time, some back and some not yet. One still to be written (#817) would pop off the floor that went first, fall or
     * flow, and whoever logs the world would record that as something that happened there; its own write ends it as
     * recorded anyway. One already back (#859) would come off because what holds it comes later: a vine beside its wall, a
     * rail on the slope beside it. It hears what it missed once every place is back ({@link #settle}), as does one the
     * revert leaves as it is ({@link #conflict}). A template's places are held the same way until
     * it is laid, and then hear before the build's next operation. A revert cut off between its writes leaves both
     * standing, and the next one goes on from there.
     *
     * <p>{@code side}: where the changed block is, for a shape update; null for a neighbour change. One hash lookup per
     * piece whose box holds the place, and one look at the block, for an update a revert causes; one field read for any
     * other update of the game.
     */
    public static boolean holdsBack(net.minecraft.world.level.LevelAccessor at, BlockPos pos, net.minecraft.core.Direction side) {
        BuildJob job = writing;
        if (job == null || !(at instanceof ServerLevel level)) return false;
        BuildJob wrote = null;
        BlockState now = null;
        if (job.plan != null) {
            if (job.template == NONE || level != job.level || !job.plan.covers(job.template, pos.getX(), pos.getY(), pos.getZ())) return false;
            wrote = job;
            now = level.getBlockState(pos);
        } else {
            // First the pieces that are done, which put the place back; then this one and those still to come, which write it yet.
            for (BuildJob piece = job.first; piece != null; piece = piece.next) {
                int i = piece.nextWrite(level, pos);
                if (i == NONE) continue;
                if (now == null) now = level.getBlockState(pos);
                if (i >= 0) {
                    if (holds(now, piece.restore.expect[i])) return true;
                    break;
                }
                if (wrote == null && holds(now, piece.restore.state[BACK - i])) wrote = piece;
            }
        }
        if (wrote == null) return false;
        if (!now.isAir()) wrote.miss(pos, side == null ? NEIGHBOUR : 1 << side.ordinal());
        return true;
    }

    private void miss(BlockPos pos, int what) {
        var places = missed.computeIfAbsent(net.minecraft.core.SectionPos.asLong(pos), k -> new it.unimi.dsi.fastutil.shorts.Short2ByteLinkedOpenHashMap());
        short at = net.minecraft.core.SectionPos.sectionRelativePos(pos);
        places.put(at, (byte) (places.get(at) | what));
    }

    /** The piece of this revert, this one or a later one, that has still to write {@code pos}, where the change's block still stands; null: none. */
    private BuildJob due(ServerLevel at, BlockPos pos) {
        for (BuildJob job = this; job != null; job = job.next) {
            int i = job.nextWrite(at, pos);
            if (i >= 0) return holds(at.getBlockState(pos), job.restore.expect[i]) ? job : null;
        }
        return null;
    }

    /** What {@link Snapshot#pending} says of {@code pos}; {@link #NONE}: this piece does not write there. */
    private int nextWrite(ServerLevel at, BlockPos pos) {
        int x = pos.getX(), z = pos.getZ();
        return at != level || restore == null || x < bounds[0] || x > bounds[3] || z < bounds[2] || z > bounds[5] ? NONE : restore.pending.get(pos.asLong());
    }

    /** Every place of the whole revert, or of the template just laid, hears what it missed, in portions; the build goes on then, or the job ends. */
    private void settle(Budget budget) {
        do {
            for (int k = 0; k < UNIT; k++) {
                BuildJob piece = first;
                while (piece != null && piece.missed.isEmpty()) piece = piece.next;
                if (piece == null) {
                    settling = false;
                    template = NONE;
                    if (!written) return;
                    if (saves.isEmpty()) finish();
                    else save();
                    return;
                }
                piece.hearNext();
            }
        } while (budget.left());
    }

    private void hearNext() {
        long section = missed.firstLongKey();
        var places = missed.get(section);
        // Its own position: a block may keep the one it is given (a piston's block event).
        BlockPos pos = net.minecraft.core.SectionPos.of(section).relativeToBlockPos(places.firstShortKey());
        int what = places.removeFirstByte();
        if (places.isEmpty()) missed.removeFirst();
        hear(pos, what);
    }

    private void hear(BlockPos pos, int what) {
        if (level.getBlockState(pos).isAir()) return;
        for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
            if ((what & 1 << side.ordinal()) == 0) continue;
            BlockPos beside = pos.relative(side);
            Mc.shapeUpdate(level, side, pos, level.getBlockState(beside), beside, FLAGS & ~Block.UPDATE_SUPPRESS_DROPS);
        }
        // Of no block in particular: a door takes no notice of a change of its own kind.
        if ((what & NEIGHBOUR) != 0) Mc.neighborChanged(level, pos, net.minecraft.world.level.block.Blocks.AIR);
    }

    /**
     * Whether this revert writes {@code pos} again after the write here: the change wrote it more than once, and what
     * stands there until then stood between two of its writes. Nobody hears of that (the first half of a door already back
     * would break beside the air the change once made of the other): only the last write speaks.
     */
    private boolean between(BlockPos pos) {
        for (BuildJob job = this; job != null; job = job.next) if (job.nextWrite(level, pos) >= 0) return true;
        return false;
    }

    /**
     * Whether a block broken at {@code pos} by this revert's writes drops nothing (#587): its own write ends it as it was
     * before the change anyway, and takes the air it left as the change's block ({@link #popped}). Neighbour updates do
     * not get there ({@link #holdsBack}); a block that breaks another itself does (a piston's head its base).
     */
    private boolean dropsNothing(ServerLevel at, BlockPos pos) {
        BuildJob job = due(at, pos);
        if (job == null) return false;
        if (job.popped == null) job.popped = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        job.popped.add(pos.asLong());
        return true;
    }

    private void writeSlices(Budget budget) {
        long[] updated = new long[UNIT];
        //? if >=26.1
        /*BlockState[] before = new BlockState[UNIT];*/
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        do {
            // A portion is UNIT positions, including unchanged ones (air over air, keep); otherwise an empty box would run in one portion.
            int n = 0;
            boolean more = true;
            // Lead's N9: a block this change recorded and a knock-on update breaks drops nothing (mixin/BlockMixin).
            for (int k = 0; k < UNIT && (more = advance(pos)); k++) {
                if (plan != null) {
                    if (template != NONE && plan.operation() != template) {
                        ahead = true;
                        settling = true;
                        break;
                    }
                    if (cursor.block.state() != null) template = plan.operation();
                }
                // Its own position: a block may keep the one it is given (a piston's block event).
                if (put(pos.immutable())) {
                    //? if >=26.1
                    /*before[n] = lastOld;*/
                    updated[n++] = pos.asLong();
                }
            }
            for (int i = 0; i < n; i++) {
                pos.set(updated[i]);
                //? if >=26.1 {
                /*level.updateNeighboursOnBlockSet(pos, before[i]);
                *///?} else {
                level.blockUpdated(pos, level.getBlockState(pos).getBlock());
                //?}
            }
            if (!more) {
                endWrites();
                return;
            }
            if (settling) return;
        } while (budget.left());
    }

    /** A piece that others follow is done; the last one has every place told what it missed. */
    private void endWrites() {
        written = true;
        if (next == null) settling = true;
        else finish();
    }

    /** Next position in {@code pos}; false means done. */
    private boolean advance(BlockPos.MutableBlockPos pos) {
        if (plan != null) {
            if (!ahead && !plan.next(cursor)) return false;
            ahead = false;
            pos.set(cursor.x, cursor.y, cursor.z);
            return true;
        }
        if (step == restore.order.length) return false;
        restoreAt = restore.order[step++];
        pos.set(restore.pos[restoreAt]);
        restore.pending.put(restore.pos[restoreAt], restore.following[restoreAt] < 0 ? BACK - restoreAt : restore.following[restoreAt]);
        return true;
    }

    /** Place a position; true means its neighbors need an update: the block changed, and this is its last write. */
    private boolean put(BlockPos pos) {
        done++;
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
            throw new IllegalStateException("chunk " + (pos.getX() >> 4) + ", " + (pos.getZ() >> 4) + " unloaded during the build");
        }
        BlockState old = level.getBlockState(pos);
        //? if >=26.1
        /*lastOld = old;*/
        if (plan != null && cursor.keep && !old.isAir()) {
            kept++;
            return false;
        }
        // Conflict-aware (journal revert): a position someone changed since is reported and left, before anything
        // about it (its container) is touched.
        // A job's undo too (plan 4.9, critique S3): a player's block built there since stays, and so do its contents.
        // Initialize the fresh chunk's pending block entity so its data does not survive under the new block.
        BlockEntity be = level.getBlockEntity(pos);
        if (strict) {
            int left = restore.contents.containsKey(restoreAt) ? restore.contents.get(restoreAt) : 0;
            if (left != (be instanceof net.minecraft.world.Container box ? Fingerprints.contents(level.registryAccess(), box) : 0)) {
                conflict(pos);
                return false;
            }
        }
        // Any state of the same block passes (wire power, a door opened), except where the state carries what a player
        // put in a block entity that is no container (a lectern's book, has_book): only the exact state passes there,
        // or the clear below would destroy it.
        // A block that was broken during this revert (dropsNothing) left air where the change's block stood: that is still
        // the change's block, so a player's block from before the change comes back (review of #600).
        boolean poppedHere = plan == null && old.isAir() && popped != null && popped.contains(pos.asLong());
        if (plan == null && restore.expect != null && !poppedHere && (!holds(old, restore.expect[restoreAt])
                || be instanceof Clearable && !(be instanceof net.minecraft.world.Container) && Block.getId(old) != restore.expect[restoreAt])) {
            // Already as it was before (the world lost the write in a crash, or someone restored it): nothing to do.
            // An empty container in place of a full one is not that: somebody put it there.
            if (Block.getId(old) == restore.state[restoreAt] && !fills(pos)) unchanged++;
            else conflict(pos);
            return false;
        }
        // An undo never empties a container someone filled since (a player's items in a chest the build placed): a
        // conflict, left as it is, unless the undo puts the same block back (its contents then are the snapshot's).
        if (plan == null && be instanceof net.minecraft.world.Container box && Block.stateById(restore.state[restoreAt]).getBlock() != old.getBlock()) {
            int inIt = Fingerprints.contents(level.registryAccess(), box);
            if (inIt != 0 && !(restore.contents.containsKey(restoreAt) && restore.contents.get(restoreAt) == inIt)) {
                conflict(pos);
                return false;
            }
        }
        Cell cell = plan != null ? cursor.block : null;
        if (cell != null && cell.save() != null) {
            cell.save().read(level, pos, old, be);
            return false;
        }
        // A template writes only what differs. Where its data is withheld, a block that still stands is left as it is, in any
        // state (a lit furnace): writing it would empty it, with nothing to put back.
        if (cell != null && cell.state() != null && (cell.dataLeft() ? old.is(cell.state().getBlock()) : old == cell.state()
                && (cell.data() == null || be != null && cell.data().equals(TemplateSave.data(be, level.registryAccess()))))) {
            unchanged++;
            return false;
        }
        CompoundTag oldTag = be != null ? be.saveWithFullMetadata(level.registryAccess()) : null;
        if (strict && be instanceof net.minecraft.world.Container) boxesBack.add(pos.asLong());
        if (be instanceof Clearable container) container.clearContent();
        // Clearing leaves the loot of a chest nobody opened to be rolled, which would spill as it is replaced.
        if (be instanceof net.minecraft.world.RandomizableContainer unopened) unopened.setLootTable(null);
        boolean changed;
        int flags = FLAGS;
        boolean between = plan == null && between(pos);
        // A template's blocks are as they were saved: none of them reshapes another that is already back.
        if (between || cell != null && cell.state() != null) flags |= Block.UPDATE_KNOWN_SHAPE;
        if (plan != null && cell.state() == null) {
            changed = cell.block().place(level, pos, flags);
            //? if <26.1 {
            // Vanilla hands the data only to a block whose state changed (26.x: always): the same chest, emptied above,
            // would stay empty, the same sign keep its old text.
            if (!changed && cell.data() != null && level.getBlockEntity(pos) instanceof BlockEntity same) {
                Mc.loadBlockEntity(same, cell.data(), level.registryAccess());
                same.setChanged();
                level.sendBlockUpdated(pos, old, old, Block.UPDATE_CLIENTS);
                changed = true;
            }
            //?}
            record(pos, old, oldTag);
        } else {
            BlockState target = plan == null ? Block.stateById(restore.state[restoreAt]) : cell.state();
            changed = level.setBlock(pos, target, flags);
            // Recorded before its entity is put back: that replacement is then this write's, not an edit of its own.
            record(pos, old, oldTag);
            CompoundTag tag = plan == null ? restore.nbt.get(restoreAt) : cell.data();
            BlockEntity restored = tag != null ? level.getBlockEntity(pos) : null;
            if (restored != null) {
                // Replaced, not loaded into the live entity: loading merges, so a name or item added since would stay (E3.3).
                if (!Mc.replaceBlockEntity(level, pos, tag)) {
                    Mc.loadBlockEntity(restored, tag, level.registryAccess());
                    restored.setChanged();
                    level.sendBlockUpdated(pos, target, target, Block.UPDATE_CLIENTS);
                }
                changed = true;
            }
            if (cell != null && cell.dataLeft()) dataLeft++;
            if (cell != null && changed) shapeAround(pos, target);
        }
        if (changed || oldTag != null) {
            // What this write left in a container (an undo of it brought a chest back full, an owner's chest with
            // items): undoing it later is not "someone filled it since".
            // Recorded in the journal (record type 8), the one undo's container rule (E3.1).
            ua.zentix.almighty.audit.Journal.Change jc = ua.zentix.almighty.audit.Journal.current();
            if (jc != null && (be != null || level.getBlockState(pos).hasBlockEntity())) {
                jc.left(dim, pos, level.getBlockEntity(pos) instanceof net.minecraft.world.Container left ? Fingerprints.contents(level.registryAccess(), left) : 0);
            }
            placed++;
        } else {
            unchanged++;
        }
        return changed && !between;
    }

    /**
     * The blocks beside a template take their shape from the one just written, as beside any placed block; one that breaks
     * drops its item, since no undo of this build puts it back (vanilla clears the flag the same way for its own updates).
     */
    private void shapeAround(BlockPos pos, BlockState state) {
        for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
            BlockPos beside = pos.relative(d);
            if (!plan.covers(beside.getX(), beside.getY(), beside.getZ())) Mc.shapeUpdate(level, d.getOpposite(), beside, state, pos, FLAGS & ~Block.UPDATE_SUPPRESS_DROPS);
        }
    }

    /**
     * The journal's record of this write, made by the job itself (not by a hook on the chunk): the state before, the
     * state it left and the block entity data from before its clear, so an undo brings a chest back full. Neighbours a
     * placement changes through shape updates are not recorded: a door's other half is in the plan anyway, and any state
     * of the same block passes the conflict check.
     */
    private void record(BlockPos pos, BlockState old, CompoundTag oldTag) {
        Journal.Change jc = Journal.current();
        if (jc == null) return;
        BlockState now = level.getBlockState(pos);
        if (now != old || oldTag != null) jc.record(dim, pos, old, now, oldTag);
    }

    /** Left as it is. Where that is still the change's block (a chest somebody filled), it hears later what {@link #holdsBack} kept from it. */
    private void conflict(BlockPos pos) {
        if (holds(level.getBlockState(pos), restore.expect[restoreAt])) miss(pos, EVERYTHING);
        conflicts++;
        if (conflictAt == null) conflictAt = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        conflictAt.add(pos.asLong());
    }

    /** Whether this revert left {@code pos} as it is, because someone changed it since. */
    public boolean conflicted(BlockPos pos) {
        return conflictAt != null && conflictAt.contains(pos.asLong());
    }

    /** Whether {@code now} is still the block a write left (any state of it). */
    private static boolean holds(BlockState now, int expected) {
        return now.getBlock() == Block.stateById(expected).getBlock();
    }

    /**
     * A revert's piece that is done keeps its places and its chunks until no piece after it can still run: what it put
     * back holds still while they write, and hears them at the end ({@link #settle}).
     */
    @Override
    protected void release() {
        if (state() != State.DONE) free();
        for (BuildJob job = first; job != null; job = job.next) if (!job.state().finished()) return;
        for (BuildJob job = first, then; job != null; job = then) {
            then = job.next;
            job.free();
            job.next = null;
        }
    }

    private void free() {
        if (lease != null) lease.release();
        for (TemplateSave s : saves) {
            if (state() != State.DONE) s.dropped = true;
            // While the files are being written, that work lets go of it.
            if (saving == null) s.clear();
        }
        // Undo lives in the journal (E3.1): nothing of a finished job is kept for it.
        plan = null;
        restore = null;
        popped = null;
        missed.clear();
        missed.trim();
    }

    @Override
    public double progress() {
        return total <= 0 ? (state().finished() ? 1 : 0) : Math.min(1, (double) done / total);
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("dimension", Dims.id(level));
        JsonArray from = new JsonArray(), to = new JsonArray();
        for (int a = 0; a < 3; a++) {
            from.add(bounds[a]);
            to.add(bounds[a + 3]);
        }
        out.add("from", from);
        out.add("to", to);
        out.addProperty("total", total);
        out.addProperty("done", done);
        out.addProperty("changed", placed);
        if (unchanged > 0) out.addProperty("unchanged", unchanged);
        if (kept > 0) out.addProperty("kept", kept);
        if (revertOf != 0) out.addProperty("revert_of_change", revertOf);
        if (conflicts > 0) out.addProperty("conflicts", conflicts);
        if (entitiesLeft > 0) out.addProperty("entities_left_out", entitiesLeft);
        if (dataLeft > 0) out.addProperty("data_left_out", dataLeft);
        // What is on disk, also when a later one failed: its name is taken.
        JsonArray saved = new JsonArray();
        for (TemplateSave s : saves) if (s.written()) saved.add(s.describe());
        if (!saved.isEmpty()) out.add("saved", saved);
        if (state() == State.WAITING && lease != null && !lease.released()) {
            out.addProperty("chunks_ready", lease.ready());
            out.addProperty("chunks", lease.chunks());
        }
        if (state().finished()) {
            if (revertOf == 0) out.addProperty("undo", placed > 0 && changeId() != 0 ? "undo {change: " + changeId() + "}" : "nothing to undo");
        }
    }
}
