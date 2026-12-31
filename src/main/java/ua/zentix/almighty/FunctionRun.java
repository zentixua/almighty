package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.act.Begun;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.effect.EffectDecisions;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * A function below the owner. Its lines (macros filled in, continuations joined) run as a sequence of
 * commands, each decided by effect at its turn, since a line's targets depend on the lines before it. A refusal of the
 * first line is the call's (403); a later refused line stops the rest, and the call answers with what ran ({@code ok:
 * false}, {@code stopped}: the line, its refusal and {@code ran_lines}), so the requester's receipt and [Undo] cover the
 * lines that ran and a retry under the same key does not run them again. A map reset asks before any line runs: one after
 * earlier lines is refused (a yes would run them twice). Lost: {@code return run} across lines.
 *
 * <p>The lines run in the call's own tick for as long as the GM's share of a tick lasts, which is all of nearly every
 * function; what is left goes on as a job by the same share, in the same order, and the call answers when it is done.
 */
final class FunctionRun extends Job {
    /** How long the call waits for the rest at most ({@code wait}), then it answers with the job: with the wait for its names, less than the bridge waits. */
    private static final int WAIT_SECONDS = 20;

    private static final Logger LOG = LogUtils.getLogger();

    private final GmServer gm;
    private final Begun begun;
    private final Args a;
    /** Read again each tick: a role or ceiling lowered meanwhile holds for the lines still to come. */
    private Gate.Rights r;
    /** Whether the caller held the right to commands as it began; a function admitted by effect alone may lack it. */
    private final boolean held;
    private final List<String> lines;
    /** Each line's result; the call that waited takes them as the run ends. */
    private JsonArray results = new JsonArray();
    private JsonObject answer;
    private boolean ok = true;
    /** The first lines that failed, which its description keeps. */
    private static final int FAILED = 10;
    private final JsonArray failed = new JsonArray();
    private int ran;
    private long volume;
    /** The refusal that ended it, or null. */
    private JsonObject stopped;

    private FunctionRun(GmServer gm, Begun begun, Args a, Gate.Rights r, List<String> lines) {
        super("function");
        this.gm = gm;
        this.begun = begun;
        this.a = a;
        this.r = r;
        this.held = gm.gate().holds(a.caller(), a.raw(), Node.COMMAND);
        this.lines = lines;
    }

    /** Runs {@code lines}, those of a function that run a command, for its caller. Server thread. */
    static CompletableFuture<JsonElement> run(GmServer gm, Begun begun, Args a, Gate.Rights r, List<String> lines) throws RpcException {
        int wait = Math.min(WAIT_SECONDS, a.integer("wait", WAIT_SECONDS, 0, Api.MAX_WAIT));
        FunctionRun run = new FunctionRun(gm, begun, a, r, lines);
        // A call made on the server thread (GameTest, gm.sync) could not wait for the next tick: it runs whole. An approved
        // one is begun there by the yes, and whoever asked hears of its end when it comes.
        boolean waits = begun.thread() != gm.server() || begun.approved() != null;
        run.go(new Budget(System::nanoTime, waits ? gm.ticks().budgetNanos() : Long.MAX_VALUE / 2));
        if (run.over()) return CompletableFuture.completedFuture(run.result());
        // Not refused for the number of its jobs: its first lines ran.
        gm.jobs().submit(run);
        return gm.await(run, wait).thenApply(job -> run.answer != null ? run.answer : job);
    }

    private boolean over() {
        return stopped != null || ran == lines.size();
    }

    /** The next lines while {@code budget} lasts, one at least; throws only the first line's refusal. */
    private void go(Budget budget) throws RpcException {
        while (!over()) {
            String line = lines.get(ran);
            try {
                line(line);
            } catch (RpcException | RuntimeException | LinkageError | StackOverflowError e) {
                // What ran stands, whatever stopped the next line: a refusal, or a mod's command that broke.
                if (e instanceof RpcException refusal) {
                    refusal.detail("ran_lines", new JsonPrimitive(ran));
                    refusal.detail("line", new JsonPrimitive(line));
                }
                if (ran == 0) throw e;
                if (!(e instanceof RpcException)) LOG.warn("GM: a function stopped at /{}", line, e);
                stop(line, e);
                return;
            }
            ran++;
            if (!budget.left()) return;
        }
    }

    private void stop(String line, Throwable e) {
        stopped = e instanceof RpcException refusal && refusal.details() != null ? refusal.details().deepCopy() : new JsonObject();
        stopped.addProperty("ran_lines", ran);
        if (line != null) stopped.addProperty("line", line);
        stopped.addProperty("status", e instanceof RpcException refusal ? refusal.status() : 500);
        stopped.addProperty("error", e instanceof RpcException ? e.getMessage() : e.toString());
    }

    private void line(String line) throws RpcException {
        Args call = oneLine(a, line);
        EffectDecisions.ByEffect decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), List.of(line), ran == 0);
        // The call's volume bound over its lines so far: a line that would pass it stops here.
        volume += CommandVolume.of(decided.effects());
        CommandVolume.check(volume);
        // Box holds: a line meeting another request's held box stops here as a refusal would.
        var shapes = gm.consistency().commands(a.caller(), a.raw(), List.of(line), decided.lines(), false);
        gm.effectDecisions().places().call(call, decided);
        ApiCommands.charge(gm, a, decided);
        CommandRunner runner = CommandRunner.call(gm.server(), call, decided.as(), null);
        // The lane and the journal: the line's global setting is numbered and recorded once it ran.
        JsonArray one = gm.globalChanges().runRecorded(a.caller(), a.raw(), shapes, List.of(line), i -> ApiCommands.one(runner.run(line)));
        ApiCommands.undoable(decided.effects(), one);
        for (JsonElement result : one) {
            results.add(result);
            if (result.getAsJsonObject().get("ok").getAsBoolean()) continue;
            ok = false;
            if (failed.size() < FAILED) failed.add(result);
        }
    }

    /** The call's parameters with {@code commands} set to one line (a function's line-by-line run): the rest is shared, not copied. */
    private static Args oneLine(Args a, String line) {
        JsonObject call = new JsonObject();
        for (var e : a.raw().entrySet()) if (!e.getKey().equals("lines") && !e.getKey().equals("args")) call.add(e.getKey(), e.getValue());
        JsonArray commands = new JsonArray();
        commands.add(line);
        call.add("commands", commands);
        return new Args(call, a.caller());
    }

    private JsonObject result() {
        JsonObject out = new JsonObject();
        out.addProperty("function", lines.size() + " lines");
        out.addProperty("ok", ok && stopped == null && ran == lines.size());
        out.add("results", results);
        if (stopped != null) out.add("stopped", stopped);
        return out;
    }

    @Override
    protected void step(Budget budget) {
        running();
        try {
            begun.within(() -> {
                // Lost halfway, it ends: held for someone to adopt, its lines would still run as the caller.
                if (held) gm.gate().require(a.caller(), a.raw(), Node.COMMAND, "the function's other lines");
                r = gm.gate().rights(a.caller(), a.raw());
                go(budget);
                return null;
            });
        } catch (RpcException e) {
            stop(null, e);   // the caller may do nothing here any more: a first line's refusal was the call's
        }
        if (over()) finish();
    }

    /** A pause holds it between two lines, a stop ends it there. */
    @Override
    public boolean effects() {
        return true;
    }

    @Override
    protected void release() {
        if (!over()) stop(null, RpcException.conflict("Cancelled"));
        // Thousands of results are for the call that waits, not for the list of jobs or the feed.
        if (!unwatched()) answer = result();
        results = null;
    }

    /** The answer of the call that waited has it all; only a call that gave up waiting is told by the feed. */
    @Override
    public boolean announce() {
        return unwatched();
    }

    @Override
    protected List<String> quotes() {
        return List.of("stopped", "failed");
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("function", lines.size() + " lines");
        out.addProperty("ran_lines", ran);
        out.addProperty("ok", ok && stopped == null);
        if (stopped != null) out.add("stopped", stopped.deepCopy());
        if (!failed.isEmpty()) out.add("failed", failed.deepCopy());
    }
}
