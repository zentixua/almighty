package ua.zentix.almighty.client.door;

import net.minecraft.util.ArrayListDeque;
import ua.zentix.almighty.client.program.BoxFunction;
import ua.zentix.almighty.client.program.BoxPart;

import java.io.File;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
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

    private final BooleanSupplier clientThread;
    private final Set<String> secrets = new HashSet<>();
    private final Map<Class<?>, Static> statics = new HashMap<>();
    private final Map<Object, Known> refs = new IdentityHashMap<>();
    private final ReferenceQueue<Ref> gone = new ReferenceQueue<>();
    private final Map<BoxFunction, Map<Class<?>, WeakReference<Object>>> stands = new WeakHashMap<>();
    private boolean closed;

    /** The one Ref of an object, as long as the program holds it. */
    private static final class Known extends WeakReference<Ref> {
        private final Object of;

        Known(Ref ref, ReferenceQueue<Ref> queue) {
            super(ref, queue);
            of = ref.of;
        }
    }

    Values(BooleanSupplier clientThread, Set<String> secrets) {
        this.clientThread = clientThread;
        for (String s : secrets) if (s.length() >= 8) this.secrets.add(s); // a development client has a token of one letter
    }

    void close() {
        closed = true;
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
        return !as.isInterface() || as.isSealed() || !Reach.open(as) || Addresses.raw(org.objectweb.asm.Type.getInternalName(as));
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
        Class<?> returns = m.getReturnType();
        // A program that has ended, and one the game asks from another of its threads, has nothing to say.
        if (closed || f == null || !clientThread.getAsBoolean()) return nothing(returns);
        Object[] given = new Object[args == null ? 0 : args.length];
        for (int i = 0; i < given.length; i++) given[i] = out(args[i]);
        Object answer = Guard.free(() -> f.call(given));
        if (closed || returns == void.class) return nothing(returns);
        Object v = in(answer, returns);
        if (v == NO) throw new IllegalStateException("the program's function must give " + returns.getSimpleName() + " for " + m.getName());
        return v;
    }

    private static Object nothing(Class<?> type) {
        return type == void.class || !type.isPrimitive() ? null : Array.get(Array.newInstance(type, 1), 0);
    }
}
