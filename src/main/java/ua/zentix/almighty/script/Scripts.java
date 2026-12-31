package ua.zentix.almighty.script;

import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovyCodeSource;
import groovy.lang.Script;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.players.PlayerList;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.ImportCustomizer;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.codehaus.groovy.runtime.InvokerInvocationException;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.work.CpuTime;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GM Groovy scripts. Check the deadline at each loop, method and closure entry ({@link StopChecks}, which asks
 * {@link #expired}): the deadline applies only while {@link #run} executes on this thread. A script closure
 * or object handed to the game and called later (ticket comparison, deferred task, listener) sees no deadline:
 * {@code @TimedInterrupt} measures from instance creation and would throw {@link TimeoutException} in such a
 * closure during a world tick, crashing the server. The deadline cannot interrupt Java code called by a script
 * (waiting, synchronous chunk loading).
 *
 * <p>Each script has its own {@link GroovyClassLoader} over the mod's loader: it sees game and all mod classes,
 * and its classes unload after {@link Compiled#close}.
 */
public final class Scripts {
    /** Maximum script text size (one-shot and rule). */
    public static final int MAX_SCRIPT = 64 * 1024;
    /** Maximum {@code println} output; truncate anything beyond it. */
    static final int MAX_OUTPUT = 64 * 1024;
    private static final AtomicLong NEXT = new AtomicLong(1);
    /** Deadline of the call running on this thread; absent outside a call and on a script's own thread. */
    private static final ThreadLocal<Deadline> DEADLINE = new ThreadLocal<>();

    /**
     * A run's limit on its own work. Two things are not it. What the script does for the first time: the JVM loads classes and Groovy
     * links the calls on the way, which costs up to a hundred times what the same code costs later, in a script's first run and with
     * each new way through it. So the time between two checks ({@link StopChecks}) counts only once the script has gone from the one to
     * the other before; a loop, which is what a limit is for, repeats its ways from its second pass on (text it evaluates is one place), and code that repeats
     * nothing ends by itself. And time in which its thread did not compute ({@link CpuTime}, asked for only once the wall clock passes
     * the limit): a pause of the whole JVM or a busy machine may have held the run up. A run that waits holds the tick without
     * computing too, so from then on it has at most the limit once more by the wall clock.
     */
    static final class Deadline {
        /** The ways the script has gone before, from check to check. */
        private final LongSet ways;
        private final long limit, cpuStart = CpuTime.nanos();
        /** The thread's CPU time and when it was read: at every check at least {@value #CPU_EVERY} ns after the last. */
        private long cpu = cpuStart, cpuAt = System.nanoTime();
        private static final long CPU_EVERY = 20_000;
        /** When to ask again, and, once asked, when the run is over whatever it did ({@link System#nanoTime}). */
        private long next, last;
        private boolean asked;
        /** It computed for all of its limit. */
        private boolean computed;
        /** The check passed last, when, and the way that led to it. */
        private int place;
        private long checked = System.nanoTime(), way;
        /** The CPU time of the ways gone for the first time. */
        private long first;

        Deadline(long ms, LongSet ways) {
            this.ways = ways;
            limit = ms * 1_000_000L;
            next = checked + limit;
        }

        boolean passed(int at) {
            long now = System.nanoTime(), came = (long) place << 32 | at, cpuBefore = cpu;
            if (now - cpuAt >= CPU_EVERY) {
                cpu = CpuTime.nanos();
                cpuAt = now;
            }
            if (came != way && ways.add(came)) {
                long took = now - checked;
                first += cpu - cpuBefore;
                next += took;
                last += took;
            }
            way = came;
            place = at;
            checked = now;
            if (now - next < 0) return false;
            long left = limit - (CpuTime.nanos() - cpuStart - first);
            if (left <= 0) return computed = true;
            if (!asked) {
                asked = true;
                last = now + limit;
            }
            if (now - last >= 0) return true;
            next = now + Math.min(left, last - now);
            return false;
        }
    }

    /** For {@link Deadline#ways}: empty, for a script not run yet. */
    static LongSet untrodden() {
        return new LongOpenHashSet();
    }

    /** Common classes available without an {@code import} in the script. */
    private static final String[] IMPORTS = {
            "net.minecraft.core.BlockPos", "net.minecraft.core.Direction", "net.minecraft.core.registries.BuiltInRegistries",
            "net.minecraft.nbt.CompoundTag", "net.minecraft.network.chat.Component", "net.minecraft.resources.ResourceLocation",
            "net.minecraft.server.level.ServerLevel", "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.world.entity.Entity", "net.minecraft.world.entity.EntityType", "net.minecraft.world.entity.LivingEntity",
            "net.minecraft.world.item.ItemStack", "net.minecraft.world.item.Items",
            "net.minecraft.world.level.block.Block", "net.minecraft.world.level.block.Blocks",
            "net.minecraft.world.level.block.state.BlockState", "net.minecraft.world.phys.AABB", "net.minecraft.world.phys.Vec3",
    };

    /** What a script needs of Groovy's own modules, beside the game's classes; any code may name them ({@link ScriptGuard}). */
    private static final String[] TOOLS = {"groovy.json.JsonGenerator", "groovy.json.JsonOutput", "groovy.json.JsonSlurper"};

    private Scripts() {}

    /** The refusal while the owner has scripts turned off. */
    public static RpcException disabled() {
        return RpcException.unavailable("Scripts are disabled: scripts.enabled = false in " + ua.zentix.almighty.policy.ConfigFiles.SETTINGS_WHERE);
    }

    /** Compiled script: a class in its own loader, a deadline for one run, the guard it passed and the ways its runs have gone ({@link Deadline}). */
    public record Compiled(Class<? extends Script> type, GroovyClassLoader loader, String file, long timeoutMs, ScriptGuard guard, LongSet ways) implements AutoCloseable {
        /** Unload script classes (after the final run). */
        @Override
        public void close() {
            InvokerHelper.removeClass(type);
            loader.clearCache();
            try {
                loader.close();
            } catch (IOException e) {
                // The loader has no files: nothing to close.
            }
        }
    }

    /** Parse error: compiler message without the "startup failed" header. */
    public static final class CompileError extends Exception {
        CompileError(String message) {
            super(message);
        }
    }

    /**
     * Run result: value or error with script line number, {@code println} output and elapsed time; {@code computed}: it
     * reached its deadline by its own work, not by waiting or a pause.
     */
    public record Result(Object value, Throwable error, String message, int line, String output, long nanos, boolean computed) {
        public boolean ok() {
            return error == null;
        }

        public boolean timedOut() {
            return error instanceof TimeoutException;
        }

        /** What failed without the exception's text, which may quote anybody; null when {@link #message} is the mod's own. */
        public String brief() {
            return error == null || timedOut() ? null : error.getClass().getSimpleName();
        }

        /** Interrupted at its deadline for its own work. */
        public boolean computedTooLong() {
            return timedOut() && computed;
        }
    }

    /** {@code name} is the name in error stacks (letters and digits). A rule's script: it runs on the server thread. */
    public static Compiled compile(String name, String code, long timeoutMs) throws CompileError {
        return compile(name, code, timeoutMs, false);
    }

    /**
     * As {@link #compile(String, String, long)}; {@code offThread}: a {@code script} call's code, which runs on its own
     * thread ({@link ScriptWorkers}) and may touch game objects only inside {@code gm.sync} ({@link ScriptGuard}).
     */
    public static Compiled compile(String name, String code, long timeoutMs, boolean offThread) throws CompileError {
        try {
            Compiled compiled = parse(Scripts.class.getClassLoader(), name, code, timeoutMs, new ScriptGuard(offThread), false);
            if (Script.class.isAssignableFrom(compiled.type())) return compiled;
            closeQuietly(compiled.loader());
            throw new CompileError("Expected a script, not a class declaration: " + compiled.type().getName());
        } catch (CompilationFailedException e) {
            throw new CompileError(e.getMessage().replaceFirst("^startup failed:\\s*", "").replaceAll(name + "_\\d+\\.groovy: ", "line "));
        }
    }

    /**
     * Text a script compiles while it runs ({@code evaluate}), run in its variables: the same guard, imports and stop
     * checks as its own code, and its classes in sight. On the server thread (a {@code gm.sync} block) that thread's
     * rules hold. Its classes go with their loader, as a {@code GroovyShell}'s: what it returns may outlive the call.
     */
    static Object evaluate(Compiled by, String text, Binding binding) {
        boolean ownThread = Thread.currentThread() instanceof ScriptWorkers.Worker;
        return create(parse(by.loader(), "evaluated", text, by.timeoutMs(), ownThread ? by.guard() : new ScriptGuard(), true), binding).run();
    }

    private static Script create(Compiled script, Binding binding) {
        Script instance = InvokerHelper.createScript(script.type(), binding);
        if (instance instanceof ScriptBase base) base.compiled(script);
        return instance;
    }

    private static volatile boolean ready;

    /**
     * Before the first compile: Groovy reads what nearly every script touches and runs once, as a rule on a bridge thread (a server with
     * saved scripts compiles them as it starts). Left to the first
     * {@code gm.sync} after a start, that held the server thread for some 200 ms, and the block was cut at its cap.
     */
    private static synchronized void ready() {
        if (ready) return;
        ScriptMetaClasses.install();
        for (Class<?> c : List.of(DedicatedServer.class, PlayerList.class, ServerScoreboard.class, String.class, Integer.class, ArrayList.class)) read(c);
        for (String name : IMPORTS) {
            try {
                read(Class.forName(name, false, Scripts.class.getClassLoader()));
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        ready = true;
        // The rest is Groovy's own way through a loop, a closure and a call, which its first run loads.
        try (Compiled first = parse(Scripts.class.getClassLoader(), "first", "int n = 0; for (i in 0..2) n += [i].collect { it + 1 }.size()\n\"${new BlockPos(n, 0, 0).above().y}\"",
                1000, new ScriptGuard(), false)) {
            Result r = run(first, Map.of());
            if (!r.ok()) LogUtils.getLogger().warn("Almighty: Groovy was not made ready ({}): the first script is slow", r.message());
        }
    }

    private static void read(Class<?> c) {
        try {
            InvokerHelper.getMetaClass(c);
        } catch (RuntimeException | Error e) {
            // The run that needs it says so (Mixin answers some lookups with a plain Error); the JVM's trouble goes on.
            if (e instanceof VirtualMachineError) throw e;
        }
    }

    /** The one way script text becomes a class. */
    @SuppressWarnings("unchecked")
    private static Compiled parse(ClassLoader parent, String name, String code, long timeoutMs, ScriptGuard guard, boolean evaluated) {
        if (!ready) ready();
        CompilerConfiguration config = new CompilerConfiguration();
        config.setScriptBaseClass(ScriptBase.class.getName());
        // Call sites that link by themselves: Groovy's invokedynamic ones settle after thousands of calls each, which a script that
        // runs once or a rule fired now and then never reaches, and are several times slower until then (Groovy 6 has these in a
        // module of its own, groovy-callsite).
        config.setOptimizationOptions(Map.of(CompilerConfiguration.INVOKEDYNAMIC, false));
        ImportCustomizer imports = new ImportCustomizer();
        imports.addImports(IMPORTS);
        imports.addImports(TOOLS);
        // Accident guard: calls known to crash or freeze the server are refused from the parse.
        config.addCompilationCustomizers(guard, imports, new StopChecks(evaluated));
        GroovyClassLoader loader = new GroovyClassLoader(parent, config);
        String file = name + "_" + NEXT.getAndIncrement() + ".groovy";
        try {
            Class<? extends Script> type = loader.parseClass(new GroovyCodeSource(code, file, "/groovy/almighty"));
            // What Groovy reads of the script and its closures before their first call, here and not on the server thread.
            for (Class<?> c : loader.getLoadedClasses()) read(c);
            return new Compiled(type, loader, file, timeoutMs, guard, untrodden());
        } catch (CompilationFailedException e) {
            closeQuietly(loader);
            throw e;
        }
    }

    /**
     * Whether the call on this thread has expired: its deadline passed, or, on a script's own thread, the script was
     * stopped ({@link ScriptWorkers#stop}). False outside {@link #run}. Called by script code at
     * each check, {@code place} its number ({@link StopChecks}).
     */
    public static boolean expired(int place) {
        if (Thread.currentThread() instanceof ScriptWorkers.Worker w && w.stopped) return true;
        Deadline deadline = DEADLINE.get();
        return deadline != null && deadline.passed(place);
    }

    /** The simple names of the game classes imported for every script ({@link ScriptGuard}: off-thread code may not name them). */
    static Set<String> importedNames() {
        Set<String> out = new java.util.HashSet<>();
        for (String i : IMPORTS) out.add(i.substring(i.lastIndexOf('.') + 1));
        return out;
    }

    /**
     * Run {@code work} on this thread with a deadline of {@code ms} for the script code it calls (a {@code gm.sync} block
     * on the server thread), restoring the outer deadline after; {@code ways}: kept over the blocks of one script. Past it, script code throws {@link TimeoutException}.
     */
    static <T> T within(long ms, LongSet ways, java.util.function.Supplier<T> work) {
        Deadline outer = DEADLINE.get();
        DEADLINE.set(new Deadline(ms, ways));
        try {
            return work.get();
        } finally {
            DEADLINE.set(outer);
        }
    }

    /**
     * Run on the current thread: {@code vars} variables and {@code out} ({@code println} output). Script errors go
     * in the result, not as exceptions; out-of-memory and other VM errors propagate. A nested run (a rule triggered
     * by a script command) has its own deadline, then restores the outer deadline.
     */
    public static Result run(Compiled script, Map<String, Object> vars) {
        return run(script, vars, script.timeoutMs(), new Output());
    }

    /**
     * As {@link #run(Compiled, Map)} with a deadline of {@code timeoutMs} (0: none, a script on its own thread) and
     * {@code println} into {@code text}, which another thread may read meanwhile (a running script's job).
     */
    static Result run(Compiled script, Map<String, Object> vars, long timeoutMs, Output text) {
        Binding binding = new Binding();
        vars.forEach(binding::setVariable);
        binding.setVariable("out", new PrintWriter(text, true));
        long start = System.nanoTime();
        Deadline outer = DEADLINE.get(), deadline = timeoutMs <= 0 ? null : new Deadline(timeoutMs, script.ways());
        DEADLINE.set(deadline);
        try {
            Object value = create(script, binding).run();
            return new Result(value, null, null, 0, text.toString(), System.nanoTime() - start, false);
        } catch (VirtualMachineError e) {
            if (!(e instanceof StackOverflowError)) throw e;
            return failed(script, e, text, start, deadline != null && deadline.computed);
        } catch (Throwable e) {
            return failed(script, e, text, start, deadline != null && deadline.computed);
        } finally {
            DEADLINE.set(outer);
        }
    }

    private static Result failed(Compiled script, Throwable e, Output text, long start, boolean computed) {
        Throwable cause = e instanceof InvokerInvocationException && e.getCause() != null ? e.getCause() : e;
        int line = 0;
        for (StackTraceElement frame : cause.getStackTrace()) {
            if (script.file().equals(frame.getFileName()) && frame.getLineNumber() > 0) {
                line = frame.getLineNumber();
                break;
            }
        }
        String message = cause instanceof TimeoutException && Thread.currentThread() instanceof ScriptWorkers.Worker w && w.stopped
                ? "Script was stopped; what it did up to then stays (undo its change to revert it)"
                : cause instanceof ScriptCalls.SyncOverrun o ? o.getMessage()
                : cause instanceof TimeoutException
                ? "Script ran longer than " + script.timeoutMs() + " ms and was interrupted; changes made up to that point remain"
                : cause.getClass().getSimpleName() + (cause.getMessage() == null ? "" : ": " + cause.getMessage());
        return new Result(null, cause, message, line, text.toString(), System.nanoTime() - start, computed);
    }

    private static void closeQuietly(GroovyClassLoader loader) {
        try {
            loader.close();
        } catch (IOException e) {
            // The loader has no files.
        }
    }

    /** Script output bounded by {@link #MAX_OUTPUT}; read from another thread while the script writes. */
    static final class Output extends Writer {
        private final StringBuilder text = new StringBuilder();
        private boolean cut;

        @Override
        public synchronized void write(char[] buf, int off, int len) {
            int room = MAX_OUTPUT - text.length();
            if (len > room) cut = true;
            if (room > 0) text.append(buf, off, Math.min(len, room));
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}

        @Override
        public synchronized String toString() {
            return cut ? text + "\n… output cut at " + MAX_OUTPUT / 1024 + " KB" : text.toString();
        }
    }
}
