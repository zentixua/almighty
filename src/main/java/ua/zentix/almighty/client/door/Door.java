package ua.zentix.almighty.client.door;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import ua.zentix.almighty.client.program.BoxFunction;

import java.lang.ref.WeakReference;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The one door from a boxed program into the running game: any object, class, field, method, constructor and list of the
 * game and its mods, by name. What may be reached is worked out from the class itself ({@link Reach}); while an operation
 * runs, {@link Guard} holds the thread. What the program changed is put back when it ends.
 */
final class Door {
    /** "That name is a method's." No other answer is a map. */
    private static final Map<String, Object> METHOD = Map.of("method", true);
    private static final int MAX_LIST = 10_000;

    private final Values values;
    private final Values.Host host;
    private final Deque<Change> changes = new ArrayDeque<>();
    private final Set<Kept.Value> kept = new HashSet<>();
    private int sweepAt = 1000;

    Door(Values.Host host, Set<String> secrets) {
        this.values = new Values(host, secrets);
        this.host = host;
    }

    /** What the program asked for, or an exception whose text the program reads. */
    Object call(String op, List<Object> args) {
        if (!host.clientThread()) throw new IllegalStateException("the door opens on the client thread only");
        Guard.hold();
        Guard.calls++;
        try {
            if (!args.isEmpty() && args.getFirst() instanceof Values.Ref(Options options)) lists(options);
            return switch (op) {
                case "class" -> values.out(new Values.Static(find((String) args.getFirst())));
                case "new" -> create(args);
                case "call" -> {
                    Call c = method(args);
                    settings(c);
                    // A list, a buffer: the call may write into it.
                    if (c.on != null && c.on.getClass().getName().startsWith("java")) Hooks.wrote();
                    yield values.out(((Method) c.what).invoke(c.on, c.with));
                }
                // The answer as Java's own object, a boxed number too: for a parameter that does not say which type it wants.
                case "raw" -> {
                    Call c = method(args);
                    settings(c);
                    yield values.handle(((Method) c.what).invoke(c.on, c.with));
                }
                case "like" -> {
                    Object made = values.like(Values.thing(args.get(0)), args.get(1));
                    if (made == Values.NO) throw new IllegalArgumentException("takes " + Values.thing(args.get(0)).getClass().getName());
                    yield values.handle(made);
                }
                case "as" -> values.out(stand(Values.thing(args.get(0)), args.get(1)));
                case "get" -> get(Values.thing(args.get(0)), (String) args.get(1));
                case "read" -> read(Values.thing(args.get(0)), (List<?>) args.get(1));
                case "table" -> {
                    List<Object> rows = new ArrayList<>();
                    for (Object x : elements(Values.thing(args.get(0)))) add(rows, read(x, (List<?>) args.get(1)));
                    yield rows;
                }
                case "set" -> {
                    set(Values.thing(args.get(0)), (String) args.get(1), args.get(2));
                    yield null;
                }
                case "list" -> list(Values.thing(args.getFirst()));
                case "look" -> Reach.describe(classOf(Values.thing(args.getFirst())));
                case "options" -> options();
                case "keep" -> {
                    keep(args);
                    yield null;
                }
                case "hook" -> {
                    hook(args);
                    yield null;
                }
                case "extend" -> values.out(new Values.Static(extend(args)));
                case "atEnd" -> {
                    changes.push(new Later(method(args)));
                    yield null;
                }
                default -> throw new IllegalArgumentException("no such operation: " + op);
            };
        } catch (InvocationTargetException e) {
            throw refusal(e.getCause());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            throw refusal(e);
        } finally {
            Guard.calls--;
            Guard.release();
        }
    }

    /** The game's own words about what went wrong; they may quote a text the program is not to see. */
    private RuntimeException refusal(Throwable t) {
        String said = values.hide(t.getMessage());
        return new IllegalStateException(t instanceof ClassNotFoundException ? "no class " + said : t.getClass().getSimpleName() + ": " + said, t);
    }

    private static Class<?> find(String name) throws ClassNotFoundException {
        return Reach.check(Class.forName(name, false, Door.class.getClassLoader()));
    }

    /** A function of the program as an object of an interface, given by its class or by an array of its kind. */
    private Object stand(Object type, Object function) {
        Class<?> as = type instanceof Values.Static s ? s.of() : type.getClass().getComponentType();
        Object made = as == null ? Values.NO : values.in(function, as);
        if (made == Values.NO) throw new IllegalArgumentException("not an open interface with one method: " + (as == null ? type.getClass() : as).getName());
        return made;
    }

    private static Class<?> classOf(Object o) {
        return o instanceof Values.Static s ? s.of() : o.getClass();
    }

    // ---- fields and elements ----

    /** A field's value, an inner class, an element of an array; {@link #METHOD} when the name is a method's. */
    private Object get(Object o, String name) throws ReflectiveOperationException {
        boolean isStatic = o instanceof Values.Static, field = name.startsWith("#"); // #name: the field where a method has the same name
        Class<?> c = classOf(o);
        if (!isStatic && c.isArray()) return values.out(name.equals("length") ? (Object) Array.getLength(o) : Array.get(o, Integer.parseInt(name)));
        if (!field && !Reach.methods(c, isStatic, name).isEmpty() && !shows(Reach.field(c, isStatic, name))) return METHOD;
        if (!field && isStatic) for (Class<?> inner : c.getDeclaredClasses()) if (inner.getSimpleName().equals(name)) return values.out(new Values.Static(Reach.check(inner)));
        return values.out(field(c, isStatic, name).get(isStatic ? null : o));
    }

    /**
     * A field and a method of one name: is it the field that the class shows? Vec3 has a public x beside x(). A record hides its
     * field behind the method, and a flag its own behind isDown(): there a public one was only opened by some mod (access widener).
     */
    private static boolean shows(Field f) {
        return f != null && Modifier.isPublic(f.getModifiers()) && f.getType() != boolean.class && !f.getDeclaringClass().isRecord();
    }

    /**
     * Several values of an object in one go, each by a path of fields and calls without arguments ("getItem().getCount()"); an
     * empty one is the object itself. Null where the object has no such thing.
     */
    private List<Object> read(Object o, List<?> paths) {
        List<Object> row = new ArrayList<>();
        for (Object path : paths) {
            Object at = o;
            try {
                for (String step : ((String) path).split("\\.")) {
                    if (step.isEmpty() || at == null) break;
                    if (at instanceof Options options) lists(options);
                    if (at instanceof String s) at = values.hide(s); // else its letters would pass one by one
                    if (Reach.secret(at)) at = null;
                    if (at == null) break;
                    boolean isStatic = at instanceof Values.Static, call = step.endsWith("()");
                    Class<?> c = classOf(at);
                    if (call) {
                        String name = step.substring(0, step.length() - 2);
                        at = ((Method) pick(Reach.methods(c, isStatic, name), isStatic ? null : at, List.of(), name).what).invoke(isStatic ? null : at);
                    } else {
                        at = field(c, isStatic, step).get(isStatic ? null : at);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException e) {
                at = null;
            }
            row.add(values.out(at));
        }
        return row;
    }

    private static Field field(Class<?> c, boolean isStatic, String name) throws NoSuchFieldException {
        String plain = name.startsWith("#") ? name.substring(1) : name;
        Field f = Reach.field(c, isStatic, plain);
        if (f == null) throw new NoSuchFieldException(c.getName() + " has no " + plain + ", or it is closed" + (isStatic ? "" : "; look(object) lists what it has"));
        return f;
    }

    private void set(Object o, String name, Object to) throws ReflectiveOperationException {
        Hooks.wrote();
        Class<?> c = classOf(o);
        if (c.isArray()) {
            Reach.check(c);
            int i = Integer.parseInt(name);
            Object was = Array.get(o, i), now = fitting(name, to, c.getComponentType());
            Array.set(o, i, now);
            changed(new Element(new WeakReference<>(o), i, was, now));
            return;
        }
        boolean isStatic = o instanceof Values.Static;
        Field f = field(c, isStatic, name);
        Reach.checkWrite(f);
        Object at = isStatic ? null : o, was = f.get(at), now = fitting(name, to, f.getType());
        if (o instanceof OptionInstance<?> option && f.getName().equals("value")) {
            Method back = Reach.methods(OptionInstance.class, false, "set").getFirst();
            held(Kept.keep(kept, option, f, was, back));
            f.set(at, now);
            return;
        }
        if (o instanceof KeyMapping key) binding(key);
        f.set(at, now);
        if (now instanceof Screen) Guard.mark(now);
        if (o instanceof Screen) Guard.mark(o); // its text field, say, for one the program filled before
        if (o instanceof EditBox && f.getName().equals("value")) Guard.typed(o, now);
        // What the game writes into the player's settings file: there it must stay the player's own meanwhile.
        if (o instanceof Options || o instanceof KeyMapping) held(Kept.keep(kept, o, f, was, null));
        else changed(new Written(at == null ? null : new WeakReference<>(at), f, was, now));
    }

    /** The game's settings by their names in options.txt, in one go: [name, OptionInstance]. */
    private List<Object> options() throws ReflectiveOperationException {
        Options options = Minecraft.getInstance().options;
        lists(options);
        List<Object> all = new ArrayList<>();
        Method process = Reach.methods(Options.class, false, "processOptions").getFirst();
        Class<?> access = process.getParameterTypes()[0];
        process.invoke(options, Proxy.newProxyInstance(access.getClassLoader(), new Class<?>[]{access}, (self, m, a) -> {
            if (a.length > 1 && a[1] instanceof OptionInstance<?>) all.add(List.of(a[0], values.out(a[1])));
            return a.length > 1 ? a[1] : null;
        }));
        return all;
    }

    private Object fitting(String name, Object v, Class<?> as) {
        Object fitted = values.in(v, as);
        if (fitted == Values.NO) throw new IllegalArgumentException(name + " takes " + as.getName());
        return fitted;
    }

    /**
     * A setting is about to change: [object, how it is read, how it is written, the field that holds it or null]. The
     * value it has now is the player's own: it comes back when the last program that changed it ends ({@link Kept}).
     */
    private void keep(List<Object> args) throws ReflectiveOperationException {
        Object o = Values.thing(args.get(0));
        String read = (String) args.get(1), write = (String) args.get(2);
        Object own = ((Method) pick(Reach.methods(o.getClass(), false, read), o, List.of(), read).what).invoke(o);
        Method back = Reach.methods(o.getClass(), false, write).stream().filter(m -> m.getParameterCount() == 1 && Reach.open(m)).findFirst()
                .orElseThrow(() -> new NoSuchMethodException(write));
        held(Kept.keep(kept, o, args.get(3) == null ? null : field(o.getClass(), false, (String) args.get(3)), own, back));
    }

    /** A call that changes one of the player's settings, whichever way the program came to it. */
    private void settings(Call c) throws ReflectiveOperationException {
        if (c.on instanceof OptionInstance<?> option && c.what.getName().equals("set")) {
            held(Kept.keep(kept, option, field(OptionInstance.class, false, "value"), option.get(), (Method) c.what));
        } else if (c.on instanceof KeyMapping key && c.what.getName().startsWith("setKey")) {
            binding(key);
        }
    }

    /** All of a key's binding (NeoForge has its modifier beside it): the game writes both into the player's file. */
    private void binding(KeyMapping key) throws ReflectiveOperationException {
        for (Field f : KeyMapping.class.getDeclaredFields()) {
            if (f.getName().matches("key|keyModifier") && f.trySetAccessible()) held(Kept.keep(kept, key, f, f.get(key), null));
        }
    }

    private boolean listsKept;

    /** The lists and sets among the settings (packs, say) change in themselves: the player's own are copied before a program sees them. */
    private void lists(Options options) throws ReflectiveOperationException {
        if (listsKept) return;
        listsKept = true;
        for (Field f : Options.class.getDeclaredFields()) {
            if (!Collection.class.isAssignableFrom(f.getType()) || Modifier.isStatic(f.getModifiers()) || !f.trySetAccessible()) continue;
            Object own = switch (f.get(options)) {
                case EnumSet<?> s -> s.clone();
                case List<?> l -> new ArrayList<>(l);
                case Set<?> s -> new HashSet<>(s);
                case null, default -> null;
            };
            if (own != null) held(Kept.keep(kept, options, f, own, null));
        }
    }

    private void held(Kept.Value setting) {
        if (setting != null) changes.push(new Held(setting));
    }

    private List<Object> list(Object o) {
        List<Object> all = new ArrayList<>();
        if (o instanceof Map<?, ?> m) {
            checkIterable(m, Map.class);
            for (var e : m.entrySet()) add(all, Arrays.asList(values.out(e.getKey()), values.out(e.getValue())));
            return all;
        }
        for (Object x : elements(o)) add(all, values.out(x));
        return all;
    }

    private static Iterable<?> elements(Object o) {
        if (o.getClass().isArray()) {
            if (Array.getLength(o) > MAX_LIST) throw new IllegalArgumentException("more than " + MAX_LIST + " elements: take them by number");
            List<Object> all = new ArrayList<>();
            for (int i = 0; i < Array.getLength(o); i++) all.add(Array.get(o, i));
            return all;
        }
        if (!(o instanceof Iterable<?> each)) throw new IllegalArgumentException(o.getClass().getName() + " is no list");
        checkIterable(each, Iterable.class);
        return each;
    }

    private static void add(List<Object> all, Object x) {
        if (all.size() >= MAX_LIST) throw new IllegalArgumentException("more than " + MAX_LIST + " elements: walk its iterator(), or filter its stream() first");
        all.add(x);
    }

    /** Walking a list runs its own code: a file system's paths are an Iterable too. */
    private static void checkIterable(Object o, Class<?> as) {
        if (!Reach.open(o.getClass()) && Reach.methods(o.getClass(), false, as == Map.class ? "entrySet" : "iterator").isEmpty()) Reach.check(o.getClass());
    }

    // ---- calls ----

    private record Call(Object on, Executable what, Object[] with) {}

    private Object create(List<Object> args) throws ReflectiveOperationException {
        if (!(Values.thing(args.get(0)) instanceof Values.Static s)) throw new IllegalArgumentException("new needs a class: game('...')");
        Reach.check(s.of());
        Constructor<?>[] all = s.of().getDeclaredConstructors();
        AccessibleObject.setAccessible(all, true);
        Call c = pick(List.of(all), null, (List<?>) args.get(1), "new " + s.of().getSimpleName());
        return values.out(((Constructor<?>) c.what).newInstance(c.with));
    }

    private Call method(List<Object> args) throws NoSuchMethodException {
        Object o = Values.thing(args.get(0));
        boolean isStatic = o instanceof Values.Static;
        String name = (String) args.get(1);
        return pick(Reach.methods(classOf(o), isStatic, name), isStatic ? null : o, (List<?>) args.get(2), classOf(o).getSimpleName() + "." + name);
    }

    /** Of the methods with one name, the one the values fit best. */
    private Call pick(List<? extends Executable> from, Object on, List<?> args, String name) throws NoSuchMethodException {
        Executable best = null, shut = null;
        Object[] with = null;
        int top = -1;
        for (Executable e : from) {
            for (boolean spread : new boolean[]{false, true}) {
                Object[] fitted = new Object[e.getParameterCount()];
                int score = fit(e, spread, args, fitted);
                if (score <= top) continue;
                if (!Reach.open(e)) {
                    shut = e;
                    continue;
                }
                top = score;
                best = e;
                with = fitted;
            }
        }
        // A future runs what it is given on a thread of its own: held there too, whosever function it is.
        if (best != null && best.getDeclaringClass().getName().startsWith("java.util.concurrent.Comp")) {
            Class<?>[] types = best.getParameterTypes();
            for (int i = 0; i < with.length; i++) if (types[i].isInterface() && !types[i].getName().startsWith("java.util.concurrent.")) with[i] = Guard.task(with[i], types[i]);
        }
        if (best != null) return new Call(on, best, with);
        if (shut != null) throw new SecurityException(name + " is closed: it leads out of the game or takes an address in memory");
        List<String> had = from.stream().limit(8).map(Object::toString).toList();
        throw new NoSuchMethodException(had.isEmpty() ? name + " is no method there, or it is closed" : name + " takes other values than these " + args.size() + "; there are " + had);
    }

    /** Fills the parameters with the program's values; -1 when they do not fit. {@code spread}: the last ones are one array (Java's "..."). */
    private int fit(Executable e, boolean spread, List<?> args, Object[] fitted) {
        Class<?>[] types = e.getParameterTypes();
        if (spread ? !e.isVarArgs() || args.size() < types.length - 1 : args.size() != types.length) return -1;
        int score = spread ? 0 : 1, single = spread ? types.length - 1 : types.length;
        for (int i = 0; i < types.length; i++) {
            Object v = i < single ? args.get(i) : args.subList(single, args.size());
            fitted[i] = values.in(v, types[i]);
            if (fitted[i] == Values.NO) return -1;
            score += Values.fit(v, types[i], fitted[i]);
        }
        return score;
    }

    // ---- in the game's own methods ----

    private Class<?> extend(List<Object> args) throws ReflectiveOperationException {
        if (!(Values.thing(args.get(0)) instanceof Values.Static s) || !(args.get(1) instanceof Map<?, ?> named)) {
            throw new IllegalArgumentException("game.extend(class, {method(self, ...args) { ... }})");
        }
        return Extended.make(s.of(), named, (f, m, self, with, parents) -> {
            Object[] all = new Object[with.length + 1];
            all[0] = self;
            System.arraycopy(with, 0, all, 1, with.length);
            // The class made is hidden, and no stack shows its method.
            return values.ask(f, m, all, 0, () -> parents == null ? Values.nothing(m.getReturnType()) : parents.invoke());
        });
    }

    /** [a class, or an object for its calls alone; the method; what comes before it; what after]: see game.js. */
    private void hook(List<Object> args) throws ReflectiveOperationException {
        Object o = Values.thing(args.get(0));
        Method m = hooked(classOf(o), (String) args.get(1));
        Object before = args.get(2), after = args.get(3);
        for (Object x : Arrays.asList(before, after)) {
            if (x != null && !(x instanceof BoxFunction) && !(x instanceof Map<?, ?> r && r.containsKey("result"))) throw new IllegalArgumentException("before and after are functions, or {result: value}");
        }
        if (before == null && after == null) throw new IllegalArgumentException("a function before the method, after it or both");
        Hooked h = new Hooked(m, o instanceof Values.Static ? null : o, before, after);
        Hooks.stand(m, h);
        changes.push(h);
    }

    /** The one method of that name, or name(Types), where a call of it on such an object arrives. */
    private static Method hooked(Class<?> in, String name) throws NoSuchMethodException {
        String asked = name.replace(" ", "");
        boolean typed = asked.indexOf('(') >= 0;
        for (Class<?> c : Reach.family(in)) {
            if (!Reach.open(c)) continue;
            List<Method> found = new ArrayList<>();
            for (Method m : c.getDeclaredMethods()) {
                if (!m.isBridge() && asked.equals(typed ? m.getName() + Reach.parameters(m).replace(" ", "") : m.getName())) found.add(m);
            }
            if (found.isEmpty()) continue;
            if (found.size() > 1) throw new IllegalArgumentException("say which " + name + ": " + String.join(", ", found.stream().map(m -> m.getName() + Reach.parameters(m)).toList()));
            Method m = found.getFirst();
            if (Modifier.isAbstract(m.getModifiers())) {
                if (c == in) throw new IllegalArgumentException(name + " has no code in " + c.getName() + ": hook it in a class that has it");
                continue;
            }
            if (!Reach.open(m) || !Hooks.open(m) || Addresses.feeds(m)) throw new SecurityException(name + " of " + c.getName() + " takes no hook: it leads out of the game, speaks for the player, works on raw memory, or is too long. Hook what calls it");
            return m;
        }
        throw new NoSuchMethodException(in.getName() + " has no " + name + " of its own to hook; game.look(class) lists them");
    }

    /** A program in one method. */
    private final class Hooked implements Hooks.Stand, Change {
        private final Method method;
        private final Object only, before, after;

        Hooked(Method method, Object only, Object before, Object after) {
            this.method = method;
            this.only = only;
            this.before = before;
            this.after = after;
        }

        @Override
        public boolean hears(Object self) {
            return only == null || only == self;
        }

        @Override
        public Object before(Object self, Object[] args) {
            Object answer = ask(before, self, args, null);
            if (!(answer instanceof List<?> l)) return answer;
            Class<?>[] types = method.getParameterTypes();
            if (l.size() != types.length) return wrong(method.getName() + " takes " + types.length + " arguments, not " + l.size());
            Object[] now = new Object[types.length];
            boolean same = true;
            for (int i = 0; i < now.length; i++) {
                now[i] = l.get(i) instanceof Values.Ref r && r.of() == args[i] ? args[i] : value(l.get(i), types[i], "argument " + i);
                if (now[i] == Values.NO) return null;
                same &= now[i] == args[i] || Objects.equals(now[i], args[i]) && types[i].isPrimitive();
            }
            return same ? null : now;
        }

        @Override
        public Hooks.Result after(Object self, Object[] args, Object result) {
            return ask(after, self, args, new Object[]{result}) instanceof Hooks.Result r ? r : null;
        }

        /** Null, a {@link Hooks.Result} or the program's list. */
        private Object ask(Object what, Object self, Object[] args, Object[] result) {
            if (what == null) return null;
            Object answer = what;
            if (what instanceof BoxFunction f) {
                List<Object> all = new ArrayList<>();
                if (result != null) all.add(values.out(result[0]));
                all.add(values.out(self));
                all.addAll(Arrays.asList(values.outs(args)));
                answer = Guard.free(() -> f.call(all.toArray()));
            }
            if (answer instanceof List<?> && result == null) return answer;
            if (answer == null) return null;
            if (!(answer instanceof Map<?, ?> m) || !m.containsKey("result")) return wrong("a hook answers nothing" + (result == null ? ", a list of arguments" : "") + " or {result: value}");
            Class<?> returns = method.getReturnType();
            if (returns == void.class) return new Hooks.Result(null);
            if (returns == long.class && Addresses.holds(org.objectweb.asm.Type.getInternalName(method.getDeclaringClass()))) return wrong("the result may be an address in memory");
            if (result != null && m.get("result") instanceof Values.Ref r && r.of() == result[0]) return null; // as it was
            Object v = value(m.get("result"), returns, "result");
            return v == Values.NO ? null : new Hooks.Result(v);
        }

        private Object value(Object v, Class<?> as, String what) {
            try {
                Object fitted = values.in(v, as);
                if (fitted != Values.NO) return Values.given(fitted);
                wrong("the " + what + " of " + method.getName() + " is " + as.getName());
            } catch (RuntimeException e) {
                wrong("the " + what + " of " + method.getName() + ": " + e.getMessage());
            }
            return Values.NO;
        }

        private Object wrong(String why) {
            failed(why);
            return null;
        }

        @Override
        public void told(Object self, Object[] args) {
            if (!(before instanceof BoxFunction) && !(after instanceof BoxFunction)) return;
            values.later(method.getName(), () -> {
                if (before instanceof BoxFunction) ask(before, self, args, null);
                if (after instanceof BoxFunction) ask(after, self, args, new Object[1]);
            });
        }

        @Override
        public void cost(long nanos) {
            host.cost(nanos);
        }

        @Override
        public void failed(String why) {
            host.end(why);
        }

        @Override
        public void undo() throws ReflectiveOperationException {
            Hooks.leave(method, this);
        }
    }

    // ---- putting back ----

    /** One thing to put back at the end. */
    private sealed interface Change {
        void undo() throws ReflectiveOperationException;

        /** Is there nothing left to put it back into? */
        default boolean gone() {
            return false;
        }
    }

    /** A field the program wrote. What the game itself wrote there since is no longer the program's, and stays. */
    private record Written(WeakReference<Object> at, Field field, Object was, Object now) implements Change {
        @Override
        public void undo() throws IllegalAccessException {
            Object o = at == null ? null : at.get();
            if (at != null && o == null) return;
            if (same(field.get(o), now)) field.set(o, was);
        }

        @Override
        public boolean gone() {
            return at != null && at.get() == null;
        }
    }

    private record Element(WeakReference<Object> array, int at, Object was, Object now) implements Change {
        @Override
        public void undo() {
            Object a = array.get();
            if (a != null && same(Array.get(a, at), now)) Array.set(a, at, was);
        }

        @Override
        public boolean gone() {
            return array.get() == null;
        }
    }

    private record Held(Kept.Value setting) implements Change {
        @Override
        public void undo() throws ReflectiveOperationException {
            Kept.release(setting);
        }
    }

    /** A call the program left for its end. */
    private record Later(Call call) implements Change {
        @Override
        public void undo() throws ReflectiveOperationException {
            ((Method) call.what).invoke(call.on, call.with);
        }
    }

    private static boolean same(Object a, Object b) {
        return a == b || a != null && b != null && a.getClass().getName().startsWith("java.lang.") && Objects.equals(a, b);
    }

    private void changed(Change c) {
        changes.push(c);
        // A program that writes every frame does not pile up: of one place only the first value matters.
        if (changes.size() < sweepAt) return;
        List<Change> left = new ArrayList<>();
        for (Change x : changes) if (!x.gone()) merge(left, x);
        changes.clear();
        changes.addAll(left);
        sweepAt = Math.max(1000, left.size() * 2);
    }

    /** From new to old: a later and an earlier write of one place become one. */
    private static void merge(List<Change> newer, Change older) {
        for (int i = newer.size() - 1; i >= 0; i--) {
            if (newer.get(i) instanceof Written n && older instanceof Written o && n.field.equals(o.field) && place(n.at) == place(o.at)) {
                newer.set(i, new Written(n.at, n.field, o.was, n.now));
                return;
            }
            if (newer.get(i) instanceof Element n && older instanceof Element o && n.at == o.at && place(n.array) == place(o.array)) {
                newer.set(i, new Element(n.array, n.at, o.was, n.now));
                return;
            }
        }
        newer.add(older);
    }

    private static Object place(WeakReference<Object> r) {
        return r == null ? null : r.get();
    }

    /** Puts everything back, the last change first. One that fails does not stop the others. */
    void close() {
        Guard.hold();
        try {
            for (Change c : changes) {
                try {
                    c.undo();
                } catch (InvocationTargetException e) {
                    GamePart.LOG.warn("A program's change was not put back: {}", String.valueOf(e.getCause()));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    GamePart.LOG.warn("A program's change was not put back: {}", e.toString());
                }
            }
        } finally {
            Guard.release();
            changes.clear();
            values.close();
        }
    }
}
