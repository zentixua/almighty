package ua.zentix.almighty.flow;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Condition;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A program of steps, run over ticks by {@link Run}: the one way to say "in order, if, again until, wait", for whatever does
 * the single steps ({@code L}: a rule's actions, a bot's moves). A step is
 * <ul>
 * <li>{@code {"if": condition, "then": [steps], "else": [steps]}} ({@code else} may be left out);</li>
 * <li>{@code {"repeat": [steps], "until": condition, "times": n}}: the steps, then {@code until} is asked; at least one of the
 * two;</li>
 * <li>{@code {"wait": ticks}}, or {@code {"wait": ticks, "until": condition}}: on as soon as it holds, and after that many
 * ticks anyway;</li>
 * <li>anything else: a leaf, read by {@link Leaves}. {@code "as": name} beside it keeps its result as the field
 * {@code name} for the conditions and texts after it.</li>
 * </ul>
 * Conditions are {@link Condition}s on the fields {@link Run.Host#fields} gives, the kept results among them. Parsed once, never
 * changed; no world access.
 */
public final class Flow<L> {
    /** Steps in all, and how deep they nest: read and walked on the server thread, by recursion. */
    public static final int MAX_STEPS = 64;
    static final int MAX_DEPTH = 8;
    /** Ticks of one wait: an hour. Longer is a time of its own ({@code clock:}), which a restart does not lose. */
    public static final int MAX_WAIT = 72_000;
    public static final int MAX_TIMES = 1_000_000;

    /** Reads a step that is none of the program's own. {@code at}: what a refusal calls it ({@code then.2}). */
    @FunctionalInterface
    public interface Leaves<L> {
        L parse(JsonElement step, String at) throws RpcException;

        /** The condition of an {@code if} that is asked of something other than the fields ({@link Run.Host#ask}); null: it is a {@link Condition}. */
        default L question(JsonElement condition, String at) throws RpcException {
            return null;
        }
    }

    /** One step. */
    public sealed interface Step<L> {}

    /** A leaf; {@code as}: the name its result is kept under, or null. */
    public record Do<L>(L leaf, String as) implements Step<L> {}

    /** {@code question}: what is asked in place of {@code when}, or null. */
    public record If<L>(Condition when, L question, List<Step<L>> then, List<Step<L>> otherwise) implements Step<L> {}

    /** {@code until} null: {@code times} rounds; {@code times} 0: no bound of its own. */
    public record Repeat<L>(List<Step<L>> steps, Condition until, int times) implements Step<L> {}

    /** {@code until} null: just the time. */
    public record Wait<L>(int ticks, Condition until) implements Step<L> {}

    private final List<Step<L>> steps;

    private Flow(List<Step<L>> steps) {
        this.steps = steps;
    }

    public List<Step<L>> steps() {
        return steps;
    }

    /** {@code given}: a list of steps, or one alone. */
    public static <L> Flow<L> parse(JsonElement given, String at, Leaves<L> leaves) throws RpcException {
        return parse(given, at, leaves, MAX_STEPS, "");
    }

    /** {@code most}: how many steps in all, where its host bounds what a tick of them may cost; {@code beyond}: how to have more done, said where they are refused. */
    public static <L> Flow<L> parse(JsonElement given, String at, Leaves<L> leaves, int most, String beyond) throws RpcException {
        return new Flow<>(new Parser<>(leaves, most, beyond).list(given, at, 0));
    }

    private static final class Parser<L> {
        private final Leaves<L> leaves;
        private final int most;
        private final String beyond;
        private int left;

        Parser(Leaves<L> leaves, int most, String beyond) {
            this.leaves = leaves;
            this.most = left = most;
            this.beyond = beyond;
        }

        List<Step<L>> list(JsonElement given, String at, int depth) throws RpcException {
            if (depth > MAX_DEPTH) throw RpcException.badRequest(at + ": if and repeat nest at most " + MAX_DEPTH + " deep");
            JsonArray list;
            if (given instanceof JsonArray a) {
                list = a;
            } else {
                list = new JsonArray();
                if (given != null && !given.isJsonNull()) list.add(given);
            }
            if (list.isEmpty()) throw RpcException.badRequest(at + ": a list of steps");
            List<Step<L>> out = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) out.add(step(list.get(i), at + "." + i, depth));
            return List.copyOf(out);
        }

        private Step<L> step(JsonElement e, String at, int depth) throws RpcException {
            if (--left < 0) throw RpcException.badRequest(at + ": more than " + most + " steps" + beyond);
            if (!(e instanceof JsonObject o)) return new Do<>(leaves.parse(e, at), null);
            if (o.has("if")) {
                only(o, at, "if", "then", "else");
                L question = leaves.question(o.get("if"), at + ".if");
                Condition when = question != null ? Condition.ALWAYS : condition(o, "if", at);
                return new If<>(when, question, list(o.get("then"), at + ".then", depth + 1), o.has("else") ? list(o.get("else"), at + ".else", depth + 1) : List.of());
            }
            if (o.has("repeat")) {
                only(o, at, "repeat", "until", "times");
                if (!o.has("until") && !o.has("times")) throw RpcException.badRequest(at + ": repeat needs until (a condition, asked after each round), times, or both");
                return new Repeat<>(list(o.get("repeat"), at + ".repeat", depth + 1), o.has("until") ? condition(o, "until", at) : null,
                        o.has("times") ? whole(o, "times", at, 1, MAX_TIMES) : 0);
            }
            if (o.has("wait")) {
                only(o, at, "wait", "until");
                return new Wait<>(whole(o, "wait", at, 0, MAX_WAIT), o.has("until") ? condition(o, "until", at) : null);
            }
            if (!o.has("as")) return new Do<>(leaves.parse(o, at), null);
            JsonObject leaf = new JsonObject();
            for (var x : o.entrySet()) if (!x.getKey().equals("as")) leaf.add(x.getKey(), x.getValue());
            if (!(o.get("as") instanceof JsonPrimitive p) || !p.isString() || !p.getAsString().matches("[A-Za-z_][A-Za-z0-9_]{0,31}")) {
                throw RpcException.badRequest(at + ".as: a name of letters, digits and _, under which later steps find the result");
            }
            return new Do<>(leaves.parse(leaf, at), p.getAsString());
        }

        private Condition condition(JsonObject o, String key, String at) throws RpcException {
            if (!key.equals("if") && leaves.question(o.get(key), at + "." + key) != null) throw RpcException.badRequest(at + "." + key + ": only an if asks that; until is a condition on fields");
            Condition c = Condition.parse(o.get(key), at + "." + key);
            if (c.isEmpty()) throw RpcException.badRequest(at + "." + key + ": a condition on a field, such as {\"entity.name\": \"Steve\"}");
            return c;
        }

        private static int whole(JsonObject o, String key, String at, int min, int max) throws RpcException {
            if (o.get(key) instanceof JsonPrimitive p && p.isNumber()) {
                double d = p.getAsDouble();
                if (d >= min && d <= max && d == Math.rint(d)) return (int) d;
            }
            throw RpcException.badRequest(at + "." + key + ": a whole number from " + min + " to " + max + (key.equals("wait") ? " (ticks)" : ""));
        }

        private static void only(JsonObject o, String at, String... keys) throws RpcException {
            for (String k : o.keySet()) if (!List.of(keys).contains(k)) throw RpcException.badRequest(at + ": " + k + " does not go with " + keys[0]);
        }
    }

    /** Every step, those inside others after the one that holds them, in the order they are written. */
    public void each(Consumer<Step<L>> to) {
        each(steps, to);
    }

    /** The same of some of its steps. */
    public static <L> void each(List<Step<L>> steps, Consumer<Step<L>> to) {
        for (Step<L> s : steps) {
            to.accept(s);
            switch (s) {
                case If<L> i -> {
                    each(i.then(), to);
                    each(i.otherwise(), to);
                }
                case Repeat<L> r -> each(r.steps(), to);
                case Do<L> d -> { }
                case Wait<L> w -> { }
            }
        }
    }

    /** What a leaf becomes ({@link #map}). */
    @FunctionalInterface
    public interface To<L, M, E extends Exception> {
        M of(L leaf) throws E;
    }

    /** The same program over other leaves, each asked once in the order they are written. */
    public <M, E extends Exception> Flow<M> map(To<L, M, E> to) throws E {
        return new Flow<>(map(steps, to));
    }

    private static <L, M, E extends Exception> List<Step<M>> map(List<Step<L>> steps, To<L, M, E> to) throws E {
        List<Step<M>> out = new ArrayList<>();
        for (Step<L> s : steps) {
            out.add(switch (s) {
                case Do<L> d -> new Do<>(to.of(d.leaf()), d.as());
                case If<L> i -> new If<M>(i.when(), i.question() == null ? null : to.of(i.question()), map(i.then(), to), map(i.otherwise(), to));
                case Repeat<L> r -> new Repeat<>(map(r.steps(), to), r.until(), r.times());
                case Wait<L> w -> new Wait<M>(w.ticks(), w.until());
            });
        }
        return List.copyOf(out);
    }

    /**
     * Every object anywhere in steps as they were given, for a look at them before they are read (a right they need, a text
     * they carry): whatever nests them, a word of the program's or one still to come, so nothing inside passes unseen.
     */
    public static List<JsonObject> objects(JsonElement given) {
        List<JsonObject> out = new ArrayList<>();
        java.util.ArrayDeque<JsonElement> left = new java.util.ArrayDeque<>();
        if (given != null) left.add(given);
        for (JsonElement e; (e = left.poll()) != null; ) {
            if (e instanceof JsonArray a) a.forEach(left::add);
            if (e instanceof JsonObject o) {
                out.add(o);
                for (var x : o.entrySet()) left.add(x.getValue());
            }
        }
        return out;
    }

    /** Only the way to the first leaf {@code which} accepts: the steps before it, and of an {@code if} around it no other branch; null when there is none. */
    public Flow<L> upTo(java.util.function.Predicate<L> which) {
        List<Step<L>> way = upTo(steps, which);
        return way.isEmpty() ? null : new Flow<>(way);
    }

    private static <L> List<Step<L>> upTo(List<Step<L>> steps, java.util.function.Predicate<L> which) {
        for (int i = 0; i < steps.size(); i++) {
            Step<L> last = switch (steps.get(i)) {
                case Do<L> d -> which.test(d.leaf()) ? d : null;
                case If<L> f -> {
                    List<Step<L>> then = upTo(f.then(), which), otherwise = upTo(f.otherwise(), which);
                    yield then.isEmpty() && otherwise.isEmpty() ? null : new If<>(f.when(), f.question(), then, otherwise);
                }
                case Repeat<L> r -> {
                    List<Step<L>> inside = upTo(r.steps(), which);
                    yield inside.isEmpty() ? null : new Repeat<>(inside, r.until(), r.times());
                }
                case Wait<L> w -> null;
            };
            if (last == null) continue;
            List<Step<L>> out = new ArrayList<>(steps.subList(0, i));
            out.add(last);
            return List.copyOf(out);
        }
        return List.of();
    }

    /** Its leaves, in the order they are written. */
    public List<L> leaves() {
        List<L> out = new ArrayList<>();
        each(s -> {
            if (s instanceof Do<L> d) out.add(d.leaf());
        });
        return out;
    }

    /** What its ifs ask in place of a condition on fields, in the order they are written. */
    public List<L> questions() {
        List<L> out = new ArrayList<>();
        each(s -> {
            if (s instanceof If<L> i && i.question() != null) out.add(i.question());
        });
        return out;
    }

    /** The names results are kept under. */
    public Set<String> kept() {
        Set<String> out = new LinkedHashSet<>();
        each(s -> {
            if (s instanceof Do<L> d && d.as() != null) out.add(d.as());
        });
        return out;
    }

    /** The conditions within it. */
    public List<Condition> conditions() {
        List<Condition> out = new ArrayList<>();
        each(s -> {
            switch (s) {
                case If<L> i when i.question() == null -> out.add(i.when());
                case Repeat<L> r when r.until() != null -> out.add(r.until());
                case Wait<L> w when w.until() != null -> out.add(w.until());
                default -> { }
            }
        });
        return out;
    }
}
