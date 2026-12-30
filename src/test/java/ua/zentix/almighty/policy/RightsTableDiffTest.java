package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.effect.Decide;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.policy.effect.Effects;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rights table's regression gate (E2.1, from spike Q1; E2.2 the switch, E2.3 the old path deleted): every input
 * combination through the decisions as they were before the table ({@link BeforeTable}, frozen: the gate's nodes and
 * zones, the allowance + Decide for effect kinds, the charge for quotas and owner limits), through one compiled
 * {@link RightsTable}, and through the gate wired to the server's live table (the plugin read per player in both),
 * differences counted by class. Zero differences but one intended class: the method path before the table
 * ignored the owner's kind grants at the ceiling (it checked the ceiling against the node's default role) while the
 * effect path and the table let a grant to a role reach an agent whose ceiling is that role (576 cases each: area and
 * scripts.run granted to members, ceiling member). The report goes to stdout.
 */
@org.junit.jupiter.api.Tag("same-everywhere")
class RightsTableDiffTest {
    static final String[] PROFILES = {"creative-friends", "survival-friends", "public", "rp", "minigames", "skyblock", "singleplayer"};
    static final UUID OWNER = UUID.fromString("00000000-0000-4000-8000-000000000001");
    static final UUID OP3 = UUID.fromString("00000000-0000-4000-8000-000000000003");
    static final UUID OP2 = UUID.fromString("00000000-0000-4000-8000-000000000002");
    static final UUID PLAIN = UUID.fromString("00000000-0000-4000-8000-000000000004");
    static final UUID GRANTED = UUID.fromString("00000000-0000-4000-8000-000000000005");
    static final UUID LP = UUID.fromString("00000000-0000-4000-8000-000000000006");
    static final UUID UNVERIFIED = UUID.nameUUIDFromBytes("OfflinePlayer:Ghost".getBytes(StandardCharsets.UTF_8));
    static final Map<UUID, String> NAMES = Map.of(OWNER, "Owner", OP3, "Op3", OP2, "Op2", PLAIN, "Plain", GRANTED, "Granted",
            LP, "Lp", UNVERIFIED, "Ghost");
    static final String ZONES = """
            [zones.spawn]
            from = [-10, -64, -10]
            to = [10, 320, 10]
            deny = ["build", "command", "bots"]
            [zones.arena]
            from = [100, 0, 100]
            to = [200, 100, 200]
            agent_may = ["build", "area", "bots"]
            """;
    static final Map<String, int[][]> BOXES = new LinkedHashMap<>();

    static {
        BOXES.put("inside-arena", new int[][]{{110, 10, 110}, {120, 20, 120}});
        BOXES.put("crossing-arena", new int[][]{{190, 10, 190}, {210, 20, 210}});
        BOXES.put("meets-spawn", new int[][]{{5, 60, 5}, {30, 70, 30}});
        BOXES.put("outside", new int[][]{{500, 60, 500}, {510, 70, 510}});
    }

    @org.junit.jupiter.api.io.TempDir
    Path tmp;

    final Map<String, Integer> diffs = new TreeMap<>();
    final Map<String, String> examples = new TreeMap<>();
    long cases;

    void diff(String cls, String example) {
        diffs.merge(cls, 1, Integer::sum);
        examples.putIfAbsent(cls, example);
    }

    static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    static Profiles.Profile template(String name) throws Exception {
        try (InputStream in = RightsTableDiffTest.class.getResourceAsStream("/data/almighty/almighty/profiles/" + name + ".toml")) {
            return Profiles.parse(name, "mod:almighty", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** Method calls with the parameters that change their node. */
    static List<String[]> calls(String ticketName) {
        List<String[]> out = new ArrayList<>();
        for (String m : GateTest.METHODS) out.add(new String[]{m, "{}"});
        for (String m : List.of("host.poll", "host.ack", "role")) out.add(new String[]{m, "{}"});
        out.add(new String[]{"entities", "{\"type\":\"minecraft:cow\"}"});
        out.add(new String[]{"see", "{\"name\":\"Robo\"}"});
        out.add(new String[]{"see", "{\"name\":\"Someone\"}"});
        out.add(new String[]{"player", "{\"name\":\"" + ticketName + "\"}"});
        out.add(new String[]{"say", "{\"deliveries\":[{\"to\":\"to/" + ticketName + "\",\"text\":\"hi\"}]}"});
        out.add(new String[]{"script", "{\"code\":\"1\"}"});
        out.add(new String[]{"script", "{\"name\":\"approved\"}"});
        out.add(new String[]{"rule.add", "{\"script\":\"1\"}"});
        out.add(new String[]{"bot.spawn", "{\"gamemode\":\"creative\"}"});
        out.add(new String[]{"bot.act", "{\"actions\":[{\"payload\":\"x\"}]}"});
        out.add(new String[]{"file", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"x\"}"});
        out.add(new String[]{"file", "{\"action\":\"write\",\"path\":\"policy.toml\",\"text\":\"x\"}"});
        return out;
    }

    static final Set<String> BOXED = Set.of("build", "area.prepare", "bot.spawn", "command");

    record Scenario(String preset, Role ceiling, boolean guestFloor, boolean zones, int grants, boolean plugin) {
        String toml() {
            StringBuilder b = new StringBuilder("preset = \"" + preset + "\"\nowners = [\"" + OWNER + "\"]\n");
            b.append("[agents.gm]\nceiling = \"").append(ceiling.id()).append("\"\n");
            if (guestFloor) b.append("floor = \"guest\"\n");
            if (zones) b.append(ZONES);
            return b.toString();
        }
    }

    List<Scenario> scenarios() {
        List<Scenario> out = new ArrayList<>();
        for (String preset : List.of("private", "friends", "public"))
            for (Role ceiling : Role.values())
                for (boolean guestFloor : new boolean[]{false, true})
                    for (boolean zones : new boolean[]{false, true})
                        for (int grants : new int[]{0, 1})
                            for (boolean plugin : new boolean[]{false, true})
                                out.add(new Scenario(preset, ceiling, guestFloor, zones, grants, plugin));
        return out;
    }

    /** A permission plugin standing in for LuckPerms: explicit values for player LP only. */
    record Plugin(Map<Node, Boolean> nodes, Map<String, Boolean> kinds, Map<String, Set<Node>> zoneNodes, Map<String, Integer> quotas, Integer maxLevel) {}

    static final Plugin LP_VALUES = new Plugin(
            Map.of(Node.BUILD, false, Node.OBSERVE_PLAYERS, true, Node.ENGINE, true, Node.AREA, true),
            Map.of("others.harm", true, "blocks", false, "world.rules", true),
            Map.of("arena", Set.of(Node.BUILD, Node.BOTS)),
            Map.of("give_items", 10, "build_blocks", 500),
            3);

    /**
     * The permission plugin ({@code on}): explicit values for player LP only. Every node it leaves unset is answered with
     * the ladder ({@link Nodes#roleHolds}), as the default resolver would: on 26.x unit tests run under FML, where an
     * unanswered node would ask NeoForge's permission API, which has no handler outside a server.
     */
    static Nodes.Handler handler(boolean on) {
        return new Nodes.Handler() {
            public Boolean get(UUID p, Node n) {
                Boolean v = on && p.equals(LP) ? LP_VALUES.nodes().get(n) : null;
                return v != null ? v : Nodes.roleHolds(Nodes.role(p), n);
            }

            public Boolean getIn(UUID p, Node n, String zone) {
                return on && p.equals(LP) && LP_VALUES.zoneNodes().getOrDefault(zone, Set.of()).contains(n) ? Boolean.TRUE : null;
            }

            public Integer quota(UUID p, String c) {
                return on && p.equals(LP) ? LP_VALUES.quotas().get(c) : null;
            }

            public Integer maxLevel(UUID p) {
                return on && p.equals(LP) ? LP_VALUES.maxLevel() : null;
            }

            public Boolean kind(UUID p, String k) {
                return on && p.equals(LP) ? LP_VALUES.kinds().get(k) : null;
            }
        };
    }

    Roles roles(int grants, AtomicLong clock) throws Exception {
        Path dir = Files.createTempDirectory(tmp, "roles");
        Roles r = new Roles(dir.resolve("roles.json"), clock::get);
        r.setUntil(GRANTED, "Granted", Role.BUILDER, 0, Role.OWNER, "test");
        if (grants == 1) {
            r.grantKind(Node.AREA, Role.MEMBER, 0, "owner");
            r.grantKind(Node.RULES, Role.MEMBER, clock.get() - 1, "owner (expired)");
            r.grantKind(Node.SCRIPTS_RUN, Role.MEMBER, clock.get() + 3_600_000, "owner (tonight)");
            r.grantEffect("others.take", Role.MEMBER, 0, "owner");
            r.grantEffect("world.explosive", Role.MEMBER, clock.get() - 1, "owner (expired)");
        }
        return r;
    }

    void setup(Policy policy, Roles roles, boolean plugin) {
        Nodes.start(null, () -> policy);
        Map<UUID, Integer> ops = Map.of(OP3, 3, OP2, 2);
        Nodes.snapshot(NAMES, ops, true);
        Nodes.granted(roles::of);
        Nodes.kindGrants(roles::kindHeld);
        Nodes.handler(handler(plugin));
    }

    @AfterAll
    static void reset() {
        Nodes.handler(null);
        Nodes.kindGrants((n, r) -> false);
        Nodes.granted(id -> null);
        Nodes.snapshot(Map.of(), Map.of(), true);
    }

    static int op(UUID id) {
        return id == null || !Identity.verified(id) ? 0 : id.equals(OP3) ? 3 : id.equals(OP2) ? 2 : 0;
    }

    /** Method cases where only the intended difference applies (old refuses, table allows: a grant under the ceiling). */
    long intended;

    @Test
    void oneTableReproducesTodaysDecisions() throws Exception {
        String report = pass();
        System.out.println(report);
        long total = diffs.values().stream().mapToInt(Integer::intValue).sum();
        assertEquals(576, intended, "the ceiling-grant cases: " + report);
        // E2.2: the gate wired to the table differs from the gate before it in the same intended cases only.
        assertEquals(576, gateIntended, "the wired gate's ceiling-grant cases: " + report);
        assertEquals(intended + gateIntended, total, "no difference but the ceiling-grant cases: " + report);
    }

    String pass() throws Exception {
        Agents agents = Agents.of(Map.of("gm", "g".repeat(32)));
        Caller gm = new Caller(agents.get("gm"), "127.0.0.1");
        List<UUID> players = new ArrayList<>(List.of(OWNER, OP3, OP2, PLAIN, GRANTED, LP, UNVERIFIED));
        players.add(null);
        long methodCases = 0, effectCases = 0, quotaCases = 0;
        for (Scenario sc : scenarios()) {
            AtomicLong clock = new AtomicLong(1_000_000_000L);
            Policy policy = Policy.parse(sc.toml());
            Roles roles = roles(sc.grants(), clock);
            setup(policy, roles, sc.plugin());
            Tickets tickets = new Tickets(clock::get);
            // The rights the oracle reads (a gate's own table is never asked by BeforeTable).
            Gate gate = new Gate(Policies.of(policy), tickets, Nodes::holds, n -> n.equals("Robo"));
            // E2.2: the gate deciding with the live table (the plugin read per player through Nodes, as on a server).
            Gate wired = new Gate(Policies.of(policy), tickets, Nodes::holds, n -> n.equals("Robo"));
            ua.zentix.almighty.policy.rights.LiveTable live = new ua.zentix.almighty.policy.rights.LiveTable(() -> policy, () -> null,
                    roles::kindGrants, Nodes.live(Nodes::holds), clock::get);
            wired.table(live);
            RightsTable nodeTable = RightsCompiler.compile(policy, null, roles.kindGrants(), Nodes.live(Nodes::holds));
            Role ceiling = policy.ceiling("gm");
            for (UUID p : players) {
                String name = p == null ? "nobody" : NAMES.get(p);
                RightsTable.Subject s = p == null ? new RightsTable.Subject(policy.floor("gm"), null, true, "gm", ceiling, 0)
                        : new RightsTable.Subject(Role.min(Nodes.role(p), ceiling), p, Identity.verified(p), "gm", ceiling, op(p));
                // ---- Methods (nodes) ----
                for (String[] call : calls(name)) {
                    List<String> boxes = new ArrayList<>();
                    if (BOXED.contains(call[0]) && sc.zones()) boxes.addAll(BOXES.keySet());
                    else boxes.add(null);
                    for (String box : boxes) {
                        methodCases++;
                        JsonObject params = json(call[1]);
                        Tickets.Ticket t = null;
                        if (p != null) {
                            String id = Tickets.newId();
                            t = tickets.mint(id, p, name, "gm", 1, Identity.verified(p));
                            params.addProperty("for", id);
                        }
                        JsonObject wiredParams = params.deepCopy();
                        Node node = MethodNodes.node(call[0], params, n -> n.equals("Robo"));
                        if (call[0].equals("say") && MethodNodes.replyToRequester(params, t)) node = Node.SPEAK_REPLY;
                        node = MethodNodes.selfScoped(call[0], params, t, node);
                        boolean old = BeforeTable.passes(gate, gm, call[0], params, node, policy, box == null ? null : BOXES.get(box));
                        boolean viaGate = passes(wired, gm, call[0], wiredParams, box);
                        gateCases++;
                        if (old != viaGate) {
                            boolean grant = !old && sc.ceiling() == Role.MEMBER && sc.grants() == 1
                                    && (call[0].equals("area.prepare") || call[0].equals("area.release") || call[0].equals("script") && call[1].contains("name"));
                            if (grant) gateIntended++;
                            diff("gate " + (old ? "old allows, wired refuses" : "old refuses, wired allows") + ": " + call[0] + (box == null ? "" : " @" + box)
                                    + (grant ? " (ceiling grant)" : ""), sc + " who=" + (p == null ? "unasked" : name) + " " + call[0] + call[1]);
                        }
                        RightsTable.Place place = box == null ? null
                                : new RightsTable.Place("minecraft:overworld", BOXES.get(box)[0], BOXES.get(box)[1]);
                        boolean neu = nodeTable.allows(s, node.kind(), place, clock.get());
                        if (old != neu) {
                            // The intended class only when the ceiling passes by the owner's grant (not by a default).
                            if (!old && sc.ceiling() == Role.MEMBER && sc.grants() == 1 && (node == Node.AREA || node == Node.SCRIPTS_RUN)
                                    && nodeTable.trace(s, Set.of(node.kind()), place, clock.get()).get(0).contains("ceiling allowed by grant")) {
                                intended++;
                            }
                            diff("method " + (old ? "old allows, table refuses" : "old refuses, table allows") + ": " + node.id()
                                            + (box == null ? "" : " @" + box),
                                    sc + " who=" + (p == null ? "unasked" : name) + " " + call[0] + call[1]);
                        }
                    }
                }
                // ---- Effect kinds (Decide), per profile ----
                for (String prof : PROFILES) {
                    Profiles.Profile profile = template(prof);
                    RightsTable table = RightsCompiler.compile(policy, profile, roles.kindGrants(), Nodes.live(Nodes::holds));
                    Role effective = p == null ? policy.floor("gm") : Role.min(Nodes.role(p), ceiling);
                    // E2.2: the allowance a command call runs with, before (Effects.allowance by profile, grants and plugin)
                    // and from the live table, compared whole.
                    Decide.Allowance before = p == null
                            ? BeforeTable.allowance(profile, effective, op(p), ceiling, 0, roles.effectKinds(effective))
                            : BeforeTable.allowance(profile, effective, op(p), ceiling, 0, roles.effectKinds(effective), p);
                    Decide.Allowance after = Effects.allowance(live.table(profile), profile,
                            new RightsTable.Subject(effective, p, p == null || Identity.verified(p), "gm", ceiling, op(p)), 0, clock.get());
                    allowanceCases++;
                    if (!before.equals(after)) {
                        diff("allowance differs: profile=" + prof, sc + " who=" + (p == null ? "unasked" : name) + " " + before + " vs " + after);
                    }
                    for (String kind : EffectTable.KINDS) {
                        for (int needed : new int[]{0, 2, 3, 4}) {
                            effectCases++;
                            Effect e = new Effect("x", true, List.of("x"), kind.equals(Effect.MODS) ? null : "x", kind, Set.of(),
                                    EffectTable.Target.NONE, Map.of(), false, "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
                            Decide.Decision d = Decide.decide(List.of(e), BeforeTable.allowance(profile, effective, op(p), ceiling, needed,
                                    roles.effectKinds(effective), p));
                            int level = level(table, s, kind, clock.get());
                            Decide.Outcome neu = table.allows(s, kind, null, clock.get()) && needed <= level ? Decide.Outcome.RUN : Decide.Outcome.REFUSE;
                            boolean levelDiff = d.outcome() == Decide.Outcome.RUN && neu == Decide.Outcome.RUN && d.level() != level;
                            if (d.outcome() != neu || levelDiff) {
                                diff("effect " + d.outcome() + "→" + neu + (levelDiff ? " level " + d.level() + "→" + level : "")
                                                + " [" + d.layer() + "]: " + kind + " profile=" + prof,
                                        sc + " who=" + (p == null ? "unasked" : name) + " needed=" + needed + " " + d.trace() + " | " + table.trace(s, Set.of(kind), null, clock.get()));
                            }
                        }
                    }
                    // ---- Quotas and owner limits: the same 6 charges in a row, old vs table ----
                    if (effective != Role.OWNER && !prof.equals("rp") && !prof.equals("minigames") && !prof.equals("skyblock")) {
                        quotaCases += quotas(policy, table, s, p, profile, sc);
                        wired.table(new ua.zentix.almighty.policy.rights.LiveTable(() -> policy, () -> profile, roles::kindGrants, Nodes.live(Nodes::holds), clock::get));
                        quotaCases += charges(policy, wired, p, profile, sc);
                        wired.table(live);
                    }
                }
            }
        }
        cases = methodCases + effectCases + quotaCases;
        StringBuilder r = new StringBuilder("Q1 differential: " + methodCases + " method cases, " + effectCases + " effect cases, "
                + quotaCases + " quota steps; E2.2 wired: " + gateCases + " gate cases, " + allowanceCases + " allowances; " + diffs.values().stream().mapToInt(Integer::intValue).sum() + " differences in "
                + diffs.size() + " classes\n");
        diffs.forEach((k, n) -> r.append(String.format(java.util.Locale.ROOT, "%6d  %s%n        e.g. %s%n", n, k, examples.get(k))));
        assertTrue(cases > 0);
        return r.toString();
    }

    /** The command level the table gives {@code s} for a command of {@code kind}, as {@link Decide} takes it from the allowance. */
    static int level(RightsTable t, RightsTable.Subject s, String kind, long now) {
        if (kind.equals(RightsTable.MODS)) return Math.min(s.opLevel(), s.ceiling().commandLevel());
        RightsTable.HowMuch h = t.limits(s, now).get("level");
        int own = s.role() == Role.OWNER ? 4 : h == null ? 0 : (int) h.n();
        return Math.min(Math.max(own, s.opLevel()), s.ceiling().commandLevel());
    }

    /** Whether a call passes the gate and, with a box, the zone check there. */
    static boolean passes(Gate gate, Caller gm, String method, JsonObject params, String box) {
        try {
            gate.check(gm, method, params);
            if (box != null) {
                int[][] b = BOXES.get(box);
                gate.zone(gm, params, gate.nodeOf(method, params), "minecraft:overworld", b[0], b[1]);
            } else if (params.has(Gate.ZONE_ONLY) || params.has(Gate.ZONE_GRANT)) {
                throw new IllegalStateException("zone marker without a box");
            }
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    long gateCases, allowanceCases, gateIntended;

    /** The same six charges through the gate before E2.2 and the gate wired to the table (E2.2), each with its own quotas. */
    long charges(Policy policy, Gate wired, UUID p, Profiles.Profile profile, Scenario sc) {
        AtomicLong clock = new AtomicLong(2_000_000_000L);
        BeforeQuotas before = new BeforeQuotas(clock::get);
        Charges now = new Charges(wired, new ua.zentix.almighty.policy.rights.Usage(clock::get));
        long[][] steps = {{100, 30_000, 50, 5}, {20, 30_000, 40, 10}, {20, 50_000, 30, 10}, {0, 10, 300, 0}, {5, 0, 0, 1}, {200, 0, 0, 0}};
        long n = 0;
        for (long[] st : steps) {
            n++;
            ContentLimits.Amounts a = new ContentLimits.Amounts(st[0], st[1], st[2]);
            String old, neu = charged(now, p, a, st[3]);
            try {
                BeforeTable.charge(before, policy, profile.limits(), "gm", p, a, st[3], 0);
                old = "ok";
            } catch (RpcException e) {
                old = e.status() + " " + e.code() + " " + e.getMessage();
            }
            if (!old.equals(neu)) diff("charge differs: " + old + " vs " + neu + " profile=" + profile.name(), sc + " who=" + p + " step " + n);
            clock.addAndGet(60_000);
        }
        return n;
    }

    static String charged(Charges c, UUID p, ContentLimits.Amounts a, long explosions) {
        try {
            c.charge("gm", p, a, explosions, 0);
            return "ok";
        } catch (RpcException e) {
            return e.status() + " " + e.code() + " " + e.getMessage();
        }
    }

    /** Six calls charging blocks, items, summons and explosives: accepted or 429, old (Charges.charge) vs table limits. */
    long quotas(Policy policy, RightsTable table, RightsTable.Subject s, UUID p, Profiles.Profile profile, Scenario sc) {
        AtomicLong clock = new AtomicLong(2_000_000_000L);
        BeforeQuotas oldQ = new BeforeQuotas(clock::get);
        ua.zentix.almighty.policy.rights.Usage newQ = new ua.zentix.almighty.policy.rights.Usage(clock::get);
        long[][] steps = {{100, 30_000, 50, 5}, {20, 30_000, 40, 10}, {20, 50_000, 30, 10}, {0, 10, 300, 0}, {5, 0, 0, 1}, {200, 0, 0, 0}};
        long n = 0;
        for (long[] st : steps) {
            n++;
            ContentLimits.Amounts a = new ContentLimits.Amounts(st[0], st[1], st[2]);
            boolean old, neu;
            try {
                BeforeTable.charge(oldQ, policy, profile.limits(), "gm", p, a, st[3], 0);
                old = true;
            } catch (RpcException e) {
                old = false;
            }
            List<ua.zentix.almighty.policy.rights.Usage.Need> charges = new ArrayList<>();
            for (var lim : table.limits(s, clock.get()).values()) {
                if (!lim.type().equals("rate")) continue;
                long amount = switch (lim.counter()) {
                    case "give.items" -> a.items();
                    case "build.blocks", "blocks" -> a.blocks();
                    case "summons" -> a.summons();
                    case "explosives" -> st[3];
                    default -> 0;
                };
                if (!lim.hourly() && amount <= 0) continue;
                charges.add(new ua.zentix.almighty.policy.rights.Usage.Need(lim, amount));
            }
            neu = newQ.charge(p != null ? p.toString() : "agent:gm", charges) == null;
            if (old != neu) diff("quota " + (old ? "old accepts, table refuses" : "old refuses, table accepts") + " profile=" + profile.name(),
                    sc + " who=" + p + " step " + n);
            clock.addAndGet(60_000);
        }
        return n;
    }

    /** A zone keyed by effect kind ("no explosives at spawn"), which node zones cannot say; and the cost of one evaluation. */
    @Test
    void kindZoneAndCost() throws Exception {
        Policy policy = Policy.parse("preset = \"friends\"\n" + ZONES);
        Profiles.Profile profile = template("creative-friends");
        RightsTable base = RightsCompiler.compile(policy, profile, List.of(), RightsTable.Live.NONE);
        List<RightsTable.Row> rows = new ArrayList<>(base.rows());
        Policy.Zone spawn = new Policy.Zone("spawn", "minecraft:overworld", new int[]{-10, -64, -10}, new int[]{10, 320, 10}, Set.of(), Set.of());
        rows.add(new RightsTable.Row(new RightsTable.Below(Role.OWNER), "world.explosive", new RightsTable.Meets(spawn), null,
                RightsTable.Grant.REFUSE, null, "zone spawn (by kind)", 0, false));
        RightsTable t = new RightsTable(rows, List.of(), RightsTable.Live.NONE);
        RightsTable.Subject member = new RightsTable.Subject(Role.MEMBER, PLAIN, true, "gm", Role.OWNER, 0);
        RightsTable.Place atSpawn = new RightsTable.Place("minecraft:overworld", new int[]{0, 64, 0}, new int[]{0, 64, 0});
        RightsTable.Place far = new RightsTable.Place("minecraft:overworld", new int[]{900, 64, 0}, new int[]{900, 64, 0});
        assertTrue(!t.allows(member, "world.explosive", atSpawn, 0), "no explosives at spawn");
        assertTrue(t.allows(member, "world.explosive", far, 0), "creative-friends members may elsewhere");
        assertTrue(t.allows(member, "blocks", atSpawn, 0), "building by kind is untouched there");
        // Cost per evaluation (per fork on the server thread): the table indexed by kind, then the same table with 2,000
        // more rows of other kinds, which an index never reads.
        System.out.println(cost("compiled creative-friends + zones", t, member, atSpawn, far));
        List<RightsTable.Row> big = new ArrayList<>(rows);
        for (int i = 0; i < 2_000; i++) {
            big.add(new RightsTable.Row(new RightsTable.AtLeast(Role.MEMBER), "mod.kind" + (i % 50), new RightsTable.Anywhere(), null,
                    RightsTable.Grant.ALLOW, null, "plugin", 0, true));
        }
        System.out.println(cost("plus 2,000 rows of other kinds", new RightsTable(big, List.of(), RightsTable.Live.NONE), member, atSpawn, far));
    }

    private static String cost(String what, RightsTable t, RightsTable.Subject s, RightsTable.Place a, RightsTable.Place b) {
        int ok = 0;
        for (int i = 0; i < 200_000; i++) if (t.holds(s, i % 2 == 0 ? "blocks" : "others.prank", i % 4 < 2 ? a : b, 0)) ok++;
        long n = 1_000_000, start = System.nanoTime();
        for (int i = 0; i < n; i++) if (t.holds(s, i % 2 == 0 ? "blocks" : "others.prank", i % 4 < 2 ? a : b, 0)) ok++;
        double ns = (System.nanoTime() - start) / (double) n;
        return String.format(java.util.Locale.ROOT, "RightsTable cost, %s: %d rows; one kind at a place %.0f ns per call (%d allowed)",
                what, t.rows().size(), ns, ok);
    }
}
