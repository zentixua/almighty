package ua.zentix.almighty.engine.behavior;

import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.engine.Warm;
import ua.zentix.almighty.engine.api.utils.Helper;
import ua.zentix.almighty.engine.utils.BlockStateInterface;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One bot's search for a way, off the tick (written for Almighty), on foot ({@link PathingBehavior}) and in flight alike: the blocks around
 * it are copied a few columns a tick, then the one worker all bots share searches the copy. Server thread.
 */
public final class Lookout<T> {
    /** One thread of the lowest priority for every bot's searches; a daemon, so it never holds up a stopping server. */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Almighty bot paths");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static final AtomicBoolean WARMED = new AtomicBoolean();
    /** Columns of the copy per tick: at most 0.4 ms once warm. */
    private static final int COLUMNS = 24;

    private BlockStateInterface.Copy copy;
    private Future<T> result;
    private Runnable stop;

    /** Loads the engine's classes and block tables on the worker, once a JVM: 36 ms of a tick at the first walk otherwise. */
    public static void warm() {
        if (WARMED.compareAndSet(false, true)) WORKER.execute(Warm::run);
    }

    /** Returns once every search asked for so far has ended (GameTest: its ticks run without pauses and would outrun one). */
    public static void awaitSearches() {
        try {
            WORKER.submit(() -> { }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Neither copying nor searching. */
    public boolean idle() {
        return copy == null && result == null;
    }

    public boolean copying() {
        return copy != null;
    }

    public boolean searching() {
        return result != null;
    }

    public boolean done() {
        return result != null && result.isDone();
    }

    /**
     * Some more of the copy: once it is whole, that copy, and null before.
     *
     * @param radius chunks each way; it counts when a copy is begun
     * @param age ticks a column that another bot copied may be old, to be taken instead of a new one; 0: none of theirs
     */
    public BlockStateInterface.Copy copy(ServerLevel level, int cx, int cz, int radius, int age) {
        // Begun elsewhere (a teleport, a pause in the middle of it): anew from here.
        if (copy == null || !copy.around(cx, cz)) copy = new BlockStateInterface.Copy(cx, cz, radius, age);
        if (!copy.step(level, COLUMNS)) return null;
        BlockStateInterface.Copy whole = copy;
        copy = null;
        return whole;
    }

    /** @param stop asks the search to end early */
    public void search(Callable<T> search, Runnable stop) {
        this.stop = stop;
        result = WORKER.submit(search);
    }

    /** What a search that is done found; null when it failed. */
    public T take() {
        try {
            return result.get();
        } catch (InterruptedException | ExecutionException e) {
            Helper.LOG.warn("Path search failed", e);
            return null;
        } finally {
            result = null;
            stop = null;
        }
    }

    public void forget() {
        if (stop != null) stop.run();
        // One still in the queue never runs: the other bots wait for the same worker.
        if (result != null) result.cancel(false);
        stop = null;
        result = null;
        copy = null;
    }
}
