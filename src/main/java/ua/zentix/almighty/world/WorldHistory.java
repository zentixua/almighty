package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.slf4j.Logger;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Who changed what in the world, as an installed logging mod recorded it ({@code compat/<mod>}, #744). Almighty keeps no
 * such log itself: its own journal holds only the game master's operations.
 */
public final class WorldHistory {
    private static final Logger LOG = LogUtils.getLogger();

    private static final Direction.Axis[] AXES = Direction.Axis.values();

    /** Which rows: a box in one dimension (corners inclusive), a time window (inclusive), one player and one cause; null: any. */
    public record Query(String dim, BlockPos from, BlockPos to, Instant since, Instant until, UUID player, String source) {
        /** As the journal keeps it beside a rollback's change ({@code audit/HistoryUndo}). */
        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("dimension", dim);
            JsonArray box = new JsonArray();
            for (int v : new int[] {from.getX(), from.getY(), from.getZ(), to.getX(), to.getY(), to.getZ()}) box.add(v);
            o.add("box", box);
            o.addProperty("since", since.toEpochMilli());
            o.addProperty("until", until.toEpochMilli());
            if (player != null) o.addProperty("player", player.toString());
            if (source != null) o.addProperty("source", source);
            return o;
        }

        public static Query of(JsonObject o) {
            JsonArray b = o.getAsJsonArray("box");
            return new Query(o.get("dimension").getAsString(), new BlockPos(b.get(0).getAsInt(), b.get(1).getAsInt(), b.get(2).getAsInt()),
                    new BlockPos(b.get(3).getAsInt(), b.get(4).getAsInt(), b.get(5).getAsInt()), Instant.ofEpochMilli(o.get("since").getAsLong()),
                    Instant.ofEpochMilli(o.get("until").getAsLong()), o.has("player") ? UUID.fromString(o.get("player").getAsString()) : null,
                    o.has("source") ? o.get("source").getAsString() : null);
        }

        /** The same rows at one position. */
        public Query at(BlockPos pos) {
            return new Query(dim, pos, pos, since, until, player, source);
        }

        /**
         * The same rows but for those at {@code places} (packed positions): boxes that share no position, at most six for each
         * place and one more. Cut along x first, by which loggers find their rows.
         */
        public List<Query> without(Collection<Long> places) {
            List<Query> out = new ArrayList<>();
            cut(from, to, places.stream().map(BlockPos::of).filter(p -> BoundingBox.fromCorners(from, to).isInside(p)).toList(), 0, out);
            return out;
        }

        /** The box from {@code lo} to {@code hi}, all of whose {@code places} share their coordinates on the axes before {@code axis}. */
        private void cut(BlockPos lo, BlockPos hi, List<BlockPos> places, int axis, List<Query> out) {
            if (places.isEmpty()) {
                out.add(new Query(dim, lo, hi, since, until, player, source));
                return;
            }
            if (axis == AXES.length) return;
            Direction.Axis a = AXES[axis];
            int next = lo.get(a);
            for (var at : places.stream().collect(Collectors.groupingBy(p -> p.get(a), TreeMap::new, Collectors.toList())).entrySet()) {
                int here = at.getKey();
                if (here > next) cut(with(lo, a, next), with(hi, a, here - 1), List.of(), axis, out);
                cut(with(lo, a, here), with(hi, a, here), at.getValue(), axis + 1, out);
                next = here + 1;
            }
            if (next <= hi.get(a)) cut(with(lo, a, next), hi, List.of(), axis, out);
        }

        private static BlockPos with(BlockPos p, Direction.Axis a, int v) {
            return p.relative(a, v - p.get(a));
        }

        /** Whether one recorded change can be in both (whoever made it: the safe answer for {@code audit/HistoryUndo}). */
        public boolean overlaps(Query o) {
            return dim.equals(o.dim) && !since.isAfter(o.until) && !o.since.isAfter(until)
                    && from.getX() <= o.to.getX() && o.from.getX() <= to.getX() && from.getY() <= o.to.getY() && o.from.getY() <= to.getY()
                    && from.getZ() <= o.to.getZ() && o.from.getZ() <= to.getZ();
        }
    }

    /**
     * One recorded change. {@code action}: the logger's own word ({@code block-break}, {@code item-remove} …);
     * {@code source}: what did it ({@code player}, {@code tnt} …), {@code player} beside it when the logger knows whose act it was;
     * {@code object}: the block, item or entity id, {@code was}: the block it replaced (null: no other block);
     * {@code count}: items moved, else 1.
     */
    public record Row(Instant time, String action, UUID player, String playerName, String source, BlockPos pos, String object,
                      String was, int count, boolean rolledBack) {
        /** A block or what a container holds: what a place looked like, as against who died, fought or dropped things there. */
        public boolean ofPlace() {
            return action.startsWith("block-") || action.equals("item-insert") || action.equals("item-remove");
        }
    }

    /** One page of the logger's rows, newest first; pages count from 1 and their size is the logger's own. */
    public record Page(List<Row> rows, int page, int pages) {}

    /** One block row to take back, {@code order} growing as the logger wrote them: its states and what its block entity held; {@code data} null: nothing. A state is null when its mod is gone. */
    public record BlockStep(long order, BlockPos pos, BlockState before, BlockState after, CompoundTag data) {}

    /** One container row to take back, done by the logger's own code on the server thread, whose chunks must be ready. */
    public interface ItemStep {
        /** Its place among the block rows ({@link BlockStep#order}); what a broken container spilled has that break's. */
        long order();

        BlockPos pos();

        /** What it moved, and the player it was taken by; null: put in, or nobody the logger knows. */
        String item();

        int count();

        String takenBy();

        /** False: it did not fit, or what it would take out is gone. */
        boolean apply(MinecraftServer server);
    }

    /**
     * What a rollback has to do, each oldest first. Rows it cannot take back: {@code drops} (items dropped and picked up) and {@code other} (kills, signs edited …).
     */
    public record Taken(List<BlockStep> blocks, List<ItemStep> items, int drops, int other) {}

    /** One logging mod. Its futures complete on the mod's own threads. */
    public interface Source {
        String name();

        /** The longest one call waits for its answer. */
        default int seconds() {
            return 10;
        }

        CompletableFuture<Page> read(Query query, int page);

        /**
         * How many rows the logger has in hand and not yet in its log, while some of them may be {@code query}'s; 0: its log
         * holds all of those. A mod that logs a collapse hands it hundreds of thousands at once.
         */
        CompletableFuture<Integer> unwritten(Query query);

        /** Rows of {@code query} that stand, or with {@code rolledBack} those rolled back already. */
        CompletableFuture<Long> count(Query query, boolean rolledBack);

        /** Those rows, marked in the logger as rolled back: neither it nor we take them again. */
        CompletableFuture<Taken> take(Query query);

        /** Marks every row of {@code query} as standing again. */
        CompletableFuture<Void> giveBack(Query query);
    }

    private volatile Source source;

    public WorldHistory(Source source) {
        this.source = source;
    }

    /** GameTest: another source from now on (null: none); returns the one it replaces, to be put back. */
    public synchronized Source swap(Source s) {
        Source before = source;
        source = s;
        return before;
    }

    /** The logging mod read here, or null: none is installed (or its interface has changed: {@link #guarded}). */
    public String name() {
        Source s = source;
        return s == null ? null : s.name();
    }

    /** The longest a call waits for the logging mod. */
    public int seconds() {
        Source s = source;
        return s == null ? 0 : s.seconds();
    }

    /** Asks the logging mod; fails when there is none. */
    public <T> CompletableFuture<T> ask(Function<Source, CompletableFuture<T>> call) {
        Source s = source;
        return s == null ? CompletableFuture.failedFuture(new IllegalStateException("no logging mod")) : guarded(s, () -> call.apply(s));
    }

    /**
     * A call into the mod. Another version of it may lack what we call: that {@link LinkageError} comes from the call
     * or, since the mod works on its own threads, inside the future; either way this source is turned off with one log
     * line and the call fails as any other, never the server.
     */
    private <T> CompletableFuture<T> guarded(Source s, Supplier<CompletableFuture<T>> call) {
        CompletableFuture<T> f;
        try {
            f = call.get();
        } catch (LinkageError | RuntimeException e) {
            f = CompletableFuture.failedFuture(e);
        }
        return f.whenComplete((v, e) -> {
            for (Throwable t = e; t != null; t = t.getCause()) if (t instanceof LinkageError) off(s, t);
        });
    }

    private synchronized void off(Source s, Throwable why) {
        if (source != s) return;
        source = null;
        LOG.warn("Almighty: this version of {} has another interface than the one Almighty reads, so the world's history is off until"
                + " the restart with a version that fits: {}", s.name(), why.toString());
    }
}
