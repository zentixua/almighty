package ua.zentix.almighty.client.door;

import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/**
 * Values on their way through the door. Numbers, texts, truth values and lists go as they are; an object of the game
 * stays here and the program holds {@code {h: number}} for it; a function of the program comes as {@code {f: number}}
 * and an object of functions as {@code {i: {name: number}}}, and stands in for any interface of the game's.
 */
final class Values {
    /** Runs a function of the program and gives back what it returned. */
    @FunctionalInterface
    interface Program {
        Object call(int function, List<Object> args);
    }

    /** A class itself, as {@code game('...')} gives it: its static side. */
    record Static(Class<?> of) {}

    /** "This value does not fit there." */
    static final Object NO = new Object();
    private static final int MAX_HANDLES = 200_000, MAX_TEXT = 200_000;
    private static final long SAFE = 1L << 53;

    /**
     * A text that is a file's place, or a scheme that opens one: left in the game's memory, it could be used later when
     * the program is gone. The game needs none from a program, which names its things by ids.
     */
    private static final Pattern PLACE = Pattern.compile("(?i)(^|[/\\\\])\\.\\.([/\\\\]|$)|^~?/[^/\\s]+/|^[a-z]:[/\\\\]|^\\\\\\\\|^(file|jar|ftp|smb):");
    /** The shape of a sign-in token, for those of other mods. */
    private static final Pattern TOKEN = Pattern.compile("eyJ[\\w-]{10,}\\.[\\w-]{4,}(\\.[\\w-]*){0,3}");
    private static final String HIDDEN = "(hidden)";

    private final Map<Integer, Object> things = new HashMap<>();
    private final IdentityHashMap<Object, Integer> ids = new IdentityHashMap<>();
    private final Map<Stand, WeakReference<Object>> functions = new HashMap<>();
    private Program program;
    private final BooleanSupplier clientThread;
    private final Set<String> secrets;
    private int last;
    private boolean closed;

    Values(Program program, BooleanSupplier clientThread, Set<String> secrets) {
        this.program = program;
        this.clientThread = clientThread;
        this.secrets = new HashSet<>(secrets);
        this.secrets.removeIf(s -> s.length() < 8); // a development client's empty or one-letter token
    }

    void close() {
        closed = true;
        things.clear();
        ids.clear();
        functions.clear();
        program = null; // the game may keep a listener for good; the box behind it goes
    }

    /** Which of these functions of the program does nothing in the game hold any more? */
    List<Object> forgotten(List<?> asked) {
        functions.values().removeIf(r -> r.get() == null);
        Set<Integer> known = new HashSet<>();
        for (Stand s : functions.keySet()) {
            if (s.by instanceof Number n) known.add(n.intValue());
            else for (Object n : ((Map<?, ?>) s.by).values()) known.add(((Number) n).intValue());
        }
        List<Object> gone = new ArrayList<>();
        for (Object f : asked) if (!known.contains(((Number) f).intValue())) gone.add(f);
        return gone;
    }

    /** The program let go of these handles. */
    void free(Collection<?> handles) {
        for (Object h : handles) {
            Object o = things.remove(((Number) h).intValue());
            if (o != null) ids.remove(o);
        }
    }

    Object thing(Object handle) {
        Object o = things.get(((Number) handle).intValue());
        if (o == null) throw new IllegalArgumentException("no such object any more");
        return o;
    }

    // ---- to the program ----

    Object out(Object o) {
        switch (o) {
            case null -> {
                return null;
            }
            case Boolean b -> {
                return b;
            }
            case Character c -> {
                return c.toString();
            }
            case String s -> {
                return hide(s);
            }
            case Long l when l >= SAFE || l <= -SAFE -> {
                return Map.of("l", l.toString());
            }
            case Double d when !Double.isFinite(d) -> {
                return Map.of("d", d.toString());
            }
            case Float f -> {
                // By its own shortest text: 0.1f is 0.1 for the program too.
                return Float.isFinite(f) ? (Object) Double.valueOf(f.toString()) : Map.of("d", f.toString());
            }
            case Number n when n.getClass().getName().startsWith("java.lang.") -> {
                return n;
            }
            default -> { }
        }
        return handle(o);
    }

    /** The object itself stays here, whatever it is. */
    Object handle(Object o) {
        if (o == null) return null;
        Object key = o instanceof Class<?> c ? statics.computeIfAbsent(c, Static::new) : o instanceof Static s ? statics.computeIfAbsent(s.of, k -> s) : o;
        Integer id = ids.get(key);
        if (id == null) {
            if (things.size() >= MAX_HANDLES) throw new IllegalStateException("the program holds " + MAX_HANDLES + " objects: it must let go of some");
            things.put(id = ++last, key);
            ids.put(key, id);
        }
        return Map.of("h", id, "c", key instanceof Static s ? "class " + s.of.getName() : o.getClass().getName());
    }

    private final Map<Class<?>, Static> statics = new HashMap<>();

    /** The account's token never leaves, whatever text it stands in. */
    private String hide(String s) {
        for (String secret : secrets) if (s.contains(secret)) return HIDDEN;
        String shown = s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) : s;
        return shown.contains("eyJ") ? TOKEN.matcher(shown).replaceAll(HIDDEN) : shown;
    }

    // ---- from the program ----

    /** The program's value as this type, or {@link #NO}. */
    Object in(Object v, Class<?> as) {
        return switch (v) {
            case null -> as.isPrimitive() ? NO : null;
            case Boolean b -> as == boolean.class || as.isAssignableFrom(Boolean.class) ? b : NO;
            case Number n -> number(n, as);
            case String s -> text(s, as);
            case List<?> l -> list(l, as);
            case Map<?, ?> m -> object(m, as);
            default -> NO;
        };
    }

    private Object object(Map<?, ?> m, Class<?> as) {
        if (m.get("h") instanceof Number handle) {
            Object o = thing(handle);
            if (o instanceof Static s) return as == Class.class || as == Object.class ? s.of : NO;
            if (as.isPrimitive()) return NO;
            return as.isInstance(o) ? o : NO;
        }
        if (m.get("l") instanceof String l) return whole(l, as);
        if (m.get("d") instanceof String d) return number(Double.valueOf(d), as);
        if (m.get("f") instanceof Number f) return function(as, f);
        if (m.get("i") instanceof Map<?, ?> named) return function(as, named);
        if (m.get("o") instanceof Map<?, ?> plain && as.isAssignableFrom(LinkedHashMap.class)) {
            Map<Object, Object> r = new LinkedHashMap<>();
            for (var e : plain.entrySet()) r.put(text((String) e.getKey(), Object.class), in(e.getValue(), Object.class));
            return r;
        }
        return NO;
    }

    private static Object whole(String l, Class<?> as) {
        try {
            return as == long.class || as.isAssignableFrom(Long.class) ? (Object) Long.valueOf(l) : NO;
        } catch (NumberFormatException e) {
            return NO;
        }
    }

    private Object list(List<?> l, Class<?> as) {
        if (as.isArray()) {
            Object r = Array.newInstance(as.getComponentType(), l.size());
            for (int i = 0; i < l.size(); i++) {
                Object v = in(l.get(i), as.getComponentType());
                if (v == NO) return NO;
                Array.set(r, i, v);
            }
            return r;
        }
        Collection<Object> r = as.isAssignableFrom(ArrayList.class) ? new ArrayList<>() : as == Set.class ? new HashSet<>() : null;
        if (r == null) return NO;
        for (Object x : l) {
            Object v = in(x, Object.class);
            if (v == NO) return NO;
            r.add(v);
        }
        return r;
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

    private static Object number(Number n, Class<?> as) {
        double d = n.doubleValue();
        boolean isWhole = d == Math.rint(d) && Math.abs(d) < SAFE;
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

    /** How well a value fits a parameter, to choose between methods of one name; {@code fitted} is what {@link #in} made of it. */
    static int fit(Object v, Class<?> as, Object fitted) {
        if (fitted == null) return 1;
        if (v instanceof Number n) {
            boolean isWhole = n.doubleValue() == Math.rint(n.doubleValue());
            return as == int.class ? 6 : as == double.class ? 5 : as == float.class ? 4 : as == long.class ? isWhole ? 3 : 0 : as.isPrimitive() ? 2 : 1;
        }
        return as == fitted.getClass() ? 6 : as == Object.class ? 1 : as.isInterface() ? 3 : 4;
    }

    // ---- functions of the program ----

    private record Stand(Class<?> as, Object by) {}

    /** One and the same object for the same function and interface: what was added to a list by it is found by it again. */
    private Object function(Class<?> as, Object by) {
        if (!as.isInterface() || !Reach.open(as) || as == Object.class) return NO;
        Set<String> names = new HashSet<>();
        for (Method m : as.getMethods()) if (Modifier.isAbstract(m.getModifiers())) names.add(m.getName());
        if (by instanceof Number && names.size() > 1) names.removeIf(n -> n.matches("equals|hashCode|toString"));
        if (by instanceof Number && names.size() != 1) return NO; // it would not know which it is: an object of functions says
        Stand key = new Stand(as, by instanceof Number n ? n.intValue() : by);
        WeakReference<Object> known = functions.get(key);
        Object made = known == null ? null : known.get();
        if (made != null) return made;
        ClassLoader loader = as.getClassLoader() == null ? Values.class.getClassLoader() : as.getClassLoader();
        made = Proxy.newProxyInstance(loader, new Class<?>[]{as}, (self, m, args) -> called(self, m, args, by));
        functions.put(key, new WeakReference<>(made));
        return made;
    }

    private Object called(Object self, Method m, Object[] args, Object by) throws Throwable {
        if (m.getDeclaringClass() == Object.class) {
            return switch (m.getName()) {
                case "equals" -> self == args[0];
                case "hashCode" -> System.identityHashCode(self);
                default -> "a program's function";
            };
        }
        Object function = by instanceof Map<?, ?> named ? named.get(m.getName()) : m.isDefault() ? null : by;
        if (function == null && m.isDefault()) return InvocationHandler.invokeDefault(self, m, args);
        Class<?> returns = m.getReturnType();
        // A program that has ended, and one the game asks from another of its threads, has nothing to say.
        if (closed || function == null || !clientThread.getAsBoolean()) return nothing(returns);
        List<Object> to = new ArrayList<>();
        for (Object a : args == null ? new Object[0] : args) to.add(out(a));
        Object answer = Guard.free(() -> program.call(((Number) function).intValue(), to));
        if (closed || returns == void.class) return nothing(returns);
        Object v = in(answer, returns);
        if (v == NO) throw new IllegalStateException("the program's function must give " + returns.getSimpleName() + " for " + m.getName() + Arrays.toString(m.getParameterTypes()));
        return v;
    }

    private static Object nothing(Class<?> type) {
        return type == void.class || !type.isPrimitive() ? null : Array.get(Array.newInstance(type, 1), 0);
    }
}
