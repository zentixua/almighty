package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.List;

import static ua.zentix.almighty.platform.JsonFields.array;
import static ua.zentix.almighty.platform.JsonFields.number;
import static ua.zentix.almighty.platform.JsonFields.object;
import static ua.zentix.almighty.platform.JsonFields.string;

/**
 * What one revert actually did: {@code restored} (put back), {@code kept} (left as it is because it changed
 * since: a conflict, a player's later items, a summoned entity a player dressed)
 * and {@code missed} (not reached now or never recorded: an unloaded chunk, an offline player, a block whose mod is
 * gone, what the journal does not record), each by part, from the revert result's own fields and its block jobs. The
 * kind's {@code undoable} says what an undo can restore; this says what this one did, since coverage also depends on the
 * runtime. Blocks whose jobs have not finished yet are {@code pending}. Pure: unit-tested without a server.
 */
public final class RevertReport {
    private RevertReport() {}

    /** What a player's place is called in what came back to them ({@link PlayerState}). */
    private static final JsonPrimitive PLACE = new JsonPrimitive("place");

    /**
     * @param result the revert's result ({@code entities}, {@code creatures}, {@code players}, {@code places}, {@code globals}, {@code files}, {@code rules},
     *                 {@code block_entities}, {@code skipped}, {@code incomplete}, {@code positions})
     * @param jobs its block jobs' descriptions, in the order they run
     * @param partial the journal's reason the change is only partly recorded ({@code truncated}, {@code unrecorded},
     *                 {@code failed}); null if whole
     */
    public static JsonObject of(JsonObject result, List<JsonObject> jobs, String partial) {
        JsonObject restored = new JsonObject(), kept = new JsonObject(), missed = new JsonObject(), pending = new JsonObject();
        long positions = number(result, "positions", 0);
        if (positions > 0) {
            long written = 0, changed = 0, done = 0;
            boolean finished = !jobs.isEmpty();
            for (JsonObject j : jobs) {
                written += number(j, "changed", 0) + number(j, "unchanged", 0);
                changed += number(j, "conflicts", 0);
                done += number(j, "done", 0);
                String state = string(j, "state", "");
                if (!state.equals("done") && !state.equals("failed") && !state.equals("cancelled")) finished = false;
            }
            add(restored, "blocks", written);
            add(kept, "blocks", changed);
            // A piece that failed or was stopped leaves its positions as they are now.
            if (finished) add(missed, "blocks", positions - done);
            else add(pending, "blocks", positions - written - changed);
        }
        add(missed, "blocks_of_missing_mods", number(result, "skipped", 0));
        JsonObject e = object(result, "entities");
        add(restored, "summoned_removed", number(e, "removed", 0));
        add(kept, "summoned", number(e, "kept", 0));
        add(missed, "summoned", number(e, "missing", 0));
        JsonObject creatures = object(result, "creatures");
        add(restored, "creature_parts", number(creatures, "restored", 0));
        add(kept, "creature_parts", number(creatures, "conflicts", 0));
        add(kept, "creatures", number(creatures, "kept", 0));
        add(missed, "creatures_dead", number(creatures, "dead", 0));
        // Dead, or in a chunk that is not loaded: undoing the change once more looks for them again.
        add(missed, "creatures_not_found", number(creatures, "not_found", 0));
        // Those its job did not come to, once it has ended.
        long rest = number(creatures, "left", 0);
        boolean stopped = List.of("failed", "cancelled").contains(string(creatures, "state", ""));
        add(missed, "creatures", number(creatures, "not_reached", 0) + (stopped ? rest : 0));
        if (!stopped) add(pending, "creatures", rest);
        long back = 0, conflicts = 0;
        JsonArray moved = new JsonArray();
        // places: those who went back to where they were by a job of its own.
        for (String of : new String[] {"players", "places"}) {
            if (!(result.get(of) instanceof JsonArray players)) continue;
            for (JsonElement p : players) {
                if (!(p instanceof JsonObject o)) continue;
                back += number(o, "restored", 0);
                conflicts += number(o, "conflicts", 0);
                if (array(o, "back") instanceof JsonArray parts && parts.contains(PLACE)) moved.add(o.get("player"));
            }
        }
        add(restored, "player_parts", back);
        add(kept, "player_parts", conflicts);
        // Who goes back once their place is ready, counted down as they do.
        long left = number(result, "places_pending", 0) - (result.get("places") instanceof JsonArray there ? there.size() : 0);
        // The job that takes them back is the last one.
        boolean over = !jobs.isEmpty() && List.of("done", "failed", "cancelled").contains(string(jobs.getLast(), "state", ""));
        add(over ? missed : pending, "players", left);
        if (result.get("incomplete") instanceof JsonArray offline) add(missed, "players_offline", offline.size());
        JsonObject g = object(result, "globals");
        add(restored, "globals", size(g, "restored"));
        add(kept, "globals", size(g, "conflicts"));
        add(missed, "globals", size(g, "missing"));
        JsonObject files = object(result, "files"), rules = object(result, "rules");
        add(restored, "files", size(files, "restored"));
        add(kept, "files", size(files, "conflicts"));
        add(restored, "rules", size(rules, "restored") + size(rules, "removed"));
        add(kept, "rules", size(rules, "conflicts"));
        // Their list could not be read: none of them was put back.
        if (string(files, "error", null) != null) add(missed, "files", 1);
        if (string(rules, "error", null) != null) add(missed, "rules", 1);
        JsonObject be = object(result, "block_entities");
        add(restored, "block_entities", number(be, "restored", 0));
        add(kept, "block_entities", number(be, "conflicts", 0));
        add(missed, "block_entities", number(be, "unloaded", 0));
        if (partial != null) missed.addProperty("unrecorded", partial);
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        out.add("kept", kept);
        out.add("missed", missed);
        if (!pending.isEmpty()) out.add("pending", pending);
        // Whom the undo itself moved, by name: they stand somewhere else now, whoever asked for it.
        if (!moved.isEmpty()) out.add("moved", moved);
        return out;
    }

    private static int size(JsonObject o, String key) {
        return array(o, key) instanceof JsonArray a ? a.size() : 0;
    }

    /** Adds one report's counts to a sum over several changes' ({@code by part}); what is no count is left to the caller. */
    static void sum(JsonObject into, JsonObject parts) {
        for (var e : parts.entrySet()) {
            if (e.getValue().getAsJsonPrimitive().isNumber()) into.addProperty(e.getKey(), number(into, e.getKey(), 0) + e.getValue().getAsLong());
        }
    }

    /**
     * How many things a finished revert left as they are ({@code kept}: changed since) and could not reach
     * ({@code missed}: unloaded, offline, a gone mod, not recorded), for the one line the player who asked is told.
     */
    public static long[] left(JsonObject report) {
        long kept = 0, missed = 0;
        JsonObject k = object(report, "kept"), m = object(report, "missed");
        if (k != null) for (var e : k.entrySet()) if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) kept += e.getValue().getAsLong();
        if (m != null) for (var e : m.entrySet()) {
            if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) missed += e.getValue().getAsLong();
            else missed += 1;   // "unrecorded": a part the journal never had
        }
        return new long[] {kept, missed};
    }

    private static void add(JsonObject o, String key, long n) {
        if (n > 0) o.addProperty(key, n);
    }
}
