package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Consistency;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.WorldHistory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Putting back what a logging mod recorded (#744): {@code undo {history: …}}. The logger marks the rows as rolled back
 * and hands them over ({@link WorldHistory.Source#take}); the blocks go back through our own {@link BuildJob#revert}, the
 * containers through {@link HistoryItems}, all inside one journal change, so an undo returns the world as it was and
 * gives the rows back to the logger. Not the logger's own rollback command: it knows no conflicts, no tick budget and
 * no undo of ours.
 *
 * <p>The marks live in the logger's database and our change in the journal, so either can outlive the other. The
 * change's index entry holds the query ({@code history}) with its {@code state}, on disk before the rows are marked:
 * {@code taking} (asked for), {@code taken} (marked, the world being put back) and {@code done}. A change that never
 * reached {@code done} is half done: {@code half_done} says so and how to end it.
 */
public final class HistoryUndo {
    private static final Logger LOG = LogUtils.getLogger();
    /** The longest a call waits for the logger to write what it has in hand, to count or to mark; a mark that comes later is given back. */
    private static final long LIMIT_MS = 30_000;
    /** How often it is asked whether it has written it. */
    private static final long ASK_MS = 250;
    /** Ticks a piece waits for its chunks, as an undo's. */
    static final long CHUNK_WAIT_TICKS = 2400;

    private final GmServer gm;
    private final long limitMs;
    /** Places an undo keeps marked one by one at most, each a query of the logger; beyond it every row stays marked. */
    private static final int KEPT_MAX = 1000;
    /**
     * Work on the logger's marks, one after another and never on the server thread (it reads the whole journal's index):
     * giving back one rollback's rows also touches the others'.
     */
    private CompletableFuture<?> last = CompletableFuture.completedFuture(null);

    public HistoryUndo(GmServer gm) {
        this(gm, LIMIT_MS);
    }

    /** With another wait than the server's (tests). */
    public HistoryUndo(GmServer gm, long limitMs) {
        this.gm = gm;
        this.limitMs = limitMs;
    }

    /** Roll back what {@code q} names. Bridge thread; answers with the last job's description, which holds the whole result. */
    public CompletableFuture<JsonElement> rollback(Caller caller, JsonObject params, WorldHistory.Query q, int waitSeconds) throws RpcException {
        long asked = System.nanoTime();
        String logger = gm.history().name();
        if (logger == null) throw RpcException.unavailable(ua.zentix.almighty.compat.Compat.noHistory(gm.server()));
        gm.gate().require(caller, params, Node.UNDO_ANY, "putting back what others did, from " + logger + "'s log");
        int[] lo = {q.from().getX(), q.from().getY(), q.from().getZ()}, hi = {q.to().getX(), q.to().getY(), q.to().getZ()};
        gm.gate().zone(caller, params, Node.BUILD, q.dim(), lo, hi);
        Gate.Rights rights = caller.agent() == null ? null : gm.gate().rights(caller, params);
        boolean limited = rights != null && !rights.owner();
        ServerLevel level = Dims.level(gm.server(), q.dim());
        Journal.Change change = Journal.current();
        if (change == null) throw RpcException.conflict("A rollback runs only as a call of its own");
        ownCall(change);
        // The later stages run on the logger's and pool threads: the caller and the change go with them.
        Main main = new Main(caller, change);
        return main.run(() -> {
            saving();
            if (limited) {
                String claimed = gm.claimRefusal(Gate.subject(rights), caller.requester(), level, lo[0], lo[2], hi[0], hi[2]);
                if (claimed != null) throw ContentLimits.refusal(ContentLimits.CLAIMS, "Not rolled back: " + claimed);
            }
            gm.consistency().claim(caller, params, !limited, List.of(new Consistency.Box("undo", q.dim(), lo, hi)));
            return null;
        }).thenCompose(v -> free(logger)).thenCompose(v -> written(logger, q, asked)).thenCompose(v -> counted(logger, q, false))
        .thenCompose(n -> ours(change.id, q) ? CompletableFuture.completedFuture(n)
                : counted(logger, q, true).thenCompose(already -> already == 0 ? CompletableFuture.completedFuture(n) : CompletableFuture.failedFuture(
                        RpcException.conflict(already + " of the rows there were rolled back before, not by this game master (" + logger + "'s own command)."
                                + " Undoing this rollback would make them stand again, and their items come back twice: take a smaller box, a"
                                + " shorter time or one player (by) without them, or restore them first. Nothing was changed"))))
        .thenCompose(n -> {
            int most = GmConfig.BUILD_MAX_BLOCKS.get();
            if (n == 0) return CompletableFuture.failedFuture(RpcException.notFound("Nothing logged there in that time is left to put back"));
            if (n > most) {
                return CompletableFuture.failedFuture(RpcException.conflict(logger + " has " + n + " rows there, more than one rollback takes ("
                        + most + ", build_max_blocks): take a smaller box, a shorter time or one player (by). Nothing was changed"));
            }
            return main.run(() -> {
                change.keepNow();
                return null;
            });
        }).thenCompose(v -> take(logger, change.id, q)).thenCompose(t -> CompletableFuture.supplyAsync(() -> Ready.of(t, limited))
                .thenCompose(r -> main.run(() -> start(level, logger, change, q, r)))
                .handle((job, e) -> {
                    if (e == null) return CompletableFuture.completedFuture(job);
                    // Nothing was written yet: the rows go back before the refusal is said.
                    return giveBackAll(change.id, q).<HistoryItems>thenCompose(x -> CompletableFuture.failedFuture(e));
                }).thenCompose(f -> f))
                // The logger's part counts too: the caller asked for an answer within this time.
                .thenCompose(job -> gm.await(job, (int) Math.max(0, waitSeconds - TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - asked))));
    }

    /** The marks of other rollbacks and undos are written: until then the counts say nothing. A stuck logger is said, not queued on. */
    private CompletableFuture<Void> free(String logger) {
        CompletableFuture<?> before;
        synchronized (this) {
            before = last;
        }
        return before.handle((v, e) -> (Void) null).orTimeout(limitMs, TimeUnit.MILLISECONDS).exceptionally(e -> {
            throw new CompletionException(RpcException.conflict(logger + " is still marking the rows of another rollback: try again in a moment"));
        });
    }

    /**
     * The logger has written every row of {@code q}: rolled back with a part of them, places would stay as the rest left
     * them, and be called changed since.
     */
    private CompletableFuture<Void> written(String logger, WorldHistory.Query q, long asked) {
        return gm.history().unwritten(q).copy().orTimeout(limitMs, TimeUnit.MILLISECONDS).exceptionally(e -> {
            throw new CompletionException(failure(logger, e));
        }).thenCompose(n -> {
            if (n == 0) return CompletableFuture.completedFuture(null);
            if (System.nanoTime() - asked > TimeUnit.MILLISECONDS.toNanos(limitMs)) {
                return CompletableFuture.failedFuture(RpcException.conflict(logger + " is still writing its log, " + n + " rows to go: a rollback"
                        + " now would put back only a part. Nothing was changed; ask again in a minute"));
            }
            return CompletableFuture.runAsync(() -> {}, CompletableFuture.delayedExecutor(ASK_MS, TimeUnit.MILLISECONDS))
                    .thenCompose(v -> written(logger, q, asked));
        });
    }

    private CompletableFuture<Long> counted(String logger, WorldHistory.Query q, boolean rolledBack) {
        return gm.history().count(q, rolledBack).copy().orTimeout(limitMs, TimeUnit.MILLISECONDS).exceptionally(e -> {
            throw new CompletionException(failure(logger, e));
        });
    }

    /** Whether a rollback of ours explains rows in {@code q} that are rolled back already. */
    private boolean ours(long id, WorldHistory.Query q) {
        for (JsonObject e : gm.journal().entries()) {
            if (e.get("id").getAsLong() != id && e.get("history") instanceof JsonObject h && WorldHistory.Query.of(h).overlaps(q)
                    && (stands(e, h) || h.has("kept") || h.has("beside"))) return true;
        }
        return false;
    }

    /** Whether change {@code e} is a rollback whose rows are its own to keep marked. */
    private static boolean stands(JsonObject e, JsonObject h) {
        return !h.has("given") && !h.get("state").getAsString().equals("taking") && (!e.has("undone_by") || h.has("kept_all"));
    }

    /**
     * A script's calls share its one change, and the undo of that could not tell what the rollback moved from what the
     * script itself did to other containers.
     */
    static void ownCall(Journal.Change change) throws RpcException {
        if (change != null && change.joinsCalls) {
            throw RpcException.conflict("Rolling back what a logging mod recorded, and undoing that, are calls of their own (undo, build),"
                    + " not part of a script. Nothing was changed");
        }
    }

    /** While a level's saving is off (save-off, a backup) the logger marks nothing until it is on again. Server thread. */
    void saving() throws RpcException {
        for (ServerLevel l : gm.server().getAllLevels()) {
            if (l.noSave) {
                throw RpcException.conflict("The world's saving is off (save-off, or a backup is running), and the logging mod writes nothing"
                        + " meanwhile: roll back or undo a rollback once saving is on again. Nothing was changed");
            }
        }
    }

    private <T> CompletableFuture<T> inTurn(Supplier<CompletableFuture<T>> work) {
        synchronized (this) {
            CompletableFuture<T> next = last.handle((v, e) -> null).thenComposeAsync(v -> work.get());
            last = next;
            return next;
        }
    }

    /**
     * Mark and fetch the rows. The query is on disk first; a call that gives up waiting leaves whoever marks them later
     * to give them back.
     */
    private CompletableFuture<WorldHistory.Taken> take(String logger, long id, WorldHistory.Query q) {
        CompletableFuture<WorldHistory.Taken> out = new CompletableFuture<>();
        AtomicBoolean decided = new AtomicBoolean();
        CompletableFuture<Void> kept = CompletableFuture.runAsync(() -> state(id, q, "taking", true));
        kept.thenCompose(v -> inTurn(() -> gm.history().take(q).handle((t, e) -> {
            if (e == null && decided.compareAndSet(false, true)) {
                state(id, q, "taken", false);
                out.complete(t);
                return CompletableFuture.<Void>completedFuture(null);
            }
            boolean late = !decided.compareAndSet(false, true);
            return unmark(id, List.of(q)).handle((x, no) -> {
                returned(id, q, no);
                if (!late) out.completeExceptionally(failure(logger, e));
                return (Void) null;
            });
        }).thenCompose(f -> f))).whenComplete((v, e) -> {
            if (e != null && decided.compareAndSet(false, true)) out.completeExceptionally(e);
        });
        CompletableFuture.delayedExecutor(limitMs, TimeUnit.MILLISECONDS).execute(() -> {
            if (decided.compareAndSet(false, true)) out.completeExceptionally(failure(logger, new TimeoutException()));
        });
        return out;
    }

    /**
     * The rows of {@code which} stand again in the log, except those whose work still stands: our other standing rollbacks', and
     * those at containers an undo left as they were ({@code kept}). They stay marked, or the next rollback would put the
     * same items back twice. A standing rollback that is an undo of an undo put nothing back where it found a change
     * ({@code left}): those rows are not its own, and stand unless another standing one holds them.
     */
    private CompletableFuture<Void> unmark(long id, List<WorldHistory.Query> which) {
        CompletableFuture<Void> all = CompletableFuture.completedFuture(null);
        for (WorldHistory.Query q : which) all = all.thenCompose(v -> gm.history().giveBack(q));
        // What holds its rows marked, anywhere; and of that, what this unmarked too.
        List<WorldHistory.Query> holders = new ArrayList<>(), standing = new ArrayList<>();
        Map<WorldHistory.Query, Set<Long>> left = new IdentityHashMap<>();
        for (JsonObject e : gm.journal().entries()) {
            if (!(e.get("history") instanceof JsonObject h)) continue;
            WorldHistory.Query other = WorldHistory.Query.of(h);
            List<WorldHistory.Query> holds = new ArrayList<>();
            boolean own = e.get("id").getAsLong() == id;
            if (!own && stands(e, h)) {
                holds.add(other);
                if (h.has("left")) left.put(other, positions(h, "left"));
            } else if (h.has("kept")) for (JsonElement p : h.getAsJsonArray("kept")) holds.add(other.at(BlockPos.of(p.getAsLong())));
            // A rollback the journal has dropped since: whether it was undone is no longer known, so its rows stay marked.
            if (own && h.has("beside")) for (JsonElement b : h.getAsJsonArray("beside")) {
                if (gm.journal().describe(b.getAsJsonObject().get("change").getAsLong()) == null) holds.add(WorldHistory.Query.of(b.getAsJsonObject()));
            }
            holders.addAll(holds);
            if (which.stream().anyMatch(other::overlaps)) standing.addAll(holds);
        }
        // Only marked: that rollback already did their work.
        for (WorldHistory.Query s : standing) {
            all = all.thenCompose(v -> gm.history().take(s)).thenAccept(t -> {});
        }
        for (WorldHistory.Query s : standing) for (long p : left.getOrDefault(s, Set.of())) {
            WorldHistory.Query there = s.at(BlockPos.of(p));
            if (holders.stream().anyMatch(o -> o.overlaps(there) && !left.getOrDefault(o, Set.of()).contains(p))) continue;
            all = all.thenCompose(v -> gm.history().giveBack(there));
        }
        return all;
    }

    private CompletableFuture<Void> giveBackAll(long id, WorldHistory.Query q) {
        return inTurn(() -> unmark(id, List.of(q))).handle((v, e) -> {
            returned(id, q, e);
            return null;
        });
    }

    /** The rows of a rollback that wrote nothing were given back, or ({@code e}) were not. */
    private void returned(long id, WorldHistory.Query q, Throwable e) {
        if (e == null) gm.journal().history(id, null, false);
        else half(id, q);
    }

    private void state(long id, WorldHistory.Query q, String state, boolean wait) {
        JsonObject h = entry(id, q);
        if (state.equals("taking")) {
            JsonArray beside = new JsonArray();
            for (JsonObject e : gm.journal().entries()) {
                if (e.get("id").getAsLong() == id || !(e.get("history") instanceof JsonObject o) || !stands(e, o)) continue;
                WorldHistory.Query other = WorldHistory.Query.of(o);
                if (!other.overlaps(q)) continue;
                JsonObject b = other.json();
                b.addProperty("change", e.get("id").getAsLong());
                beside.add(b);
            }
            if (!beside.isEmpty()) h.add("beside", beside);
        }
        h.addProperty("state", state);
        gm.journal().history(id, h, wait);
    }

    /** What the journal already keeps of this rollback, else its query. */
    private JsonObject entry(long id, WorldHistory.Query q) {
        JsonObject e = gm.journal().describe(id);
        return e != null && e.get("history") instanceof JsonObject h ? h.deepCopy() : q.json();
    }

    private void half(long id, WorldHistory.Query q) {
        JsonObject h = entry(id, q);
        if (!h.get("state").getAsString().equals("giving")) h.addProperty("state", "taken");
        h.addProperty("half_done", halfDone(id));
        gm.journal().history(id, h, false);
        LOG.warn("Almighty: rollback of the world's history, change {}, is half done: {}", id, halfDone(id));
    }

    static String halfDone(long id) {
        return "undo change " + id + ": it takes back what this rollback wrote and gives its rows back to the log";
    }

    /** Everything the jobs need, worked out off the server thread: a rollback may hold millions of rows. */
    private record Ready(WorldHistory.Taken taken, HistoryPlan plan, List<Piece> blocks, List<List<Integer>> items, boolean spreads) {
        static Ready of(WorldHistory.Taken t, boolean limited) {
            HistoryPlan plan = HistoryPlan.of(t, limited);
            List<Piece> blocks = new ArrayList<>();
            for (List<Integer> piece : plan.blockPieces()) blocks.add(Piece.of(plan.blocks(), piece));
            return new Ready(t, plan, blocks, HistoryItems.pieces(plan), plan.blocks().stream().anyMatch(s -> HistoryPlan.spreads(s.before())));
        }
    }

    private record Piece(long[] pos, BlockState[] before, BlockState[] after, CompoundTag[] data) {
        static Piece of(List<WorldHistory.BlockStep> steps, List<Integer> piece) {
            int n = piece.size();
            Piece p = new Piece(new long[n], new BlockState[n], new BlockState[n], new CompoundTag[n]);
            for (int k = 0; k < n; k++) {
                WorldHistory.BlockStep s = steps.get(piece.get(k));
                p.pos[k] = s.pos().asLong();
                p.before[k] = s.before();
                p.after[k] = s.after();
                p.data[k] = s.data();
            }
            return p;
        }
    }

    /** The jobs: blocks piece by piece, then the containers. Server thread. */
    private HistoryItems start(ServerLevel level, String logger, Journal.Change change, WorldHistory.Query q, Ready r) throws RpcException {
        if (r.spreads()) change.unrestorable();
        List<BuildJob> pieces = new ArrayList<>();
        try {
            gm.jobs().admit();
            for (Piece p : r.blocks()) {
                BuildJob job = BuildJob.revert(level, gm.areas(), 0, p.pos(), p.before(), p.after(), p.data(), p.pos().length, null, CHUNK_WAIT_TICKS)
                        .strict();
                if (!pieces.isEmpty()) job.after(pieces.getLast());
                pieces.add(gm.jobs().submit(job));
            }
            HistoryItems items = gm.jobs().submit(new HistoryItems(gm, level, logger, change, pieces, r.taken(), r.plan(), r.items()));
            items.done().thenAccept(d -> ended(items, change, q));
            return items;
        } catch (RpcException | RuntimeException e) {
            for (Job j : pieces) gm.jobs().cancel(j.id());
            throw e;
        }
    }

    /** The last job ended: the change is done, or given back when nothing was written, or half done. Server thread. */
    private void ended(HistoryItems job, Journal.Change change, WorldHistory.Query q) {
        if (job.state() == Job.State.DONE) state(change.id, q, "done", false);
        else if (job.wroteNothing()) giveBackAll(change.id, q);
        else half(change.id, q);
    }

    /**
     * The end of undoing change {@code id}, a rollback ({@code h}: its {@code history}) or the undo of one, by change
     * {@code by} (0: outside any call): its rows stand in the log again, or are marked again, and only then is it undone.
     * What somebody changed since keeps its rows as they are: what those gave is still in the world or with someone, and
     * the next rollback would put it there a second time. {@code boxes}: the containers it left something in or moved
     * something out of; {@code lost}: part of what it wrote is not in the journal.
     *
     * <p>Which containers were put back is on disk before the logger is asked: should that fail, or the server stop, the
     * next undo finds them changed, and nobody but this one changed them.
     *
     * @return what became of the rows, for the answer
     */
    CompletableFuture<String> finish(long id, JsonObject h, long by, Set<Long> boxes, List<Job> jobs, boolean whole, boolean lost) {
        return CompletableFuture.supplyAsync(() -> {
            WorldHistory.Query q = WorldHistory.Query.of(h);
            boolean given = h.has("given"), reached = whole && jobs.stream().allMatch(j -> j.state() == Job.State.DONE);
            Set<Long> back = positions(h, "restored"), kept = new TreeSet<>(boxes);
            for (Job j : jobs) {
                if (j instanceof BuildJob b) {
                    back.addAll(b.boxesBack());
                    kept.addAll(b.conflicts());
                } else if (j instanceof HistoryEdits e) {
                    back.addAll(e.back());
                }
            }
            kept.removeAll(back);
            // The row of a double chest names one half while its items may lie in the other.
            for (long at : List.copyOf(kept)) {
                if (!boxes.contains(at)) continue;
                for (Direction side : Direction.Plane.HORIZONTAL) {
                    long beside = BlockPos.of(at).relative(side).asLong();
                    if (boxes.contains(beside)) kept.add(beside);
                }
            }
            boolean all = kept.size() > KEPT_MAX || !given && (lost || gm.history().name() == null);
            h.add("restored", positions(back));
            for (String old : List.of("kept", "kept_all")) h.remove(old);
            if (reached) h.addProperty("state", "giving");
            if (reached && !given && all) h.addProperty("kept_all", true);
            if (reached && !given && !all && !kept.isEmpty()) h.add("kept", positions(kept));
            gm.journal().history(id, h, true);
            if (!reached) {
                return CompletableFuture.completedFuture("not undone yet: part of it could not be reached, so its rows still count as "
                        + (given ? "standing" : "rolled back") + "; undo it again");
            }
            // Marked again: not where nothing was put back, now or by the undo of an undo this one goes back to.
            Set<Long> leaves = positions(h, "left");
            if (given) leaves.addAll(kept);
            List<WorldHistory.Query> left = leaves.stream().map(p -> q.at(BlockPos.of(p))).toList();
            return inTurn(() -> (given ? gm.history().take(q).thenCompose(t -> all ? CompletableFuture.completedFuture(null) : unmark(id, left))
                    : all ? CompletableFuture.<Void>completedFuture(null) : unmark(id, List.of(q))).thenRun(() -> {
                h.remove("restored");
                h.remove("half_done");
                h.addProperty("state", "done");
                gm.journal().history(id, h, false);
                if (by != 0) {
                    JsonObject mine = q.json();
                    mine.addProperty("state", "done");
                    if (!given) mine.addProperty("given", true);
                    if (!leaves.isEmpty() && !(given && all)) mine.add("left", positions(leaves));
                    gm.journal().history(by, mine, false);
                }
                // Within its turn: the next one must not take it for standing.
                gm.journal().undone(id, by);
            })).handle((v, e) -> {
                if (e == null) return said(given, all, kept.size());
                half(id, q);
                throw e instanceof CompletionException c ? c : new CompletionException(e);
            });
        }).thenCompose(f -> f);
    }

    private static String said(boolean given, boolean all, int kept) {
        if (given) {
            return "its rows count as rolled back in the server's log again" + (kept == 0 ? "" : all ? ", also those of the " + places(kept)
                    + " someone changed since, where nothing was put back" : ", but not those at " + places(kept)
                    + " someone changed since: nothing was put back there");
        }
        if (all) {
            return "its rows still count as rolled back in the server's log: too much of it was changed since, not all of what it wrote is known,"
                    + " or there is no logging mod now";
        }
        return "its rows are in the server's log again as they were before it" + (kept == 0 ? "" : ", but not those at " + places(kept)
                + " someone changed since: what those rows gave is still there or with someone");
    }

    private static String places(int n) {
        return n == 1 ? "1 place" : n + " places";
    }

    static Set<Long> positions(JsonObject h, String key) {
        Set<Long> out = new HashSet<>();
        if (h != null && h.has(key)) for (JsonElement p : h.getAsJsonArray(key)) out.add(p.getAsLong());
        return out;
    }

    private static JsonArray positions(Collection<Long> at) {
        JsonArray a = new JsonArray();
        at.forEach(a::add);
        return a;
    }

    private static RpcException failure(String logger, Throwable e) {
        Throwable why = e;
        while (why instanceof CompletionException && why.getCause() != null) why = why.getCause();
        if (why instanceof RpcException r) return r;
        return RpcException.unavailable(why instanceof TimeoutException
                ? logger + " did not answer in time: nothing was put back, and rows it still marks are given back to its log. Try again later,"
                        + " with a smaller box or a shorter time"
                : logger + " failed: " + why + ". Nothing was put back");
    }

    /** The server thread, as the call that began. */
    private final class Main {
        private final Caller caller;
        private final Journal.Change change;

        Main(Caller caller, Journal.Change change) {
            this.caller = caller;
            this.change = change;
        }

        <T> CompletableFuture<T> run(GmServer.MainCall<T> call) {
            return Dispatch.as(caller, () -> Journal.with(change, () -> gm.onMain(call)));
        }
    }
}
