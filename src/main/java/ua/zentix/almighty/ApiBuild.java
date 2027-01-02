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
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.world.Dims;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * The {@code build} method of {@link Api}: the plan parsed on the bridge thread, chunks and the job on the server thread.
 */
final class ApiBuild {
    private ApiBuild() {}

    /** A plan as parsed, and what it does as a command's effect says it: what it is decided by and what a person asked about it reads. */
    record Plan(ServerLevel level, BuildPlan<Cell> ops, CellReader cells, ContentLimits.Amounts carried, Effect effect) {}

    /** Parse a build's plan (any thread: registries are read-only after startup); {@code limited}, {@code lifted}: as {@link CellReader}. */
    static Plan plan(MinecraftServer server, Args a, boolean limited, java.util.function.Predicate<String> lifted) throws RpcException {
        ServerLevel level = Dims.level(server, a);
        CellReader cells = new CellReader(level, limited, lifted);
        BuildPlan<Cell> plan = ContentLimits.collect(() -> BuildPlan.parse(a.array("ops"), cells, Mc.minBuildHeight(level),
                Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get())).within(lifted);
        // Below the owner, what block data carries and explosives are charged per placed block: the plan is walked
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
        int[] b = plan.bounds();
        Effect effect = new Effect("build", true, List.of("build"), "build", "blocks", explosives > 0 ? Set.of("world.explosive") : Set.of(),
                EffectTable.Target.NONE, Map.of(), false, Dims.id(level), List.of(new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]}),
                new ContentLimits.Amounts(0, plan.size(), 0), explosives, 1, null, 0, 0, "journal", List.of(), true, false, Map.of(), false,
                Map.of(), cells.unusual(), false);
        return new Plan(level, plan, cells, held, effect);
    }

    /**
     * What a person asked about a build reads of it ({@code Confirmations.Reader}): the plan's effect with its positions
     * told apart, those written, those cleared to air and the places only saved; undoable only where an undo brings all
     * of it back. Walks the plan. Any thread.
     */
    static Effect question(MinecraftServer server, Args a) throws RpcException {
        Plan read = plan(server, a, false, k -> true);
        long written = 0, cleared = 0;
        BuildPlan.Placement<Cell> at = new BuildPlan.Placement<>();
        while (read.ops().next(at)) {
            if (at.block.save() != null) continue;
            if (at.block.air()) cleared++;
            else written++;
        }
        int saves = read.cells().saves().size();
        Map<String, Effect.Arg> args = new java.util.HashMap<>();
        if (cleared > 0) args.put("clears", Effect.Arg.text(String.valueOf(cleared)));
        if (saves > 0) args.put("saves", Effect.Arg.text(String.valueOf(saves)));
        Effect e = read.effect();
        boolean stays = saves > 0 || read.cells().entities().stream().anyMatch(ApiBuild::explodes) || read.cells().any(c -> c.spreads() || c.explosive());
        return new Effect(e.command(), true, e.path(), e.matched(), e.kind(), e.also(), e.target(), e.others(), false, e.dim(), e.places(),
                new ContentLimits.Amounts(0, written, read.cells().entities().size()), 0, 1, null, 0, 0, stays ? "none" : "journal", List.of(), true, false, Map.of(), false,
                args, e.unusual(), false);
    }

    /** Whether an entity of a template blows up by itself: what it blows up is not undone. */
    private static boolean explodes(ua.zentix.almighty.building.TemplateEntity e) {
        var id = net.minecraft.resources.ResourceLocation.tryParse(Mc.text(e.data().get("id")));
        return id != null && net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(id)
                .filter(t -> net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(t).is(ua.zentix.almighty.policy.effect.Hazards.EXPLOSIVE)).isPresent();
    }

    /**
     * Whom the plan would bury or burn where they stand: it fills another player's feet or head with what kills them, harm undo
     * cannot bring back (shared with setblock, fill and clone). Server thread.
     */
    private static java.util.Collection<String> buried(GmServer gm, ServerLevel level, java.util.UUID requester, BuildPlan<Cell> plan, int[] b) {
        int[] lo = {b[0], b[1], b[2]}, hi = {b[3], b[4], b[5]};
        Set<Long> stand = new java.util.HashSet<>();
        ua.zentix.almighty.policy.effect.Hazards.buried(level, requester, gm.bots()::isBotName, lo, hi, q -> stand.add(q.asLong()));
        if (stand.isEmpty()) return List.of();
        // The last op at each such position decides (a room carved out of a fill leaves air), one look per
        // op and position, never a walk of the plan on the server thread.
        Set<Long> fills = new java.util.HashSet<>();
        for (long k : stand) {
            net.minecraft.core.BlockPos q = net.minecraft.core.BlockPos.of(k);
            BuildPlan.Placement<Cell> at = plan.finalAt(q.getX(), q.getY(), q.getZ());
            if (at != null && at.block.kills() && (!at.keep || level.getBlockState(q).isAir())) fills.add(k);
        }
        return ua.zentix.almighty.policy.effect.Hazards.buried(level, requester, gm.bots()::isBotName, lo, hi, q -> fills.contains(q.asLong())).values();
    }

    /**
     * Building: parse the plan on the bridge thread (registries are read-only after startup); acquire chunks
     * and submit the job on the server thread.
     */
    static CompletableFuture<JsonElement> build(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        var buildRights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        boolean limited = buildRights != null && !buildRights.owner();
        java.util.function.Predicate<String> lifted = limited ? gm.gate().contentLifted(buildRights) : k -> false;
        Plan read = plan(server, a, limited, lifted);
        ServerLevel level = read.level();
        CellReader cells = read.cells();
        BuildPlan<Cell> plan = read.ops();
        long explosiveBlocks = read.effect().explosives();
        int[] b = plan.bounds();
        gm.gate().zone(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.BUILD, Dims.id(level),
                new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]});
        // A player's request below owner is charged to that player's hourly block quota.
        // The agent's own initiative below owner is charged to the agent (dropping the ticket must not lift the quota).
        java.util.UUID requester = a.caller().requester();
        ua.zentix.almighty.policy.Taken takes = ua.zentix.almighty.policy.Taken.of(List.of(read.effect()))
                .with(new ContentLimits.Amounts(read.carried().items(), plan.size(), read.carried().summons()));
        return gm.submit(() -> {
            // Claims: below owner, as the requester (or a stranger, unasked), on the server thread.
            if (limited) {
                String claimed = gm.claimRights().refusal(ua.zentix.almighty.policy.Gate.subject(buildRights), requester, level, b[0], b[2], b[3], b[5]);
                if (claimed != null) throw ContentLimits.refusal(ContentLimits.CLAIMS, "Not built: " + claimed);
                // The look costs a walk of the operations per player, on this thread: never for a plan the quota refuses.
                if (cells.any(Cell::kills)) {
                    gm.charges().affords(a.caller().name(), requester, takes);
                    var hit = buried(gm, level, requester, plan, b);
                    if (!hit.isEmpty()) {
                        throw new RpcException(403, "policy", "Not built: it would bury or burn " + String.join(", ", hit)
                                + " where they stand, harm undo cannot bring back: only the owner may");
                    }
                }
                // Decided by kind (blocks; world.explosive for TNT) where it builds, as a command's fill is.
                gm.effectDecisions().decideBuild(buildRights, a.raw(), level, read.effect());
                // Principle 5: fire, a fluid or an explosive it places spreads, flows or explodes on later ticks, which
                // undo cannot take back (a command placing them asks the same row, Effect.spreads): an owner decides first.
                if (cells.any(Cell::spreads) || explosiveBlocks > 0) {
                    String why = gm.gate().unrestorableRefusal(new ua.zentix.almighty.policy.Doer(buildRights.agent(), requester, buildRights.mind(), a.caller().via()),
                            explosiveBlocks > 0 ? "world.explosive" : "blocks");
                    if (why != null) throw new RpcException(403, "policy", "Not built: it places what " + why);
                }
            }
            // What the opener took from a mind holds for the owner's build through it too.
            else if (buildRights != null) {
                Set<String> dropped = buildRights.dropped();
                ua.zentix.almighty.policy.effect.EffectDecisions.undropped(dropped, List.of(read.effect()));
                String why = dropped.contains("world.explosive") && cells.any(Cell::explosive) ? "world.explosive"
                        : dropped.contains("others.harm") && cells.any(Cell::kills) && !buried(gm, level, requester, plan, b).isEmpty() ? "others.harm" : null;
                if (why != null) throw new RpcException(403, "policy", "Not built: " + ua.zentix.almighty.policy.effect.EffectDecisions.droppedWords(why));
                // As a command placing it: a command block, a spawner, any block with data of its own.
                if (buildRights.kept() && (!cells.unusual().filled().isEmpty() || cells.any(c -> c.save() == null && (c.block() != null ? c.block().getState() : c.state()).is(ContentLimits.NEVER_BUILD)))) {
                    throw new RpcException(403, "policy", "Not built: what blocks with data of their own do is not read before they stand, and this mind is kept from a kind of effect. "
                            + ua.zentix.almighty.policy.Gate.DROPPED);
                }
            }
            // Laying an entity down is summoning it: decided, limited and counted as that command, before anything is written.
            ua.zentix.almighty.policy.Taken all = takes;
            ua.zentix.almighty.policy.effect.EffectDecisions.ByEffect decided = null;
            boolean lasting = cells.entities().stream().anyMatch(ApiBuild::explodes);
            if ((limited || buildRights != null && buildRights.kept()) && !cells.entities().isEmpty()) {
                // Read only where the quota has room for them: each is a command to parse.
                if (limited) gm.charges().affords(a.caller().name(), requester, takes.with(takes.amounts().plus(new ContentLimits.Amounts(0, 0, cells.entities().size()))));
                var summons = gm.effectDecisions().decide(a.caller(), buildRights, "build", a.raw(),
                        cells.entities().stream().map(ua.zentix.almighty.building.TemplateEntity::summon).toList(), ua.zentix.almighty.policy.effect.EffectDecisions.Ask.NOW);
                gm.effectDecisions().places().call(a, summons);
                decided = summons;
                all = all.plus(summons.takes());
                lasting |= summons.effects().stream().anyMatch(e -> !"journal".equals(e.undoable()));
            }
            // Its own blocks come back on undo; what they burn, flood or blow up does not: the receipt says so.
            if (lasting || cells.any(c -> c.spreads() || c.explosive())) {
                ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
                if (c != null) c.unrestorable();
            }
            // Box hold: another request's running or recent work in this box refuses it as busy.
            gm.consistency().claim(a.caller(), a.raw(), !limited, List.of(new ua.zentix.almighty.world.Consistency.Box("build",
                    Dims.id(level), new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]})));
            // Charged only once nothing refuses it (a busy box charges nothing).
            if (decided != null) gm.effectDecisions().record(decided);
            if (limited) gm.charges().charge(a.caller().name(), requester, all);
            return BuildJob.build(level, gm.areas(), plan, cells.saves(), cells.entities(), cells.entitiesLeft());
        }, Api.waitSeconds(a));
    }
}
