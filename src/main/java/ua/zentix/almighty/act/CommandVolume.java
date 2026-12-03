package ua.zentix.almighty.act;

import ua.zentix.almighty.bridge.RpcException;

import java.util.List;

/**
 * The block volume one {@code command} or {@code function} call may write with {@code fill}, {@code clone} and
 * {@code fillbiome} (plan 4.11, F3), or any command whose effect-table entry names a {@code box}: those run in one go
 * on the server thread, so past {@value #MAX_PER_CALL} positions a call is refused with "use build", which runs in
 * portions between ticks. Read from vanilla's own parse ({@link ua.zentix.almighty.policy.CommandWalk.Walked#volume},
 * E2.10: "parse, do not pattern-match"): each box from its parsed corners with the source of each {@code execute}
 * fork, summed over the forks, so a write repeated per entity ({@code execute as @e run fill …}) counts once per
 * entity it really runs for instead of being refused as unknown. The owner's calls are bounded the
 * same way: the bound is the tick's, not a right.
 */
public final class CommandVolume {
    /** Vanilla's own limit for one fill or clone ({@code commandModificationBlockLimit}). */
    static final long VANILLA_MAX = 32_768;
    public static final long MAX_PER_CALL = 4 * VANILLA_MAX;

    private CommandVolume() {}

    /** The sum over a call's commands, as read into effects ({@code Effect.amounts().volume()}). */
    public static long of(List<ua.zentix.almighty.policy.effect.Effect> effects) {
        long total = 0;
        for (var e : effects) total += e.amounts().volume();
        return total;
    }

    /** 400 "use build" when {@code total} positions are over the bound for one call. */
    public static void check(long total) throws RpcException {
        if (total > MAX_PER_CALL) {
            throw RpcException.badRequest("This call would fill or clone " + total + " positions in one tick (over " + MAX_PER_CALL
                    + ", counting each entity an execute repeats it for): use build, which works in portions between ticks (and keeps an undo)");
        }
    }
}
