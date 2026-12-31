package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.PolicyNumbers;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.rights.RightsTable.Always;
import ua.zentix.almighty.policy.rights.RightsTable.Anywhere;
import ua.zentix.almighty.policy.rights.RightsTable.Ask;
import ua.zentix.almighty.policy.rights.RightsTable.AtLeast;
import ua.zentix.almighty.policy.rights.RightsTable.Below;
import ua.zentix.almighty.policy.rights.RightsTable.ForAgent;
import ua.zentix.almighty.policy.rights.RightsTable.ForMind;
import ua.zentix.almighty.policy.rights.RightsTable.Grant;
import ua.zentix.almighty.policy.rights.RightsTable.HowMuch;
import ua.zentix.almighty.policy.rights.RightsTable.Inside;
import ua.zentix.almighty.policy.rights.RightsTable.Meets;
import ua.zentix.almighty.policy.rights.RightsTable.Row;
import ua.zentix.almighty.policy.rights.RightsTable.Unasked;
import ua.zentix.almighty.policy.rights.RightsTable.Where;
import ua.zentix.almighty.policy.rights.RightsTable.Who;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * The owner's sources compiled into rows of one {@link RightsTable} (for {@link LiveTable}), each row naming its
 * {@code source}: the {@link Node} defaults, {@code policy.toml} (zones, quotas, asks, each agent's and mind's own rows),
 * the world's profile (kinds and {@code max_level} per role, {@code owner_decides_unrestorable}, {@code [limits]}) and
 * {@code kind-grants.json} (node and effect grants to roles, with their expiry). What stays outside: a permission
 * plugin's values, read per player ({@link RightsTable.Live}); who has which role (owners, op levels, presets,
 * {@code roles.json}, verification: the identity layer); content limits, the deny list, forgery, pause, and the agent's
 * per-worker call rate.
 * <p>
 * Methods are kinds {@code node:<id>} beside the effect kinds (lossless by construction; measured, folding them into
 * effect kinds would change 61 of 364 cells and leave 9 nodes without a kind).
 */
public final class RightsCompiler {
    public static final long HOUR = 3_600_000, TEN_MIN = 600_000;

    /** Whom an ask row asks: the requester, an admin who holds the right, the owners (and admins holding it) at once (not principle 5's "owner"). */
    public static final String ASK_REQUESTER = "requester", ASK_ADMIN = "admin", ASK_OWNER = "owner_now";

    /** What the source of a right lifted for a role begins with; whoever gave it follows. */
    static final String GIVEN = "grant by ";
    /** The source the owner's own copy of a profile ({@code config/almighty/profiles/}) gives its rows. */
    public static final String OWNER_COPY = " (owner's copy)";

    /** The counter of the {@code minds.open} rows: live minds one person (or an agent unasked) may have opened. */
    public static final String MINDS_OPEN = "minds.open";

    private static final Who BELOW_OWNER = new Below(Role.OWNER);
    private static final Where ANYWHERE = new Anywhere();

    private final Policy policy;
    private final List<Row> rows = new ArrayList<>();

    private RightsCompiler(Policy policy) {
        this.policy = policy;
    }

    /** The table of these sources ({@code profile} null: methods only); {@code live}: a permission plugin, read per player at evaluation. */
    public static RightsTable compile(Policy policy, Profiles.Profile profile, List<Roles.KindGrant> grants, RightsTable.Live live) {
        RightsCompiler c = new RightsCompiler(policy);
        for (Node n : Node.values()) c.allow(new AtLeast(n.defaultRole()), n.kind(), "node default (" + MethodDefaults.get(n).source() + ")");
        // The owner's [Tonight]/[Always]: a node or an effect kind to a role and up, never to an unverified name.
        for (Roles.KindGrant g : grants) {
            String kind = g.node().startsWith(Roles.EFFECT) ? g.node().substring(Roles.EFFECT.length()) : Node.KIND + g.node();
            c.rows.add(new Row(new AtLeast(g.role()), kind, ANYWHERE, null, Grant.ALLOW, null, GIVEN + g.by(), g.until(), true));
        }
        for (Policy.Zone z : policy.zones().values()) c.zone(z);
        if (profile != null) c.profile(profile);
        c.mindsOpen();
        // The ask column: confirm_first (the requester confirms what runs), ask_admin (an admin decides what is refused).
        for (String k : policy.safety().confirmFirst()) c.ask(k, Ask.ON_ALLOW, ASK_REQUESTER, "policy.toml confirm_first");
        for (String k : policy.safety().askAdmin()) c.ask(k, Ask.ON_REFUSE, ASK_ADMIN, "policy.toml ask_admin");
        // The owners and admins holding the right decide anything refused.
        if (profile != null && "ask_owner_now".equals(profile.aboveRights())) c.ask("*", Ask.ON_REFUSE, ASK_OWNER, source(profile) + " above_rights");
        policy.agents().forEach((agent, a) ->
                c.through(role -> new ForAgent(agent, role), a.deny(), a.grant(), a.denyIn(), "policy.toml agents." + agent, 0));
        policy.agents().forEach((agent, a) -> a.minds().forEach((mind, m) ->
                c.through(role -> new ForMind(agent, mind, role), m.deny(), m.grant(), m.denyIn(), "policy.toml agents." + agent + ".minds." + mind, m.until())));
        c.quota("give.items", PolicyNumbers.Key.GIVE_ITEMS);
        c.quota("build.blocks", PolicyNumbers.Key.BUILD_BLOCKS);
        c.quota("summons", PolicyNumbers.Key.SUMMONS);
        // The agent's bots spawned below owner: online minutes per hour, charged to the agent (Bots.chargeMinute).
        c.quota("bot_minutes", PolicyNumbers.Key.BOT_MINUTES);
        policy.numbers().kinds().forEach((kind, n) -> c.amount(BELOW_OWNER, new HowMuch("rate", kind, n, HOUR), "policy.toml quotas"));
        return new RightsTable(c.rows, policy.zones().values(), live);
    }

    /** Denied below the owner where a box meets the zone; {@code agent_may} for the agent unasked, wholly inside: nodes and effect kinds. */
    private void zone(Policy.Zone z) {
        for (Node n : Node.values()) {
            if (z.denies(n)) refuse(BELOW_OWNER, n.kind(), new Meets(z), "zone " + z.name(), 0);
            if (z.agentMay().contains(n.id())) allow(new Unasked(), n.kind(), new Inside(z), "zone " + z.name() + " agent_may", 0);
        }
        for (String k : z.deniedKinds()) refuse(BELOW_OWNER, k, new Meets(z), "zone " + z.name(), 0);
        for (String k : z.mayKinds()) allow(new Unasked(), k, new Inside(z), "zone " + z.name() + " agent_may", 0);
    }

    /** Kinds per role (cumulative), the command level per role, whether what undo cannot restore asks an owner, the owner limits. */
    private void profile(Profiles.Profile p) {
        String source = source(p);
        int max = 0;
        for (Role r : Role.values()) {
            Profiles.RoleKinds k = p.roles().get(r.id());
            if (k == null) continue;
            for (String kind : k.kinds()) allow(new AtLeast(r), kind, source);
            max = Math.max(max, k.maxLevel());
            amount(new AtLeast(r), new HowMuch("max", "level", max, 0), source);
        }
        // Principle 5: below the owner, what undo cannot restore on others or the world asks an owner first; a profile
        // where that is normal play (minigames) lifts it.
        if (p.ownerDecidesUnrestorable()) ask(Effect.UNRESTORABLE, Ask.ON_ALLOW, "owner", source);
        // Lifted: a grant row in its place, read by nothing that decides (only the ask row is), so the one view
        // and the players it concerns see the lift with its source. Not on a profile where nobody below the owner acts.
        else if (!p.roles().isEmpty()) allow(BELOW_OWNER, Effect.UNRESTORABLE, source);
        p.limits().forEach((counter, n) -> amount(BELOW_OWNER, counter.startsWith("live_") ? new HowMuch("live", counter, n, 0)
                : new HowMuch("rate", counter, n, TEN_MIN), "profile limits"));
    }

    /** A profile's rows' source, marked when it is the owner's own copy, so its lifts are told to the players they concern. */
    private static String source(Profiles.Profile p) {
        return "profile " + p.name() + ("config".equals(p.source()) ? OWNER_COPY : "");
    }

    /** How many live minds one person (or an agent unasked) may have opened: the owner's settings; an admin and the owner without a bound. */
    private void mindsOpen() {
        mindsSettings().forEach((r, open) -> amount(new AtLeast(r), new HowMuch("max", MINDS_OPEN, open, 0), "settings [minds] open_" + r.id()));
        amount(new AtLeast(Role.ADMIN), new HowMuch("max", MINDS_OPEN, Long.MAX_VALUE, 0), "settings [minds] open_" + Role.ADMIN.id());
    }

    /** The only settings a table is made of ({@link LiveTable} makes it anew when one changes). */
    static Map<Role, Long> mindsSettings() {
        return new java.util.EnumMap<>(Map.of(Role.GUEST, GmConfig.MINDS_OPEN_GUEST.get().longValue(), Role.MEMBER, GmConfig.MINDS_OPEN_MEMBER.get().longValue(),
                Role.BUILDER, GmConfig.MINDS_OPEN_BUILDER.get().longValue()));
    }

    /** The own rows of an agent or of one mind of it: refused through it, given through it to a role and up, refused through it in a zone. */
    private void through(Function<Role, Who> who, Set<String> deny, Map<Role, Set<String>> grant, Map<String, Set<String>> denyIn, String source, long until) {
        for (String k : deny) {
            refuse(who.apply(Role.GUEST), key(k), new Always(), source + " deny", until);
            // Bots cover creative and skinned bots too, as a zone's deny of bots does (Policy.Zone.denies).
            if (k.equals(Node.BOTS.id())) refuse(who.apply(Role.GUEST), Node.BOTS_ADMIN.kind(), new Always(), source + " deny", until);
        }
        grant.forEach((role, kinds) -> {
            for (String k : kinds) allow(who.apply(role), key(k), ANYWHERE, source + " grant", until);
        });
        denyIn.forEach((zone, kinds) -> {
            Policy.Zone z = policy.zones().get(zone);
            if (z == null) return;
            for (String k : kinds) refuse(who.apply(Role.GUEST), key(k), new Meets(z), source + " deny_in " + zone, until);
        });
    }

    /** An agent row's key: an effect or content kind as itself, a node name as its method kind. */
    private static String key(String k) {
        return Profiles.KINDS.contains(k) || RightsTable.CONTENT.contains(k) ? k : Node.KIND + k;
    }

    private void allow(Who who, String kind, String source) {
        allow(who, kind, ANYWHERE, source, 0);
    }

    private void allow(Who who, String kind, Where where, String source, long until) {
        rows.add(new Row(who, kind, where, null, Grant.ALLOW, null, source, until, false));
    }

    private void refuse(Who who, String kind, Where where, String source, long until) {
        rows.add(new Row(who, kind, where, null, Grant.REFUSE, null, source, until, false));
    }

    private void ask(String kind, String when, String whom, String source) {
        rows.add(new Row(BELOW_OWNER, kind, ANYWHERE, null, null, new Ask(when, whom), source, 0, false));
    }

    private void amount(Who who, HowMuch howMuch, String source) {
        rows.add(new Row(who, "*", ANYWHERE, howMuch, null, null, source, 0, false));
    }

    private void quota(String counter, PolicyNumbers.Key limit) {
        amount(BELOW_OWNER, new HowMuch("rate", counter, policy.numbers().get(limit), HOUR), "policy.toml quotas");
    }
}
