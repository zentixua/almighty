package ua.zentix.almighty.script;

import org.codehaus.groovy.ast.ASTNode;
import org.codehaus.groovy.ast.ClassCodeVisitorSupport;
import org.codehaus.groovy.ast.ClassNode;
import org.codehaus.groovy.ast.expr.ArgumentListExpression;
import org.codehaus.groovy.ast.expr.ClassExpression;
import org.codehaus.groovy.ast.expr.ConstructorCallExpression;
import org.codehaus.groovy.ast.expr.Expression;
import org.codehaus.groovy.ast.expr.MethodCallExpression;
import org.codehaus.groovy.ast.expr.PropertyExpression;
import org.codehaus.groovy.ast.expr.StaticMethodCallExpression;
import org.codehaus.groovy.ast.expr.TupleExpression;
import org.codehaus.groovy.ast.expr.VariableExpression;
import org.codehaus.groovy.classgen.GeneratorContext;
import org.codehaus.groovy.control.CompilationFailedException;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilePhase;
import org.codehaus.groovy.control.CompilerConfiguration;
import org.codehaus.groovy.control.Phases;
import org.codehaus.groovy.control.SourceUnit;
import org.codehaus.groovy.control.customizers.CompilationCustomizer;
import org.codehaus.groovy.control.messages.SyntaxErrorMessage;
import org.codehaus.groovy.syntax.SyntaxException;

import java.util.Map;
import java.util.Set;

/**
 * The script accident guard (plan 4.11, E2.9) on the Groovy AST rather than the source text, by one thread rule
 * (hard-limits proposal, S1-S8): blocking work (sleeping, file IO, processes, tasks handed to an executor) is refused
 * only where it holds the server thread, that is in a rule's script and inside {@code gm.sync}; a {@code script} call's
 * own code runs on its own thread and may do it (the engine is the {@code code} kind, the owner's). What the game calls
 * later or what races the world is refused everywhere: chunk tickets, synchronous chunk loads, event-bus listeners,
 * threads and timers that outlive the script, JVM exit, the server's live region files, and game objects off the server
 * thread. Read from the parse, so a comment or a string that names them is
 * not refused and a call is not hidden by spacing. Groovy's own {@code SecureASTCustomizer} checks receivers by
 * resolved class only, which a dynamic script rarely has (most receivers are untyped variables); this visitor matches
 * the names the parse gives at conversion, as the regexes did, which is what an accident guard needs (not security: a
 * determined script still reaches the JVM, which is why the engine is owner-only). Used as a compilation customizer
 * by {@link Scripts#compile} and, for the bridge's early 403, by {@link #check}.
 */
public final class ScriptGuard extends CompilationCustomizer {
    static final String TICKETS = "chunk tickets from a script: a ticket type's comparator is called later outside every deadline,"
            + " and setChunkForced or forceChunk load the chunk on the server thread; to keep chunks running send"
            + " gm.command('forceload add <x> <z>') (the server loads them first); to hold them loaded, area prepare (in a script call"
            + " gm.call('area', [action: 'prepare', ...]))";
    static final String CHUNK = "getChunk loads a missing chunk on the server thread until it is generated (getChunk(x, z, false) is"
            + " read the same way here): read with getChunkNow, and load a far place with area prepare (in a script call"
            + " gm.call('area', [action: 'prepare', ...]))";
    /** Server thread only: a task handed to an executor or a future from a rule or gm.sync runs outside the tick's deadline. */
    static final String THREADS = "a task handed to an executor or a future here runs outside the tick's deadline (rules and gm.sync run on"
            + " the server thread): repeat work with a rule's every, or do it in a script call's own code";
    /** Everywhere: a thread or timer started by a script outlives it. */
    static final String OUTLIVES = "a thread or timer started from a script outlives it: no deadline, pause, stop or undo reaches it;"
            + " repeat work with a rule's every, or loop in a script call with gm.sleep";
    static final String BUS = "an event-bus listener lives until restart, outside every budget, pause and stop: react to events with rule.add";
    static final String SLEEP = "sleeping here holds the server thread (rules and gm.sync run on it): a script call's own code may sleep"
            + " (gm.sleep), a rule repeats with every";
    static final String EXIT = "System.exit and Runtime.exit or halt stop the server without saving: stop it with a stop line of its"
            + " own (gm.command('stop'), a command call's commands: [\"stop\"]), which runs the restart wrapper";
    static final String PROCESS = "a process here would be waited for on the server thread (rules and gm.sync run on it): start it from a"
            + " script call's own code";
    /**
     * 06.12 session B2: region and NBT file reads held the server thread 13-27 s against a 10 s cap, since the deadline
     * cannot stop a Java call; the world froze for everyone. Server thread only.
     */
    static final String IO = "file reads and writes here hold the server thread past any deadline (rules and gm.sync run on it): do"
            + " them in a script call's own code outside gm.sync, or use the file tool";
    /** Everywhere: the server's IO worker owns the live region files (their classes, and a path naming one). */
    static final String REGION = "the server's IO worker owns the live region files: reading or writing them from a script races it and"
            + " corrupts them; read the world with view or blocks, restore a place with undo or a build";
    /** A world-data file named in a string: a region (.mca, .mcc) or a region folder (region/, entities/, poi/). */
    private static final java.util.regex.Pattern REGION_PATH = java.util.regex.Pattern.compile(
            "(?i)(.*\\.mc[ac]|(.*[/\\\\])?(region|entities|poi)[/\\\\].*|.*[/\\\\](region|entities|poi))");

    /**
     * P2 (06.12 review): a {@code script} call's code runs on its own thread, where touching a game object races the
     * server thread (world corruption, which Paper's {@code AsyncCatcher} exists to catch). Read from the parse, best
     * effort (Groovy is dynamic): the imported game classes and any {@code net.minecraft} or {@code com.mojang} name.
     */
    static final String GAME = "game objects are touched only inside gm.sync { server -> ... } (the owner's code, on the server thread,"
            + " a few ms at most); elsewhere a script reaches the world through gm.call('<tool>', [...]) and gm.command('...')";
    private static final Set<String> GAME_NAMES = Scripts.importedNames();

    /** Names that are refused wherever the parse names them (a class, a static member). */
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("TicketType", TICKETS), Map.entry("Executors", OUTLIVES), Map.entry("ThreadPoolExecutor", OUTLIVES),
            Map.entry("ScheduledThreadPoolExecutor", OUTLIVES), Map.entry("CompletableFuture", THREADS),
            Map.entry("ProcessBuilder", PROCESS), Map.entry("EVENT_BUS", BUS),
            Map.entry("Files", IO), Map.entry("Paths", IO), Map.entry("NbtIo", IO), Map.entry("RegionFile", REGION),
            Map.entry("RegionFileStorage", REGION), Map.entry("RandomAccessFile", IO), Map.entry("FileChannel", IO),
            Map.entry("FileInputStream", IO), Map.entry("FileOutputStream", IO), Map.entry("FileReader", IO), Map.entry("FileWriter", IO),
            Map.entry("File", IO));
    /** Methods refused whatever they are called on. */
    private static final Map<String, String> METHODS = Map.ofEntries(
            Map.entry("addRegionTicket", TICKETS), Map.entry("addTicket", TICKETS), Map.entry("forceChunk", TICKETS),
            Map.entry("setChunkForced", TICKETS), Map.entry("getChunk", CHUNK), Map.entry("getChunkAt", CHUNK),
            Map.entry("addListener", BUS), Map.entry("toFile", IO), Map.entry("readCompressed", IO), Map.entry("writeCompressed", IO),
            Map.entry("newInputStream", IO), Map.entry("newBufferedReader", IO), Map.entry("readAllLines", IO),
            // Groovy's own shortcuts on a Path or File (the world folder from getWorldPath): the usual way a script reads one.
            Map.entry("getWorldPath", IO), Map.entry("readLines", IO), Map.entry("eachLine", IO), Map.entry("eachFile", IO),
            Map.entry("eachFileRecurse", IO), Map.entry("withReader", IO), Map.entry("withInputStream", IO), Map.entry("newReader", IO),
            Map.entry("readBytes", IO));
    /** Methods refused on an explicit receiver (a task handed to an executor, a bus registration). */
    private static final Map<String, String> ON_RECEIVER = Map.of("execute", THREADS, "submit", THREADS, "schedule", THREADS, "register", BUS);
    private static final Set<String> NEW = Set.of("Thread", "Timer", "ProcessBuilder", "File");
    /** Reasons that hold only on the server thread (a rule's script, a gm.sync block); the rest hold everywhere. */
    private static final Set<String> SERVER_THREAD = Set.of(THREADS, SLEEP, PROCESS, IO);

    /** Whether the code runs on its own thread (a {@code script} call): game names only inside {@code gm.sync}. */
    private final boolean offThread;

    public ScriptGuard() {
        this(false);
    }

    public ScriptGuard(boolean offThread) {
        super(CompilePhase.CONVERSION);
        this.offThread = offThread;
    }

    @Override
    public void call(SourceUnit source, GeneratorContext context, ClassNode classNode) throws CompilationFailedException {
        boolean free = offThread && !syncs(source.getAST().getClasses());
        Visitor v = new Visitor(source, offThread, free);
        String imported = imports(source.getAST(), free);
        if (imported != null) v.deny(imported, classNode);
        v.visitClass(classNode);
        if (v.why != null) {
            source.getErrorCollector().addError(new SyntaxErrorMessage(new SyntaxException("denied: " + v.why,
                    v.at.getLineNumber(), v.at.getColumnNumber()), source));
        }
    }

    /** The reason this rule script source is refused, or null (also null when it does not parse: the compile reports that). */
    public static String check(String code) {
        return check(code, false);
    }

    /** As {@link #check(String)}; {@code offThread}: a {@code script} call's code ({@link #GAME}). */
    public static String check(String code, boolean offThread) {
        if (code == null) return null;
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration());
        SourceUnit source = unit.addSource("guard.groovy", code);
        try {
            unit.compile(Phases.CONVERSION);
        } catch (RuntimeException e) {
            // CompilationFailedException among them: the real compile reports a syntax error.
            return null;
        }
        boolean free = offThread && !syncs(unit.getAST().getClasses());
        String imported = imports(source.getAST(), free);
        if (imported != null) return imported;
        for (ClassNode c : unit.getAST().getClasses()) {
            Visitor v = new Visitor(source, offThread, free);
            v.visitClass(c);
            if (v.why != null) return v.why;
        }
        return null;
    }

    /**
     * Whether a script call's code calls {@code sync} (a {@code gm.sync} block: game objects, the owner's), read from the
     * parse; false when it does not parse (the compile reports that).
     */
    public static boolean syncs(String code) {
        CompilationUnit unit = new CompilationUnit(new CompilerConfiguration());
        unit.addSource("sync.groovy", code);
        try {
            unit.compile(Phases.CONVERSION);
        } catch (RuntimeException e) {
            return false;
        }
        return syncs(unit.getAST().getClasses());
    }

    /** As {@link #syncs(String)} on parsed classes: a {@code sync} call or a pointer to it ({@code gm.&sync}). */
    private static boolean syncs(java.util.List<ClassNode> classes) {
        boolean[] found = {false};
        for (ClassNode c : classes) {
            new ClassCodeVisitorSupport() {
                @Override
                protected SourceUnit getSourceUnit() {
                    return null;
                }

                @Override
                public void visitMethodCallExpression(MethodCallExpression call) {
                    if ("sync".equals(call.getMethodAsString())) found[0] = true;
                    super.visitMethodCallExpression(call);
                }

                @Override
                public void visitMethodPointerExpression(org.codehaus.groovy.ast.expr.MethodPointerExpression p) {
                    if ("sync".equals(p.getMethodName().getText())) found[0] = true;
                    super.visitMethodPointerExpression(p);
                }
            }.visitClass(c);
        }
        return found[0];
    }

    /** Types whose import under another name, or whose static members imported, would hide a refused call. */
    private static final Set<String> HIDDEN = Set.of("Thread", "Timer", "ProcessBuilder", "Runtime", "System");

    /**
     * Imports that hide a refused name (review of E2.9): any import of a refused class ({@link #NAMES}), and an alias or
     * a static import of {@link #HIDDEN} ({@code import static java.lang.Thread.sleep as nap}).
     */
    private static String imports(org.codehaus.groovy.ast.ModuleNode module, boolean free) {
        if (module == null) return null;
        java.util.List<org.codehaus.groovy.ast.ImportNode> all = new java.util.ArrayList<>(module.getImports());
        all.addAll(module.getStaticImports().values());
        all.addAll(module.getStaticStarImports().values());
        for (org.codehaus.groovy.ast.ImportNode i : all) {
            if (i.getType() == null) continue;
            String type = i.getType().getNameWithoutPackage();
            // Code on the server thread (a rule's script, or a script call with a gm.sync block anywhere, since an alias or
            // a helper hides its uses inside the block): any refused class imported. A script call without one: only
            // what is refused everywhere.
            String why = NAMES.get(type);
            boolean renamed = i.getAlias() != null && !i.getAlias().equals(i.isStatic() ? i.getFieldName() : type);
            if (why == null && HIDDEN.contains(type) && (i.isStatic() || i.isStar() || renamed)) {
                String member = i.isStatic() ? i.getFieldName() : null;
                why = type.equals("ProcessBuilder") ? PROCESS
                        : type.equals("Thread") && "sleep".equals(member) ? SLEEP
                        : type.equals("Thread") || type.equals("Timer") ? OUTLIVES : EXIT;
            }
            if (why != null && (!free || !SERVER_THREAD.contains(why))) return why;
        }
        return null;
    }

    private static final class Visitor extends ClassCodeVisitorSupport {
        private final SourceUnit source;
        private final boolean offThread;
        /**
         * Whether blocking work is allowed outside {@code sync} blocks: a script call whose code has no {@code gm.sync}
         * at all. With one anywhere the whole script keeps the server thread's rules, since a helper closure or method
         * defined outside the block can run inside it, where the parse cannot follow it (review of #728).
         */
        private final boolean free;
        /** How deep inside {@code sync} closures the visit is (game names are allowed there). */
        private int sync;
        String why;
        ASTNode at;

        Visitor(SourceUnit source, boolean offThread, boolean free) {
            this.source = source;
            this.offThread = offThread;
            this.free = free;
        }

        /** Off the server thread, outside {@code sync}: a game class named here is refused ({@link #GAME}). */
        private void game(String name, ASTNode node) {
            if (!offThread || sync > 0 || name == null) return;
            if (GAME_NAMES.contains(name) || name.startsWith("net.minecraft.") || name.startsWith("com.mojang.")) deny(GAME, node);
        }

        private void game(ClassNode type, ASTNode node) {
            if (type == null) return;
            game(type.getName(), node);
            game(type.getNameWithoutPackage(), node);
        }

        @Override
        public void visitDeclarationExpression(org.codehaus.groovy.ast.expr.DeclarationExpression d) {
            if (d.getLeftExpression() instanceof VariableExpression v) game(v.getOriginType(), d);
            super.visitDeclarationExpression(d);
        }

        @Override
        public void visitCastExpression(org.codehaus.groovy.ast.expr.CastExpression c) {
            game(c.getType(), c);
            super.visitCastExpression(c);
        }

        @Override
        protected SourceUnit getSourceUnit() {
            return source;
        }

        /** Whether this point of the code runs on the server thread: a rule's script, or inside a gm.sync block. */
        private boolean serverThread() {
            return !free || sync > 0;
        }

        @Override
        public void visitConstantExpression(org.codehaus.groovy.ast.expr.ConstantExpression c) {
            if (c.getValue() instanceof String s && REGION_PATH.matcher(s).matches()) deny(REGION, c);
            super.visitConstantExpression(c);
        }

        private void deny(String reason, ASTNode node) {
            if (SERVER_THREAD.contains(reason) && !serverThread()) return;
            if (why == null) {
                why = reason;
                at = node;
            }
        }

        /** The name the parse gives a receiver or class reference: a variable, a class, or a qualified name's last part. */
        private static String name(Expression e) {
            if (e instanceof VariableExpression v) return v.getName();
            if (e instanceof ClassExpression c) return c.getType().getNameWithoutPackage();
            if (e instanceof PropertyExpression p) return p.getPropertyAsString();
            return null;
        }

        private static int arguments(Expression args) {
            return args instanceof TupleExpression t ? t.getExpressions().size() : args == ArgumentListExpression.EMPTY_ARGUMENTS ? 0 : 1;
        }

        @Override
        public void visitMethodCallExpression(MethodCallExpression call) {
            String method = call.getMethodAsString();
            Expression receiver = call.getObjectExpression();
            String on = name(receiver);
            if (method != null) {
                // Groovy's String.execute() starts a process ("ls".execute()), not a task for an executor.
                boolean process = method.equals("execute") && arguments(call.getArguments()) == 0
                        && (receiver instanceof org.codehaus.groovy.ast.expr.ConstantExpression c && c.getValue() instanceof String
                        || receiver instanceof org.codehaus.groovy.ast.expr.GStringExpression
                        || receiver instanceof org.codehaus.groovy.ast.expr.ListExpression);
                if (METHODS.containsKey(method)) deny(METHODS.get(method), call);
                else if (process) deny(PROCESS, call);
                else if (ON_RECEIVER.containsKey(method) && !call.isImplicitThis()) deny(ON_RECEIVER.get(method), call);
                else if (method.startsWith("start") && "Thread".equals(on)) deny(OUTLIVES, call);
                else if (method.equals("sleep") && (call.isImplicitThis() || "Thread".equals(on) || "this".equals(on))) deny(SLEEP, call);
                else if (method.equals("wait") && arguments(call.getArguments()) == 0) deny(SLEEP, call);
                else if (method.equals("exit") && "System".equals(on)) deny(EXIT, call);
                else if (Set.of("exec", "exit", "halt").contains(method)
                        && (receiver instanceof MethodCallExpression m && "getRuntime".equals(m.getMethodAsString()) || "Runtime".equals(on))) {
                    deny(method.equals("exec") ? PROCESS : EXIT, call);
                }
            }
            if (on != null && NAMES.containsKey(on)) deny(NAMES.get(on), call);
            boolean block = offThread && "sync".equals(method);
            if (block) {
                // The receiver is outside the block; only its closure argument runs on the server thread.
                call.getObjectExpression().visit(this);
                sync++;
                try {
                    call.getArguments().visit(this);
                } finally {
                    sync--;
                }
                return;
            }
            super.visitMethodCallExpression(call);
        }

        @Override
        public void visitStaticMethodCallExpression(StaticMethodCallExpression call) {
            String method = call.getMethod();
            game(call.getOwnerType(), call);
            if (METHODS.containsKey(method)) deny(METHODS.get(method), call);
            else if (method.equals("sleep")) deny(SLEEP, call);
            super.visitStaticMethodCallExpression(call);
        }

        @Override
        public void visitConstructorCallExpression(ConstructorCallExpression call) {
            String type = call.getType().getNameWithoutPackage();
            game(call.getType(), call);
            if (NEW.contains(type)) deny(type.equals("ProcessBuilder") ? PROCESS : type.equals("File") ? IO : OUTLIVES, call);
            else if (NAMES.containsKey(type)) deny(NAMES.get(type), call);
            super.visitConstructorCallExpression(call);
        }

        @Override
        public void visitPropertyExpression(PropertyExpression p) {
            String n = p.getPropertyAsString();
            if (n != null && NAMES.containsKey(n)) deny(NAMES.get(n), p);
            game(p.getText(), p);
            super.visitPropertyExpression(p);
        }

        @Override
        public void visitVariableExpression(VariableExpression v) {
            if (NAMES.containsKey(v.getName())) deny(NAMES.get(v.getName()), v);
            game(v.getName(), v);
            super.visitVariableExpression(v);
        }

        @Override
        public void visitClassExpression(ClassExpression c) {
            String n = c.getType().getNameWithoutPackage();
            if (NAMES.containsKey(n)) deny(NAMES.get(n), c);
            game(c.getType(), c);
            super.visitClassExpression(c);
        }
    }
}
