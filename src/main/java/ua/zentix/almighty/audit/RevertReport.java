package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;

/**
 * What one revert actually did (E3.8, ADR-2): {@code restored} (put back), {@code kept} (left as it is because it changed
 * since: a conflict, a player's later items, a summoned entity a player dressed, a killed mob whose drops were taken)
 * and {@code missed} (not reached now or never recorded: an unloaded chunk, an offline player, a block whose mod is
 * gone, what the journal does not record), each by part, from the revert result's own fields and its block jobs. The
 * kind's {@code undoable} says what an undo can restore; this says what this one did, since coverage also depends on the
 * runtime. Blocks whose jobs have not finished yet are {@code pending}. Pure: unit-tested without a server.
 */
public final class RevertReport {
    private RevertReport() {}

    /**
     * @param result   the revert's result ({@code entities}, {@code killed}, {@code moved}, {@code players}, {@code globals},
     *                 {@code block_entities}, {@code skipped}, {@code incomplete}, {@code positions})
     * @param jobs     its block jobs' descriptions, in any order
     * @param partial  the journal's reason the change is only partly recorded ({@code truncated}, {@code unrecorded},
     *                 {@code failed}); null if whole
     */
    public static JsonObject of(JsonObject result, List<JsonObject> jobs, String partial) {
        JsonObject restored = new JsonObject(), kept = new JsonObject(), missed = new JsonObject(), pending = new JsonObject();
        long positions = num(result, "positions");
        if (positions > 0) {
            long back = 0, conflicts = 0, done = 0;
            boolean finished = !jobs.isEmpty();
            for (JsonObject j : jobs) {
                back += num(j, "changed") + num(j, "unchanged");
                conflicts += num(j, "conflicts");
                done += num(j, "done");
                String state = j.has("state") ? j.get("state").getAsString() : "";
                if (!state.equals("done") && !state.equals("failed") && !state.equals("cancelled")) finished = false;
            }
            add(restored, "blocks", back);
            add(kept, "blocks", conflicts);
            // A piece that failed or was stopped leaves its positions as they are now.
            if (finished) add(missed, "blocks", positions - done);
            else add(pending, "blocks", positions - back - conflicts);
        }
        add(missed, "blocks_of_missing_mods", num(result, "skipped"));
        JsonObject e = obj(result, "entities");
        add(restored, "summoned_removed", num(e, "removed"));
        add(kept, "summoned", num(e, "kept"));
        add(missed, "summoned", num(e, "missing"));
        JsonObject k = obj(result, "killed");
        add(restored, "killed", num(k, "restored"));
        add(kept, "killed", num(k, "kept"));
        // One that stands already (brought back before): left as it is.
        add(kept, "killed_alive", num(k, "alive"));
        add(missed, "killed", num(k, "unloaded") + num(k, "failed"));
        // Entities it moved or rewrote (G53): kept when moved or changed since.
        JsonObject mv = obj(result, "moved");
        add(restored, "entities_moved", num(mv, "restored"));
        add(kept, "entities_moved", num(mv, "kept"));
        add(missed, "entities_moved", num(mv, "missing") + num(mv, "failed"));
        if (result.get("players") instanceof JsonArray players) {
            long back = 0, conflicts = 0;
            for (JsonElement p : players) {
                if (!(p instanceof JsonObject o)) continue;
                back += num(o, "restored");
                conflicts += num(o, "conflicts");
            }
            add(restored, "player_parts", back);
            add(kept, "player_parts", conflicts);
        }
        if (result.get("incomplete") instanceof JsonArray offline) add(missed, "players_offline", offline.size());
        JsonObject g = obj(result, "globals");
        if (g.get("restored") instanceof JsonArray a) add(restored, "globals", a.size());
        if (g.get("conflicts") instanceof JsonArray a) add(kept, "globals", a.size());
        JsonObject be = obj(result, "block_entities");
        add(restored, "block_entities", num(be, "restored"));
        add(kept, "block_entities", num(be, "conflicts"));
        add(missed, "block_entities", num(be, "unloaded"));
        if (partial != null) missed.addProperty("unrecorded", partial);
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        out.add("kept", kept);
        out.add("missed", missed);
        if (!pending.isEmpty()) out.add("pending", pending);
        return out;
    }

    /**
     * G123: how many things a finished revert left as they are ({@code kept}: changed since) and could not reach
     * ({@code missed}: unloaded, offline, a gone mod, not recorded), for the one line the player who asked is told.
     */
    public static long[] left(JsonObject report) {
        long kept = 0, missed = 0;
        for (var e : obj(report, "kept").entrySet()) if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) kept += e.getValue().getAsLong();
        for (var e : obj(report, "missed").entrySet()) {
            if (e.getValue().isJsonPrimitive() && e.getValue().getAsJsonPrimitive().isNumber()) missed += e.getValue().getAsLong();
            else missed += 1;   // "unrecorded": a part the journal never had
        }
        return new long[] {kept, missed};
    }

    private static void add(JsonObject o, String key, long n) {
        if (n > 0) o.addProperty(key, n);
    }

    private static JsonObject obj(JsonObject o, String key) {
        return o.get(key) instanceof JsonObject x ? x : new JsonObject();
    }

    private static long num(JsonObject o, String key) {
        JsonElement v = o.get(key);
        return v != null && v.isJsonPrimitive() && v.getAsJsonPrimitive().isNumber() ? v.getAsLong() : 0;
    }
}
