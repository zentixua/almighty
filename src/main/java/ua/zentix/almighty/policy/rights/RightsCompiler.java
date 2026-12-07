package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.policy.rights.RightsTable.AtLeast;
import ua.zentix.almighty.policy.rights.RightsTable.Below;
import ua.zentix.almighty.policy.rights.RightsTable.HowMuch;
import ua.zentix.almighty.policy.rights.RightsTable.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Today's sources compiled into rows of one {@link RightsTable} (E2.1; wired by {@link LiveTable}, E2.2), each row naming its
 * {@code source}. Sources: the {@link Node} enum's default roles, {@code policy.toml} (zones, quotas), the world's
 * profile (kinds and {@code max_level} per role, {@code owner_decides_unrestorable}, {@code [limits]}), {@code kind-grants.json}
 * (node and effect grants to roles, with their expiry) and a permission plugin's explicit values per player
 * (LuckPerms: node and kind values, {@code almighty:zone} grants, quotas, {@code max_level}). What stays outside: who
 * has which role (owners, op levels, presets, {@code roles.json}, verification: the identity layer), content limits,
 * the deny list, forgery, pause, and the agent's per-worker call rate.
 * <p>
 * Methods are kinds {@code node:<id>} beside the effect kinds (lossless by construction; spike Q1 measured folding them
 * into effect kinds: 61 of 364 cells change and 9 nodes have no kind).
 */
public final class RightsCompiler {
    private RightsCompiler() {}

    public static final String NODE = "node:";
    public static final long HOUR = 3_600_000, TEN_MIN = 600_000;

    /** A permission plugin's explicit values for one player (null: unset). */
    public record Plugin(Map<Node, Boolean> nodes, Map<String, Boolean> kinds, Map<String, Set<Node>> zoneNodes,
                         Map<String, Integer> quotas, Integer maxLevel) {
        public static final Plugin NONE = new Plugin(Map.of(), Map.of(), Map.of(), Map.of(), null);
    }

    /** Whom an ask row asks: the requester, an admin who holds the right, the owners (and admins holding it) at once (not principle 5's "owner", E3.9). */
    public static final String ASK_REQUESTER = "requester", ASK_ADMIN = "admin", ASK_OWNER = "owner_now";

    /** An agent row's key: an effect or content kind as itself, a node name as its method kind. */
    static String agentKey(String k) {
        if (Profiles.KINDS.contains(k) || RightsTable.CONTENT.contains(k)) return k;
        return NODE + k;
    }

    /** The source the owner's own copy of a profile ({@code config/almighty/profiles/}) gives its rows (G35). */
    public static final String OWNER_COPY = " (owner's copy)";

    /** A profile's rows' source: {@code profile <name>}, marked when it is the owner's own copy. */
    static String profileSource(Profiles.Profile p) {
        return "profile " + p.name() + ("config".equals(p.source()) ? OWNER_COPY : "");
    }

    /** The counter of the {@code minds.open} rows: live minds one person (or an agent unasked) may have opened. */
    public static final String MINDS_OPEN = "minds.open";

    public static String node(Node n) {
        return NODE + n.id();
    }

    public static RightsTable compile(Policy policy, Profiles.Profile profile, List<Roles.KindGrant> grants, Map<UUID, Plugin> plugin) {
        return compile(policy, profile, grants, plugin, RightsTable.Live.NONE);
    }

    /**
     * The table of these sources; {@code live}: a permission plugin read per player at evaluation (the server's), beside
     * or instead of the compiled {@code plugin} values (tests).
     */
    public static RightsTable compile(Policy policy, Profiles.Profile profile, List<Roles.KindGrant> grants, Map<UUID, Plugin> plugin,
                                      RightsTable.Live live) {
        List<Row> rows = new ArrayList<>();
        List<RightsTable.Zone> zones = new ArrayList<>();
        for (Policy.Zone z : policy.zones().values()) zones.add(new RightsTable.Zone(z.name(), z.dim(), z.from(), z.to()));
        // 1. Node defaults: the enum's role per method family.
        for (Node n : Node.values()) rows.add(Row.allow(new AtLeast(n.defaultRole()), node(n), "node default (" + MethodDefaults.get(n).source() + ")"));
        // 2. Kind grants (owner's [Tonight]/[Always]): a node or an effect kind to a role and up, with an expiry.
        for (Roles.KindGrant g : grants) {
            String kind = g.node().startsWith(Roles.EFFECT) ? g.node().substring(Roles.EFFECT.length()) : NODE + g.node();
            rows.add(new Row(new AtLeast(g.role()), kind, new RightsTable.Anywhere(), null, RightsTable.Grant.ALLOW, null,
                    "grant by " + g.by(), g.until(), true));
        }
        // 3. Zones: deny below owner where a box meets the zone; agent_may for the agent unasked, wholly inside.
        for (Policy.Zone z : policy.zones().values()) {
            RightsTable.Zone zone = new RightsTable.Zone(z.name(), z.dim(), z.from(), z.to());
            for (Node n : Node.values()) {
                if (z.denies(n)) rows.add(new Row(new Below(Role.OWNER), node(n), new RightsTable.Meets(zone), null,
                        RightsTable.Grant.REFUSE, null, "zone " + z.name(), 0, false));
                if (z.agentMay().contains(n.id())) rows.add(new Row(new RightsTable.Unasked(null), node(n), new RightsTable.Inside(zone), null,
                        RightsTable.Grant.ALLOW, null, "zone " + z.name() + " agent_may", 0, false));
            }
            // E2.4: the same rows keyed by effect kind ("no explosives at spawn"; an arena where the agent may spawn).
            for (String k : z.deniedKinds()) rows.add(new Row(new Below(Role.OWNER), k, new RightsTable.Meets(zone), null,
                    RightsTable.Grant.REFUSE, null, "zone " + z.name(), 0, false));
            for (String k : z.mayKinds()) rows.add(new Row(new RightsTable.Unasked(null), k, new RightsTable.Inside(zone), null,
                    RightsTable.Grant.ALLOW, null, "zone " + z.name() + " agent_may", 0, false));
        }
        // 4. The profile: kinds per role (cumulative), the command level per role, the reset question, owner limits.
        if (profile != null) {
            // G35: the owner's own copy says so in each row's source, so its lifts are told to the players they concern.
            String source = profileSource(profile);
            int max = 0;
            for (Role r : Role.values()) {
                Profiles.RoleKinds k = profile.roles().get(r.id());
                if (k == null) continue;
                for (String kind : k.kinds()) rows.add(Row.allow(new AtLeast(r), kind, source));
                max = Math.max(max, k.maxLevel());
                rows.add(new Row(new AtLeast(r), "*", new RightsTable.Anywhere(), new HowMuch("max", "level", max, 0), null, null,
                        source, 0, false));
            }
            // An unclassified mod command is never refused by kind: a hard rule in RightsTable.evaluate (design 2.5).
            // Principle 5's default row (E3.9, ADR-2): below the owner, what undo cannot restore on others or the world
            // asks an owner first; a profile where that is normal play (minigames) lifts it.
            if (profile.ownerDecidesUnrestorable()) rows.add(new Row(new Below(Role.OWNER), ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE,
                    new RightsTable.Anywhere(), null, null, new RightsTable.Ask(RightsTable.Ask.ON_ALLOW, "owner"), source, 0, false));
            // Lifted (G35): a grant row in its place, read by nothing that decides (only the ask row is), so the one view
            // and the players it concerns see the lift with its source. Not on a profile where nobody below the owner acts.
            else if (!profile.roles().isEmpty()) rows.add(Row.allow(new Below(Role.OWNER), ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE, source));
            for (var e : profile.limits().entrySet()) {
                boolean isLive = e.getKey().startsWith("live_");
                rows.add(new Row(new Below(Role.OWNER), "*", new RightsTable.Anywhere(),
                        new HowMuch(isLive ? "live" : "rate", e.getKey(), e.getValue(), isLive ? 0 : TEN_MIN), null, null,
                        "profile limits", 0, false));
            }
        }
        // 4a. How many live minds one person (or an agent unasked) may have opened (gm-sessions WP3, minds.open): the
        // owner's [minds] settings per role; an admin and the owner without a bound. Equal rows: the larger wins.
        for (Role r : List.of(Role.GUEST, Role.MEMBER, Role.BUILDER, Role.ADMIN)) {
            long n = switch (r) {
                case GUEST -> ua.zentix.almighty.GmConfig.MINDS_OPEN_GUEST.get();
                case MEMBER -> ua.zentix.almighty.GmConfig.MINDS_OPEN_MEMBER.get();
                case BUILDER -> ua.zentix.almighty.GmConfig.MINDS_OPEN_BUILDER.get();
                default -> Long.MAX_VALUE;
            };
            rows.add(new Row(new AtLeast(r), "*", new RightsTable.Anywhere(), new HowMuch("max", MINDS_OPEN, n, 0), null, null,
                    "settings [minds] open_" + r.id(), 0, false));
        }
        // 4b. The ask column (E2.7, ADR-2): the owner's [safety] confirm_first (the requester confirms what runs),
        // ask_admin (an admin decides what is refused) and the profile's above_rights = "ask_owner_now" (the owners and
        // admins holding the right decide anything refused). Keys as written: effect kinds, methods, or command names
        // from before kinds (matched by Effects.listed); the readers take their lists from here (askKeys).
        for (String k : policy.safety().confirmFirst()) rows.add(new Row(new Below(Role.OWNER), k, new RightsTable.Anywhere(), null, null,
                new RightsTable.Ask(RightsTable.Ask.ON_ALLOW, ASK_REQUESTER), "policy.toml confirm_first", 0, false));
        for (String k : policy.safety().askAdmin()) rows.add(new Row(new Below(Role.OWNER), k, new RightsTable.Anywhere(), null, null,
                new RightsTable.Ask(RightsTable.Ask.ON_REFUSE, ASK_ADMIN), "policy.toml ask_admin", 0, false));
        if (profile != null && "ask_owner_now".equals(profile.aboveRights())) {
            rows.add(new Row(new Below(Role.OWNER), "*", new RightsTable.Anywhere(), null, null,
                    new RightsTable.Ask(RightsTable.Ask.ON_REFUSE, ASK_OWNER), profileSource(profile) + " above_rights", 0, false));
        }
        // 4c. Each agent's own rows (E2.11, layer 4): kinds refused through it below the owner, granted through it to a
        // role and up, refused through it where a named zone meets the call.
        for (Map.Entry<String, Policy.AgentRules> e : policy.agents().entrySet()) {
            String agent = e.getKey();
            Policy.AgentRules a = e.getValue();
            String src = "policy.toml agents." + agent;
            for (String k : a.deny()) {
                // Bots cover creative and skinned bots too, as a zone's deny of bots does (Policy.Zone.denies).
                for (String key : k.equals(Node.BOTS.id()) ? List.of(agentKey(k), node(Node.BOTS_ADMIN)) : List.of(agentKey(k))) {
                    rows.add(new Row(new RightsTable.ForAgent(agent, Role.GUEST), key, new RightsTable.Always(), null,
                            RightsTable.Grant.REFUSE, null, src + " deny", 0, false));
                }
            }
            for (Map.Entry<Role, java.util.Set<String>> g : a.grant().entrySet()) {
                for (String k : g.getValue()) rows.add(new Row(new RightsTable.ForAgent(agent, g.getKey()), agentKey(k), new RightsTable.Anywhere(), null,
                        RightsTable.Grant.ALLOW, null, src + " grant", 0, false));
            }
            for (Map.Entry<String, java.util.Set<String>> d : a.denyIn().entrySet()) {
                Policy.Zone z = policy.zones().get(d.getKey());
                if (z == null) continue;
                RightsTable.Zone zone = new RightsTable.Zone(z.name(), z.dim(), z.from(), z.to());
                for (String k : d.getValue()) rows.add(new Row(new RightsTable.ForAgent(agent, Role.GUEST), agentKey(k), new RightsTable.Meets(zone), null,
                        RightsTable.Grant.REFUSE, null, src + " deny_in " + z.name(), 0, false));
            }
        }
        // 4d. Rows through one mind of an agent (06.12 P1): as the agent's own, until the section's end.
        for (Map.Entry<String, Policy.AgentRules> e : policy.agents().entrySet()) {
            for (Map.Entry<String, Policy.MindRules> m : e.getValue().minds().entrySet()) {
                String agent = e.getKey(), mind = m.getKey();
                Policy.MindRules r = m.getValue();
                String src = "policy.toml agents." + agent + ".minds." + mind;
                for (String k : r.deny()) {
                    for (String key : k.equals(Node.BOTS.id()) ? List.of(agentKey(k), node(Node.BOTS_ADMIN)) : List.of(agentKey(k))) {
                        rows.add(new Row(new RightsTable.ForMind(agent, mind, Role.GUEST), key, new RightsTable.Always(), null,
                                RightsTable.Grant.REFUSE, null, src + " deny", r.until(), false));
                    }
                }
                for (Map.Entry<Role, java.util.Set<String>> g : r.grant().entrySet()) {
                    for (String k : g.getValue()) rows.add(new Row(new RightsTable.ForMind(agent, mind, g.getKey()), agentKey(k), new RightsTable.Anywhere(), null,
                            RightsTable.Grant.ALLOW, null, src + " grant", r.until(), false));
                }
                for (Map.Entry<String, java.util.Set<String>> d : r.denyIn().entrySet()) {
                    Policy.Zone z = policy.zones().get(d.getKey());
                    if (z == null) continue;
                    RightsTable.Zone zone = new RightsTable.Zone(z.name(), z.dim(), z.from(), z.to());
                    for (String k : d.getValue()) rows.add(new Row(new RightsTable.ForMind(agent, mind, Role.GUEST), agentKey(k), new RightsTable.Meets(zone), null,
                            RightsTable.Grant.REFUSE, null, src + " deny_in " + z.name(), r.until(), false));
                }
            }
        }
        // 5. policy.toml [quotas]: per player per hour below owner.
        Policy.Limits l = policy.limits();
        rows.add(quota("give.items", l.giveItems()));
        rows.add(quota("build.blocks", l.buildBlocks()));
        rows.add(quota("summons", l.summons()));
        // The agent's bots spawned below owner: online minutes per hour, charged to the agent (Bots.chargeMinute).
        rows.add(quota("bot_minutes", l.botMinutes()));
        // 6. A permission plugin's explicit values: the most specific who.
        plugin.forEach((id, p) -> {
            RightsTable.Player who = new RightsTable.Player(id);
            p.nodes().forEach((n, v) -> rows.add(new Row(who, node(n), new RightsTable.Anywhere(), null,
                    v ? RightsTable.Grant.ALLOW : RightsTable.Grant.REFUSE, null, "plugin", 0, true)));
            p.kinds().forEach((k, v) -> rows.add(new Row(who, k, new RightsTable.Anywhere(), null,
                    v ? RightsTable.Grant.ALLOW : RightsTable.Grant.REFUSE, null, "plugin", 0, true)));
            p.zoneNodes().forEach((zn, nodes) -> {
                Policy.Zone z = policy.zones().get(zn);
                if (z == null) return;
                RightsTable.Zone zone = new RightsTable.Zone(z.name(), z.dim(), z.from(), z.to());
                for (Node n : nodes) rows.add(new Row(who, node(n), new RightsTable.Inside(zone), null, RightsTable.Grant.ALLOW, null,
                        "plugin almighty:zone=" + zn, 0, true));
            });
            p.quotas().forEach((c, v) -> rows.add(new Row(who, "*", new RightsTable.Anywhere(),
                    new HowMuch("rate", c.replace("give_items", "give.items").replace("build_blocks", "build.blocks"), Math.max(0, v), HOUR),
                    null, null, "plugin", 0, true)));
            if (p.maxLevel() != null) rows.add(new Row(who, "*", new RightsTable.Anywhere(),
                    new HowMuch("max", "level", Math.min(3, Math.max(0, p.maxLevel())), 0), null, null, "plugin", 0, true));
        });
        return new RightsTable(List.copyOf(rows), zones, live);
    }

    private static Row quota(String counter, long n) {
        return new Row(new Below(Role.OWNER), "*", new RightsTable.Anywhere(), new HowMuch("rate", counter, n, HOUR), null, null,
                "policy.toml quotas", 0, false);
    }
}
