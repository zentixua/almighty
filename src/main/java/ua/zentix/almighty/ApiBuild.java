package ua.zentix.almighty;

import com.google.gson.JsonElement;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.building.BuildPlan;
import ua.zentix.almighty.building.Cell;
import ua.zentix.almighty.building.CellReader;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.world.Dims;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The {@code build} method of {@link Api}: the plan parsed on the bridge thread, chunks and the job on the server thread.
 */
final class ApiBuild {
    private ApiBuild() {}

    /**
     * Building: parse the plan on the bridge thread (registries are read-only after startup); acquire chunks
     * and submit the job on the server thread.
     */
    static CompletableFuture<JsonElement> build(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        ServerLevel level = Dims.level(server, a);
        var buildRights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        boolean limited = buildRights != null && !buildRights.owner();
        java.util.function.Predicate<String> lifted = limited ? gm.gate().contentLifted(buildRights) : k -> false;
        CellReader cells = new CellReader(level, limited, lifted);
        BuildPlan<Cell> plan = ContentLimits.collect(() -> BuildPlan.parse(a.array("ops"), cells, Mc.minBuildHeight(level),
                Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get())).within(lifted);
        // Below the owner, what block data carries and explosives (G65) are charged per placed block: the plan is walked
        // for them, only where it has any.
        ContentLimits.Amounts held = ContentLimits.Amounts.NONE;
        long explosives = 0;
        if (limited && cells.any(c -> c.explosive() || !c.carried().none())) {
            BuildPlan.Placement<Cell> at = new BuildPlan.Placement<>();
            while (plan.next(at)) {
                if (!at.block.carried().none()) held = held.plus(at.block.carried());
                if (at.block.explosive()) explosives++;
            }
            plan.rewind();
        }
        final ContentLimits.Amounts carriedTotal = held;
        final long explosiveBlocks = explosives;
        int[] b = plan.bounds();
        gm.gate().zone(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.BUILD, Dims.id(level),
                new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]});
        // A player's request below owner is charged to that player's hourly block quota.
        // The agent's own initiative below owner is charged to the agent (dropping the ticket must not lift the quota).
        java.util.UUID requester = a.caller().requester();
        return gm.submit(() -> {
            // Claims (plan 4.7): below owner, as the requester (or a stranger, unasked), on the server thread.
            if (limited) {
                String claimed = gm.claimRefusal(ua.zentix.almighty.policy.Gate.subject(buildRights), requester, level, b[0], b[2], b[3], b[5]);
                if (claimed != null) throw ContentLimits.refusal(ContentLimits.CLAIMS, "Not built: " + claimed);
                // G117: a plan that fills another player's feet or head with what kills them is harm undo cannot bring
                // back (G114's test, shared with setblock, fill and clone): the owner's to decide.
                if (cells.any(Cell::kills)) {
                    int[] lo = {b[0], b[1], b[2]}, hi = {b[3], b[4], b[5]};
                    java.util.Set<Long> stand = new java.util.HashSet<>();
                    ua.zentix.almighty.policy.effect.EffectReader.buried(level, requester, gm.bots()::isBotName, lo, hi, q -> stand.add(q.asLong()));
                    if (!stand.isEmpty()) {
                        // The last op at each such position decides (a room carved out of a fill leaves air), one look per
                        // op and position, never a walk of the plan on the server thread (review of #537).
                        java.util.Set<Long> fills = new java.util.HashSet<>();
                        for (long k : stand) {
                            net.minecraft.core.BlockPos q = net.minecraft.core.BlockPos.of(k);
                            BuildPlan.Placement<Cell> at = plan.finalAt(q.getX(), q.getY(), q.getZ());
                            if (at != null && at.block.kills() && (!at.keep || level.getBlockState(q).isAir())) fills.add(k);
                        }
                        var hit = ua.zentix.almighty.policy.effect.EffectReader.buried(level, requester, gm.bots()::isBotName, lo, hi,
                                q -> fills.contains(q.asLong()));
                        if (!hit.isEmpty()) {
                            throw new RpcException(403, "policy", "Not built: it would bury or burn " + String.join(", ", hit.values())
                                    + " where they stand, harm undo cannot bring back: only the owner may");
                        }
                    }
                }
                // G66: decided by kind (blocks; world.explosive for TNT, G65) where it builds, as a command's fill is.
                gm.effectDecisions().decideBuild(buildRights, a.raw(), level, new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]}, explosiveBlocks);
                // Principle 5: fire, a fluid or an explosive it places spreads, flows or explodes on later ticks, which
                // undo cannot take back (a command placing them asks the same row, Effect.spreads): an owner decides first.
                if (cells.any(Cell::spreads) || explosiveBlocks > 0) {
                    String why = gm.gate().unrestorableRefusal(buildRights.agent(), requester,
                            explosiveBlocks > 0 ? "world.explosive" : "blocks");
                    if (why != null) throw new RpcException(403, "policy", "Not built: it places what " + why);
                }
            }
            // Its own blocks come back on undo; what they burn, flood or blow up does not: the receipt says so.
            if (cells.any(c -> c.spreads() || c.explosive())) {
                ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
                if (c != null) c.unrestorable();
            }
            // Box hold (VISION V22): another request's running or recent work in this box refuses it as busy.
            gm.consistency().claim(a.caller(), a.raw(), !limited, List.of(new ua.zentix.almighty.world.Consistency.Box("build",
                    Dims.id(level), new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]})));
            // Charged only once nothing refuses it (a busy box charges nothing).
            if (limited) gm.gate().charge(a.caller().name(), requester,
                    new ContentLimits.Amounts(carriedTotal.items(), plan.size(), carriedTotal.summons()), explosiveBlocks, 0);
            return BuildJob.build(level, gm.areas(), plan, cells.saves(), cells.entities(), Api.CHUNK_WAIT_TICKS);
        }, Api.waitSeconds(a));
    }
}
