package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import ua.zentix.almighty.platform.Mc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

import static ua.zentix.almighty.platform.JsonFields.number;

/**
 * The change journal (step 8): undo reverts exactly what the GM's own operations recorded, and they record it
 * at the operation itself, never through a hook on the game: a build's writes ({@code BuildJob}), a command's box, the
 * entities it spawned and what its commands changed of players and other creatures ({@code CommandRecord}), global settings
 * (the lane, {@code world/GlobalChanges}). Each write goes into {@code <world>/almighty/changes/<id>.bin} with its state
 * before and after (and the block entity data before), handed to the disk at each tick's end ({@link JournalStore}), so a crash
 * mid-build leaves an undoable change. Undo is conflict-aware: a position goes back only while it holds what the change put there. What no operation
 * records (explosions, fire and fluids spreading, entities killed, a script's own Java edits, a GM datapack's
 * functions) is not undone; the effect tables say {@code undoable: none} or {@code partial} and the change says so.
 *
 * <p>The change recording on this thread is {@link #current} (set by the code that runs GM work, {@link #with}).
 * Server thread only, except {@link #read} and the index, which are synchronized.
 */
public final class Journal {
    private static final Logger LOG = LogUtils.getLogger();
    /**
     * Twice the positions one change records at most: beyond half of it a change is truncated, so undoing one
     * change never reads more than 2 million positions (about 24 MB on disk).
     */
    public static final long MAX_POSITIONS = 4_000_000;
    /** Block entities one change saves before edits at most; beyond, its undo is partial. */
    static final int EDITED_MAX = 4096;
    /** Settings and scores one change records at most ({@link Change#setting}): an undo sets them back in one tick, by a few commands
     * each (GmUndoGameTests logs the time: about 35 ms for a thousand). */
    static final int SETTINGS_MAX = 1000;
    /** Characters of what sets them back that an open change holds; past them each step is written as it comes. */
    static final long SETTINGS_TEXT = 16 << 20;
    /** Writes to one player a change records as they happen ({@link Change#player}); more are a rule's, and wait for its end as one. */
    private static final int AT_ONCE = 16;
    /** The end of the name of a change's document pointers in the journal's folder ({@code documents/DocumentChanges}). */
    public static final String DOCUMENTS = ".files.json";
    /** The position budget of this journal ({@link #MAX_POSITIONS}; smaller only in tests, on a journal of their own). */
    private volatile long budget = MAX_POSITIONS;
    /**
     * Bytes kept on disk over all changes (their files and index entries; owner setting {@code journal.max_mb}): the
     * oldest changes are dropped beyond it, and one change records at most half of it (4 million positions are
     * about 48 MB).
     */
    private volatile long maxBytes = 256L << 20;
    /** Age kept (owner setting {@code journal.max_days}): older changes are dropped. */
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
     * A block entity the GM's own operation is about to replace ({@link #replaceBlockEntity}: an undo putting data
     * back): while a change records on this thread, its data now goes into the change once per position (record type
     * 10), so an undo of the undo puts it back.
     */
    public static void beforeEdit(BlockEntity be) {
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
     * Put back a block entity from saved data by replacing it, never by loading into the live one: loading merges, so a
     * name or item added since would survive an undo. Its data now is kept in a running change first (an undo of
     * the undo). False when the block holds no such entity any more (another block stands there).
     */
    public static boolean replaceBlockEntity(net.minecraft.server.level.ServerLevel level, BlockPos pos, CompoundTag tag) {
        BlockState state = level.getBlockState(pos);
        BlockEntity now = level.getBlockEntity(pos);
        if (now == null || !tag.contains("id")
                || !java.util.Objects.equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(now.getType()),
                        net.minecraft.resources.ResourceLocation.tryParse(Mc.string(tag, "id")))) {
            return false;
        }
        beforeEdit(now);
        BlockEntity fresh = BlockEntity.loadStatic(pos, state, tag, level.registryAccess());
        if (fresh == null) return false;
        level.setBlockEntity(fresh);
        fresh.setChanged();
        Change c = CURRENT.get();
        if (c != null) {
            try {
                c.afterEdit(Mc.id(level.dimension()).toString(), pos, fresh.saveWithFullMetadata(level.registryAccess()));
            } catch (RuntimeException e) {
                c.unrecorded();
                LOG.warn("Almighty journal: could not keep a block entity at {} after its edit: {}", pos, e.toString());
            }
        }
        level.sendBlockUpdated(pos, state, state, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        return true;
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
         * carries it, so {@code scope undo} finds the scope's changes, and a stop of that scope refuses
         * what the call still tries on the server thread.
         */
        public final String scope;
        /** The stop count when the change began ({@code Scopes.seq}): a stop after it fences the call (in memory only). */
        public volatile long scopeSeq;
        /**
         * This change's commands are checked against other owners' holds before each runs (a script call's or a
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

        /** The jobs of its call that wait or run, by id ({@code work/Jobs}); read on any thread. */
        public final java.util.Set<Long> jobs = new java.util.concurrent.ConcurrentSkipListSet<>();

        /** Whether its call and every job of it have ended. */
        public boolean over() {
            return closed;
        }

        public final long time;
        /** Its records; what the last tick's end left of them is not handed to the disk yet. */
        private final JournalFiles.Writer out = new JournalFiles.Writer();
        /** Whether the index has it on disk: before its first records are. */
        private boolean listed;
        /** Where it wrote, by dimension. */
        private final Map<String, Place> places = new LinkedHashMap<>();
        private long count;
        /** Block writes alone (the index's {@code positions}); {@link #count} also counts player deltas and entities. */
        private long blocks;
        private int entities;
        /** Creatures it changed (the index's {@code creatures}). */
        private final java.util.Set<UUID> creatures = new java.util.HashSet<>();
        /** Players whose state this change altered (the index's {@code players}, newest first in {@code changes}). */
        private final java.util.LinkedHashSet<UUID> players = new java.util.LinkedHashSet<>(), items = new java.util.LinkedHashSet<>();
        /** Players nearest to where its entities were summoned (the index's {@code near}); bounded. */
        private final java.util.LinkedHashSet<UUID> near = new java.util.LinkedHashSet<>();
        private int refs = 1;
        private volatile boolean closed;
        /** A write to disk failed: nothing more is recorded, but the change still closes normally (index: {@code failed}). */
        private volatile boolean failed;
        /**
         * It reached the journal's whole position budget alone: later writes are not recorded, so its undo reverts only
         * the first positions up to the budget (index: {@code truncated}, never deleted silently).
         */
        private boolean truncated;
        /** It changed what the journal does not record ({@link #unrecorded}). */
        private volatile boolean unrecorded;
        /** Block entities it saved before an edit. */
        private int editedCount;

        /** Whether some of its writes are not in its file. */
        boolean lost() {
            return failed || truncated;
        }

        /** Why this change is not fully undoable ({@code failed}, {@code truncated}), or null. */
        public String partial() {
            return failed ? "failed" : truncated ? "truncated" : unrecorded ? "unrecorded" : scripted ? "script" : unrestorable ? "effects" : null;
        }

        /** One of its commands has an effect undo does not fully bring back (its table entry's {@code undoable}). */
        private boolean unrestorable;

        /** A script ran in it: what its own code edited is not recorded, only its commands (its undo is partial). */
        private boolean scripted;

        public void scripted() {
            scripted = true;
        }

        /** A command of this change ran an effect the tables mark {@code none} or {@code partial}: its undo is partial. */
        public void unrestorable() {
            unrestorable = true;
        }

        /** It changed what the journal does not record (what execute store wrote into a block or an entity, or execute summon made; a write too large to copy; a setting nothing sets back): its undo is partial. */
        public void unrecorded() {
            unrecorded = true;
        }

        /** Counts a record that may be written now; false: the change has ended, or its file failed. */
        private boolean recording() {
            if (closed || failed) return false;
            count++;
            return true;
        }

        /** A global setting this change set: recorded so its undo puts the value before back (record type 9). */
        public void global(String kind, String after, List<String> restore) {
            if (size() >= maxBytes / 2) truncated = true;
            else if (recording()) out.global(kind, after, restore);
        }

        /** A rule this change added or removed (record type 4, {@code rules/RuleUndo}). */
        public void rule(JsonObject action) {
            if (recording()) out.rule(action);
        }

        /** Settings and scores its commands changed, as they left them; {@code restore}: what the first record does not hold, empty: nothing. */
        private final Map<String, ua.zentix.almighty.world.Globals.Recorded> settings = new LinkedHashMap<>();

        /**
         * A command of this change turned one setting or score ({@code before}: its value and what sets it back) into {@code after}
         * (#576). A rule counts one score over and over: the first step is recorded at once (a crash leaves a score that went on
         * as a conflict, never unsaid), all that follow it as one record at the end. Past {@link #SETTINGS_MAX} of them the change
         * is partial.
         */
        public void setting(ua.zentix.almighty.world.Globals.Recorded before, String after) {
            String kind = before.kind();
            // An undo goes back through a team, an objective or a boss bar that came or went in its place among what is in it.
            boolean thing = ua.zentix.almighty.world.SharedSettings.thing(kind);
            if (thing) settings.replaceAll((k, held) -> written(held));
            var held = settings.get(kind);
            var both = held == null || thing ? null : ua.zentix.almighty.world.Globals.then(held, before, after);
            if (both != null) {
                if (held.restore().isEmpty()) heldText += both.restore().stream().mapToLong(String::length).sum();
                settings.put(kind, heldText > SETTINGS_TEXT ? written(both) : both);
                return;
            }
            if (held == null && settings.size() >= SETTINGS_MAX) {
                unrecorded();
                return;
            }
            // The first step, or the first since somebody else changed it.
            if (held != null) written(held);
            global(kind, after, before.restore());
            settings.put(kind, new ua.zentix.almighty.world.Globals.Recorded(kind, after, List.of()));
        }

        /** Whether the next step of {@code kind} from {@code found} needs nothing that sets it back: one before it has that. */
        public boolean follows(String kind, String found) {
            var held = settings.get(kind);
            return held != null && !held.restore().isEmpty() && held.after().equals(found) && !ua.zentix.almighty.world.SharedSettings.thing(kind);
        }

        /** Characters of the commands held in {@link #settings}. */
        private long heldText;

        /** One of them with its steps so far recorded, so that what follows is a record of its own. */
        private ua.zentix.almighty.world.Globals.Recorded written(ua.zentix.almighty.world.Globals.Recorded held) {
            if (held.restore().isEmpty()) return held;
            rest(held);
            heldText -= held.restore().stream().mapToLong(String::length).sum();
            return new ua.zentix.almighty.world.Globals.Recorded(held.kind(), held.after(), List.of());
        }

        /** The steps of one of them after its first, as one record. */
        private void rest(ua.zentix.almighty.world.Globals.Recorded score) {
            if (score != null && !score.restore().isEmpty()) global(score.kind(), score.after(), score.restore());
        }

        /**
         * A block entity is about to be edited without its block being written (a container slot, {@code data merge
         * block}): its data before the change's first edit there, once per position (record type 10). An undo
         * puts it back by replacing the entity, so nothing added since survives a merge.
         */
        public void beforeEdit(String dim, BlockPos pos, CompoundTag before) {
            if (truncated) return;
            Place p = place(dim);
            if (p.edited.containsKey(pos.asLong())) return;
            if (editedCount >= EDITED_MAX) {
                unrecorded = true;
                return;
            }
            if (!recording()) return;
            p.edited.put(pos.asLong(), before);
            p.edits.add(Mc.chunkKey(pos.getX() >> 4, pos.getZ() >> 4));
            editedCount++;
            out.edited(dim, pos.asLong(), before);
        }

        /** Whether this change saved {@code pos}'s block entity before an edit, or wrote its block (then the write holds it). */
        public boolean covers(String dim, BlockPos pos) {
            Place p = places.get(dim);
            return p != null && (p.edited.containsKey(pos.asLong()) || p.wrote(pos));
        }

        /**
         * A block entity this change edited holds {@code after} now, right after the edit (record type 11, the last one at the
         * change's end): an undo puts the data before back only while exactly that still stands there. Taken here, not when
         * the change ends: a rule's stays open for a minute, in which a hopper or a player may empty the chest.
         */
        void afterEdit(String dim, BlockPos pos, CompoundTag after) {
            Place p = places.get(dim);
            if (p != null && p.edited.get(pos.asLong()) != null) p.left.put(pos.asLong(), after);
        }

        /** Kept in the index though it wrote no record: what it did is listed beside it (documents, a rollback's marks). */
        private volatile boolean keep;

        /** Keep this change though its call writes no record. */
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
        }

        public long count() {
            return count;
        }

        /** Dimension → {lo, hi} of the positions written so far (a copy). */
        public Map<String, int[][]> bounds() {
            Map<String, int[][]> out = new LinkedHashMap<>();
            for (Place p : places.values()) if (!p.written.isEmpty()) out.put(p.dim, new int[][]{p.lo.clone(), p.hi.clone()});
            return out;
        }

        /**
         * The calls a script makes through {@code gm.call} join this change ({@code GmServer}'s {@code Dispatch.Around}):
         * one change, one undo, for everything the script did (06.12 review).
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
            settings.values().forEach(this::rest);
            for (var d : since.values()) if (!d.slots().isEmpty() || !d.state().isEmpty()) write(server, d);
            for (var d : sinceCreatures.values()) if (!d.state().isEmpty()) write(d);
            for (Place p : places.values()) p.left.forEach((at, after) -> out.editedAfter(p.dim, at, after));
            closed = true;
            open.decrementAndGet();
            ended(this);
        }

        /**
         * What a build write left in a container at {@code pos} (a hash of its contents; 0: none): record type 8.
         * An undo puts such a container back only while it still holds exactly that, so a chest someone filled since
         * stays, while one the change itself filled (an undo that brought it back full) is no conflict.
         */
        public void left(String dim, BlockPos pos, int contents) {
            if (closed || failed || truncated) return;
            // Only what carries something: a container left full, or emptied again after this change filled it there.
            var full = place(dim).full;
            if (contents != 0) full.add(pos.asLong());
            else if (!full.remove(pos.asLong())) return;
            out.left(dim, pos.asLong(), contents);
        }

        private Place place(String dim) {
            return places.computeIfAbsent(dim, Place::new);
        }

        /** Its file cannot be written: what reached it stays undoable. Writer thread. */
        private void failed(IOException e) {
            if (failed) return;
            LOG.error("Almighty journal: change {} cannot be written ({}); it will not be fully undoable", id, e.toString());
            failed = true;
            failedToDisk(this);
        }

        /** One block write of this change, recorded by the operation that made it ({@code BuildJob}, {@code CommandRecord}). */
        public void record(String dim, BlockPos pos, BlockState before, BlockState after, CompoundTag tagBefore) {
            if (closed || failed) return;
            // Half the budget: a truncated change still leaves room for the changes after it, so it is not the first one
            // the next small change evicts.
            if (blocks >= budget / 2 || size() >= maxBytes / 2) {
                if (!truncated) LOG.warn("Almighty journal: change {} wrote over {} positions ({} bytes); the rest is not recorded and its undo is partial",
                        id, blocks, size());
                truncated = true;
                return;
            }
            Place p = place(dim);
            long at = pos.asLong();
            // A block entity this change edited before writing its block: the write's data before is the entity's data
            // before that edit, so its undo puts back what stood there before the change.
            CompoundTag first = p.edited.isEmpty() ? null : p.edited.get(at);
            if (first != null) p.edited.put(at, null);
            recording();
            out.block(dim, at, before, after, first != null ? first : tagBefore);
            p.write(pos);
            blocks++;
        }

        /** How often this change did something to each player, and what it did after the first {@link #AT_ONCE} times, as one delta: written at its end. */
        private final Map<UUID, Integer> times = new java.util.HashMap<>();
        private final Map<UUID, PlayerSnapshot.Delta> since = new LinkedHashMap<>();
        private final Map<UUID, CreatureState.Delta> sinceCreatures = new LinkedHashMap<>();
        private MinecraftServer server;

        /**
         * What this change's call did to one player ({@link PlayerSnapshot}). A rule may do it each tick: the first few are
         * recorded at once, so a crash leaves both halves of a trade, and all that follow as one at the end, as a score's steps are
         * ({@link #setting}). Past {@link #SETTINGS_MAX} slots
         * (gifts that fell beside them) the change is partial. Server thread.
         */
        public void player(MinecraftServer server, PlayerSnapshot.Delta delta) {
            if (!recording()) return;
            this.server = server;
            players.add(delta.player());
            if (server.getPlayerList().getPlayer(delta.player()) instanceof net.minecraft.server.level.ServerPlayer p) {
                stood(Mc.id(Mc.level(p).dimension()).toString(), p.blockPosition(), delta.player());
            }
            if (times.merge(delta.player(), 1, Integer::sum) <= AT_ONCE) {
                write(server, delta);
            } else {
                var held = since.get(delta.player());
                var both = held == null ? delta : PlayerSnapshot.merge(List.of(held, delta));
                if (both.slots().size() > SETTINGS_MAX) {
                    unrecorded();
                    return;
                }
                since.put(delta.player(), both);
            }
            if (!delta.slots().isEmpty()) items.add(delta.player());
        }

        /** Where a player it did something to stood: apart from the rest, since not everybody may know it ({@link ChangeChoice}). */
        void stood(String dim, BlockPos pos, UUID player) {
            if (closed || failed) return;
            Place p = place(dim);
            if (!p.stood.add(new JournalFiles.Stood(dim, pos.asLong(), player))) return;
            p.stoodIn.add(Mc.chunkKey(pos.getX() >> 4, pos.getZ() >> 4));
            out.stood(dim, pos.asLong(), player);
        }

        /** Where something was done that its own record does not place ({@link ChangeChoice}): one record a position. */
        void acted(String dim, BlockPos pos) {
            if (closed || failed) return;
            Place p = place(dim);
            if (!p.acted.add(pos.asLong())) return;
            p.edits.add(Mc.chunkKey(pos.getX() >> 4, pos.getZ() >> 4));
            out.acted(dim, pos.asLong());
        }

        /** What this change's call did to one creature that is no player ({@link CreatureState}), written as a player's is. Server thread. */
        public void creature(MinecraftServer server, CreatureState.Delta delta) {
            if (size() >= maxBytes / 2) truncated = true;
            if (truncated || !recording()) return;
            this.server = server;
            creatures.add(delta.id());
            for (JournalFiles.At at : List.of(delta.from(), delta.at())) acted(at.dim(), BlockPos.of(at.pos()));
            if (times.merge(delta.id(), 1, Integer::sum) <= AT_ONCE) write(delta);
            else sinceCreatures.merge(delta.id(), delta, (held, next) -> CreatureState.merge(List.of(held, next)));
        }

        /**
         * What it did to creatures and has not handed over: written out on the disk's own thread, for that costs several times what
         * reading them does and a herd is many. Nothing in it changes any more.
         */
        private List<CreatureState.Delta> herd = new ArrayList<>();
        private long herdSize;

        private void write(CreatureState.Delta delta) {
            herd.add(delta);
            // About what one takes in the file.
            herdSize += 200 + 150L * delta.state().size();
        }

        /** Bytes of all it recorded, near enough for the journal's bounds. */
        private long size() {
            return out.size() + herdSize;
        }

        /** {@code records} and, after them, what was done to {@code creatures}. The disk's thread. */
        private byte[] written(byte[] records, List<CreatureState.Delta> creatures) {
            if (creatures.isEmpty()) return records;
            JournalFiles.Writer w = new JournalFiles.Writer();
            var ops = CreatureState.ops(server);
            boolean lost = false;
            for (CreatureState.Delta d : creatures) {
                try {
                    w.creature(CreatureState.encoded(ops, d));
                } catch (RuntimeException e) {
                    lost = true;
                    LOG.warn("Almighty journal: what change {} did to a {} cannot be written: {}", id, d.kind(), e.toString());
                }
            }
            if (lost) {
                unrecorded = true;
                failedToDisk(this);
            }
            byte[] more = w.take();
            if (records == null || more == null) return records == null ? more == null ? new byte[0] : more : records;
            byte[] all = java.util.Arrays.copyOf(records, records.length + more.length);
            System.arraycopy(more, 0, all, records.length, more.length);
            return all;
        }

        /** An item that cannot be written (a mod's) leaves the change partial, never open. */
        private void write(MinecraftServer server, PlayerSnapshot.Delta delta) {
            try {
                out.player(PlayerSnapshot.encoded(server, delta));
            } catch (RuntimeException e) {
                unrecorded();
                LOG.warn("Almighty journal: what change {} did to {} cannot be written: {}", id, delta.name(), e.toString());
            }
        }

        /**
         * An entity this change's command spawned ({@code CommandRecord}): tagged {@link #summonTag} (a vanilla scoreboard tag,
         * saved with the entity) and recorded, so an undo can discard it; one summoned with a name is listed in the index
         * too ({@link #summonedFor}), unless the command chose its UUID ({@code ownId}). Server thread.
         */
        public void summoned(String dim, net.minecraft.world.entity.Entity entity, boolean ownId) {
            if (!recording()) return;
            entity.addTag(summonTag(id));
            // The player it was summoned at (nearest within Part.NEAR, not a bot): theirs to restore.
            UUID at = nearest(entity);
            int held = Fingerprints.held(entity);
            out.summoned(dim, entity.getUUID(), held, at);
            acted(dim, entity.blockPosition());
            if (requester != null && entity.hasCustomName() && !ownId) list(id, entity.getUUID(), held);
            if (at != null && near.size() < 64) near.add(at);
            entities++;
        }

        /** Hand what was recorded since the last time to the disk, the change's line in the index before it. */
        private void hand(JsonObject entry) {
            byte[] records = out.take();
            List<CreatureState.Delta> creatures = herd;
            boolean any = records != null || !creatures.isEmpty();
            if (!creatures.isEmpty()) herd = new ArrayList<>();
            if (!listed && (any || keep)) {
                store.index(entry);
                listed = true;
            }
            if (any && !failed) store.records(id, () -> written(records, creatures), this::failed);
        }
    }

    /** What a change wrote in one dimension. */
    private static final class Place {
        final String dim;
        /** The positions of its block writes: a bit for each, by section. */
        final Long2ObjectOpenHashMap<java.util.BitSet> written = new Long2ObjectOpenHashMap<>();
        final int[] lo = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE}, hi = {Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        /**
         * Positions whose block entity it saved before an edit ({@link Change#beforeEdit}), with that data until a block write
         * there takes it as its own data before (then the write's undo restores it).
         */
        final Long2ObjectOpenHashMap<CompoundTag> edited = new Long2ObjectOpenHashMap<>();
        /** What its last edit left in each of them ({@link Change#afterEdit}). */
        final Long2ObjectOpenHashMap<CompoundTag> left = new Long2ObjectOpenHashMap<>();
        /** Positions its build writes left a full container at ({@link Change#left}): an emptying later is recorded. */
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet full = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        /** Where the players it changed stood, and the chunks of that. */
        final java.util.Set<JournalFiles.Stood> stood = new java.util.HashSet<>();
        final java.util.SortedSet<Long> stoodIn = new java.util.TreeSet<>();
        /** Where it summoned: fewer than its records of that. */
        final it.unimi.dsi.fastutil.longs.LongOpenHashSet acted = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        /** The chunks of that and of the block entities it edited. */
        final java.util.SortedSet<Long> edits = new java.util.TreeSet<>();
        /** The section written last. */
        private long section;
        private java.util.BitSet inSection;

        Place(String dim) {
            this.dim = dim;
        }

        void write(BlockPos pos) {
            long s = SectionPos.blockToSection(pos.asLong());
            if (inSection == null || s != section) {
                section = s;
                inSection = written.computeIfAbsent(s, k -> new java.util.BitSet());
            }
            inSection.set(SectionPos.sectionRelativePos(pos));
            lo[0] = Math.min(lo[0], pos.getX());
            lo[1] = Math.min(lo[1], pos.getY());
            lo[2] = Math.min(lo[2], pos.getZ());
            hi[0] = Math.max(hi[0], pos.getX());
            hi[1] = Math.max(hi[1], pos.getY());
            hi[2] = Math.max(hi[2], pos.getZ());
        }

        boolean wrote(BlockPos pos) {
            java.util.BitSet in = written.get(SectionPos.blockToSection(pos.asLong()));
            return in != null && in.get(SectionPos.sectionRelativePos(pos));
        }

        /** The chunks it wrote in, in order. */
        java.util.SortedSet<Long> chunks() {
            java.util.TreeSet<Long> out = new java.util.TreeSet<>();
            for (long s : written.keySet()) out.add(Mc.chunkKey(SectionPos.x(s), SectionPos.z(s)));
            return out;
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
            return of(meta, "area");
        }

        /** {@code acted}: where it did what is no block write. */
        static List<Area> of(JsonObject meta, String field) {
            List<Area> out = new ArrayList<>();
            if (meta == null || !meta.has(field)) return out;
            for (var el : meta.getAsJsonArray(field)) {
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
     * One player's part of a change (a victim's restore): their player delta; block writes in {@code claim}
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
    public static final String SUMMON_TAG = "almighty.c";

    /** The scoreboard tag of entities summoned by change {@code id}. */
    public static String summonTag(long id) {
        return SUMMON_TAG + id;
    }

    /** The change id in an entity's tags ({@link #summonTag}), or 0 (what a change summoned and its blows). */
    public static long changeOf(net.minecraft.world.entity.Entity e) {
        if (e == null) return 0;
        for (String t : Mc.tags(e)) {
            long id = changeOf(t);
            if (id > 0) return id;
        }
        return 0;
    }

    private static long changeOf(String tag) {
        if (!tag.startsWith(SUMMON_TAG)) return 0;
        try {
            return Long.parseLong(tag.substring(SUMMON_TAG.length()));
        } catch (NumberFormatException e) {
            // Someone else's tag that only looks like ours.
            return 0;
        }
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

    private final JournalStore store;
    /** The changes' entries by id, oldest first. */
    private final TreeMap<Long, JsonObject> index;
    private final List<Change> active = new ArrayList<>();
    private long next;
    /** What the listed changes take (files and index entries), hold and how many of them hold only a part ({@link #tally}). */
    private long bytes, records, partial;
    /** Changes dropped by age and by size since start, and those not yet in the owner's log ({@link #trim}). */
    private long droppedAge, droppedSize, droppedCount, unloggedAge, unloggedSize;
    private long droppedLogAt;
    private int pruneTicks;

    public Journal(Path dir) {
        this(dir, 256L << 20, 30L * 24 * 3600 * 1000);
    }

    /** A journal with the owner's bounds ({@link #limits}), applied already to what the directory holds. */
    public Journal(Path dir, long maxBytes, long maxAgeMs) {
        this.store = new JournalStore(dir);
        limits(maxBytes, maxAgeMs);
        var opened = store.open();
        this.index = opened.index();
        this.next = opened.next();
        for (var it = index.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            long bytes = this.bytes, records = this.records;
            try {
                opened(en.getKey(), en.getValue());
            } catch (RuntimeException e) {
                it.remove();
                this.bytes = bytes;
                this.records = records;
                named.values().removeIf(id -> id.equals(en.getKey()));
                store.drop(en.getKey());
                LOG.warn("Almighty: change {} cannot be undone, its entry in the journal's index is not one: {}", en.getKey(), e.toString());
            }
        }
        trim(0);
    }

    /** A change as the server left it. */
    private void opened(long id, JsonObject e) {
        if (e.remove("open") != null) {
            // Running at the last stop or crash: what reached its file is undoable.
            e.addProperty("interrupted", true);
            try {
                if (Files.exists(store.file(id))) JournalFiles.mend(store.file(id), id);
            } catch (IOException | RuntimeException x) {
                LOG.warn("Almighty journal: the records of change {}, which a stop cut off, cannot be read: {}", id, x.toString());
            }
            e.addProperty("bytes", fileBytes(store.file(id)) + e.toString().length());
        }
        if (e.get("history") instanceof JsonObject h && !e.has("undone_by") && !h.get("state").getAsString().equals("done")) {
            // A rollback of a logging mod's rows cut off by the stop: said in the list and in the log.
            h.addProperty("half_done", HistoryUndo.halfDone(id));
            LOG.warn("Almighty: a rollback of the world's history was cut off when the server stopped, and is half done: {}", HistoryUndo.halfDone(id));
        }
        if (e.get("named") instanceof JsonObject n) for (String u : n.keySet()) named.put(UUID.fromString(u), id);
        tally(e, 1);
    }

    /** Count a listed change in ({@code sign} 1) or out (-1). */
    private void tally(JsonObject e, int sign) {
        bytes += sign * number(e, "bytes", 0);
        records += sign * held(e);
        if (e.has("undo")) partial += sign;
    }

    /** Positions, summoned entities, creatures and players a listed change holds. */
    private static long held(JsonObject e) {
        return number(e, "positions", 0) + number(e, "entities", 0) + number(e, "creatures", 0) + (e.has("players") ? e.getAsJsonArray("players").size() : 0);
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
     * line {@code delivery} (null: none): its index entry names both.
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
        active.add(c);
        open.incrementAndGet();
        return c;
    }

    /**
     * Keeps with {@code c} what bounds its call beside the person and the agent: the kinds of effect its mind was kept from ({@code dropped}, node keys
     * left out) and the other agents its words came through ({@code via}): its mobs outlive the mind.
     */
    public synchronized void bounds(Change c, java.util.Set<String> dropped, java.util.Set<String> via) {
        JsonArray kinds = new JsonArray();
        dropped.stream().filter(ua.zentix.almighty.policy.effect.Kinds.DROPPABLE::contains).sorted().forEach(kinds::add);
        JsonObject e = index.get(c.id);
        if (e == null) return;
        if (!kinds.isEmpty()) e.add("dropped", kinds);
        JsonArray agents = new JsonArray();
        via.stream().sorted().forEach(agents::add);
        if (!agents.isEmpty()) e.add("via", agents);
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
        if (c.count == 0 && !c.keep && !e.has("history")) {
            index.remove(c.id);
            if (c.listed) store.drop(c.id);
            return;
        }
        // Before its last line: a crash between the two leaves it interrupted, never whole with records missing.
        if (c.out.waiting() || !c.herd.isEmpty()) c.hand(e);
        e.remove("open");
        e.addProperty("positions", c.blocks);
        flagPartial(e, c);
        if (c.entities > 0) e.addProperty("entities", c.entities);
        if (!c.creatures.isEmpty()) e.addProperty("creatures", c.creatures.size());
        if (!c.near.isEmpty()) {
            JsonArray ns = new JsonArray();
            for (UUID u : c.near) ns.add(u.toString());
            e.add("near", ns);
        }
        JsonArray area = area(c);
        if (area != null) e.add("area", area);
        JsonArray acted = chunks(c, p -> p.edits), stood = chunks(c, p -> p.stoodIn);
        if (acted != null) e.add("acted", acted);
        if (stood != null) e.add("stood", stood);
        // It says all its places: an entry without this is from before it did, or was cut by a crash.
        e.addProperty("placed", true);
        if (!c.players.isEmpty()) {
            JsonArray ps = new JsonArray();
            for (UUID u : c.players) ps.add(u.toString());
            e.add("players", ps);
            // Whose items it touched: theirs to restore (Affected). Of anyone else in players it changed only their state.
            JsonArray items = new JsonArray();
            for (UUID u : c.items) items.add(u.toString());
            e.add("items", items);
        }
        // Its file and its index entry, counted once now (later writes to the entry are small: undone, restored).
        e.addProperty("bytes", c.size() + e.toString().length());
        tally(e, 1);
        store.index(e);
        trim(c.id);
    }

    /** A change's file could not be written: said in its entry, though it may have ended by then. */
    private synchronized void failedToDisk(Change c) {
        JsonObject e = index.get(c.id);
        if (e == null || e.has("open")) return;
        tally(e, -1);
        flagPartial(e, c);
        tally(e, 1);
        store.index(e);
    }

    private static long fileBytes(Path f) {
        try {
            return Files.isRegularFile(f) ? Files.size(f) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /** A change that is not fully undoable says so in the index ({@code failed}, {@code truncated}). */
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
            case "unrecorded" -> "it changed what the journal does not record (what execute store or execute summon wrote, a write too large to copy, or a setting of a mod's or datapack's own): undo does not put that back";
            case "script" -> "a script ran: undo puts back what its commands recorded, not what its own code changed in the world";
            case "effects" -> "some of its commands change what undo does not bring back (an advancement, a player's spawn point, a recipe, a biome, a clock paused or sped up, a placed structure or feature; each command's undoable says which): undo restores the rest";
            default -> "its journal could not be written to disk: undo puts back only what was written before that";
        };
    }

    /**
     * The journal's usage ({@code status}): bytes kept and the bound, the oldest change's time and the age bound,
     * changes listed and still open, records kept, and what the bounds dropped since start.
     */
    public synchronized JsonObject pressure() {
        JsonObject o = new JsonObject();
        long held = records;
        for (Change c : active) held += c.count;
        o.addProperty("bytes", bytes);
        o.addProperty("max_bytes", maxBytes);
        o.addProperty("used_percent", Math.round(100.0 * bytes / maxBytes));
        if (!index.isEmpty()) o.addProperty("oldest", time(index.firstEntry().getValue()).toString());
        o.addProperty("max_days", maxAgeMs / (24 * 3600 * 1000.0));
        o.addProperty("records", held);
        o.addProperty("max_change_positions", budget / 2);
        o.addProperty("changes", index.size());
        o.addProperty("open", open.get());
        if (droppedAge > 0) o.addProperty("dropped_by_age", droppedAge);
        if (droppedSize > 0) o.addProperty("dropped_by_size", droppedSize);
        if (droppedCount > 0) o.addProperty("dropped_by_count", droppedCount);
        o.addProperty("max_changes", MAX_CHANGES);
        if (partial > 0) o.addProperty("partial", partial);
        return o;
    }

    private static java.time.Instant time(JsonObject e) {
        return java.time.Instant.ofEpochMilli(e.get("time").getAsLong());
    }

    /** The chunks (or, beyond {@link #AREA_CHUNKS}, the chunk box) a change wrote in, per dimension; null if none. */
    private JsonArray area(Change c) {
        JsonArray area = new JsonArray();
        for (Place p : c.places.values()) {
            if (p.written.isEmpty()) continue;
            var set = p.chunks();
            JsonObject a = chunks(p.dim, set);
            if (a.has("chunks") && claimedNow != null) {
                JsonArray claimed = new JsonArray();
                for (long k : set) if (claimedNow.test(p.dim, k)) claimed.add(k);
                // Chunks some claim kept strangers out of when the change ended: only those can be a victim's claim.
                if (!claimed.isEmpty()) a.add("claimed", claimed);
            }
            area.add(a);
        }
        return area.isEmpty() ? null : area;
    }

    /**
     * As {@link #area}, the chunks of what is no block write: {@code acted}, summons and block entities edited, and {@code stood},
     * where the players it changed were.
     */
    private static JsonArray chunks(Change c, java.util.function.Function<Place, java.util.SortedSet<Long>> of) {
        JsonArray out = new JsonArray();
        for (Place p : c.places.values()) if (!of.apply(p).isEmpty()) out.add(chunks(p.dim, of.apply(p)));
        return out.isEmpty() ? null : out;
    }

    /** Chunks of one dimension as an index entry lists them ({@link Area}). */
    private static JsonObject chunks(String dim, java.util.SortedSet<Long> set) {
        JsonObject a = new JsonObject();
        a.addProperty("dim", dim);
        JsonArray list = new JsonArray();
        if (set.size() <= AREA_CHUNKS) {
            for (long k : set) list.add(k);
            a.add("chunks", list);
            return a;
        }
        int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (long k : set) {
            var at = Mc.chunkPos(k);
            box[0] = Math.min(box[0], Mc.chunkX(at));
            box[1] = Math.min(box[1], Mc.chunkZ(at));
            box[2] = Math.max(box[2], Mc.chunkX(at));
            box[3] = Math.max(box[3], Mc.chunkZ(at));
        }
        for (int v : box) list.add(v);
        a.add("box", list);
        return a;
    }

    /**
     * Changes listed at most, a safety bound beside age and bytes: restore lists walk the index on the server thread, and it
     * is in memory, so its length stays bounded (one busy rule's minute changes: about 14 days).
     */
    public static final int MAX_CHANGES = 20_000;
    /** Ticks between age prunes when no change ends (one minute at 20 TPS). */
    private static final int PRUNE_TICKS = 1200;
    /**
     * What was recorded so far goes to the disk. Whoever writes blocks between ticks calls it before the next tick, which may
     * save them: after a crash the journal knows every block the world has.
     */
    public synchronized void flushRecords() {
        for (Change c : active) c.hand(index.get(c.id));
    }

    /** Tick end: what was recorded this tick goes to the disk. */
    public synchronized void flush() {
        flushRecords();
        // The age bound holds on a quiet server too (pruning otherwise runs as changes end).
        if (++pruneTicks >= PRUNE_TICKS) {
            pruneTicks = 0;
            trim(0);
        }
    }

    /** Wait until all recorded so far is on disk: never on the server thread while it ticks. */
    public void written() {
        store.written().join();
    }

    /** Server stop: close open changes (their files stay undoable). */
    public void stop() {
        synchronized (this) {
            for (Change c : new ArrayList<>(active)) {
                c.refs = 1;
                c.release();
            }
        }
        written();
    }

    /** Whether change {@code id} is listed. */
    public synchronized boolean has(long id) {
        return index.containsKey(id);
    }

    /** Hands every index entry to {@code reader}, newest first: to read, not to change or keep. */
    public synchronized void each(java.util.function.Consumer<JsonObject> reader) {
        index.descendingMap().values().forEach(reader);
    }

    /** Whether change {@code id} still records. */
    public synchronized boolean running(long id) {
        return index.get(id) instanceof JsonObject e && e.has("open");
    }

    public synchronized JsonObject describe(long id) {
        JsonObject e = index.get(id);
        return e == null ? null : e.deepCopy();
    }

    /** The newest changes, newest first. */
    public synchronized JsonArray list(int limit) {
        return list(limit, e -> true);
    }

    /** Of an entry, what is for the server's own lookups and not for agents' listings: where it wrote, where players stood, who was near what it summoned, whom it named. */
    public static final List<String> OWN = List.of("area", "acted", "stood", "placed", "near", "named", "taken");

    /** The newest changes that {@code which} keeps, newest first. */
    public synchronized JsonArray list(int limit, java.util.function.Predicate<JsonObject> which) {
        JsonArray out = new JsonArray();
        for (JsonObject c : index.descendingMap().values()) {
            if (out.size() >= limit) break;
            if (!which.test(c)) continue;
            JsonObject e = c.deepCopy();
            OWN.forEach(e::remove);
            out.add(e);
        }
        return out;
    }

    /** The index entries {@code which} keeps, newest first, with their area (server lookups; copies). */
    public synchronized List<JsonObject> entries(java.util.function.Predicate<JsonObject> which) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonObject e : index.descendingMap().values()) if (which.test(e)) out.add(e.deepCopy());
        return out;
    }

    /** Entries {@link #search} reads at once: two or three ms, however long the test of each. */
    private static final int AT_A_TIME = 1000;

    /**
     * As {@link #entries}, a piece at a time, so that the server never waits for a whole journal's test (40 to 70 ms of a full one):
     * for another thread than the server's. A change that begins meanwhile is not among them.
     */
    public List<JsonObject> search(java.util.function.Predicate<JsonObject> which) {
        List<JsonObject> out = new ArrayList<>();
        long below = Long.MAX_VALUE;
        while (true) {
            synchronized (this) {
                int read = 0;
                for (var e : index.headMap(below, false).descendingMap().entrySet()) {
                    if (which.test(e.getValue())) out.add(e.getValue().deepCopy());
                    below = e.getKey();
                    if (++read == AT_A_TIME) break;
                }
                if (read < AT_A_TIME) return out;
            }
        }
    }

    /**
     * Whether {@code tag} is the summon tag of a listed change made for {@code requester}'s requests, or, with none, of the
     * agent's own unasked ones (the live caps).
     */
    public synchronized boolean summonedBy(String tag, UUID requester, String agent) {
        JsonObject c = index.get(changeOf(tag));
        if (c == null) return false;
        return requester != null ? madeFor(c, requester) : !c.has("requester") && c.get("agent").getAsString().equals(agent);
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
        store.index(index.get(id));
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
        JsonPrimitive theirs = new JsonPrimitive(player.toString());
        for (JsonObject c : index.descendingMap().values()) {
            if (!theirs.equals(c.get("requester")) || isUndo(c) || c.has("undone_by")) continue;
            // What the GM or a program of its wrote in its files is bookkeeping, never "what it did for me": undone by undo {change} or
            // file {action: undo}, not by the player's own undo of their latest change.
            String method = c.get("method").getAsString();
            if (method.equals("file") || method.equals(ua.zentix.almighty.rules.RuleChanges.PUTS)) continue;
            // A rule's change collects writes for up to a minute: it is not the player's latest yet.
            if (c.has("open") && ua.zentix.almighty.rules.RuleChanges.collects(method)) continue;
            return c.deepCopy();
        }
        return null;
    }

    /** Mark a change undone (its undo is a change of its own). */
    public void undone(long id, long by) {
        undone(id, by, 0);
    }

    /**
     * The same where {@code lost} creatures were not found ({@link CreaturesBack}): they are dead, or in a chunk that is not loaded, and nobody can
     * tell which. So it is undone for every list and every "undo the last", and may be undone again by its number, for them alone.
     */
    synchronized void undone(long id, long by, int lost) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (e.has("undone_by")) {
            if (!e.has("undone_rest_by")) e.add("undone_rest_by", new JsonArray());
            e.getAsJsonArray("undone_rest_by").add(by);
        } else e.addProperty("undone_by", by);
        if (lost > 0) e.addProperty("creatures_not_found", lost);
        else e.remove("creatures_not_found");
        store.index(e);
    }

    /** Whether nothing of a listed change is left to undo. */
    static boolean done(JsonObject e) {
        return e.has("undone_by") && !e.has("creatures_not_found");
    }

    /** An undo of change {@code id} needs these creatures no more: kept with its records, for a herd is too many for its line in the index. */
    synchronized void settled(long id, java.util.Collection<UUID> creatures) {
        if (!index.containsKey(id)) return;
        store.records(id, () -> {
            JournalFiles.Writer w = new JournalFiles.Writer();
            creatures.forEach(w::settled);
            return w.take();
        }, e -> LOG.warn("Almighty journal: which creatures of change {} are as they were cannot be written: {}", id, e.toString()));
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
        history(id, history);
        // Not under the lock: the server thread takes it every tick, and would wait for the disk too.
        if (wait) written();
    }

    private synchronized void history(long id, JsonObject history) {
        JsonObject e = index.get(id);
        if (e == null) return;
        if (history != null) {
            // A copy: the caller goes on writing in its own, off the lock, while others read every entry.
            e.add("history", history.deepCopy());
        } else {
            e.remove("history");
            if (!e.has("open") && e.get("method").getAsString().equals("undo") && number(e, "positions", 0) == 0) {
                tally(e, -1);
                drop(id);
                return;
            }
        }
        for (Change c : active) if (c.id == id) c.listed = true;
        store.index(e);
    }

    /** Take a change off the list, with its files. */
    private void drop(long id) {
        unlistAll(index.remove(id));
        store.drop(id);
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
        store.index(index.get(id));
    }

    /**
     * The changes of one request, newest first, that its receipt's [Undo] reverts together, kept in the index so the
     * button undoes the whole request after a restart too: the newest change holds the list ({@code group}),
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
            if (e == null) continue;
            e.addProperty("group_of", key);
            store.index(e);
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
        store.index(index.get(id));
    }

    /**
     * Read a change's records ({@code states}: block state from its saved form), once they are on disk: never on the server
     * thread while it ticks.
     */
    public JournalFiles.Records read(long id, Function<CompoundTag, BlockState> states) throws IOException {
        written();
        if (!Files.exists(store.file(id))) {
            JsonObject e = describe(id);
            if (e != null && held(e) == 0) return JournalFiles.Records.NONE;
        }
        return JournalFiles.read(store.file(id), id, states);
    }

    /**
     * Drop the oldest changes beyond the owner's bounds, by age ({@code journal.max_days}) and by bytes
     * ({@code journal.max_mb}); never an open change, {@code ending} (the change ending now) nor the newest (one
     * that alone outgrows the bound was truncated while it recorded, and says so). Changes are listed oldest first, so
     * this stops at the first one young enough while the bytes fit: its cost is the changes it drops. Never silent:
     * {@code status} counts what was dropped and the owner's log says so, at most once an hour.
     */
    private void trim(long ending) {
        if (index.isEmpty()) return;
        long now = System.currentTimeMillis();
        long newest = index.lastKey();
        int byAge = 0, bySize = 0, byCount = 0;
        for (var it = index.entrySet().iterator(); it.hasNext(); ) {
            var en = it.next();
            long id = en.getKey();
            JsonObject e = en.getValue();
            boolean old = now - e.get("time").getAsLong() > maxAgeMs;
            boolean over = bytes > maxBytes;
            boolean many = index.size() > MAX_CHANGES;
            if (!old && !over && !many) break;
            if (e.has("open") || id == ending || id == newest) continue;
            it.remove();
            unlistAll(e);
            tally(e, -1);
            store.drop(id);
            if (old) byAge++;
            else if (over) bySize++;
            else byCount++;
        }
        if (byAge + bySize + byCount == 0) return;
        droppedAge += byAge;
        droppedSize += bySize;
        droppedCount += byCount;
        unloggedSize += byCount;
        unloggedAge += byAge;
        unloggedSize += bySize;
        if (now - droppedLogAt >= 3_600_000L) {
            droppedLogAt = now;
            LOG.info("Almighty journal: dropped {} changes older than {} days and {} beyond {} MB or " + MAX_CHANGES + " changes; the oldest undoable change is now from {} (journal.max_days, journal.max_mb)",
                    unloggedAge, String.format(java.util.Locale.ROOT, "%.1f", maxAgeMs / 86_400_000.0), unloggedSize, maxBytes >> 20,
                    index.isEmpty() ? "now" : time(index.firstEntry().getValue()));
            unloggedAge = 0;
            unloggedSize = 0;
        }
    }
}
