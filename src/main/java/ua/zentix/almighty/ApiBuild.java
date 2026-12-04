package ua.zentix.almighty;

import com.google.gson.JsonElement;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.building.BuildPlan;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Dims;

import java.util.List;
import java.util.Map;
import java.util.UUID;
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
        HolderLookup<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        // Below owner: block states only, never #almighty:never_build (plan 4.3).
        var buildRights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        boolean limited = buildRights != null && buildRights.effective() != ua.zentix.almighty.policy.Role.OWNER;
        // E2.6: block data or a never-built block a row grants these rights (blocks.data, blocks.never_build) is built;
        // what the data holds is still checked by its own kinds, and what it carries is charged per placed block.
        java.util.Map<String, ua.zentix.almighty.policy.ContentLimits.Amounts> carried = new java.util.HashMap<>();
        // G65: block specs that place an explosive block (TNT), counted per placed block below.
        java.util.Set<String> explosive = new java.util.HashSet<>();
        // G117: block specs that kill whoever stands in them (lava, fire, a solid block), checked against players below.
        java.util.Set<String> smothering = new java.util.HashSet<>();
        // Block specs that spread on their own (fire, a fluid source or waterlogged block; EffectReader.spreads): undo
        // cannot take back what they burn or flood, as a command placing them.
        java.util.Set<String> spreading = new java.util.HashSet<>();
        BuildPlan<BlockInput> plan = ua.zentix.almighty.policy.ContentLimits.collect(
                () -> BuildPlan.parse(a.array("ops"), s -> {
                    try {
                        BlockStateParser.BlockResult r = BlockStateParser.parseForBlock(blocks, s, true);
                        if (r.blockState().is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE_BLOCK)) explosive.add(s);
                        if (ua.zentix.almighty.policy.effect.EffectReader.kills(r.blockState(), level, net.minecraft.core.BlockPos.ZERO)) smothering.add(s);
                        if (ua.zentix.almighty.policy.effect.EffectReader.spreads(r.blockState())) spreading.add(s);
                        if (limited) {
                            var held = ua.zentix.almighty.policy.ContentLimits.block(server, s, r.blockState(), r.nbt());
                            if (!held.equals(ua.zentix.almighty.policy.ContentLimits.Amounts.NONE)) carried.put(s, held);
                        }
                        return new BlockInput(r.blockState(), r.properties().keySet(), r.nbt());
                    } catch (CommandSyntaxException e) {
                        throw RpcException.badRequest("block \"" + s + "\": " + e.getMessage());
                    }
                }, Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get()))
                .within(limited ? gm.gate().contentLifted(buildRights) : k -> false);
        // Only where block data with items or mobs was let through: walk the plan once more to count each placed block.
        ua.zentix.almighty.policy.ContentLimits.Amounts held = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        if (!carried.isEmpty()) {
            BuildPlan<ua.zentix.almighty.policy.ContentLimits.Amounts> count = BuildPlan.parse(a.array("ops"),
                    s -> carried.getOrDefault(s, ua.zentix.almighty.policy.ContentLimits.Amounts.NONE),
                    Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
            BuildPlan.Placement<ua.zentix.almighty.policy.ContentLimits.Amounts> at = new BuildPlan.Placement<>();
            while (count.next(at)) if (at.block != null) held = held.plus(at.block);
        }
        final ua.zentix.almighty.policy.ContentLimits.Amounts carriedTotal = held;
        long explosives = 0;
        if (limited && !explosive.isEmpty()) {
            BuildPlan<Boolean> count = BuildPlan.parse(a.array("ops"), explosive::contains,
                    Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
            BuildPlan.Placement<Boolean> at = new BuildPlan.Placement<>();
            while (count.next(at)) if (Boolean.TRUE.equals(at.block)) explosives++;
        }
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
                if (claimed != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not built: " + claimed);
                // G117: a plan that fills another player's feet or head with what kills them is harm undo cannot bring
                // back (G114's test, shared with setblock, fill and clone): the owner's to decide.
                if (!smothering.isEmpty()) {
                    int[] lo = {b[0], b[1], b[2]}, hi = {b[3], b[4], b[5]};
                    java.util.Set<Long> stand = new java.util.HashSet<>();
                    ua.zentix.almighty.policy.effect.EffectReader.buried(level, requester, gm.bots()::isBotName, lo, hi, q -> stand.add(q.asLong()));
                    if (!stand.isEmpty()) {
                        // The last op at each such position decides (a room carved out of a fill leaves air), one look per
                        // op and position, never a walk of the plan on the server thread (review of #537).
                        java.util.Set<Long> fills = new java.util.HashSet<>();
                        BuildPlan<Boolean> look = BuildPlan.parse(a.array("ops"), smothering::contains,
                                Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
                        for (long k : stand) {
                            net.minecraft.core.BlockPos q = net.minecraft.core.BlockPos.of(k);
                            BuildPlan.Placement<Boolean> at = look.finalAt(q.getX(), q.getY(), q.getZ());
                            if (at != null && Boolean.TRUE.equals(at.block) && (!at.keep || level.getBlockState(q).isAir())) fills.add(k);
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
                if (!spreading.isEmpty() || explosiveBlocks > 0) {
                    String why = gm.gate().unrestorableRefusal(buildRights.agent(), requester,
                            explosiveBlocks > 0 ? "world.explosive" : "blocks");
                    if (why != null) throw new RpcException(403, "policy", "Not built: it places what " + why);
                }
            }
            // Its own blocks come back on undo; what they burn, flood or blow up does not: the receipt says so.
            if (!spreading.isEmpty() || !explosive.isEmpty()) {
                ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
                if (c != null) c.unrestorable();
            }
            // Box hold (VISION V22): another request's running or recent work in this box refuses it as busy.
            gm.consistency().claim(a.caller(), a.raw(), !limited, List.of(new ua.zentix.almighty.world.Consistency.Box("build",
                    Dims.id(level), new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]})));
            // Charged only once nothing refuses it (a busy box charges nothing).
            if (limited) gm.gate().charge(a.caller().name(), requester,
                    new ua.zentix.almighty.policy.ContentLimits.Amounts(carriedTotal.items(), plan.size(), carriedTotal.summons()), explosiveBlocks, 0);
            return BuildJob.build(level, gm.areas(), plan, Api.CHUNK_WAIT_TICKS);
        }, Api.waitSeconds(a));
    }
}
