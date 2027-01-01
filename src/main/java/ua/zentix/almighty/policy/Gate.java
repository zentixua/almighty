package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.Kinds;
import ua.zentix.almighty.policy.rights.LiveTable;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.RightsView;
import ua.zentix.almighty.rules.RuleSpec;
import ua.zentix.almighty.scope.ScopePaths;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The gate: the check at the choke point that decides, for every call, which node it needs and
 * whether the rights it runs with hold that node. Rights come from who asked, never from a parameter:
 * <ul>
 * <li>no ticket ({@code for} absent): the agent's trust floor;</li>
 * <li>a ticket of a player's addressed message: that player's rights, capped by the agent's ceiling;</li>
 * <li>a mind's call: whoever asked for it ({@link Request}), as the mind registry recorded what reached the mind;
 * {@code for} picks one of those requests, never anybody else's.</li>
 * </ul>
 * A ticket therefore never raises anything above what the requester could do. Refusals are 403 {@code policy}
 * with the node and an {@code allowed} list. In-process calls ({@link Caller#INTERNAL}) are not gated.
 */
public final class Gate implements Dispatch.Check {
    // Every lookup the gate makes runs on bridge threads: bot names, ops and online players come from snapshots that
    // the server thread refreshes ({@link Nodes#refresh}), never from the server's own unsynchronized lists.
    /** Shows a waiting confirmation to the people who may decide (in game, on the server thread). */
    @FunctionalInterface
    public interface Prompter {
        void prompt(Confirmations.Pending p);
    }

    private final Policies policies;
    private final Authority authority;
    private final Predicate<String> isBot;
    private Confirmations confirmations;
    private Prompter prompter = p -> {};
    private final OwnerAsks asks = new OwnerAsks(this);

    public Gate(Policies policies, Tickets tickets, Predicate<String> isBot) {
        this.policies = policies;
        this.isBot = isBot;
        this.authority = new Authority(policies, tickets);
        // Methods only (no profile, no grants) until the server sets its own table.
        this.table = new LiveTable(policies::current, () -> null, List::of, Nodes.live());
    }

    /** Turn on human confirmation: irreversible requests wait for their requester, {@code ask_admin} kinds for an admin. */
    public void confirmations(Confirmations c, Prompter prompter) {
        this.confirmations = c;
        this.prompter = prompter;
    }

    /** Asking whoever can allow a refused call, and who-can-allow on every refusal. */
    public OwnerAsks asks() {
        return asks;
    }

    Prompter prompter() {
        return prompter;
    }

    public Confirmations confirmations() {
        return confirmations;
    }

    public Policies policies() {
        return policies;
    }

    private volatile LiveTable table;

    /**
     * The rights table the gate decides with (the server's: its profile and grants). The gate's own, until set,
     * reads the policy and the plugin alone.
     */
    public void table(LiveTable table) {
        this.table = table;
    }

    /** The table now. */
    public RightsTable table() {
        return table.table();
    }

    /** The time the table is evaluated at. */
    long now() {
        return table.now();
    }

    /** The table's subject for these rights: the requester's role under the ceiling, or the agent unasked at its floor. */
    public static RightsTable.Subject subject(Rights r) {
        // The others who bound the call too: every row is read for each of them.
        List<RightsTable.Subject> also = r.with.isEmpty() ? List.of()
                : r.with.stream().map(Gate::subject).toList();
        if (r.ticket == null) return new RightsTable.Subject(r.floor, null, true, r.agent, r.ceiling, 0, r.drop, also, r.mind);
        UUID p = r.ticket.player();
        return new RightsTable.Subject(Role.min(Nodes.role(p), r.ceiling), p, Identity.verified(p), r.agent,
                r.ceiling, 0, r.drop, also, r.mind);
    }

    /**
     * The content kinds these rights lift: a kind a row of the table grants the subject anywhere. Nothing by
     * default (no default row grants a content kind). What {@link ContentLimits#collect} found is refused unless held
     * ({@code Collected.within}); a command's effects meet the same rows in the allowance ({@code Effects.allowance}).
     */
    public Predicate<String> contentLifted(Rights r) {
        return contentLifted(subject(r));
    }

    /** As {@link #contentLifted(Rights)} for a subject built elsewhere (a rule's creator). */
    public Predicate<String> contentLifted(RightsTable.Subject s) {
        RightsTable t = table();
        long now = now();
        return kind -> t.allows(s, kind, null, now);
    }

    /**
     * The table's subject for an act an agent does with no call (a bot's world act, a rule's fire): the requester's role
     * under the agent's ceiling, else the agent unasked at its floor.
     */
    public RightsTable.Subject subject(String agent, UUID requester) {
        Policy pol = policies.current();
        Role ceiling = pol.ceiling(agent);
        Role role = requester == null ? pol.floor(agent) : Role.min(Nodes.role(requester), ceiling);
        return new RightsTable.Subject(role, requester, requester == null || Identity.verified(requester), agent, ceiling, 0);
    }

    /** Whether {@code player} may do {@code kind} by {@code agent} now: their role's and their own rows, the agent's ceiling. */
    public boolean allows(String agent, UUID player, String kind) {
        return table().allows(subject(agent, player), kind, null, now());
    }

    /** As {@link #subject(String, UUID)} for what a {@code mind}'s program does (null: no mind's); null once that mind closed. */
    public RightsTable.Subject subject(String agent, UUID requester, String mind) {
        if (mind == null) return subject(agent, requester);
        Rights r = authority.creator(agent, requester, mind);
        return r == null ? null : subject(r);
    }

    /**
     * Whether the agent's ceiling allows {@code node}, read from the compiled table (#590): the node's default, the
     * owner's grants to roles and the agent's own {@code grant}/{@code deny} rows, as a call is decided; never only the
     * node's default role. Decides whether an ask above the requester's rights can be offered at all.
     */
    boolean ceilingHolds(Rights r, Node node) {
        return table().holds(new RightsTable.Subject(r.ceiling, null, true, r.agent, r.ceiling, 0,
                Set.of(), List.of(), r.mind), node.kind(), null, now());
    }

    /**
     * The lowest role that holds {@code node} in the compiled table (#590): who could allow it. A player's role alone,
     * through no agent; the owner when no lower role does.
     */
    Role lowestHolding(Node node) {
        return lowestHolding(node.kind());
    }

    /** As {@link #lowestHolding(Node)} for a key of the table: an effect kind, a content kind. */
    public Role lowestHolding(String kind) {
        RightsTable t = table();
        long now = now();
        for (Role role : Role.values()) {
            if (role == Role.OWNER) break;
            if (t.allows(new RightsTable.Subject(role, null, true, null, Role.OWNER, 0), kind, null, now)) return role;
        }
        return Role.OWNER;
    }

    /** Whether these rights hold {@code node} (at {@code place}; null: anywhere the call has no box yet). */
    public boolean holds(Rights r, Node node, RightsTable.Place place) {
        return table().holds(subject(r), node.kind(), place, now());
    }

    /** {@link #holds(Rights, Node, RightsTable.Place)} anywhere, for many nodes of the same rights at one moment. */
    private Predicate<Node> held(Rights r) {
        var t = table();
        var s = subject(r);
        long now = now();
        return n -> t.holds(s, n.kind(), null, now);
    }

    /**
     * The owner's {@code [safety] confirm_first} for a method that is not a command ({@code build}, {@code give} …): the
     * requester confirms the exact call. Commands and functions are asked by their effect kinds where they are decided
     * ({@code EffectDecisions.decide}); nothing else asks the requester (a needless question is a bug).
     */
    private void ownersConfirm(Caller caller, String method, JsonObject params, Rights r, Node node, boolean decided) throws RpcException {
        if (decided || confirmations == null || r.ticket == null || method.equals("command") || method.equals("function")) return;
        if (!asks.confirmFirst().contains(method) || Nodes.role(r.ticket.player()) == Role.OWNER) return;
        Confirmations.Pending p = confirmations.ask(Confirmations.Kind.REQUESTER, caller, method, params,
                r.ticket.player(), node, r.ticket.player(), r.ticket.name());
        prompter.prompt(p);
        throw Confirmations.waiting(p, r.ticket.name());
    }

    /**
     * The rights a call runs with. {@code drop}: the table's keys a mind's opener took away, refused
     * whatever else allows them, for its own calls and those it makes for a person.
     */
    public record Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket, Set<String> drop, List<Rights> with,
                         String mind) {
        public Rights {
            drop = drop == null ? Set.of() : Set.copyOf(drop);
            with = with == null ? List.of() : List.copyOf(with);
        }

        public Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket) {
            this(agent, ceiling, floor, ticket, Set.of(), List.of(), null);
        }

        /** The same rights bounded by {@code others} too, and by nobody else. */
        Rights with(List<Rights> others) {
            return others.equals(with) ? this : new Rights(agent, ceiling, floor, ticket, drop, others, mind);
        }

        /**
         * The role this call acts with on the ladder (requester capped by the ceiling, or the floor); with others
         * ({@code with}: a turn carrying several people's words), the lowest of them all.
         */
        public Role effective() {
            Role r = ticket == null ? floor : Role.min(Nodes.role(ticket.player()), ceiling);
            for (Rights w : with) r = Role.min(r, w.effective());
            return r;
        }

        /**
         * Whether this call acts as the owner: the owner's own request through a GM whose ceiling is the owner (or an
         * agent whose floor is). The one meaning of "the owner's call" for the gate and the methods; who a player is,
         * whatever GM they ask through, is their own role ({@code Nodes.role}), used where no GM acts (deciding an ask,
         * the console's commands).
         */
        public boolean owner() {
            return effective() == Role.OWNER;
        }

        /** Every key taken from the mind this call comes through, and from those whose words it carries. */
        public Set<String> dropped() {
            if (with.isEmpty()) return drop;
            Set<String> all = new HashSet<>(drop);
            for (Rights w : with) all.addAll(w.dropped());
            return all;
        }

        /** Whether a kind of effect is among them: then nothing runs whose effects are not read first, whoever's request it is. */
        public boolean kept() {
            return dropped().stream().anyMatch(Kinds.DROPPABLE::contains);
        }
    }

    /**
     * Whose authority a mind's work carries: a person, or nobody ({@code person} null: the mind's opener agent
     * at its trust floor, for a mind no person's request opened). The registry records one on every delivery (a line's
     * speaker, a note's writer) and as each mind's owner (the person whose request opened it; a companion's, the person
     * it serves). Words carry their speaker; the model never names a stronger one.
     */
    public record Actor(UUID person, String name, String via, Set<String> drop) {
        public static final Actor FLOOR = new Actor(null, null);

        /**
         * {@code via}: the agent another writer acted through (a note from another agent or a mind with its own
         * opener agent), whose ceiling and floor bound this actor too; {@code drop}: what that writing mind dropped
         * (a note never carries more than its writer could do). Null and empty for a person's own words.
         */
        public Actor {
            drop = drop == null ? Set.of() : Set.copyOf(drop);
        }

        public Actor(UUID person, String name) {
            this(person, name, null, Set.of());
        }

        /**
         * One person is one actor whatever their name string (a display name, a confirmation's label): identity is
         * the UUID with what bounds it ({@code via}, {@code drop}); {@code name} is only a label.
         */
        @Override
        public boolean equals(Object o) {
            return o instanceof Actor a && Objects.equals(person, a.person) && Objects.equals(via, a.via)
                    && drop.equals(a.drop);
        }

        @Override
        public int hashCode() {
            return Objects.hash(person, via, drop);
        }

        /** This actor bounded by a writer's agent and drops as well. */
        public Actor through(String agent, Set<String> dropped) {
            Set<String> d = new HashSet<>(drop);
            if (dropped != null) d.addAll(dropped);
            return new Actor(person, name, via != null ? via : agent, d);
        }

        /** {@code Ann} for a person, {@code nobody} for the floor. */
        @Override
        public String toString() {
            return person == null ? "nobody" : name;
        }
    }

    /**
     * What a mind's rights inherit: its opener agent's ceiling and floor ({@code capAgent}, when an
     * agent other than the host opened it), minus what was dropped ({@code drop}: node ids, {@code file:<path>} entries
     * are the file tree's); {@code owner}: whom its own timer and rule turns act as; {@code name}: the mind, whose own
     * rows of the table ({@code [agents.<agent>.minds.<name>]}) decide its calls too (null: none). Null: the
     * mind is not live.
     */
    public record MindCap(String capAgent, Actor owner, Set<String> drop, String name) {
        public MindCap(String capAgent, Actor owner, Set<String> drop) {
            this(capAgent, owner, drop, null);
        }
    }

    /** The caps of a live mind by its name (null: not live). */
    public void minds(Function<String, MindCap> minds) {
        authority.minds(minds);
    }

    /** The requests a mind's current work holds, the one that started it first. */
    public void work(Function<String, List<Request>> work) {
        authority.work(work);
    }

    /** The rights {@code caller}'s call runs with, read now; 403 for a ticket, a name or a mind that gives none. */
    public Rights rights(Caller caller, JsonObject params) throws RpcException {
        return authority.rights(caller, params);
    }

    /** The caller with whose request it serves and whom it is recorded as ({@link Authority#designate}). */
    public Caller designate(Caller caller, JsonObject params) throws RpcException {
        return authority.designate(caller, params);
    }

    /** Whom a call of a mind that names nobody serves ({@link Authority#asking}). */
    public static List<Actor> asking(List<Request> work) {
        return Authority.asking(work);
    }

    Authority authority() {
        return authority;
    }

    /**
     * #618: the powers the GM host enforces (not bridge methods), in the order the host protocol lists them. A mind's
     * powers are those it holds on its own turns ({@link #powers}); {@link #LENT} are those a line's speaker is told they lack
     * ({@code lacks}), since a mind's box and web serve everyone it serves.
     */
    public static final List<Node> POWERS = List.of(Node.WORKSPACE, Node.WEB, Node.ENGINE);
    public static final List<Node> LENT = List.of(Node.WORKSPACE, Node.WEB);

    /**
     * The powers ({@link #POWERS} ids) a mind with these caps holds, computed like every right of the mind: its owner's
     * rights (what its own turns act as) under its opener's ceiling, minus its drops. {@code agent}: the transport's,
     * the host agent.
     */
    public List<String> powers(String agent, MindCap cap) {
        Rights r = authority.owned(agent, cap);
        List<String> out = new ArrayList<>();
        Predicate<Node> held = held(r);
        for (Node n : POWERS) if (held.test(n)) out.add(n.id());
        return out;
    }

    /**
     * What a mind with these caps does on its own (a turn its own timer, job or rule woke acts as its owner): whom
     * and with what role, and the rights-table nodes it lacks then, with who can allow the first of them. The opener
     * reads it in {@code mind.open}'s result ({@code own_turns}) before relying on a right the brief needs. A person's line still caps the turn it wakes at that person.
     */
    public JsonObject ownTurns(String agent, MindCap cap) {
        Rights r = authority.owned(agent, cap);
        JsonObject o = new JsonObject();
        o.addProperty("as", as(r));
        JsonArray lacks = new JsonArray();
        JsonArray dropped = new JsonArray();
        Node first = null;
        Predicate<Node> held = held(r);
        for (Node n : Node.values()) {
            // Held nowhere: a row that allows it only inside a zone still lists it (the zone decides at the call).
            if (n.playerOnly() || held.test(n)) continue;
            lacks.add(n.id());
            if (r.drop().contains(n.kind())) dropped.add(n.id());
            else if (first == null) first = n;
        }
        o.add("lacks", lacks);
        // Dropped ones nobody gives back while it lives (Gate.DROPPED); for the rest, who can allow the first of them.
        if (!dropped.isEmpty()) o.add("dropped", dropped);
        String who = first == null ? null : asks.canAllow(r, first);
        if (who != null) {
            JsonObject w = new JsonObject();
            w.addProperty("node", first.id());
            w.addProperty("who", who);
            o.add("who_can_allow", w);
        }
        return o;
    }

    /**
     * Who can give a mind with these caps {@code power} ({@link #POWERS} id), as the sentence a refusal of it ends with:
     * the host tells the mind, so it can answer a person who asks for what the power would do (#618, principle 4).
     */
    public String canAllow(String agent, MindCap cap, String power) {
        Node n = Node.byId(power);
        if (n == null) return null;
        Rights r = authority.owned(agent, cap);
        // A drop is structural, as a call on it is refused (check): no grant reaches it while this mind lives.
        if (r.drop().contains(n.kind())) return DROPPED;
        return asks.canAllow(r, n);
    }

    /** {@link #canAllow(String, MindCap, String)} for a power the mind's opener dropped (the refusal's own words). */
    public static final String DROPPED = "Its opener dropped it: nobody can give it back to this mind (its opener may open another mind without the drop).";

    /** As {@link #canAllow(String, MindCap, String)} for a person's own rights through {@code agent} ({@code lacks}). */
    public String canAllowPerson(String agent, UUID person, String power) {
        Node n = Node.byId(power);
        Rights r = n == null ? null : authority.creator(agent, person, null);
        return r == null ? null : asks.canAllow(r, n);
    }

    /** Whether a person holds {@code power} themself, as their own request through {@code agent} would ({@code lacks}). */
    public boolean personHolds(String agent, UUID person, String power) {
        Node n = Node.byId(power);
        return n != null && holds(agent, person, n);
    }

    /**
     * One request a mind's current work holds: whose authority its delivery carries ({@code by}: all of them bound it;
     * the opener's own turn: its owner), and how it came: a person's line, a note somebody wrote for it now, or the note of
     * a rule, its maker's standing order, which nobody asks for at the moment.
     */
    public record Request(Kind kind, List<Actor> by) {
        public enum Kind { LINE, NOTE, RULE }
    }

    /** {@code Ann (member)} or {@code nobody (agent gm at its floor: guest)}: whom a call acts as, for results and refusals. */
    public static String as(Rights r) {
        StringBuilder out = new StringBuilder(alone(r));
        // Several people bound it: the call holds only what every one of them may.
        for (Rights w : r.with()) out.append(" with ").append(alone(w));
        return out.toString();
    }

    private static String alone(Rights r) {
        return r.ticket() == null ? "nobody (agent " + r.agent() + " at its floor: " + r.floor().id() + ")"
                : r.ticket().name() + " (" + Role.min(Nodes.role(r.ticket().player()), r.ceiling()).id() + ")";
    }

    /** {@link #as(Rights)} for a call, or null for one no rights apply to (in-process). */
    public String as(Caller caller, JsonObject params) {
        if (caller.agent() == null) return null;
        try {
            return as(rights(caller, params));
        } catch (RpcException e) {
            return null;
        }
    }

    @Override
    public void check(Caller caller, String method, JsonObject params) throws RpcException {
        if (caller.agent() == null) return;
        // Only the gate sets this marker: whatever the agent sent under the name is dropped.
        params.remove(ZONE_ONLY);
        params.remove(ZONE_GRANT);
        Node node = Methods.node(method, params, isBot);
        if (node == null) throw RpcException.hard("No permission node for " + method + ": refused by default");
        Rights r = rights(caller, params);
        if (method.equals("say") && MethodNodes.replyToRequester(params, r.ticket)) node = Node.SPEAK_REPLY;
        node = MethodNodes.selfScoped(method, params, r.ticket, node);
        // Waking oneself needs less than any other rule, never more: whoever may make rules needs no second right for it.
        if (method.equals("rule.add") && node == Node.RULES && caller.mind() != null && RuleSpec.timer(params, caller.mind()) && !holds(r, node, null)) node = Node.RULES_TIMER;
        boolean decided = Confirmations.running() != null;
        standsForAnother(caller, method, params, r);
        if (method.equals("bot.act") && !r.owner()) noForgery(params);
        if (holds(r, node, null)) {
            ownersConfirm(caller, method, params, r, node, decided);
            return;
        }
        // Nobody asked for it, so there is nobody to confirm it.
        if (mindsOwn(caller, method, params, node)) return;
        RightsTable t = table();
        if (ZONED.contains(method) && !r.drop().contains(node.kind())) {
            // Refused everywhere, but a grant inside a zone (a plugin's almighty:zone grant to the requester, or the
            // owner's agent_may for the agent unasked): the method checks its exact box against the table (zone()),
            // where a deny zone meeting that box still refuses.
            String k = node.kind();
            RightsTable.Subject s = subject(r);
            long now = now();
            for (Policy.Zone z : t.zones()) {
                if (!t.grantedIn(s, k, z, now)) continue;
                if (r.ticket != null) ownersConfirm(caller, method, params, r, node, decided);
                params.addProperty(r.ticket != null ? ZONE_GRANT : ZONE_ONLY, true);
                return;
            }
        }
        throw refused(caller, method, params, r, node, decided);
    }

    /** Whether a call makes what goes on by the person and the mind that made it, without whoever's words it was made on. Data alone leaves a client's program its maker's. */
    private static boolean goesOn(String method, JsonObject params) {
        return switch (method) {
            case "rule.add", "rule.set", "bot.act", "bot.spawn", "client.run" -> true;
            case "client" -> params.has("code") || params.has("players");
            default -> false;
        };
    }

    /**
     * Work that goes on after the call (a rule, a bot's program, a button) goes by the drops of the mind that made it. Words of
     * another mind kept from a kind of effect this one may do (a note) would shed that there: no such work is made on them. Nor on words that
     * came through an agent that may less than this mind: a rule, a program on a client and a bot's go by the person and the mind alone. (A mind
     * opened on them keeps that bound, {@code mind.open}, and may make such work; a button carries whose words it is from.)
     */
    private void standsForAnother(Caller caller, String method, JsonObject params, Rights r) throws RpcException {
        if (caller.mind() != null && goesOn(method, params) && caller.acts() != null && caller.acts().stream().anyMatch(a -> a.via() != null)) {
            List<Actor> plain = caller.acts().stream().map(a -> new Actor(a.person(), a.name(), null, a.drop())).toList();
            if (r.effective().compareTo(rights(caller.withActs(plain, caller.requester()), params).effective()) < 0) {
                throw new RpcException(403, "policy", "Not allowed: this work is on words that came through an agent that may less than this mind, and a rule, a bot's program or a program on a client would go on without that bound: open a mind for it, which keeps it, or the person asks themself");
            }
        }
        if (caller.mind() == null || !(Set.of("rule.add", "rule.set", "bot.act", "bot.spawn").contains(method) || method.equals("say") && params.toString().contains("\"buttons\""))) return;
        Set<String> own = authority.dropped(caller.mind());
        for (String k : r.dropped()) {
            if (Kinds.DROPPABLE.contains(k) && !own.contains(k)) {
                throw new RpcException(403, "policy", "Not allowed: this work is on the words of a mind kept from " + k + ", and a rule, a button or a bot's program would go on without that bound. " + DROPPED);
            }
        }
    }

    /**
     * What belongs to the mind itself is nothing the words that woke it ask for, so they do not bind it: ending its own work
     * (the method asks whose it is, {@link #requireEnds}) and a look at the player it works for, with the rights of its
     * own turn (what its opener dropped stays dropped). Everything else a mind does, on others or on the world, is bound.
     */
    private boolean mindsOwn(Caller caller, String method, JsonObject params, Node node) throws RpcException {
        if (caller.mind() == null) return false;
        if (Methods.is(method, Methods.Trait.ENDS)) return true;
        Rights own = node == Node.OBSERVE_PLAYERS ? authority.own(caller) : null;
        return own != null && MethodNodes.selfScoped(method, params, own.ticket(), node) == Node.OBSERVE_SELF && holds(own, Node.OBSERVE_SELF, null);
    }

    /**
     * Refuse a mind's {@link Methods.Trait#ENDS} call unless what it ends is in the mind's own tree ({@code scope}: whose it
     * joined, null: nobody's) or the call holds the method's node, exactly as the gate refuses any other call without it.
     */
    public void requireEnds(Caller caller, String method, JsonObject params, String scope) throws RpcException {
        if (caller.mind() == null || ScopePaths.ofMind(scope, caller.mind())) return;
        Node node = Methods.node(method, params, isBot);
        Rights r = rights(caller, params);
        if (!holds(r, node, null)) throw refused(caller, method, params, r, node, Confirmations.running() != null);
    }

    /** Whether {@code for} only names the mind's own person in a call about the mind's own ({@link Methods#mindsOwn}): the call runs without it. */
    public boolean ownFor(Caller caller, String method, JsonObject params) {
        return Methods.mindsOwn(method, params) && authority.ownFor(caller, params);
    }

    /** The refusal of a call that lacks {@code node}, asking whoever may allow it where the owner set that up. */
    private RpcException refused(Caller caller, String method, JsonObject params, Rights r, Node node, boolean decided) throws RpcException {
        if (r.drop().contains(node.kind())) {
            // Structural (a kept secret): no ask, no grant reaches it while this mind lives.
            throw new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + node.description() + "). " + DROPPED)
                    .detail("node", node.key());
        }
        // Above the requester's rights, or unasked above the agent's floor (the agent's own elevation):
        // only kinds the owner listed in ask_admin may go to an admin; the rest is refused. The agent's own asks are
        // limited as a player's are (one per 10 minutes each, the hourly total shared).
        if (!decided && confirmations != null && ceilingHolds(r, node)) {
            Set<String> ask = asks.askAdmin();
            // A command or function is asked by its effect kinds where it is decided (EffectDecisions.decide); a method by its name.
            if (!method.equals("command") && !method.equals("function") && ask.contains(method)) {
                asks.askAdmins(caller, method, params, r, node, null);
            }
        }
        String as = caller.mind() != null && Confirmations.running() == null ? authority.because(caller, params, one -> holds(one, node, null))
                : caller.mind() != null ? "this call acts as " + as(r)
                : r.ticket == null ? "unasked, agent " + r.agent + " acts as " + r.floor.id() + " (trust floor)"
                : "this request runs with " + r.ticket.name() + "'s rights";
        if (r.ticket != null && !ceilingHolds(r, node)) as = "agent " + r.agent + "'s ceiling is " + r.ceiling.id();
        // A script is code whatever it calls, so a mind woken by somebody else's words has the tools for its own work.
        if (caller.mind() != null && method.equals("script")) {
            as += ". Your own work needs no script: job, rule, bot, area and scope look at it and end it, whoever's words these are";
        }
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + node.description() + "); " + as);
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        asks.notYours(e, r, node);
        // A command refused here by its node is not read yet (the bridge thread, no parse): its question counts the commands.
        if (!decided) asks.ownerAsk(caller, method, params, r, node, e);
        return e;
    }

    /**
     * A bot's chat and sign lines are not commands but text others read, so the letters check reads them whole here (a sign
     * line is a label, never running text). A command's forged "[Almighty] … [Allow]" is read on its parse where it is
     * decided ({@code EffectDecisions.decide}), a bot's own slash command when its step runs ({@code EffectDecisions.botCommand}).
     */
    private static void noForgery(JsonObject params) throws RpcException {
        for (JsonObject act : ua.zentix.almighty.flow.Flow.objects(params.get("actions"))) {
            List<String> texts = new ArrayList<>();
            if (act.get("chat") instanceof JsonPrimitive chat) texts.add(chat.getAsString());
            if (act.has("sign")) {
                texts.addAll(JsonFields.strings(act.get("lines")));
                texts.addAll(JsonFields.strings(act.get("text")));
            }
            for (String t : texts) {
                String why = Forgery.text(t, true);
                if (why != null) throw new RpcException(403, "policy", why);
            }
        }
    }

    /** Set by the gate on a call it let through only for an {@code agent_may} zone; the method then checks the box. */
    public static final String ZONE_ONLY = "\u0000zone_only";
    /** Set by the gate when only a zone-scoped grant of the requester's allows the call (dropped from incoming parameters). */
    public static final String ZONE_GRANT = "\u0000zone_grant";
    /** Methods whose box is known to the method (and checked there): the only ones an agent_may zone can allow. */
    static final Set<String> ZONED = Set.of("build", "area.prepare", "bot.spawn");

    /**
     * Zones, checked by the method once it knows the call's box ({@code lo}..{@code hi} in {@code dim}):
     * below owner, a zone that meets the box and denies the node refuses it; a call the gate let through only for an
     * {@code agent_may} zone must lie wholly inside such a zone.
     */
    public void zone(Caller caller, JsonObject params, Node node, String dim, int[] lo, int[] hi) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (r.owner()) return;
        RightsTable t = table();
        // The table at the call's box: a zone's deny refuses whatever else allows; a call the gate let through
        // only for a zone must be allowed here, wholly inside one.
        var s = subject(r);
        String k = node.kind();
        var place = new RightsTable.Place(dim, lo, hi);
        long now = now();
        String deny = zoneRefusal(t.refusedHere(s, k, place, now), node);
        if (deny != null) throw new RpcException(403, "policy", deny);
        if (!params.has(ZONE_ONLY) && !params.has(ZONE_GRANT) || t.holds(s, k, place, now)) return;
        if (params.has(ZONE_ONLY) || r.ticket() == null) {
            throw new RpcException(403, "policy", "Not allowed: " + node.key() + " outside the zones where the agent may (agent_may)");
        }
        throw new RpcException(403, "policy", "Not allowed: " + r.ticket().name() + " may " + node.description()
                + " only inside the zones granted to them (almighty:zone)");
    }

    /** Why a zone denies {@code node} over this box for these rights; null if none does (or for the owner). */
    public String zoneDenies(Role effective, String agent, Node node, String dim, int[] lo, int[] hi) {
        return zoneDenies(effective, agent, null, node, dim, lo, hi);
    }

    /** As above for what one {@code mind} of the agent made: its own {@code deny_in} rows hold too. */
    public String zoneDenies(Role effective, String agent, String mind, Node node, String dim, int[] lo, int[] hi) {
        if (effective == Role.OWNER) return null;
        // The agent too: its own deny_in rows hold for its rules and bots.
        var s = new RightsTable.Subject(effective, null, true, agent, Role.OWNER, 0, Set.of(), List.of(), mind);
        return zoneRefusal(table().refusedHere(s, node.kind(),
                new RightsTable.Place(dim, lo, hi), now()), node);
    }

    /** A zone row's refusal in words, or null when {@code row} is none. */
    private static String zoneRefusal(RightsTable.Row row, Node node) {
        if (row == null) return null;
        String name = row.where() instanceof RightsTable.Meets m ? m.z().name() : row.source();
        return "Zone " + name + " denies " + node.key() + " here";
    }

    /** A rule creator's role now: the agent's floor unasked, else the player's role under the ceiling. */
    public Role role(String agent, UUID player) {
        Policy p = policies.current();
        return player == null ? p.floor(agent) : Role.min(Nodes.role(player), p.ceiling(agent));
    }

    /** As {@link #role(String, UUID)}, for a creator that is a mind (its opener's rights, capped): GUEST once it closed. */
    public Role role(String agent, UUID player, String mind) {
        if (mind == null) return role(agent, player);
        Rights r = authority.creator(agent, player, mind);
        return r == null ? Role.GUEST : r.effective();
    }

    /** Whether a rule creator holds {@code node} now (the same answer a call with their ticket would get). */
    public boolean holds(String agent, UUID player, Node node) {
        return holds(agent, player, node, null);
    }

    /**
     * As {@link #holds(String, UUID, Node)} for what a mind made (a rule, a button): the mind's rights now, its drops
     * included; nothing once the mind closed.
     */
    public boolean holds(String agent, UUID player, Node node, String mind) {
        return holds(agent, player, node, mind, null);
    }

    /** As {@link #holds(String, UUID, Node, String)} at {@code place} (a zone's grant or deny decides there). */
    public boolean holds(String agent, UUID player, Node node, String mind, RightsTable.Place place) {
        Rights r = authority.creator(agent, player, mind);
        return r != null && holds(r, node, place);
    }

    /** The node a call needs (for methods that check zones themselves). */
    public Node nodeOf(String method, JsonObject params) throws RpcException {
        return Methods.node(method, params, isBot);
    }

    /** Whether the call's rights hold {@code node}, for a read that leaves out what it may not see; a call no rights are found for holds nothing. */
    public boolean holds(Caller caller, JsonObject params, Node node) {
        if (caller.agent() == null) return true;
        try {
            return holds(rights(caller, params), node, null);
        } catch (RpcException e) {
            return false;
        }
    }

    /** Refuse unless the call's rights hold {@code node} (checks made inside a method, e.g. another agent's job). */
    public void require(Caller caller, JsonObject params, Node node, String why) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (holds(r, node, null)) return;
        if (r.dropped().contains(node.kind())) {
            throw new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + why + "). " + DROPPED).detail("node", node.key());
        }
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + why + ")"
                + (caller.mind() == null || Confirmations.running() != null ? "" : "; " + authority.because(caller, params, one -> holds(one, node, null))));
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        asks.notYours(e, r, node);
        throw e;
    }

    /**
     * Whether what an agent's work read is this caller's to be told: only the same mind's (another of the same opener may have had the
     * right taken from it), or without a mind the same agent's for the same requester.
     */
    public static boolean answers(String agent, UUID requester, String mind, String workAgent, UUID workRequester, String workScope) {
        return agent.equals(workAgent) && Objects.equals(ScopePaths.mind(workScope), mind) && (mind != null || Objects.equals(requester, workRequester));
    }

    /**
     * Whether what an agent made (a job, a change, a bot) is the caller's own: the same agent and the same requester (or
     * none), or the calling mind's own whoever it was made for (B1: a mind's call is bound to its person by default).
     */
    public static boolean own(Caller caller, String agent, UUID requester, String scope) {
        return caller.name().equals(agent) && (Objects.equals(requester, caller.requester())
                || ScopePaths.ofMind(scope, caller.mind()));
    }

    /** Refuse unless {@code what} is the caller's {@link #own}: anyone else's needs {@code undo.any}. */
    public void requireOwn(Caller caller, JsonObject params, String agent, UUID requester, String scope, String what) throws RpcException {
        if (!own(caller, agent, requester, scope)) require(caller, params, Node.UNDO_ANY, what + " was made for someone else");
    }

    /**
     * The people a call carries whose own rights do not hold {@code node}, for a method that lets one see what is theirs
     * ({@code history}); empty: every one of them holds it. Null among them: nobody asked (the agent at its floor), or
     * someone this server cannot verify, so that a taken name reads nothing of the real player's.
     */
    public List<UUID> lacking(Caller caller, JsonObject params, Node node) throws RpcException {
        List<UUID> out = new ArrayList<>();
        if (caller.agent() == null) return out;
        Rights r = rights(caller, params);
        List<Rights> all = new ArrayList<>(r.with());
        all.add(r.with(List.of()));
        for (Rights one : all) {
            if (holds(one, node, null)) continue;
            UUID p = one.ticket() == null ? null : one.ticket().player();
            out.add(p != null && Identity.verified(p) ? p : null);
        }
        return out;
    }

    /**
     * How many live minds these rights may have opened: the {@code minds.open} row of the table for the
     * subject (the requester under the ceiling, else the floor unasked); unbounded when no row says.
     */
    public long mindsOpen(Rights r) {
        var limits = table().limits(subject(r), now());
        var row = limits.get(RightsCompiler.MINDS_OPEN);
        return row == null ? Long.MAX_VALUE : row.n();
    }

    /** The nodes these rights hold: the refusal's hint and {@code status} rights. */
    public JsonArray allowed(Rights r) {
        JsonArray out = new JsonArray();
        Predicate<Node> held = held(r);
        for (Node n : Node.values()) if (!n.playerOnly() && held.test(n)) out.add(n.key());
        return out;
    }

    /**
     * The second decision point: a GM-driven actor's world event (a bot's break, place, use, attack),
     * decided with the driving subject's rights: the program's requester capped by the agent's ceiling, else the agent
     * unasked at its floor. Null when allowed; else why. {@code kind} null: only the place's zones deny (a use).
     */
    public String actorRefusal(String agent, UUID requester, String kind, Node node, String dim, int[] pos) {
        return actorRefusal(agent, requester, null, kind, node, dim, pos);
    }

    /**
     * As {@link #actorRefusal(String, UUID, String, Node, String, int[])} for what a {@code mind}'s program does (null: no mind's):
     * its own rows bind it here as they do its calls. What its opener dropped is asked by {@link #dropped}, for the acts it is about.
     */
    public String actorRefusal(String agent, UUID requester, String mind, String kind, Node node, String dim, int[] pos) {
        var s = subject(agent, requester, mind);
        if (s == null) return "not allowed: mind " + mind + " is closed";
        Role role = s.role();
        if (role == Role.OWNER) return null;
        var place = new RightsTable.Place(dim, pos, pos);
        RightsTable t = table();
        long now = now();
        if (kind != null && !t.allows(s, kind, place, now)) {
            return "not allowed: " + Effect.words(kind) + " (" + kind + ") for " + (requester == null ? "agent " + agent : role.id());
        }
        if (node != null) {
            String deny = zoneRefusal(t.refusedHere(s, node.kind(), place, now), node);
            if (deny != null) return deny;
        }
        return null;
    }

    /** Why {@code mind} may not do in the world what {@code node} is about: its opener dropped it. Null: not dropped, or no mind's. */
    public String dropped(String agent, UUID requester, String mind, Node node) {
        var s = subject(agent, requester, mind);
        return s == null || !s.drop().contains(node.kind()) ? null
                : "not allowed: " + node.key() + " (" + node.description() + "): the opener of mind " + mind + " dropped it. " + DROPPED;
    }

    /**
     * Principle 5 at the bot's decision point: what undo cannot bring back, done to another player, is the owner's to
     * decide first unless the profile lifts that row ({@code owner_decides_unrestorable}). Null for the owner's own
     * request (the requester's own role, whatever the agent's ceiling caps it to, as in {@code EffectDecisions.decide}) and
     * where the row does not ask; else why the act is refused.
     */
    public String unrestorableRefusal(String agent, UUID requester, String kind) {
        if (requester != null && Nodes.role(requester) == Role.OWNER) return null;
        var s = subject(agent, requester);
        if (s.role() == Role.OWNER) return null;
        if (!table().asks(s, Effect.UNRESTORABLE, RightsTable.Ask.ON_ALLOW, null, now())
                .contains("owner")) return null;
        return Effect.words(kind) + " (" + kind + ") cannot be undone, so an owner decides first: ask an owner to"
                + " do it, or to lift the row (owner_decides_unrestorable)";
    }

    /** What the opener of the live mind {@code mind} took from it: node keys and effect kinds, refused to it whoever it works for. */
    public Set<String> dropped(String mind) {
        return authority.dropped(mind);
    }

    /** What concerns {@code player}: kinds others may use on them and grants lifted for them, with sources. */
    public List<String[]> concerning(UUID player) {
        Policy pol = policies.current();
        String agent = GmConfig.FEED_DEFAULT_AGENT.get();
        Role ceiling = pol.ceiling(agent);
        var s = new RightsTable.Subject(Role.min(Nodes.role(player), ceiling), player, Identity.verified(player), agent, ceiling, 0);
        List<String[]> out = new ArrayList<>(RightsView.concerning(table(), s, now()));
        // A permission plugin's per-player values are not rows; what it gives the players online is read here.
        out.addAll(Nodes.pluginLifts(player));
        return out;
    }

    /**
     * What a joining player is told was lifted: each {kind, who, source} of {@link
     * RightsView#toldAtJoin}, and what a permission plugin gives the players online
     * that concerns others ({@link Nodes#pluginLifts}); empty when every default holds. Server thread.
     */
    public List<String[]> liftedForJoin(UUID player) {
        return RightsView.toldAtJoin(concerning(player));
    }

    /** The rows that apply to {@code s}, in words ({@code /almighty rights}, the same view as status's rows). */
    public List<String> rightsLines(RightsTable.Subject s, String kind) {
        return RightsView.lines(table(), s, kind, now());
    }

    /** {@code status} rights: the agent's floor and ceiling, and what a ticket (if given) allows. */
    public JsonObject describe(Caller caller, JsonObject params) throws RpcException {
        Rights r = rights(caller, params);
        JsonObject out = new JsonObject();
        out.addProperty("agent", r.agent);
        out.addProperty("preset", policies.current().preset().id());
        out.addProperty("ceiling", r.ceiling.id());
        out.addProperty("floor", r.floor.id());
        if (r.ticket != null) out.addProperty("for", r.ticket.name());
        if (caller.mind() != null) {
            out.addProperty("mind", caller.mind());
            out.addProperty("as", as(r));
        }
        if (!r.drop.isEmpty()) {
            JsonArray d = new JsonArray();
            r.drop.stream().sorted().forEach(k -> d.add(Node.byKind(k) instanceof Node n ? n.key() : k));
            out.add("dropped", d);
        }
        out.add("allowed", allowed(r));
        // The rows behind the answer, from the same view as /almighty rights, when asked (status {rows: true}).
        if (params != null && params.get("rows") instanceof JsonPrimitive p && p.isBoolean() && p.getAsBoolean()) {
            out.add("rows", RightsView.json(table(), subject(r), new Args(params).string("kind", null), now()));
        }
        return out;
    }
}
