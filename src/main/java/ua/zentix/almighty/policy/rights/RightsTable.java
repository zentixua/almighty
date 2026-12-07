package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Role;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One rights table (vision layer 2, ADR-1; E2.2: the gate, the allowance by effect and the quotas decide with it,
 * {@link LiveTable}). A row grants or refuses one
 * kind to someone, somewhere, up to an amount, and may carry a question: {@code who × agent × kind × where × how_much ×
 * grant × ask × source × until}. {@link #evaluate} is the one precedence:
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
 * {@code how_much} rows: {@code rate} (counter, n, window: charged by the quota engine), {@code max} (a threshold per
 * call: the command level), {@code live} (state now: live mobs). The most specific {@code who} (then {@code where})
 * wins per counter.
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
    /** Amount rows by kind, each with its counter key (built once here, not per evaluation). */
    private final Map<String, List<Amount>> amounts = new HashMap<>();

    private record Amount(Row row, String key) {}

    /** The zones the rows name (a live source's {@code almighty:zone} grants are read for these). */
    private final List<Zone> zones;
    /** Per-player values read at evaluation (a permission plugin); {@link Live#NONE} when the rows say everything. */
    private final Live live;

    /**
     * A source of rows read when a verified player's subject is evaluated, never compiled (E2.2): a permission plugin's
     * answer for that player (LuckPerms, the loader's permission API), which may change at any time and exists for
     * every player the server knows. Each value is a row of that player ({@link Player}, the most specific {@code who}):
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

    public RightsTable(List<Row> rows) {
        this(rows, List.of(), Live.NONE);
    }

    public RightsTable(List<Row> rows, List<Zone> zones, Live live) {
        this.zones = List.copyOf(zones);
        this.live = live;
        this.rows = List.copyOf(rows);
        for (Row r : this.rows) {
            if (r.grant() != null) grants.computeIfAbsent(r.kind(), k -> new ArrayList<>()).add(r);
            else if (r.ask() != null) asks.computeIfAbsent(r.kind(), k -> new ArrayList<>()).add(r);
            if (r.howMuch() != null) {
                amounts.computeIfAbsent(r.kind(), k -> new ArrayList<>()).add(new Amount(r, r.howMuch().counter() + "@" + r.howMuch().windowMs()));
            }
        }
    }

    public List<Row> rows() {
        return rows;
    }

    public List<Zone> zones() {
        return zones;
    }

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

    /**
     * Requests and unasked calls through one agent, from {@code role} up (E2.11: {@code [agents.<name>]} rows): more
     * specific than a role row, less than one player's.
     */
    public record ForAgent(String agent, Role role) implements Who {
        public int rank() { return 2; }
        public boolean matches(Subject s) { return agent.equals(s.agent()) && s.role().atLeast(role); }
    }

    /**
     * Requests through one mind of an agent, from {@code role} up (06.12 P1: {@code [agents.<agent>.minds.<mind>]}):
     * every mind runs under the host's agent, so this is how a row names one. As specific as an agent's row.
     */
    public record ForMind(String agent, String mind, Role role) implements Who {
        public int rank() { return 2; }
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
     * Every place, above any zone (E2.11): an agent's own {@code deny} holds wherever a zone grants the kind (an
     * {@code agent_may} arena, a plugin's zone grant), so a GM the owner restricted stays restricted in them.
     */
    public record Always() implements Where {
        public int rank() { return 2; }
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

    /** A zone's box (corners in any order) in one dimension. */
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

    /** The zone's own box as a place (corners ordered). */
    public static Place box(Zone z) {
        int[] lo = new int[3], hi = new int[3];
        for (int a = 0; a < 3; a++) {
            lo[a] = Math.min(z.lo()[a], z.hi()[a]);
            hi[a] = Math.max(z.lo()[a], z.hi()[a]);
        }
        return new Place(z.dim(), lo, hi);
    }

    /** The box a call acts on (null where a call has no place). */
    public record Place(String dim, int[] lo, int[] hi) {}

    /** {@code type}: {@code rate} (n per window), {@code max} (per call), {@code live} (alive now). */
    public record HowMuch(String type, String counter, long n, long windowMs) {
        /** A {@code rate} row: whether {@code amount} more fits beside what was {@code used} in its window. */
        public boolean fits(long used, long amount) {
            return used + amount <= n;
        }

        /** An hourly quota (the policy's, a plugin's), not an owner's limit over a shorter window (F9). */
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

        boolean matches(Subject s, Place p, long now) {
            return who.matches(s) && where.matches(p) && live(now) && (!verifiedOnly || s.verified());
        }

        public static Row allow(Who who, String kind, String source) {
            return new Row(who, kind, new Anywhere(), null, Grant.ALLOW, null, source, 0, false);
        }
    }

    /**
     * Who acts: the requester's role on the ladder capped by the agent's ceiling (the identity layer decides it: owners,
     * ops, presets, roles.json; an owner under an admin ceiling acts as an admin: zones and quotas apply), the player
     * (null: the agent unasked, at its floor), the agent, its ceiling, the player's own op level, and the keys of the
     * table its opener dropped (a mind's {@code drop}, gm-sessions WP3): refused whatever any row says.
     */
    /**
     * Who asks. {@code also}: others whose rights bound this subject's too (06.12 P1: a mind's turn carrying several
     * people's words acts as all of them at once): a kind is allowed only when every one of them is allowed it, and
     * each amount is the smallest of theirs. Owner shortcuts never skip them. {@code mind}: the mind the call comes
     * through (its rows, {@link ForMind}), or null.
     */
    public record Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel, Set<String> drop, List<Subject> also,
                          String mind) {
        public Subject {
            drop = drop == null ? Set.of() : Set.copyOf(drop);
            also = also == null ? List.of() : List.copyOf(also);
        }

        public Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel, Set<String> drop, List<Subject> also) {
            this(role, player, verified, agent, ceiling, opLevel, drop, also, null);
        }

        public Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel, Set<String> drop) {
            this(role, player, verified, agent, ceiling, opLevel, drop, List.of());
        }

        public Subject(Role role, UUID player, boolean verified, String agent, Role ceiling, int opLevel) {
            this(role, player, verified, agent, ceiling, opLevel, Set.of(), List.of());
        }

        /** This subject without the others: the one whose rows are read. */
        Subject alone() {
            return also.isEmpty() ? this : new Subject(role, player, verified, agent, ceiling, opLevel, drop, List.of(), mind);
        }
    }

    /** The answer: allowed (every kind), the kinds missing, the command level, questions to ask, amounts per counter. */
    public record Verdict(boolean allowed, Set<String> missing, int level, List<String> questions, Map<String, HowMuch> limits) {}

    /** The decision for one kind before the ceiling: allowed, and the row that decided (null: owner or no row). */
    private record One(boolean allowed, Row by) {}

    private static final List<Row> NONE = List.of();

    private List<Row> of(Map<String, List<Row>> index, String kind) {
        return index.getOrDefault(kind, NONE);
    }

    private One one(Subject s, String kind, Place p, long now) {
        One own = oneAlone(s, kind, p, now);
        if (!own.allowed()) return own;
        for (Subject w : s.also()) {
            if (w.drop().contains(kind)) return new One(false, null);
            One o = oneAlone(w, kind, p, now);
            if (!o.allowed()) return o;
        }
        return own;
    }

    private One oneAlone(Subject s, String kind, Place p, long now) {
        if (s.role() == Role.OWNER) return new One(true, null);
        Pick pick = new Pick();
        // A "*" row is a profile's every effect kind (singleplayer's player); it never reaches a method (node:) kind,
        // whose rights are the nodes' own (an admin given "*" in a profile is not given engine), nor a content kind,
        // which only a row naming it lifts (E2.6).
        for (List<Row> list : kind.startsWith(NODE_PREFIX) || CONTENT.contains(kind) ? List.of(of(grants, kind)) : List.of(of(grants, kind), of(grants, "*"))) {
            for (Row r : list) if (r.matches(s, p, now)) pick.add(r);
        }
        if (s.player() != null && s.verified() && live != Live.NONE) {
            Player who = new Player(s.player());
            Boolean v = live.value(s.player(), kind);
            if (v != null) pick.add(new Row(who, kind, new Anywhere(), null, v ? Grant.ALLOW : Grant.REFUSE, null, PLUGIN, 0, true));
            if (p != null) {
                for (Zone z : zones) {
                    if (z.holds(p) && live.valueIn(s.player(), kind, z.name())) {
                        pick.add(new Row(who, kind, new Inside(z), null, Grant.ALLOW, null, PLUGIN + " almighty:zone=" + z.name(), 0, true));
                    }
                }
            }
        }
        return new One(pick.top != null && !pick.refused, pick.top);
    }

    /** The most specific {@code where} among matching rows; within it a refusal beats a grant. */
    private static final class Pick {
        int where = -1;
        Row top;
        boolean refused;

        void add(Row r) {
            int rank = r.where().rank();
            if (rank > where) {
                where = rank;
                top = r;
                refused = r.grant() == Grant.REFUSE;
            } else if (rank == where && r.grant() == Grant.REFUSE && !refused) {
                top = r;
                refused = true;
            }
        }
    }

    /** Method kinds ({@code RightsCompiler.NODE}). */
    static final String NODE_PREFIX = "node:";

    /**
     * The content kinds (E2.6, {@code ContentLimits}): what the content limits refuse below the owner, each liftable by a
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
    public boolean grantedIn(Subject s, String kind, Zone z, long now) {
        for (Subject w : s.also()) if (!grantedIn(w, kind, z, now)) return false;
        s = s.alone();
        if (s.drop().contains(kind)) return false;
        if (s.role() == Role.OWNER) return true;
        if (!one(cap(s), kind, null, now).allowed()) return false;
        Place box = box(z);
        for (Row r : of(grants, kind)) {
            if (r.grant() == Grant.ALLOW && r.where() instanceof Inside in && in.z().name().equals(z.name()) && r.matches(s, box, now)) return true;
        }
        return s.player() != null && s.verified() && live != Live.NONE && live.valueIn(s.player(), kind, z.name());
    }

    /** The kind of an unclassified mod command (design 2.5). */
    public static final String MODS = "mods";

    /** Whether the rows allow {@code kind} to the subject at {@code p} and to its ceiling (no hard rule applied). */
    public boolean holds(Subject s, String kind, Place p, long now) {
        return one(s, kind, p, now).allowed() && one(cap(s), kind, null, now).allowed();
    }

    /** Whether the subject's own rows allow {@code kind} at {@code p}, before the ceiling (a role's own answer). */
    public boolean own(Subject s, String kind, Place p, long now) {
        return one(s, kind, p, now).allowed();
    }

    /**
     * The row that refuses {@code kind} to the subject at {@code p} because of where it is (a zone's deny), or null when
     * no such row decides (allowed, or refused for want of a grant anywhere).
     */
    public Row refusedHere(Subject s, String kind, Place p, long now) {
        One o = one(s, kind, p, now);
        return !o.allowed() && o.by() != null && o.by().grant() == Grant.REFUSE && o.by().where() instanceof Meets ? o.by() : null;
    }

    /**
     * The row that refuses {@code kind} to the subject at {@code p} by an explicit refusal (a deny: an agent's, a zone's,
     * the owner's), or null when it is allowed or refused only for want of a grant. A person's consent (WP8) never
     * reaches past such a row.
     */
    public Row deniedBy(Subject s, String kind, Place p, long now) {
        One o = one(s, kind, p, now);
        return !o.allowed() && o.by() != null && o.by().grant() == Grant.REFUSE ? o.by() : null;
    }

    private void questions(Subject s, String kind, Place p, long now, String when, Set<String> out) {
        for (List<Row> list : List.of(of(asks, kind), of(asks, "*"))) {
            for (Row r : list) if (r.ask().when().equals(when) && r.matches(s, p, now)) out.add(r.ask().whom());
        }
    }

    /**
     * Every compiled row that applies to {@code s} now (its who matches, not expired), for {@code kind} and {@code *}
     * when given, wherever it applies (E2.13, {@link RightsView}). In the table's order.
     */
    public List<Row> applying(Subject s, String kind, long now) {
        List<Row> out = new ArrayList<>();
        for (Row r : rows) {
            if (!r.who().matches(s) || !r.live(now) || r.verifiedOnly() && !s.verified()) continue;
            // As evaluation reads them: "*" never reaches a method (node:) kind.
            if (kind != null && !r.kind().equals(kind) && !(r.kind().equals("*") && !kind.startsWith(NODE_PREFIX))) continue;
            out.add(r);
        }
        return out;
    }

    /**
     * The keys of every ask row with this {@code when} and {@code whom}, whoever they are for (E2.7: the owner's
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
        questions(s, kind, p, now, when, out);
        return out;
    }

    /** The subject the ceiling caps with: the ceiling's role, unasked, no place (a role's rights, not a player's). */
    static Subject cap(Subject s) {
        // The agent and the mind stay (E2.11, 06.12 P1): their own rows bound what its ceiling's role may do through them.
        return new Subject(s.ceiling(), null, true, s.agent(), s.ceiling(), 0, Set.of(), List.of(), s.mind());
    }

    /** The decision for {@code kinds} at {@code p} (null: no place) at time {@code now}. Builds no text. */
    public Verdict evaluate(Subject s, Set<String> kinds, Place p, long now) {
        Set<String> missing = null;
        Set<String> questions = new LinkedHashSet<>();
        Subject c = cap(s);
        for (String k : kinds) {
            One own = one(s, k, p, now);
            // The subject's own answer picks the questions (what runs asks on_allow rows, what is refused on_refuse
            // rows), even when the ceiling then refuses the kind.
            questions(s, k, p, now, own.allowed() ? Ask.ON_ALLOW : Ask.ON_REFUSE, questions);
            // An unclassified mod command is never refused by kind (design 2.5): a hard rule, not a row; its level is.
            if (k.equals(MODS)) continue;
            if (s.drop().contains(k) || !own.allowed() || !one(c, k, null, now).allowed()) {
                if (missing == null) missing = new LinkedHashSet<>();
                missing.add(k);
            }
        }
        Map<String, HowMuch> limits = limits(s, kinds, p, now);
        int level = Math.max(levelOf(s, limits), s.opLevel());
        // The ceiling caps the level by its vanilla level only (Decide's power), not by the ceiling role's max_level.
        level = Math.min(level, s.ceiling().commandLevel());
        // An unclassified mod command runs at the player's own level (design 2.5): a hard rule, not a row.
        if (kinds.contains(MODS)) level = Math.min(s.opLevel(), s.ceiling().commandLevel());
        return new Verdict(missing == null, missing == null ? Set.of() : missing, level, List.copyOf(questions), limits);
    }

    /** Why: one line per kind naming the deciding row of the subject and of the ceiling (built only when asked). */
    public List<String> trace(Subject s, Set<String> kinds, Place p, long now) {
        List<String> out = new ArrayList<>();
        Subject c = cap(s);
        for (String k : kinds) out.add(k + ": " + why(s, one(s, k, p, now)) + "; ceiling " + why(c, one(c, k, null, now)));
        return out;
    }

    private static String why(Subject s, One o) {
        if (s.role() == Role.OWNER) return "owner";
        if (o.by() == null) return "no row";
        return (o.allowed() ? "allowed by " : "refused by ") + o.by().source();
    }

    private static int levelOf(Subject s, Map<String, HowMuch> limits) {
        if (s.role() == Role.OWNER && s.also().stream().allMatch(w -> w.role() == Role.OWNER)) return 4;
        HowMuch h = limits.get("level");
        return h == null ? 0 : (int) h.n();
    }

    /**
     * Per counter, the most specific matching amount row (who, then where); {@code max} rows keyed by counter alone. Equal
     * ranks: the larger {@code max}, else the first read ({@code *} rows, then each kind's in the order of {@code kinds}):
     * today every amount row the compiler writes is a {@code *} row, so the order is the table's.
     */
    public Map<String, HowMuch> limits(Subject s, Set<String> kinds, Place p, long now) {
        Map<String, HowMuch> out = limitsAlone(s, kinds, p, now);
        for (Subject w : s.also()) {
            // The smallest amount of each: a counter only one of them has a limit on keeps that limit.
            for (var e : limitsAlone(w, kinds, p, now).entrySet()) {
                HowMuch mine = out.get(e.getKey());
                if (mine == null || e.getValue().n() < mine.n()) out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    private Map<String, HowMuch> limitsAlone(Subject s, Set<String> kinds, Place p, long now) {
        Map<String, Row> best = new LinkedHashMap<>();
        List<List<Amount>> lists = new ArrayList<>(kinds.size() + 1);
        lists.add(amounts.getOrDefault("*", List.of()));
        for (String k : kinds) if (!k.equals("*")) lists.add(amounts.getOrDefault(k, List.of()));
        for (List<Amount> list : lists) {
            for (Amount a : list) {
                Row r = a.row();
                if (!r.matches(s, p, now)) continue;
                Row old = best.get(a.key());
                if (old == null || rank(r) > rank(old) || rank(r) == rank(old) && r.howMuch().type().equals("max") && r.howMuch().n() > old.howMuch().n()) {
                    best.put(a.key(), r);
                }
            }
        }
        if (s.player() != null && s.verified() && live != Live.NONE) {
            Player who = new Player(s.player());
            for (String c : QUOTAS) {
                Integer v = live.quota(s.player(), c);
                if (v == null) continue;
                Row r = new Row(who, "*", new Anywhere(), new HowMuch("rate", c.replace('_', '.'), Math.max(0, v), HOUR), null, null, PLUGIN, 0, true);
                String key = r.howMuch().counter() + "@" + HOUR;
                Row old = best.get(key);
                if (old == null || rank(r) >= rank(old)) best.put(key, r);
            }
            Integer max = live.maxLevel(s.player());
            if (max != null) {
                Row r = new Row(who, "*", new Anywhere(), new HowMuch("max", "level", Math.min(3, Math.max(0, max)), 0), null, null, PLUGIN, 0, true);
                Row old = best.get("level@0");
                if (old == null || rank(r) >= rank(old)) best.put("level@0", r);
            }
        }
        Map<String, HowMuch> out = new LinkedHashMap<>();
        best.forEach((k, r) -> out.put(r.howMuch().type().equals("max") ? r.howMuch().counter() : k, r.howMuch()));
        return out;
    }

    /** The hourly counters a permission plugin may set per player ({@code almighty.quota.<counter>}). */
    public static final List<String> QUOTAS = List.of("give_items", "build_blocks", "summons");
    static final long HOUR = 3_600_000;

    private static int rank(Row r) {
        return r.where().rank() * 10 + r.who().rank();
    }
}
