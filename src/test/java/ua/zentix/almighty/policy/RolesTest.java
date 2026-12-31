package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Rights the owner gives to a whole role by answering an ask: tonight or always, never above a builder's. */
class RolesTest {
    private final AtomicLong now = new AtomicLong(1_000_000);

    /** The effect kinds given to {@code role} now, by grants to it or a role below. */
    static java.util.Set<String> effectKinds(Roles roles, Role role) {
        return roles.kindGrants().stream().filter(g -> g.node().startsWith(Roles.EFFECT) && role.atLeast(g.role()))
                .map(g -> g.node().substring(Roles.EFFECT.length())).collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void kindGrantExpires(@TempDir Path dir) throws Exception {
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        long six = now.get() + 3_600_000;
        assertNull(roles.grantKind(Node.AREA, Role.MEMBER, six, "Artem"));
        assertTrue(roles.kindHeld(Node.AREA, Role.MEMBER), "members hold it tonight");
        assertTrue(roles.kindHeld(Node.AREA, Role.BUILDER), "and every role above");
        assertFalse(roles.kindHeld(Node.AREA, Role.GUEST), "never the roles below");
        assertFalse(roles.kindHeld(Node.RULES, Role.MEMBER), "only that right");
        assertTrue(Files.isRegularFile(dir.resolve("kind-grants.json")), "kept beside roles.json, in a file of its own");
        assertTrue(new Roles(dir.resolve("roles.json"), now::get).kindHeld(Node.AREA, Role.MEMBER), "kept across restarts");
        now.set(six);
        assertFalse(roles.kindHeld(Node.AREA, Role.MEMBER), "gone at 06:00");
        assertTrue(roles.kindGrants().isEmpty());
        // Always: until cleared; the owner takes it back.
        assertNull(roles.grantKind(Node.RULES, Role.MEMBER, 0, "Artem"));
        now.addAndGet(365L * 24 * 3_600_000);
        assertTrue(roles.kindHeld(Node.RULES, Role.MEMBER));
        assertTrue(roles.clearKind(Node.RULES));
        assertFalse(roles.kindHeld(Node.RULES, Role.MEMBER));
        assertFalse(roles.clearKind(Node.RULES));
        // Never above a builder's rights, never to owners, never what the role holds already.
        assertNotNull(roles.grantKind(Node.BOTS_ADMIN, Role.MEMBER, 0, "Artem"), "admin rights are never given by a click");
        assertNotNull(roles.grantKind(Node.ENGINE, Role.BUILDER, 0, "Artem"), "code never");
        assertNotNull(roles.grantKind(Node.AREA, Role.OWNER, 0, "Artem"));
        assertNotNull(roles.grantKind(Node.AREA, Role.GUEST, 0, "Artem"), "never to guests: every stranger and unverified name");
        assertNotNull(roles.grantKind(Node.BUILD, Role.MEMBER, 0, "Artem"), "members build already");
        // A hand-edited file cannot smuggle in a right above a builder's.
        Files.writeString(dir.resolve("kind-grants.json"), "{\"rules\":{\"role\":\"guest\"},\"engine\":{\"role\":\"member\"},\"bots.admin\":{\"role\":\"member\"},\"area\":{\"role\":\"member\"}}");
        Roles edited = new Roles(dir.resolve("roles.json"), now::get);
        assertFalse(edited.kindHeld(Node.ENGINE, Role.MEMBER));
        assertFalse(edited.kindHeld(Node.BOTS_ADMIN, Role.MEMBER));
        assertFalse(edited.kindHeld(Node.RULES, Role.GUEST), "nor guests by hand");
        assertTrue(edited.kindHeld(Node.AREA, Role.MEMBER));
    }

    /** The ladder reads the grants: a member holds a granted right by default, the floor too. */
    /** An admin whose own role ends at some time gives roles that end then at the latest. */
    @Test
    void aGrantNeverOutlastsTheGrantersOwn(@TempDir Path dir) {
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        java.util.UUID bob = java.util.UUID.randomUUID(), carol = java.util.UUID.randomUUID(), dave = java.util.UUID.randomUUID();
        assertNull(roles.set(bob, "Bob", Role.ADMIN, java.time.Duration.ofHours(2), Role.OWNER, "Artem"));
        long bobEnds = roles.grant(bob).until();
        assertNull(roles.set(carol, "Carol", Role.BUILDER, null, Role.ADMIN, bob, "Bob"));
        org.junit.jupiter.api.Assertions.assertEquals(bobEnds, roles.grant(carol).until(), "no end becomes Bob's end");
        assertNull(roles.set(dave, "Dave", Role.BUILDER, java.time.Duration.ofMinutes(30), Role.ADMIN, bob, "Bob"));
        assertTrue(roles.grant(dave).until() < bobEnds, "a shorter one stays shorter");
        // The console (no granter) and an owner without a grant here give what they say.
        assertNull(roles.set(carol, "Carol", Role.BUILDER, null, Role.OWNER, null, "console"));
        org.junit.jupiter.api.Assertions.assertEquals(0, roles.grant(carol).until());
    }

    @Test
    void theLadderHoldsGrantedRights(@TempDir Path dir) {
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        try {
            Nodes.kindGrants(roles::kindHeld);
            assertFalse(Nodes.roleHolds(Role.MEMBER, Node.AREA));
            roles.grantKind(Node.AREA, Role.MEMBER, 0, "Artem");
            assertTrue(Nodes.roleHolds(Role.MEMBER, Node.AREA));
            assertFalse(Nodes.roleHolds(Role.GUEST, Node.AREA));
            assertTrue(Nodes.roleHolds(Role.GUEST, Node.KNOWLEDGE), "defaults unchanged");
        } finally {
            Nodes.kindGrants((n, r) -> false);
        }
    }

    /** "Tonight" ends at the next 06:00 in the policy's time zone. */
    @Test
    void tonightEndsAtSix() {
        ZoneId warsaw = ZoneId.of("Europe/Warsaw");
        long evening = ZonedDateTime.of(2026, 11, 30, 21, 15, 0, 0, warsaw).toInstant().toEpochMilli();
        assertEquals(ZonedDateTime.of(2026, 12, 1, 6, 0, 0, 0, warsaw).toInstant().toEpochMilli(), Decisions.tonightEnd(evening, warsaw));
        long night = ZonedDateTime.of(2026, 12, 1, 2, 30, 0, 0, warsaw).toInstant().toEpochMilli();
        assertEquals(ZonedDateTime.of(2026, 12, 1, 6, 0, 0, 0, warsaw).toInstant().toEpochMilli(), Decisions.tonightEnd(night, warsaw));
        long six = ZonedDateTime.of(2026, 12, 1, 6, 0, 0, 0, warsaw).toInstant().toEpochMilli();
        assertEquals(ZonedDateTime.of(2026, 12, 2, 6, 0, 0, 0, warsaw).toInstant().toEpochMilli(), Decisions.tonightEnd(six, warsaw));
    }

    /** Effect kinds given to a role; never the kinds no click gives, nor guests; a hand edit cannot add them. */
    @Test
    void effectKindGrants(@TempDir Path dir) throws Exception {
        Roles roles = new Roles(dir.resolve("roles.json"), now::get);
        assertNull(roles.grantEffect("others.take", Role.MEMBER, 0, "Artem"));
        assertTrue(effectKinds(roles, Role.MEMBER).contains("others.take") && effectKinds(roles, Role.ADMIN).contains("others.take"));
        assertFalse(effectKinds(roles, Role.GUEST).contains("others.take"));
        assertEquals(java.util.Set.of("others.take"), effectKinds(roles, Role.BUILDER));
        for (String k : Roles.NEVER_GRANTED) assertNotNull(roles.grantEffect(k, Role.MEMBER, 0, "Artem"), k);
        // Where a profile can list the kind, the refusal names where the owner lifts it (their profile copy).
        for (String k : Roles.NEVER_GRANTED) {
            if (Profiles.KINDS.contains(k)) assertTrue(roles.grantEffect(k, Role.MEMBER, 0, "Artem").contains("profiles/<name>.toml"), k);
        }
        assertNotNull(roles.grantEffect("others.take", Role.GUEST, 0, "Artem"));
        assertNotNull(roles.grantEffect("no.such", Role.MEMBER, 0, "Artem"));
        assertNotNull(roles.grantEffects(java.util.List.of("others.prank", "others.harm"), Role.MEMBER, 0, "Artem"));
        assertFalse(effectKinds(roles, Role.MEMBER).contains("others.prank"), "all or nothing");
        Files.writeString(dir.resolve("kind-grants.json"),
                "{\"effect:others.harm\":{\"role\":\"member\"},\"effect:code\":{\"role\":\"builder\"},\"effect:others.prank\":{\"role\":\"guest\"},\"effect:others.take\":{\"role\":\"member\"}}");
        Roles edited = new Roles(dir.resolve("roles.json"), now::get);
        assertEquals(java.util.Set.of("others.take"), effectKinds(edited, Role.BUILDER), "only what a click could give");
        assertTrue(edited.clearKey(Roles.EFFECT + "others.take"));
        assertTrue(effectKinds(edited, Role.ADMIN).isEmpty());
    }

    /** A hand-edited file: a row that gives nothing is passed over whatever its key, and a damaged one takes nothing from those before it. */
    @Test
    void aDamagedRowTakesNothingFromTheOthers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.util.UUID ann = java.util.UUID.randomUUID(), bob = java.util.UUID.randomUUID();
        java.nio.file.Path file = dir.resolve("roles.json");
        java.nio.file.Files.writeString(file, "{\"Ann\": {\"role\": \"owner\"}, \"" + ann + "\": {\"role\": \"admin\"}, \"" + bob
                + "\": {\"role\": \"builder\", \"until\": \"tomorrow\"}}");
        Roles roles = new Roles(file, () -> 0);
        assertEquals(Role.ADMIN, roles.of(ann));
        assertNull(roles.of(bob));
    }
}
