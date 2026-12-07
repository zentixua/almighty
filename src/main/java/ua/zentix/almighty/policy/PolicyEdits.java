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
    private static void gives(java.util.List<String> out, String who, Map<Role, Set<String>> was, Map<Role, Set<String>> now) {
        for (Map.Entry<Role, Set<String>> g : now.entrySet()) {
            for (String k : g.getValue()) {
                boolean before = false;
                for (Map.Entry<Role, Set<String>> w : was.entrySet()) if (w.getValue().contains(k) && g.getKey().atLeast(w.getKey())) before = true;
                if (!before) out.add(who + " gives " + k + " to " + g.getKey().id() + " (grant)");
            }
        }
    }

    /**
     * What the new policy grants that the old did not (or a change of owners), as a summary for the owner; null if
     * nothing: a change that only restricts. Openness is what the agent may do unasked (public < friends < private),
     * what a verified player gets without a grant (friends: member) and who can address the agents at all (leaving
     * private lets players in).
     */
    public static String grants(Policy old, Policy neu) {
        java.util.List<String> out = new java.util.ArrayList<>();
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
        Set<String> agents = new LinkedHashSet<>(old.agents().keySet());
        agents.addAll(neu.agents().keySet());
        agents.add("gm");
        for (String a : agents) {
            if (neu.ceiling(a).compareTo(old.ceiling(a)) > 0) out.add("agent " + a + " ceiling " + old.ceiling(a).id() + " → " + neu.ceiling(a).id());
            if (neu.floor(a).compareTo(old.floor(a)) > 0) out.add("agent " + a + " floor " + old.floor(a).id() + " → " + neu.floor(a).id());
            // allow_from: dropping it, or a range not listed before, lets the token in from more places.
            List<String> was = from(old, a), now = from(neu, a);
            if (!was.isEmpty() && (now.isEmpty() || !was.containsAll(now))) out.add("agent " + a + " accepted from more addresses (allow_from)");
            // E2.11: the agent's own rows: refusing less, or giving more (a kind to a lower role, or a new one).
            Policy.AgentRules ro = old.agents().get(a), rn = neu.agents().get(a);
            Set<String> denyWas = ro == null ? Set.of() : ro.deny(), denyNow = rn == null ? Set.of() : rn.deny();
            if (!denyNow.containsAll(denyWas)) out.add("agent " + a + " refuses less (deny)");
            Map<String, Set<String>> inWas = ro == null ? Map.of() : ro.denyIn(), inNow = rn == null ? Map.of() : rn.denyIn();
            for (Map.Entry<String, Set<String>> z : inWas.entrySet()) {
                if (!inNow.getOrDefault(z.getKey(), Set.of()).containsAll(z.getValue())) out.add("agent " + a + " refuses less in zone " + z.getKey() + " (deny_in)");
            }
            // G72: the address book decides whose chat reaches which agent (and mints its speaker's ticket): a name or
            // typo name added, or a display name changed, widens what the agent hears or who it speaks as.
            List<String> nWas = ro == null ? List.of() : ro.names(), nNow = rn == null ? List.of() : rn.names();
            List<String> tWas = ro == null ? List.of() : ro.typoNames(), tNow = rn == null ? List.of() : rn.typoNames();
            if (!nWas.containsAll(nNow) || !tWas.containsAll(tNow)) out.add("agent " + a + " answers to more names (names, typo_names)");
            if (!java.util.Objects.equals(ro == null ? null : ro.displayName(), rn == null ? null : rn.displayName())) {
                out.add("agent " + a + " display name changed");
            }
            gives(out, "agent " + a, ro == null ? Map.of() : ro.grant(), rn == null ? Map.of() : rn.grant());
            // 06.12 P1: rows through one of its minds widen as the agent's own do, and also by lasting longer.
            Map<String, Policy.MindRules> mWas = ro == null ? Map.of() : ro.minds(), mNow = rn == null ? Map.of() : rn.minds();
            for (Map.Entry<String, Policy.MindRules> m : mNow.entrySet()) {
                String who = "agent " + a + " mind " + m.getKey();
                Policy.MindRules mw = mWas.get(m.getKey()), mn = m.getValue();
                if (mw == null) {
                    gives(out, who, Map.of(), mn.grant());
                    continue;
                }
                if (!mn.deny().containsAll(mw.deny())) out.add(who + " refuses less (deny)");
                for (Map.Entry<String, Set<String>> z : mw.denyIn().entrySet()) {
                    if (!mn.denyIn().getOrDefault(z.getKey(), Set.of()).containsAll(z.getValue())) out.add(who + " refuses less in zone " + z.getKey() + " (deny_in)");
                }
                gives(out, who, mw.grant(), mn.grant());
                if (!mn.grant().isEmpty() && (mn.until() == 0 ? mw.until() != 0 : mw.until() != 0 && mn.until() > mw.until())) {
                    out.add(who + " gives for longer (until)");
                }
                // An end that comes sooner (or at all) to what it refuses refuses less.
                if ((!mw.deny().isEmpty() || !mw.denyIn().isEmpty()) && mn.until() != 0 && (mw.until() == 0 || mn.until() < mw.until())) {
                    out.add(who + " refuses for less time (until)");
                }
            }
            for (Map.Entry<String, Policy.MindRules> m : mWas.entrySet()) {
                if (!mNow.containsKey(m.getKey()) && (!m.getValue().deny().isEmpty() || !m.getValue().denyIn().isEmpty())) {
                    out.add("agent " + a + " mind " + m.getKey() + " refuses less (removed)");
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
        for (Map.Entry<String, Policy.Zone> e : old.zones().entrySet()) {
            Policy.Zone was = e.getValue(), now = neu.zones().get(e.getKey());
            if (was.deny().isEmpty()) continue;
            if (now == null || !now.deny().containsAll(was.deny()) || !sameBox(was, now)) out.add("zone " + e.getKey() + " denies less");
        }
        // G31: a permission plugin's grant scoped to almighty:zone=<name> applies in that zone's box, whatever the zone
        // denies or lets the agent do, so a zone added, or one whose box now covers more, widens those grants.
        for (Map.Entry<String, Policy.Zone> e : neu.zones().entrySet()) {
            Policy.Zone now = e.getValue(), was = old.zones().get(e.getKey());
            if (was == null) out.add("zone " + e.getKey() + " added (a permission plugin's almighty:zone grants apply in it)");
            else if (!within(now, was)) out.add("zone " + e.getKey() + " covers more (a permission plugin's almighty:zone grants apply in it)");
        }
        for (Map.Entry<String, Policy.Zone> e : neu.zones().entrySet()) {
            Policy.Zone now = e.getValue(), was = old.zones().get(e.getKey());
            if (now.agentMay().isEmpty()) continue;
            if (was == null || !was.agentMay().containsAll(now.agentMay()) || !sameBox(was, now)) out.add("zone " + e.getKey() + " lets the agent do more");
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
        Set<String> agents = new LinkedHashSet<>(old.agents().keySet());
        agents.addAll(neu.agents().keySet());
        agents.add("gm");
        for (String a : agents) {
            if (neu.ceiling(a) == Role.OWNER && old.ceiling(a) != Role.OWNER) return "raising agent " + a + " to an owner ceiling";
        }
        return null;
    }
}
