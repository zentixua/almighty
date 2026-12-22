package ua.zentix.almighty.world;

import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Who changed what in the world, as an installed logging mod recorded it ({@code compat/<mod>}, #744). Almighty keeps no
 * such log itself: its own journal holds only the game master's operations.
 */
public final class WorldHistory {
    private static final Logger LOG = LogUtils.getLogger();

    /** Which rows: a box in one dimension (corners inclusive), a time window (inclusive), one player and one cause; null: any. */
    public record Query(String dim, BlockPos from, BlockPos to, Instant since, Instant until, UUID player, String source) {}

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

    /** One logging mod. Its futures complete on the mod's own threads. */
    public interface Source {
        String name();

        CompletableFuture<Page> read(Query query, int page);
    }

    private static volatile Source test;
    private volatile Source source;

    public WorldHistory(Source source) {
        this.source = source;
    }

    /** GameTest: a source standing in for a logging mod. */
    public static void testSource(Source s) {
        test = s;
    }

    private Source source() {
        Source t = test;
        return t != null ? t : source;
    }

    /** The logging mod read here, or null: none is installed (or its interface has changed: {@link #guarded}). */
    public String name() {
        Source s = source();
        return s == null ? null : s.name();
    }

    /** One page of what the logging mod recorded; fails when there is none. */
    public CompletableFuture<Page> read(Query query, int page) {
        Source s = source();
        return s == null ? CompletableFuture.failedFuture(new IllegalStateException("no logging mod"))
                : guarded(s, () -> s.read(query, page));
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
