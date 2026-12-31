package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Scenario O17 "make Bob a builder until 23:00": the end time, and which changes grant. */
class RoleCallsTest {
    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");

    @Test
    void untilIsTheNextSuchTimeInThePolicyZone() throws Exception {
        Instant evening = ZonedDateTime.of(2026, 11, 28, 20, 15, 0, 0, WARSAW).toInstant();
        assertEquals(ZonedDateTime.of(2026, 11, 28, 23, 0, 0, 0, WARSAW).toInstant().toEpochMilli(), RoleCalls.until("23:00", WARSAW, evening));
        assertEquals(ZonedDateTime.of(2026, 11, 29, 8, 30, 0, 0, WARSAW).toInstant().toEpochMilli(), RoleCalls.until("8:30", WARSAW, evening),
                "a time already past today is tomorrow");
        assertThrows(RpcException.class, () -> RoleCalls.until("25:00", WARSAW, evening));
        assertThrows(RpcException.class, () -> RoleCalls.until("11pm", WARSAW, evening));
    }

    /** role and grant read the end of what they give one way: duration, until (also "tonight"), or neither. */
    @Test
    void endOfARoleOrAGrant() throws Exception {
        Instant evening = ZonedDateTime.of(2026, 11, 28, 20, 15, 0, 0, WARSAW).toInstant();
        assertEquals(evening.toEpochMilli() + 3 * 3_600_000L, RoleCalls.end(args("{\"duration\": \"3h\"}"), WARSAW, evening));
        assertEquals(ZonedDateTime.of(2026, 11, 28, 23, 0, 0, 0, WARSAW).toInstant().toEpochMilli(),
                RoleCalls.end(args("{\"until\": \"23:00\"}"), WARSAW, evening));
        assertEquals(ZonedDateTime.of(2026, 11, 29, 6, 0, 0, 0, WARSAW).toInstant().toEpochMilli(),
                RoleCalls.end(args("{\"until\": \"Tonight\"}"), WARSAW, evening));
        assertEquals(0, RoleCalls.end(args("{}"), WARSAW, evening), "neither: for good");
        // role took only HH:MM before #592; role and grant now read until alike, "tonight" included.
        assertEquals(ZonedDateTime.of(2026, 11, 29, 6, 0, 0, 0, WARSAW).toInstant().toEpochMilli(),
                RoleCalls.end(args("{\"player\": \"Bob\", \"role\": \"builder\", \"until\": \"tonight\"}"), WARSAW, evening),
                "a role call's until: tonight");
        assertThrows(RpcException.class, () -> RoleCalls.end(args("{\"duration\": \"soon\"}"), WARSAW, evening));
    }

    /** permission-tasks.md: "roles never lower what the preset or the operator level gives": the answer says when one did not take. */
    @Test
    void aRoleThatChangesNothingSaysWhy() {
        assertNull(RoleCalls.noEffect(Role.BUILDER, Role.BUILDER, true), "it holds");
        assertNull(RoleCalls.noEffect(null, Role.MEMBER, true), "cleared");
        assertTrue(RoleCalls.noEffect(Role.GUEST, Role.MEMBER, true).contains("they are member all the same: a given role never lowers"));
        assertTrue(RoleCalls.noEffect(Role.BUILDER, Role.GUEST, false).contains("not verified"));
        assertTrue(RoleCalls.noEffect(Role.BUILDER, Role.OWNER, false).contains("never lowers"), "a single-player host is the owner, verified or not");
        assertTrue(RoleCalls.noEffect(Role.ADMIN, Role.BUILDER, true).contains("permission plugin"));
    }

    private static ua.zentix.almighty.bridge.Args args(String json) {
        return new ua.zentix.almighty.bridge.Args(com.google.gson.JsonParser.parseString(json).getAsJsonObject());
    }

    /** Review of #97: a stored grant outlives op levels, presets and the old grant's end; only narrowing restricts. */
    @Test
    void onItsOwnTheAgentOnlyClearsOrNarrows() {
        assertFalse(RoleCalls.grants(null, null, 0), "clear restricts");
        assertTrue(RoleCalls.grants(null, Role.BUILDER, 0), "no grant yet: any grant grants (it outlives a deop)");
        assertTrue(RoleCalls.grants(null, Role.MEMBER, 10_000), "even a member grant (it outlives a preset change)");
        Roles.Grant until10 = new Roles.Grant(Role.BUILDER, 10_000, "Bob", "x");
        assertTrue(RoleCalls.grants(until10, Role.MEMBER, 0), "lower but for good outlives the old end");
        assertTrue(RoleCalls.grants(until10, Role.BUILDER, 20_000), "the same role for longer");
        assertTrue(RoleCalls.grants(until10, Role.ADMIN, 5_000), "a higher role");
        assertFalse(RoleCalls.grants(until10, Role.MEMBER, 5_000), "lower and sooner: restricts");
        assertFalse(RoleCalls.grants(until10, Role.BUILDER, 10_000), "the same, ending as before");
        Roles.Grant forGood = new Roles.Grant(Role.ADMIN, 0, "Bob", "x");
        assertFalse(RoleCalls.grants(forGood, Role.BUILDER, 0), "lowering a permanent grant restricts");
    }
}
