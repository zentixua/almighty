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
    private final Map<String, Set<UUID>> released = new HashMap<>();
    private volatile JsonObject snapshot = new JsonObject();

    private record Off(String reason, int of) {}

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
                if (e.getValue() instanceof JsonObject o) off.put(e.getKey(), new Off(o.get("reason").getAsString(), o.get("of").getAsInt()));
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
        off.put(rule, new Off(reason, mark(spec)));
        save();
    }

    /** Why the server turned off the rule of this name, if it is still the same rule; else null. */
    String off(String rule, RuleSpec spec) {
        Off o = off.get(rule);
        return o != null && o.of() == mark(spec) ? o.reason() : null;
    }

    /** Somebody made the rule anew or took it away. */
    void on(String rule) {
        if (off.remove(rule) != null) save();
    }

    /** Tells a changed rule from the same one: all it was given but whom it acts for and until when. */
    private static int mark(RuleSpec spec) {
        JsonObject p = spec.params().deepCopy();
        p.remove("creator");
        p.remove("expires");
        return p.hashCode();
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
