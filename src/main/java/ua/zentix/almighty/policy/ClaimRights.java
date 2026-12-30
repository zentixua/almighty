package ua.zentix.almighty.policy;

import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.util.UUID;

/** Others' claims as a right: a default the owner can lift, the content kind {@code others.claims}. */
public final class ClaimRights {
    private final GmServer gm;

    public ClaimRights(GmServer gm) {
        this.gm = gm;
    }

    /**
     * Others' claims are a liftable default, the content kind {@code others.claims}: no default row
     * grants it, so below the owner a box goes only where {@code player} may build (unasked, null: unclaimed chunks
     * only), unless a row names the kind for subject {@code s}. Why claims refuse the box, naming the kind; null if
     * nothing refuses. Server thread.
     */
    public String refusal(RightsTable.Subject s, UUID player,
                               ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
        if (!gm.claims().active() || s.role() == Role.OWNER) return null;
        String why = gm.claims().refusal(player, level, minX, minZ, maxX, maxZ);
        if (why == null || lifted(s)) return null;
        return why + " (" + ContentLimits.CLAIMS + ")";
    }

    /** Whether a row lifts others' claims ({@code others.claims}) for subject {@code s}. */
    public boolean lifted(RightsTable.Subject s) {
        return s.role() == Role.OWNER || gm.gate().contentLifted(s).test(ContentLimits.CLAIMS);
    }
}
