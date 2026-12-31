package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One rights table ({@link LiveTable} is the server's): the gate, the allowance by effect and the
 * quotas decide with it. A row grants or refuses one kind to someone, somewhere, or puts a question or an amount:
 * {@code who × agent × kind × where × how_much × grant × ask × source × until}. {@link #holds} is the one precedence:
 * <ol>
 * <li>hard rules outside the table: an owner holds every kind (no row can refuse an owner; the role is the requester's
 * capped by the agent's ceiling first, so an owner under an admin ceiling is an admin), content limits, deny list,
 * forgery, pause (callers);</li>
 * <li>rows that match the subject, the kind (exact or {@code *}), the place and the clock;</li>
 * <li>the most specific {@code where} wins (a zone over everywhere);</li>
 * <li>within it a refusal beats a grant;</li>
 * <li>no matching grant: refused (deny by default);</li>
 * <li>capped by the agent's ceiling: the same evaluation for the ceiling's role, unasked, with no place.</li>
 * </ol>
 * {@code how_much} rows ({@link #limits}): {@code rate} (counter, n, window: charged by the quota engine), {@code max} (a
 * threshold per call: the command level), {@code live} (state now: live mobs). A permission plugin's value for a player
 * stands above the rows of its counter.
 * <p>
 * Rows are indexed by kind once, at construction: an evaluation reads only the rows of its kinds and of {@code *}, and
 * builds no text. {@link #trace} explains a decision on request (the owner's {@code /almighty check}, refusals), never on
 * the hot path. Why not a policy engine (OPA, Cedar): neither runs in the server JVM without a native or WASM runtime
 * the mod would have to ship on every node, and the table's precedence is six lines.
 */
public final class RightsTable {
    private final List<Row> rows;
    /** Grant or refuse rows by kind ({@code *} under its own key). */
    private final Map<String, List<Row>> grants = new HashMap<>();
    /** Question rows (no grant) by kind. */
    private final Map<String, List<Row>> asks = new LinkedHashMap<>();
    /** Amount rows, each with its counter's key (built once here, not per evaluation). */
    private final List<Amount> amounts = new ArrayList<>();

    private record Amount(Row row, String key) {}

    /** The policy's zones (a live source's {@code almighty:zone} grants are read for these). */
    private final List<Policy.Zone> zones;
    /** Per-player values read at evaluation (a permission plugin); {@link Live#NONE} when the rows say everything. */
    private final Live live;

    /**
     * A source of rows read when a verified player's subject is evaluated, never compiled: a permission plugin's
     * answer for that player (LuckPerms, the loader's permission API), which may change at any time and exists for
     * every player the server knows. Each value stands for a row of that player:
     * {@code value} a grant or refusal of the kind everywhere, {@code valueIn} a grant wholly inside a zone (the dynamic
     * context {@code almighty:zone}), {@code quota} an hourly amount, {@code maxLevel} the command level. Null: no row.
     */
    public interface Live {
        Boolean value(UUID player, String kind);

        default boolean valueIn(UUID player, String kind, String zone) {
            return false;
        }

        default Integer quota(UUID player, String counter) {
            return null;
        }

        default Integer maxLevel(UUID player) {
            return null;
        }

        Live NONE = (p, k) -> null;
    }

    /** The source of every row a {@link Live} value stands for. */
    public static final String PLUGIN = "plugin";

    public RightsTable(List<Row> rows, Collection<Policy.Zone> zones, Live live) {
        this.zones = List.copyOf(zones);
        this.live = live;
        this.rows = List.copyOf(rows);
        for (Row r : this.rows) {
            if (r.grant() != null) grants.computeIfAbsent(r.kind(), k -> new ArrayList<>()).add(r);
            else if (r.ask() != null) asks.computeIfAbsent(r.kind(), k -> new ArrayList<>()).add(r);
            if (r.howMuch() != null) amounts.add(new Amount(r, r.howMuch().key()));
        }
    }

    public List<Row> rows() {
        return rows;
    }

    public List<Policy.Zone> zones() {
        return zones;
    }

    /** Who a row is about. */
    public sealed interface Who {
        boolean matches(Subject s);
    }

    /** Every role from {@code role} up (the ladder is cumulative). */
    public record AtLeast(Role role) implements Who {
        public boolean matches(Subject s) { return s.role().atLeast(role); }
    }

    /** Every role below {@code role} (zones, quotas: "below owner"). */
    public record Below(Role role) implements Who {
        public boolean matches(Subject s) { return !s.role().atLeast(role); }
    }

    /** An agent acting on its own initiative ({@code agent_may}). */
    public record Unasked() implements Who {
        public boolean matches(Subject s) { return s.player() == null && s.agent() != null; }
    }

    /**
     * Requests and unasked calls through one agent, from {@code role} up ({@code [agents.<name>]} rows).
     */
    public record ForAgent(String agent, Role role) implements Who {
        public boolean matches(Subject s) { return agent.equals(s.agent()) && s.role().atLeast(role); }
    }

    /**
     * Requests through one mind of an agent, from {@code role} up ({@code [agents.<agent>.minds.<mind>]}):
     * every mind runs under the host's agent, so this is how a row names one.
     */
    public record ForMind(String agent, String mind, Role role) implements Who {
        public boolean matches(Subject s) { return agent.equals(s.agent()) && mind.equals(s.mind()) && s.role().atLeast(role); }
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

    /**
     * Every place, above any zone: an agent's own {@code deny} holds wherever a zone grants the kind (an
     * {@code agent_may} arena, a plugin's zone grant), so a GM the owner restricted stays restricted in them.
     */
    public record Always() implements Where {
        public int rank() { return 2; }
        public boolean matches(Place p) { return true; }
    }

    /** A box meeting the zone (a deny reaches every call that touches it). */
    public record Meets(Policy.Zone z) implements Where {
        public int rank() { return 1; }
        public boolean matches(Place p) { return p != null && z.meets(p.dim(), p.lo(), p.hi()); }
    }

    /** A box wholly inside the zone (an arena's grant covers only work inside it). */
    public record Inside(Policy.Zone z) implements Where {
        public int rank() { return 1; }
        public boolean matches(Place p) { return p != null && z.holds(p.dim(), p.lo(), p.hi()); }
    }

    /** The box a call acts on (null where a call has no place). */
    public record Place(String dim, int[] lo, int[] hi) {}

    /** {@code type}: {@code rate} (n per window), {@code max} (per call), {@code live} (alive now). */
    public record HowMuch(String type, String counter, long n, long windowMs) {
        /** Its key in {@link #limits}: the counter alone for a {@code max}, else {@code <counter>@<window ms>}. */
        String key() {
            return type.equals("max") ? counter : counter + "@" + windowMs;
        }

        /** A {@code rate} row: whether {@code amount} more fits beside what was {@code used} in its window. */
        public boolean fits(long used, long amount) {
            return used + amount <= n;
        }

        /** An hourly quota (the policy's, a plugin's), not an owner's limit over a shorter window. */
        public boolean hourly() {
            return windowMs == RightsCompiler.HOUR;
        }
    }

    public enum Grant { ALLOW, REFUSE }

    /** A question: when the row's kind runs ({@code ON_ALLOW}) or when it is refused ({@code ON_REFUSE}), whom to ask. */
    public record Ask(String when, String whom) {
        public static final String ON_ALLOW = "on_allow", ON_REFUSE = "on_refuse";
    }

    /**
     * One row. {@code grant} null: the row only adds a question or an amount (it never grants). {@code until} 0: no end.
     * {@code verifiedOnly}: never for an unverified identity (grants and plugin values).
     */
    public record Row(Who who, String kind, Where where, HowMuch howMuch, Grant grant, Ask ask, String source, long until,
                      boolean verifiedOnly) {
        boolean live(long now) {
            return until == 0 || now < until;
        }

        /** Whether it is about {@code s} now, wherever it applies. */
        boolean about(Subject s, long now) {
            return who.matches(s) && live(now) && (!verifiedOnly || s.verified());
        }

        boolean matches(Subject s, Place p, long now) {
            return where.matches(p) && about(s, now);
        }

        public static Row allow(Who who, String kind, String source) {
            return new Row(who, kind, new Anywhere(), null, Grant.ALLOW, null, source, 0, false);
        }
    }

    /**
     * Who acts: the requester's role on the ladder capped by the agent's ceiling (the identity layer decides it: owners,
     * ops, presets, roles.json; an owner under an admin ceiling acts as an admin: zones and quotas apply), the player
     * (null: the agent unasked, at its floor), the agent, its ceiling and the player's own op level. {@code drop}: the
     * keys of the table a mind's opener took away, refused whatever any row says. {@code also}: others whose rights bound
     * this subject's too (a mind's turn carrying several people's words acts as all of them at once): a kind is allowed
     * only when every one of them is allowed it, and each amount is the smallest of theirs; owner shortcuts never skip
     * them. {@code mind}: the mind the call comes through (its rows, {@link ForMind}), or null.
     */
    public record Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel, Set<String> drop, List<Subject> also,
                          String mind) {
        public Subject {
            drop = drop == null ? Set.of() : Set.copyOf(drop);
            also = also == null ? List.of() : List.copyOf(also);
        }

        public Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel) {
            this(role, player, verified, agent, ceiling, opLevel, Set.of(), List.of(), null);
        }
    }

    /** What decides for an owner: no row is read. */
    private static final Row OWNER = Row.allow(new AtLeast(Role.OWNER), "*", "owner");
    /** A permission plugin's value for the player it was asked about. */
    private static final Row PLUGIN_ALLOWS = Row.allow(new Below(Role.OWNER), "*", PLUGIN);
    private static final Row PLUGIN_REFUSES = new Row(PLUGIN_ALLOWS.who(), "*", PLUGIN_ALLOWS.where(), null, Grant.REFUSE, null, PLUGIN, 0, true);

    private static boolean allows(Row by) {
        return by != null && by.grant() == Grant.ALLOW;
    }

    /** The row that decides {@code kind} before the ceiling, for {@code s} and everyone who bounds it too; null: none does. */
    private Row deciding(Subject s, String kind, Place p, long now) {
        Row own = alone(s, kind, p, now);
        if (!allows(own)) return own;
        for (Subject w : s.also()) {
            if (w.drop().contains(kind)) return null;
            Row theirs = alone(w, kind, p, now);
            if (!allows(theirs)) return theirs;
        }
        return own;
    }

    private Row alone(Subject s, String kind, Place p, long now) {
        if (s.role() == Role.OWNER) return OWNER;
        Row top = strongest(null, kind, s, p, now);
        // A "*" row is a profile's every effect kind (singleplayer's player); it never reaches a method (node:) kind,
        // whose rights are the nodes' own (an admin given "*" in a profile is not given engine), nor a content kind,
        // which only a row naming it lifts.
        if (!kind.startsWith(Node.KIND) && !CONTENT.contains(kind)) top = strongest(top, "*", s, p, now);
        if (s.player() == null || !s.verified() || live == Live.NONE) return top;
        Boolean v = live.value(s.player(), kind);
        if (v != null) top = stronger(top, v ? PLUGIN_ALLOWS : PLUGIN_REFUSES);
        if (p != null) {
            for (Policy.Zone z : zones) {
                if (z.holds(p.dim(), p.lo(), p.hi()) && live.valueIn(s.player(), kind, z.name())) {
                    top = stronger(top, new Row(PLUGIN_ALLOWS.who(), kind, new Inside(z), null, Grant.ALLOW, null, PLUGIN + " almighty:zone=" + z.name(), 0, true));
                }
            }
        }
        return top;
    }

    private Row strongest(Row top, String kind, Subject s, Place p, long now) {
        for (Row r : grants.getOrDefault(kind, List.of())) if (r.matches(s, p, now)) top = stronger(top, r);
        return top;
    }

    /** The more specific {@code where} of two matching rows; within it a refusal beats a grant. */
    private static Row stronger(Row top, Row r) {
        if (top == null) return r;
        int more = r.where().rank() - top.where().rank();
        return more > 0 || more == 0 && r.grant() == Grant.REFUSE && top.grant() == Grant.ALLOW ? r : top;
    }

    /**
     * The content kinds ({@code ContentLimits}): what the content limits refuse below the owner, each liftable by a
     * row that names it (a profile role's kinds; zones take none); no default row grants one and {@code *}
     * never reaches one.
     */
    public static final Set<String> CONTENT = Set.of("blocks.data", "blocks.never_build", "items.custom", "items.never_give",
            "items.spawn_egg", "summon.never_summon", "world.place", "loot.table", "entities.items", "execute.passengers",
            "content.unchecked", "speak.clicks", "others.claims", "packs.server_text");

    /**
     * Whether a grant row allows {@code kind} to the subject wholly inside zone {@code z} (an {@code agent_may} or a
     * plugin's {@code almighty:zone} grant), and the ceiling allows the kind. Denies are not read here: the gate marks
     * such a call and the method checks its exact box ({@code Gate.zone}), where a deny zone meeting that box refuses.
     */
    public boolean grantedIn(Subject s, String kind, Policy.Zone z, long now) {
        for (Subject w : s.also()) if (!grantedIn(w, kind, z, now)) return false;
        if (s.drop().contains(kind)) return false;
        if (s.role() == Role.OWNER) return true;
        if (!withinCeiling(s, kind, now)) return false;
        for (Row r : grants.getOrDefault(kind, List.of())) {
            if (r.grant() == Grant.ALLOW && r.where() instanceof Inside in && in.z().name().equals(z.name()) && r.about(s, now)) return true;
        }
        return s.player() != null && s.verified() && live != Live.NONE && live.valueIn(s.player(), kind, z.name());
    }

    /** The kind of an unclassified mod command. */
    public static final String MODS = "mods";

    /**
     * The decision for {@code kind} at {@code p} (null: no place): the rows allow it to the subject, to everyone who bounds
     * it and to its ceiling, and its opener did not drop it. Builds no text.
     */
    public boolean holds(Subject s, String kind, Place p, long now) {
        return !s.drop().contains(kind) && allows(deciding(s, kind, p, now)) && withinCeiling(s, kind, now);
    }

    /** As {@link #holds}, but an unclassified mod command is never refused by kind: a hard rule, not a row; its level is. */
    public boolean allows(Subject s, String kind, Place p, long now) {
        return kind.equals(MODS) || holds(s, kind, p, now);
    }

    private boolean withinCeiling(Subject s, String kind, long now) {
        return s.ceiling() == Role.OWNER || allows(alone(cap(s), kind, null, now));
    }

    /** Whether the subject's own rows allow {@code kind} at {@code p}, before the ceiling (a role's own answer). */
    public boolean own(Subject s, String kind, Place p, long now) {
        return allows(deciding(s, kind, p, now));
    }

    /**
     * The row that refuses {@code kind} to the subject at {@code p} because of where it is (a zone's deny), or null when
     * no such row decides (allowed, or refused for want of a grant anywhere).
     */
    public Row refusedHere(Subject s, String kind, Place p, long now) {
        Row by = deniedBy(s, kind, p, now);
        return by != null && by.where() instanceof Meets ? by : null;
    }

    /**
     * The row that refuses {@code kind} to the subject at {@code p} by an explicit refusal (a deny: an agent's, a zone's,
     * the owner's), or null when it is allowed or refused only for want of a grant. A person's consent never
     * reaches past such a row.
     */
    public Row deniedBy(Subject s, String kind, Place p, long now) {
        Row by = deciding(s, kind, p, now);
        return allows(by) ? null : by;
    }

    /**
     * Every compiled row that applies to {@code s} now (its who matches, not expired), for {@code kind} and {@code *}
     * when given, wherever it applies ({@link RightsView}). In the table's order.
     */
    public List<Row> applying(Subject s, String kind, long now) {
        return applying(s, kind, now, rows);
    }

    /** The kinds a permission plugin says something of for {@code s} by name, in the order of the nodes and the effect kinds. */
    List<String> pluginKinds(Subject s) {
        List<String> out = new ArrayList<>();
        if (s.player() == null || !s.verified() || live == Live.NONE) return out;
        for (Node n : Node.values()) if (live.value(s.player(), n.kind()) != null) out.add(n.kind());
        for (String k : ua.zentix.almighty.policy.Nodes.KIND_NODES) if (live.value(s.player(), k) != null) out.add(k);
        return out;
    }

    boolean pluginAllows(Subject s, String kind) {
        return Boolean.TRUE.equals(live.value(s.player(), kind));
    }

    private static List<Row> applying(Subject s, String kind, long now, List<Row> rows) {
        List<Row> out = new ArrayList<>();
        for (Row r : rows) {
            if (!r.about(s, now)) continue;
            // As evaluation reads them: "*" never reaches a method (node:) kind.
            if (kind != null && !r.kind().equals(kind) && !(r.kind().equals("*") && !kind.startsWith(Node.KIND))) continue;
            out.add(r);
        }
        return out;
    }

    /**
     * The keys of every ask row with this {@code when} and {@code whom}, whoever they are for (the owner's
     * {@code confirm_first} and {@code ask_admin} lists, read back from the column; {@code *} for every kind).
     */
    public Set<String> askKeys(String when, String whom) {
        Set<String> out = new LinkedHashSet<>();
        for (var e : asks.entrySet()) {
            for (Row r : e.getValue()) if (r.ask().when().equals(when) && r.ask().whom().equals(whom)) out.add(e.getKey());
        }
        return out;
    }

    /** The questions rows of {@code kind} put to the subject at {@code p} when it runs ({@code ON_ALLOW}) or is refused. */
    public Set<String> asks(Subject s, String kind, String when, Place p, long now) {
        Set<String> out = new LinkedHashSet<>();
        for (String k : List.of(kind, "*")) {
            for (Row r : asks.getOrDefault(k, List.of())) if (r.ask().when().equals(when) && r.matches(s, p, now)) out.add(r.ask().whom());
        }
        return out;
    }

    /** The subject the ceiling caps with: the ceiling's role, unasked, no place (a role's rights, not a player's). */
    static Subject cap(Subject s) {
        // The agent and the mind stay: their own rows bound what its ceiling's role may do through them.
        return new Subject(s.ceiling(), null, true, s.agent(), s.ceiling(), 0, Set.of(), List.of(), s.mind());
    }

    /** Why: one line per kind naming the deciding row of the subject and of the ceiling (built only when asked). */
    public List<String> trace(Subject s, Set<String> kinds, Place p, long now) {
        List<String> out = new ArrayList<>();
        Subject c = cap(s);
        for (String k : kinds) out.add(k + ": " + why(s, deciding(s, k, p, now)) + "; ceiling " + why(c, deciding(c, k, null, now)));
        return out;
    }

    private static String why(Subject s, Row by) {
        if (s.role() == Role.OWNER) return "owner";
        if (by == null) return "no row";
        return (allows(by) ? "allowed by " : "refused by ") + by.source();
    }

    /**
     * The amounts of the subject by {@link HowMuch#key}: per counter the first matching row, of {@code max} rows the
     * largest, and above them a permission plugin's own value for the player; of several who bound one call the smallest.
     */
    public Map<String, HowMuch> limits(Subject s, long now) {
        Map<String, HowMuch> out = limitsAlone(s, now);
        for (Subject w : s.also()) {
            // A counter only one of them has a limit on keeps that limit.
            limitsAlone(w, now).forEach((key, theirs) -> out.merge(key, theirs, (a, b) -> b.n() < a.n() ? b : a));
        }
        return out;
    }

    private Map<String, HowMuch> limitsAlone(Subject s, long now) {
        Map<String, HowMuch> out = new LinkedHashMap<>();
        for (Amount a : amounts) {
            if (a.row().about(s, now)) out.merge(a.key(), a.row().howMuch(), (old, h) -> h.type().equals("max") && h.n() > old.n() ? h : old);
        }
        if (s.player() == null || !s.verified() || live == Live.NONE) return out;
        for (String c : QUOTAS) {
            Integer v = live.quota(s.player(), c);
            if (v != null) put(out, new HowMuch("rate", c.replace('_', '.'), Math.max(0, v), RightsCompiler.HOUR));
        }
        Integer max = live.maxLevel(s.player());
        if (max != null) put(out, new HowMuch("max", "level", Math.min(3, Math.max(0, max)), 0));
        return out;
    }

    private static void put(Map<String, HowMuch> into, HowMuch h) {
        into.put(h.key(), h);
    }

    /** The hourly counters a permission plugin may set per player ({@code almighty.quota.<counter>}). */
    public static final List<String> QUOTAS = List.of("give_items", "build_blocks", "summons");
}
