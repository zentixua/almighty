package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.UnsafeRegions;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * Commands that compute for seconds before they touch the world: those that only search ({@link #COMMANDS}; one absent
 * biome: 9 s measured on a modpack) and those that put a structure together ({@link #PLACES}; a village of depth 20: 11 s with
 * Lithium, 64 s without, where the watchdog stops the server). Vanilla does it all inside one tick. Here the line still runs vanilla's
 * way on the server thread, {@code execute} and its selectors, places and conditions included; only its last command
 * is handed over with the source vanilla made for it and runs unchanged on this class's own thread as a job,
 * and the call answers when it is done. A search asked by a caller that cannot wait (a function, a rule, {@code gm.sync}, a bot) is
 * refused by the deny list with this way named.
 *
 * <p>A structure is put together as vanilla's world generation does it on its workers: from the generator's noise, the templates and the
 * seed, no block or chunk read. Where the command would then write a piece (a jigsaw) or a chunk of the structure, it hands that step over
 * ({@link #instead}, {@code mixin/StructureStartMixin}, {@code mixin/PoolElementStructurePieceMixin}), and the job takes vanilla's own steps in
 * vanilla's order within the tick budget, their chunks loaded first. So a tick passes its budget by one step at most. The lines after it wait
 * until it stands ({@link Call#then}); a rule or {@code gm.sync}, which cannot wait, is answered with the job ({@link #begin}).
 * Behind {@code execute store} or {@code return}, and in a pack's own function, the number is needed at once: vanilla's way.
 *
 * <p>Prior art: the Async Locator family of mods runs the same two vanilla searches on its own pool. Why they are safe off the
 * server thread: a biome search samples the biome source, as vanilla's world generation does on its workers, and reads
 * no chunk; a structure search asks a cache the server thread writes and may need a chunk, so here it has a cache of its
 * own ({@code mixin/StructureCheckMixin}) and waits for the chunk itself ({@link #chunk}). {@code locate poi} is not here: it
 * reads the saved points of interest, which only the server thread may, within 256 blocks.
 */
public final class Searches {
    private static final Logger LOG = LogUtils.getLogger();

    /**
     * The searches, by the literals they start with. Java, not data: that a command may leave the server thread is a
     * property of its code, which no datapack can grant.
     *
     * <p>Names of vanilla's own commands, here and in {@link #PLACES}, as the game has no sign to go by. A command is opaque code: neither Brigadier, vanilla nor a loader
     * says what it reads and writes. What vanilla does itself on its workers are methods of world generation, not commands, and a command that calls
     * one is safe there only if all the rest of it is: these four were read for that, and their only writes to the world are two methods that can
     * be kept for later. A mod's command may touch the world on either side of such a call. Stopping any command at the call and going on
     * with it later would take running commands on a thread that is not the server's while that one stands still for them: there the game waits for
     * chunks, and mods for the server, without end.
     */
    public static final Set<List<String>> COMMANDS = Set.of(List.of("locate", "biome"), List.of("locate", "structure"));
    /** Those that put a structure together and then write it. Java, not data, as {@link #COMMANDS}. */
    private static final Set<List<String>> PLACES = Set.of(List.of("place", "jigsaw"), List.of("place", "structure"));
    /** How long a call waits for its searches, as the other tools' default wait; then it answers with the job. */
    private static final int WAIT_SECONDS = 30;

    /**
     * One thread, so searches never crowd out world generation. Each job puts its next search at the end of the queue:
     * jobs take turns, and a long one never keeps the others waiting for all of it.
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(SearchThread::new);
    /** A thread of its own for structures: one of them may take a minute, which no search should wait for. */
    private final ExecutorService assembler = Executors.newSingleThreadExecutor(work -> {
        Thread t = new PlaceThread(work);
        t.setDaemon(true);
        return t;
    });

    /** Where a structure is put together: what its command would write is kept here instead. */
    private static final class PlaceThread extends Thread {
        private SearchJob job;
        /** The structure its command puts together now. */
        private Structure structure;

        PlaceThread(Runnable work) {
            super(work, "Almighty structures");
        }
    }

    /** One structure a line puts down: vanilla's own steps in their order, and what the answer says of it. */
    private static final class Structure {
        private ServerLevel level;
        private final Deque<Runnable> steps = new ArrayDeque<>();
        private final List<StructurePiece> pieces = new ArrayList<>();
        /** What its last step was of: each such whole brings its pieces once. */
        private Object last;
        /** Called once its last step is taken. */
        private Runnable stands;

        /** Where its pieces are: some settle on the ground only as they are placed. */
        BoundingBox box() {
            return BoundingBox.encapsulatingBoxes(pieces.stream().map(StructurePiece::getBoundingBox).toList()).orElseThrow();
        }
    }

    /** Whether this is the thread that puts structures together. Asked at every piece the world generates: cheap. */
    public static boolean assembles() {
        return Thread.currentThread() instanceof PlaceThread;
    }

    /**
     * Called where vanilla writes a piece, or one chunk of a structure, into the world: on the thread that puts structures together the
     * step is kept for the job and true is returned, so vanilla writes nothing there. {@code of}: what it is a step of, {@code pieces}
     * those of that whole. Any other thread: false.
     */
    public static boolean instead(LevelAccessor level, Object of, List<? extends StructurePiece> pieces, Runnable step) {
        if (!(Thread.currentThread() instanceof PlaceThread t) || !(level instanceof ServerLevel at)) return false;
        Structure s = t.structure;
        s.level = at;
        s.steps.add(step);
        if (s.last != of) {
            s.last = of;
            s.pieces.addAll(pieces);
        }
        return true;
    }

    /** Called for each piece whose neighbours vanilla looks for: a cancelled job's structure goes no further. */
    public static void assembling() {
        if (Thread.currentThread() instanceof PlaceThread t && t.job.over) throw new Ended("It was cancelled");
    }

    private static final class SearchThread extends Thread {
        /** The job whose search runs now, and when that search began. */
        SearchJob job;
        long since;

        SearchThread(Runnable work) {
            super(work, "Almighty search");
            setDaemon(true);
        }
    }

    /** Whether this is a search's thread. */
    public static boolean searching() {
        return Thread.currentThread() instanceof SearchThread;
    }

    /**
     * The longest one search may take. A structure search has no end of its own worth waiting for: where a structure cannot
     * be told absent without its chunk (a world without structures), it loads all 40 401 candidate chunks of its radius.
     */
    private static final long SEARCH_NANOS = 60_000_000_000L;

    /** Called at each step of a structure search: ends one that was cancelled or ran out of time. */
    private static void goOn() {
        SearchThread t = (SearchThread) Thread.currentThread();
        if (t.job.over) throw new Ended("The search was cancelled");
        if (System.nanoTime() - t.since > SEARCH_NANOS) throw new Ended("Nothing found within 60 s from here: search from another place (execute positioned)");
    }

    /** The search thread's own record beside the level's. */
    public static StructureCheck record(StructureCheck level) {
        goOn();
        return ((StructureRecord) level).almighty$searching();
    }

    /** Vanilla's record of structures with a second one for the search thread ({@code mixin/StructureCheckMixin}). */
    public interface StructureRecord {
        StructureCheck almighty$searching();
    }

    /**
     * A chunk a search needs, waited for on the search thread while the server ticks on. A ticket of the mod's own holds it
     * meanwhile: vanilla's for one request lasts a tick, and a chunk slower than that would be given up.
     */
    public static ChunkAccess chunk(ServerLevel level, int x, int z, ChunkStatus status) {
        goOn();
        // A mod's own chunks (ship plots) take no ticket of ours, and removing one there would unload them (world/Areas).
        UnsafeRegions.Region unsafe = UnsafeRegions.at(x << 4) != null ? UnsafeRegions.at(x << 4) : UnsafeRegions.at(z << 4);
        if (unsafe != null) throw new Ended(unsafe.command());
        MinecraftServer server = level.getServer();
        try {
            server.submit(() -> Areas.hold(level, x, z, status)).get();
            try {
                ChunkAccess chunk = level.getChunkSource().getChunkFuture(x, z, status, true).get().orElse(null);
                if (chunk == null) throw new IllegalStateException("chunk " + x + " " + z + " did not load");
                return chunk;
            } finally {
                server.execute(() -> Areas.letGo(level, x, z, status));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Ended("the server is stopping");
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }

    /** A search ended before it was done, as it should. */
    private static final class Ended extends RuntimeException {
        Ended(String why) {
            super(why, null, false, false);
        }
    }

    /**
     * Whether a parsed command can be searched off the tick: it is whole and ends in one of {@link #COMMANDS}. Not behind
     * {@code execute store}, which needs the number within the tick.
     */
    public static boolean asked(ParseResults<CommandSourceStack> parsed) {
        if (!CommandWalk.complete(parsed)) return false;
        List<String> path = CommandWalk.path(parsed);
        return path.size() >= 2 && COMMANDS.contains(path.subList(0, 2)) && !CommandWalk.literals(parsed).contains("store");
    }

    /** Whether a parsed command puts a structure down off the tick: it is whole, ends in one of {@link #PLACES}, and nothing needs its number within the tick. */
    static boolean places(ParseResults<CommandSourceStack> parsed) {
        if (!CommandWalk.complete(parsed)) return false;
        List<String> path = CommandWalk.path(parsed), literals = CommandWalk.literals(parsed);
        return path.size() >= 2 && PLACES.contains(path.subList(0, 2)) && !literals.contains("store") && !literals.contains("return");
    }

    private static boolean places(Effect e) {
        return e.path().size() >= 2 && PLACES.contains(e.path().subList(0, 2));
    }

    /** What one call hands over: {@link Call#submit} on the server thread once its lines ran, {@link Call#answer} after that. */
    public Call call(GmServer gm) {
        return new Call(gm, false);
    }

    /** As above for a function's lines, which wait for a structure but may not search. */
    public Call places(GmServer gm) {
        return new Call(gm, true);
    }

    /** At server stop: the thread ends; a search under way is interrupted where it waits for a chunk. */
    public void stop() {
        worker.shutdownNow();
        assembler.shutdownNow();
    }

    /** One command line: what vanilla handed over of it (one per {@code execute} fork) and, once done, its result. */
    static final class Line {
        private final String command;
        private final CommandRunner.Capture capture;
        /** It puts structures down: its own thread, and steps in the world. */
        private final boolean place;
        private final List<Run> runs = new ArrayList<>();
        /** The line's result; read once set. */
        private volatile JsonObject result;
        private int next;
        /** What is put together and not yet begun in the world, in the order of its forks. */
        private final Deque<Structure> structures = new ArrayDeque<>();
        private int pieces;
        private BoundingBox box;
        /** The longest it held the server thread at a stretch, in nanoseconds. */
        private long longest;
        /** What goes on once it is done: the lines after one that places. */
        private Runnable then;

        private record Run(Command<CommandSourceStack> search, CommandContext<CommandSourceStack> context) {}

        Line(String command, CommandRunner.Capture capture, boolean place) {
            this.command = command;
            this.capture = capture;
            this.place = place;
        }

        /** In place of the line's last command: remembers it with the source it would have run with. */
        Command<CommandSourceStack> instead(Command<CommandSourceStack> search) {
            return context -> {
                runs.add(new Run(search, context));
                return Command.SINGLE_SUCCESS;
            };
        }

        /** Whether vanilla reached the command (an {@code execute} may match nothing or fail). */
        boolean reached() {
            return !runs.isEmpty();
        }

        /** It held the server thread for {@code nanos}: as vanilla ran the line up to its last command, or in a turn of its job. */
        void held(long nanos) {
            longest = Math.max(longest, nanos);
        }

        /** One more of its commands (its own thread); true once none is left. */
        private boolean search() {
            Run r = runs.get(next++);
            Structure s = new Structure();
            if (Thread.currentThread() instanceof PlaceThread t) t.structure = s;
            int said = capture.output.size();
            try {
                int value = r.search().run(r.context());
                if (s.steps.isEmpty()) {
                    capture.callback().onResult(true, value);
                } else {
                    // Vanilla says it stands; it is told once it does.
                    List<String> out = capture.output.subList(said, capture.output.size());
                    List<String> says = List.copyOf(out);
                    out.clear();
                    s.stands = () -> {
                        capture.output.addAll(says);
                        capture.callback().onResult(true, value);
                        pieces += s.pieces.size();
                        box = box == null ? s.box() : BoundingBox.encapsulatingBoxes(List.of(box, s.box())).orElseThrow();
                    };
                    structures.add(s);
                }
            } catch (CommandSyntaxException e) {
                r.context().getSource().sendFailure(ComponentUtils.fromMessage(e.getRawMessage()));
                capture.callback().onResult(false, 0);
            } catch (Ended e) {
                failed(e.getMessage());
            } catch (Throwable e) {
                // A mod's world generation may fail in any way: the line says so, and the call is still answered.
                LOG.warn("GM: /{} failed", command, e);
                failed(e.toString());
            }
            if (next < runs.size()) return false;
            if (structures.isEmpty()) done();
            return true;
        }

        private void failed(String why) {
            capture.errors.add(why);
            capture.callback().onResult(false, 0);
        }

        private void done() {
            JsonObject out = capture.describe("command", command);
            if (box != null) {
                out.addProperty("pieces", pieces);
                out.add("from", corner(box.minX(), box.minY(), box.minZ()));
                out.add("to", corner(box.maxX(), box.maxY(), box.maxZ()));
            }
            CommandRunner.held(runs.get(0).context().getSource().getServer(), out, longest);
            result = out;
        }

        private static JsonArray corner(int x, int y, int z) {
            JsonArray out = new JsonArray();
            out.add(x);
            out.add(y);
            out.add(z);
            return out;
        }
    }

    /** What one job has to do and to tell. */
    private static final class Batch {
        private final List<Line> lines = new ArrayList<>();
        /** The answer's lines from the first one handed over, in the call's order. */
        private final List<Function<SearchJob, JsonObject>> told = new ArrayList<>();
        /** The lines that wait until the structure before them stands. */
        private List<String> waiting = List.of();
    }

    /** What one call hands over. Server thread, but for {@link #answer}. */
    public final class Call {
        private final GmServer gm;
        /** A function's: its searches are refused, since each would hold up the lines after it. */
        private final boolean placesOnly;
        /** The answer's object of each line handed over before the call was answered. */
        private final List<JsonObject> places = new ArrayList<>();
        private Batch batch = new Batch();
        private JsonObject last;
        private SearchJob job;

        private Call(GmServer gm, boolean placesOnly) {
            this.gm = gm;
            this.placesOnly = placesOnly;
        }

        /** Before any line runs: whether the caller may have one more job, if a line needs it. */
        public void admit(List<Effect> effects) throws RpcException {
            for (Effect e : effects) {
                if (!places(e) && (e.path().size() < 2 || !COMMANDS.contains(e.path().subList(0, 2)))) continue;
                gm.jobs().admit();
                return;
            }
        }

        /** The line that hands its last command over, or null: it runs whole as vanilla runs it. */
        Line takes(ParseResults<CommandSourceStack> parsed, String command, CommandRunner.Capture capture) {
            boolean place = Searches.places(parsed);
            return place || !placesOnly && asked(parsed) ? new Line(command, capture, place) : null;
        }

        /** The answer's object for a line handed over: filled in by {@link #answer}. */
        JsonObject add(Line line) {
            JsonObject place = new JsonObject();
            place.addProperty("command", line.command);
            place.addProperty("ok", true);
            batch.lines.add(line);
            batch.told.add(job -> {
                // Not what an earlier answer filled in, only what was said of the line as it was sent.
                JsonObject out = new JsonObject();
                if (place.has("undoable")) out.add("undoable", place.get("undoable"));
                (line.result != null ? line.result.deepCopy() : job.open(line.command, line.place)).asMap().forEach(out::add);
                return out;
            });
            if (job == null) places.add(place);
            last = place;
            return place;
        }

        /** Whether the lines after the last one must wait: it puts a structure down. */
        public boolean waits() {
            return !batch.lines.isEmpty() && batch.lines.getLast().place && batch.lines.getLast().then == null;
        }

        /** {@code lines} wait for the last one handed over; {@code run} then runs them on the server thread, as the call itself ran. */
        public void then(List<String> lines, Runnable run) {
            batch.waiting = List.copyOf(lines);
            batch.lines.getLast().then = run;
        }

        /** The result of a line that waited ({@link #then}) and ran; one it handed over in its turn is told already. */
        public void told(JsonObject result) {
            if (result != last) batch.told.add(job -> result.deepCopy());
        }

        /** Starts what the call's lines handed over, in the call's scope (server thread, after its last line); null: nothing. */
        public Job submit() {
            if (batch.lines.isEmpty()) return null;
            return job = gm.jobs().submit(new SearchJob(gm, batch, Begun.here(gm.server())));
        }

        /** Ready for the next line of a function, whose job ended. */
        public void clear() {
            batch = new Batch();
            places.clear();
            job = null;
        }

        /** {@code out}, the call's answer, once its job is done; past the wait each open line names it. */
        public CompletableFuture<JsonElement> answer(JsonElement out) {
            if (job == null) return CompletableFuture.completedFuture(out);
            return gm.await(job, WAIT_SECONDS).thenApply(done -> fill(out, done.getAsJsonObject()));
        }

        /** {@code out} with what the job's description {@code done} tells of the lines handed over and of those after them. */
        public JsonElement fill(JsonElement out, JsonObject done) {
            JsonArray results = done.getAsJsonArray("results");
            for (int i = 0; i < results.size(); i++) {
                if (i < places.size()) results.get(i).getAsJsonObject().asMap().forEach(places.get(i)::add);
                else out.getAsJsonArray().add(results.get(i));
            }
            return out;
        }
    }

    /**
     * A structure asked for by a line that cannot wait for it (a rule's, {@code gm.sync}'s): the line's result, which names the job.
     */
    JsonObject begin(GmServer gm, Line line) {
        try {
            gm.jobs().admit();
        } catch (RpcException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        Call call = new Call(gm, true);
        call.add(line);
        SearchJob job = (SearchJob) call.submit();
        return job.open(line.command, true);
    }

    /** What one call handed over as a job: listed, waited for and cancelled as any other. It takes tick time only for a structure's steps. */
    private final class SearchJob extends Job {
        private final GmServer gm;
        private final Batch batch;
        private final Begun begun;
        private final boolean places;
        /** The line whose turn it is: on its thread while it searches, on the server's while its structures are put down. */
        private int at;
        private volatile boolean over;
        /** The line whose structures are put down now, the one under way and its chunks (server thread). */
        private Line placing;
        private Structure now;
        private Areas.Lease lease;
        private ChunkWait wait;
        /** Steps taken, of those its structures take in all. */
        private int taken, steps;

        SearchJob(GmServer gm, Batch batch, Begun begun) {
            super(batch.lines.stream().anyMatch(l -> l.place) ? "place" : "search");
            this.gm = gm;
            this.batch = batch;
            this.begun = begun;
            this.places = kind().equals("place");
        }

        /** Structures change the world: a pause holds them between two steps, and their change stays open. */
        @Override
        public boolean effects() {
            return places;
        }

        @Override
        public Node needs() {
            return places ? Node.COMMAND : null;
        }

        @Override
        protected void submitted() {
            running();
            go();
        }

        /** The next command's turn, at the end of its thread's queue. */
        private void go() {
            ExecutorService on = batch.lines.get(at).place ? assembler : worker;
            if (!on.isShutdown()) on.execute(this::next);
        }

        /** One command, then the next one's turn after the other jobs'. A cancelled job begins no further one ({@link #goOn}: and ends a structure search). */
        private void next() {
            if (over) return;
            if (Thread.currentThread() instanceof SearchThread t) {
                t.job = this;
                t.since = System.nanoTime();
            } else {
                ((PlaceThread) Thread.currentThread()).job = this;
            }
            Line line = batch.lines.get(at);
            if (!line.search()) {
                go();
            } else if (line.place) {
                gm.server().execute(() -> {
                    if (state().finished()) return;
                    for (Structure s : line.structures) steps += s.steps.size();
                    placing = line;
                });
            } else if (++at < batch.lines.size()) {
                go();
            } else {
                // Not in step(): a build ahead of it in the queue may use every tick's budget, and there is nothing to do but end.
                gm.server().execute(() -> {
                    if (!state().finished()) finish();
                });
            }
        }

        /** While a structure's steps are to be taken and its chunks are there. */
        @Override
        protected boolean working() {
            return placing != null && (lease == null || lease.isReady());
        }

        @Override
        protected void step(Budget budget) {
            if (placing == null) return;
            long start = System.nanoTime();
            boolean all = steps(budget);
            placing.held(System.nanoTime() - start);
            if (all) placed();
        }

        /** The next steps of the line while {@code budget} lasts, one at least; true once it has no structure left. */
        private boolean steps(Budget budget) {
            do {
                if (now == null) {
                    now = placing.structures.poll();
                    if (now == null) return true;
                    try {
                        BoundingBox box = now.box();
                        lease = gm.areas().acquire(now.level, "place", box.minX(), box.minZ(), box.maxX(), box.maxZ(), 0);
                        lease.owner("place #" + id());
                        wait = new ChunkWait();
                    } catch (RpcException e) {
                        ends(e.getMessage());
                        continue;
                    }
                }
                if (!lease.isReady()) {
                    String refusal = lease.refusal();
                    if (refusal == null && !wait.over()) return false;
                    ends(refusal != null ? refusal : "Its chunks did not load: " + lease.ready() + " of " + lease.chunks() + " ready");
                    continue;
                }
                taken++;
                try {
                    now.steps.remove().run();
                } catch (RuntimeException | LinkageError | StackOverflowError e) {
                    LOG.warn("GM: /{} failed", placing.command, e);
                    ends("It stands in part: " + e);
                    continue;
                }
                if (now.steps.isEmpty()) ends(null);
            } while (budget.left());
            return false;
        }

        @Override
        public double progress() {
            return steps == 0 ? -1 : (double) taken / steps;
        }

        /** The structure under way stands, or {@code why} it does not. */
        private void ends(String why) {
            if (why == null) now.stands.run();
            else placing.failed(why);
            taken += now.steps.size();
            now = null;
            letGo();
        }

        private void letGo() {
            if (lease != null) lease.release();
            lease = null;
        }

        /** The line is done: the lines that waited for it run, then the next one handed over has its turn. */
        private void placed() {
            Line line = placing;
            placing = null;
            line.done();
            if (line.then != null) {
                batch.waiting = List.of();
                begun.within(() -> {
                    line.then.run();
                    return null;
                });
            }
            if (++at < batch.lines.size()) go();
            else finish();
        }

        @Override
        protected void release() {
            over = true;
            letGo();
        }

        /** The answer of the call that waited has it all; only a call that gave up waiting is told by the feed. */
        @Override
        public boolean announce() {
            return unwatched();
        }

        @Override
        protected java.util.List<String> quotes() {
            return java.util.List.of("results");
        }

        @Override
        protected void details(JsonObject out) {
            JsonArray results = new JsonArray();
            for (var line : batch.told) results.add(line.apply(this));
            for (String command : batch.waiting) {
                JsonObject r = new JsonObject();
                r.addProperty("command", command);
                r.addProperty("ok", !state().finished());
                r.addProperty("job", id());
                r.add(state().finished() ? "errors" : "output", said(state().finished() ? "It did not run: the job ended before its turn."
                        : "It runs once the structure before it stands."));
                results.add(r);
            }
            out.add("results", results);
        }

        private JsonObject open(String command, boolean place) {
            boolean ended = state().finished();
            JsonObject r = new JsonObject();
            r.addProperty("command", command);
            r.addProperty("ok", !ended);
            r.addProperty("job", id());
            r.add(ended ? "errors" : "output", said(ended ? place ? "The structure was cancelled; what stands of it stays." : "The search was cancelled."
                    : place ? "The structure is put together off the tick, then placed over the next ticks: job {id: " + id() + "} has the answer once it stands."
                    : "Still searching off the tick: job {id: " + id() + "} has the answer once it is done."));
            return r;
        }

        private static JsonArray said(String text) {
            JsonArray out = new JsonArray();
            out.add(text);
            return out;
        }
    }
}
