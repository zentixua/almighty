package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * SPIKE (Q1, vision layer 2; not wired): one rights table. A row grants or refuses one kind to someone, somewhere, up to
 * an amount, and may carry a question; {@link #evaluate} is the one precedence:
 * <ol>
 * <li>hard rules outside the table: an owner holds every kind (no row can refuse an owner), content limits, deny list,
 * forgery, pause (callers);</li>
 * <li>rows that match the subject, the kind (exact or {@code *}), the place and the clock;</li>
 * <li>the most specific {@code where} wins (a zone over everywhere);</li>
 * <li>within it a refusal beats a grant;</li>
 * <li>no matching grant: refused (deny by default);</li>
 * <li>capped by the agent's ceiling: the same evaluation for the ceiling's role, unasked, with no place.</li>
 * </ol>
 * {@code how_much} rows: {@code rate} (counter, n, window: charged by the quota engine), {@code max} (a threshold per
 * call: the command level), {@code live} (state now: live mobs). The most specific {@code who} wins per counter.
 */
public record RightsTable(List<Row> rows) {

    /** Who a row is about. */
    public sealed interface Who {
        /** Higher is more specific. */
        int rank();

        boolean matches(Subject s);
    }

    /** Every role from {@code role} up (the ladder is cumulative). */
    public record AtLeast(Role role) implements Who {
        public int rank() { return 1; }
        public boolean matches(Subject s) { return s.role().atLeast(role); }
    }

    /** Every role below {@code role} (zones, quotas: "below owner"). */
    public record Below(Role role) implements Who {
        public int rank() { return 1; }
        public boolean matches(Subject s) { return !s.role().atLeast(role); }
    }

    /** One verified player (a permission plugin's explicit value). */
    public record Player(UUID id) implements Who {
        public int rank() { return 3; }
        public boolean matches(Subject s) { return s.verified() && id.equals(s.player()); }
    }

    /** An agent acting on its own initiative ({@code agent_may}); {@code null}: any agent. */
    public record Unasked(String agent) implements Who {
        public int rank() { return 2; }
        public boolean matches(Subject s) { return s.player() == null && s.agent() != null && (agent == null || agent.equals(s.agent())); }
    }

    /** Where a row applies. */
    public sealed interface Where {
        int rank();

        boolean matches(Place p);
    }

    public record Anywhere() implements Where {
        public int rank() { return 0; }
        public boolean matches(Place p) { return true; }
    }

    /** A box meeting the zone (a deny reaches every call that touches it). */
    public record Meets(Zone z) implements Where {
        public int rank() { return 1; }
        public boolean matches(Place p) { return p != null && z.meets(p); }
    }

    /** A box wholly inside the zone (an arena's grant covers only work inside it). */
    public record Inside(Zone z) implements Where {
        public int rank() { return 1; }
        public boolean matches(Place p) { return p != null && z.holds(p); }
    }

    public record Zone(String name, String dim, int[] lo, int[] hi) {
        boolean meets(Place p) {
            if (!dim.equals(p.dim())) return false;
            for (int a = 0; a < 3; a++) if (p.hi()[a] < Math.min(lo[a], hi[a]) || p.lo()[a] > Math.max(lo[a], hi[a])) return false;
            return true;
        }

        boolean holds(Place p) {
            if (!dim.equals(p.dim())) return false;
            for (int a = 0; a < 3; a++) if (p.lo()[a] < Math.min(lo[a], hi[a]) || p.hi()[a] > Math.max(lo[a], hi[a])) return false;
            return true;
        }
    }

    public record Place(String dim, int[] lo, int[] hi) {}

    /** {@code kind}: {@code rate} (n per window), {@code max} (per call), {@code live} (alive now). {@code n < 0}: "the player's own". */
    public record HowMuch(String type, String counter, long n, long windowMs) {}

    public enum Grant { ALLOW, REFUSE }

    /** A question: when the row's kind runs ({@code ON_ALLOW}) or when it is refused ({@code ON_REFUSE}), whom to ask. */
    public record Ask(String when, String whom) {
        public static final String ON_ALLOW = "on_allow", ON_REFUSE = "on_refuse";
    }

    /**
     * One row. {@code grant} null: the row only adds a question or an amount (it never grants). {@code verifiedOnly}:
     * never for an unverified identity (grants and plugin values).
     */
    public record Row(Who who, String kind, Where where, HowMuch howMuch, Grant grant, Ask ask, String source, long until,
                      boolean verifiedOnly) {
        boolean live(long now) {
            return until == 0 || now < until;
        }

        boolean matches(Subject s, String k, Place p, long now) {
            return (kind.equals(k) || kind.equals("*")) && who.matches(s) && where.matches(p) && live(now) && (!verifiedOnly || s.verified());
        }

        public static Row allow(Who who, String kind, String source) {
            return new Row(who, kind, new Anywhere(), null, Grant.ALLOW, null, source, 0, false);
        }
    }

    /**
     * Who acts: the requester's role on the ladder capped by the agent's ceiling (the identity layer decides it: owners,
     * ops, presets, roles.json; an owner under an admin ceiling acts as an admin: zones and quotas apply), the player (null: the agent unasked, at its floor), the agent, its ceiling, the player's own op level.
     */
    public record Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel) {}

    public record Verdict(boolean allowed, Set<String> missing, int level, List<String> questions, Map<String, HowMuch> limits,
                          List<String> trace) {}

    /** The decision for one kind, before the ceiling. */
    record One(boolean allowed, List<String> questions, String why) {}

    /**
     * Today's quirk, for the differential only: the ceiling is checked against node defaults, so an owner's grant to a
     * role never reaches an agent whose ceiling is that role (Gate.Rights.holds). Off: the table's own semantics.
     */
    public static boolean CAP_IGNORES_GRANTS = Boolean.getBoolean("q1.capIgnoresGrants");

    One one(Subject s, String kind, Place p, long now) {
        List<Row> m = new ArrayList<>();
        boolean cap = s.agent() == null && s.player() == null;
        for (Row r : rows) {
            if (r.grant == null || !r.matches(s, kind, p, now)) continue;
            if (cap && CAP_IGNORES_GRANTS && r.source.startsWith("grant") && kind.startsWith("node:")) continue;
            m.add(r);
        }
        List<String> asks = new ArrayList<>();
        if (s.role() == Role.OWNER) {
            for (Row r : rows) if (r.grant == null && r.ask != null && r.ask.when().equals(Ask.ON_ALLOW) && r.matches(s, kind, p, now)) asks.add(r.ask.whom());
            return new One(true, asks, "owner");
        }
        if (m.isEmpty()) return refusedAsks(s, kind, p, now, "no row");
        int where = m.stream().mapToInt(r -> r.where.rank()).max().orElse(0);
        List<Row> top = m.stream().filter(r -> r.where.rank() == where).toList();
        for (Row r : top) if (r.grant == Grant.REFUSE) return refusedAsks(s, kind, p, now, "refused by " + r.source);
        for (Row r : rows) if (r.grant == null && r.ask != null && r.ask.when().equals(Ask.ON_ALLOW) && r.matches(s, kind, p, now)) asks.add(r.ask.whom());
        return new One(true, asks, "allowed by " + top.get(0).source);
    }

    private One refusedAsks(Subject s, String kind, Place p, long now, String why) {
        List<String> asks = new ArrayList<>();
        for (Row r : rows) if (r.grant == null && r.ask != null && r.ask.when().equals(Ask.ON_REFUSE) && r.matches(s, kind, p, now)) asks.add(r.ask.whom());
        return new One(false, asks, why);
    }

    /** The subject the ceiling caps with: the ceiling's role, unasked, no place (a role's rights, not a player's). */
    static Subject cap(Subject s) {
        return new Subject(s.ceiling(), null, true, null, s.ceiling(), 0);
    }

    public Verdict evaluate(Subject s, Set<String> kinds, Place p, long now) {
        Set<String> missing = new LinkedHashSet<>();
        Set<String> questions = new LinkedHashSet<>();
        List<String> trace = new ArrayList<>();
        Subject c = cap(s);
        for (String k : kinds) {
            One own = one(s, k, p, now);
            One ceil = one(c, k, null, now);
            trace.add(k + ": " + own.why() + "; ceiling " + ceil.why());
            if (!own.allowed() || !ceil.allowed()) {
                missing.add(k);
                questions.addAll(own.questions());
            } else {
                questions.addAll(own.questions());
            }
        }
        Map<String, HowMuch> limits = limits(s, kinds, p, now);
        int level = Math.max(levelOf(s, limits), s.opLevel());
        // The ceiling caps the level by its vanilla level only (today's Decide.power), not by the ceiling role's max_level.
        level = Math.min(level, s.ceiling().commandLevel());
        // An unclassified mod command runs at the player's own level (design 2.5): a hard rule, not a row.
        if (kinds.contains("mods")) level = Math.min(s.opLevel(), s.ceiling().commandLevel());
        return new Verdict(missing.isEmpty(), missing, level, List.copyOf(questions), limits, trace);
    }

    private static int levelOf(Subject s, Map<String, HowMuch> limits) {
        if (s.role() == Role.OWNER) return 4;
        HowMuch h = limits.get("level");
        return h == null ? 0 : (int) h.n();
    }

    /** Per counter, the most specific matching amount row (who, then where). */
    public Map<String, HowMuch> limits(Subject s, Set<String> kinds, Place p, long now) {
        Map<String, Row> best = new LinkedHashMap<>();
        for (Row r : rows) {
            if (r.howMuch == null || !r.who.matches(s) || !r.where.matches(p) || !r.live(now) || r.verifiedOnly && !s.verified()) continue;
            if (!r.kind.equals("*") && !kinds.contains(r.kind)) continue;
            String key = r.howMuch.counter() + "@" + r.howMuch.windowMs();
            Row old = best.get(key);
            if (old == null || rank(r) > rank(old) || rank(r) == rank(old) && r.howMuch.type().equals("max") && r.howMuch.n() > old.howMuch.n()) best.put(key, r);
        }
        Map<String, HowMuch> out = new LinkedHashMap<>();
        best.forEach((k, r) -> out.put(r.howMuch.type().equals("max") ? r.howMuch.counter() : k, r.howMuch));
        return out;
    }

    private static int rank(Row r) {
        return r.where.rank() * 10 + r.who.rank();
    }
}
