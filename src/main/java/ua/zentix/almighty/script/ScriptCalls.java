package ua.zentix.almighty.script;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import groovy.lang.Closure;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

/**
 * The {@code gm} variable of a {@code script} call, which runs on its own thread ({@link ScriptWorkers}).
 * Its world access is your tools (and the bridge methods no tool reaches): {@link #call} goes through
 * {@code Dispatch.invoke} as the script's caller,
 * so each call meets the gate, deny list, pause and audit, runs on the server thread within the per-tick budget
 * ({@code GmServer.onMain}, {@code work.ms_per_tick}) and records into the script's change, so one undo reverts what the
 * script did. Values in and out are plain data (maps, lists, strings, numbers), never game objects. Prior art:
 * CC:Tweaked, whose Lua reaches the world only through API functions marshalled to the main thread.
 *
 * <p>Game objects are reached only inside {@link #sync}: the owner's code, run on the server thread under a cap in
 * milliseconds, its value converted to plain data before it leaves.
 */
public final class ScriptCalls {
    /** A refused or failed call: the method's status, code and message, which a script may catch. */
    public static final class CallError extends RuntimeException {
        public final int status;
        public final String code;
        public final Object details;

        CallError(String method, RpcException e) {
            super(method + " (" + e.status() + " " + e.code() + "): " + e.getMessage() + whoCanAllow(e));
            this.status = e.status();
            this.code = e.code();
            this.details = Json.toJava(e.details());
        }

        /** An uncaught refusal ends the script with its message alone: it says who can allow it, as the details do. */
        private static String whoCanAllow(RpcException e) {
            if (e.details() == null || !(e.details().get("who_can_allow") instanceof com.google.gson.JsonArray who) || who.isEmpty()) return "";
            return " (can allow it: " + String.join(", ", who.asList().stream().map(JsonElement::getAsString).toList()) + ")";
        }

        CallError(String message) {
            super(message);
            this.status = 500;
            this.code = "error";
            this.details = Map.of();
        }
    }

    /** A {@code gm.sync} block ran past its cap and was interrupted. */
    static final class SyncOverrun extends RuntimeException {
        SyncOverrun(long ms) {
            super("a gm.sync block ran past its " + ms + " ms cap and was interrupted; what it did up to then stays."
                    + " Keep sync blocks short: read or change a little, then return plain data");
        }
    }

    /** The script was stopped (cancel, scope stop, its timeout): its next call ends it. */
    static final class Stopped extends RuntimeException {
        Stopped() {
            super("the script was stopped");
        }
    }

    private final GmServer gm;
    private final Caller caller;
    private final ScriptJob job;
    /** Whether {@link #sync} is allowed now: the owner's code (an owner's call, the console, an approved script). */
    private final java.util.function.BooleanSupplier owner;
    private final long syncMs;
    private final Consumer<Json.Read> emit;
    /** The ways its sync blocks have gone (server thread): what one does for the first time is not its own time. */
    private final it.unimi.dsi.fastutil.longs.LongSet ways = Scripts.untrodden();

    ScriptCalls(GmServer gm, Caller caller, ScriptJob job, java.util.function.BooleanSupplier owner, long syncMs, Consumer<Json.Read> emit) {
        this.gm = gm;
        this.caller = caller;
        this.job = job;
        this.owner = owner;
        this.syncMs = syncMs;
        this.emit = emit;
    }

    /**
     * Call a tool as the script's caller, with the arguments your tools take: {@code gm.call('area', [action: 'prepare',
     * from: [0, 0], to: [64, 64]])}, {@code gm.call('rule', [action: 'list'])}. A tool's name is routed as
     * the MCP endpoint and chat buttons route it ({@code Tools.route}, its argument checks; 106 failed
     * calls of scripts written with the tools' names and arguments); a name that is no tool is a bridge method by its
     * own name and parameters ({@code gm.call('changes')}, {@code players}). The result as plain data; a
     * refusal, a wrong argument or an error throws {@link CallError} (status, code, details).
     */
    public Object call(String name, Map<String, ?> params) {
        offServerThread("gm.call");
        if (name == null || name.equals("script")) throw new CallError(SCRIPT_REFUSED);
        job.ready();
        JsonElement p;
        try {
            // Whole, never clipped: the bounds of Json.from are for what the GM reads, not for what a call is given.
            p = Json.exact(params == null ? Map.of() : params);
        } catch (IllegalArgumentException e) {
            throw new CallError(name, RpcException.badRequest(name + ": arguments " + e.getMessage()));
        }
        if (!p.isJsonObject()) throw new CallError(name + ": arguments are a map");
        String method = name;
        JsonObject args = p.getAsJsonObject();
        if (ua.zentix.almighty.mcp.Tools.names().contains(name)) {
            try {
                ua.zentix.almighty.mcp.Tools.Call routed = ua.zentix.almighty.mcp.Tools.route(name, args);
                method = routed.method();
                args = routed.params();
            } catch (ua.zentix.almighty.mcp.Tools.ToolError e) {
                throw new CallError(name, RpcException.badRequest(e.getMessage()));
            } catch (RuntimeException e) {
                // A value of the wrong type (a boolean where a number goes), as the MCP endpoint answers it.
                throw new CallError(name, RpcException.badRequest(name + ": an argument has the wrong type (" + e.getMessage() + ")"));
            }
            if (method.equals("script")) throw new CallError(SCRIPT_REFUSED);
        }
        job.called();
        if (method.equals(name) && !gm.dispatch().has(name)) {
            // Neither a tool nor a method (rule.list): the tools it may have meant.
            throw new CallError(name, RpcException.notFound(ua.zentix.almighty.mcp.Tools.noTool(name)
                    + "; with your tools' arguments, e.g. gm.call('rule', [action: 'list'])"));
        }
        String calls = method;
        JsonObject with = args;
        try {
            // Some methods wait inside the call itself (events with wait), the rest in its future: both take no slot.
            var answer = ScriptWorkers.idle(() -> gm.dispatch().invoke(caller, calls, with));
            return Json.toJava(ScriptWorkers.idle(answer::get));
        } catch (RpcException e) {
            throw new CallError(name, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e.getCause();
            if (cause instanceof RpcException r) throw new CallError(name, r);
            throw new CallError(name + ": " + cause);
        }
    }

    private static final String SCRIPT_REFUSED = "a script does not start scripts: loop inside this one";

    public Object call(String name) {
        return call(name, Map.of());
    }

    /**
     * Groovy's hook for a method {@code gm} does not have ({@code gm.player('Alex')}, which a rule's {@code gm}
     * has): the error names the form a script may use, the tool or method through {@link #call}, or the tools there are, instead of a bare
     * {@code MissingMethodException}.
     */
    public Object methodMissing(String name, Object args) {
        // Groovy also lands here for a method gm has, called with arguments that fit none of its forms
        // (gm.call('status', player: 'x') passes the named map first): name the forms it takes.
        List<String> forms = new java.util.ArrayList<>();
        for (java.lang.reflect.Method m : ScriptCalls.class.getMethods()) {
            if (!m.getName().equals(name) || m.getDeclaringClass() != ScriptCalls.class) continue;
            forms.add(name + "(" + String.join(", ", Arrays.stream(m.getParameterTypes()).map(Class::getSimpleName).toList()) + ")");
        }
        if (!forms.isEmpty()) {
            java.util.Collections.sort(forms);
            throw new CallError("gm." + name + " takes " + String.join(" or ", forms) + (name.equals("call")
                    ? "; parameters go in one map after the method: gm.call('status', [player: 'Alex'])" : ""));
        }
        boolean known = ua.zentix.almighty.mcp.Tools.names().contains(name) || ua.zentix.almighty.policy.Methods.names().contains(name);
        throw new CallError("gm." + name + "(...) is not a script's: gm in a script calls your tools, gm.call('<tool>', [...])"
                + (known ? " (here: gm.call('" + name + "'), its arguments in the map)" : " (" + String.join(", ", ua.zentix.almighty.mcp.Tools.names()) + ")") + "; game objects directly only in the owner's gm.sync");
    }

    /** Commands as the script's caller, like the {@code command} method: each line's result ({@code ok}, {@code output}). */
    public Object command(String... commands) {
        return command(Arrays.asList(commands));
    }

    public Object command(List<String> commands) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("commands", commands);
        return call("command", p);
    }

    /** Emits in the current second and when it began (the script's thread). */
    private int windowEmits;
    private long windowStart;

    /**
     * Write an {@code emit} event on {@code game/emit} with this data. A pause holds it like a call; past
     * {@value ua.zentix.almighty.rules.Rules#EMITS_PER_SECOND} a second (a rule's bound) it is refused, so a loop of
     * emits never pushes players' lines out of the streams.
     */
    public void emit(Object data) {
        job.ready();
        long now = System.nanoTime();
        if (now - windowStart > 1_000_000_000L) {
            windowStart = now;
            windowEmits = 0;
        }
        if (++windowEmits > ua.zentix.almighty.rules.Rules.EMITS_PER_SECOND) {
            throw new CallError("gm.emit: more than " + ua.zentix.almighty.rules.Rules.EMITS_PER_SECOND
                    + " emits a second; emit what changed, or gm.sleep between them");
        }
        emit.accept(Json.read(data));
    }

    /** Wait {@code ms} milliseconds on the script's own thread (never the server's); a stop ends the wait. */
    public void sleep(long ms) {
        offServerThread("gm.sleep");
        job.ready();
        try {
            ScriptWorkers.idle(() -> {
                Thread.sleep(Math.max(0, ms));
                return null;
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        }
        job.ready();
    }

    /**
     * Run {@code block} on the server thread with the game's objects: {@code gm.sync { server -> ... }} or
     * {@code gm.sync { server, g -> g.player('Alex').health }} ({@code g} is a rule's {@code gm}: player, level, bot,
     * ship, commandAs). The owner's code only. Its Groovy code is interrupted past the script's {@code sync_ms}; a Java
     * call it makes is not, so keep it short. What it changes directly is not journaled (its change says so). The value
     * comes back as plain data: a game object never leaves the server thread.
     */
    public Object sync(Closure<?> block) {
        offServerThread("gm.sync");
        if (!owner.getAsBoolean()) {
            throw new CallError("gm.sync is the owner's: game objects are touched directly only by the owner's code; use gm.call('<tool>', [...])");
        }
        job.ready();
        job.called();
        ScriptApi api = new ScriptApi(gm.server(), false, emit, () -> owner.getAsBoolean() ? null : "gm.sync is the owner's, and this script no longer is");
        try {
            return ScriptWorkers.idle(gm.onMain(() -> {
                // What its own code edits is not recorded (its commands are, each at the command): the change is partial.
                ua.zentix.almighty.audit.Journal.Change running = ua.zentix.almighty.audit.Journal.current();
                if (running != null) running.scripted();
                long start = System.nanoTime();
                try {
                    Object v = Scripts.within(syncMs, ways, () -> block.getMaximumNumberOfParameters() >= 2
                            ? block.call(gm.server(), api) : block.call(gm.server()));
                    // Back to the script whole, as a call's result comes back; on the server thread, so within a size.
                    try {
                        return Json.toJava(Json.exact(v, Json.ON_MAIN_SIZE));
                    } catch (IllegalArgumentException e) {
                        throw RpcException.badRequest("gm.sync: its value is " + e.getMessage());
                    }
                } finally {
                    job.synced(System.nanoTime() - start);
                }
            })::get);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Stopped();
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof org.codehaus.groovy.runtime.InvokerInvocationException i && i.getCause() != null) cause = i.getCause();
            if (cause instanceof java.util.concurrent.TimeoutException) throw new SyncOverrun(syncMs);
            if (cause instanceof RpcException r) throw new CallError("gm.sync", r);
            if (cause instanceof RuntimeException r) throw r;
            if (cause instanceof Error err) throw err;
            throw new CallError("gm.sync: " + cause);
        }
    }

    private void offServerThread(String what) {
        if (gm.server().isSameThread()) {
            throw new CallError(what + " inside gm.sync would wait on the server thread itself: call it outside the block");
        }
    }
}
