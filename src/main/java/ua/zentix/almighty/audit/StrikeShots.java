package ua.zentix.almighty.audit;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Strike snapshots (feedback F8b): a mod's strike that breaks blocks without a vanilla {@code Explosion} is still
 * undoable. Measured with Incoming 3.14.3 on 30.11.2026: of 136 906 positions a 1 kt ground burst changed within 256
 * blocks, 4 100 went through {@code LevelChunk.setBlockState} (the journal's write hook); its ruins write chunk
 * sections directly, and it also puts new section objects in place of old ones, which no write hook can see.
 *
 * <p>Not only strikes (E3.10): any command whose effect-table entry names a {@code reach} opens a snapshot here
 * ({@code GmServer.strikes}), whatever its kind; only an explosive one also opens the explosion window.
 *
 * <p>So a strike window ({@link Journal#strike}) copies the block sections of its box when it opens (vanilla's own
 * {@code PalettedContainer.copy}; a section of air alone is not copied, as only fire there could count) with the data
 * of their block entities, and copies a chunk that loads during the window through the loader's chunk-load event,
 * before anything can write to it (a mod loads its strike's target and strikes it in the same tick). When the window
 * closes, or before the change is undone, each copy is compared with the section at the same place now: every
 * position where something was destroyed or replaced (the old state was not air) or fire appeared becomes a write of
 * the change, old state to current, with the old block entity data, as the write hook records it. The undo that
 * follows is the journal's usual conflict-aware revert. Positions the change already recorded through the hook (a
 * blast inside the call or the window) are skipped. The comparison runs in slices at tick end; an undo waits for it.
 *
 * <p>Trade-off, stated in the guide: within the window's box and time, a player's own breaking counts with the strike
 * (placing on air never does); an undo of the strike puts such a block back. Bounded: {@link #MAX_SECTIONS} copies
 * over all windows, {@link #MAX_TAGS} block entities per snapshot. Server thread only.
 */
public final class StrikeShots {
    private static final Logger LOG = LogUtils.getLogger();
    /** Sections copied at most over all open snapshots (2-8 KB each on real terrain; uniform ones are tiny). */
    static final int MAX_SECTIONS = 32_768;
    /** Block entities saved at most over all open snapshots. */
    static final int MAX_TAGS = 8_192;
    private int tagCount;
    /** Diff time per tick (an undo waits for its change's diff to finish). */
    static final long DIFF_NANOS_PER_TICK = 2_000_000;

    /** A copied section; {@code states} null: air alone then (only fire there can count); done once compared. */
    private static final class Sec {
        final int cx, cz, index;
        PalettedContainer<BlockState> states;
        boolean done;

        Sec(int cx, int cz, int index, PalettedContainer<BlockState> states) {
            this.cx = cx;
            this.cz = cz;
            this.index = index;
            this.states = states;
        }
    }

    private static final class Shot {
        final long id;
        final ServerLevel level;
        final String dim;
        final long until;
        /** Chunk boxes {min x, min z, max x, max z}: chunks loading there during the window are copied as they load. */
        final List<int[]> boxes = new ArrayList<>();
        final List<Sec> secs = new ArrayList<>();
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet chunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        final Map<Long, CompoundTag> tags = new HashMap<>();
        /** Set when the diff starts: what the change recorded itself (skipped). */
        it.unimi.dsi.fastutil.longs.LongOpenHashSet own;
        int next, recorded, viaHook, skipped, copies, waited;
        long nanos, t0;
        /** Chunks loaded again for the comparison before an undo (a mod ruined them on disk while unloaded). */
        ua.zentix.almighty.world.Areas.Lease lease;

        Shot(long id, ServerLevel level, String dim, long until) {
            this.id = id;
            this.level = level;
            this.dim = dim;
            this.until = until;
        }
    }

    private final Journal journal;
    private final ua.zentix.almighty.world.Areas areas;
    private final List<Shot> shots = new ArrayList<>();
    private int sections;
    private long ticks;
    private boolean warned;

    /** Measurement only (system property {@code almighty.strike.measure}): positions the write hook saw. */
    public static final boolean MEASURE = Boolean.getBoolean("almighty.strike.measure");
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet HOOKED = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** Ticks an undo waits for the struck chunks to load again (then compares what is loaded). */
    static final int LOAD_WAIT_TICKS = 600;

    public StrikeShots(Journal journal, ua.zentix.almighty.world.Areas areas) {
        this.journal = journal;
        this.areas = areas;
    }

    /** Measurement: a write through {@code LevelChunk.setBlockState} (any source). */
    public static synchronized void hooked(BlockPos pos) {
        if (HOOKED.size() < 4_000_000) HOOKED.add(pos.asLong());
    }

    private static synchronized boolean hookedAt(long key) {
        return HOOKED.contains(key);
    }

    /** Copies the loaded chunks within {@code reach} of {@code (x, z)} for change {@code id} (once per chunk). */
    public void take(long id, ServerLevel level, int x, int z, int reach) {
        long t0 = System.nanoTime();
        Shot shot = null;
        for (Shot s : shots) if (s.id == id && s.level == level) shot = s;
        if (shot == null) {
            shot = new Shot(id, level, Mc.id(level.dimension()).toString(), ticks + Journal.STRIKE_TICKS);
            shots.add(shot);
            journal.trackPositions(id);
        }
        int[] box = {(x - reach) >> 4, (z - reach) >> 4, (x + reach) >> 4, (z + reach) >> 4};
        shot.boxes.add(box);
        int before = shot.copies;
        for (int cx = box[0]; cx <= box[2]; cx++) {
            for (int cz = box[1]; cz <= box[3]; cz++) {
                if (shot.chunks.contains(Mc.chunkKey(cx, cz))) continue;
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk != null && !copyChunk(shot, chunk, cx, cz)) break;
            }
        }
        LOG.info("Almighty strike: change {}: copied {} sections within {} blocks of {} {} in {} ms", id, shot.copies - before, reach, x, z,
                String.format(java.util.Locale.ROOT, "%.2f", (System.nanoTime() - t0) / 1e6));
    }

    /** One chunk's sections (air-only ones as a mark) and block entity data; false when the limit is reached. */
    private boolean copyChunk(Shot shot, LevelChunk chunk, int cx, int cz) {
        LevelChunkSection[] arr = chunk.getSections();
        int nonAir = 0;
        for (LevelChunkSection sec : arr) if (!sec.hasOnlyAir()) nonAir++;
        if (sections + nonAir > MAX_SECTIONS) {
            if (!warned) LOG.warn("Almighty strike: snapshot limit reached ({} sections); beyond it strikes are recorded only through explosions", MAX_SECTIONS);
            warned = true;
            return false;
        }
        shot.chunks.add(Mc.chunkKey(cx, cz));
        for (int i = 0; i < arr.length; i++) {
            boolean air = arr[i].hasOnlyAir();
            shot.secs.add(new Sec(cx, cz, i, air ? null : arr[i].getStates().copy()));
            if (!air) shot.copies++;
        }
        sections += nonAir;
        for (Map.Entry<BlockPos, BlockEntity> e : chunk.getBlockEntities().entrySet()) {
            if (tagCount >= MAX_TAGS) break;
            if (shot.tags.put(e.getKey().asLong(), e.getValue().saveWithFullMetadata(shot.level.registryAccess())) == null) tagCount++;
        }
        return true;
    }

    /** The loader's chunk-load event: a chunk in an open window's box is copied before anything writes to it. */
    public void loaded(ServerLevel level, LevelChunk chunk) {
        if (shots.isEmpty() || !level.getServer().isSameThread()) return;
        int cx = Mc.chunkX(chunk.getPos()), cz = Mc.chunkZ(chunk.getPos());
        for (Shot s : shots) {
            if (s.level != level || s.own != null || s.chunks.contains(Mc.chunkKey(cx, cz))) continue;
            for (int[] box : s.boxes) {
                if (cx < box[0] || cx > box[2] || cz < box[1] || cz > box[3]) continue;
                copyChunk(s, chunk, cx, cz);
                break;
            }
        }
    }

    /** Undos waiting for their change's diff, by change id. */
    private final Map<Long, java.util.concurrent.CompletableFuture<Void>> finishing = new HashMap<>();

    /** Tick end: snapshots whose window ended are compared and recorded, a slice of sections per tick. */
    public void tick() {
        ticks++;
        if (shots.isEmpty()) return;
        for (Shot s : new ArrayList<>(shots)) if (s.until < ticks && s.own == null) start(s.id);
        long deadline = System.nanoTime() + DIFF_NANOS_PER_TICK;
        if (!drainPending(deadline)) return;
        for (Iterator<Shot> it = shots.iterator(); it.hasNext(); ) {
            Shot s = it.next();
            if (s.own == null) continue;
            // Before an undo, chunks a mod ruined while unloaded load again first (as a build's chunks do).
            if (s.lease != null && !s.lease.isReady() && s.lease.refused() == 0 && s.waited++ < LOAD_WAIT_TICKS) continue;
            if (!diff(s, deadline)) return;
            it.remove();
            done(s);
            finished(s.id);
        }
    }

    /** Whether change {@code id} has an open snapshot. */
    public boolean open(long id) {
        for (Shot s : shots) if (s.id == id) return true;
        return false;
    }

    /**
     * Starts comparing change {@code id}'s snapshots now (before its undo), in slices at tick end; the future completes
     * when every difference is recorded (at once when there is no snapshot). Server thread.
     */
    public java.util.concurrent.CompletableFuture<Void> finish(long id) {
        if (!open(id)) return java.util.concurrent.CompletableFuture.completedFuture(null);
        start(id);
        for (Shot s : shots) if (s.id == id && s.lease == null) lease(s);
        return finishing.computeIfAbsent(id, k -> new java.util.concurrent.CompletableFuture<>());
    }

    private void finished(long id) {
        if (open(id)) return;
        var f = finishing.remove(id);
        if (f != null) f.complete(null);
    }

    /** Compares change {@code id}'s snapshots with the world now and records the differences, whole (in-process undos). */
    public void close(long id) {
        drainPending(Long.MAX_VALUE);
        start(id);
        for (Iterator<Shot> it = shots.iterator(); it.hasNext(); ) {
            Shot s = it.next();
            if (s.id != id) continue;
            diff(s, Long.MAX_VALUE);
            it.remove();
            done(s);
        }
        finished(id);
    }

    /** The diff starts: what the change recorded itself is skipped. */
    private void start(long id) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet own = null;
        for (Shot s : shots) {
            if (s.id != id || s.own != null) continue;
            if (own == null) own = journal.takeTracked(id);
            s.own = own;
            s.t0 = System.nanoTime();
        }
    }

    /** Leases the box of the copied chunks not compared yet and not loaded now (region tickets, never a sync load). */
    private void lease(Shot s) {
        if (areas == null) return;
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (Sec sec : s.secs) {
            if (sec.done || s.level.getChunkSource().getChunkNow(sec.cx, sec.cz) != null) continue;
            minX = Math.min(minX, sec.cx);
            minZ = Math.min(minZ, sec.cz);
            maxX = Math.max(maxX, sec.cx);
            maxZ = Math.max(maxZ, sec.cz);
        }
        if (minX == Integer.MAX_VALUE) return;
        try {
            s.lease = areas.acquire(s.level, "strike " + s.id, minX << 4, minZ << 4, (maxX << 4) + 15, (maxZ << 4) + 15, LOAD_WAIT_TICKS + 200);
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            LOG.warn("Almighty strike: change {}: unloaded struck chunks cannot be loaded for the undo ({}); only loaded ones are compared", s.id, e.getMessage());
        }
    }

    private void done(Shot s) {
        if (s.lease != null) s.lease.release();
        sections -= s.copies;
        tagCount -= s.tags.size();
        LOG.info("Almighty strike: change {}: {} positions recorded from {} copied sections{}, {} already recorded; diff {} ms over {} ms",
                s.id, s.recorded, s.copies, MEASURE ? " (" + s.viaHook + " of them written through LevelChunk.setBlockState)" : "",
                s.skipped, String.format(java.util.Locale.ROOT, "%.1f", s.nanos / 1e6),
                String.format(java.util.Locale.ROOT, "%.0f", (System.nanoTime() - s.t0) / 1e6));
        if (shots.isEmpty()) {
            synchronized (StrikeShots.class) {
                HOOKED.clear();
            }
            journal.clearRecordedByAny();
            broken.clear();
            used.clear();
        }
    }

    /** Diffs sections of {@code s} until {@code deadline}; true when every section is done. */
    private boolean diff(Shot s, long deadline) {
        long t0 = System.nanoTime();
        try {
            Journal.Change c = journal.extend(s.id);
            if (c == null) {
                s.next = s.secs.size();
                return true;
            }
            while (s.next < s.secs.size()) {
                if (System.nanoTime() > deadline) return false;
                Sec sec = s.secs.get(s.next++);
                if (sec.done) continue;
                LevelChunk chunk = s.level.getChunkSource().getChunkNow(sec.cx, sec.cz);
                if (chunk != null) compare(s, sec, chunk, c, s.own);
            }
            return true;
        } finally {
            s.nanos += System.nanoTime() - t0;
        }
    }

    /**
     * One copied section against the section at its place in {@code chunk} now (whichever object holds it: a mod may
     * have put a new one there); differences become the change's writes.
     */
    private void compare(Shot s, Sec sec, LevelChunk chunk, Journal.Change c, it.unimi.dsi.fastutil.longs.LongSet own) {
        sec.done = true;
        compare(s, sec, sec.states, chunk.getSections()[sec.index].getStates(), c, own);
    }

    /** {@code then} against {@code now} (either null: air alone) for the place of {@code sec}. */
    private void compare(Shot s, Sec sec, PalettedContainer<BlockState> then, PalettedContainer<BlockState> now, Journal.Change c,
                         it.unimi.dsi.fastutil.longs.LongSet own) {
        if (then == null && (now == null || !now.maybeHas(st -> st.getBlock() instanceof BaseFireBlock))) return;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        int baseY = s.level.getSectionYFromSectionIndex(sec.index) << 4;
        BlockState air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState before = then == null ? air : then.get(x, y, z);
                    BlockState after = now == null ? air : now.get(x, y, z);
                    // Destroyed or replaced, or set on fire: never a block placed on air (normal play goes on), and never
                    // the same block in another state (a furnace lit, a barrel opened: use, not a strike).
                    if (before.getBlock() == after.getBlock()) continue;
                    if (before.isAir() && !(after.getBlock() instanceof BaseFireBlock)) continue;
                    p.set((sec.cx << 4) + x, baseY + y, (sec.cz << 4) + z);
                    long key = p.asLong();
                    // What a change recorded itself (its own, or another's build in the box) and what a player broke stay theirs.
                    if (own.contains(key) || journal.recordedByAny(key) || broken.contains(key)) {
                        s.skipped++;
                        continue;
                    }
                    if (MEASURE && hookedAt(key)) s.viaHook++;
                    // A container a player used since the copy comes back without the copy's contents: never twice.
                    c.record(s.dim, p.immutable(), before, after, used.contains(key) ? null : s.tags.get(key));
                    s.recorded++;
                }
            }
        }
    }

    /** Positions players broke, and blocks they used, while a snapshot is open (the loaders' player events). */
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet broken = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet used = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    /** A player broke the block at {@code pos}: never the strike's (their drops are theirs). */
    public void playerBroke(BlockPos pos) {
        if (!shots.isEmpty() && broken.size() < 1 << 20) broken.add(pos.asLong());
    }

    /** A player used the block at {@code pos} (a container's contents may have changed since the copy). */
    public void playerUsed(BlockPos pos) {
        if (!shots.isEmpty() && used.size() < 1 << 20) used.add(pos.asLong());
    }

    /**
     * The loader's chunk-unload event: a copied chunk leaving memory during its window is compared now, while its data
     * is still there (everyone left the struck area: its chunks unload before the window closes).
     */
    public void unloading(ServerLevel level, LevelChunk chunk) {
        if (shots.isEmpty() || !level.getServer().isSameThread()) return;
        int cx = Mc.chunkX(chunk.getPos()), cz = Mc.chunkZ(chunk.getPos());
        long key = Mc.chunkKey(cx, cz);
        for (Shot s : shots) {
            if (s.level != level || !s.chunks.contains(key)) continue;
            for (Sec sec : s.secs) {
                if (sec.done || sec.cx != cx || sec.cz != cz) continue;
                // Only a copy now (cheap); the comparison waits for the tick's slices. What the chunk leaves with is the
                // new baseline: it may load again and be struck again in the window.
                LevelChunkSection now = chunk.getSections()[sec.index];
                PalettedContainer<BlockState> left = now.hasOnlyAir() ? null : now.getStates().copy();
                pending.add(new Pending(s, sec, sec.states, left));
                sec.states = left;
            }
        }
    }

    /** A section's comparison taken at unload: its baseline then and what it left with. */
    private record Pending(Shot shot, Sec sec, PalettedContainer<BlockState> then, PalettedContainer<BlockState> left) {}

    private final java.util.ArrayDeque<Pending> pending = new java.util.ArrayDeque<>();

    /** Unload comparisons within {@code deadline}; true when none is left. */
    private boolean drainPending(long deadline) {
        while (!pending.isEmpty()) {
            if (System.nanoTime() > deadline) return false;
            Pending p = pending.poll();
            Shot s = p.shot();
            Journal.Change c = journal.extend(s.id);
            if (c == null) continue;
            long t0 = System.nanoTime();
            compare(s, p.sec(), p.then(), p.left(), c, s.own != null ? s.own : journal.tracked(s.id));
            s.nanos += System.nanoTime() - t0;
        }
        return true;
    }

    /** Server stop: the snapshots are dropped (their windows end with the server). */
    public void stop() {
        shots.clear();
        pending.clear();
        finishing.values().forEach(f -> f.complete(null));
        finishing.clear();
    }
}
