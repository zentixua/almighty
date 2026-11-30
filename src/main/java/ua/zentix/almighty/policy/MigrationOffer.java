package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feedback F17: the one line an existing install's owner gets, with numbers from this server's own record. While a world
 * stays on {@code legacy} (policy.toml version 1, today's questions), every command call the gate asked about or
 * refused is also decided by effect in the friends template and kept ({@code Effects.shadow}); this counts the
 * players' requests among them and how many would have run at once on that profile. Nothing switches by itself: the
 * owner clicks [Switch] (or types {@code /almighty profile <name>}). Pure, unit-tested.
 */
public final class MigrationOffer {
    private MigrationOffer() {}

    /** Players' requests asked about and refused today, how many of them would have run by effect, and whose. */
    public record Offer(int asked, int refused, int wouldRun, List<String> players) {
        public int total() {
            return asked + refused;
        }
    }

    /**
     * The offer from shadow records ({@code who} "<player> via <agent>", {@code today} asked or refused,
     * {@code by_effect.outcome}); null when no player's request met a question or a refusal.
     */
    public static Offer of(List<JsonObject> shadow) {
        int asked = 0, refused = 0, run = 0;
        Map<String, Integer> byPlayer = new LinkedHashMap<>();
        for (JsonObject o : shadow) {
            String who = o.has("who") ? o.get("who").getAsString() : "";
            int via = who.indexOf(" via ");
            // The agent's own calls (unasked) are not a player's friction.
            if (via <= 0) continue;
            String today = o.has("today") ? o.get("today").getAsString() : "";
            if (!today.equals("asked") && !today.equals("refused")) continue;
            if (today.equals("asked")) asked++;
            else refused++;
            byPlayer.merge(who.substring(0, via), 1, Integer::sum);
            JsonObject d = o.has("by_effect") && o.get("by_effect").isJsonObject() ? o.getAsJsonObject("by_effect") : null;
            if (d != null && d.has("outcome") && d.get("outcome").getAsString().equals("run")) run++;
        }
        if (asked + refused == 0) return null;
        List<String> players = new ArrayList<>(byPlayer.keySet());
        players.sort((a, b) -> byPlayer.get(b) - byPlayer.get(a));
        return new Offer(asked, refused, run, List.copyOf(players.subList(0, Math.min(3, players.size()))));
    }
}
