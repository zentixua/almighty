package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.audit.ChangeLists;
import ua.zentix.almighty.audit.Journal;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Rules are lever state, undone by the action's inverse (ADR-5, E5.2): every rule a journal change added or removed is
 * listed in {@code changes/<id>.rules.json} as {@code {op: added|removed, id, name, spec, replaced?}} (the spec as saved,
 * creator and expiry included), and the change is kept though it wrote no block. {@code undo {change}} applies the
 * inverses newest first: a rule it added goes while it is still that rule (same spec; one replaced since is a conflict),
 * a rule it removed (or replaced) comes back with its own creator and expiry while its name is free. Rules that were never
 * persisted live only in memory, so a file-level undo of {@code rules.json} cannot cover them (spike Q8): that is why the
 * record is the action, not the file, and why {@code rules.json} saves leave no file pointer (its history stays).
 * An undo is itself a call with effects: the inverses record into its own change, so an undo can be undone.
 *
 * <p>The list is a {@link ChangeLists} (why our own: there).
 */
public final class RuleUndo {
    private final ChangeLists lists;

    /** {@code dir}: the journal's folder. */
    public RuleUndo(Journal journal, Path dir) {
        this.lists = new ChangeLists(journal, dir, "rules");
    }

    /** Lists one rule action in the running change (none running: nothing to undo it by, as before). */
    void record(String op, long id, String name, JsonObject spec, JsonObject replaced, JsonObject unloaded) {
        JsonObject e = new JsonObject();
        e.addProperty("op", op);
        e.addProperty("id", id);
        if (name != null) e.addProperty("name", name);
        e.add("spec", spec.deepCopy());
        if (replaced != null) e.add("replaced", replaced.deepCopy());
        // A saved rule that did not load (an import's never-run marker included): put back as it was, never live.
        if (unloaded != null) e.add("unloaded", unloaded.deepCopy());
        lists.record(e);
    }

    /**
     * The first rule change {@code id} would bring back whose creator is the owner (by {@code owner}: no creator, or an
     * agent and player at the owner's role), or null: such a rule runs with the owner's rights, no TTL and no re-checks,
     * so putting it back is the owner's, as writing it was (E5.2 review; documents have the same rule).
     */
    public String ownerOnly(long id, java.util.function.Predicate<Declarative.Creator> owner) throws IOException {
        if (!lists.has(id)) return null;
        JsonArray all = lists.read(id);
        for (var el : all) {
            JsonObject e = el.getAsJsonObject();
            String label = e.has("name") ? e.get("name").getAsString() : "#" + e.get("id").getAsLong();
            JsonObject back = e.get("op").getAsString().equals("added") ? (e.has("replaced") ? e.getAsJsonObject("replaced") : null) : e.getAsJsonObject("spec");
            if (back != null && owner.test(Declarative.Creator.from(back.get("creator")))) return label;
        }
        return null;
    }

    /** Whether change {@code id} added or removed rules. */
    public boolean has(long id) {
        return lists.has(id);
    }

    /**
     * Applies the inverses of change {@code id} to {@code rules}, newest first (server thread): {@code {removed: [...],
     * restored: [...], conflicts: [...]}}, or null when it touched no rule.
     */
    public JsonObject revert(long id, Rules rules) throws IOException {
        if (!lists.has(id)) return null;
        JsonArray all = lists.read(id);
        JsonArray removed = new JsonArray(), restored = new JsonArray(), conflicts = new JsonArray();
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject e = all.get(i).getAsJsonObject();
            String name = e.has("name") ? e.get("name").getAsString() : null;
            String label = name != null ? name : "#" + e.get("id").getAsLong();
            JsonObject spec = e.getAsJsonObject("spec");
            if (e.get("op").getAsString().equals("added")) {
                switch (rules.takeBack(e.get("id").getAsLong(), name, spec)) {
                    case GONE -> { }
                    case CHANGED -> conflicts.add(label + " (replaced since: kept)");
                    case DONE -> removed.add(label);
                }
                if (e.has("replaced")) back(rules, e.getAsJsonObject("replaced"), null, label + " (the rule it replaced)", restored, conflicts);
                if (e.has("unloaded")) back(rules, null, e.getAsJsonObject("unloaded"), label + " (the saved rule it replaced)", restored, conflicts);
            } else {
                back(rules, spec, e.has("unloaded") ? e.getAsJsonObject("unloaded") : null, label, restored, conflicts);
            }
        }
        JsonObject out = new JsonObject();
        out.add("removed", removed);
        out.add("restored", restored);
        out.add("conflicts", conflicts);
        return out;
    }

    /** One rule back: live from its spec, or into the unloaded list as it was; already there (an undo retried) is skipped. */
    private static void back(Rules rules, JsonObject spec, JsonObject unloaded, String label, JsonArray restored, JsonArray conflicts) {
        if (unloaded == null && rules.isLive(spec)) return;
        String why = unloaded != null ? rules.putBackUnloaded(unloaded) : rules.putBack(spec);
        if (why == null) restored.add(label);
        else conflicts.add(label + " (" + why + ")");
    }
}
