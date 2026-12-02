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

    private static Gate gate(Tickets tickets, Boolean byEffect) throws Exception {
        Gate g = new Gate(Policies.of(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"")), tickets,
                (id, node) -> Role.MEMBER.atLeast(node.defaultRole()), n -> false);
        g.confirmations(new Confirmations(System::currentTimeMillis), x -> {});
        if (byEffect != null) g.byEffect(() -> byEffect);
        return g;
    }

    /**
     * E1.3 (ADR-4): policy.toml version 1 keeps its meaning by compiling into the legacy template, decided by effect like
     * every world: the gate puts no question to the requester (v1 asked a member about others' things, summons, game
     * rules and op: the one intended loss, deleted in E1.5), and on the template every role may ask for any kind while vanilla's level
     * decides what runs, exactly as v1 ran a request's commands as the requester at the role's level (owner 4, admin 3,
     * builder 2, member and guest 0; mod commands too).
     */
    @Test
    void v1MeansTheSame() throws Exception {
        Tickets tickets = new Tickets(System::currentTimeMillis);
        java.util.List<String> commands = java.util.List.of("time set day", "setblock 0 64 0 stone", "give Bob bread", "tp Bob 0 64 0",
                "kill @e[type=pig]", "summon minecraft:villager", "gamerule keepInventory true", "data get entity @s",
                "tp @s 0 100 0", "effect give @s speed 30", "spreadplayers 0 0 0 10 false Member", "op Bob");
        // E1.5: the requester questions v1 put to a member (others' things, summons, game rules, op) are deleted, so
        // neither gate asks; only the owner's confirm_first asks, by effect, where the call is decided.
        Gate v1 = gate(tickets, false), now = gate(tickets, true);
        for (String c : commands) {
            assertEquals(200, status(v1, tickets, c), "the gate asks nothing: " + c);
            assertEquals(200, status(now, tickets, c), "by effect the gate asks nothing: " + c);
        }
        Profiles.Profile legacy;
        try (java.io.InputStream in = PolicyTest.class.getResourceAsStream("/data/almighty/almighty/profiles/legacy.toml")) {
            legacy = Profiles.parse(Profiles.LEGACY, "mod:almighty", new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
        for (Profiles.Profile t : java.util.List.of(legacy, Profiles.LEGACY_FALLBACK)) {
            for (Role role : java.util.List.of(Role.GUEST, Role.MEMBER, Role.BUILDER, Role.ADMIN)) {
                for (String kind : ua.zentix.almighty.policy.effect.EffectTable.KINDS) {
                    // A map reset (a mod's table only; no vanilla command) stays the owner's on every template.
                    if (kind.equals(ua.zentix.almighty.policy.effect.Effect.RESET)) continue;
                    for (int needed = 0; needed <= 4; needed++) {
                        var e = new ua.zentix.almighty.policy.effect.Effect("x", true, java.util.List.of("x"),
                                kind.equals(ua.zentix.almighty.policy.effect.Effect.MODS) ? null : "x", kind, java.util.Set.of(),
                                ua.zentix.almighty.policy.effect.EffectTable.Target.NONE, java.util.Map.of(), false, "minecraft:overworld",
                                java.util.List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
                        var d = ua.zentix.almighty.policy.effect.Decide.decide(java.util.List.of(e),
                                ua.zentix.almighty.policy.effect.Effects.allowance(t, role, 0, Role.OWNER, needed));
                        boolean runs = d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.RUN;
                        assertEquals(needed <= role.commandLevel(), runs, t.source() + " " + role + " " + kind + " needs " + needed + ": " + d.trace());
                        if (runs) assertEquals(role.commandLevel(), d.level(), "runs at the role's level: " + role + " " + kind);
                    }
                }
            }
        }
        // F17: a version 1 file (the key absent, or 1) keeps today's meaning: no world of it starts on a template;
        // a fresh install writes version 2, whose new worlds start on the template setup picks.
        assertEquals(1, Policy.parse("preset = \"friends\"\n").version());
        assertEquals(1, Policy.parse("version = 1\n").version());
        assertEquals(Policy.VERSION, Policy.parse(Policy.template(Policy.Preset.FRIENDS)).version());
        assertEquals(1, Policy.parse(Policy.template(Policy.Preset.PRIVATE, 1)).version(), "an existing install's first file");
        assertEquals(2, Policy.VERSION);
        assertFalse(Migration.startsOnTemplate(1, false, true), "v1: a new world on a dedicated server stays legacy");
        assertTrue(Migration.startsOnTemplate(2, false, true), "v2: it starts on the template");
        assertTrue(Migration.startsOnTemplate(1, true, true), "single-player always");
        assertFalse(Migration.startsOnTemplate(2, false, false), "a world that ran before is never changed at start");
        // Raising the version is the owner's (new worlds get a template's rights); lowering it narrows.
        assertNotNull(PolicyEdits.grants(Policy.parse("version = 1\n"), Policy.parse("version = 2\n")));
        assertNull(PolicyEdits.grants(Policy.parse("version = 2\n"), Policy.parse("version = 1\n")));
    }

    /**
     * F17: the owner's offer counts this server's own audit lines of the last day: each player's refused (policy or
     * game) and asked requests, and the shadow lines saying the template would have run them. The lines are those
     * 29.11 wrote for ENOTzRPG and MartinFrances (the owner's own left out).
     */
    @Test
    void v1ToV2OfferUsesAudit() {
        java.time.Instant now = java.time.Instant.parse("2026-11-29T21:00:00Z");
        java.util.UUID owner = java.util.UUID.randomUUID(), enot = java.util.UUID.randomUUID(), martin = java.util.UUID.randomUUID();
        java.util.List<com.google.gson.JsonObject> lines = new java.util.ArrayList<>();
        java.util.function.BiConsumer<String, String> add = (json, time) -> {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();
            o.addProperty("time", "2026-11-29T" + time + "Z");
            lines.add(o);
        };
        String e = enot.toString(), m = martin.toString();
        // R17: give elytra at level 0, refused by the game; the template runs it (self.items at a member's level 2).
        add.accept("{\"requester\":\"" + e + "\",\"method\":\"command\",\"outcome\":\"game_refused\"}", "19:31:02");
        add.accept("{\"requester\":\"" + e + "\",\"player\":\"ENOTzRPG\",\"method\":\"effect.shadow\",\"today\":\"game_refused\",\"by_effect\":\"run\"}", "19:31:02");
        // R27, R28, R42: data get block, spreadplayers on himself, four villagers: asked; the template runs them.
        for (String t : new String[]{"20:10:40", "20:12:05", "20:31:30"}) {
            add.accept("{\"requester\":\"" + e + "\",\"method\":\"command\",\"outcome\":\"pending\",\"status\":202}", t);
            add.accept("{\"requester\":\"" + e + "\",\"method\":\"effect.shadow\",\"today\":\"asked\",\"by_effect\":\"run\"}", t);
        }
        // R41: data get entity, refused by the game, then asked.
        add.accept("{\"requester\":\"" + e + "\",\"method\":\"command\",\"outcome\":\"game_refused\"}", "20:29:10");
        add.accept("{\"requester\":\"" + e + "\",\"method\":\"effect.shadow\",\"today\":\"game_refused\",\"by_effect\":\"run\"}", "20:29:10");
        add.accept("{\"requester\":\"" + e + "\",\"method\":\"command\",\"outcome\":\"pending\",\"status\":202}", "20:29:20");
        add.accept("{\"requester\":\"" + e + "\",\"method\":\"effect.shadow\",\"today\":\"asked\",\"by_effect\":\"run\"}", "20:29:20");
        // MartinFrances: another player's place and a script, refused by nodes the template does not change.
        for (String method : new String[]{"player", "player", "script", "script"}) {
            add.accept("{\"requester\":\"" + m + "\",\"method\":\"" + method + "\",\"outcome\":\"policy\",\"status\":403}", "20:40:00");
        }
        // The owner's own refusals and anything older than a day are left out; reads that ran are not refusals.
        add.accept("{\"requester\":\"" + owner + "\",\"method\":\"entities\",\"outcome\":\"policy\"}", "20:45:00");
        add.accept("{\"requester\":\"" + m + "\",\"method\":\"command\",\"outcome\":\"ok\"}", "20:46:00");
        add.accept("{\"requester\":\"" + m + "\",\"method\":\"effect.shadow\",\"today\":\"ran\",\"by_effect\":\"run\"}", "20:46:00");
        com.google.gson.JsonObject old = com.google.gson.JsonParser.parseString("{\"requester\":\"" + e + "\",\"method\":\"command\",\"outcome\":\"policy\"}").getAsJsonObject();
        old.addProperty("time", "2026-11-27T20:00:00Z");
        lines.add(old);

        Migration.Offer o = Migration.offer(lines, now.minusMillis(Migration.WINDOW_MS), java.util.Set.of(owner),
                id -> id.equals(martin) ? "MartinFrances" : null);
        assertEquals(2, o.players().size(), "the owner is not offered their own refusals");
        Migration.Count first = o.players().get(0);
        assertEquals("ENOTzRPG", first.name());
        assertEquals(2, first.refused());
        assertEquals(4, first.asked());
        assertEquals(6, first.wouldRun(), "every refused or asked request of ENOT's would have run");
        assertEquals(new Migration.Count(martin, "MartinFrances", 4, 0, 0), o.players().get(1));
        assertEquals(6, o.wouldRun());
        assertEquals(6, o.examples().size());
        assertEquals("ENOTzRPG was refused 2 times and asked 4 times; MartinFrances was refused 4 times", Migration.who(o, "en_us"));
        assertEquals("ENOTzRPG: отказ 2 раза, вопрос 4 раза; MartinFrances: отказ 4 раза", Migration.who(o, "ru_ru"));
        assertTrue(Migration.offer(lines, now.plusMillis(Migration.WINDOW_MS), java.util.Set.of(), id -> null).empty(), "nothing a day later");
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
        Policy.Invalid newer = assertThrows(Policy.Invalid.class, () -> Policy.parse("version = 3\npreset = \"public\"\n"));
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
