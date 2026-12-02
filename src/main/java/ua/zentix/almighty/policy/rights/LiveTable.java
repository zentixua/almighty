package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Policies;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Roles;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The server's rights table (E2.2, ADR-1): compiled from the sources {@link RightsCompiler} reads (the policy, the
 * world's profile, the owner's kind grants) and rebuilt when one changes ({@link Policies#CHANGES}, which every policy
 * reload, role and grant bumps, or another profile or policy object); a permission plugin is read per player at
 * evaluation ({@link RightsTable.Live}). Any thread: a rebuild is a few hundred rows, published whole.
 * <p>
 * {@link #ON}: the gate, the allowance by effect and the quotas decide with the table; {@code -Dalmighty.rights=old}
 * puts back the code paths it replaced for this release only (they are the differential's oracle in
 * {@code RightsTableDiffTest}, and go in E2.3 when node defaults become data).
 */
public final class LiveTable {
    /** Whether decisions use the table (the default); {@code -Dalmighty.rights=old}: the paths before E2.2. */
    public static final boolean ON = !"old".equals(System.getProperty("almighty.rights"));

    private final Supplier<Policy> policy;
    private final Supplier<Profiles.Profile> profile;
    private final Supplier<List<Roles.KindGrant>> grants;
    private final RightsTable.Live live;
    private final java.util.function.LongSupplier clock;

    private record Built(long changes, Policy policy, Profiles.Profile profile, RightsTable table) {}

    private volatile Built current;
    /** Another profile's table (the migration offer's template), kept beside the world's. */
    private volatile Built other;

    public LiveTable(Supplier<Policy> policy, Supplier<Profiles.Profile> profile, Supplier<List<Roles.KindGrant>> grants, RightsTable.Live live) {
        this(policy, profile, grants, live, System::currentTimeMillis);
    }

    /** {@code clock}: the time rows are live at (a grant's expiry), the clock the grants were given by. */
    public LiveTable(Supplier<Policy> policy, Supplier<Profiles.Profile> profile, Supplier<List<Roles.KindGrant>> grants, RightsTable.Live live,
                     java.util.function.LongSupplier clock) {
        this.clock = clock;
        this.policy = policy;
        this.profile = profile;
        this.grants = grants;
        this.live = live;
    }

    /** The time to evaluate at now. */
    public long now() {
        return clock.getAsLong();
    }

    /** The table of the world's profile now. */
    public RightsTable table() {
        return table(profile.get());
    }

    /** The table for {@code p} (null: methods only, no effect kinds). */
    public RightsTable table(Profiles.Profile p) {
        long changes = Policies.CHANGES.get();
        Policy pol = policy.get();
        Built b = current;
        if (fresh(b, changes, pol, p)) return b.table;
        Built o = other;
        if (fresh(o, changes, pol, p)) return o.table;
        Built built = new Built(changes, pol, p, RightsCompiler.compile(pol, p, grants.get(), Map.of(), live));
        if (p == profile.get()) current = built;
        else other = built;
        return built.table;
    }

    private static boolean fresh(Built b, long changes, Policy pol, Profiles.Profile p) {
        return b != null && b.changes == changes && b.policy == pol && b.profile == p;
    }
}
