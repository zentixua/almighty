package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.policy.rights.LiveTable;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** E2.2: cases the wired gate must answer as the gate before it, found in review. */
class RightsTableSwitchTest {
    final Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "127.0.0.1");

    @AfterEach
    void reset() {
        Nodes.start(null, Policy::defaults);
    }

    Gate gate(Policy policy, boolean wired) {
        Nodes.start(null, () -> policy);
        Gate g = new Gate(Policies.of(policy), new Tickets(System::currentTimeMillis), (p, n) -> Nodes.roleHolds(Nodes.role(p), n), n -> false);
        if (wired) g.table(new LiveTable(() -> policy, () -> null, List::of, RightsTable.Live.NONE));
        return g;
    }

    static boolean builds(Gate g, Caller c, int[] lo, int[] hi) {
        JsonObject params = new JsonObject();
        try {
            g.check(c, "build", params);
            g.zone(c, params, Node.BUILD, "minecraft:overworld", lo, hi);
            return true;
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            return false;
        }
    }

    /** A deny zone inside an agent_may arena refuses only boxes that meet it, not the whole arena. */
    @Test
    void aDenyZoneInsideAnArenaRefusesOnlyItsOwnBoxes() throws Exception {
        Policy policy = Policy.parse("""
                preset = "public"
                [zones.arena]
                from = [100, 0, 100]
                to = [200, 100, 200]
                agent_may = ["build"]
                [zones.statue]
                from = [150, 0, 150]
                to = [160, 100, 160]
                deny = ["build"]
                """);
        int[][] clear = {{110, 10, 110}, {120, 20, 120}}, statue = {{155, 10, 155}, {158, 20, 158}};
        for (boolean wired : new boolean[] {false, true}) {
            assertTrue(builds(gate(policy, wired), gm, clear[0], clear[1]), "inside the arena, away from the statue (wired=" + wired + ")");
            assertFalse(builds(gate(policy, wired), gm, statue[0], statue[1]), "at the statue (wired=" + wired + ")");
        }
    }

    /** A profile's "*" is every effect kind for that role, never a method node: an admin given "*" does not get engine. */
    @Test
    void starInAProfileReachesNoMethod() throws Exception {
        String text;
        try (var in = getClass().getResourceAsStream("/data/almighty/almighty/profiles/singleplayer.toml")) {
            text = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        // The singleplayer template's "*", given to admins instead of the owner (an owner's copy may say so).
        Profiles.Profile p = Profiles.parse("star", "test", text.replace("[roles.owner]", "[roles.admin]").replace("max_level = 4", "max_level = 3"));
        RightsTable t = RightsCompiler.compile(Policy.parse("preset = \"friends\"\n"), p, List.of(), Map.of());
        RightsTable.Subject admin = new RightsTable.Subject(Role.ADMIN, null, true, "gm", Role.ADMIN, 0);
        assertFalse(t.evaluate(admin, Set.of(RightsCompiler.node(Node.ENGINE)), null, 0).allowed(), "engine stays the owner's");
        assertTrue(t.evaluate(admin, Set.of(RightsCompiler.node(Node.AUDIT)), null, 0).allowed(), "an admin's own node");
        assertTrue(t.evaluate(admin, Set.of("others.harm"), null, 0).allowed(), "every effect kind");
        assertEquals(Set.of(), t.evaluate(admin, Set.of("world.reset"), null, 0).missing());
    }

    /** E2.4: zones keyed by an effect kind compile to rows: a deny where it meets, an agent_may wholly inside. */
    @Test
    void zonesKeyedByKind() throws Exception {
        Policy policy = Policy.parse("""
                preset = "friends"
                [zones.spawn]
                from = [-10, -64, -10]
                to = [10, 320, 10]
                deny = ["world.explosive", "build"]
                [zones.arena]
                from = [100, 0, 100]
                to = [200, 100, 200]
                agent_may = ["spawn"]
                """);
        assertEquals(Set.of("world.explosive"), policy.zones().get("spawn").deniedKinds());
        assertTrue(Policy.Zone.guards(policy.zones().values()));
        assertTrue(Policy.Zone.guards(List.of(Policy.parse("[zones.a]\nfrom = [0, 0, 0]\nto = [1, 1, 1]\nagent_may = [\"world.explosive\"]\n").zones().get("a"))),
                "an arena's kind guards too: a command granted there cannot move out (review)");
        assertTrue(Policy.Zone.guards(List.of(Policy.parse("[zones.z]\nfrom = [0, 0, 0]\nto = [1, 1, 1]\ndeny = [\"spawn\"]\n").zones().get("z"))),
                "a kind alone guards: moving executes are refused");
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("creative-friends"), List.of(), Map.of());
        RightsTable.Subject member = new RightsTable.Subject(Role.MEMBER, null, true, "gm", Role.OWNER, 0);
        RightsTable.Place spawn = new RightsTable.Place("minecraft:overworld", new int[]{0, 64, 0}, new int[]{0, 64, 0});
        RightsTable.Place far = new RightsTable.Place("minecraft:overworld", new int[]{900, 64, 0}, new int[]{900, 64, 0});
        assertTrue(t.refusedHere(member, "world.explosive", spawn, 0) != null, "no explosives at spawn");
        assertEquals(null, t.refusedHere(member, "world.explosive", far, 0), "elsewhere a member may");
        assertEquals(null, t.refusedHere(member, "blocks", spawn, 0), "building by kind is untouched there");
        RightsTable.Subject unasked = new RightsTable.Subject(Role.GUEST, null, true, "gm", Role.OWNER, 0);
        RightsTable.Place inArena = new RightsTable.Place("minecraft:overworld", new int[]{150, 10, 150}, new int[]{150, 10, 150});
        assertTrue(t.evaluate(unasked, Set.of("spawn"), inArena, 0).allowed(), "the agent may spawn in its arena");
        assertFalse(t.evaluate(unasked, Set.of("spawn"), far, 0).allowed(), "not outside it");
        Exception bad = org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> Policy.parse("[zones.z]\nfrom = [0, 0, 0]\nto = [1, 1, 1]\ndeny = [\"nope\"]\n"));
        assertTrue(bad.getMessage().contains("no node or effect kind nope"), bad.getMessage());
    }

    /** E2.5: one how_much column: the hourly quotas (bot minutes too), the profile's 10-minute limits and live caps. */
    @Test
    void oneHowMuchColumn() throws Exception {
        Policy policy = Policy.parse("preset = \"friends\"\n[quotas]\nbot_minutes = 7\nsummons = 9\n");
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("creative-friends"), List.of(), Map.of());
        var s = new RightsTable.Subject(Role.MEMBER, java.util.UUID.randomUUID(), true, "gm", Role.OWNER, 0);
        Map<String, RightsTable.HowMuch> m = t.limits(s, Set.of("*"), null, 0);
        assertEquals(new RightsTable.HowMuch("rate", "bot_minutes", 7, RightsCompiler.HOUR), m.get("bot_minutes@" + RightsCompiler.HOUR));
        assertEquals(9, m.get("summons@" + RightsCompiler.HOUR).n(), "the hourly summons quota");
        assertEquals(new RightsTable.HowMuch("rate", "summons", 300, RightsCompiler.TEN_MIN), m.get("summons@" + RightsCompiler.TEN_MIN),
                "the profile's 10-minute summons limit is its own row beside the hourly one");
        assertEquals("live", m.get("live_mobs@0").type());
        assertEquals(300, m.get("live_mobs@0").n());
        assertEquals(150, m.get("live_mobs_area@0").n());
        // A plugin's per-player quota is the most specific who for its counter.
        var plugin = new RightsTable.Live() {
            @Override
            public Boolean value(java.util.UUID player, String kind) {
                return null;
            }

            @Override
            public Integer quota(java.util.UUID player, String counter) {
                return counter.equals("summons") ? 2 : null;
            }
        };
        RightsTable withPlugin = RightsCompiler.compile(policy, RightsTableDiffTest.template("creative-friends"), List.of(), Map.of(), plugin);
        assertEquals(2, withPlugin.limits(s, Set.of("*"), null, 0).get("summons@" + RightsCompiler.HOUR).n());
    }

    /** E2.6: a content kind is refused below owner by default; a role row naming it lifts it; "*" never does. */
    @Test
    void contentKindsLiftOnlyByName() throws Exception {
        String base;
        try (var in = RightsTableSwitchTest.class.getResourceAsStream("/data/almighty/almighty/profiles/survival-friends.toml")) {
            base = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        Profiles.Profile lifted = Profiles.parse("lift", "test", base
                .replace("kinds = [\"self.creative\",", "kinds = [\"items.custom\", \"self.creative\",")
                .replace("kinds = [\"others.observe\",", "kinds = [\"*\", \"others.observe\","));
        Policy policy = Policy.parse("preset = \"friends\"\n");
        RightsTable t = RightsCompiler.compile(policy, lifted, List.of(), Map.of());
        RightsTable plain = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        java.util.function.BiFunction<RightsTable, Role, Boolean> holds = (table, role) ->
                table.evaluate(new RightsTable.Subject(role, java.util.UUID.randomUUID(), true, "gm", Role.OWNER, 0), Set.of("items.custom"), null, 0).allowed();
        for (Role r : List.of(Role.GUEST, Role.MEMBER, Role.BUILDER, Role.ADMIN)) assertFalse(holds.apply(plain, r), "refused by default: " + r);
        assertTrue(holds.apply(plain, Role.OWNER), "the owner holds every kind");
        assertFalse(holds.apply(t, Role.MEMBER), "below the row");
        assertTrue(holds.apply(t, Role.BUILDER), "the row names it for builders");
        assertTrue(holds.apply(t, Role.ADMIN), "and up the ladder");
        assertFalse(t.evaluate(new RightsTable.Subject(Role.ADMIN, java.util.UUID.randomUUID(), true, "gm", Role.OWNER, 0), Set.of("blocks.data"), null, 0).allowed(),
                "the admins' \"*\" never reaches a content kind");
        assertTrue(t.evaluate(new RightsTable.Subject(Role.ADMIN, java.util.UUID.randomUUID(), true, "gm", Role.OWNER, 0), Set.of("code"), null, 0).allowed(),
                "\"*\" still reaches effect kinds");
        org.junit.jupiter.api.Assertions.assertThrows(Profiles.Invalid.class, () -> Profiles.parse("bad", "test", base.replace("kinds = [\"self.creative\",", "kinds = [\"items.nope\",")));
    }

    /** E2.7: confirm_first, ask_admin and the profile's above_rights are rows of the ask column, read back as lists. */
    @Test
    void asksAreRowsOfTheAskColumn() throws Exception {
        Policy policy = Policy.parse("preset = \"friends\"\n[safety]\nconfirm_first = [\"world.explosive\", \"build\"]\nask_admin = [\"others.harm\"]\n");
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        assertEquals(Set.of("world.explosive", "build"), t.askKeys(RightsTable.Ask.ON_ALLOW, RightsCompiler.ASK_REQUESTER));
        assertEquals(Set.of("others.harm"), t.askKeys(RightsTable.Ask.ON_REFUSE, RightsCompiler.ASK_ADMIN));
        assertTrue(t.askKeys(RightsTable.Ask.ON_REFUSE, RightsCompiler.ASK_OWNER).contains("*"), "survival-friends asks the owner now");
        RightsTable onPublic = RightsCompiler.compile(policy, RightsTableDiffTest.template("public"), List.of(), Map.of());
        assertFalse(onPublic.askKeys(RightsTable.Ask.ON_REFUSE, RightsCompiler.ASK_OWNER).contains("*"), "public refuses, never asks the owner at once");
        Gate g = gate(policy, true);
        assertEquals(policy.safety().confirmFirst(), g.asks().confirmFirst());
        assertEquals(policy.safety().askAdmin(), g.asks().askAdmin());
    }

    /** E2.11: an agent's own rows: deny through it, grant through it to a role and up, deny in a zone; edits that widen are grants. */
    @Test
    void agentRowsArePerGm() throws Exception {
        Policy policy = Policy.parse("""
                preset = "friends"
                [zones.spawn]
                from = [0, 0, 0]
                to = [10, 10, 10]
                [agents.careful]
                deny = ["world.explosive"]
                [agents.careful.grant]
                member = ["self.creative"]
                [agents.careful.deny_in]
                spawn = ["blocks"]
                """);
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        java.util.function.BiFunction<String, Role, RightsTable.Subject> who = (agent, role) ->
                new RightsTable.Subject(role, java.util.UUID.randomUUID(), true, agent, Role.ADMIN, 0);
        assertTrue(t.evaluate(who.apply("gm", Role.BUILDER), Set.of("world.explosive"), null, 0).allowed(), "builders may through gm");
        assertFalse(t.evaluate(who.apply("careful", Role.BUILDER), Set.of("world.explosive"), null, 0).allowed(), "not through careful");
        assertFalse(t.evaluate(who.apply("gm", Role.MEMBER), Set.of("self.creative"), null, 0).allowed(), "members may not through gm");
        assertTrue(t.evaluate(who.apply("careful", Role.MEMBER), Set.of("self.creative"), null, 0).allowed(), "careful gives it to members");
        var inSpawn = new RightsTable.Place("minecraft:overworld", new int[]{1, 1, 1}, new int[]{2, 2, 2});
        assertFalse(t.evaluate(who.apply("careful", Role.MEMBER), Set.of("blocks"), inSpawn, 0).allowed(), "careful refuses blocks at spawn");
        assertTrue(t.evaluate(who.apply("gm", Role.MEMBER), Set.of("blocks"), inSpawn, 0).allowed(), "gm does not");
        Exception bad = org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> Policy.parse("[agents.x.deny_in]\nnowhere = [\"blocks\"]\n"));
        assertTrue(bad.getMessage().contains("no zone nowhere"), bad.getMessage());
        Policy wider = Policy.parse("preset = \"friends\"\n[agents.careful]\ndeny = []\n[agents.careful.grant]\nguest = [\"self.creative\"]\n");
        String g = PolicyEdits.grants(Policy.parse("preset = \"friends\"\n[agents.careful]\ndeny = [\"world.explosive\"]\n[agents.careful.grant]\nmember = [\"self.creative\"]\n"), wider);
        assertTrue(g != null && g.contains("refuses less") && g.contains("gives self.creative to guest"), String.valueOf(g));
        // Review of E2.11: an agent's deny holds inside an agent_may arena too; mods cannot be denied by kind; moving a
        // zone an agent's deny_in names is a grant; a zone only deny_in names still guards places.
        Policy arena = Policy.parse("""
                preset = "friends"
                [zones.arena]
                from = [0, 0, 0]
                to = [10, 10, 10]
                agent_may = ["world.explosive"]
                [agents.careful]
                deny = ["world.explosive"]
                """);
        RightsTable ta = RightsCompiler.compile(arena, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        var unasked = new RightsTable.Subject(Role.MEMBER, null, true, "careful", Role.ADMIN, 0);
        var inArena = new RightsTable.Place("minecraft:overworld", new int[]{1, 1, 1}, new int[]{2, 2, 2});
        assertFalse(ta.evaluate(unasked, Set.of("world.explosive"), inArena, 0).allowed(), "careful's deny beats the arena's grant");
        assertTrue(ta.evaluate(new RightsTable.Subject(Role.MEMBER, null, true, "gm", Role.ADMIN, 0), Set.of("world.explosive"), inArena, 0).allowed(),
                "gm may in the arena");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> Policy.parse("[agents.x]\ndeny = [\"mods\"]\n"))
                .getMessage().contains("mods is never refused"));
        String moved = PolicyEdits.grants(policy, Policy.parse(policy.toString().isEmpty() ? "" : """
                preset = "friends"
                [zones.spawn]
                from = [100, 0, 100]
                to = [110, 10, 110]
                [agents.careful]
                deny = ["world.explosive"]
                [agents.careful.grant]
                member = ["self.creative"]
                [agents.careful.deny_in]
                spawn = ["blocks"]
                """));
        assertTrue(moved != null && moved.contains("zone spawn moved"), String.valueOf(moved));
        assertTrue(policy.guardsPlaces(), "deny_in's zone guards places");
    }

    /**
     * P1: rows through one mind ({@code [agents.gm.minds.<name>]}): the owner lets members ask the event's mind for what
     * they may not do themselves, until a set time. Only through that mind, only until then; another mind of the same
     * agent stays at the member's own rights; widening such a section is a grant.
     */
    @Test
    void mindRowsHoldThroughThatMindUntilTheirEnd() throws Exception {
        Policy policy = Policy.parse("""
                preset = "friends"
                timezone = "UTC"
                [agents.gm.minds.god]
                until = 2026-12-07T23:00:00
                [agents.gm.minds.god.grant]
                member = ["self.creative"]
                [agents.gm.minds.calm]
                deny = ["world.explosive"]
                """);
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        java.util.function.BiFunction<String, Role, RightsTable.Subject> through = (mind, role) ->
                new RightsTable.Subject(role, java.util.UUID.randomUUID(), true, "gm", Role.ADMIN, 0, Set.of(), List.of(), mind);
        long before = java.time.Instant.parse("2026-12-07T22:59:00Z").toEpochMilli(), after = java.time.Instant.parse("2026-12-07T23:00:00Z").toEpochMilli();
        assertTrue(t.evaluate(through.apply("god", Role.MEMBER), Set.of("self.creative"), null, before).allowed(), "a member through the god, before 23:00");
        assertFalse(t.evaluate(through.apply("god", Role.MEMBER), Set.of("self.creative"), null, after).allowed(), "at 23:00 the row is gone");
        assertFalse(t.evaluate(through.apply("helper", Role.MEMBER), Set.of("self.creative"), null, before).allowed(), "another mind: the member's own rights");
        assertFalse(t.evaluate(through.apply(null, Role.MEMBER), Set.of("self.creative"), null, before).allowed(), "the agent itself: neither");
        assertFalse(t.evaluate(through.apply("calm", Role.BUILDER), Set.of("world.explosive"), null, before).allowed(), "calm refuses explosives");
        assertTrue(t.evaluate(through.apply("god", Role.BUILDER), Set.of("world.explosive"), null, before).allowed(), "the god does not");
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> Policy.parse("[agents.gm.minds.god]\nuntil = \"tonight\"\n"))
                .getMessage().contains("until"));
        String g = PolicyEdits.grants(Policy.parse("preset = \"friends\""), policy);
        assertTrue(g != null && g.contains("mind god") && g.contains("self.creative"), String.valueOf(g));
        assertTrue(PolicyEdits.grants(policy, Policy.parse(policy.toString().isEmpty() ? "" : """
                preset = "friends"
                timezone = "UTC"
                [agents.gm.minds.god]
                until = 2026-12-08T23:00:00
                [agents.gm.minds.god.grant]
                member = ["self.creative"]
                [agents.gm.minds.calm]
                deny = ["world.explosive"]
                """)).contains("longer"), "a later until is a grant too");
        String sooner = PolicyEdits.grants(policy, Policy.parse("""
                preset = "friends"
                timezone = "UTC"
                [agents.gm.minds.god]
                until = 2026-12-07T23:00:00
                [agents.gm.minds.god.grant]
                member = ["self.creative"]
                [agents.gm.minds.calm]
                deny = ["world.explosive"]
                until = 2000-01-01T00:00:00
                """));
        assertTrue(sooner != null && sooner.contains("mind calm refuses for less time"), "an end to a refusal is a grant: " + sooner);
        assertTrue(org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () -> Policy.parse("[agents.gm.minds.Chaos-God]\ndeny = []\n"))
                .getMessage().contains("a mind's name"), "a name no mind can have is refused");
    }
}
