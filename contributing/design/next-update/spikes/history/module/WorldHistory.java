package ua.zentix.almighty.world;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.state.BlockState;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** What an installed logging mod recorded about the world ({@code compat/<mod>}); Almighty records none of it itself. */
public final class WorldHistory {
    private WorldHistory() {}

    /** Which rows: a box in one dimension (corners inclusive), a time window, one player or one other source; null: any. */
    public record Query(String dim, BlockPos from, BlockPos to, Instant since, Instant until, UUID player, String source) {}

    /**
     * One recorded change, newest first in a page. {@code before}/{@code after}: the block's states (a block row), else null;
     * {@code data}: the block entity it held; {@code object}: the block, item or entity id, {@code count}: items moved.
     */
    public record Row(long id, Instant time, String action, UUID player, String playerName, String source, BlockPos pos,
                      String object, int count, BlockState before, BlockState after, CompoundTag data, boolean rolledBack) {}

    public record Page(List<Row> rows, int page, int pages) {}

    /** One container row of a rollback, put back by the logger's own code on the server thread: false: it did not fit or was gone. */
    public interface ItemStep {
        BlockPos pos();

        boolean apply(MinecraftServer server);
    }

    /** What a rollback has to write: block rows oldest first, then item steps newest first. */
    public record Taken(List<Row> blocks, List<ItemStep> items, int unsupported) {}

    /** One logging mod. Every future completes off the server thread. */
    public interface Source {
        String name();

        CompletableFuture<Page> read(Query query, int page);

        CompletableFuture<Long> count(Query query);

        /** The rows not yet rolled back, marked rolled back in the logger: its own commands then skip them. */
        CompletableFuture<Taken> take(Query query);

        /** Marks them as standing again (our undo of the rollback). */
        CompletableFuture<Void> giveBack(Query query);
    }
}
