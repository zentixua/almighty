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
}
