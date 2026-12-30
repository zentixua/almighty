package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.effect.Decide;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The rights decisions as they were before the rights table (frozen from {@code main} before the rights table, when they were the
 * only path): the gate's node holding and zone markers, the zone check at a box, the allowance by effect and the
 * quota charge. {@link RightsTableDiffTest}'s oracle; nothing in the mod calls this. Node defaults are read from
 * {@link Node#defaultRole} (data now), as the table reads them.
 */
final class BeforeTable {
    private BeforeTable() {}

    /** Whether a call passes the gate before the rights table and, with a box, the zone check there (confirmations off). */
    static boolean passes(Gate gate, Caller caller, String method, JsonObject params, Node node, Policy policy, int[][] box) {
        Gate.Rights r;
        try {
            r = gate.rights(caller, params);
        } catch (RpcException e) {
            return false;
        }
        boolean ceilingOk = r.ceiling().atLeast(node.defaultRole());
        boolean holds = ceilingOk && (r.ticket() == null ? Nodes.roleHolds(r.floor(), node) : Nodes.holds(r.ticket().player(), node));
        boolean grant = false, only = false;
        if (!holds) {
            if (r.ticket() != null && ceilingOk && Gate.ZONED.contains(method)) {
                for (Policy.Zone z : policy.zones().values()) if (Nodes.holdsIn(r.ticket().player(), node, z.name())) grant = true;
            }
            if (!grant && r.ticket() == null && ceilingOk && Gate.ZONED.contains(method)) {
                for (Policy.Zone z : policy.zones().values()) if (z.agentMay().contains(node.id())) only = true;
            }
            if (!grant && !only) return false;
        }
        if (box == null) {
            if (grant || only) throw new IllegalStateException("zone marker without a box");
            return true;
        }
        if (r.effective() == Role.OWNER) return true;
        String dim = "minecraft:overworld";
        for (Policy.Zone z : policy.zones().values()) if (z.denies(node) && z.meets(dim, box[0], box[1])) return false;
        if (only) {
            for (Policy.Zone z : policy.zones().values()) if (z.agentMay().contains(node.id()) && z.holds(dim, box[0], box[1])) return true;
            return false;
        }
        if (grant) {
            for (Policy.Zone z : policy.zones().values()) {
                if (z.holds(dim, box[0], box[1]) && Nodes.holdsIn(r.ticket().player(), node, z.name())) return true;
            }
            return false;
        }
        return true;
    }

    /** The allowance by effect before the rights table (no player: no plugin and no ceiling cap). */
    static Decide.Allowance allowance(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded, Set<String> granted) {
        boolean owner = role == Role.OWNER;
        Set<String> kinds = owner ? Set.copyOf(EffectTable.KINDS) : Set.copyOf(profile.kinds(role.id()));
        if (!owner && !granted.isEmpty()) {
            Set<String> more = new java.util.HashSet<>(kinds);
            more.addAll(granted);
            kinds = Set.copyOf(more);
        }
        if (kinds.contains("*")) {
            kinds = Set.copyOf(EffectTable.KINDS);
            owner = true;
        }
        int max = owner ? 4 : 0;
        if (!owner) {
            for (Role r : Role.values()) {
                var k = profile.roles().get(r.id());
                if (k != null && role.atLeast(r)) max = Math.max(max, k.maxLevel());
            }
        }
        return new Decide.Allowance(profile.name(), role.id(), owner, kinds, max, opLevel, ceiling.commandLevel(), levelNeeded,
                // Principle 5's row is below the owner (the map reset's asked the owner too); the owner is never asked.
                profile.ownerDecidesUnrestorable() && role != Role.OWNER);
    }

    /** The same for a requesting player: a plugin's kind values and max_level, capped by the ceiling's kinds. */
    static Decide.Allowance allowance(Profiles.Profile profile, Role role, int opLevel, Role ceiling, int levelNeeded, Set<String> granted,
                                      UUID player) {
        Decide.Allowance a = allowance(profile, role, opLevel, ceiling, levelNeeded, granted);
        if (a.owner() || player == null) return a;
        Set<String> kinds = new LinkedHashSet<>(a.kinds());
        if (Identity.verified(player) && Nodes.role(player) != Role.OWNER) {
            for (String k : Nodes.KIND_NODES) {
                Boolean v = Nodes.kindValue(player, k);
                if (v == null) continue;
                if (v) kinds.add(k);
                else kinds.remove(k);
            }
        }
        if (ceiling != Role.OWNER) {
            Decide.Allowance cap = allowance(profile, ceiling, 0, ceiling, 0, granted);
            if (!cap.owner()) kinds.retainAll(cap.kinds());
        }
        Integer max = Nodes.maxLevel(player);
        return new Decide.Allowance(a.profile(), a.role(), false, Set.copyOf(kinds), max == null ? a.maxLevel() : max, a.opLevel(),
                a.ceilingLevel(), a.levelNeeded(), a.ownerDecidesUnrestorable());
    }

    /** The quota charge before the rights table: the policy's hourly quotas (a plugin's per player) and the profile's owner limits. */
    static void charge(BeforeQuotas quotas, Policy policy, Map<String, Integer> ownerLimits, String agent, UUID requester,
                       ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        if (a.none() && explosions <= 0 && size <= 0) return;
        PolicyNumbers l = policy.numbers();
        String who = requester != null ? requester.toString() : "agent:" + agent;
        List<BeforeQuotas.Charge> charges = new ArrayList<>(List.of(
                new BeforeQuotas.Charge("give.items", a.items(), quota(requester, "give_items", l.get(PolicyNumbers.Key.GIVE_ITEMS))),
                new BeforeQuotas.Charge("build.blocks", a.blocks(), quota(requester, "build_blocks", l.get(PolicyNumbers.Key.BUILD_BLOCKS))),
                new BeforeQuotas.Charge("summons", a.summons(), quota(requester, "summons", l.get(PolicyNumbers.Key.SUMMONS)))));
        limit(charges, ownerLimits, "explosives", explosions);
        limit(charges, ownerLimits, "explosive_size", (long) Math.ceil(size));
        limit(charges, ownerLimits, "blocks", a.blocks());
        limit(charges, ownerLimits, "summons", a.summons());
        quotas.chargeAll(who, charges);
    }

    private static long quota(UUID requester, String counter, long fallback) {
        Integer own = Nodes.quotaValue(requester, counter);
        return own != null ? Math.max(0, own) : fallback;
    }

    private static void limit(List<BeforeQuotas.Charge> charges, Map<String, Integer> lim, String key, long amount) {
        Integer max = lim.get(key);
        if (max != null && amount > 0) charges.add(new BeforeQuotas.Charge(key, amount, max, ua.zentix.almighty.policy.rights.RightsCompiler.TEN_MIN, true));
    }
}
