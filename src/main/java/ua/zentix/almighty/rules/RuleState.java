package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.platform.JsonFile;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What rules keep beside their specs, changing as they run: each clock rule's next fire time (so a time that fell while
 * the server was down is known as missed), how often a rule with a {@code limit} has fired, the rules the server turned off, and the people who took their lines back from a claiming rule
 * ({@code /gm who}). In {@code <world>/almighty/rules.state.json}, written off the server thread ({@link JsonFile});
 * not in {@code rules.json}, whose writes are history the owner can undo. Keyed by the rule's name, which every rule has.
 * Server thread.
 */
final class RuleState {
    private final JsonFile file;
    private final Map<String, Long> next = new HashMap<>();
    private final Map<String, Long> fired = new HashMap<>();
    /** The rules the server turned off: why, and a mark of the rule as it was then. */
    private final Map<String, Off> off = new HashMap<>();
    /** For whom what a rule waits for was so when it was last asked, with the mark of that rule. */
    private final Map<String, So> so = new HashMap<>();
    private final Map<String, Set<UUID>> released = new HashMap<>();
    private volatile JsonObject snapshot = new JsonObject();

    private record Off(String reason, String of) {}

    private record So(String of, Set<UUID> who) {}

    /** {@code file} null: in memory only (a rules copy without a store). */
    RuleState(Path file) {
        this.file = file == null ? null : new JsonFile(file, "rules state", false);
        JsonObject saved = this.file == null ? null : this.file.read();
        if (saved == null) return;
        if (saved.get("clock") instanceof JsonObject c) {
            for (var e : c.entrySet()) if (e.getValue().isJsonPrimitive()) next.put(e.getKey(), e.getValue().getAsLong());
        }
        if (saved.get("fired") instanceof JsonObject f) {
            for (var e : f.entrySet()) if (e.getValue().isJsonPrimitive()) fired.put(e.getKey(), e.getValue().getAsLong());
        }
        if (saved.get("off") instanceof JsonObject f) {
            for (var e : f.entrySet()) {
                if (!(e.getValue() instanceof JsonObject o)) continue;
                String reason = ua.zentix.almighty.platform.JsonFields.string(o, "reason"), of = ua.zentix.almighty.platform.JsonFields.string(o, "of");
                if (reason != null && of != null) off.put(e.getKey(), new Off(reason, of));
            }
        }
        if (saved.get("so") instanceof JsonObject f) {
            for (var e : f.entrySet()) {
                if (!(e.getValue() instanceof JsonObject o) || !(o.get("who") instanceof JsonArray a)) continue;
                Set<UUID> who = new LinkedHashSet<>();
                for (JsonElement u : a) who.add(UUID.fromString(u.getAsString()));
                String of = ua.zentix.almighty.platform.JsonFields.string(o, "of");
                if (of != null) so.put(e.getKey(), new So(of, who));
            }
        }
        if (saved.get("released") instanceof JsonObject r) {
            for (var e : r.entrySet()) {
                Set<UUID> people = new LinkedHashSet<>();
                if (e.getValue() instanceof JsonArray a) for (JsonElement u : a) people.add(UUID.fromString(u.getAsString()));
                released.put(e.getKey(), people);
            }
        }
        snapshot = tree();
    }

    /** The saved next fire time of a clock rule, or null. */
    Long next(String rule) {
        return next.get(rule);
    }

    void next(String rule, long at) {
        Long was = next.put(rule, at);
        if (was == null || was != at) save();
    }

    /** How often a rule with a {@code limit} has fired. */
    long fired(String rule) {
        return fired.getOrDefault(rule, 0L);
    }

    void fired(String rule, long times) {
        Long was = times == 0 ? fired.remove(rule) : fired.put(rule, times);
        if (times != (was == null ? 0 : was)) save();
    }

    /** The server turned the rule off. */
    void off(String rule, RuleSpec spec, String reason) {
        off.put(key(rule, spec), new Off(reason, mark(spec)));
        save();
    }

    /** Why the server turned off the rule of this name, if it is still the same rule; else null. */
    String off(String rule, RuleSpec spec) {
        Off o = off.get(key(rule, spec));
        return o != null && o.of().equals(mark(spec)) ? o.reason() : null;
    }

    /** Somebody made the rule anew or took it away: nothing of what it was is left. */
    void on(String rule, RuleSpec spec) {
        boolean changed = off.remove(key(rule, spec)) != null;
        changed |= so.remove(key(rule, spec)) != null;
        if (changed) save();
    }

    /** A rule of an owner's file and a saved one of its name are two (no name has a slash). */
    private static String key(String rule, RuleSpec spec) {
        return spec.file() != null ? "file/" + rule : rule;
    }

    /** For whom it was so, if it is still the same rule; else nobody. */
    Set<UUID> so(String rule, RuleSpec spec) {
        So s = so.get(key(rule, spec));
        return s != null && s.of().equals(mark(spec)) ? s.who() : Set.of();
    }

    void so(String rule, RuleSpec spec, Set<UUID> who) {
        so.put(key(rule, spec), new So(mark(spec), Set.copyOf(who)));
        save();
    }

    /** Tells a changed rule from the same one: all it was given but whom it acts for, until when and whether it rests. */
    private static String mark(RuleSpec spec) {
        JsonObject p = spec.params().deepCopy();
        p.remove("creator");
        p.remove("expires");
        p.remove("paused");
        StringBuilder text = new StringBuilder();
        write(p, text);
        return UUID.nameUUIDFromBytes(text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
    }

    /** One text for equal values: a number made in code and the same one read from a file, fields in any order (Gson's hash codes tell them apart). */
    private static void write(JsonElement e, StringBuilder out) {
        switch (e) {
            case JsonObject o -> {
                out.append('{');
                for (String k : new java.util.TreeSet<>(o.keySet())) {
                    out.append(new com.google.gson.JsonPrimitive(k)).append(':');
                    write(o.get(k), out);
                    out.append(',');
                }
                out.append('}');
            }
            case JsonArray a -> {
                out.append('[');
                for (JsonElement x : a) {
                    write(x, out);
                    out.append(',');
                }
                out.append(']');
            }
            case com.google.gson.JsonPrimitive p when p.isNumber() -> out.append(p.getAsDouble());
            default -> out.append(e);
        }
    }

    Set<UUID> released(String rule) {
        return released.getOrDefault(rule, Set.of());
    }

    void release(String rule, UUID person) {
        if (released.computeIfAbsent(rule, k -> new LinkedHashSet<>()).add(person)) save();
    }

    /** The person joined again: the rule may take their lines again. */
    void unrelease(String rule, UUID person) {
        Set<UUID> people = released.get(rule);
        if (people == null || !people.remove(person)) return;
        if (people.isEmpty()) released.remove(rule);
        save();
    }

    /** A rule gone for good (removed, ended): its state goes too. */
    void forget(String rule) {
        boolean changed = next.remove(rule) != null;
        changed |= fired.remove(rule) != null;
        changed |= off.remove(rule) != null;
        changed |= so.remove(rule) != null;
        changed |= released.remove(rule) != null;
        if (changed) save();
    }

    private JsonObject tree() {
        JsonObject o = new JsonObject(), c = new JsonObject(), f = new JsonObject(), r = new JsonObject(), x = new JsonObject();
        next.forEach(c::addProperty);
        fired.forEach(f::addProperty);
        released.forEach((k, v) -> {
            JsonArray a = new JsonArray();
            v.forEach(u -> a.add(u.toString()));
            r.add(k, a);
        });
        off.forEach((k, v) -> {
            JsonObject e = new JsonObject();
            e.addProperty("reason", v.reason());
            e.addProperty("of", v.of());
            x.add(k, e);
        });
        o.add("off", x);
        JsonObject y = new JsonObject();
        so.forEach((k, v) -> {
            JsonObject e = new JsonObject();
            e.addProperty("of", v.of());
            JsonArray who = new JsonArray();
            v.who().forEach(u -> who.add(u.toString()));
            e.add("who", who);
            y.add(k, e);
        });
        o.add("so", y);
        o.add("clock", c);
        o.add("fired", f);
        o.add("released", r);
        return o;
    }

    private void save() {
        snapshot = tree();
        if (file != null) file.saveSoon(() -> snapshot);
    }

    void close() {
        if (file != null) file.close(() -> snapshot);
    }
}
