package ua.zentix.almighty.client.door;

import org.objectweb.asm.Type;
import ua.zentix.almighty.client.program.BoxFunction;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** One program in one method of the game: {@code game.hook}. */
final class Hooked implements Hooks.Stand {
    private final Values values;
    private final Values.Host host;
    private final Method method;
    private final Object only, before, after;

    Hooked(Values values, Values.Host host, Method method, Object only, Object before, Object after) {
        this.values = values;
        this.host = host;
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
        if (returns == long.class && Addresses.holds(Type.getInternalName(method.getDeclaringClass()))) return wrong("the result may be an address in memory");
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
        host.end(why);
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
    public long waited() {
        return host.waited();
    }

    @Override
    public void cost(long nanos) {
        host.cost(nanos);
    }

    @Override
    public Given.Program program() {
        return values.program;
    }

    Method method() {
        return method;
    }

    /** The one method of that name, or name(Types), where a call of it on such an object arrives. */
    static Method method(Class<?> in, String name) throws NoSuchMethodException {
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
            if (Reach.answers(m) && Rewriter.hands(m)) throw new IllegalArgumentException(name + " of " + c.getName() + " only hands out a field: write the field, or hook what calls it");
            if (!Reach.answers(m) || !Hooks.open(m)) throw new SecurityException(name + " of " + c.getName() + " takes no hook: it leads out of the game, speaks for the player, works on raw memory, or is too long. Hook what calls it");
            return m;
        }
        throw new NoSuchMethodException(in.getName() + " has no " + name + " of its own to hook; game.look(class) lists them");
    }
}
