package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Step 9: roles below one's own with a duration, zones and quotas in policy.toml, hourly quotas, the friends template. */
class LadderTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    @Test
    void rolesOnlyBelowYourOwnAndTheyExpire(@TempDir Path dir) {
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        UUID bob = UUID.randomUUID();
        assertNull(roles.set(bob, "Bob", Role.BUILDER, Roles.parse("3h"), Role.ADMIN, "Ann"));
        assertEquals(Role.BUILDER, roles.of(bob));
        assertNotNull(roles.set(bob, "Bob", Role.ADMIN, null, Role.ADMIN, "Ann"), "an admin cannot make an admin");
        assertNotNull(roles.set(bob, "Bob", Role.OWNER, null, Role.OWNER, "console"), "owner is never granted");
        assertEquals(Role.BUILDER, new Roles(dir.resolve("roles.json"), now::get).of(bob), "kept on disk");
        now.addAndGet(Duration.ofHours(3).toMillis());
        assertNull(roles.of(bob), "expired");
        assertEquals(Duration.ofMinutes(90), Roles.parse("1h30m"));
        assertNull(Roles.parse("soon"));
    }

    @Test
    void zonesAndQuotasParse() throws Exception {
        Policy p = Policy.parse("""
                [zones.spawn]
                dim = "overworld"
                from = [-10, -64, -10]
                to = [10, 320, 10]
                deny = ["build", "almighty.area"]
                [zones.arena]
                from = [100, 0, 100]
                to = [200, 100, 200]
                agent_may = ["build"]
                [quotas]
                build_blocks = 10
                """);
        Policy.Zone spawn = p.zones().get("spawn");
        assertEquals("minecraft:overworld", spawn.dim());
        assertTrue(spawn.deny().contains("area"), "almighty. prefix accepted");
        assertTrue(spawn.meets("minecraft:overworld", new int[]{5, 64, 5}, new int[]{50, 64, 50}));
        assertTrue(!spawn.holds("minecraft:overworld", new int[]{5, 64, 5}, new int[]{50, 64, 50}));
        assertTrue(!spawn.meets("minecraft:the_nether", new int[]{0, 0, 0}, new int[]{0, 0, 0}));
        assertEquals(10, p.numbers().get(PolicyNumbers.Key.BUILD_BLOCKS));
        Policy.Zone bots = Policy.parse("[zones.b]\nfrom = [0,0,0]\nto = [1,1,1]\ndeny = [\"bots\"]").zones().get("b");
        assertTrue(bots.denies(Node.BOTS) && bots.denies(Node.BOTS_ADMIN) && !bots.denies(Node.BUILD), "bots covers bots.admin");
        assertEquals(PolicyNumbers.DEFAULT.get(PolicyNumbers.Key.GIVE_ITEMS), p.numbers().get(PolicyNumbers.Key.GIVE_ITEMS));
        PolicyNumbers agent = Policy.parse("[quotas]\ncalls_per_minute = 30\nbot_minutes = 0").numbers();
        assertEquals(30, agent.get(PolicyNumbers.Key.CALLS_PER_MINUTE));
        assertEquals(0, agent.get(PolicyNumbers.Key.BOT_MINUTES));
        assertEquals(PolicyNumbers.DEFAULT.get(PolicyNumbers.Key.CALLS_PER_MINUTE), p.numbers().get(PolicyNumbers.Key.CALLS_PER_MINUTE));
        assertTrue(Policy.parse("[quotas]\ncalls_per_minute = 0").numbers().wider(PolicyNumbers.DEFAULT, PolicyNumbers.QUOTAS), "0 is no limit: wider");
        // Calls_per_minute is per scope; the agent's ceiling is 20 times it unless set.
        assertEquals(30 * PolicyNumbers.AGENT_FACTOR, agent.get(PolicyNumbers.Key.AGENT_CALLS_PER_MINUTE));
        assertEquals(24_000, p.numbers().get(PolicyNumbers.Key.AGENT_CALLS_PER_MINUTE));
        assertEquals(500, Policy.parse("[quotas]\nagent_calls_per_minute = 500").numbers().get(PolicyNumbers.Key.AGENT_CALLS_PER_MINUTE));
        assertTrue(Policy.parse("[quotas]\nagent_calls_per_minute = 30000").numbers().wider(PolicyNumbers.DEFAULT, PolicyNumbers.QUOTAS), "a higher ceiling is wider");
        assertFalse(Policy.parse("[quotas]\nagent_calls_per_minute = 500").numbers().wider(PolicyNumbers.DEFAULT, PolicyNumbers.QUOTAS));
        assertTrue(!agent.wider(PolicyNumbers.DEFAULT, PolicyNumbers.QUOTAS));
        for (String bad : new String[]{"[zones.x]\nfrom = [1, 2]\nto = [1, 2, 3]", "[zones.x]\nfrom = [0,0,0]\nto = [1,1,1]\ndeny = [\"fly\"]",
                "[quotas]\nbuild_blocks = -1", "[quotas]\nbots = 3", "[quotas]\nbot_minutes = -5",
                // Nodes no zone check enforces are refused, not silently ignored; a dimension must be an id.
                "[zones.x]\nfrom = [0,0,0]\nto = [1,1,1]\ndeny = [\"give.self\"]", "[zones.x]\nfrom = [0,0,0]\nto = [1,1,1]\nagent_may = [\"command\"]",
                "[zones.x]\ndim = \"Over World\"\nfrom = [0,0,0]\nto = [1,1,1]"}) {
            assertThrows(Policy.Invalid.class, () -> Policy.parse(bad), bad);
        }
    }

    private static ua.zentix.almighty.policy.rights.Usage.Need need(String counter, long amount, long perHour) {
        return new ua.zentix.almighty.policy.rights.Usage.Need(
                new ua.zentix.almighty.policy.rights.RightsTable.HowMuch("rate", counter, perHour, ua.zentix.almighty.policy.rights.RightsCompiler.HOUR), amount);
    }

    @Test
    void hourlyQuota() {
        var q = new ua.zentix.almighty.policy.rights.Usage(now::get);
        UUID a = UUID.randomUUID();
        assertNull(q.charge(a.toString(), java.util.List.of(need("build.blocks", 8, 10))));
        var over = q.charge(a.toString(), java.util.List.of(need("build.blocks", 3, 10)));
        assertNotNull(over);
        var e = Charges.overLimit(over, null);
        assertEquals(429, e.status());
        assertEquals("quota", e.code());
        assertEquals("Over the hourly quota build.blocks (8 of 10 used in the last hour; this call needs 3)", e.getMessage());
        assertNull(q.charge(UUID.randomUUID().toString(), java.util.List.of(need("build.blocks", 10, 10))));
        assertNull(q.charge("agent:gm", java.util.List.of(need("build.blocks", 10, 10))));
        assertNotNull(q.charge("agent:gm", java.util.List.of(need("build.blocks", 1, 10))), "the agent's own builds have a budget too");
        q.prune();
        assertNotNull(q.charge(a.toString(), java.util.List.of(need("build.blocks", 3, 10))), "prune keeps live windows");
        now.addAndGet(ua.zentix.almighty.policy.rights.RightsCompiler.HOUR);
        assertNull(q.charge(a.toString(), java.util.List.of(need("build.blocks", 10, 10))));
    }

    /** A command that gives and summons is charged all or nothing, so a refusal takes nothing. */
    @Test
    void chargeAllIsAllOrNothing() {
        var q = new ua.zentix.almighty.policy.rights.Usage(now::get);
        assertNull(q.charge("p", java.util.List.of(need("give.items", 5, 10), need("summons", 2, 3))));
        var over = q.charge("p", java.util.List.of(need("give.items", 5, 10), need("summons", 2, 3)));
        assertNotNull(over);
        assertEquals("summons", over.row().counter());
        // The refused call took no items: 5 more still fit.
        assertNull(q.charge("p", java.util.List.of(need("give.items", 5, 10), need("summons", 0, 3))));
        assertNotNull(q.charge("p", java.util.List.of(need("give.items", 1, 10))));
    }

    @Test
    void summonsQuotaParses() throws Exception {
        assertEquals(300, Policy.parse("").numbers().get(PolicyNumbers.Key.SUMMONS));
        assertEquals(7, Policy.parse("[quotas]\nsummons = 7").numbers().get(PolicyNumbers.Key.SUMMONS));
        assertNotNull(PolicyEdits.grants(Policy.parse(""), Policy.parse("[quotas]\nsummons = 900")), "a larger summons quota grants");
    }

    @Test
    void freshInstallTemplateIsFriends(@TempDir Path dir) {
        Policies p = new Policies(dir.resolve("policy.toml"));
        p.load(Policy.template(Policy.Preset.FRIENDS));
        assertEquals(Policy.Preset.FRIENDS, p.current().preset());
        assertEquals(Role.MEMBER, p.current().floor("gm"));
    }
}
