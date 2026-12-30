package ua.zentix.almighty.policy;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Comparing two policies (plan 4.10): whether a new policy is only more restrictive than the old one (then the agent
 * may apply it on its own initiative), and which changes are host-level (only the console may make them).
 */
public final class PolicyEdits {
    /** An agent or a mind the policy does not name. */
    private static final Policy.AgentRules NO_AGENT = new Policy.AgentRules(null, null);
    private static final Policy.MindRules NO_MIND = new Policy.MindRules(Set.of(), Map.of(), Map.of(), 0);

    private PolicyEdits() {}

    private static int openness(Policy.Preset p) {
        return switch (p) {
            case PUBLIC -> 0;
            case FRIENDS -> 1;
            case PRIVATE -> 2;
        };
    }

    private static int trust(Identity.Mode m) {
        return switch (m) {
            // mojang: v4 UUIDs with online-mode on; auto adds Floodgate players (rights audit m5); proxy also with
            // online-mode off (behind a proxy); offline everyone.
            case MOJANG -> 0;
            case AUTO -> 1;
            case PROXY -> 2;
            case OFFLINE -> 3;
        };
    }

    /** A kind given to a role that {@code was} did not give it to (that role or one below). */
    private static void gives(List<String> out, String who, Map<Role, Set<String>> was, Map<Role, Set<String>> now) {
        for (Map.Entry<Role, Set<String>> g : now.entrySet()) {
            for (String k : g.getValue()) {
                boolean before = false;
                for (Map.Entry<Role, Set<String>> w : was.entrySet()) if (w.getValue().contains(k) && g.getKey().atLeast(w.getKey())) before = true;
                if (!before) out.add(who + " gives " + k + " to " + g.getKey().id() + " (grant)");
            }
        }
    }

    /** What {@code who} refused and does not any more, everywhere or in a zone. */
    private static void refusesLess(List<String> out, String who, Set<String> was, Set<String> now, Map<String, Set<String>> inWas, Map<String, Set<String>> inNow) {
        if (!now.containsAll(was)) out.add(who + " refuses less (deny)");
        inWas.forEach((zone, kinds) -> {
            if (!inNow.getOrDefault(zone, Set.of()).containsAll(kinds)) out.add(who + " refuses less in zone " + zone + " (deny_in)");
        });
    }

    /** The names of both, the old ones first. */
    private static Set<String> both(Map<String, ?> was, Map<String, ?> now) {
        Set<String> out = new LinkedHashSet<>(was.keySet());
        out.addAll(now.keySet());
        return out;
    }

    /**
     * What the new policy grants that the old did not (or a change of owners), as a summary for the owner; null if
     * nothing: a change that only restricts. Openness is what the agent may do unasked (public < friends < private),
     * what a verified player gets without a grant (friends: member) and who can address the agents at all (leaving
     * private lets players in).
     */
    public static String grants(Policy old, Policy neu) {
        List<String> out = new java.util.ArrayList<>();
        if (openness(neu.preset()) > openness(old.preset())) out.add("preset " + old.preset().id() + " → " + neu.preset().id());
        else if (neu.preset() != old.preset() && (old.preset() == Policy.Preset.PRIVATE
                || neu.preset().playerRole().compareTo(old.preset().playerRole()) > 0)) {
            out.add("preset " + old.preset().id() + " → " + neu.preset().id() + " (players reach the agents, as " + neu.preset().playerRole().id() + ")");
        }
        // Who counts as verified: mojang v4 UUIDs, auto also Floodgate players, proxy also with online-mode off,
        // offline everyone.
        if (trust(neu.identity()) > trust(old.identity())) out.add("identity " + old.identity() + " → " + neu.identity());
        for (UUID o : neu.owners()) if (!old.owners().contains(o)) out.add("a new owner " + o);
        // Removing an owner narrows rights but takes control away from a person: never on the agent's own initiative.
        for (UUID o : old.owners()) if (!neu.owners().contains(o)) out.add("removing owner " + o);
        Set<String> agents = both(old.agents(), neu.agents());
        agents.add("gm");
        for (String a : agents) {
            if (neu.ceiling(a).compareTo(old.ceiling(a)) > 0) out.add("agent " + a + " ceiling " + old.ceiling(a).id() + " → " + neu.ceiling(a).id());
            if (neu.floor(a).compareTo(old.floor(a)) > 0) out.add("agent " + a + " floor " + old.floor(a).id() + " → " + neu.floor(a).id());
            // allow_from: dropping it, or a range not listed before, lets the token in from more places.
            List<String> was = from(old, a), now = from(neu, a);
            if (!was.isEmpty() && (now.isEmpty() || !was.containsAll(now))) out.add("agent " + a + " accepted from more addresses (allow_from)");
            // E2.11: the agent's own rows: refusing less, or giving more (a kind to a lower role, or a new one).
            Policy.AgentRules ro = old.agents().getOrDefault(a, NO_AGENT), rn = neu.agents().getOrDefault(a, NO_AGENT);
            refusesLess(out, "agent " + a, ro.deny(), rn.deny(), ro.denyIn(), rn.denyIn());
            // G72: the address book decides whose chat reaches which agent (and mints its speaker's ticket): a name or
            // typo name added, or a display name changed, widens what the agent hears or who it speaks as.
            if (!ro.names().containsAll(rn.names()) || !ro.typoNames().containsAll(rn.typoNames())) out.add("agent " + a + " answers to more names (names, typo_names)");
            if (!java.util.Objects.equals(ro.displayName(), rn.displayName())) out.add("agent " + a + " display name changed");
            gives(out, "agent " + a, ro.grant(), rn.grant());
            // 06.12 P1: rows through one of its minds widen as the agent's own do, and also by lasting longer.
            for (String mind : both(ro.minds(), rn.minds())) {
                String who = "agent " + a + " mind " + mind;
                Policy.MindRules mw = ro.minds().getOrDefault(mind, NO_MIND), mn = rn.minds().getOrDefault(mind, NO_MIND);
                refusesLess(out, who, mw.deny(), mn.deny(), mw.denyIn(), mn.denyIn());
                gives(out, who, mw.grant(), mn.grant());
                if (!mn.grant().isEmpty() && mw.until() != 0 && (mn.until() == 0 || mn.until() > mw.until())) out.add(who + " gives for longer (until)");
                // An end that comes sooner (or at all) to what it refuses refuses less.
                if ((!mw.deny().isEmpty() || !mw.denyIn().isEmpty()) && mn.until() != 0 && (mw.until() == 0 || mn.until() < mw.until())) {
                    out.add(who + " refuses for less time (until)");
                }
            }
        }
        // A zone an agent's deny_in names guards as the agent's own rows do (E2.11): moving or removing it narrows them.
        Set<String> agentZones = new LinkedHashSet<>();
        for (Policy.AgentRules r : old.agents().values()) {
            agentZones.addAll(r.denyIn().keySet());
            for (Policy.MindRules m : r.minds().values()) agentZones.addAll(m.denyIn().keySet());
        }
        for (String z : agentZones) {
            Policy.Zone was = old.zones().get(z), now = neu.zones().get(z);
            if (was != null && (now == null || !sameBox(was, now))) out.add("zone " + z + " moved (an agent's deny_in names it)");
        }
        for (String z : both(old.zones(), neu.zones())) {
            Policy.Zone was = old.zones().get(z), now = neu.zones().get(z);
            boolean same = was != null && now != null && sameBox(was, now);
            if (was != null && !was.deny().isEmpty() && (!same || !now.deny().containsAll(was.deny()))) out.add("zone " + z + " denies less");
            // G31: a permission plugin's grant scoped to almighty:zone=<name> applies in that zone's box, whatever the zone
            // denies or lets the agent do, so a zone added, or one whose box now covers more, widens those grants.
            if (was == null) out.add("zone " + z + " added (a permission plugin's almighty:zone grants apply in it)");
            else if (now != null && !within(now, was)) out.add("zone " + z + " covers more (a permission plugin's almighty:zone grants apply in it)");
            if (now != null && !now.agentMay().isEmpty() && (!same || !was.agentMay().containsAll(now.agentMay()))) out.add("zone " + z + " lets the agent do more");
        }
        if (!old.safety().askAdmin().containsAll(neu.safety().askAdmin())) out.add("more kinds may reach admins (ask_admin)");
        if (!neu.safety().confirmFirst().containsAll(old.safety().confirmFirst())) out.add("fewer kinds need confirmation (confirm_first)");
        if (old.safety().privacyNotice() && !neu.safety().privacyNotice()) out.add("joining players no longer told an AI reads their messages (privacy_notice)");
        if (neu.limits().wider(old.limits())) out.add("larger quotas");
        if (neu.numbers().wider(old.numbers())) out.add("looser defaults");
        // F17: version 2 starts new worlds on a profile template instead of today's rules.
        return out.isEmpty() ? null : String.join("; ", out);
    }

    private static List<String> from(Policy p, String agent) {
        Policy.AgentRules r = p.agents().get(agent);
        return r == null ? List.of() : r.allowFrom().stream().map(AddressRange::text).toList();
    }

    /** Whether zone {@code a}'s box lies wholly inside {@code b}'s, in the same dimension. */
    private static boolean within(Policy.Zone a, Policy.Zone b) {
        if (!a.dim().equals(b.dim())) return false;
        for (int i = 0; i < 3; i++) {
            int aLo = Math.min(a.from()[i], a.to()[i]), aHi = Math.max(a.from()[i], a.to()[i]);
            int bLo = Math.min(b.from()[i], b.to()[i]), bHi = Math.max(b.from()[i], b.to()[i]);
            if (aLo < bLo || aHi > bHi) return false;
        }
        return true;
    }

    private static boolean sameBox(Policy.Zone a, Policy.Zone b) {
        return a.dim().equals(b.dim()) && java.util.Arrays.equals(a.from(), b.from()) && java.util.Arrays.equals(a.to(), b.to());
    }

    /** A change only the console may make (plan 4.10): an agent raised to an owner ceiling. Null if none. */
    public static String hostLevel(Policy old, Policy neu) {
        Set<String> agents = both(old.agents(), neu.agents());
        agents.add("gm");
        for (String a : agents) {
            if (neu.ceiling(a) == Role.OWNER && old.ceiling(a) != Role.OWNER) return "raising agent " + a + " to an owner ceiling";
        }
        return null;
    }
}
