package ua.zentix.almighty.client.door;

import com.google.common.collect.MapMaker;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.ArrayListDeque;
import org.objectweb.asm.Type;
import ua.zentix.almighty.client.program.BoxFunction;
import ua.zentix.almighty.client.program.BoxPart;

import java.io.ByteArrayOutputStream;
import java.io.CharArrayWriter;
import java.io.DataOutput;
import java.io.File;
import java.io.OutputStream;
import java.io.StringWriter;
import java.io.Writer;
import java.lang.invoke.MethodHandle;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.nio.Buffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Values on their way through the door. Numbers, texts and truth values go as they are. An object of the game stays in
 * Java, and the program holds a handle to its {@link Ref}: only this class makes one, so what comes back in a Ref is the
 * game's own, and anything else (a list, a map) the program made itself. A function of the program stands in for an
 * interface of the game's with one method, an object of functions for any.
 */
final class Values {
    /** An object of the game, as the program holds it. */
    record Ref(Object of) {
        // By identity: two equal lists are two objects.
        @Override
        public boolean equals(Object o) {
            return this == o;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    /** A class itself, as {@code game('...')} gives it: its static side. */
    record Static(Class<?> of) {}

    /** "This value does not fit there." */
    static final Object NO = new Object();
    private static final int MAX_TEXT = 1 << 20;
    /** Past it a number is not exact any more. */
    private static final double EXACT = 1L << 53;

    /**
     * A text that is a file's place, or a scheme that opens one: left in the game's memory, it could be used later when
     * the program is gone. The game needs none from a program, which names its things by ids.
     */
    private static final Pattern PLACE = Pattern.compile("(?i)(^|[/\\\\])\\.\\.([/\\\\]|$)|^~?/[^/\\s]+/|^[a-z]:[/\\\\]|^\\\\\\\\|^(file|jar|ftp|smb):");
    /** The shape of a sign-in token, for those of other mods. The letters before the dot are taken once, dot or none: a long run of them costs no more. */
    private static final Pattern TOKEN = Pattern.compile("eyJ[\\w-]{10,}+(\\.[\\w-]{4,}+(\\.[\\w-]*+){0,3}+)?+");
    private static final String HIDDEN = "(hidden)";

    /** The client thread and the program, as a function asked by the game needs them. */
    interface Host {
        boolean clientThread();

        /** Does it on the client thread, a moment later. */
        void later(Runnable work);

        /** A line in the program's log. On the client thread. */
        void say(String line);

        /** How long the game has waited for the program's functions so far, nanoseconds, and that it waited so long beside them. On the client thread. */
        long waited();

        void cost(long nanos);

        /** Ends the program. On the client thread. */
        void end(String why);
    }

    private final Host host;
    /** As the giver of what the game asks for. Its end may be asked for on any thread. */
    final Given.Program program;
    private final Set<String> secrets = new HashSet<>();
    private final Map<Class<?>, Static> statics = new HashMap<>();
    private final Map<Object, Known> refs = new IdentityHashMap<>();
    private final ReferenceQueue<Ref> gone = new ReferenceQueue<>();
    private final Map<BoxFunction, Map<Class<?>, WeakReference<Object>>> stands = new WeakHashMap<>();
    private volatile boolean closed;

    /** The one Ref of an object, as long as the program holds it. */
    private static final class Known extends WeakReference<Ref> {
        private final Object of;

        Known(Ref ref, ReferenceQueue<Ref> queue) {
            super(ref, queue);
            of = ref.of;
        }
    }

    Values(Host host, Set<String> secrets) {
        this.host = host;
        program = new Given.Program(why -> {
            if (host.clientThread()) host.end(why);
            else host.later(() -> host.end(why));
        });
        for (String s : secrets) if (s.length() >= 8) this.secrets.add(s); // a development client has a token of one letter
    }

    void close() {
        closed = true;
        program.close();
        refs.clear();
        stands.clear();
    }

    // ---- to the program ----

    Object out(Object o) {
        return switch (o) {
            case null -> null;
            case Boolean b -> b;
            case Character c -> c.toString();
            case String s -> hide(s);
            // By its own shortest text: 0.1f is 0.1 for the program too.
            case Float f -> Double.valueOf(f.toString());
            case Number n when n.getClass().getName().startsWith("java.lang.") -> n;
            default -> handle(o);
        };
    }

    /** The object itself stays here, whatever it is. */
    Object handle(Object o) {
        if (o == null) return null;
        if (Reach.secret(o)) return HIDDEN;
        if (o instanceof String s) o = hide(s);
        // The lines typed before, which the player's arrow brings back: a program reads them, and what it writes stays with it.
        if (o instanceof ArrayListDeque<?> lines) o = new ArrayList<>(lines);
        for (Object k; (k = gone.poll()) != null; ) if (refs.get(((Known) k).of) == k) refs.remove(((Known) k).of);
        Object key = o instanceof Class<?> c ? statics.computeIfAbsent(c, Static::new) : o instanceof Static s ? statics.computeIfAbsent(s.of, c -> s) : o;
        Known known = refs.get(key);
        Ref ref = known == null ? null : known.get();
        if (ref == null) refs.put(key, new Known(ref = new Ref(key), gone));
        return new BoxPart.Handle(ref);
    }

    /** The account's token never leaves, whatever text it stands in. */
    String hide(String s) {
        if (s == null) return null;
        for (String secret : secrets) if (s.contains(secret)) return HIDDEN;
        if (s.length() > MAX_TEXT) throw new IllegalArgumentException("a text of " + s.length() + " letters; at most " + MAX_TEXT + " at once: take it in parts");
        String shown = s;
        if (shown.contains("PRIVATE KEY") || shown.contains("private exponent")) return HIDDEN;
        return shown.contains("eyJ") ? TOKEN.matcher(shown).replaceAll(t -> t.group(1) == null ? "$0" : HIDDEN) : shown;
    }

    // ---- from the program ----

    static Object thing(Object handle) {
        if (handle instanceof Ref r) return r.of;
        throw new IllegalArgumentException("not an object of the game");
    }

    /** The program's value as this type, or {@link #NO}. */
    Object in(Object v, Class<?> as) {
        return switch (v) {
            case null -> as.isPrimitive() ? NO : null;
            case Ref(Static(Class<?> c)) -> as.isInstance(c) ? c : NO;
            case Ref(Object o) -> {
                // A place is nothing a program may give, not even the game's own: it could be written to later.
                if (o instanceof File || o instanceof Path || o instanceof URI || o instanceof URL || o instanceof InetAddress || o instanceof SocketAddress) {
                    throw new SecurityException("a file or an address: " + o.getClass().getSimpleName());
                }
                if (writes(o)) throw new SecurityException("a stream the game or a mod has open: " + o.getClass().getSimpleName());
                // Its memory may be the game's again, or nobody's, by the time it is used, and one in Java's own heap has no place native code could go to: nothing asks which it is.
                if (o instanceof Buffer || o instanceof Buffer[]) throw new SecurityException("a buffer of the game's: into an image goes game.paint, into a parameter that is an array of numbers a typed array");
                // A text the game made of the program's values is the program's text.
                if (o instanceof CharSequence s && as.isInstance(o)) text(s.toString(), String.class);
                yield as.isInstance(o) ? o : NO;
            }
            case Boolean b -> as == boolean.class || as.isAssignableFrom(Boolean.class) ? b : NO;
            case Long l -> as == long.class || as.isAssignableFrom(Long.class) ? l : NO;
            case BigInteger i -> as.isInstance(i) ? i : NO;
            case byte[] b -> Bytes.as(b, as);
            case Double d -> number(d, as);
            case String s -> text(s, as);
            case BoxFunction f -> function(as, f);
            case List<?> l -> list(l, as);
            case Map<?, ?> m -> as.isInterface() && !m.isEmpty() && m.values().stream().allMatch(BoxFunction.class::isInstance) ? functions(as, m) : map(m, as);
            default -> NO;
        };
    }

    /** What holds values and the program made itself, by identity. A stream among them ends in its own memory, as each was given only such a one. */
    private final Map<Object, Boolean> own = new MapMaker().weakKeys().makeMap();
    private static final Set<Class<?>> IN_MEMORY = Set.of(ByteArrayOutputStream.class, StringWriter.class, CharArrayWriter.class);

    /** What a program made by {@code new}. */
    Object made(Object o) {
        if (o.getClass().getClassLoader() == null || Exits.library.test(Type.getInternalName(o.getClass()))) own.put(o, true);
        return o;
    }

    boolean own(Object o) {
        return o != null && own.containsKey(o);
    }

    /** May what is written into it leave the game? */
    boolean writes(Object o) {
        return (o instanceof OutputStream || o instanceof Writer || o instanceof DataOutput) && !IN_MEMORY.contains(o.getClass()) && !own(o);
    }

    private Object map(Map<?, ?> m, Class<?> as) {
        if (!as.isAssignableFrom(LinkedHashMap.class)) return NO;
        Map<Object, Object> made = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) {
            Object v = in(e.getValue(), Object.class);
            if (v == NO) return NO;
            made.put(text((String) e.getKey(), Object.class), v);
        }
        return made;
    }

    private Object list(List<?> l, Class<?> as) {
        if (as.isArray()) {
            Object made = Array.newInstance(as.getComponentType(), l.size());
            for (int i = 0; i < l.size(); i++) {
                Object v = in(l.get(i), as.getComponentType());
                if (v == NO) return NO;
                Array.set(made, i, v);
            }
            return made;
        }
        Collection<Object> made = as.isAssignableFrom(ArrayList.class) ? new ArrayList<>() : as == Set.class ? new HashSet<>() : null;
        if (made == null) return NO;
        for (Object x : l) {
            Object v = in(x, Object.class);
            if (v == NO) return NO;
            made.add(v);
        }
        return made;
    }

    private static Object text(String s, Class<?> as) {
        if (as.isEnum()) {
            for (Object c : as.getEnumConstants()) if (((Enum<?>) c).name().equals(s)) return c;
            return NO;
        }
        if ((as == char.class || as == Character.class) && s.length() == 1) {
            Words.add(s);
            return s.charAt(0);
        }
        if (!as.isAssignableFrom(String.class)) return NO;
        if (PLACE.matcher(s).find()) throw new SecurityException("a text that names a file's place: " + s);
        Words.add(s);
        return s;
    }

    private static Object number(double d, Class<?> as) {
        boolean isWhole = d == Math.rint(d) && Math.abs(d) <= EXACT;
        if (as == Object.class || as == Number.class) return isWhole && d == (int) d ? (Object) (int) d : (Object) d;
        if (as == double.class || as == Double.class) return d;
        if (as == float.class || as == Float.class) return (float) d;
        if (!isWhole) return NO;
        long l = (long) d;
        if (as == int.class || as == Integer.class) {
            // A colour written as 0xAARRGGBB is a number past int's own range.
            return l == (int) l || l >>> 32 == 0 ? (Object) (int) l : NO;
        }
        if (as == long.class || as == Long.class) return l;
        if (as == short.class || as == Short.class) return l == (short) l ? (Object) (short) l : NO;
        if (as == byte.class || as == Byte.class) return l == (byte) l ? (Object) (byte) l : NO;
        if (as == char.class || as == Character.class) {
            if (l != (char) l) return NO;
            Words.add(String.valueOf((char) l));
            return (char) l;
        }
        return NO;
    }

    /** The program's value as a Java object of the same type as another, for a place that does not say which it takes. */
    Object like(Object other, Object v) {
        Class<?> as = other instanceof Enum<?> e ? e.getDeclaringClass() : other instanceof List<?> ? List.class : other.getClass();
        return in(v, as);
    }

    /** How well a value fits a parameter, to choose between methods of one name; {@code fitted} is what {@link #in} made of it. */
    static int fit(Object v, Class<?> as, Object fitted) {
        if (fitted == null) return 1;
        if (v instanceof Double d) {
            return as == int.class ? 6 : as == double.class ? 5 : as == float.class ? 4 : as == long.class ? d == Math.rint(d) ? 3 : 0 : as.isPrimitive() ? 2 : 1;
        }
        return as == fitted.getClass() || as == boolean.class ? 6 : as == Object.class ? 1 : as.isInterface() ? 3 : 4;
    }

    // ---- functions of the program ----

    /** One and the same object for the same function and interface: a listener is found by it again. */
    private Object function(Class<?> as, BoxFunction f) {
        if (closed(as)) return NO;
        Set<String> names = new HashSet<>();
        for (Method m : as.getMethods()) if (Modifier.isAbstract(m.getModifiers())) names.add(m.getName());
        names.removeAll(Set.of("equals", "hashCode", "toString")); // of Object, which some interfaces name again
        if (names.size() != 1) return NO; // it would not know which it is: an object of functions says
        Map<Class<?>, WeakReference<Object>> mine = stands.computeIfAbsent(f, k -> new HashMap<>());
        WeakReference<Object> known = mine.get(as);
        Object made = known == null ? null : known.get();
        if (made == null) mine.put(as, new WeakReference<>(made = stand(as, Map.of(names.iterator().next(), f))));
        return made;
    }

    private Object functions(Class<?> as, Map<?, ?> named) {
        return closed(as) ? NO : stand(as, named);
    }

    private static boolean closed(Class<?> as) {
        for (Method m : as.isInterface() ? as.getMethods() : new Method[0]) if (Addresses.feeds(m)) return true; // raw memory goes by its answer
        return !as.isInterface() || as.isSealed() || !Reach.open(as) || Addresses.raw(Type.getInternalName(as));
    }

    private Object stand(Class<?> as, Map<?, ?> named) {
        ClassLoader loader = as.getClassLoader() == null ? Values.class.getClassLoader() : as.getClassLoader();
        return Proxy.newProxyInstance(loader, new Class<?>[]{as}, (self, m, args) -> called(self, m, args, named));
    }

    private Object called(Object self, Method m, Object[] args, Map<?, ?> named) throws Throwable {
        if (m.getDeclaringClass() == Object.class) {
            return switch (m.getName()) {
                case "equals" -> self == args[0];
                case "hashCode" -> System.identityHashCode(self);
                default -> "a program's function";
            };
        }
        BoxFunction f = (BoxFunction) named.get(m.getName());
        if (f == null && m.isDefault()) return InvocationHandler.invokeDefault(self, m, args);
        return f == null ? nothing(m.getReturnType()) : ask(f, m, args == null ? new Object[0] : args, 0, () -> nothing(m.getReturnType()));
    }

    interface Else {
        Object get() throws Throwable;
    }

    /**
     * How long another thread of the game waits for a program's answer: many frames of a slow client. Where the client thread waits for that very
     * thread nobody answers, and the game stands still for so long, once.
     */
    private static final long WAIT_MS = 1000;
    private static final int MAX_LATER = 256;
    private final AtomicInteger later = new AtomicInteger();
    private final Set<String> said = ConcurrentHashMap.newKeySet();
    /** An answer came too late once: the client thread may be waiting for the one that asked, and nobody waits again. */
    private volatile boolean late;

    /**
     * The game asks a function of the program's in place of {@code m}. On the client thread at once. From another thread it is asked on
     * the client thread a moment later: the game waits for it only where the method answers something. A program that has ended, or
     * cannot be asked there, has nothing to say: {@code instead}.
     *
     * @param inside as {@link Guard#touch} has it
     */
    Object ask(BoxFunction f, Method m, Object[] args, int inside, Else instead) throws Throwable {
        Class<?> returns = m.getReturnType();
        if (closed) return instead.get();
        if (host.clientThread()) {
            Object v;
            try {
                v = Hooks.function(args, () -> answer(f, m, args), () -> Guard.changed(inside, program));
            } catch (RuntimeException e) {
                if (Guard.held()) throw e; // inside the program's own call: its error to catch
                program.end(String.valueOf(e.getMessage()));
                return instead.get();
            }
            if (closed) return instead.get();
            if (returns != void.class) Guard.touch(v, inside, program);
            return v;
        }
        if (Guard.deaf() || Hooks.deaf.getAsBoolean()) {
            say(m.getName() + " was called on " + (Guard.deaf() ? "a thread that has the microphone" : "a thread of the server in this game") + ": a program is not asked there");
            return instead.get();
        }
        CompletableFuture<Object> answer = new CompletableFuture<>();
        if (!later(m.getName(), () -> answer.complete(answer(f, m, args)))) return instead.get();
        if (returns == void.class) return null;
        try {
            if (!late) {
                Object v = answer.get(WAIT_MS, TimeUnit.MILLISECONDS);
                if (!closed) {
                    Guard.touch(v, inside, program);
                    return v;
                }
            }
        } catch (TimeoutException e) {
            late = true;
        }
        say(m.getName() + " was called on the thread " + Thread.currentThread().getName() + ", which waits " + WAIT_MS + " ms for an answer, and none after one came late: the game goes on without");
        return instead.get();
    }

    private Object answer(BoxFunction f, Method m, Object[] args) {
        if (closed) return null;
        Class<?> returns = m.getReturnType();
        Object answer = Guard.free(() -> f.call(outs(args)));
        if (closed || returns == void.class) return nothing(returns);
        Object v = in(answer, returns);
        if (v == NO) throw new IllegalStateException("the program's function must give " + returns.getSimpleName() + " for " + m.getName());
        return given(v);
    }

    Object[] outs(Object[] args) {
        Object[] given = new Object[args.length];
        for (int i = 0; i < given.length; i++) given[i] = out(args[i]);
        return given;
    }

    /** What a program gives the game itself, and not to a call of its own: not what works beside the game's own rules, whoever holds it. */
    static Object given(Object v) {
        boolean shut = switch (v) {
            case Class<?> c -> !Reach.open(c);
            case Member m -> true;
            case MethodHandle h -> true;
            case ClassLoader l -> true;
            case Thread t -> true;
            case Packet<?> p -> true;
            case CustomPacketPayload p -> true;
            case Object[] all -> {
                for (int i = 0; i < Math.min(all.length, 1000); i++) if (!(all[i] instanceof Object[])) given(all[i]);
                yield false;
            }
            case Optional<?> o -> {
                o.ifPresent(Values::given);
                yield false;
            }
            // The program's own list, for the most part. One in another is not looked into.
            case List<?> l when !(l.isEmpty() || l.getFirst() instanceof Iterable<?>) -> {
                l.stream().limit(1000).forEach(Values::given);
                yield false;
            }
            case null, default -> false;
        };
        if (shut) throw new SecurityException("a program does not give the game a " + v.getClass().getSimpleName());
        return v;
    }

    /** Off the client thread: work for it. False when too much waits already. */
    boolean later(String what, Runnable work) {
        if (later.incrementAndGet() > MAX_LATER) {
            later.decrementAndGet();
            say(what + " is called on other threads more often than the program hears it: some calls are left out");
            return false;
        }
        host.later(() -> {
            later.decrementAndGet();
            if (closed) return;
            try {
                work.run();
            } catch (RuntimeException e) {
                host.end(String.valueOf(e.getMessage()));
            }
        });
        return true;
    }

    /** Once each. Any thread. */
    private void say(String line) {
        if (said.size() < 20 && said.add(line)) host.later(() -> {
            if (!closed) host.say(line);
        });
    }

    static Object nothing(Class<?> type) {
        return type == void.class || !type.isPrimitive() ? null : Array.get(Array.newInstance(type, 1), 0);
    }
}
