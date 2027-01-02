package ua.zentix.almighty.client.door;

import org.objectweb.asm.Type;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Programs in the middle of the game's own methods. {@link Rewriter} starts each method with a question that costs one read of a field while
 * nobody stands in its class ({@code almighty$hooked}, {@link #interfaces} for the interfaces); else the call goes through
 * {@link #around}: the program is asked, the same method runs past its own question, the program is asked again. So the original
 * runs as ever, on the thread and with the hold it had, and none of it is the program's time. No agent and no second copy
 * of a method: what a debugger or a mod sees of the class stays the same.
 */
public final class Hooks {
    private Hooks() {}

    /** The field {@link Rewriter} adds to a class. */
    static final String FIELD = "almighty$hooked";
    /** For all interfaces together: an interface can have no field that changes. */
    public static boolean interfaces;

    /** What stands in a method for one program. On the thread that called the method. */
    interface Stand {
        /** Off the client thread: it is told of the call a moment later and changes nothing. */
        void told(Object self, Object[] args);

        /** Is this call one it stands in? */
        boolean hears(Object self);

        /** New arguments (an {@code Object[]}), a {@link Result} to leave the method out, or null to go on. */
        Object before(Object self, Object[] args);

        /** Another result, or null. */
        Result after(Object self, Object[] args, Object result);

        /** How long the game has waited for the program's functions so far, nanoseconds, and that it waited so long beside them. */
        long waited();

        void cost(long nanos);

        /** Whose it is. */
        Given.Program program();
    }

    record Result(Object of) {}

    private static final Stand[] NOBODY = {};

    private static final class Point {
        final Method method;
        final Class<?> in;
        volatile Stand[] stands = NOBODY;
        volatile MethodHandle own;
        final String name;

        Point(Method method) {
            name = name(method.getDeclaringClass().getName(), method.getName(), MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString());
            this.method = method;
            in = method.getDeclaringClass();
        }
    }

    private static final Map<Method, Point> POINTS = new ConcurrentHashMap<>();
    /** The point whose method runs next on this thread past its question, whether a program is being asked, and whether we look who stands there. */
    private static final ThreadLocal<Object[]> PASSES = ThreadLocal.withInitial(() -> new Object[4]);

    /** Is this the client's own thread? Only there does a program change what a method does. */
    static volatile BooleanSupplier client = () -> false;
    /** Is this a thread where programs hear nothing: the single-player server's? */
    static volatile BooleanSupplier deaf = () -> false;

    /** Methods the programs' own turn, the player's keys and the server's word come through ("class.name(descriptor)"): none is ever left out. */
    private static final Set<String> LIFELINE = ConcurrentHashMap.newKeySet();
    private static volatile long alive = System.nanoTime();
    /** Without a frame for so long, nothing stands anywhere until the next. */
    private static final long SILENT = 3_000_000_000L;

    /** Whatever runs above this call is what the programs' host lives by. */
    public static void lifeline() {
        STACK.walk(frames -> {
            frames.forEach(f -> LIFELINE.add(name(f.getClassName(), f.getMethodName(), f.getDescriptor())));
            return null;
        });
    }

    /** Once a frame, before the programs' turn. */
    public static void frame() {
        alive = System.nanoTime();
        if (standing) lifeline();
        Given.anew();
    }

    /** Does a program stand anywhere? */
    private static volatile boolean standing;
    private static int keys;

    /** A key or the mouse. Its way is learned before anything stands: left out, no key would come to show it. */
    static void key() {
        if (standing || keys < 200) {
            keys++;
            lifeline();
        }
    }

    private static String name(String owner, String method, String descriptor) {
        return owner + "." + method + descriptor;
    }

    // ---- called by rewritten code ----

    /** Links the question of a method, the first time something stands in its class. {@code of}: its descriptor, where others have its name; as a text, for it may name a class that is not here. */
    public static CallSite here(MethodHandles.Lookup in, String name, MethodType type, Object... of) {
        try {
            return new ConstantCallSite(HERE.bindTo(point(declared(in.lookupClass(), name, of.length == 0 ? null : (String) of[0]))));
        } catch (ReflectiveOperationException | LinkageError e) {
            // A class that names one of a mod that is not here tells nobody its methods, and works all the same.
            return new ConstantCallSite(MethodHandles.constant(boolean.class, false));
        }
    }

    private static Method declared(Class<?> in, String name, String of) throws NoSuchMethodException {
        for (Method m : in.getDeclaredMethods()) {
            if (m.getName().equals(name) && (of == null || of.equals(Type.getMethodDescriptor(m)))) return m;
        }
        throw new NoSuchMethodException(in.getName() + "." + name);
    }

    /** Links the call around it. Its {@code this} is the first of the arguments. */
    public static CallSite around(MethodHandles.Lookup in, String name, MethodType type) throws ReflectiveOperationException {
        return around(in, name, type, type.dropParameterTypes(0, 1), false);
    }

    public static CallSite aroundStatic(MethodHandles.Lookup in, String name, MethodType type) throws ReflectiveOperationException {
        return around(in, name, type, type, true);
    }

    private static CallSite around(MethodHandles.Lookup in, String name, MethodType type, MethodType of, boolean isStatic) throws ReflectiveOperationException {
        Class<?> c = in.lookupClass();
        Point p = point(declared(c, name, of.descriptorString()));
        MethodHandle own = isStatic ? in.findStatic(c, name, of) : in.findSpecial(c, name, of, c);
        p.own = own.asType(own.type().generic()).asSpreader(Object[].class, own.type().parameterCount());
        return new ConstantCallSite(AROUND.bindTo(p).asCollector(Object[].class, type.parameterCount()).asType(type));
    }

    private static final MethodHandle HERE, AROUND;

    static {
        MethodHandles.Lookup l = MethodHandles.lookup();
        try {
            HERE = l.findStatic(Hooks.class, "stands", MethodType.methodType(boolean.class, Point.class));
            AROUND = l.findStatic(Hooks.class, "run", MethodType.methodType(Object.class, Point.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static boolean stands(Point p) {
        if (p.stands.length == 0) return false;
        Object[] passes = PASSES.get();
        if (passes[0] != p) return true;
        passes[0] = null;
        return false;
    }

    private static Object run(Point p, Object[] all) throws Throwable {
        long from = System.nanoTime(), away = 0;
        boolean isStatic = Modifier.isStatic(p.method.getModifiers());
        Object self = isStatic ? null : all[0];
        Object[] passes = PASSES.get();
        if (passes[ASKING] != null || passes[LOOKING] != null) return own(p, all);
        List<Stand> hear = new ArrayList<>();
        boolean silent, clients;
        passes[LOOKING] = true; // these questions go through the game's methods too, which may be hooked themselves
        try {
            for (Stand s : p.stands) if (s.hears(self)) hear.add(s);
            silent = hear.isEmpty() || Guard.deaf() || deaf.getAsBoolean() || System.nanoTime() - alive > SILENT || ours();
            clients = client.getAsBoolean();
        } finally {
            passes[LOOKING] = null;
        }
        if (silent) return own(p, all);
        Object[] own = isStatic ? all : Arrays.copyOfRange(all, 1, all.length);
        if (!clients) {
            for (Stand s : hear) s.told(self, own.clone());
            return own(p, all);
        }
        if (Guard.saying()) return own(p, all);
        // Looking, asking and carrying values is the program's time like its functions; the method's own run is not.
        long waited = waited(hear);
        try {
            Object[] args = own;
            Result result = null;
            Stand by = null;
            int asked = 0;
            while (result == null && by == null && asked < hear.size()) { // after one that changes the call no other is asked: whose it is stays clear
                Stand s = hear.get(asked++);
                Object now = asking(passes, s, own, () -> s.before(self, own.clone()));
                if (now instanceof Result r) {
                    if (LIFELINE.contains(p.name)) s.program().end(p.name + " is what this client lives by: it may be heard and changed, not left out");
                    else {
                        result = r;
                        Guard.touch(r.of, 1, s.program());
                    }
                } else if (now != null || passes[WROTE] != null) {
                    by = s;
                    if (now instanceof Object[] other) args = other;
                }
            }
            int secrets = Guard.secrets();
            long left = System.nanoTime(), then = waited(hear);
            try {
                if (result == null) result = new Result(by == null ? own(p, all) : changed(p, self, all, args, by));
            } finally {
                away = System.nanoTime() - left;
                waited += waited(hear) - then; // by other hooks inside it, which count themselves
            }
            if (secrets != Guard.secrets()) return result.of;
            for (int i = asked - 1; i >= 0; i--) {
                Stand s = hear.get(i);
                Object[] with = args;
                Object now = result.of;
                Result other = (Result) asking(passes, s, with(own, now), () -> s.after(self, with.clone(), now));
                if (other != null) result = other;
                if (other != null) Guard.touch(result.of, 1, s.program());
                if (passes[WROTE] != null) Guard.changed(1, s.program());
            }
            return result.of;
        } finally {
            hear.getFirst().cost(System.nanoTime() - from - away - (waited(hear) - waited));
        }
    }

    private static long waited(List<Stand> all) {
        long sum = 0;
        for (Stand s : all) sum += s.waited();
        return sum;
    }

    /** Places in {@link #PASSES}. */
    private static final int ASKING = 1, WROTE = 2, LOOKING = 3;

    /**
     * The program writes a field or an element while a method asks it: of what the method works with (its arguments, what it answers), or of a thing
     * that only holds values. What else of the game's it writes is as at any other time.
     */
    static void wrote(Object into) {
        Object[] passes = PASSES.get();
        if (passes[ASKING] == null || passes[WROTE] != null) return;
        boolean its = loose(into);
        for (Object x : (Object[]) passes[ASKING]) its |= x == into && x != null;
        if (its) passes[WROTE] = true;
    }

    private static final Pattern READS = Pattern.compile("size|isEmpty|length|iterator|hasNext|next|isPresent|orElse|stream|get(?!.*And).*|contains.*|(last)?[iI]ndexOf|peek.*|element|toString|hashCode|equals|keySet|values|entrySet|toArray|subList|[xyzw]");

    /** The program calls a method meanwhile. {@code games}: of its arguments those that are the game's own objects: one that holds values may be filled by anybody's method. */
    static void called(Object on, Executable what, List<Object> games) {
        Object[] passes = PASSES.get();
        if (passes[ASKING] == null || passes[WROTE] != null) return;
        if (loose(on) && !READS.matcher(what.getName()).matches() || games.stream().anyMatch(Hooks::loose)) passes[WROTE] = true;
    }

    /** Of the libraries, what never changes. */
    private static final Pattern LASTING = Pattern.compile("java/(util/(UUID|Locale|Optional.*)|time/.*|math/.*)");

    /** No thing of the game's own but one it keeps values in: an array, a collection, a buffer, a builder. */
    private static boolean loose(Object o) {
        if (o == null || o instanceof String || o instanceof Number && o.getClass().getName().startsWith("java.lang.") || o instanceof Boolean || o instanceof Character
                || o instanceof Enum<?> || o instanceof Class<?> || Proxy.isProxyClass(o.getClass())) return false;
        String type = Type.getInternalName(o.getClass());
        return o.getClass().isArray() || Exits.library.test(type) && !LASTING.matcher(type).matches();
    }

    private static Object[] with(Object[] all, Object result) {
        Object[] more = Arrays.copyOf(all, all.length + 1);
        more[all.length] = result;
        return more;
    }

    /** Asks a function of the program's in place of a method; asked within another question, what that one works with counts too, and it hears of a write. {@code wrote} runs after it, whatever came of it, when it wrote into what the method works with. */
    static Object function(Object[] about, java.util.function.Supplier<Object> question, Runnable wrote) {
        Object[] passes = PASSES.get();
        Object asked = passes[ASKING], before = passes[WROTE];
        passes[ASKING] = asked == null ? about : Stream.concat(Arrays.stream(about), Arrays.stream((Object[]) asked)).toArray();
        passes[WROTE] = null;
        try {
            return question.get();
        } finally {
            boolean did = passes[WROTE] != null;
            passes[ASKING] = asked;
            passes[WROTE] = did && asked != null ? true : before;
            if (did) wrote.run();
        }
    }

    /** What cannot even be asked (a text too long for the program, say) ends the program, and the game goes on. */
    private static Object asking(Object[] passes, Stand of, Object[] about, java.util.function.Supplier<Object> question) {
        passes[ASKING] = about;
        passes[WROTE] = null;
        try {
            return question.get();
        } catch (RuntimeException e) {
            of.program().end(String.valueOf(e.getMessage()));
            return null;
        } finally {
            passes[ASKING] = null;
        }
    }

    /**
     * With a program's arguments the method is the program's call: held, and what is refused in it ends the program, not the game. A method
     * that answers nothing stays as far as it came; one the game waits for an answer of runs again as the game had called it.
     */
    private static Object changed(Point p, Object self, Object[] all, Object[] args, Stand by) throws Throwable {
        Object[] with = args;
        if (all.length > args.length) {
            with = new Object[all.length];
            with[0] = self;
            System.arraycopy(args, 0, with, 1, args.length);
        }
        Object result = null;
        boolean refused = false;
        int was = Guard.lend();
        Given.Steer before = Given.steer(new Given.Steer(by.program(), true));
        try {
            result = own(p, with);
        } catch (Throwable t) {
            String refusal = Guard.refusal(t);
            if (refusal == null) throw t;
            by.program().end(refusal);
            refused = true;
        } finally {
            Given.steered(before);
            Guard.lent(was);
        }
        if (!refused) {
            Guard.touch(result, 1, by.program());
            return result;
        }
        return p.method.getReturnType() == void.class ? null : own(p, all);
    }

    private static Object own(Point p, Object[] all) throws Throwable {
        Object[] passes = PASSES.get();
        passes[0] = p;
        try {
            return p.own.invokeExact(all);
        } finally {
            passes[0] = null;
        }
    }

    /** A function of the game's own, made where a program only steered: nobody holds it, what steered its making steers it ({@link Guard}), and programs hear what it calls as they hear the rest of the game. Here, for {@link #ours} looks for the other frames. */
    record Games(Object to, Given.Steer by) implements InvocationHandler {
        @Override
        public Object invoke(Object self, Method m, Object[] args) throws Throwable {
            if (m.getDeclaringClass() == Object.class) return Guard.plain(self, to, m, args);
            if (!m.trySetAccessible()) throw new IllegalAccessException(m.toString());
            Given.Steer was = Given.steer(by);
            try {
                return m.invoke(to, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                Given.steered(was);
            }
        }
    }

    private static final String OURS = "ua.zentix.almighty.", HERE_ITSELF = Hooks.class.getName();
    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE); // for the descriptors, since Java 25

    /**
     * Does the call come from Almighty's own code? The guard, the settings it keeps and the player's list of programs see the game as it
     * is, and so does a program that calls the game itself.
     */
    private static boolean ours() {
        return STACK.walk(frames -> frames.anyMatch(f -> f.getClassName().startsWith(OURS) && !f.getClassName().startsWith(HERE_ITSELF)));
    }

    // ---- for the door, on the client thread ----

    /** Has the method a question of ours at its start? */
    static boolean open(Method m) {
        return Rewriter.point(m);
    }

    static void stand(Method m, Stand s) throws ReflectiveOperationException {
        standing = true;
        lifeline(); // the program asks in its turn
        Point p = point(m);
        List<Stand> all = new ArrayList<>(List.of(p.stands));
        all.add(s);
        p.stands = all.toArray(Stand[]::new);
        flag(p.in);
    }

    static void leave(Method m, Stand s) throws ReflectiveOperationException {
        Point p = point(m);
        p.stands = Arrays.stream(p.stands).filter(x -> x != s).toArray(Stand[]::new);
        flag(p.in);
    }

    /** The player holds Esc: whatever stands in the game's methods goes. */
    public static void leaveAll(String why) {
        for (Point p : POINTS.values()) for (Stand s : p.stands) s.program().end(why);
    }

    private static Point point(Method m) {
        return POINTS.computeIfAbsent(m, Point::new);
    }

    private static void flag(Class<?> in) throws ReflectiveOperationException {
        boolean any = POINTS.values().stream().anyMatch(p -> p.stands.length > 0 && (in.isInterface() ? p.in.isInterface() : p.in == in));
        if (in.isInterface()) {
            interfaces = any;
            return;
        }
        Field f = in.getDeclaredField(FIELD);
        if (!f.trySetAccessible()) throw new InaccessibleObjectException(in.getName());
        f.setBoolean(null, any);
    }
}
