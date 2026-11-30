package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    private static Gate gate(Tickets tickets, Boolean byEffect) throws Exception {
        Gate g = new Gate(Policies.of(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"")), tickets,
                (id, node) -> Role.MEMBER.atLeast(node.defaultRole()), n -> false);
        g.confirmations(new Confirmations(System::currentTimeMillis), x -> {});
        if (byEffect != null) g.byEffect(() -> byEffect);
        return g;
    }

    /**
     * Rule 1 of the feedback plan (F5): a world on the legacy profile (policy.toml version 1) decides exactly as
     * before the switch: the same questions and passes for the same requests; only a world on a profile decides by
     * effect, where the gate puts no question to the requester (the command is decided when it runs).
     */
    @Test
    void v1MeansTheSame() throws Exception {
        Tickets tickets = new Tickets(System::currentTimeMillis);
        java.util.List<String> commands = java.util.List.of("time set day", "setblock 0 64 0 stone", "give Bob bread", "tp Bob 0 64 0",
                "kill @e[type=pig]", "summon minecraft:villager", "gamerule keepInventory true", "data get entity @s",
                "tp @s 0 100 0", "effect give @s speed 30", "spreadplayers 0 0 0 10 false Member", "op Bob");
        Gate before = gate(tickets, null), legacy = gate(tickets, false), profile = gate(tickets, true);
        int asked = 0;
        for (String c : commands) {
            int was = status(before, tickets, c);
            assertEquals(was, status(legacy, tickets, c), "legacy decides as before: " + c);
            if (was == 202) asked++;
            assertEquals(200, status(profile, tickets, c), "by effect the gate asks nothing: " + c);
        }
        assertTrue(asked >= 5, "today's gate asks a member for others' things, summons, game rules and op: " + asked);
    }
    /**
     * F17: the owner's offer counts players' requests the legacy gate asked about or refused, from the server's own
     * record of them decided by effect too, and how many would have run; the agent's own calls and calls that ran are
     * not friction; nothing to report, no offer.
     */
    @Test
    void v1ToV2OfferUsesAudit() {
        java.util.function.BiFunction<String, String, com.google.gson.JsonObject> rec = (who, today) -> {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("who", who);
            o.addProperty("today", today.split("/")[0]);
            com.google.gson.JsonObject d = new com.google.gson.JsonObject();
            d.addProperty("outcome", today.split("/")[1]);
            o.add("by_effect", d);
            return o;
        };
        assertEquals(null, MigrationOffer.of(java.util.List.of(rec.apply("agent gm (unasked)", "refused/refuse"), rec.apply("ENOT via gm", "ran/run"))));
        MigrationOffer.Offer o = MigrationOffer.of(java.util.List.of(rec.apply("ENOT via gm", "asked/run"), rec.apply("ENOT via gm", "asked/run"),
                rec.apply("ENOT via gm", "refused/run"), rec.apply("Martin via gm", "refused/refuse"), rec.apply("ENOT via gm", "ran/run"),
                rec.apply("agent gm (unasked)", "asked/run")));
        assertEquals(2, o.asked());
        assertEquals(2, o.refused());
        assertEquals(3, o.wouldRun(), "the refusal that stays a refusal is not counted");
        assertEquals(java.util.List.of("ENOT", "Martin"), o.players(), "most affected first");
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

    /** Plan F7: a file from a newer Almighty is refused with its reason and the last good policy stays. */
    @Test
    void schemaVersion(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        assertTrue(Policy.template(Policy.Preset.FRIENDS).contains("version = " + Policy.VERSION));
        Policy.parse("version = 1\n");
        Policy.Invalid newer = assertThrows(Policy.Invalid.class, () -> Policy.parse("version = 2\npreset = \"public\"\n"));
        assertTrue(newer.getMessage().contains("newer Almighty"), newer.getMessage());
        assertThrows(Policy.Invalid.class, () -> Policy.parse("version = \"one\"\n"));
        assertThrows(Policy.Invalid.class, () -> Policy.parse("version = 0\n"));
        java.nio.file.Path file = dir.resolve("policy.toml");
        java.nio.file.Files.writeString(file, "preset = \"friends\"\nversion = 1\n");
        Policies p = new Policies(file);
        assertEquals(null, p.reload());
        java.nio.file.Files.writeString(file, "preset = \"public\"\nversion = 7\n");
        String why = p.reload();
        assertTrue(why != null && why.contains("newer Almighty"), why);
        assertEquals(Policy.Preset.FRIENDS, p.current().preset(), "the last good policy stays");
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
}
