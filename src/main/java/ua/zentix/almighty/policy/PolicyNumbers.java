package ua.zentix.almighty.policy;

import com.electronwill.nightconfig.core.Config;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The numbers of {@code policy.toml}, {@code [quotas]} and {@code [defaults]}: one row each in {@link Key}, read, checked and
 * compared by that row, and {@code kinds}: how often an hour an effect kind may be done ({@link Taken#COUNTED}; none: no bound) (principle 2: "every number in the mod is either an owner's default or protection of the
 * server from crashing"). Stability caps that protect the server (the hard script deadline, chunk and command caps, rules'
 * self-disable) are not here; they are listed in docs/reference/policy.md.
 */
public record PolicyNumbers(Map<Key, Double> values, Map<String, Long> kinds) {
    public static final String QUOTAS = "quotas", DEFAULTS = "defaults";

    /** The agent's ceiling when the file sets none, in worker's shares: room for a dispatcher and its workers at full pace. */
    static final int AGENT_FACTOR = 20;

    /** Which way a change lets agents or players do more (a grant, {@link PolicyEdits}). */
    private enum Wider {
        MORE, LESS,
        /** More, and 0 is no limit at all. */
        MORE_OR_ZERO;

        double openness(double v) {
            return this == LESS ? -v : this == MORE_OR_ZERO && v == 0 ? Double.POSITIVE_INFINITY : v;
        }
    }

    /** One number; its key in the file is its name in lower case. */
    public enum Key {
        /** Blocks one player's requests may build per hour below owner. */
        BUILD_BLOCKS(50_000, Wider.MORE),
        GIVE_ITEMS(128, Wider.MORE),
        /** Entities one player's requests may summon per hour below owner, on every path ({@code summon}, {@code execute summon}). */
        SUMMONS(300, Wider.MORE),
        /** Minutes an agent's bots may be online per hour when spawned below owner. */
        BOT_MINUTES(240, Wider.MORE),
        /** Bridge calls a minute of each worker of an agent (VISION V21: one token may carry many workers). */
        CALLS_PER_MINUTE(1200, Wider.MORE_OR_ZERO),
        /** Of all its workers together; absent: {@link #AGENT_FACTOR} times the worker's. */
        AGENT_CALLS_PER_MINUTE(1200 * AGENT_FACTOR, Wider.MORE_OR_ZERO),

        /** How long a script call below the owner may run, ms (the owner's own run up to 10 s). */
        SCRIPT_MS_BELOW_OWNER(50, 1, 10_000, Wider.MORE),
        /** A rule's per-tick time budget below the owner, ms. */
        RULE_BUDGET_MS_BELOW_OWNER(2.5, 0.1, 50, Wider.MORE),
        /** How long a rule made below the owner lives at most, days. */
        RULE_TTL_DAYS_BELOW_OWNER(7, 1, 365, Wider.MORE),
        /** Rules on the server at once. */
        MAX_RULES(100, 1, 1000, Wider.MORE),
        /** Timers one mind may have waiting for someone without the right to rules (each wakes it once: a turn of the model). */
        MAX_TIMERS_PER_MIND(5, 0, 100, Wider.MORE),
        /** Prepared areas one agent may hold at once. */
        MAX_AREAS_PER_AGENT(16, 1, 256, Wider.MORE),
        /** How long a player's chat stays addressed after the GM addressed or answered them. */
        CONVERSATION_SECONDS(180, 0, 3600, Wider.MORE),
        /** Requests put to the admins per hour (all players). */
        ADMIN_ASKS_PER_HOUR(20, 0, 1000, Wider.MORE),
        /** One admin request per player in this many minutes. */
        ADMIN_ASK_MINUTES(10, 0, 1440, Wider.LESS),
        /** Direct chat questions to one admin per {@link #ADMIN_ASK_MINUTES}. */
        DIRECT_ASKS_PER_ADMIN(3, 0, 100, Wider.MORE),
        /** The owner's one-line asks per decider per hour. */
        OWNER_ASKS_PER_HOUR(6, 0, 100, Wider.MORE),
        /** The admins' quiet digest line at most every so many minutes. */
        DIGEST_MINUTES(10, 1, 1440, Wider.LESS),
        /** The house norms' length, characters: they go beside every addressed events page, so longer is more of the agent's context. */
        NORMS_MAX_CHARS(1000, 100, 8000, Wider.MORE),
        /** Files the game masters may keep in their tree, the server's and the world's together: the world's disk. */
        MAX_FILES(2000, 1, 100_000, Wider.MORE);

        final String section, key = name().toLowerCase(Locale.ROOT);
        final double fallback, min, max;
        final Wider wider;

        /** A quota: any number from 0, its fraction dropped. */
        Key(double fallback, Wider wider) {
            this(QUOTAS, fallback, 0, Long.MAX_VALUE, wider);
        }

        /** A default within its range. */
        Key(double fallback, double min, double max, Wider wider) {
            this(DEFAULTS, fallback, min, max, wider);
        }

        Key(String section, double fallback, double min, double max, Wider wider) {
            this.section = section;
            this.fallback = fallback;
            this.min = min;
            this.max = max;
            this.wider = wider;
        }

        /** What a value of it must be, as a refusal says it. */
        private String range() {
            if (section.equals(QUOTAS)) return "a number, 0 or more";
            return this == RULE_BUDGET_MS_BELOW_OWNER ? "a number from " + min + " to " + max
                    : "a whole number from " + (long) min + " to " + (long) max;
        }

        /** The file's value, or null when it is not one. */
        private Double read(Object given) {
            if (!(given instanceof Number n)) return null;
            double v = section.equals(QUOTAS) ? n.longValue() : n.doubleValue();
            return v < min || v > max || v != n.longValue() && this != RULE_BUDGET_MS_BELOW_OWNER ? null : (Double) v;
        }
    }

    /** Every number at its default. */
    public static final PolicyNumbers DEFAULT = new PolicyNumbers(Arrays.stream(Key.values()).collect(Collectors.toMap(k -> k, k -> k.fallback)), Map.of());

    public PolicyNumbers {
        values = Map.copyOf(values);
        kinds = Map.copyOf(kinds);
    }

    private static volatile PolicyNumbers live = DEFAULT;

    /** The server's number now (set with the policy; unit tests and pure classes read {@link #DEFAULT}'s). */
    public static long live(Key k) {
        return live.get(k);
    }

    /** As {@link #live}, with its fraction. */
    public static double liveDecimal(Key k) {
        return live.values.get(k);
    }

    static void use(PolicyNumbers n) {
        live = n;
    }

    public long get(Key k) {
        return values.get(k).longValue();
    }

    /** The keys of one table, as the parser accepts them. */
    public static Set<String> keys(String section) {
        return Arrays.stream(Key.values()).filter(k -> k.section.equals(section)).map(k -> k.key).collect(Collectors.toSet());
    }

    /** Both tables of the file; every mistake is named with its key. */
    static PolicyNumbers parse(Config file, List<String> errors) {
        Map<Key, Double> out = new EnumMap<>(Key.class);
        Map<String, Long> kinds = new HashMap<>();
        for (String section : List.of(QUOTAS, DEFAULTS)) {
            Object given = file.get(section);
            Config t = given instanceof Config c ? c : Config.inMemory();
            if (given != null && t != given) errors.add(section + ": a table [" + section + "]");
            Set<String> known = keys(section);
            for (Config.Entry e : t.entrySet()) {
                if (known.contains(e.getKey())) continue;
                String why = section.equals(QUOTAS) ? Taken.notCounted(e.getKey()) : "unknown key " + e.getKey();
                if (why != null) errors.add(section + ": " + why);
                else if (e.<Object>getValue() instanceof Number n && n.longValue() >= 0) kinds.put(e.getKey(), n.longValue());
                else errors.add(section + ".\"" + e.getKey() + "\": a number, 0 or more");
            }
            for (Key k : Key.values()) {
                if (!k.section.equals(section)) continue;
                Object v = t.get(k.key);
                Double read = k.read(v);
                if (v != null && read == null) errors.add(section + "." + k.key + ": " + k.range());
                out.put(k, read != null ? read
                        : k == Key.AGENT_CALLS_PER_MINUTE ? out.get(Key.CALLS_PER_MINUTE) * AGENT_FACTOR : k.fallback);
            }
        }
        return new PolicyNumbers(out, kinds);
    }

    /** Whether any number of {@code section} lets agents or players do more than in {@code old}. */
    boolean wider(PolicyNumbers old, String section) {
        // A bound on a kind that is raised or gone.
        if (section.equals(QUOTAS) && old.kinds.entrySet().stream().anyMatch(e -> kinds.getOrDefault(e.getKey(), Long.MAX_VALUE) > e.getValue())) return true;
        return values.keySet().stream().anyMatch(k -> k.section.equals(section)
                && k.wider.openness(values.get(k)) > k.wider.openness(old.values.get(k)));
    }
}
