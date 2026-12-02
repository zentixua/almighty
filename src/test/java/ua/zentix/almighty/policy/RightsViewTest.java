package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.RightsView;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** E2.13: one view of the rights table: the compiled rows that apply to a subject, each with its source. */
class RightsViewTest {
    @Test
    void listsTheRowsThatApplyWithTheirSources() throws Exception {
        Policy policy = Policy.parse("""
                preset = "friends"
                [zones.spawn]
                from = [0, 0, 0]
                to = [10, 10, 10]
                deny = ["build"]
                """);
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        var member = new RightsTable.Subject(Role.MEMBER, UUID.randomUUID(), true, "gm", Role.OWNER, 0);
        List<String> all = RightsView.lines(t, member, null, 0);
        assertTrue(all.stream().anyMatch(l -> l.startsWith("grant blocks | who member and up | where anywhere | source profile survival-friends")), String.join("\n", all));
        assertTrue(all.stream().anyMatch(l -> l.contains("source node default")), "method defaults are rows too");
        assertTrue(all.stream().anyMatch(l -> l.startsWith("refuse node:build | who below owner | where meeting zone spawn | source zone spawn")), String.join("\n", all));
        assertTrue(all.stream().anyMatch(l -> l.startsWith("amount * ") && l.contains("source policy.toml quotas")), "quotas are rows");
        List<String> explosive = RightsView.lines(t, member, "world.explosive", 0);
        assertTrue(explosive.stream().allMatch(l -> l.contains("world.explosive") || l.contains(" * ") || l.startsWith("amount *")), String.join("\n", explosive));
        assertFalse(explosive.stream().anyMatch(l -> l.startsWith("grant blocks")), "only that kind's rows and *");
        // A builder's grant of world.explosive is not the member's.
        assertFalse(explosive.stream().anyMatch(l -> l.startsWith("grant world.explosive")), String.join("\n", explosive));
        var builder = new RightsTable.Subject(Role.BUILDER, UUID.randomUUID(), true, "gm", Role.OWNER, 0);
        assertTrue(RightsView.lines(t, builder, "world.explosive", 0).stream().anyMatch(l -> l.startsWith("grant world.explosive | who builder and up")));
    }
}
