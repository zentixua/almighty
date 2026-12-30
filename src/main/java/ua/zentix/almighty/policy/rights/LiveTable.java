package ua.zentix.almighty.policy.rights;

import ua.zentix.almighty.policy.Policies;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;

import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * The server's rights table: compiled from the sources {@link RightsCompiler} reads (the policy, the
 * world's profile, the owner's kind grants) and rebuilt when one changes ({@link Policies#CHANGES}, which every policy
 * reload, role and grant bumps, another profile or policy object, or a setting: {@link RightsCompiler#mindsSettings}); a permission plugin is read per player at
 * evaluation ({@link RightsTable.Live}). Any thread: a rebuild is a few hundred rows, published whole.
 * The gate, the allowance by effect and the quotas decide with it (a frozen copy of the
 * decisions before it is {@code RightsTableDiffTest}'s oracle).
 */
public final class LiveTable {
    private final Supplier<Policy> policy;
    private final Supplier<Profiles.Profile> profile;
    private final Supplier<List<Roles.KindGrant>> grants;
    private final RightsTable.Live live;
    private final LongSupplier clock;

    private record Built(long changes, Policy policy, Profiles.Profile profile, Map<Role, Long> minds, RightsTable table) {}

    private volatile Built current;
    /** Another profile's table (a profile asked about beside the world's), kept beside the world's. */
    private volatile Built other;

    public LiveTable(Supplier<Policy> policy, Supplier<Profiles.Profile> profile, Supplier<List<Roles.KindGrant>> grants, RightsTable.Live live) {
        this(policy, profile, grants, live, System::currentTimeMillis);
    }

    /** {@code clock}: the time rows are live at (a grant's expiry), the clock the grants were given by. */
    public LiveTable(Supplier<Policy> policy, Supplier<Profiles.Profile> profile, Supplier<List<Roles.KindGrant>> grants, RightsTable.Live live,
                     LongSupplier clock) {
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
        Map<Role, Long> minds = RightsCompiler.mindsSettings();
        Built b = current;
        if (fresh(b, changes, pol, p, minds)) return b.table;
        Built o = other;
        if (fresh(o, changes, pol, p, minds)) return o.table;
        Built built = new Built(changes, pol, p, minds, RightsCompiler.compile(pol, p, grants.get(), live));
        if (p == profile.get()) current = built;
        else other = built;
        return built.table;
    }

    private static boolean fresh(Built b, long changes, Policy pol, Profiles.Profile p, Map<Role, Long> minds) {
        return b != null && b.changes == changes && b.policy == pol && b.profile == p && b.minds.equals(minds);
    }
}
