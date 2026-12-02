package ua.zentix.almighty.act;

import com.mojang.brigadier.context.ParsedArgument;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.core.BlockPos;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.CommandWalk;

import java.util.List;
import java.util.Map;

/**
 * The block volume one {@code command} or {@code function} call may write with {@code fill}, {@code clone} and
 * {@code fillbiome} (plan 4.11, F3): those run in one go on the server thread, so past {@value #MAX_PER_CALL}
 * positions a call is refused with "use build", which runs in portions between ticks. Read from vanilla's own parse
 * ({@link CommandWalk}, E2.10: "parse, do not pattern-match"): each box from its parsed corners with the source of
 * each {@code execute} fork, summed over the forks, so a write repeated per entity ({@code execute as @e run fill …})
 * counts once per entity it really runs for instead of being refused as unknown. The owner's calls are bounded the
 * same way: the bound is the tick's, not a right.
 */
public final class CommandVolume {
    /** Vanilla's own limit for one fill or clone ({@code commandModificationBlockLimit}). */
    static final long VANILLA_MAX = 32_768;
    public static final long MAX_PER_CALL = 4 * VANILLA_MAX;

    private CommandVolume() {}

    /** Positions a parsed command writes with fill, clone or fillbiome, over every fork of its execute; 0 for others. */
    public static long of(CommandWalk.Walked w) {
        if (w == null || w.root() == null) return 0;
        Map<String, ParsedArgument<CommandSourceStack, ?>> args = w.last().getArguments();
        String root = w.root();
        if (root.startsWith("minecraft:")) root = root.substring("minecraft:".length());
        return switch (root) {
            case "fill", "fillbiome" -> volume(args, "from", "to", w.sources());
            case "clone" -> volume(args, "begin", "end", w.sources());
            default -> 0;
        };
    }

    private static long volume(Map<String, ParsedArgument<CommandSourceStack, ?>> args, String from, String to, List<CommandSourceStack> sources) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(from), b = args.get(to);
        if (a == null || b == null || !(a.getResult() instanceof Coordinates ca) || !(b.getResult() instanceof Coordinates cb)) return 0;
        double total = 0;
        for (CommandSourceStack src : sources) {
            BlockPos p = ca.getBlockPos(src), q = cb.getBlockPos(src);
            total += (double) (Math.abs(p.getX() - q.getX()) + 1) * (Math.abs(p.getY() - q.getY()) + 1) * (Math.abs(p.getZ() - q.getZ()) + 1);
        }
        return (long) Math.min(total, 1e15);
    }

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
