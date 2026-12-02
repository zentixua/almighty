package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.policy.rights.LiveTable;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** E2.2: the server's table is compiled once and rebuilt when a source changes (policy, profile, a role or grant). */
class LiveTableTest {
    @TempDir
    Path dir;

    @Test
    void rebuiltWhenASourceChanges() throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000);
        Roles roles = new Roles(dir.resolve("roles.json"), clock::get);
        AtomicReference<Policy> policy = new AtomicReference<>(Policy.parse("preset = \"friends\"\n"));
        Profiles.Profile survival = RightsTableDiffTest.template("survival-friends");
        Profiles.Profile creative = RightsTableDiffTest.template("creative-friends");
        AtomicReference<Profiles.Profile> profile = new AtomicReference<>(survival);
        LiveTable live = new LiveTable(policy::get, profile::get, roles::kindGrants, RightsTable.Live.NONE, clock::get);
        RightsTable first = live.table();
        assertSame(first, live.table(), "nothing changed: the same table");

        RightsTable.Subject member = new RightsTable.Subject(Role.MEMBER, null, true, "gm", Role.OWNER, 0);
        String area = RightsCompiler.node(Node.AREA);
        assertFalse(first.evaluate(member, Set.of(area), null, clock.get()).allowed(), "area is a builder's by default");
        roles.grantKind(Node.AREA, Role.MEMBER, 0, "owner");
        RightsTable granted = live.table();
        assertNotSame(first, granted, "a grant bumps the changes: rebuilt");
        assertTrue(granted.evaluate(member, Set.of(area), null, clock.get()).allowed(), "the owner's grant is a row");

        policy.set(Policy.parse("preset = \"friends\"\n[zones.spawn]\nfrom = [0, 0, 0]\nto = [9, 9, 9]\ndeny = [\"build\"]\n"));
        RightsTable zoned = live.table();
        assertNotSame(granted, zoned, "another policy: rebuilt");
        assertTrue(zoned.zones().size() == 1, "its zone is in the table");

        RightsTable template = live.table(creative);
        assertSame(template, live.table(creative), "another profile's table is kept beside the world's");
        assertSame(zoned, live.table(), "and the world's stays");
        profile.set(creative);
        assertSame(template, live.table(), "the world moved to that profile: its table");
    }
}
