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
 * Strike snapshots (feedback F8b): a mod's strike that breaks blocks without a vanilla {@code Explosion} (Incoming's
 * nuclear ruins write chunk sections directly, so no block-write hook sees them) is still undoable. When a strike
 * window opens ({@link Journal#strike}), the block sections of the loaded chunks in its box are copied (vanilla's own
 * {@code PalettedContainer.copy}, cheap for uniform sections) with the data of their block entities. When the window
 * closes, or before the change is undone, the copy is compared with the world: every position where something was
 * destroyed or replaced (the old state was not air) or fire appeared becomes a write of the change, old state to
 * current, with the old block entity data, as the write hook records it. So the undo that follows is the journal's
 * usual conflict-aware revert: a position goes back only while it still holds what the diff found.
 *
 * <p>Why a diff and not the write hook alone: measured with Incoming 3.14.3 on 30.11.2026, a nuclear strike's ruins
 * reach no {@code LevelChunk.setBlockState} (see the PR); a snapshot catches every path, mods' own included.
 * Positions the change already recorded through the hook (a blast in the window) are skipped. Cost: the copy runs on
 * the server thread when the command runs; the diff when the window closes. Both are bounded ({@link #MAX_SECTIONS},
 * {@link #MAX_TAGS}). Trade-off: within the window and box, a player's own breaking counts with the strike (their
 * placing on air does not). Server thread only.
 */
public final class StrikeShots {
    private static final Logger LOG = LogUtils.getLogger();
    /** Sections copied at most over all open snapshots (about 2-8 KB each; 24 per chunk column on the overworld). */
    static final int MAX_SECTIONS = 16_384;
    /** Block entities saved at most per snapshot. */
    static final int MAX_TAGS = 4_096;

    private record Sec(int cx, int cz, int index, PalettedContainer<BlockState> states) {}

    private static final class Shot {
        final long id;
        final ServerLevel level;
        final String dim;
        final long until;
        final List<Sec> secs = new ArrayList<>();
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet chunks = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        final Map<Long, CompoundTag> tags = new HashMap<>();
        /** Chunk boxes {min x, min z, max x, max z} still to watch: a chunk that loads later is copied then. */
        final List<int[]> boxes = new ArrayList<>();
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

    /** Measurement: a write through {@code LevelChunk.setBlockState} (server thread, any source). */
    public static synchronized void hooked(BlockPos pos) {
        if (HOOKED.size() < 4_000_000) HOOKED.add(pos.asLong());
    }

    private static synchronized boolean hookedAt(long key) {
        return HOOKED.contains(key);
    }

    /** Copies the loaded chunks within {@code reach} of {@code (x, z)} for change {@code id} (once per chunk). */
    public void take(long id, ServerLevel level, int x, int z, int reach) {
        long t0 = System.nanoTime();
        String dim = Mc.id(level.dimension()).toString();
        Shot shot = null;
        for (Shot s : shots) if (s.id == id && s.level == level) shot = s;
        if (shot == null) {
            shot = new Shot(id, level, dim, ticks + Journal.STRIKE_TICKS);
            shots.add(shot);
            journal.trackPositions(id);
        }
        int[] box = {(x - reach) >> 4, (z - reach) >> 4, (x + reach) >> 4, (z + reach) >> 4};
        shot.boxes.add(box);
        int copied = copy(shot, box);
        LOG.info("Almighty strike: change {}: copied {} sections around {} {} in {} ms", id, copied, x, z,
                String.format(java.util.Locale.ROOT, "%.2f", (System.nanoTime() - t0) / 1e6));
    }

    /**
     * Copies the chunks of {@code box} loaded now and not copied yet; the sections copied. A strike's target often
     * loads only when the strike nears (the mod loads it): each tick the open windows pick up such chunks.
     */
    private int copy(Shot shot, int[] box) {
        int copied = 0;
        for (int cx = box[0]; cx <= box[2]; cx++) {
            for (int cz = box[1]; cz <= box[3]; cz++) {
                long key = Mc.chunkKey(cx, cz);
                if (shot.chunks.contains(key)) continue;
                LevelChunk chunk = shot.level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                LevelChunkSection[] arr = chunk.getSections();
                if (sections + arr.length > MAX_SECTIONS) {
                    if (!warned) LOG.warn("Almighty strike: snapshot limit reached ({} sections); later strikes are recorded only through explosions", MAX_SECTIONS);
                    warned = true;
                    return copied;
                }
                shot.chunks.add(key);
                for (int i = 0; i < arr.length; i++) shot.secs.add(new Sec(cx, cz, i, arr[i].getStates().copy()));
                sections += arr.length;
                copied += arr.length;
                for (BlockPos p : chunk.getBlockEntitiesPos()) {
                    if (shot.tags.size() >= MAX_TAGS) break;
                    BlockEntity be = chunk.getBlockEntity(p, LevelChunk.EntityCreationType.CHECK);
                    if (be != null) shot.tags.put(p.asLong(), be.saveWithFullMetadata(shot.level.registryAccess()));
                }
            }
        }
        return copied;
    }

    /** Diff time per tick for windows that ended (an undo's diff runs whole: the undo needs it first). */
    static final long DIFF_NANOS_PER_TICK = 2_000_000;

    /** Tick end: snapshots whose window ended are compared and recorded, a slice of sections per tick. */
    public void tick() {
        ticks++;
        if (shots.isEmpty()) return;
        for (Shot s : shots) {
            if (s.until < ticks && s.own == null) start(s.id);
            // Chunks of the box that loaded since (the strike's own loading): copied before it lands.
            if (s.own == null) {
                int late = 0;
                for (int[] box : s.boxes) late += copy(s, box);
                if (late > 0) LOG.info("Almighty strike: change {}: copied {} more sections as their chunks loaded", s.id, late);
            }
        }
        long deadline = System.nanoTime() + DIFF_NANOS_PER_TICK;
        for (Iterator<Shot> it = shots.iterator(); it.hasNext(); ) {
            Shot s = it.next();
            if (s.own == null) continue;
            if (!diff(s, deadline)) return;
            it.remove();
            sections -= s.secs.size();
            done(s);
        }
        clearHooked();
    }

    /** Whether change {@code id} has an open snapshot. */
    public boolean open(long id) {
        for (Shot s : shots) if (s.id == id) return true;
        return false;
    }

    /** Compares change {@code id}'s snapshots with the world now and records the differences, whole (before its undo). */
    public void close(long id) {
        start(id);
        for (Iterator<Shot> it = shots.iterator(); it.hasNext(); ) {
            Shot s = it.next();
            if (s.id != id) continue;
            diff(s, Long.MAX_VALUE);
            it.remove();
            sections -= s.secs.size();
            done(s);
        }
        clearHooked();
    }

    private void start(long id) {
        it.unimi.dsi.fastutil.longs.LongOpenHashSet own = null;
        for (Shot s : shots) {
            if (s.id != id || s.own != null) continue;
            if (own == null) own = journal.takeTracked(id);
            s.own = own;
            s.t0 = System.nanoTime();
        }
    }

    private void clearHooked() {
        if (!shots.isEmpty()) return;
        synchronized (StrikeShots.class) {
            HOOKED.clear();
        }
    }

    private void done(Shot s) {
        LOG.info("Almighty strike: change {}: {} positions recorded from the snapshot{}, {} already recorded; diff {} ms over {} ms",
                s.id, s.recorded, MEASURE ? " (" + s.viaHook + " of them written through LevelChunk.setBlockState)" : "", s.skipped,
                String.format(java.util.Locale.ROOT, "%.1f", s.nanos / 1e6),
                String.format(java.util.Locale.ROOT, "%.0f", (System.nanoTime() - s.t0) / 1e6));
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
                // Air then, and no fire now: nothing there can count (most of the sky).
                if (!sec.states().maybeHas(st -> !st.isAir()) && !now.maybeHas(st -> st.getBlock() instanceof BaseFireBlock)) continue;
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
}
