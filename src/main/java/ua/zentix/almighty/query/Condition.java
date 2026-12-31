package ua.zentix.almighty.query;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The one language of conditions on data: what a rule's {@code when} says of an event, and any other place that asks
 * something of fields. A condition is an object whose entries must all hold:
 * <ul>
 * <li>{@code "path": value}: the field at a dotted path ({@link Fields}) equals the value;</li>
 * <li>{@code "path": {"gte": 1, "lt": 5}}: every operator holds ({@code ne}, {@code lt}, {@code lte}, {@code gt},
 * {@code gte}, {@code in}, {@code contains}, {@code exists});</li>
 * <li>{@code "all": [conditions]}, {@code "any": [conditions]}, {@code "not": condition}: every one, at least one, not
 * this one. The three words are no field names.</li>
 * </ul>
 * An empty condition, or none, always holds. An absent field equals only {@code null}, and is neither less nor more; {@code ne} a value
 * and {@code exists: false} hold for it. An operator given the wrong kind of value ({@code in} without a list, {@code lt} of a
 * text) is refused as it is given.
 *
 * <p>Own code: data here is Gson trees, and the ready languages for them (JsonLogic, JSONPath filters, MongoDB's query
 * operators, whose words these are) have no small maintained Java library over Gson. Pure: no world access, no state;
 * parsed once and asked often (a rule on a frequent event asks hundreds of times a tick), so asking builds nothing.
 */
public final class Condition {
    /** Holds for everything. */
    public static final Condition ALWAYS = new Condition(List.of());

    /** Comparisons in one condition, and how deep {@code all}, {@code any} and {@code not} nest: read on the server thread, by recursion. */
    static final int MAX_TERMS = 64;
    static final int MAX_DEPTH = 8;

    private static final Set<String> GROUPS = Set.of("all", "any", "not");

    private enum Op {
        EQ, NE, LT, LTE, GT, GTE, IN, CONTAINS, EXISTS;

        /** The operators as they are written (a plain value is {@code EQ}). */
        static final String WORDS = "ne, lt, lte, gt, gte, in, contains, exists";

        static Op of(String word) {
            return switch (word) {
                case "ne" -> NE;
                case "lt" -> LT;
                case "lte" -> LTE;
                case "gt" -> GT;
                case "gte" -> GTE;
                case "in" -> IN;
                case "contains" -> CONTAINS;
                case "exists" -> EXISTS;
                default -> null;
            };
        }
    }

    private sealed interface Term {
        boolean holds(JsonElement data);

        void paths(Set<String> into);

        /** Whether it may come out as {@code outcome} when the fields {@code absent} accepts are never there and the others hold anything. */
        boolean may(boolean outcome, Predicate<String> absent);
    }

    /** One comparison of the field at {@code path}. */
    private record Compare(String path, String[] parts, Op op, JsonElement with, double bound) implements Term {
        @Override
        public boolean holds(JsonElement data) {
            JsonElement v = Fields.at(data, parts);
            return switch (op) {
                case EQ -> same(v, with);
                case NE -> !same(v, with);
                case LT -> number(v) && v.getAsDouble() < bound;
                case LTE -> number(v) && v.getAsDouble() <= bound;
                case GT -> number(v) && v.getAsDouble() > bound;
                case GTE -> number(v) && v.getAsDouble() >= bound;
                case IN -> {
                    for (JsonElement x : with.getAsJsonArray()) if (same(v, x)) yield true;
                    yield false;
                }
                case CONTAINS -> contains(v, with);
                case EXISTS -> (v != null) == with.getAsBoolean();
            };
        }

        @Override
        public void paths(Set<String> into) {
            into.add(path);
        }

        @Override
        public boolean may(boolean outcome, Predicate<String> absent) {
            return !absent.test(path) || holds(null) == outcome;
        }
    }

    private record Any(List<Condition> of) implements Term {
        @Override
        public boolean holds(JsonElement data) {
            for (Condition c : of) if (c.holds(data)) return true;
            return false;
        }

        @Override
        public void paths(Set<String> into) {
            for (Condition c : of) for (Term t : c.terms) t.paths(into);
        }

        @Override
        public boolean may(boolean outcome, Predicate<String> absent) {
            return outcome ? of.stream().anyMatch(c -> c.may(true, absent)) : of.stream().allMatch(c -> c.may(false, absent));
        }
    }

    private record Not(Condition of) implements Term {
        @Override
        public boolean holds(JsonElement data) {
            return !of.holds(data);
        }

        @Override
        public void paths(Set<String> into) {
            for (Term t : of.terms) t.paths(into);
        }

        @Override
        public boolean may(boolean outcome, Predicate<String> absent) {
            return of.may(!outcome, absent);
        }
    }

    /** All must hold; an {@code all} within is taken apart into these, so {@link #part} divides it too. */
    private final List<Term> terms;

    private Condition(List<Term> terms) {
        this.terms = List.copyOf(terms);
    }

    /** {@code given} as a condition ({@code null}: {@link #ALWAYS}); {@code at}: what a refusal calls it ({@code when}). */
    public static Condition parse(JsonElement given, String at) throws RpcException {
        if (given == null || given.isJsonNull()) return ALWAYS;
        int[] left = {MAX_TERMS};
        List<Term> terms = new ArrayList<>();
        parse(given, at, 0, left, terms);
        return terms.isEmpty() ? ALWAYS : new Condition(terms);
    }

    /** Another value for one in a condition; {@code op}: the operator it stands under, null: none. */
    public interface Swap {
        JsonElement of(JsonElement value, String field, String op, String at) throws RpcException;
    }

    /**
     * {@code given}, a condition not yet parsed, with every value of the fields {@code field} accepts put through {@code swap}, alone
     * and under the operators {@code ops}, each of the list of {@code in} by itself: what a caller may say shortly is compared whole.
     */
    public static JsonElement swapped(JsonElement given, String at, Predicate<String> field, Set<String> ops, Swap swap) throws RpcException {
        if (given instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement e : a) out.add(swapped(e, at, field, ops, swap));
            return out;
        }
        if (!(given instanceof JsonObject o)) return given;
        JsonObject out = new JsonObject();
        for (var e : o.entrySet()) {
            JsonElement v = e.getValue();
            String here = at + "." + e.getKey();
            if (GROUPS.contains(e.getKey())) v = swapped(v, here, field, ops, swap);
            else if (field.test(e.getKey())) {
                if (v instanceof JsonObject told) {
                    JsonObject of = new JsonObject();
                    for (var op : told.entrySet()) of.add(op.getKey(), ops.contains(op.getKey()) ? each(op.getValue(), e.getKey(), op.getKey(), here + "." + op.getKey(), swap) : op.getValue());
                    v = of;
                } else v = swap.of(v, e.getKey(), null, here);
            }
            out.add(e.getKey(), v);
        }
        return out;
    }

    private static JsonElement each(JsonElement v, String field, String op, String at, Swap swap) throws RpcException {
        if (!op.equals("in")) return swap.of(v, field, op, at);
        // Refused as it is parsed.
        if (!(v instanceof JsonArray a)) return v;
        JsonArray out = new JsonArray();
        for (JsonElement e : a) out.add(swap.of(e, field, op, at));
        return out;
    }

    private static void parse(JsonElement given, String at, int depth, int[] left, List<Term> into) throws RpcException {
        if (!(given instanceof JsonObject o)) throw RpcException.badRequest(at + ": an object of conditions on fields, such as {\"entity.name\": \"Steve\"}");
        if (depth > MAX_DEPTH) throw RpcException.badRequest(at + ": all, any and not nest at most " + MAX_DEPTH + " deep: say it with fewer, or in two conditions (a rule each)");
        for (var e : o.entrySet()) {
            String key = e.getKey(), here = at + "." + key;
            JsonElement v = e.getValue();
            if (key.equals("not")) {
                into.add(new Not(nested(v, here, depth, left)));
            } else if (GROUPS.contains(key)) {
                // An empty any holds for nothing and an empty all or not for everything: a slip, never meant.
                if (!(v instanceof JsonArray a) || a.isEmpty()) throw RpcException.badRequest(here + ": a list of conditions, such as [{\"entity.name\": \"Steve\"}, {\"pos.1\": {\"lt\": 0}}]");
                List<Condition> of = new ArrayList<>();
                for (int i = 0; i < a.size(); i++) of.add(nested(a.get(i), here + "." + i, depth, left));
                if (key.equals("any")) into.add(new Any(List.copyOf(of)));
                else for (Condition c : of) into.addAll(c.terms);
            } else {
                compare(key, v, here, left, into);
            }
        }
    }

    private static Condition nested(JsonElement given, String at, int depth, int[] left) throws RpcException {
        List<Term> terms = new ArrayList<>();
        parse(given, at, depth + 1, left, terms);
        if (terms.isEmpty()) throw RpcException.badRequest(at + ": a condition on a field, such as {\"entity.name\": \"Steve\"}");
        return new Condition(terms);
    }

    private static void compare(String path, JsonElement v, String at, int[] left, List<Term> into) throws RpcException {
        if (!path.matches("[A-Za-z0-9_.:/-]{1,96}") || Fields.split(path).length == 0) throw RpcException.badRequest(at + ": a field is letters, digits, _ : / - and . for a field within");
        if (!(v instanceof JsonObject ops)) {
            add(path, Op.EQ, v, at, left, into);
            return;
        }
        String form = at + ": a value, or an object of " + Op.WORDS;
        if (ops.isEmpty()) throw RpcException.badRequest(form);
        for (var e : ops.entrySet()) {
            Op op = Op.of(e.getKey());
            JsonElement with = e.getValue();
            if (op == null) throw RpcException.badRequest(form + ", not " + e.getKey());
            String wants = switch (op) {
                case LT, LTE, GT, GTE -> number(with) ? null : "a number";
                case IN -> with instanceof JsonArray a && !a.isEmpty() ? null : "a list of values";
                case EXISTS -> with instanceof JsonPrimitive p && p.isBoolean() ? null : "true or false";
                case CONTAINS -> with.isJsonNull() ? "a value" : null;
                case EQ, NE -> null;
            };
            if (wants != null) throw RpcException.badRequest(at + "." + e.getKey() + ": " + wants);
            add(path, op, with, at, left, into);
        }
    }

    private static void add(String path, Op op, JsonElement with, String at, int[] left, List<Term> into) throws RpcException {
        if (--left[0] < 0) throw RpcException.badRequest(at + ": more than " + MAX_TERMS + " comparisons in one condition: divide it (a rule each)");
        into.add(new Compare(path, Fields.split(path), op, with, number(with) ? with.getAsDouble() : 0));
    }

    /** Whether it holds for {@code data} (an object of fields). */
    public boolean holds(JsonElement data) {
        for (Term t : terms) if (!t.holds(data)) return false;
        return true;
    }

    /** Whether it can ever hold when the fields {@code absent} accepts are never there; said of each field by itself, so a yes is no promise. */
    public boolean mayHold(Predicate<String> absent) {
        return may(true, absent);
    }

    private boolean may(boolean outcome, Predicate<String> absent) {
        return outcome ? terms.stream().allMatch(t -> t.may(true, absent)) : terms.stream().anyMatch(t -> t.may(false, absent));
    }

    public boolean isEmpty() {
        return terms.isEmpty();
    }

    /** Every field path it asks for, those inside {@code any} and {@code not} too. */
    public Set<String> paths() {
        Set<String> out = new LinkedHashSet<>();
        for (Term t : terms) t.paths(out);
        return out;
    }

    /**
     * What must hold of it whose field paths {@code which} accepts (given all paths of an entry at once): parts divided by
     * tests of which exactly one accepts each entry hold together exactly when the whole does.
     */
    public Condition part(Predicate<Set<String>> which) {
        List<Term> out = new ArrayList<>();
        for (Term t : terms) {
            Set<String> paths = new LinkedHashSet<>();
            t.paths(paths);
            if (which.test(paths)) out.add(t);
        }
        return out.isEmpty() ? ALWAYS : new Condition(out);
    }

    private static boolean number(JsonElement e) {
        return e instanceof JsonPrimitive p && p.isNumber();
    }

    /** A list holds the value, or a text the text. */
    private static boolean contains(JsonElement v, JsonElement x) {
        if (v == null) return false;
        if (v.isJsonArray()) {
            for (JsonElement y : v.getAsJsonArray()) if (same(y, x)) return true;
            return false;
        }
        return v.isJsonPrimitive() && x.isJsonPrimitive() && v.getAsString().contains(x.getAsString());
    }

    /** Yes and no as saved data has them: 1 and 0. */
    private static JsonElement saved(JsonElement e) {
        return e instanceof JsonPrimitive p && p.isBoolean() ? new JsonPrimitive(p.getAsBoolean() ? 1 : 0) : e;
    }

    /** Numbers by value, other plain values by their text ({@code true} and {@code "true"}), yes and no as 1 and 0 beside a number, the rest as JSON. */
    private static boolean same(JsonElement a, JsonElement b) {
        if (a == null) return b == null || b.isJsonNull();
        if (number(a) || number(b)) {
            a = saved(a);
            b = saved(b);
        }
        if (number(a) && number(b)) return a.getAsDouble() == b.getAsDouble();
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) return a.getAsString().equals(b.getAsString());
        return a.equals(b);
    }
}
