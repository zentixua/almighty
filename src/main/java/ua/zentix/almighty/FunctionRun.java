package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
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
 * F5 (design 2.4): a function below the owner. Its lines (macros filled in, continuations joined) run as a sequence of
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
    /** How long the call waits for the rest, as the other tools' default wait; then it answers with the job. */
    private static final int WAIT_SECONDS = 30;

    private final GmServer gm;
    private final Begun begun;
    private final Args a;
    private final Gate.Rights r;
    private final List<String> lines;
    private final JsonArray results = new JsonArray();
    private boolean ok = true;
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
        this.lines = lines;
    }

    /** Runs {@code lines}, those of a function that run a command, for its caller. Server thread. */
    static CompletableFuture<JsonElement> run(GmServer gm, Begun begun, Args a, Gate.Rights r, List<String> lines) throws RpcException {
        FunctionRun run = new FunctionRun(gm, begun, a, r, lines);
        // A call made on the server thread (GameTest, gm.sync) has the tick to itself and could not wait for the next one.
        boolean waits = begun.thread() != gm.server();
        run.go(new Budget(System::nanoTime, waits ? gm.ticks().budgetNanos() : Long.MAX_VALUE / 2));
        if (run.over()) return CompletableFuture.completedFuture(run.result());
        gm.jobs().submit(run);
        return gm.await(run, WAIT_SECONDS).thenApply(job -> run.state() == State.DONE ? run.result() : job);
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
            } catch (RpcException e) {
                e.detail("ran_lines", new JsonPrimitive(ran));
                e.detail("line", new JsonPrimitive(line));
                if (ran == 0) throw e;
                stopped = e.details().deepCopy();
                stopped.addProperty("status", e.status());
                stopped.addProperty("error", e.getMessage());
                return;
            }
            ran++;
            if (!budget.left()) return;
        }
    }

    private void line(String line) throws RpcException {
        Args call = oneLine(a, line);
        EffectDecisions.ByEffect decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), List.of(line), ran == 0);
        // The call's volume bound over its lines so far (E2.10): a line that would pass it stops here.
        volume += CommandVolume.of(decided.effects());
        CommandVolume.check(volume);
        // Box holds (VISION V22): a line meeting another request's held box stops here as a refusal would.
        var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(gm.server(), call, decided.as()), List.of(line), false);
        gm.effectDecisions().commandZone(call, decided.as(), false);
        ApiCommands.charge(gm, a, decided);
        CommandRunner runner = CommandRunner.call(gm.server(), call, decided.as(), null);
        // The lane and the journal (E3.2): the line's global setting is numbered and recorded once it ran.
        JsonArray one = gm.consistency().runRecorded(a.caller(), a.raw(), shapes, List.of(line), i -> ApiCommands.one(runner.run(line)));
        ApiCommands.undoable(decided.effects(), one);
        for (JsonElement result : one) {
            results.add(result);
            if (!result.getAsJsonObject().get("ok").getAsBoolean()) ok = false;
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
                go(budget);
                return null;
            });
        } catch (RpcException e) {
            throw new IllegalStateException(e);   // only a first line's, which ran in the call
        }
        if (over()) finish();
    }

    /** A pause holds it between two lines, a stop ends it there. */
    @Override
    public boolean effects() {
        return true;
    }

    @Override
    public Node needs() {
        return Node.COMMAND;
    }

    @Override
    public double progress() {
        return (double) ran / lines.size();
    }

    @Override
    protected void release() {}

    /** The answer of the call that waited has it all; only a call that gave up waiting is told by the feed. */
    @Override
    public boolean announce() {
        return unwatched();
    }

    @Override
    protected List<String> quotes() {
        return List.of("results", "stopped");
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("function", lines.size() + " lines");
        out.addProperty("ran_lines", ran);
        // Thousands of results are for the one who asked how it ended, not for every look at the jobs meanwhile.
        if (state().finished()) result().asMap().forEach((k, v) -> out.add(k, v.deepCopy()));
    }
}
