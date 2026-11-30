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
import java.util.concurrent.ConcurrentHashMap;

/**
 * Strike snapshots (feedback F8b): a mod's strike that breaks blocks without a vanilla {@code Explosion} is still
 * undoable. Incoming's nuclear ruins, measured on 30.11.2026, write chunk sections directly: of 14 886 positions a
 * 1 kt ground burst changed within 64 blocks, 3 062 went through {@code LevelChunk.setBlockState} (the journal's write
 * hook), so a hook there alone would miss four in five.
 *
 * <p>So a strike window ({@link Journal#strike}) watches the block sections of its box instead: every section of a
 * loaded chunk there (and of a chunk that loads during the window, through the loader's chunk-load event) is
 * registered, and the first write into a registered section, by any code, copies it first
 * ({@code mixin/LevelChunkSectionMixin}; vanilla's own {@code PalettedContainer.copy}) with the data of its block
 * entities. Memory grows with what the strike touches, not with the box. When the window closes, or before the change
 * is undone, each copied section is compared with the world: every position where something was destroyed or replaced
 * (the old state was not air) or fire appeared becomes a write of the change, old state to current, with the old
 * block entity data, as the write hook records it. The undo that follows is the journal's usual conflict-aware revert.
 * Positions the change already recorded through the hook (a blast inside the call or the window) are skipped.
 *
 * <p>Trade-off, stated in the guide: within the window's box and time, a player's own breaking counts with the strike
 * (placing on air never does); an undo of the strike puts such a block back. Bounded: {@link #MAX_SECTIONS} copies,
 * {@link #MAX_WATCHED} watched sections, {@link #MAX_TAGS} block entities per snapshot. Server thread only, except the
 * mixin's lookup, which any thread may make (worldgen writes to unregistered sections: one map miss).
 */
public final class StrikeShots {
    private static final Logger LOG = LogUtils.getLogger();
    /** Sections copied at most over all open snapshots (about 2-8 KB each). */
    static final int MAX_SECTIONS = 16_384;
    /** Sections watched at most (a reference each). */
    static final int MAX_WATCHED = 262_144;
    /** Block entities saved at most per snapshot. */
    static final int MAX_TAGS = 8_192;
    /** Diff time per tick for windows that ended (an undo's diff runs whole: the undo needs it first). */
    static final long DIFF_NANOS_PER_TICK = 2_000_000;

    private record Watch(StrikeShots owner, Shot shot, LevelChunk chunk, int cx, int cz, int index) {}

    private record Sec(int cx, int cz, int index, PalettedContainer<BlockState> states) {}

    private static final class Shot {
        final long id;
        final ServerLevel level;
        final String dim;
        final long until;
        /** Chunk boxes {min x, min z, max x, max z}: chunks loading there during the window are watched too. */
        final List<int[]> boxes = new ArrayList<>();
        final List<Sec> secs = new ArrayList<>();
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet copied = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        final Map<Long, CompoundTag> tags = new HashMap<>();
        /** Set when the diff starts: what the change recorded itself (skipped). */
        it.unimi.dsi.fastutil.longs.LongOpenHashSet own;
        int next, recorded, viaHook, skipped;
        long nanos, t0;

        Shot(long id, ServerLevel level, String dim, long until) {
            this.id = id;
            this.level = level;
            this.dim = dim;
            this.until = until;
        }
    }

    /** Watched sections by identity ({@code LevelChunkSection} keeps {@code Object}'s equality). */
    private static final Map<LevelChunkSection, Watch> WATCHED = new ConcurrentHashMap<>();
    private static volatile boolean watching;

    private final Journal journal;
    private final List<Shot> shots = new ArrayList<>();
    private int sections;
    private long ticks;
    private boolean warned;

    /** Measurement only (system property {@code almighty.strike.measure}): positions the write hook saw in open boxes. */
    public static final boolean MEASURE = Boolean.getBoolean("almighty.strike.measure");
    private static final it.unimi.dsi.fastutil.longs.LongOpenHashSet HOOKED = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();

    public StrikeShots(Journal journal) {
        this.journal = journal;
    }

    /** Whether any section is watched (the section hook's first, volatile, check). */
    public static boolean watching() {
        return watching;
    }

    /** The section hook: {@code section} is about to be written; a watched one is copied first, once. */
    public static void writing(LevelChunkSection section) {
        Watch w = WATCHED.get(section);
        if (w == null || !w.shot().level.getServer().isSameThread()) return;
        WATCHED.remove(section);
        w.owner().copy(w);
    }

    /** Measurement: a write through {@code LevelChunk.setBlockState} (any source). */
    public static synchronized void hooked(BlockPos pos) {
        if (HOOKED.size() < 4_000_000) HOOKED.add(pos.asLong());
    }

    private static synchronized boolean hookedAt(long key) {
        return HOOKED.contains(key);
    }

    /** Watches the loaded chunks within {@code reach} of {@code (x, z)} for change {@code id}. */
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
        int watched = 0;
        for (int cx = box[0]; cx <= box[2]; cx++) {
            for (int cz = box[1]; cz <= box[3]; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk != null) watched += watch(shot, chunk, cx, cz);
            }
        }
        LOG.info("Almighty strike: change {}: watching {} sections within {} blocks of {} {} ({} ms)", id, watched, reach, x, z,
                String.format(java.util.Locale.ROOT, "%.2f", (System.nanoTime() - t0) / 1e6));
    }

    private int watch(Shot shot, LevelChunk chunk, int cx, int cz) {
        LevelChunkSection[] arr = chunk.getSections();
        int n = 0;
        for (int i = 0; i < arr.length; i++) {
            if (shot.copied.contains(key(cx, cz, i))) continue;
            if (WATCHED.size() >= MAX_WATCHED) {
                warn("watched sections", MAX_WATCHED);
                break;
            }
            if (WATCHED.putIfAbsent(arr[i], new Watch(this, shot, chunk, cx, cz, i)) == null) n++;
        }
        watching = !WATCHED.isEmpty();
        return n;
    }

    private static long key(int cx, int cz, int index) {
        return Mc.chunkKey(cx, cz) * 64 + index;
    }

    private void warn(String what, int max) {
        if (!warned) LOG.warn("Almighty strike: {} limit reached ({}); beyond it strikes are recorded only through explosions", what, max);
        warned = true;
    }

    /** The first write into a watched section: copy it, with its block entities' data, before the write. */
    private void copy(Watch w) {
        Shot s = w.shot();
        if (s.own != null || !shots.contains(s)) return;
        if (sections >= MAX_SECTIONS) {
            warn("snapshot", MAX_SECTIONS);
            return;
        }
        LevelChunkSection section = w.chunk().getSections()[w.index()];
        if (!s.copied.add(key(w.cx(), w.cz(), w.index()))) return;
        s.secs.add(new Sec(w.cx(), w.cz(), w.index(), section.getStates().copy()));
        sections++;
        int minY = s.level.getSectionYFromSectionIndex(w.index()) << 4;
        for (Map.Entry<BlockPos, BlockEntity> e : w.chunk().getBlockEntities().entrySet()) {
            if (s.tags.size() >= MAX_TAGS) break;
            int y = e.getKey().getY();
            if (y < minY || y >= minY + 16) continue;
            s.tags.put(e.getKey().asLong(), e.getValue().saveWithFullMetadata(s.level.registryAccess()));
        }
    }

    /** The loader's chunk-load event: a chunk in an open window's box is watched before anything writes to it. */
    public void loaded(ServerLevel level, LevelChunk chunk) {
        if (shots.isEmpty() || !level.getServer().isSameThread()) return;
        int cx = Mc.chunkX(chunk.getPos()), cz = Mc.chunkZ(chunk.getPos());
        for (Shot s : shots) {
            if (s.level != level || s.own != null) continue;
            for (int[] box : s.boxes) {
                if (cx < box[0] || cx > box[2] || cz < box[1] || cz > box[3]) continue;
                watch(s, chunk, cx, cz);
                break;
            }
        }
    }

    /** Tick end: snapshots whose window ended are compared and recorded, a slice of sections per tick. */
    public void tick() {
        ticks++;
        if (shots.isEmpty()) return;
        for (Shot s : new ArrayList<>(shots)) if (s.until < ticks && s.own == null) start(s.id);
        long deadline = System.nanoTime() + DIFF_NANOS_PER_TICK;
        for (Iterator<Shot> it = shots.iterator(); it.hasNext(); ) {
            Shot s = it.next();
            if (s.own == null) continue;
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

    /** Undos waiting for their change's diff, by change id. */
    private final Map<Long, java.util.concurrent.CompletableFuture<Void>> finishing = new HashMap<>();

    /**
     * Starts comparing change {@code id}'s snapshots now (before its undo), in slices at tick end; the future completes
     * when every difference is recorded (at once when there is no snapshot). Server thread.
     */
    public java.util.concurrent.CompletableFuture<Void> finish(long id) {
        if (!open(id)) return java.util.concurrent.CompletableFuture.completedFuture(null);
        start(id);
        return finishing.computeIfAbsent(id, k -> new java.util.concurrent.CompletableFuture<>());
    }

    private void finished(long id) {
        if (open(id)) return;
        var f = finishing.remove(id);
        if (f != null) f.complete(null);
    }

    /** Compares change {@code id}'s snapshots with the world now and records the differences, whole (in-process undos). */
    public void close(long id) {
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

    /** The diff starts: no more copies; what the change recorded itself is skipped. */
    private void start(long id) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet own = null;
        for (Shot s : shots) {
            if (s.id != id || s.own != null) continue;
            if (own == null) own = journal.takeTracked(id);
            s.own = own;
            s.t0 = System.nanoTime();
            WATCHED.values().removeIf(w -> w.shot() == s);
        }
        watching = !WATCHED.isEmpty();
    }

    private void done(Shot s) {
        sections -= s.secs.size();
        LOG.info("Almighty strike: change {}: {} positions recorded from {} copied sections{}, {} already recorded; diff {} ms over {} ms",
                s.id, s.recorded, s.secs.size(), MEASURE ? " (" + s.viaHook + " of them written through LevelChunk.setBlockState)" : "",
                s.skipped, String.format(java.util.Locale.ROOT, "%.1f", s.nanos / 1e6),
                String.format(java.util.Locale.ROOT, "%.0f", (System.nanoTime() - s.t0) / 1e6));
        if (shots.isEmpty()) {
            synchronized (StrikeShots.class) {
                HOOKED.clear();
            }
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
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            while (s.next < s.secs.size()) {
                if (System.nanoTime() > deadline) return false;
                Sec sec = s.secs.get(s.next++);
                LevelChunk chunk = s.level.getChunkSource().getChunkNow(sec.cx(), sec.cz());
                if (chunk == null) continue;
                PalettedContainer<BlockState> now = chunk.getSections()[sec.index()].getStates();
                int baseY = s.level.getSectionYFromSectionIndex(sec.index()) << 4;
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            BlockState before = sec.states().get(x, y, z);
                            BlockState after = now.get(x, y, z);
                            if (before == after) continue;
                            // Destroyed or replaced, or set on fire: never a block placed on air (normal play goes on).
                            if (before.isAir() && !(after.getBlock() instanceof BaseFireBlock)) continue;
                            p.set((sec.cx() << 4) + x, baseY + y, (sec.cz() << 4) + z);
                            long key = p.asLong();
                            if (s.own.contains(key)) {
                                s.skipped++;
                                continue;
                            }
                            if (MEASURE && hookedAt(key)) s.viaHook++;
                            c.record(s.dim, p.immutable(), before, after, s.tags.get(key));
                            s.recorded++;
                        }
                    }
                }
            }
            return true;
        } finally {
            s.nanos += System.nanoTime() - t0;
        }
    }

    /** Server stop: nothing more is watched (the snapshots are dropped; their windows end with the server). */
    public void stop() {
        WATCHED.clear();
        watching = false;
        shots.clear();
        finishing.values().forEach(f -> f.complete(null));
        finishing.clear();
    }
}
