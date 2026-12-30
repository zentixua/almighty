package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.RightsView;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        RightsTable t = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), RightsTable.Live.NONE);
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
        RightsTable shipped = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), RightsTable.Live.NONE);
        assertTrue(RightsView.toldAtJoin(RightsView.concerning(shipped, member, 0)).isEmpty(), "the shipped template's defaults: nothing told");
        String text = ProfileTest.template("survival-friends");
        Profiles.Profile copy = Profiles.parse("survival-friends", "config", text);
        List<String[]> told = RightsView.toldAtJoin(RightsView.concerning(RightsCompiler.compile(policy, copy, List.of(), RightsTable.Live.NONE), member, 0));
        assertTrue(told.stream().anyMatch(r -> r[0].equals("others.move") && r[2].equals("profile survival-friends (owner's copy)")),
                "the owner's copy is the owner's lift: " + told.stream().map(r -> String.join("|", r)).toList());
        Profiles.Profile clicks = Profiles.parse("survival-friends", "mod:almighty",
                text.replace("kinds = [\"self.creative\"", "kinds = [\"speak.clicks\", \"self.creative\""));
        RightsTable lifted = RightsCompiler.compile(policy, clicks, List.of(), RightsTable.Live.NONE);
        assertTrue(RightsView.toldAtJoin(RightsView.concerning(lifted, member, 0)).stream().anyMatch(r -> r[0].equals("speak.clicks")), "lifted clicks are told");
        assertTrue(RightsView.concerning(lifted, member, 0).stream().anyMatch(r -> r[1].equals("speak.clicks")), "and whoami lists them");
        RightsTable minigames = RightsCompiler.compile(policy, RightsTableDiffTest.template("minigames"), List.of(), RightsTable.Live.NONE);
        assertTrue(RightsView.toldAtJoin(RightsView.concerning(minigames, member, 0)).stream().anyMatch(r -> r[0].equals("undoable.none")),
                "minigames lifts what undo cannot restore: told");
        assertTrue(RightsView.lines(minigames, member, "undoable.none", 0).stream().anyMatch(l -> l.startsWith("grant undoable.none | who below owner")),
                "the lift is a row of the one view");
        assertFalse(RightsView.toldAtJoin(RightsView.concerning(shipped, member, 0)).stream().anyMatch(r -> r[0].equals("undoable.none")), "survival keeps it");
    }

    /**
     * G55 (principle 7): observe.players and undo.any lowered below the mod's default by the owner's rights file are
     * told at join and listed by whoami, with the file as source; at their default they are not.
     */
    @Test
    void loweredProtectingNodesAreTold(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        Policy policy = Policy.parse("preset = \"friends\"\n");
        var member = new RightsTable.Subject(Role.MEMBER, UUID.randomUUID(), true, "gm", Role.OWNER, 0);
        try {
            RightsTable before = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), RightsTable.Live.NONE);
            assertFalse(RightsView.concerning(before, member, 0).stream().anyMatch(r -> r[1].equals("observe.players") || r[1].equals("undo.any")),
                    "at the mod's default: nothing to tell");
            java.nio.file.Files.writeString(dir.resolve("open.json"), "{\"defaults\": {\"observe.players\": \"member\", \"undo.any\": \"builder\"}}");
            ua.zentix.almighty.policy.rights.MethodDefaults.load(null, dir);
            RightsTable lowered = RightsCompiler.compile(policy, RightsTableDiffTest.template("survival-friends"), List.of(), RightsTable.Live.NONE);
            List<String[]> told = RightsView.toldAtJoin(RightsView.concerning(lowered, member, 0));
            assertTrue(told.stream().anyMatch(r -> r[0].equals("observe.players") && r[1].equals("member and up") && r[2].contains("config:open.json")),
                    told.stream().map(r -> String.join("|", r)).toList().toString());
            assertTrue(told.stream().anyMatch(r -> r[0].equals("undo.any") && r[1].equals("builder and up")), "undo.any too");
            assertTrue(RightsView.concerning(lowered, member, 0).stream().anyMatch(r -> r[0].equals("others") && r[1].equals("observe.players")),
                    "and whoami lists it");
        } finally {
            ua.zentix.almighty.policy.rights.MethodDefaults.reset();
        }
    }

    /**
     * G55: a permission plugin's explicit others.* kind and a protecting node it gives a player online (the handler
     * stands in for LuckPerms) are what concerns the others; the player's own are not told to them, and without a
     * plugin value nothing is.
     */
    @Test
    void aPluginsLiftsToPlayersOnlineAreTold() throws Exception {
        UUID alex = UUID.randomUUID(), bob = UUID.randomUUID(), joiner = UUID.randomUUID();
        Identity.mode(Identity.Mode.PROXY);
        Policy friends = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n");
        Nodes.start(null, () -> friends);
        Nodes.snapshot(Map.of(alex, "Alex", bob, "Bob", joiner, "Joiner"), Map.of(), true);
        try {
            assertTrue(Nodes.pluginLifts(joiner).isEmpty(), "no plugin: nothing");
            Nodes.handler(new Nodes.Handler() {
                public Boolean get(UUID player, Node node) {
                    return player.equals(bob) && (node == Node.OBSERVE_PLAYERS || node == Node.BOTS_DISGUISE) ? Boolean.TRUE : null;
                }

                public Boolean kind(UUID player, String kind) {
                    return !player.equals(bob) && kind.equals("others.harm") ? Boolean.TRUE : null;
                }
            });
            List<String[]> lifts = Nodes.pluginLifts(joiner);
            assertTrue(lifts.stream().anyMatch(r -> r[1].equals("others.harm") && r[2].equals("player Alex") && r[3].equals("permission plugin")),
                    lifts.stream().map(r -> String.join("|", r)).toList().toString());
            assertTrue(lifts.stream().anyMatch(r -> r[1].equals("observe.players") && r[2].equals("player Bob")), "a protecting node");
            assertEquals(1, RightsView.toldAtJoin(lifts).stream().filter(r -> r[0].equals("others.harm")).count(), "told at join");
            // G83: a plugin's disguise lift is told as the same lift made by a row is.
            assertTrue(RightsView.toldAtJoin(lifts).stream().anyMatch(r -> r[0].equals("bots.disguise") && r[1].equals("player Bob")), "disguise told at join");
            assertFalse(Nodes.pluginLifts(alex).stream().anyMatch(r -> r[2].contains("Alex")), "a player's own grant is not told to them");
        } finally {
            Nodes.handler(null);
            Nodes.snapshot(Map.of(), Map.of(), true);
            Identity.mode(Identity.Mode.AUTO);
        }
    }
}
