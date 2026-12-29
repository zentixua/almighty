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
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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
 * no chunk; a structure search shares one cache with the server thread and may need a chunk, which
 * {@code mixin/StructureCheckMixin} and {@code mixin/ChunkGeneratorMixin} settle. {@code locate poi} is not here: it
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

    /** One thread: searches wait for each other, never for cores the world generation needs. */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Almighty search");
        t.setDaemon(true);
        return t;
    });

    /**
     * Whether a command line can be searched off the tick: vanilla parses it whole and it ends in one of
     * {@link #COMMANDS}. Not behind {@code execute store}, which needs the number within the tick.
     */
    public static boolean asked(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        return asked(dispatcher, dispatcher.parse(CommandWalk.unslash(command), source));
    }

    static boolean asked(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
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

        private void search() {
            for (Run r : runs) {
                try {
                    capture.callback().onResult(true, r.search().run(r.context()));
                } catch (CommandSyntaxException e) {
                    r.context().getSource().sendFailure(ComponentUtils.fromMessage(e.getRawMessage()));
                    capture.callback().onResult(false, 0);
                } catch (RuntimeException e) {
                    LOG.warn("GM: /{} failed", command, e);
                    capture.errors.add(e.toString());
                }
            }
            result = capture.describe("command", command);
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
            if (!lines.isEmpty()) job = gm.jobs().submit(new SearchJob(lines));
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

    /** The searches of one call as a job: listed, waited for and cancelled as any other. It holds no tick time. */
    private final class SearchJob extends Job {
        private final List<Line> lines;
        private final CompletableFuture<Void> searched = new CompletableFuture<>();
        private volatile boolean over;

        SearchJob(List<Line> lines) {
            super("search");
            this.lines = lines;
        }

        @Override
        protected void submitted() {
            worker.execute(() -> {
                // A cancelled job starts no further search; vanilla's search itself cannot be interrupted.
                for (Line line : lines) if (!over) line.search();
                searched.complete(null);
            });
        }

        @Override
        protected void step(Budget budget) {
            running();
            if (searched.isDone()) finish();
        }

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
            said.add(state().finished() ? "The search was cancelled." : "Still searching off the tick: job {id: " + id() + ", wait} has the answer.");
            r.add(state().finished() ? "errors" : "output", said);
            return r;
        }
    }
}
