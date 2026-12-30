package ua.zentix.almighty.script;

import groovy.lang.Binding;
import groovy.lang.GroovyClassLoader;
import groovy.lang.GroovyCodeSource;
import groovy.lang.Script;
import groovy.transform.ConditionalInterrupt;
import org.codehaus.groovy.ast.ClassHelper;
import org.codehaus.groovy.ast.Parameter;
import org.codehaus.groovy.ast.VariableScope;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.ClosureExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.ast.stmt.ExpressionStatement;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.customizers.ASTTransformationCustomizer;
import org.codehaus.groovy.control.customizers.ImportCustomizer;
import org.codehaus.groovy.runtime.InvokerHelper;
import org.codehaus.groovy.runtime.InvokerInvocationException;


import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * GM Groovy scripts. Check the deadline at each loop, method and closure entry ({@link ConditionalInterrupt}
 * with {@link #expired}): the deadline applies only while {@link #run} executes on this thread. A script closure
 * or object handed to the game and called later (ticket comparison, deferred task, listener) sees no deadline:
 * {@code @TimedInterrupt} measures from instance creation and would throw {@link TimeoutException} in such a
 * closure during a world tick, crashing the server. The deadline cannot interrupt Java code called by a script
 * (waiting, synchronous chunk loading).
 *
 * <p>Each script has its own {@link GroovyClassLoader} over the mod's loader: it sees game and all mod classes,
 * and its classes unload after {@link Compiled#close}.
 */
public final class Scripts {
    /** Maximum {@code println} output; truncate anything beyond it. */
    static final int MAX_OUTPUT = 64 * 1024;
    private static final AtomicLong NEXT = new AtomicLong(1);
    /** Deadline of the call running on this thread ({@link System#nanoTime}); absent outside a call. */
    private static final ThreadLocal<long[]> DEADLINE = ThreadLocal.withInitial(() -> new long[1]);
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

    static {
        ScriptMetaClasses.install();
    }

    private Scripts() {}

    /** Compiled script: a class in its own loader, a deadline for one run and the guard it passed. */
    public record Compiled(Class<? extends Script> type, GroovyClassLoader loader, String file, long timeoutMs, ScriptGuard guard) implements AutoCloseable {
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

    /** Run result: value or error with script line number, {@code println} output and elapsed time. */
    public record Result(Object value, Throwable error, String message, int line, String output, long nanos) {
        public boolean ok() {
            return error == null;
        }

        public boolean timedOut() {
            return error instanceof TimeoutException;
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
            Compiled compiled = parse(Scripts.class.getClassLoader(), name, code, timeoutMs, new ScriptGuard(offThread));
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
        return create(parse(by.loader(), "evaluated", text, by.timeoutMs(), ownThread ? by.guard() : new ScriptGuard()), binding).run();
    }

    private static Script create(Compiled script, Binding binding) {
        Script instance = InvokerHelper.createScript(script.type(), binding);
        if (instance instanceof ScriptBase base) base.compiled(script);
        return instance;
    }

    /** The one way script text becomes a class. */
    @SuppressWarnings("unchecked")
    private static Compiled parse(ClassLoader parent, String name, String code, long timeoutMs, ScriptGuard guard) {
        CompilerConfiguration config = new CompilerConfiguration();
        config.setScriptBaseClass(ScriptBase.class.getName());
        ImportCustomizer imports = new ImportCustomizer();
        imports.addImports(IMPORTS);
        // Accident guard (plan 4.11, E2.9): calls known to crash or freeze the server are refused from the parse.
        config.addCompilationCustomizers(guard, imports, new ASTTransformationCustomizer(
                Map.of("value", expiredCondition(), "thrown", TimeoutException.class), ConditionalInterrupt.class));
        GroovyClassLoader loader = new GroovyClassLoader(parent, config);
        String file = name + "_" + NEXT.getAndIncrement() + ".groovy";
        try {
            return new Compiled(loader.parseClass(new GroovyCodeSource(code, file, "/groovy/almighty")), loader, file, timeoutMs, guard);
        } catch (CompilationFailedException e) {
            closeQuietly(loader);
            throw e;
        }
    }

    /** Check condition in script code: {@code { Scripts.expired() }}. */
    private static ClosureExpression expiredCondition() {
        ClosureExpression condition = new ClosureExpression(Parameter.EMPTY_ARRAY, new ExpressionStatement(
                new StaticMethodCallExpression(ClassHelper.make(Scripts.class), "expired", ArgumentListExpression.EMPTY_ARGUMENTS)));
        condition.setVariableScope(new VariableScope());
        return condition;
    }

    /**
     * Whether the call on this thread has expired: its deadline passed, or, on a script's own thread, the script was
     * stopped ({@link ScriptWorkers#stop}). False outside {@link #run}. Called by script code.
     */
    public static boolean expired() {
        if (Thread.currentThread() instanceof ScriptWorkers.Worker w && w.stopped) return true;
        long deadline = DEADLINE.get()[0];
        return deadline != 0 && System.nanoTime() - deadline > 0;
    }

    /** The simple names of the game classes imported for every script ({@link ScriptGuard}: off-thread code may not name them). */
    static Set<String> importedNames() {
        Set<String> out = new java.util.HashSet<>();
        for (String i : IMPORTS) out.add(i.substring(i.lastIndexOf('.') + 1));
        return out;
    }

    /**
     * Run {@code work} on this thread with a deadline of {@code ms} for the script code it calls (a {@code gm.sync} block
     * on the server thread), restoring the outer deadline after. Past it, script code throws {@link TimeoutException}.
     */
    static <T> T within(long ms, java.util.function.Supplier<T> work) {
        long[] deadline = DEADLINE.get();
        long outer = deadline[0];
        long own = System.nanoTime() + ms * 1_000_000L;
        deadline[0] = own == 0 ? 1 : own;
        try {
            return work.get();
        } finally {
            deadline[0] = outer;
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
        long[] deadline = DEADLINE.get();
        long outer = deadline[0];
        // 0 means "no deadline": shift an actual deadline equal to zero by 1 ns.
        long own = start + timeoutMs * 1_000_000L;
        deadline[0] = timeoutMs <= 0 ? 0 : own == 0 ? 1 : own;
        try {
            Object value = create(script, binding).run();
            return new Result(value, null, null, 0, text.toString(), System.nanoTime() - start);
        } catch (VirtualMachineError e) {
            if (!(e instanceof StackOverflowError)) throw e;
            return failed(script, e, text, start);
        } catch (Throwable e) {
            return failed(script, e, text, start);
        } finally {
            deadline[0] = outer;
        }
    }

    private static Result failed(Compiled script, Throwable e, Output text, long start) {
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
        return new Result(null, cause, message, line, text.toString(), System.nanoTime() - start);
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
