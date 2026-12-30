package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.UnsafeRegions;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Commands that only search and may search for seconds ({@link #COMMANDS}): vanilla runs the whole search inside one
 * tick (one absent biome: 9 s measured on a modpack). As a line of a {@code command} call the line still runs vanilla's
 * way on the server thread, {@code execute} and its selectors, places and conditions included; only its last command,
 * the search, is handed over with the source vanilla made for it, runs unchanged on this class's own thread as a job,
 * and the call answers when it is done. A caller that cannot wait (a function, a rule, {@code gm.sync}, a bot) is
 * refused by the deny list with this way named.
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
     */
    public static final Set<List<String>> COMMANDS = Set.of(List.of("locate", "biome"), List.of("locate", "structure"));
    /** How long a call waits for its searches, as the other tools' default wait; then it answers with the job. */
    private static final int WAIT_SECONDS = 30;

    /**
     * One thread, so searches never crowd out world generation. Each job puts its next search at the end of the queue:
     * jobs take turns, and a long one never keeps the others waiting for all of it.
     */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(SearchThread::new);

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
     * Whether a command line can be searched off the tick: vanilla parses it whole and it ends in one of
     * {@link #COMMANDS}. Not behind {@code execute store}, which needs the number within the tick.
     */
    public static boolean asked(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(CommandWalk.unslash(command), source);
        if (!CommandWalk.complete(parsed)) return false;
        List<String> path = CommandWalk.path(dispatcher, parsed);
        return path.size() >= 2 && COMMANDS.contains(path.subList(0, 2)) && !CommandWalk.literals(dispatcher, parsed).contains("store");
    }

    /** The searches of one command call; {@link #submit} on the server thread, {@link #answer} once the call's lines ran. */
    public Call call(GmServer gm) {
        return new Call(gm);
    }

    /** At server stop: the thread ends; a search under way is interrupted where it waits for a chunk. */
    public void stop() {
        worker.shutdownNow();
    }

    /** One command line: the searches vanilla reached (one per {@code execute} fork) and, once done, its result. */
    static final class Line {
        private final String command;
        private final CommandRunner.Capture capture;
        private final List<Run> runs = new ArrayList<>();
        /** The line's result, made on the search thread; read once set. */
        private volatile JsonObject result;
        private int next;

        private record Run(Command<CommandSourceStack> search, CommandContext<CommandSourceStack> context) {}

        Line(String command, CommandRunner.Capture capture) {
            this.command = command;
            this.capture = capture;
        }

        /** In place of the line's last command: remembers it with the source it would have run with. */
        Command<CommandSourceStack> instead(Command<CommandSourceStack> search) {
            return context -> {
                runs.add(new Run(search, context));
                return Command.SINGLE_SUCCESS;
            };
        }

        /** Whether vanilla reached the search (an {@code execute} may match nothing or fail). */
        boolean reached() {
            return !runs.isEmpty();
        }

        /** One more of its searches (search thread); true once the line is done. */
        private boolean search() {
            Run r = runs.get(next++);
            try {
                capture.callback().onResult(true, r.search().run(r.context()));
            } catch (CommandSyntaxException e) {
                r.context().getSource().sendFailure(ComponentUtils.fromMessage(e.getRawMessage()));
                capture.callback().onResult(false, 0);
            } catch (Ended e) {
                capture.errors.add(e.getMessage());
                capture.callback().onResult(false, 0);
            } catch (Throwable e) {
                // A mod's world generation may fail in any way: the line says so, and the call is still answered.
                LOG.warn("GM: /{} failed", command, e);
                capture.errors.add(e.toString());
                capture.callback().onResult(false, 0);
            }
            if (next < runs.size()) return false;
            result = capture.describe("command", command);
            return true;
        }
    }

    /** What one command call hands over. */
    public final class Call {
        private final GmServer gm;
        private final List<Line> lines = new ArrayList<>();
        /** Each line's place in the call's answer. */
        private final List<JsonObject> places = new ArrayList<>();
        private SearchJob job;

        private Call(GmServer gm) {
            this.gm = gm;
        }

        /** Before any line runs: whether the caller may have one more job, if a line searches. */
        public void admit(CommandSourceStack source, List<String> commands) throws RpcException {
            var dispatcher = CommandTree.of(gm.server());
            for (String c : commands) {
                if (!asked(dispatcher, source, c)) continue;
                gm.jobs().admit();
                return;
            }
        }

        /** The answer's object for a line that searches: filled in by {@link #answer}. */
        JsonObject add(Line line) {
            JsonObject place = new JsonObject();
            place.addProperty("command", line.command);
            place.addProperty("ok", true);
            lines.add(line);
            places.add(place);
            return place;
        }

        /** Starts what the call's lines handed over, in the call's scope (server thread, after its last line). */
        public void submit() {
            if (!lines.isEmpty()) job = gm.jobs().submit(new SearchJob(gm.server(), lines));
        }

        /** {@code out}, the call's answer, once its searches are done; past the wait each open line names the job. */
        public CompletableFuture<JsonElement> answer(JsonElement out) {
            if (job == null) return CompletableFuture.completedFuture(out);
            return gm.await(job, WAIT_SECONDS).thenApply(done -> {
                JsonArray results = done.getAsJsonObject().getAsJsonArray("results");
                for (int i = 0; i < places.size(); i++) {
                    JsonObject place = places.get(i);
                    results.get(i).getAsJsonObject().asMap().forEach(place::add);
                }
                return out;
            });
        }
    }

    /** The searches of one call as a job: listed, waited for and cancelled as any other. It takes no tick time. */
    private final class SearchJob extends Job {
        private final List<Line> lines;
        private final MinecraftServer server;
        /** The line searched now (search thread). */
        private int at;
        private volatile boolean over;

        SearchJob(MinecraftServer server, List<Line> lines) {
            super("search");
            this.server = server;
            this.lines = lines;
        }

        @Override
        protected void submitted() {
            running();
            worker.execute(this::next);
        }

        /** One search, then the next one's turn after the other jobs'. A cancelled job begins no further one ({@link #goOn}: and ends a structure search). */
        private void next() {
            if (over) return;
            SearchThread t = (SearchThread) Thread.currentThread();
            t.job = this;
            t.since = System.nanoTime();
            if (lines.get(at).search()) at++;
            if (at < lines.size()) {
                if (!worker.isShutdown()) worker.execute(this::next);
                return;
            }
            // Not in step(): a build ahead of it in the queue may use every tick's budget, and there is nothing to do but end.
            server.execute(() -> {
                if (!state().finished()) finish();
            });
        }

        @Override
        protected boolean working() {
            return false;
        }

        @Override
        protected void step(Budget budget) {}

        @Override
        protected void release() {
            over = true;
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
            for (Line line : lines) {
                JsonObject r = line.result;
                results.add(r != null ? r.deepCopy() : open(line));
            }
            out.add("results", results);
        }

        private JsonObject open(Line line) {
            JsonObject r = new JsonObject();
            r.addProperty("command", line.command);
            r.addProperty("ok", !state().finished());
            r.addProperty("job", id());
            JsonArray said = new JsonArray();
            said.add(state().finished() ? "The search was cancelled." : "Still searching off the tick: job {id: " + id() + "} has the answer once it is done.");
            r.add(state().finished() ? "errors" : "output", said);
            return r;
        }
    }
}
