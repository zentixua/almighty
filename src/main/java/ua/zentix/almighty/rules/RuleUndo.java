package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.audit.Journal;

import java.util.List;

/**
 * Rules are lever state, undone by the action's inverse: every rule a journal change added or removed is
 * one of its records, {@code {op: added|removed|changed, id, name, spec, replaced?}} (the spec as saved, creator and expiry
 * included). {@code undo {change}} applies the inverses newest first: a rule it added goes while it is still that rule (same
 * spec; one replaced since is a conflict), a rule it removed (or replaced) comes back with its own creator and expiry while
 * its name is free, a rule it changed ({@code rule.set}) becomes what it was and counts on. Rules that were never persisted live only in memory, so a file-level undo of {@code rules.json} cannot
 * cover them: that is why the record is the action, not the file, and why {@code rules.json} saves leave no file
 * pointer (its history stays). An undo is itself a call with effects: the inverses record into its own change, so an undo can
 * be undone.
 */
public final class RuleUndo {
    private RuleUndo() {}

    /** Records one rule action in the running change (none running: nothing to undo it by). Server thread. */
    static void record(String op, long id, String name, JsonObject spec, JsonObject replaced, JsonObject unloaded, long fired, String off, java.util.Set<java.util.UUID> so) {
        Journal.Change change = Journal.current();
        if (change == null) return;
        JsonObject e = new JsonObject();
        e.addProperty("op", op);
        e.addProperty("id", id);
        if (name != null) e.addProperty("name", name);
        e.add("spec", spec);
        if (replaced != null) e.add("replaced", replaced);
        // How often the one taken out had fired: back, it goes on towards its limit from there.
        if (fired > 0) e.addProperty("fired", fired);
        // And if the server had turned it off, it comes back off.
        if (off != null) e.addProperty("off", off);
        // For whom what it waits for was so: that is no news when it is back.
        if (!so.isEmpty()) {
            JsonArray who = new JsonArray();
            so.forEach(u -> who.add(u.toString()));
            e.add("so", who);
        }
        // A saved rule that did not load (an import's never-run marker included): put back as it was, never live.
        if (unloaded != null) e.add("unloaded", unloaded);
        change.rule(e);
    }

    /** Records that the live rule {@code name} became {@code now} from {@code was} ({@code rule.set}, a pause); {@code off}: why it was off before. */
    static void changed(String name, JsonObject now, JsonObject was, String off) {
        Journal.Change change = Journal.current();
        if (change == null) return;
        JsonObject e = new JsonObject();
        e.addProperty("op", "changed");
        e.addProperty("id", 0);
        e.addProperty("name", name);
        e.add("spec", now);
        e.add("replaced", was);
        if (off != null) e.addProperty("off", off);
        change.rule(e);
    }

    /**
     * The first rule the undo of {@code actions} would bring back whose creator is the owner (by {@code owner}: no creator, or an
     * agent and player at the owner's role), or null: such a rule runs with the owner's rights, no TTL and no re-checks,
     * so putting it back is the owner's, as writing it was (documents have the same rule).
     */
    public static String ownerOnly(List<JsonObject> actions, java.util.function.Predicate<Declarative.Creator> owner) {
        for (JsonObject e : actions) {
            String label = e.has("name") ? e.get("name").getAsString() : "#" + e.get("id").getAsLong();
            JsonObject back = !e.get("op").getAsString().equals("removed") ? (e.has("replaced") ? e.getAsJsonObject("replaced") : null) : e.getAsJsonObject("spec");
            if (back != null && owner.test(Declarative.Creator.from(back.get("creator")))) return label;
        }
        return null;
    }

    /**
     * Applies the inverses of a change's {@code actions} to {@code rules}, newest first (server thread): {@code {removed: [...],
     * restored: [...], conflicts: [...]}}.
     */
    public static JsonObject revert(List<JsonObject> actions, Rules rules) {
        JsonArray removed = new JsonArray(), restored = new JsonArray(), conflicts = new JsonArray();
        for (JsonObject e : actions.reversed()) {
            String name = e.has("name") ? e.get("name").getAsString() : null;
            String label = name != null ? name : "#" + e.get("id").getAsLong();
            JsonObject spec = e.getAsJsonObject("spec");
            long fired = e.has("fired") ? e.get("fired").getAsLong() : 0;
            String off = ua.zentix.almighty.platform.JsonFields.string(e, "off");
            java.util.Set<java.util.UUID> so = new java.util.HashSet<>();
            if (e.get("so") instanceof JsonArray who) who.forEach(u -> so.add(java.util.UUID.fromString(u.getAsString())));
            if (e.get("op").getAsString().equals("changed")) {
                try {
                    switch (rules.changeBack(name, spec, e.getAsJsonObject("replaced"), off)) {
                        case GONE -> conflicts.add(label + " (gone since)");
                        case CHANGED -> conflicts.add(label + " (changed since: kept)");
                        case DONE -> restored.add(label + " (as it was)");
                    }
                } catch (ua.zentix.almighty.bridge.RpcException ex) {
                    conflicts.add(label + " (" + ex.getMessage() + ")");
                }
            } else if (e.get("op").getAsString().equals("added")) {
                switch (rules.takeBack(e.get("id").getAsLong(), name, spec)) {
                    case GONE -> { }
                    case CHANGED -> conflicts.add(label + " (replaced since: kept)");
                    case DONE -> removed.add(label);
                }
                if (e.has("replaced")) back(rules, e.getAsJsonObject("replaced"), null, fired, off, so, label + " (the rule it replaced)", restored, conflicts);
                if (e.has("unloaded")) back(rules, null, e.getAsJsonObject("unloaded"), 0, null, java.util.Set.of(), label + " (the saved rule it replaced)", restored, conflicts);
            } else {
                back(rules, spec, e.has("unloaded") ? e.getAsJsonObject("unloaded") : null, fired, off, so, label, restored, conflicts);
            }
        }
        JsonObject out = new JsonObject();
        out.add("removed", removed);
        out.add("restored", restored);
        out.add("conflicts", conflicts);
        return out;
    }

    /** One rule back: live from its spec, or into the unloaded list as it was; already there (an undo retried) is skipped. */
    private static void back(Rules rules, JsonObject spec, JsonObject unloaded, long fired, String off, java.util.Set<java.util.UUID> so, String label, JsonArray restored, JsonArray conflicts) {
        if (unloaded == null && rules.isLive(spec)) return;
        String why = unloaded != null ? rules.putBackUnloaded(unloaded) : rules.putBack(spec, fired, off, so);
        if (why == null) restored.add(label);
        else conflicts.add(label + " (" + why + ")");
    }
}
