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

    /**
     * G35 (principle 7): the shipped template's own others.* rows are not told at join, but the same rows from the
     * owner's copy are, and a lifted speak.clicks or undoable.none is told whatever its source; whoami lists them too.
     */
    @Test
    void ownersCopyAndLiftedPrinciplesAreToldAtJoin() throws Exception {
        Policy policy = Policy.parse("preset = \"friends\"\n");
        var member = new RightsTable.Subject(Role.MEMBER, UUID.randomUUID(), true, "gm", Role.OWNER, 0);
        RightsTable shipped = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), Map.of());
        assertTrue(RightsView.liftedForJoin(shipped, member, 0).isEmpty(), "the shipped template's defaults: nothing told");
        String text = ProfileTest.template("survival-friends");
        Profiles.Profile copy = Profiles.parse("survival-friends", "config", text);
        List<String[]> told = RightsView.liftedForJoin(RightsCompiler.compile(policy, copy, List.of(), Map.of()), member, 0);
        assertTrue(told.stream().anyMatch(r -> r[0].equals("others.move") && r[2].equals("profile survival-friends (owner's copy)")),
                "the owner's copy is the owner's lift: " + told.stream().map(r -> String.join("|", r)).toList());
        Profiles.Profile clicks = Profiles.parse("survival-friends", "mod:almighty",
                text.replace("kinds = [\"self.creative\"", "kinds = [\"speak.clicks\", \"self.creative\""));
        RightsTable lifted = RightsCompiler.compile(policy, clicks, List.of(), Map.of());
        assertTrue(RightsView.liftedForJoin(lifted, member, 0).stream().anyMatch(r -> r[0].equals("speak.clicks")), "lifted clicks are told");
        assertTrue(RightsView.concerning(lifted, member, 0).stream().anyMatch(r -> r[1].equals("speak.clicks")), "and whoami lists them");
        RightsTable minigames = RightsCompiler.compile(policy, RightsTableDiffTest.template("minigames"), List.of(), Map.of());
        assertTrue(RightsView.liftedForJoin(minigames, member, 0).stream().anyMatch(r -> r[0].equals("undoable.none")),
                "minigames lifts what undo cannot restore: told");
        assertTrue(RightsView.lines(minigames, member, "undoable.none", 0).stream().anyMatch(l -> l.startsWith("grant undoable.none | who below owner")),
                "the lift is a row of the one view");
        assertFalse(RightsView.liftedForJoin(shipped, member, 0).stream().anyMatch(r -> r[0].equals("undoable.none")), "survival keeps it");
    }
}
