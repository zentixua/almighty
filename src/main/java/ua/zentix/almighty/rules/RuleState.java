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
 * the server was down is known as missed), and the people who took their lines back from a claiming rule
 * ({@code /gm who}). In {@code <world>/almighty/rules.state.json}, written off the server thread ({@link JsonFile});
 * not in {@code rules.json}, whose writes are history the owner can undo. Keyed by the rule's name (else its
 * {@code #id}, which does not survive a restart: an unnamed rule's state is this run's). Server thread.
 */
final class RuleState {
    private final JsonFile file;
    private final Map<String, Long> next = new HashMap<>();
    private final Map<String, Set<UUID>> released = new HashMap<>();
    private volatile JsonObject snapshot = new JsonObject();

    /** {@code file} null: in memory only (a rules copy without a store). */
    RuleState(Path file) {
        this.file = file == null ? null : new JsonFile(file, "rules state", false);
        JsonObject saved = this.file == null ? null : this.file.read();
        if (saved == null) return;
        if (saved.get("clock") instanceof JsonObject c) {
            // An unnamed rule's #id is renumbered at restart: its saved state is another rule's, so it is dropped.
            for (var e : c.entrySet()) if (e.getValue().isJsonPrimitive() && !e.getKey().startsWith("#")) next.put(e.getKey(), e.getValue().getAsLong());
        }
        if (saved.get("released") instanceof JsonObject r) {
            for (var e : r.entrySet()) {
                if (e.getKey().startsWith("#")) continue;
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
        changed |= released.remove(rule) != null;
        if (changed) save();
    }

    private JsonObject tree() {
        JsonObject o = new JsonObject(), c = new JsonObject(), r = new JsonObject();
        next.forEach(c::addProperty);
        released.forEach((k, v) -> {
            JsonArray a = new JsonArray();
            v.forEach(u -> a.add(u.toString()));
            r.add(k, a);
        });
        o.add("clock", c);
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
