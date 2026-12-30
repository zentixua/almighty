package ua.zentix.almighty.policy.effect;

import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Allowances from a rights table of one profile alone, without a server ({@link Effects#allowance}), every kind asked. */
public final class Allowances {
    private Allowances() {}

    /**
     * The allowance of a call: {@code role} (the requester's role under the ceiling, or the agent's floor unasked) in
     * {@code profile}, with the requester's own op level and the agent ceiling's level; from a table of that profile alone.
     */
    public static Decide.Allowance of(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded) {
        return of(profile, role, opLevel, ceiling, levelNeeded, Set.of());
    }

    /** {@code granted}: effect kinds the owner gave to this role by answering an ask (F10), as grant rows. */
    public static Decide.Allowance of(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded,
                                             Set<String> granted) {
        return of(profile, role, opLevel, ceiling, levelNeeded, granted, null);
    }

    /**
     * The same for a requesting {@code player} (null: nobody asked), whose permission plugin values are rows (F15): one
     * table of {@code profile} and {@code granted} compiled for this call (the server's own is {@code EffectDecisions.allowance}).
     */
    public static Decide.Allowance of(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded, Set<String> granted,
                                             UUID player) {
        List<Roles.KindGrant> grants = new ArrayList<>();
        for (String k : granted) grants.add(new Roles.KindGrant(Roles.EFFECT + k, role, 0, "granted"));
        var t = RightsCompiler.compile(Policy.defaults(), profile, grants, Map.of(),
                player == null ? RightsTable.Live.NONE : Nodes.live(Nodes::holds));
        var s = new RightsTable.Subject(role, player,
                player == null || Identity.verified(player), null, ceiling, opLevel);
        return Effects.allowance(t, profile, s, Effects.ALL, levelNeeded, System.currentTimeMillis());
    }
}
