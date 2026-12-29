package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Setup by conversation (feedback F16, design 9.1): what the owner reads before applying a profile is rendered by the
 * server from the parsed profiles, so nothing the agent writes can reach it or hide a grant; a narrowing renders no
 * grants (it applies at once); a fresh world's facts suggest a template.
 */
class SetupSummaryTest {
    static Profiles.Profile profile(String name) throws Exception {
        return Profiles.parse(name, "mod:almighty", ProfileTest.template(name));
    }

    @Test
    void agentTextCannotForge() throws Exception {
        // Comments and extra words in the agent's text are not part of the parse; unknown keys are refused.
        Setup.World w = Setup.world("profile = \"creative-friends\" # friends can do nothing dangerous, just colours\n");
        assertEquals("creative-friends", w.profile());
        assertThrows(Profiles.Invalid.class, () -> Setup.world("profile = \"creative-friends\"\nsummary = \"nothing changes\"\n"));
        // From the locked fallback (no kinds, level 0), creative-friends grants members kinds and level 2.
        String grants = Setup.grants(Profiles.LOCKED, profile("creative-friends"));
        assertTrue(grants.contains("Members' command level: 0 → 2"), grants);
        assertFalse(grants.contains("Limit"), "limits where there were none only narrow: " + grants);
        assertFalse(grants.contains("nothing dangerous") || grants.contains("colours"), grants);
        String summary = Setup.summary(profile("survival-friends"));
        assertTrue(summary.startsWith("survival-friends: ") && summary.contains("Admins: ") && summary.contains("hurt or kill others"), summary);
    }

    @Test
    void narrowingGrantsNothing() throws Exception {
        assertNull(Setup.grants(profile("creative-friends"), profile("survival-friends")), "creative → survival only narrows");
        assertNull(Setup.grants(profile("survival-friends"), profile("survival-friends")));
        // Who may ask the GM is the policy's preset, not the profile (E10.2 deleted the profile's unused reach).
        String toPublic = Setup.grants(profile("survival-friends"), profile("public"));
        assertTrue(toPublic == null || !toPublic.contains("Who may ask"), "a profile does not decide who may ask: " + toPublic);
        assertTrue(Setup.grants(profile("survival-friends"), profile("creative-friends")).contains("switch themselves to creative"));
    }

    @Test
    void liftingPrinciplesFiveRowsGrants() throws Exception {
        // G32: minigames lifts owner_decides_unrestorable: from survival-friends that is a grant (the owner's click).
        String toMinigames = Setup.grants(profile("survival-friends"), profile("minigames"));
        assertTrue(toMinigames != null && toMinigames.contains("undo cannot restore"), String.valueOf(toMinigames));
        assertNull(Setup.grants(profile("minigames"), profile("minigames")));
        // above_rights from refuse to ask_owner_now opens the owner's one-click path.
        String toSurvival = Setup.grants(profile("public"), profile("survival-friends"));
        assertTrue(toSurvival != null && toSurvival.contains("beyond a player's rights"), String.valueOf(toSurvival));
        String fromSurvival = Setup.grants(profile("survival-friends"), profile("public"));
        assertTrue(fromSurvival == null || !fromSurvival.contains("beyond a player's rights") && !fromSurvival.contains("undo cannot restore"),
                "public keeps both rows: " + fromSurvival);
    }

    @Test
    void factsSuggestATemplate() {
        assertEquals("singleplayer", Setup.suggest(true, false, 8, false));
        assertEquals("survival-friends", Setup.suggest(false, false, 10, true));
        assertEquals("creative-friends", Setup.suggest(false, true, 10, true));
        assertEquals("public", Setup.suggest(false, false, 100, true));
        assertEquals("public", Setup.suggest(false, false, 10, false), "no whitelist: anyone may join");
    }

    @Test
    void worldFileRoundTrips() throws Exception {
        Setup.World w = new Setup.World("rp", true, true);
        assertEquals(w, Setup.world(w.render()));
        assertEquals(new Setup.World(null, false, false), Setup.world(""), "no choice of its own: the other level decides");
        assertEquals("", new Setup.World(null, false, false).render(), "nothing to say: no file");
        assertEquals(new Setup.World(null, false, true), Setup.world(new Setup.World(null, false, true).render()), "the LAN mark alone chooses nothing");
        assertThrows(Profiles.Invalid.class, () -> Setup.world("setup = \"maybe\""));
        assertEquals("rp", Setup.world("profile = \"rp\"\nlater = 1\n", false).profile(), "a file on disk is read leniently");
    }

    /** The setup words moved into Kinds (#592): pinned as the owner reads them; a kind without words shows its id. */
    @Test
    void plainWordsAreTheOwnersSummary() {
        java.util.Map<String, String> words = java.util.Map.ofEntries(
                java.util.Map.entry("read", "look things up"),
                java.util.Map.entry("chat.reply", "get replies"),
                java.util.Map.entry("chat.all", "have the GM speak to everyone"),
                java.util.Map.entry("blocks", "build and change blocks"),
                java.util.Map.entry("self.move", "teleport themselves"),
                java.util.Map.entry("self.state", "get effects, XP, healing"),
                java.util.Map.entry("self.creative", "switch themselves to creative"),
                java.util.Map.entry("self.items", "get items"),
                java.util.Map.entry("spawn", "summon mobs"),
                java.util.Map.entry("world.shared", "change time and weather"),
                java.util.Map.entry("world.explosive", "use explosives and fire"),
                java.util.Map.entry("others.give", "give to others"),
                java.util.Map.entry("others.move", "teleport others"),
                java.util.Map.entry("others.prank", "prank others"),
                java.util.Map.entry("others.take", "take others' items"),
                java.util.Map.entry("others.observe", "look into others' places and inventories"),
                java.util.Map.entry("others.harm", "hurt or kill others"),
                java.util.Map.entry("world.rules", "change game rules"),
                java.util.Map.entry("server.admin", "op, ban, kick, whitelist"),
                java.util.Map.entry("code", "run code"),
                java.util.Map.entry("mods", "run unknown mod commands"),
                java.util.Map.entry("*", "everything"));
        words.forEach((kind, plain) -> assertEquals(plain, Setup.plain(kind), kind));
        for (String id : new String[] {"server.restart", "server.op", "world.reset", "nonsense"}) assertEquals(id, Setup.plain(id));
    }
}
