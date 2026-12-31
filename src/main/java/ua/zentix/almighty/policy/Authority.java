package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.act.Absent;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate.Actor;
import ua.zentix.almighty.policy.Gate.MindCap;
import ua.zentix.almighty.policy.Gate.Request;
import ua.zentix.almighty.policy.Gate.Rights;
import ua.zentix.almighty.policy.effect.Kinds;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * On whose authority a call runs: whom a ticket, a mind's work or an admin's yes makes it act as, and so its {@link
 * Rights}. {@link Gate} decides with them what the call may do.
 */
final class Authority {
    private final Policies policies;
    private final Tickets tickets;
    /** The caps of a live mind; null: not live. */
    private volatile Function<String, MindCap> minds = m -> null;

    void minds(Function<String, MindCap> minds) {
        this.minds = minds;
    }

    /** The requests a mind's current work holds, the one that started it first. */
    private volatile Function<String, List<Request>> work = m -> List.of();

    void work(Function<String, List<Request>> work) {
        this.work = work;
    }

    Authority(Policies policies, Tickets tickets) {
        this.policies = policies;
        this.tickets = tickets;
    }

    /** The rights a call runs with, read now; {@link Gate#rights}. */
    Rights rights(Caller caller, JsonObject params) throws RpcException {
        Rights r = read(caller, params);
        answered(r);
        for (Rights w : r.with()) answered(w);
        return r;
    }

    /** #693: a person who is away and whom the permission plugin has not answered for yet is refused, not guessed. */
    private static void answered(Rights r) throws RpcException {
        if (r.ticket() == null || Nodes.known(r.ticket().player())) return;
        throw Absent.away(r.ticket().name(), "the permission plugin has not answered for them yet: try again in a moment");
    }

    private Rights read(Caller caller, JsonObject params) throws RpcException {
        String agent = caller.name();
        Confirmations.Pending running = Confirmations.running();
        if (running != null && running.kind == Confirmations.Kind.ADMIN && running.decider != null) {
            // One call an admin approved: their rights, for this call only (nothing is stored or handed out).
            Tickets.Ticket approved = new Tickets.Ticket("approved", running.decider, running.deciderName, agent, 0,
                    System.currentTimeMillis(), Identity.verified(running.decider));
            return rights(agent, approved, cap(caller.mind()));
        }
        return asked(caller, params);
    }

    /** The rights of whoever asked for the call, an admin's yes aside. */
    private Rights asked(Caller caller, JsonObject params) throws RpcException {
        String agent = caller.name();
        String given = given(params);
        if (params.has("for") && !params.get("for").isJsonNull() && given == null) {
            throw RpcException.badRequest(caller.mind() != null ? "for: a person's name" : "for: the ticket of the player's message");
        }
        // A click on a button this mind sent: the ticket the server minted for that click (ChatActions).
        if (given != null && caller.mind() != null && tickets.isOwnBy(given, caller.mind())) return rights(agent, tickets.check(given, agent), cap(caller.mind()));
        if (caller.acts() != null) return bounded(agent, caller.acts(), cap(caller.mind()), caller.requester());
        if (caller.mind() != null) return bounded(agent, request(caller.mind(), given), cap(caller.mind()), null);
        return rights(agent, given == null ? null : tickets.check(given, agent), null);
    }

    /**
     * The caller with whose request it serves ({@link Caller#acts}) and whom it is recorded as, worked out here once and
     * carried from then on (the Dispatch hook). Unchanged when {@code for} is not valid: the gate refuses it then. A call
     * whose request is already fixed (a script's, one that waited for a yes) names nobody else: 403 {@code for}.
     */
    Caller designate(Caller caller, JsonObject params) throws RpcException {
        String given = given(params);
        boolean click = given != null && caller.mind() != null && tickets.isOwnBy(given, caller.mind());
        List<Actor> acts = caller.acts();
        // None: the mind's own turn, its owner's.
        MindCap cap = acts != null && acts.isEmpty() && caller.mind() != null ? minds.apply(caller.mind()) : null;
        List<Actor> whose = cap != null ? List.of(cap.owner()) : acts;
        if (whose != null && given != null && !click && whose.stream().noneMatch(a -> given.equalsIgnoreCase(a.name()))) {
            throw new RpcException(403, "for", "A script's calls are for whoever asked for the script (" + String.join(", ", whose.stream()
                    .map(Actor::toString).toList()) + "): leave for out; what another person asked for is a call of its own, for them");
        }
        try {
            if (acts == null && click) {
                Tickets.Ticket t = tickets.check(given, caller.name());
                acts = List.of(new Actor(t.player(), t.name()));
            } else if (acts == null && caller.mind() != null) acts = request(caller.mind(), given);
            Caller fixed = caller.withActs(acts, caller.requester());
            if (caller.requester() != null) return fixed;
            // Whoever asked, also while an admin's yes lends the call their rights: what it makes is the asker's.
            Tickets.Ticket t = asked(fixed, params).ticket();
            return fixed.withRequester(t == null ? null : t.player());
        } catch (RpcException e) {
            return acts == null ? caller : caller.withActs(acts, caller.requester());
        }
    }

    /** The call's {@code for}, or null. */
    private static String given(JsonObject params) {
        return params.get("for") instanceof JsonPrimitive f && f.isString() ? f.getAsString() : null;
    }

    /**
     * Whom a call that names nobody serves: the people who spoke to the mind in this work, all of them when several did;
     * when nobody spoke, whoever's note started it. A note that arrives meanwhile informs: it changes nothing. Empty: the
     * mind's own turn.
     */
    static List<Actor> asking(List<Request> work) {
        List<Actor> spoke = work.stream().filter(q -> q.kind() == Request.Kind.LINE).flatMap(q -> q.by().stream()).distinct().toList();
        return !spoke.isEmpty() || work.isEmpty() ? spoke : work.getFirst().by();
    }

    /**
     * The request in {@code work} that {@code person} made: their own line, else a note they alone bound, else the newest
     * that carries them; null: none (a rule of theirs that fired is not their asking).
     */
    private static List<Actor> requestOf(List<Request> work, UUID person) {
        List<Actor> out = null;
        for (Request q : work) {
            if (q.kind() == Request.Kind.RULE || q.by().stream().noneMatch(a -> person.equals(a.person()))) continue;
            if (q.kind() == Request.Kind.LINE) return q.by();
            if (out == null || out.size() > 1 || q.by().size() == 1) out = q.by();
        }
        return out;
    }

    /**
     * Whose request a mind's call serves: with {@code for} the named person's, which must be in its current work (the
     * server's own record of what reached it, never the model's word); else {@link #asking}.
     */
    private List<Actor> request(String mind, String named) throws RpcException {
        List<Request> held = work.apply(mind);
        if (named == null) return asking(held);
        List<Actor> people = held.stream().filter(q -> q.kind() != Request.Kind.RULE).flatMap(q -> q.by().stream()).filter(a -> a.person() != null).distinct().toList();
        Set<UUID> hit = new HashSet<>();
        for (Actor a : people) if (named.equals(a.name())) hit.add(a.person());
        if (hit.isEmpty()) for (Actor a : people) if (named.equalsIgnoreCase(a.name())) hit.add(a.person());
        // Whom the call acts for alone anyway (the mind's own turn, its owner's rule): naming them changes nothing.
        MindCap cap = minds.apply(mind);
        List<Actor> now = asking(held).isEmpty() && cap != null ? List.of(cap.owner()) : asking(held);
        if (hit.isEmpty() && now.size() == 1 && named.equalsIgnoreCase(now.getFirst().name())) return now;
        if (hit.size() == 1) return requestOf(held, hit.iterator().next());
        throw new RpcException(403, "for", "Not allowed: for " + named + ": " + (hit.isEmpty() ? "nothing they asked is in this work"
                : "two people here go by that name") + (people.isEmpty() ? "" : " (it holds requests of " + String.join(", ", people.stream()
                .map(Actor::toString).distinct().toList()) + ")") + ". for names one person whose own request reached you in this work;"
                + " anyone else asks you themself, or clicks a button you send them").detail("for", named);
    }

    /**
     * The rights of a call that serves {@code acts}: those of all of them at once, and of the mind's owner when a person
     * (a mind never does more than whoever it works for may), under the mind's caps, read now. It is recorded as (its
     * requester: receipts, the journal, quotas, what it makes) the weakest of them by role, a tie going to the newest.
     *
     * <p>A bot among them, which pressed a button, bounds it as everybody does, but what it makes is theirs who move its hand: a bot's role
     * may rise later, and nobody would bound it then. Only a call recorded as the bot's ({@code recorded}: a command, which acts
     * on whoever runs it) runs as the bot, with no more than the least of the others may.
     */
    private Rights bounded(String agent, List<Actor> acts, MindCap cap, UUID recorded) {
        List<Actor> all = new ArrayList<>();
        if (cap != null && (acts.isEmpty() || cap.owner().person() != null && !acts.contains(cap.owner()))) all.add(cap.owner());
        all.addAll(acts);
        if (all.isEmpty()) return rights(agent, (Tickets.Ticket) null, cap);
        List<Rights> each = new ArrayList<>();
        boolean only = all.stream().allMatch(Actor::bot);
        Rights main = null;
        Role low = null;
        Rights hand = null;
        for (Actor a : all) {
            Rights r = rights(agent, a, cap);
            each.add(r);
            if (a.bot() && a.person().equals(recorded)) hand = r;
            if (a.bot() && !only) continue;
            Role role = r.effective();
            // A person wins a tie with the floor: a call "for me" then has someone to mean.
            if (low == null || role.compareTo(low) < 0 || role == low && (r.ticket() != null || main.ticket() == null)) {
                main = r;
                low = role;
            }
        }
        // One person named twice bounds it once.
        Rights first = hand != null ? hand : main;
        each.removeIf(first::equals);
        return first.with(each);
    }

    /** Somebody in a mind's work who may do what its call was refused, and what to do about it. */
    record Narrowed(String name, String way) {}

    /**
     * Why a mind's call lacks a right of role {@code needed} although somebody who asked in this work holds it, and the
     * way: the mind works for someone weaker (they ask through their own), or several spoke and the call names none of
     * them. Null: nobody who asked holds it.
     */
    Narrowed narrowed(Rights r, Role needed) {
        MindCap cap = r.mind() == null || r.with().isEmpty() ? null : minds.apply(r.mind());
        if (cap == null) return null;
        UUID owner = cap.owner().person();
        List<Rights> asked = new ArrayList<>(r.with());
        asked.add(r.with(List.of()));
        boolean own = asked.stream().anyMatch(w -> w.ticket() != null && w.ticket().player().equals(owner) && !w.effective().atLeast(needed));
        for (Rights w : asked) {
            if (w.ticket() == null || !w.effective().atLeast(needed)) continue;
            String name = w.ticket().name();
            List<Actor> theirs = requestOf(work.apply(r.mind()), w.ticket().player());
            if (theirs == null || theirs.size() > 1) continue;
            return own ? new Narrowed(name, "This mind works for " + cap.owner().name() + " and never does more than they may (%s). " + name
                    + " may, and can ask their own companion for it.")
                    : new Narrowed(name, "Several people spoke to you in this work, and a call that names none of them does only what all of them"
                    + " may (%s). " + name + " may: if this is what " + name + " asked for, name them in for (for a script, on the script call itself).");
        }
        return null;
    }

    /** An actor's rights in a mind (null: in none): the mind's caps, and the writer's agent and drops it came through. */
    private Rights rights(String agent, Actor a, MindCap cap) {
        Rights r = rights(agent, ticket(a, agent), cap);
        if (a.via() == null && a.drop().isEmpty()) return r;
        Policy policy = policies.current();
        Set<String> drop = new HashSet<>(r.drop());
        drop.addAll(dropKeys(a.drop()));
        return new Rights(r.agent(), a.via() == null ? r.ceiling() : Role.min(r.ceiling(), policy.ceiling(a.via())),
                a.via() == null ? r.floor() : Role.min(r.floor(), policy.floor(a.via())), r.ticket(), drop, List.of(), r.mind());
    }

    /** A principal as the gate's ticket: who it is, never a capability (no id: it reaches no other call). */
    private static Tickets.Ticket ticket(Actor a, String agent) {
        return a.person() == null ? null : new Tickets.Ticket(null, a.person(), a.name(), agent, 0, 0, Identity.verified(a.person()), false);
    }

    /** A mind's rights on its own turns: its owner's. */
    Rights owned(String agent, MindCap cap) {
        return rights(agent, ticket(cap.owner(), agent), cap);
    }

    /** The rights of a mind's own turn, whoever's words its work holds; null: no live mind. */
    Rights own(Caller caller) {
        MindCap cap = caller.mind() == null ? null : minds.apply(caller.mind());
        return cap == null ? null : owned(caller.name(), cap);
    }

    /**
     * Whether {@code for} names the mind's own person although nothing they asked is in its work, in a call whose request
     * is not fixed yet: without it the call is the same, bound by the same people.
     */
    boolean ownFor(Caller caller, JsonObject params) {
        String given = given(params);
        MindCap cap = given == null || caller.mind() == null || caller.acts() != null ? null : minds.apply(caller.mind());
        if (cap == null || cap.owner().person() == null || !given.equalsIgnoreCase(cap.owner().name())) return false;
        try {
            request(caller.mind(), given);
            return false;
        } catch (RpcException nothingAsked) {
            return true;
        }
    }

    /**
     * Why a mind's call lacks a right, in order: whose words it serves, the one that started the work first, whom the mind
     * works for, and which of them lack it. {@code may}: whether one of them alone holds it.
     */
    String because(Caller caller, JsonObject params, Predicate<Rights> may) throws RpcException {
        MindCap cap = cap(caller.mind());
        List<Actor> acts = caller.acts() != null ? caller.acts() : request(caller.mind(), given(params));
        List<String> words = new ArrayList<>(), lack = new ArrayList<>();
        for (Actor a : acts) {
            Rights r = rights(caller.name(), a, cap);
            words.add(who(a) + " (" + r.effective().id() + ")");
            if (!may.test(r)) lack.add(who(a));
        }
        Actor owner = cap.owner();
        StringBuilder out = new StringBuilder(words.isEmpty() ? "this is the mind's own turn" : "this work serves the words of " + String.join(", then ", words));
        if (words.isEmpty() || owner.person() != null && !acts.contains(owner)) {
            Rights r = rights(caller.name(), owner, cap);
            String name = owner.person() == null ? "the game master itself" : owner.name();
            out.append(words.isEmpty() ? ", as " : "; the mind works for ").append(name).append(" (").append(r.effective().id()).append(")");
            if (!may.test(r)) lack.add(name);
        }
        if (lack.isEmpty()) return out.toString();
        return out.append("; ").append(String.join(" and ", lack)).append(lack.size() == 1 ? " lacks it" : " lack it").toString();
    }

    /** An actor in a sentence: a person, an agent that wrote without a person behind it, or an author the server does not know. */
    private static String who(Actor a) {
        return a.person() != null ? a.name() : a.via() != null ? "agent " + a.via() + " on its own" : "somebody unknown";
    }

    /** A live mind's caps, null for none; 403 for a mind that is not live. */
    private MindCap cap(String mind) throws RpcException {
        MindCap cap = mind == null ? null : minds.apply(mind);
        if (mind != null && cap == null) throw new RpcException(403, "mind", "Mind " + mind + " is closed: it acts no more");
        return cap;
    }

    /**
     * The rights of {@code agent} (the transport's: a mind's is the host agent) acting with {@code ticket}, in a mind (live
     * or about to open; null: in none) those of its opener: an opener agent other than the host is the subject (its
     * ceiling, floor and its own rows of the table), and its drops are gone.
     */
    private Rights rights(String agent, Tickets.Ticket ticket, MindCap cap) {
        Policy policy = policies.current();
        Role ceiling = policy.ceiling(agent), floor = policy.floor(agent);
        if (cap == null) return new Rights(agent, ceiling, floor, ticket);
        String subject = cap.capAgent() != null ? cap.capAgent() : agent;
        return new Rights(subject, Role.min(ceiling, policy.ceiling(subject)), Role.min(floor, policy.floor(subject)), ticket,
                dropKeys(cap.drop()), List.of(), cap.name());
    }

    /** The rights of whoever made a rule or a button, through {@code mind} if a mind made it; null once that mind closed. */
    Rights creator(String agent, UUID player, String mind) {
        Tickets.Ticket t = player == null ? null : new Tickets.Ticket("rule", player, null, agent, 0, 0, Identity.verified(player));
        try {
            return rights(agent, t, cap(mind));
        } catch (RpcException closed) {
            return null;
        }
    }

    /** What the opener took from a live mind, as the table's keys; nothing for no mind, or one that is closed (it acts no more). */
    Set<String> dropped(String mind) {
        MindCap cap = mind == null ? null : minds.apply(mind);
        return cap == null ? Set.of() : dropKeys(cap.drop());
    }

    /** The table's keys of a mind's drops: each node's key and each effect kind ({@code file:} entries are not the table's). */
    static Set<String> dropKeys(Collection<String> drop) {
        Set<String> out = new HashSet<>();
        for (String d : drop) {
            Node n = Node.byId(d);
            if (n != null) out.add(n.kind());
            else if (Kinds.DROPPABLE.contains(d)) out.add(d);
        }
        return out;
    }
}
