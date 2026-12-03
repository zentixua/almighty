package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** policy.toml: the template parses, mistakes are named, floors follow the preset and never pass the ceiling. */
class PolicyTest {
    /** The status a gate gives a member's request of {@code command} (200: passes the gate; 202 asked; 403 refused). */
    private static int status(Gate g, Tickets tickets, String command) {
        String t = UUID.randomUUID().toString().replace("-", "");
        tickets.mint(t, UUID.randomUUID(), "Member", "gm", 1, true);
        com.google.gson.JsonObject p = new com.google.gson.JsonObject();
        com.google.gson.JsonArray c = new com.google.gson.JsonArray();
        c.add(command);
        p.add("commands", c);
        p.addProperty("for", t);
        try {
            g.check(new ua.zentix.almighty.bridge.Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"),
                    "127.0.0.1"), "command", p);
            return 200;
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            return e.status();
        }
    }

    private static Gate gate(Tickets tickets) throws Exception {
        Gate g = new Gate(Policies.of(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"")), tickets,
                (id, node) -> Role.MEMBER.atLeast(node.defaultRole()), n -> false);
        g.confirmations(new Confirmations(System::currentTimeMillis), x -> {});
        return g;
    }

    @Test
    void templateIsTodaysBehaviour() throws Exception {
        Policy p = Policy.parse(Policy.template(Policy.Preset.PRIVATE));
        assertEquals(Policy.Preset.PRIVATE, p.preset());
        assertEquals(Role.OWNER, p.ceiling("gm"));
        assertEquals(Role.OWNER, p.floor("gm"), "private: the floor is the ceiling, everything as before");
        assertEquals(Role.ADMIN, p.ceiling("builder"), "unlisted agents default below owner");
        assertEquals(Policy.defaults().floor("gm"), Role.OWNER, "a missing or broken file falls back to the same");
    }

    @Test
    void floorsFollowThePreset() throws Exception {
        Policy friends = Policy.parse("preset = \"friends\"\n[agents.gm]\nceiling = \"owner\"\n[agents.mod]\nceiling = \"admin\"\nfloor = \"builder\"");
        assertEquals(Role.MEMBER, friends.floor("gm"));
        assertEquals(Role.BUILDER, friends.floor("mod"), "an explicit floor");
        Policy pub = Policy.parse("preset = \"public\"");
        assertEquals(Role.GUEST, pub.floor("gm"));
        Policy low = Policy.parse("preset = \"private\"\n[agents.narrator]\nceiling = \"member\"");
        assertEquals(Role.MEMBER, low.floor("narrator"), "never above the ceiling");
    }

    @Test
    void ownersAreUuids() throws Exception {
        UUID id = UUID.randomUUID();
        assertTrue(Policy.parse("owners = [\"" + id + "\"]").owners().contains(id));
        Policy.Invalid e = assertThrows(Policy.Invalid.class, () -> Policy.parse("owners = [\"ZentixUA\"]"));
        assertTrue(e.getMessage().contains("not a UUID"), e.getMessage());
    }

    @Test
    void mistakesAreNamed() {
        for (String[] c : new String[][]{
                {"preset = \"open\"", "preset"},
                {"identity = \"none\"", "identity"},
                {"colour = 1", "unknown key colour"},
                {"[agents.gm]\nceiling = \"god\"", "agents.gm.ceiling"},
                {"[agents.gm]\nceiling = \"member\"\nfloor = \"admin\"", "above its ceiling"},
                {"[agents.gm]\nlimit = 3", "agents.gm: unknown key limit"},
                // PURGE-345: no aliases or old keys: a command name in [safety] and policy.toml's version are mistakes.
                {"[safety]\nconfirm_first = [\"tp\"]", "not an effect kind or method: tp"},
                {"[safety]\nask_admin = [\"time\"]", "not an effect kind or method: time"},
                {"version = 2", "unknown key version"},
                {"preset = ", "not valid TOML"}}) {
            Policy.Invalid e = assertThrows(Policy.Invalid.class, () -> Policy.parse(c[0]), c[0]);
            assertTrue(e.getMessage().contains(c[1]), c[0] + " → " + e.getMessage());
        }
    }

    @Test
    void badFileKeepsTheLastGoodPolicy(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        var file = dir.resolve("policy.toml");
        Policies p = new Policies(file);
        p.load(Policy.Preset.PRIVATE);
        assertTrue(java.nio.file.Files.readString(file).contains("preset = \"private\""), "template written");
        java.nio.file.Files.writeString(file, "preset = \"friends\"");
        assertEquals(null, p.reload());
        assertEquals(Policy.Preset.FRIENDS, p.current().preset());
        java.nio.file.Files.writeString(file, "preset = \"chaos\"");
        assertTrue(p.reload().contains("preset"));
        assertEquals(Policy.Preset.FRIENDS, p.current().preset(), "the previous policy stays");
        // At startup there is no previous policy: a broken file locks down instead of opening up.
        Policies fresh = new Policies(file);
        fresh.load(Policy.Preset.PRIVATE);
        assertEquals(Policy.Preset.PUBLIC, fresh.current().preset());
        assertEquals(Role.GUEST, fresh.current().floor("gm"));
        assertTrue(fresh.current().owners().isEmpty());
    }

    /** Plan 4.5: timezone (audit days, times shown) and privacy_notice (on unless turned off; turning it off is a grant). */
    @Test
    void timezoneAndPrivacyNotice() throws Exception {
        Policy p = Policy.parse(Policy.template(Policy.Preset.FRIENDS));
        assertTrue(p.safety().privacyNotice(), "the template tells joining players");
        assertEquals(java.time.ZoneId.systemDefault(), p.timezone(), "unset: the machine's zone");
        assertEquals(java.time.ZoneId.of("Europe/Warsaw"), Policy.parse("timezone = \"Europe/Warsaw\"").timezone());
        Policy quiet = Policy.parse("[safety]\nprivacy_notice = false");
        assertTrue(!quiet.safety().privacyNotice());
        for (String bad : new String[]{"timezone = \"Mars/Olympus\"", "[safety]\nprivacy_notice = \"yes\""}) {
            Policy.Invalid e = assertThrows(Policy.Invalid.class, () -> Policy.parse(bad), bad);
            assertTrue(e.getMessage().contains(bad.contains("timezone") ? "timezone" : "privacy_notice"), e.getMessage());
        }
        assertTrue(PolicyEdits.grants(Policy.parse(""), quiet) != null, "silencing the notice needs an approval");
        assertEquals(null, PolicyEdits.grants(quiet, Policy.parse("")), "turning it on does not");
    }

    /** Rights audit m5: mojang → auto verifies Floodgate players too, so it is a grant; auto → mojang restricts. */
    @Test
    void identityOrder() throws Exception {
        Policy mojang = Policy.parse("identity = \"mojang\"\n"), auto = Policy.parse("identity = \"auto\"\n"),
                proxy = Policy.parse("identity = \"proxy\"\n"), offline = Policy.parse("identity = \"offline\"\n");
        assertTrue(PolicyEdits.grants(mojang, auto) != null);
        assertTrue(PolicyEdits.grants(auto, proxy) != null);
        assertTrue(PolicyEdits.grants(proxy, offline) != null);
        assertEquals(null, PolicyEdits.grants(auto, mojang));
        assertEquals(null, PolicyEdits.grants(offline, proxy));
    }

    /** Plan 4.5/7.2: per-agent MCP defaults are read, and named mistakes. */
    @Test
    void agentProfileAndImages() throws Exception {
        Policy p = Policy.parse("[agents.local]\nceiling = \"member\"\nprofile = \"compact\"\nimages = false");
        assertEquals("compact", p.profile("local"));
        assertEquals(Boolean.FALSE, p.images("local"));
        assertEquals(null, p.profile("gm"));
        assertThrows(Policy.Invalid.class, () -> Policy.parse("[agents.x]\nprofile = \"tiny\""));
        assertThrows(Policy.Invalid.class, () -> Policy.parse("[agents.x]\nimages = \"no\""));
    }

    /** E2.8: [defaults] reads each owner default with today's value when absent; mistakes are named; larger is wider. */
    @Test
    void defaultsParse() throws Exception {
        assertEquals(Policy.Defaults.DEFAULT, Policy.parse("").numbers(), "absent: today's values");
        assertEquals(Policy.Defaults.DEFAULT, Policy.parse(Policy.template(Policy.Preset.FRIENDS)).numbers(), "the template's lines are comments");
        Policy.Defaults d = Policy.parse("[defaults]\nscript_ms_below_owner = 200\nrule_budget_ms_below_owner = 5.5\nmax_rules = 10\n"
                + "conversation_seconds = 0\nadmin_asks_per_hour = 2").numbers();
        assertEquals(200, d.scriptMsBelowOwner());
        assertEquals(5.5, d.ruleBudgetMsBelowOwner());
        assertEquals(10, d.maxRules());
        assertEquals(0, d.conversationMs());
        assertEquals(2, d.adminAsksPerHour());
        assertEquals(Policy.Defaults.DEFAULT.maxAreasPerAgent(), d.maxAreasPerAgent(), "unnamed keys keep their default");
        assertTrue(d.wider(Policy.Defaults.DEFAULT), "longer scripts are wider");
        assertFalse(Policy.parse("[defaults]\nmax_rules = 10").numbers().wider(Policy.Defaults.DEFAULT), "fewer rules narrow");
        assertTrue(Policy.parse("[defaults]\ndigest_minutes = 1").numbers().wider(Policy.Defaults.DEFAULT), "a more frequent digest asks more");
        // G3: the lag guard's defaults; tripping later or never pausing rules lets rules made below the owner run on.
        Policy.Defaults lag = Policy.parse("[defaults]\nlag_margin_ms = 15\nlag_hold_seconds = 30\nlag_pauses_rules = false").numbers();
        assertEquals(15.0, lag.lagMarginMs());
        assertEquals(30, lag.lagHoldSeconds());
        assertFalse(lag.lagPausesRules());
        assertTrue(lag.wider(Policy.Defaults.DEFAULT), "a laxer lag guard is wider");
        assertTrue(Policy.parse("[defaults]\nlag_pauses_rules = false").numbers().wider(Policy.Defaults.DEFAULT), "rules running through lag is wider");
        // G56: the norms' length and the world notes are owner defaults; more is a grant, less narrows.
        Policy.Defaults caps = Policy.parse("[defaults]\nnorms_max_chars = 2000\nmax_world_notes = 50").numbers();
        assertEquals(2000, caps.normsMaxChars());
        assertEquals(50, caps.maxWorldNotes());
        assertEquals(1000, Policy.Defaults.DEFAULT.normsMaxChars());
        assertEquals(500, Policy.Defaults.DEFAULT.maxWorldNotes());
        assertTrue(Policy.parse("[defaults]\nnorms_max_chars = 2000").numbers().wider(Policy.Defaults.DEFAULT), "longer norms are wider");
        assertTrue(Policy.parse("[defaults]\nmax_world_notes = 600").numbers().wider(Policy.Defaults.DEFAULT), "more notes are wider");
        assertFalse(Policy.parse("[defaults]\nmax_world_notes = 50\nnorms_max_chars = 500").numbers().wider(Policy.Defaults.DEFAULT), "fewer narrow");
        for (String[] bad : new String[][]{{"[defaults]\nscript_ms_below_owner = 20000", "script_ms_below_owner"},
                {"[defaults]\nnorms_max_chars = 50", "norms_max_chars"}, {"[defaults]\nmax_world_notes = 0", "max_world_notes"},
                {"[defaults]\nmax_rules = 1.5", "max_rules"}, {"[defaults]\nrule_budget_ms_below_owner = \"x\"", "rule_budget_ms_below_owner"},
                {"[defaults]\ncooldown = 3", "unknown key cooldown"}, {"[defaults]\nlag_pauses_rules = 1", "lag_pauses_rules"}, {"defaults = 3", "a table [defaults]"}}) {
            Policy.Invalid e = assertThrows(Policy.Invalid.class, () -> Policy.parse(bad[0]), bad[0]);
            assertTrue(e.getMessage().contains(bad[1]), e.getMessage());
        }
    }
}
