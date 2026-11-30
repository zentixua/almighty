package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Feedback F17, migration from the policy of version 1 to rights by profile. Old servers change nothing silently: a
 * version 1 {@code policy.toml} keeps today's meaning (a world without a profile is {@code legacy}); a fresh install
 * writes version 2, whose new worlds start on the template setup picks (F16). An existing install is offered the switch
 * in one owner line with numbers from its own audit: how often each player's requests were refused or asked, and how
 * many of those the template would have run (F4's shadow decision, written to the audit as {@code effect.shadow});
 * the owner's click switches the world ({@code /almighty migrate switch}). Pure: no game, no files.
 */
public final class Migration {
    private Migration() {}

    /** The audit method of a shadow decision line ({@code Audit.shadow}). */
    public static final String SHADOW = "effect.shadow";
    /** How far back the offer counts: the last day ("tonight" on a friends' server). */
    public static final long WINDOW_MS = 24L * 3_600_000;
    /** At most this many players are named in the line (the rest are in {@code /almighty migrate show}). */
    static final int NAMED = 3;

    /**
     * Whether a world new to Almighty starts on the template setup picks (F16): on a single-player game always, on a
     * dedicated server only when its policy is version 2 or newer. A version 1 install keeps today's rules
     * ({@code legacy}) for every world until the owner switches.
     */
    public static boolean startsOnTemplate(int policyVersion, boolean integrated, boolean freshWorld) {
        return freshWorld && (integrated || policyVersion >= 2);
    }

    /** One player's requests in the window: refused (by the policy or the game), asked, and how many would have run. */
    public record Count(UUID player, String name, int refused, int asked, int wouldRun) {
        public int total() {
            return refused + asked;
        }
    }

    /** The offer: per player, most first; {@code examples} the shadow lines that would have run (for {@code show}). */
    public record Offer(List<Count> players, List<JsonObject> examples) {
        public int refused() {
            return players.stream().mapToInt(Count::refused).sum();
        }

        public int asked() {
            return players.stream().mapToInt(Count::asked).sum();
        }

        public int wouldRun() {
            return players.stream().mapToInt(Count::wouldRun).sum();
        }

        public boolean empty() {
            return players.isEmpty();
        }
    }

    /**
     * Count {@code lines} (audit entries, any order) since {@code since}: a requester's call refused by the policy
     * ({@code outcome} policy) or by the game ({@code game_refused}) is refused, one waiting for a confirmation (202)
     * is asked; a shadow line saying the template would run it counts toward {@code wouldRun}. Owners' own requests
     * are left out (nothing changes for them). {@code names}: a requester's name, when the line has none.
     */
    public static Offer offer(Iterable<JsonObject> lines, Instant since, Set<UUID> owners, java.util.function.Function<UUID, String> names) {
        Map<UUID, int[]> counts = new LinkedHashMap<>();
        Map<UUID, String> named = new java.util.HashMap<>();
        List<JsonObject> examples = new ArrayList<>();
        for (JsonObject e : lines) {
            UUID who = uuid(e, "requester");
            if (who == null || owners.contains(who) || !after(e, since)) continue;
            String method = string(e, "method");
            String outcome = string(e, "outcome");
            if (e.has("player")) named.putIfAbsent(who, string(e, "player"));
            int[] c = counts.computeIfAbsent(who, k -> new int[3]);
            if (SHADOW.equals(method)) {
                // Only for a call that did not run today (refused, asked, game_refused).
                if ("run".equals(string(e, "by_effect")) && !"ran".equals(string(e, "today"))) {
                    c[2]++;
                    examples.add(e);
                }
            } else if ("policy".equals(outcome) || "game_refused".equals(outcome)) {
                c[0]++;
            } else if ("pending".equals(outcome)) {
                c[1]++;
            }
        }
        List<Count> out = new ArrayList<>();
        counts.forEach((id, c) -> {
            if (c[0] + c[1] == 0) return;
            String name = named.get(id);
            if (name == null) name = names.apply(id);
            // A shadow line is written only for a refused or asked call, so it never counts above them.
            out.add(new Count(id, name == null ? id.toString().substring(0, 8) : name, c[0], c[1], Math.min(c[2], c[0] + c[1])));
        });
        out.sort((a, b) -> b.total() - a.total());
        return new Offer(List.copyOf(out), List.copyOf(examples));
    }

    /** The players part of the owner's line: "ENOT was refused 5 times and asked 4 times" ("ENOT: отказ 5 раз, вопрос 4 раза"). */
    public static String who(Offer o, String lang) {
        boolean ru = lang != null && lang.startsWith("ru");
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < Math.min(NAMED, o.players().size()); i++) {
            Count c = o.players().get(i);
            List<String> bits = new ArrayList<>();
            if (c.refused() > 0) bits.add(ru ? "отказ " + times(c.refused(), true) : "refused " + times(c.refused(), false));
            if (c.asked() > 0) bits.add(ru ? "вопрос " + times(c.asked(), true) : "asked " + times(c.asked(), false));
            parts.add(c.name() + (ru ? ": " : " was ") + String.join(ru ? ", " : " and ", bits));
        }
        int more = o.players().size() - NAMED;
        if (more > 0) parts.add(ru ? "и ещё " + more : more + " more");
        return String.join("; ", parts);
    }

    private static String times(int n, boolean ru) {
        if (!ru) return n == 1 ? "once" : n + " times";
        int d = n % 10, h = n % 100;
        return n + (d >= 2 && d <= 4 && (h < 12 || h > 14) ? " раза" : " раз");
    }

    private static boolean after(JsonObject e, Instant since) {
        try {
            return !Instant.parse(string(e, "time")).isBefore(since);
        } catch (RuntimeException x) {
            return false;
        }
    }

    private static UUID uuid(JsonObject e, String key) {
        try {
            String s = string(e, key);
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException x) {
            return null;
        }
    }

    private static String string(JsonObject e, String key) {
        return e.get(key) instanceof com.google.gson.JsonPrimitive p ? p.getAsString() : null;
    }
}
