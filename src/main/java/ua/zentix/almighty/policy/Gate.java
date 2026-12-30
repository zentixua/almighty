package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The gate (plan 4.2–4.3): the check at the choke point that decides, for every call, which node it needs and
 * whether the rights it runs with hold that node. Rights come from who asked, never from a parameter:
 * <ul>
 * <li>no ticket ({@code for} absent): the agent's trust floor;</li>
 * <li>a ticket of a player's addressed message: that player's rights, capped by the agent's ceiling;</li>
 * <li>a mind's call: whoever asked for it ({@link Request}, P1), as the mind registry recorded what reached the mind;
 * {@code for} picks one of those requests, never anybody else's.</li>
 * </ul>
 * A ticket therefore never raises anything above what the requester could do. Refusals are 403 {@code policy}
 * with the node and an {@code allowed} list. In-process calls ({@link Caller#INTERNAL}) are not gated.
 */
public final class Gate implements Dispatch.Check {
    // Every lookup the gate makes runs on bridge threads: bot names, ops and online players come from snapshots that
    // the server thread refreshes ({@link Nodes#refresh}), never from the server's own unsynchronized lists.
    /** Whether a player (UUID; online or not) holds a node: the permission API, or the role ladder without a plugin. */
    @FunctionalInterface
    public interface Holder {
        boolean holds(UUID player, Node node);
    }

    /** Shows a waiting confirmation to the people who may decide (in game, on the server thread). */
    @FunctionalInterface
    public interface Prompter {
        void prompt(Confirmations.Pending p);
    }

    private final Policies policies;
    private final Tickets tickets;
    private final Predicate<String> isBot;
    private Confirmations confirmations;
    private Prompter prompter = p -> {};
    private final OwnerAsks asks = new OwnerAsks(this);

    public Gate(Policies policies, Tickets tickets, Holder holder, Predicate<String> isBot) {
        this.policies = policies;
        this.tickets = tickets;
        this.isBot = isBot;
        // Methods only (no profile, no grants) until the server sets its own table; the holder is the per-player source.
        this.table = new ua.zentix.almighty.policy.rights.LiveTable(policies::current, () -> null, java.util.List::of, Nodes.live(holder::holds));
    }

    /** Turn on human confirmation (step 6): irreversible requests wait for their requester, {@code ask_admin} kinds for an admin. */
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

    private volatile ua.zentix.almighty.policy.rights.LiveTable table;

    /**
     * The rights table the gate decides with (E2.2; the server's: its profile and grants). The gate's own, until set,
     * reads the policy and the holder alone.
     */
    public void table(ua.zentix.almighty.policy.rights.LiveTable table) {
        this.table = table;
    }

    /** The table now. */
    public ua.zentix.almighty.policy.rights.RightsTable table() {
        return table.table();
    }

    /** The time the table is evaluated at. */
    private long now() {
        return table.now();
    }

    /** The table's subject for these rights: the requester's role under the ceiling, or the agent unasked at its floor. */
    public static ua.zentix.almighty.policy.rights.RightsTable.Subject subject(Rights r) {
        // The others who bound the call too (P1): every row is read for each of them.
        java.util.List<ua.zentix.almighty.policy.rights.RightsTable.Subject> also = r.with.isEmpty() ? java.util.List.of()
                : r.with.stream().map(Gate::subject).toList();
        if (r.ticket == null) return new ua.zentix.almighty.policy.rights.RightsTable.Subject(r.floor, null, true, r.agent, r.ceiling, 0, r.drop, also, r.mind);
        UUID p = r.ticket.player();
        return new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.min(Nodes.role(p), r.ceiling), p, Identity.verified(p), r.agent,
                r.ceiling, 0, r.drop, also, r.mind);
    }

    /**
     * The content kinds these rights lift (E2.6): a kind a row of the table grants the subject anywhere. Nothing by
     * default (no default row grants a content kind). What {@link ContentLimits#collect} found is refused unless held
     * ({@code Collected.within}); a command's effects meet the same rows in the allowance ({@code Effects.allowance}).
     */
    public java.util.function.Predicate<String> contentLifted(Rights r) {
        return contentLifted(subject(r));
    }

    /** As {@link #contentLifted(Rights)} for a subject built elsewhere (a rule's creator). */
    public java.util.function.Predicate<String> contentLifted(ua.zentix.almighty.policy.rights.RightsTable.Subject s) {
        ua.zentix.almighty.policy.rights.RightsTable t = table();
        long now = now();
        return kind -> t.evaluate(s, Set.of(kind), null, now).allowed();
    }

    /**
     * The table's subject for an act an agent does with no call (a bot's world act, a rule's fire): the requester's role
     * under the agent's ceiling, else the agent unasked at its floor.
     */
    public ua.zentix.almighty.policy.rights.RightsTable.Subject subject(String agent, UUID requester) {
        Policy pol = policies.current();
        Role ceiling = pol.ceiling(agent);
        Role role = requester == null ? pol.floor(agent) : Role.min(Nodes.role(requester), ceiling);
        return new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester, requester == null || Identity.verified(requester), agent, ceiling, 0);
    }

    /**
     * Whether the agent's ceiling allows {@code node}, read from the compiled table (#590): the node's default, the
     * owner's grants to roles and the agent's own {@code grant}/{@code deny} rows, as a call is decided; never only the
     * node's default role. Decides whether an ask above the requester's rights can be offered at all.
     */
    boolean ceilingHolds(Rights r, Node node) {
        return table().evaluate(new ua.zentix.almighty.policy.rights.RightsTable.Subject(r.ceiling, null, true, r.agent, r.ceiling, 0,
                        Set.of(), java.util.List.of(), r.mind), Set.of(ua.zentix.almighty.policy.rights.RightsCompiler.node(node)), null, now()).allowed();
    }

    /**
     * The lowest role that holds {@code node} in the compiled table (#590): who could allow it. A player's role alone,
     * through no agent; the owner when no lower role does.
     */
    Role lowestHolding(Node node) {
        return lowestHolding(ua.zentix.almighty.policy.rights.RightsCompiler.node(node));
    }

    /** As {@link #lowestHolding(Node)} for a key of the table: an effect kind, a content kind. */
    public Role lowestHolding(String kind) {
        ua.zentix.almighty.policy.rights.RightsTable t = table();
        long now = now();
        Set<String> k = Set.of(kind);
        for (Role role : Role.values()) {
            if (role == Role.OWNER) break;
            if (t.evaluate(new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, null, true, null, Role.OWNER, 0), k, null, now).allowed()) return role;
        }
        return Role.OWNER;
    }

    /** Whether these rights hold {@code node} (at {@code place}; null: anywhere the call has no box yet). */
    public boolean holds(Rights r, Node node, ua.zentix.almighty.policy.rights.RightsTable.Place place) {
        return table().evaluate(subject(r), Set.of(ua.zentix.almighty.policy.rights.RightsCompiler.node(node)), place, now()).allowed();
    }

    private ua.zentix.almighty.policy.rights.Usage usage;

    /** What subjects used of the table's rate rows, which the gate charges (set by the server; none in unit tests). */
    public void usage(ua.zentix.almighty.policy.rights.Usage usage) {
        this.usage = usage;
    }

    /**
     * Charge what a call below owner takes (feedback F2: on every path, the methods {@code give} and {@code build},
     * commands, function lines and rules' commands) to the requester's hourly quotas, or, unasked, to the agent's
     * (dropping the ticket must not lift a quota). A permission handler's {@code almighty.quota.<counter>} sets a
     * verified player's own limit. All or nothing; 429 {@code quota} when one counter would run over.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a) throws RpcException {
        charge(agent, requester, a, 0, 0);
    }

    /**
     * As {@link #charge(String, UUID, ContentLimits.Amounts)}, and the profile's owner limits (F9): {@code explosives}
     * ({@code explosions} of the call), {@code explosive_size} ({@code size}, a mod strike's yield), {@code blocks} and
     * {@code summons}, each summed per player over a sliding 10 minutes, all or nothing with the hourly quotas. Over a
     * limit: 429 {@code limit} with the number, the window and who can raise it (the owners); never a question.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        if (usage == null || a.none() && explosions <= 0 && size <= 0) return;
        chargeCounters(agent, requester, counters(a, explosions, size));
    }

    /** The refusal {@link #charge(String, UUID, ContentLimits.Amounts, long, double)} would give now, charging nothing. */
    public void affords(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        counters(agent, requester, counters(a, explosions, size), false);
    }

    private static java.util.Map<String, Long> counters(ContentLimits.Amounts a, long explosions, double size) {
        return java.util.Map.of("give.items", a.items(), "build.blocks", a.blocks(), "blocks", a.blocks(),
                "summons", a.summons(), "explosives", explosions, "explosive_size", (long) Math.ceil(size));
    }

    /**
     * The table's amounts for one subject (E2.5, the {@code how_much} column): the policy's hourly quotas, a plugin's
     * per-player values, the profile's limits over 10 minutes and its live caps, the agent's bot minutes; the most
     * specific {@code who} per counter. Keyed {@code <counter>@<window ms>} (live caps: window 0). The subject is below
     * owner (callers charge only there), as the requester capped by the agent's ceiling, or, unasked, the agent's floor.
     */
    public java.util.Map<String, ua.zentix.almighty.policy.rights.RightsTable.HowMuch> amounts(String agent, UUID requester) {
        Policy pol = policies.current();
        Role ceiling = pol.ceiling(agent);
        ua.zentix.almighty.policy.rights.RightsTable.Subject s = requester == null
                ? new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.min(pol.floor(agent), Role.ADMIN), null, true, agent, ceiling, 0)
                : new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.min(Role.min(Nodes.role(requester), ceiling), Role.ADMIN),
                requester, Identity.verified(requester), agent, ceiling, 0);
        return table().limits(s, Set.of("*"), null, now());
    }

    /**
     * Charge {@code amounts} (counter → how much this call takes) against every {@code rate} row of the subject's
     * amounts, all or nothing: an hourly quota (429 {@code quota}) or an owner limit over its window (429 {@code
     * limit}, with who can raise it). A counter no row bounds is free.
     */
    public void chargeCounters(String agent, UUID requester, java.util.Map<String, Long> amounts) throws RpcException {
        counters(agent, requester, amounts, true);
    }

    private void counters(String agent, UUID requester, java.util.Map<String, Long> amounts, boolean take) throws RpcException {
        if (usage == null) return;
        String who = requester != null ? requester.toString() : "agent:" + agent;
        java.util.List<ua.zentix.almighty.policy.rights.Usage.Need> needs = new java.util.ArrayList<>();
        for (var lim : amounts(agent, requester).values()) {
            if (!lim.type().equals("rate")) continue;
            long amount = amounts.getOrDefault(lim.counter(), 0L);
            if (!lim.hourly() && amount <= 0) continue;
            needs.add(new ua.zentix.almighty.policy.rights.Usage.Need(lim, amount));
        }
        // The order a refusal names them in: the hourly quotas, then the owner's limits.
        needs.sort(java.util.Comparator.comparingInt(n -> CHARGE_ORDER.indexOf((n.row().hourly() ? "" : "~") + n.row().counter())));
        var over = take ? usage.charge(who, needs) : usage.over(who, needs);
        if (over != null) throw overLimit(over, requester);
    }

    /**
     * The refusal of a call over a rate row: 429 {@code quota} (an hourly quota) or {@code limit} (an owner's limit over
     * its window, F9), with the numbers and who can raise it (G34: the owner's policy or profile, so the owners; names
     * to friends, nobody named on public is fine: the owner is the server's).
     */
    static RpcException overLimit(ua.zentix.almighty.policy.rights.Usage.Over o, UUID requester) {
        var row = o.row();
        boolean limit = !row.hourly();
        long minutes = row.windowMs() / 60_000;
        RpcException e = new RpcException(429, limit ? "limit" : "quota", limit
                ? row.n() + " " + row.counter() + " in " + minutes + " minutes is this server's limit (" + o.used() + " used; this call needs "
                + o.needs() + ")"
                : "Over the hourly quota " + row.counter() + " (" + o.used() + " of " + row.n() + " used in the last hour; this call needs "
                + o.needs() + ")");
        e.detail("counter", new com.google.gson.JsonPrimitive(row.counter()));
        e.detail("limit", new com.google.gson.JsonPrimitive(row.n()));
        e.detail("used", new com.google.gson.JsonPrimitive(o.used()));
        e.detail("needs", new com.google.gson.JsonPrimitive(o.needs()));
        e.detail("window_minutes", new com.google.gson.JsonPrimitive(minutes));
        if (ua.zentix.almighty.bridge.Dispatch.ownerDefault(e)) {
            JsonArray names = new JsonArray();
            java.util.List<String> d = Nodes.deciders(Role.OWNER, requester);
            for (String n : d) if (n != null) names.add(n);
            e.detail("who_can_allow", names);
            String raise = OwnerAsks.whoCanAllow(d) + " can raise it.";
            e.detail("plain", new com.google.gson.JsonPrimitive(e.getMessage() + ". " + raise));
        }
        return e;
    }

    private static final java.util.List<String> CHARGE_ORDER = java.util.List.of("give.items", "build.blocks", "summons", "bot_minutes",
            "~explosives", "~explosive_size", "~blocks", "~summons");

    /** Content limits of a call's commands before anyone is asked (server's check; nothing in tests). */
    public interface ContentCheck {
        void check(Caller caller, String method, JsonObject params, Rights r) throws RpcException;
    }

    private ContentCheck contentCheck = (c, m, p, r) -> {};

    public void contentCheck(ContentCheck check) {
        this.contentCheck = check;
    }

    /** Commands beyond the content limits are refused before a question: an Allow would only meet the refusal. */
    private void contentFirst(Caller caller, String method, JsonObject params, Rights r) throws RpcException {
        if ((method.equals("command") || method.equals("function")) && !r.owner()) contentCheck.check(caller, method, params, r);
    }

    /**
     * The owner's {@code [safety] confirm_first} for a method that is not a command ({@code build}, {@code give} …): the
     * requester confirms the exact call. Commands and functions are asked by their effect kinds where they are decided
     * ({@code EffectDecisions.decide}); nothing else asks the requester (ADR-4, E1.5: a needless question is a bug).
     */
    private void ownersConfirm(Caller caller, String method, JsonObject params, Rights r, Node node, boolean decided) throws RpcException {
        if (decided || confirmations == null || r.ticket == null || method.equals("command") || method.equals("function")) return;
        if (Nodes.role(r.ticket.player()) == Role.OWNER || !asks.confirmFirst().contains(method)) return;
        Confirmations.Pending p = confirmations.ask(Confirmations.Kind.REQUESTER, caller, method, params,
                r.ticket.player(), node, r.ticket.player(), r.ticket.name());
        prompter.prompt(p);
        throw Confirmations.waiting(p, r.ticket.name());
    }

    /**
     * The rights a call runs with. {@code drop}: the table's keys a mind's opener took away (gm-sessions WP3), refused
     * whatever else allows them, for its own calls and those it makes for a person.
     */
    public record Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket, Set<String> drop, java.util.List<Rights> with,
                         String mind) {
        public Rights {
            drop = drop == null ? Set.of() : Set.copyOf(drop);
            with = with == null ? java.util.List.of() : java.util.List.copyOf(with);
        }

        public Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket, Set<String> drop, java.util.List<Rights> with) {
            this(agent, ceiling, floor, ticket, drop, with, null);
        }

        public Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket, Set<String> drop) {
            this(agent, ceiling, floor, ticket, drop, java.util.List.of());
        }

        public Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket) {
            this(agent, ceiling, floor, ticket, Set.of(), java.util.List.of());
        }

        /**
         * The role this call acts with on the ladder (requester capped by the ceiling, or the floor); with others
         * ({@code with}, P1: a turn carrying several people's words), the lowest of them all.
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
    }

    /**
     * Whose authority a mind's work carries (P1): a person, or nobody ({@code person} null: the mind's opener agent
     * at its trust floor, for a mind no person's request opened). The registry records one on every delivery (a line's
     * speaker, a note's writer) and as each mind's owner (the person whose request opened it; a companion's, the person
     * it serves). Words carry their speaker; the model never names a stronger one.
     */
    public record Actor(UUID person, String name, String via, Set<String> drop) {
        public static final Actor FLOOR = new Actor(null, null);

        /**
         * Who wrote the words an event carries (a field its {@code untrusted} marker lists: a line, a typed command, a death
         * message's names): the event's player ({@code uuid}), nobody ({@link #FLOOR}) when the author is unknown (a named
         * mob); null when it carries none.
         */
        public static Actor ofWords(JsonObject event) {
            if (event == null || !(event.get("untrusted") instanceof com.google.gson.JsonArray marked)) return null;
            boolean words = false;
            for (com.google.gson.JsonElement f : marked) {
                if (f.isJsonPrimitive() && event.has(f.getAsString()) && !event.get(f.getAsString()).isJsonNull()) words = true;
            }
            if (!words) return null;
            if (event.get("uuid") instanceof com.google.gson.JsonPrimitive u && event.get("player") instanceof com.google.gson.JsonPrimitive n) {
                try {
                    return new Actor(UUID.fromString(u.getAsString()), n.getAsString());
                } catch (IllegalArgumentException notAPerson) {
                    // Not a player's id: an unknown author, at the floor.
                }
            }
            return FLOOR;
        }

        /**
         * {@code via}: the agent another writer acted through (a note from another agent or a mind with its own
         * opener agent), whose ceiling and floor bound this actor too; {@code drop}: what that writing mind dropped
         * (P1: a note never carries more than its writer could do). Null and empty for a person's own words.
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
            return o instanceof Actor a && java.util.Objects.equals(person, a.person) && java.util.Objects.equals(via, a.via)
                    && drop.equals(a.drop);
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(person, via, drop);
        }

        /** This actor bounded by a writer's agent and drops as well. */
        public Actor through(String agent, Set<String> dropped) {
            Set<String> d = new java.util.HashSet<>(drop);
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
     * What a mind's rights inherit (gm-sessions WP3): its opener agent's ceiling and floor ({@code capAgent}, when an
     * agent other than the host opened it), minus what was dropped ({@code drop}: node ids, {@code file:<path>} entries
     * are the file tree's); {@code owner}: whom its own timer and rule turns act as; {@code name}: the mind, whose own
     * rows of the table ({@code [agents.<agent>.minds.<name>]}, 06.12 P1) decide its calls too (null: none). Null: the
     * mind is not live.
     */
    public record MindCap(String capAgent, Actor owner, Set<String> drop, String name) {
        public MindCap(String capAgent, Actor owner, Set<String> drop) {
            this(capAgent, owner, drop, null);
        }
    }

    private volatile java.util.function.Function<String, MindCap> minds = m -> null;

    public void minds(java.util.function.Function<String, MindCap> minds) {
        this.minds = minds;
    }

    /**
     * #618: the powers the GM host enforces (not bridge methods), in the order the host protocol lists them. A mind's
     * powers are those it holds on its own turns ({@link #powers}); {@link #LENT} are those a line's speaker is told they lack
     * ({@code lacks}), since a mind's box and web serve everyone it serves.
     */
    public static final java.util.List<Node> POWERS = java.util.List.of(Node.WORKSPACE, Node.WEB, Node.ENGINE);
    public static final java.util.List<Node> LENT = java.util.List.of(Node.WORKSPACE, Node.WEB);

    /**
     * The powers ({@link #POWERS} ids) a mind with these caps holds, computed like every right of the mind: its owner's
     * rights (what its own turns act as) under its opener's ceiling, minus its drops. {@code agent}: the transport's,
     * the host agent.
     */
    public java.util.List<String> powers(String agent, MindCap cap) {
        Rights r = owned(agent, cap);
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Node n : POWERS) if (holds(r, n, null)) out.add(n.id());
        return out;
    }

    /**
     * What a mind with these caps does on its own (P1: a turn its own timer, job or rule woke acts as its owner): whom
     * and with what role, and the rights-table nodes it lacks then, with who can allow the first of them. The opener
     * reads it in {@code mind.open}'s result ({@code own_turns}) before relying on a right the brief needs (06.12
     * session B4). A person's line still caps the turn it wakes at that person.
     */
    public com.google.gson.JsonObject ownTurns(String agent, MindCap cap) {
        Rights r = owned(agent, cap);
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("as", as(r));
        com.google.gson.JsonArray lacks = new com.google.gson.JsonArray();
        com.google.gson.JsonArray dropped = new com.google.gson.JsonArray();
        Node first = null;
        for (Node n : Node.values()) {
            // Held nowhere: a row that allows it only inside a zone still lists it (the zone decides at the call).
            if (n.playerOnly() || holds(r, n, null)) continue;
            lacks.add(n.id());
            if (r.drop().contains(ua.zentix.almighty.policy.rights.RightsCompiler.node(n))) dropped.add(n.id());
            else if (first == null) first = n;
        }
        o.add("lacks", lacks);
        // Dropped ones nobody gives back while it lives (Gate.DROPPED); for the rest, who can allow the first of them.
        if (!dropped.isEmpty()) o.add("dropped", dropped);
        String who = first == null ? null : asks.canAllow(r, first);
        if (who != null) {
            com.google.gson.JsonObject w = new com.google.gson.JsonObject();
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
        Node n = Nodes.node(ua.zentix.almighty.policy.rights.RightsCompiler.NODE + power);
        if (n == null) return null;
        Rights r = owned(agent, cap);
        // A drop is structural, as a call on it is refused (check): no grant reaches it while this mind lives.
        if (r.drop().contains(ua.zentix.almighty.policy.rights.RightsCompiler.node(n))) return DROPPED;
        return asks.canAllow(r, n);
    }

    /** {@link #canAllow(String, MindCap, String)} for a power the mind's opener dropped (the refusal's own words). */
    public static final String DROPPED = "Its opener dropped it: nobody can give it back to this mind (its opener may open another mind without the drop).";

    /** As {@link #canAllow(String, MindCap, String)} for a person's own rights through {@code agent} ({@code lacks}). */
    public String canAllowPerson(String agent, UUID person, String power) {
        Node n = Nodes.node(ua.zentix.almighty.policy.rights.RightsCompiler.NODE + power);
        Rights r = n == null ? null : creatorRights(agent, person, null);
        return r == null ? null : asks.canAllow(r, n);
    }

    /** Whether a person holds {@code power} themself, as their own request through {@code agent} would ({@code lacks}). */
    public boolean personHolds(String agent, UUID person, String power) {
        Node n = Nodes.node(ua.zentix.almighty.policy.rights.RightsCompiler.NODE + power);
        return n != null && holds(agent, person, n);
    }

    /** The table's keys of a mind's drops: each node's key ({@code file:} entries are not the table's). */
    public static Set<String> dropKeys(java.util.Collection<String> drop) {
        Set<String> out = new java.util.HashSet<>();
        for (String d : drop) {
            for (Node n : Node.values()) if (n.id().equals(d)) out.add(ua.zentix.almighty.policy.rights.RightsCompiler.node(n));
        }
        return out;
    }

    public Rights rights(Caller caller, JsonObject params) throws RpcException {
        Rights r = read(caller, params);
        answered(r);
        for (Rights w : r.with()) answered(w);
        return r;
    }

    /** #693: a person who is away and whom the permission plugin has not answered for yet is refused, not guessed. */
    private static void answered(Rights r) throws RpcException {
        if (r.ticket() == null || Nodes.known(r.ticket().player())) return;
        throw ua.zentix.almighty.act.Absent.away(r.ticket().name(), "the permission plugin has not answered for them yet: try again in a moment");
    }

    private Rights read(Caller caller, JsonObject params) throws RpcException {
        String agent = caller.name();
        Confirmations.Pending running = Confirmations.running();
        if (running != null && running.kind == Confirmations.Kind.ADMIN && running.decider != null) {
            // One call an admin approved: their rights, for this call only (nothing is stored or handed out).
            Tickets.Ticket approved = new Tickets.Ticket("approved", running.decider, running.deciderName, agent, 0,
                    System.currentTimeMillis(), Identity.verified(running.decider));
            return capped(agent, approved, caller.mind());
        }
        return asked(caller, params);
    }

    /** The rights of whoever asked for the call, an admin's yes aside. */
    private Rights asked(Caller caller, JsonObject params) throws RpcException {
        String agent = caller.name();
        String given = params.get("for") instanceof com.google.gson.JsonPrimitive f && f.isString() ? f.getAsString() : null;
        if (params.has("for") && !params.get("for").isJsonNull() && given == null) {
            throw RpcException.badRequest(caller.mind() != null ? "for: a person's name" : "for: the ticket of the player's message");
        }
        // A click on a button this mind sent: the ticket the server minted for that click (ChatActions).
        if (given != null && caller.mind() != null && tickets.isOwnBy(given, caller.mind())) return capped(agent, tickets.check(given, agent), caller.mind());
        if (caller.acts() != null) return bounded(agent, caller.mind(), caller.acts());
        if (caller.mind() != null) return bounded(agent, caller.mind(), request(caller.mind(), given));
        return capped(agent, given == null ? null : tickets.check(given, agent), (String) null);
    }

    /**
     * The caller with whose request it serves ({@link Caller#acts}) and whom it is recorded as, worked out here once and
     * carried from then on (the Dispatch hook). Unchanged when {@code for} is not valid: the gate refuses it then. A call
     * whose request is already fixed (a script's, one that waited for a yes) names nobody else: 403 {@code for}.
     */
    public Caller designate(Caller caller, JsonObject params) throws RpcException {
        String given = params.get("for") instanceof com.google.gson.JsonPrimitive f && f.isString() ? f.getAsString() : null;
        boolean click = given != null && caller.mind() != null && tickets.isOwnBy(given, caller.mind());
        java.util.List<Actor> acts = caller.acts();
        // None: the mind's own turn, its owner's.
        MindCap cap = acts != null && acts.isEmpty() && caller.mind() != null ? minds.apply(caller.mind()) : null;
        java.util.List<Actor> whose = cap != null ? java.util.List.of(cap.owner()) : acts;
        if (whose != null && given != null && !click && whose.stream().noneMatch(a -> given.equalsIgnoreCase(a.name()))) {
            throw new RpcException(403, "for", "A script's calls are for whoever asked for the script (" + String.join(", ", whose.stream()
                    .map(Actor::toString).toList()) + "): leave for out; what another person asked for is a call of its own, for them");
        }
        try {
            if (acts == null && click) {
                Tickets.Ticket t = tickets.check(given, caller.name());
                acts = java.util.List.of(new Actor(t.player(), t.name()));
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

    /**
     * One request a mind's current work holds: whose authority its delivery carries ({@code by}: all of them bound it;
     * the opener's own turn: its owner), and how it came: a person's line, a note somebody wrote for it now, or the note of
     * a rule, its maker's standing order, which nobody asks for at the moment.
     */
    public record Request(Kind kind, java.util.List<Actor> by) {
        public enum Kind { LINE, NOTE, RULE }
    }

    /** The requests a mind's current work holds, the one that started it first. */
    private volatile java.util.function.Function<String, java.util.List<Request>> work = m -> java.util.List.of();

    public void work(java.util.function.Function<String, java.util.List<Request>> work) {
        this.work = work;
    }

    /**
     * Whom a call that names nobody serves: the people who spoke to the mind in this work, all of them when several did;
     * when nobody spoke, whoever's note started it. A note that arrives meanwhile informs: it changes nothing. Empty: the
     * mind's own turn.
     */
    public static java.util.List<Actor> asking(java.util.List<Request> work) {
        java.util.List<Actor> spoke = work.stream().filter(q -> q.kind() == Request.Kind.LINE).flatMap(q -> q.by().stream()).distinct().toList();
        return !spoke.isEmpty() || work.isEmpty() ? spoke : work.getFirst().by();
    }

    /**
     * The request in {@code work} that {@code person} made: their own line, else a note they alone bound, else the newest
     * that carries them; null: none (a rule of theirs that fired is not their asking).
     */
    private static java.util.List<Actor> requestOf(java.util.List<Request> work, UUID person) {
        java.util.List<Actor> out = null;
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
    private java.util.List<Actor> request(String mind, String named) throws RpcException {
        java.util.List<Request> held = work.apply(mind);
        if (named == null) return asking(held);
        java.util.List<Actor> people = held.stream().filter(q -> q.kind() != Request.Kind.RULE).flatMap(q -> q.by().stream()).filter(a -> a.person() != null).distinct().toList();
        java.util.Set<UUID> hit = new java.util.HashSet<>();
        for (Actor a : people) if (named.equals(a.name())) hit.add(a.person());
        if (hit.isEmpty()) for (Actor a : people) if (named.equalsIgnoreCase(a.name())) hit.add(a.person());
        // Whom the call acts for alone anyway (the mind's own turn, its owner's rule): naming them changes nothing.
        MindCap cap = minds.apply(mind);
        java.util.List<Actor> now = asking(held).isEmpty() && cap != null ? java.util.List.of(cap.owner()) : asking(held);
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
     */
    private Rights bounded(String agent, String mind, java.util.List<Actor> acts) throws RpcException {
        MindCap cap = mind == null ? null : minds.apply(mind);
        if (mind != null && cap == null) throw new RpcException(403, "mind", "Mind " + mind + " is closed: it acts no more");
        java.util.List<Actor> all = new java.util.ArrayList<>(acts);
        if (cap != null && (all.isEmpty() || cap.owner().person() != null && !all.contains(cap.owner()))) all.addFirst(cap.owner());
        Actor first = null;
        Role low = null;
        for (Actor a : all) {
            Role r = capped(agent, a, cap).effective();
            // A person wins a tie with the floor: a call "for me" then has someone to mean.
            if (low == null || r.ordinal() < low.ordinal() || r == low && (a.person() != null || first.person() == null)) {
                first = a;
                low = r;
            }
        }
        Rights main = capped(agent, first, cap);
        java.util.List<Rights> others = new java.util.ArrayList<>();
        for (Actor a : all) if (!a.equals(first)) others.add(capped(agent, a, cap));
        return others.isEmpty() ? main
                : new Rights(main.agent(), main.ceiling(), main.floor(), main.ticket(), main.drop(), others, main.mind());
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
        java.util.List<Rights> asked = new java.util.ArrayList<>(r.with());
        asked.add(new Rights(r.agent(), r.ceiling(), r.floor(), r.ticket(), r.drop(), java.util.List.of(), r.mind()));
        boolean own = asked.stream().anyMatch(w -> w.ticket() != null && w.ticket().player().equals(owner) && !w.effective().atLeast(needed));
        for (Rights w : asked) {
            if (w.ticket() == null || !w.effective().atLeast(needed)) continue;
            String name = w.ticket().name();
            java.util.List<Actor> theirs = requestOf(work.apply(r.mind()), w.ticket().player());
            if (theirs == null || theirs.size() > 1) continue;
            return own ? new Narrowed(name, "This mind works for " + cap.owner().name() + " and never does more than they may (%s). " + name
                    + " may, and can ask their own companion for it.")
                    : new Narrowed(name, "Several people spoke to you in this work, and a call that names none of them does only what all of them"
                    + " may (%s). " + name + " may: if this is what " + name + " asked for, name them in for (for a script, on the script call itself).");
        }
        return null;
    }

    /** An actor's rights in a mind: the mind's caps, and the writer's agent and drops it came through. */
    private Rights capped(String agent, Actor a, MindCap cap) throws RpcException {
        Rights r = cap == null ? capped(agent, ticket(a, agent), (String) null) : capped(agent, ticket(a, agent), cap);
        if (a == null || a.via() == null && a.drop().isEmpty()) return r;
        Policy policy = policies.current();
        Role ceiling = r.ceiling(), floor = r.floor();
        if (a.via() != null && !a.via().equals(r.agent())) {
            ceiling = Role.min(ceiling, policy.ceiling(a.via()));
            floor = Role.min(floor, policy.floor(a.via()));
        }
        floor = Role.min(floor, ceiling);
        Set<String> drop = new java.util.HashSet<>(r.drop());
        drop.addAll(dropKeys(a.drop()));
        return new Rights(r.agent(), ceiling, floor, r.ticket(), drop, java.util.List.of(), r.mind());
    }

    /** A principal as the gate's ticket: who it is, never a capability (no id: it reaches no other call). */
    private static Tickets.Ticket ticket(Actor a, String agent) {
        if (a == null || a.person() == null) return null;
        return new Tickets.Ticket(null, a.person(), a.name(), agent, 0, 0, Identity.verified(a.person()), false);
    }

    /** A mind's rights on its own turns: its owner's. */
    private Rights owned(String agent, MindCap cap) {
        return capped(agent, ticket(cap.owner(), agent), cap);
    }

    /** {@code Ann (member)} or {@code nobody (agent gm at its floor: guest)}: whom a call acts as, for results and refusals. */
    public static String as(Rights r) {
        StringBuilder out = new StringBuilder(alone(r));
        // Several people bound it: the call holds only what every one of them may (P1).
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

    /**
     * The rights of {@code agent} (the transport's: a mind's is the host agent) acting with {@code ticket}, for a mind
     * those of its opener (gm-sessions WP3): an opener agent other than the host is the subject (its ceiling, floor and
     * its own rows of the table), and its drops are gone. 403 for a mind that is not live.
     */
    private Rights capped(String agent, Tickets.Ticket ticket, String mind) throws RpcException {
        if (mind == null) {
            Policy policy = policies.current();
            return new Rights(agent, policy.ceiling(agent), policy.floor(agent), ticket, Set.of());
        }
        MindCap cap = minds.apply(mind);
        if (cap == null) throw new RpcException(403, "mind", "Mind " + mind + " is closed: it acts no more");
        return capped(agent, ticket, cap);
    }

    /** A mind's rights from its caps (the same for a live mind and one about to open). */
    private Rights capped(String agent, Tickets.Ticket ticket, MindCap cap) {
        Policy policy = policies.current();
        Role ceiling = policy.ceiling(agent), floor = policy.floor(agent);
        String subject = agent;
        if (cap.capAgent() != null) {
            subject = cap.capAgent();
            ceiling = Role.min(ceiling, policy.ceiling(subject));
            floor = Role.min(floor, policy.floor(subject));
        }
        floor = Role.min(floor, ceiling);
        return new Rights(subject, ceiling, floor, ticket, dropKeys(cap.drop()), java.util.List.of(), cap.name());
    }

    @Override
    public void check(Caller caller, String method, JsonObject params) throws RpcException {
        if (caller.agent() == null) return;
        // Only the gate sets this marker: whatever the agent sent under the name is dropped.
        params.remove(ZONE_ONLY);
        params.remove(ZONE_GRANT);
        Node node = MethodNodes.node(method, params, isBot);
        if (node == null) throw RpcException.hard("No permission node for " + method + ": refused by default");
        Rights r = rights(caller, params);
        if (method.equals("say") && MethodNodes.replyToRequester(params, r.ticket)) node = Node.SPEAK_REPLY;
        node = MethodNodes.selfScoped(method, params, r.ticket, node);
        boolean decided = Confirmations.running() != null;
        // Below owner a command's forged "[Almighty] … [Allow]" is read on its parse where it is decided
        // (EffectDecisions.decide, Forgery.refusal). A bot's chat and sign lines are not commands but text others read: the
        // letters check reads them whole here.
        if (method.equals("bot.act") && !r.owner() && params.get("actions") instanceof JsonArray actions) {
            for (JsonElement a : actions) {
                if (!(a instanceof JsonObject o)) continue;
                java.util.List<String> texts = new java.util.ArrayList<>();
                if (o.get("chat") instanceof com.google.gson.JsonPrimitive chat) texts.add(chat.getAsString());
                for (String k : new String[] {"lines", "text"}) {
                    if (!o.has("sign")) continue;
                    // One line as a plain string too (Steps reads either; final audit m1).
                    if (o.get(k) instanceof JsonArray lines) for (JsonElement l : lines) if (l.isJsonPrimitive()) texts.add(l.getAsString());
                    if (o.get(k) instanceof com.google.gson.JsonPrimitive line) texts.add(line.getAsString());
                }
                for (String t : texts) {
                    // Chat and sign lines are text, not commands (a bot's "say hi" in chat is just words).
                    // Strict: a sign line is a label, never running text (review of B12).
                    String why = Forgery.text(t, true);
                    if (why != null) throw new RpcException(403, "policy", why);
                    // A bot's own slash command is not decided by effect (it runs as the bot): its clicks and content are
                    // read on its parse when the step runs (EffectDecisions.botCommand, #591).
                }
            }
        }
        if (holds(r, node, null)) {
            ownersConfirm(caller, method, params, r, node, decided);
            return;
        }
        if (r.drop().contains(ua.zentix.almighty.policy.rights.RightsCompiler.node(node))) {
            // Structural (a kept secret): no ask, no grant reaches it while this mind lives.
            throw new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + node.description() + "): the opener of mind "
                    + caller.mind() + " dropped it; nobody can give it back to this mind (its opener may open another mind without the drop)")
                    .detail("node", node.key());
        }
        ua.zentix.almighty.policy.rights.RightsTable t = table();
        if (ZONED.contains(method)) {
            // Refused everywhere, but a grant inside a zone (a plugin's almighty:zone grant to the requester, or the
            // owner's agent_may for the agent unasked): the method checks its exact box against the table (zone()),
            // where a deny zone meeting that box still refuses.
            String k = ua.zentix.almighty.policy.rights.RightsCompiler.node(node);
            ua.zentix.almighty.policy.rights.RightsTable.Subject s = subject(r);
            long now = now();
            for (ua.zentix.almighty.policy.rights.RightsTable.Zone z : t.zones()) {
                if (!t.grantedIn(s, k, z, now)) continue;
                if (r.ticket != null) ownersConfirm(caller, method, params, r, node, decided);
                params.addProperty(r.ticket != null ? ZONE_GRANT : ZONE_ONLY, true);
                return;
            }
        }
        // Above the requester's rights, or unasked above the agent's floor (plan 4.8 item 5, the agent's own elevation):
        // only kinds the owner listed in ask_admin may go to an admin; the rest is refused. The agent's own asks are
        // limited as a player's are (one per 10 minutes each, the hourly total shared).
        if (!decided && confirmations != null && ceilingHolds(r, node)) {
            java.util.Set<String> ask = asks.askAdmin();
            // A command or function is asked by its effect kinds where it is decided (EffectDecisions.decide); a method by its name.
            if (!method.equals("command") && !method.equals("function") && ask.contains(method)) {
                contentFirst(caller, method, params, r);
                asks.askAdmins(caller, method, params, r, node, null);
            }
        }
        String as = caller.mind() != null ? "this call acts as " + as(r)
                : r.ticket == null ? "unasked, agent " + r.agent + " acts as " + r.floor.id() + " (trust floor)"
                : "this request runs with " + r.ticket.name() + "'s rights";
        if (r.ticket != null && !ceilingHolds(r, node)) as = "agent " + r.agent + "'s ceiling is " + r.ceiling.id();
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + node.description() + "); " + as);
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        asks.notYours(e, r, node);
        // A command refused here by its node is not read yet (the bridge thread, no parse): its question counts the commands.
        if (!decided) asks.ownerAsk(caller, method, params, r, node, e);
        throw e;
    }

    /** Set by the gate on a call it let through only for an {@code agent_may} zone; the method then checks the box. */
    public static final String ZONE_ONLY = "\u0000zone_only";
    /** Set by the gate when only a zone-scoped grant of the requester's allows the call (dropped from incoming parameters). */
    public static final String ZONE_GRANT = "\u0000zone_grant";
    /** Methods whose box is known to the method (and checked there): the only ones an agent_may zone can allow. */
    static final Set<String> ZONED = Set.of("build", "area.prepare", "bot.spawn");

    /**
     * Zones (plan 4.7), checked by the method once it knows the call's box ({@code lo}..{@code hi} in {@code dim}):
     * below owner, a zone that meets the box and denies the node refuses it; a call the gate let through only for an
     * {@code agent_may} zone must lie wholly inside such a zone.
     */
    public void zone(ua.zentix.almighty.bridge.Caller caller, JsonObject params, Node node, String dim, int[] lo, int[] hi) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (r.owner()) return;
        ua.zentix.almighty.policy.rights.RightsTable t = table();
        // The table at the call's box (E2.2): a zone's deny refuses whatever else allows; a call the gate let through
        // only for a zone must be allowed here, wholly inside one.
        var s = subject(r);
        String k = ua.zentix.almighty.policy.rights.RightsCompiler.node(node);
        var place = new ua.zentix.almighty.policy.rights.RightsTable.Place(dim, lo, hi);
        long now = now();
        String deny = zoneRefusal(t.refusedHere(s, k, place, now), node);
        if (deny != null) throw new RpcException(403, "policy", deny);
        if (!params.has(ZONE_ONLY) && !params.has(ZONE_GRANT) || t.evaluate(s, Set.of(k), place, now).allowed()) return;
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

    /** As above for what one {@code mind} of the agent made: its own {@code deny_in} rows hold too (06.12 P1). */
    public String zoneDenies(Role effective, String agent, String mind, Node node, String dim, int[] lo, int[] hi) {
        if (effective == Role.OWNER) return null;
        // The agent too (E2.11): its own deny_in rows hold for its rules and bots.
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(effective, null, true, agent, Role.OWNER, 0, Set.of(), java.util.List.of(), mind);
        return zoneRefusal(table().refusedHere(s, ua.zentix.almighty.policy.rights.RightsCompiler.node(node),
                new ua.zentix.almighty.policy.rights.RightsTable.Place(dim, lo, hi), now()), node);
    }

    /** A zone row's refusal in words, or null when {@code row} is none. */
    private static String zoneRefusal(ua.zentix.almighty.policy.rights.RightsTable.Row row, Node node) {
        if (row == null) return null;
        String name = row.where() instanceof ua.zentix.almighty.policy.rights.RightsTable.Meets m ? m.z().name() : row.source();
        return "Zone " + name + " denies " + node.key() + " here";
    }

    /** A rule creator's role now (plan 4.12): the agent's floor unasked, else the player's role under the ceiling. */
    public Role role(String agent, java.util.UUID player) {
        Policy p = policies.current();
        return player == null ? p.floor(agent) : Role.min(Nodes.role(player), p.ceiling(agent));
    }

    /** As {@link #role(String, UUID)}, for a creator that is a mind (its opener's rights, capped): GUEST once it closed. */
    public Role role(String agent, java.util.UUID player, String mind) {
        if (mind == null) return role(agent, player);
        Rights r = creatorRights(agent, player, mind);
        return r == null ? Role.GUEST : r.effective();
    }

    /** Whether a rule creator holds {@code node} now (the same answer a call with their ticket would get). */
    public boolean holds(String agent, java.util.UUID player, Node node) {
        return holds(agent, player, node, null);
    }

    /**
     * As {@link #holds(String, UUID, Node)} for what a mind made (a rule, a button): the mind's rights now, its drops
     * included; nothing once the mind closed.
     */
    public boolean holds(String agent, java.util.UUID player, Node node, String mind) {
        return holds(agent, player, node, mind, null);
    }

    /** As {@link #holds(String, UUID, Node, String)} at {@code place} (a zone's grant or deny decides there). */
    public boolean holds(String agent, java.util.UUID player, Node node, String mind, ua.zentix.almighty.policy.rights.RightsTable.Place place) {
        Rights r = creatorRights(agent, player, mind);
        return r != null && holds(r, node, place);
    }

    private Rights creatorRights(String agent, java.util.UUID player, String mind) {
        Tickets.Ticket t = player == null ? null : new Tickets.Ticket("rule", player, null, agent, 0, 0, Identity.verified(player));
        try {
            return capped(agent, t, mind);
        } catch (RpcException closed) {
            return null;
        }
    }

    /** The node a call needs (for methods that check zones themselves). */
    public Node nodeOf(String method, JsonObject params) throws RpcException {
        return MethodNodes.node(method, params, isBot);
    }

    /** Refuse unless the call's rights hold {@code node} (checks made inside a method, e.g. another agent's job). */
    public void require(ua.zentix.almighty.bridge.Caller caller, JsonObject params, Node node, String why) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (holds(r, node, null)) return;
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + why + ")");
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        asks.notYours(e, r, node);
        throw e;
    }

    /**
     * Whether what an agent made (a job, a change, a bot) is the caller's own: the same agent and the same requester (or
     * none), or the calling mind's own whoever it was made for (B1: a mind's call is bound to its person by default).
     */
    public static boolean own(Caller caller, String agent, UUID requester, String scope) {
        return caller.name().equals(agent) && (java.util.Objects.equals(requester, caller.requester())
                || ua.zentix.almighty.scope.ScopePaths.ofMind(scope, caller.mind()));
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
    public java.util.List<UUID> lacking(ua.zentix.almighty.bridge.Caller caller, JsonObject params, Node node) throws RpcException {
        java.util.List<UUID> out = new java.util.ArrayList<>();
        if (caller.agent() == null) return out;
        Rights r = rights(caller, params);
        java.util.List<Rights> all = new java.util.ArrayList<>(r.with());
        all.add(new Rights(r.agent(), r.ceiling(), r.floor(), r.ticket(), r.drop(), java.util.List.of(), r.mind()));
        for (Rights one : all) {
            if (holds(one, node, null)) continue;
            UUID p = one.ticket() == null ? null : one.ticket().player();
            out.add(p != null && Identity.verified(p) ? p : null);
        }
        return out;
    }

    /**
     * How many live minds these rights may have opened (gm-sessions WP3): the {@code minds.open} row of the table for the
     * subject (the requester under the ceiling, else the floor unasked); unbounded when no row says.
     */
    public long mindsOpen(Rights r) {
        var limits = table().limits(subject(r), Set.of("*"), null, now());
        var row = limits.get(ua.zentix.almighty.policy.rights.RightsCompiler.MINDS_OPEN);
        return row == null ? Long.MAX_VALUE : row.n();
    }

    /** The nodes these rights hold: the refusal's hint and {@code status} rights. */
    public JsonArray allowed(Rights r) {
        JsonArray out = new JsonArray();
        for (Node n : Node.values()) if (!n.playerOnly() && holds(r, n, null)) out.add(n.key());
        return out;
    }

    /**
     * ADR-15, the second decision point (E2.12): a GM-driven actor's world event (a bot's break, place, use, attack),
     * decided with the driving subject's rights: the program's requester capped by the agent's ceiling, else the agent
     * unasked at its floor. Null when allowed; else why. {@code kind} null: only the place's zones deny (a use).
     */
    public String actorRefusal(String agent, UUID requester, String kind, Node node, String dim, int[] pos) {
        var s = subject(agent, requester);
        Role role = s.role();
        if (role == Role.OWNER) return null;
        var place = new ua.zentix.almighty.policy.rights.RightsTable.Place(dim, pos, pos);
        ua.zentix.almighty.policy.rights.RightsTable t = table();
        long now = now();
        if (kind != null && !t.evaluate(s, Set.of(kind), place, now).allowed()) {
            return "not allowed: " + ua.zentix.almighty.policy.effect.Effect.words(kind) + " (" + kind + ") for " + (requester == null ? "agent " + agent : role.id());
        }
        if (node != null) {
            String deny = zoneRefusal(t.refusedHere(s, ua.zentix.almighty.policy.rights.RightsCompiler.node(node), place, now), node);
            if (deny != null) return deny;
        }
        return null;
    }

    /**
     * Principle 5 at the bot's decision point (G5): what undo cannot bring back, done to another player, is the owner's to
     * decide first unless the profile lifts that row ({@code owner_decides_unrestorable}). Null for the owner's own
     * request (the requester's own role, whatever the agent's ceiling caps it to, as in {@code EffectDecisions.decide}) and
     * where the row does not ask; else why the act is refused.
     */
    public String unrestorableRefusal(String agent, UUID requester, String kind) {
        Policy pol = policies.current();
        Role ceiling = pol.ceiling(agent);
        if (requester != null && Nodes.role(requester) == Role.OWNER) return null;
        Role role = requester == null ? pol.floor(agent) : Role.min(Nodes.role(requester), ceiling);
        if (role == Role.OWNER) return null;
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester, requester == null || Identity.verified(requester), agent, ceiling, 0);
        if (!table().asks(s, ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE, ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_ALLOW, null, now())
                .contains("owner")) return null;
        return ua.zentix.almighty.policy.effect.Effect.words(kind) + " (" + kind + ") cannot be undone, so an owner decides first: ask an owner to"
                + " do it, or to lift the row (owner_decides_unrestorable)";
    }

    /** What concerns {@code player} (E10.1): kinds others may use on them and grants lifted for them, with sources. */
    public java.util.List<String[]> concerning(UUID player) {
        Policy pol = policies.current();
        String agent = ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get();
        Role ceiling = pol.ceiling(agent);
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.min(Nodes.role(player), ceiling), player, Identity.verified(player), agent, ceiling, 0);
        java.util.List<String[]> out = new java.util.ArrayList<>(ua.zentix.almighty.policy.rights.RightsView.concerning(table(), s, now()));
        // G55: a permission plugin's per-player values are not rows; what it gives the players online is read here.
        out.addAll(Nodes.pluginLifts(player));
        return out;
    }

    /**
     * What a joining player is told was lifted (E10.2, G55): each {kind, who, source} of {@link
     * ua.zentix.almighty.policy.rights.RightsView#liftedForJoin}, and what a permission plugin gives the players online
     * that concerns others ({@link Nodes#pluginLifts}); empty when every default holds. Server thread.
     */
    public java.util.List<String[]> liftedForJoin(UUID player) {
        return ua.zentix.almighty.policy.rights.RightsView.toldAtJoin(concerning(player));
    }

    /** The rows that apply to {@code s}, in words (E2.13: {@code /almighty rights}, the same view as status's rows). */
    public java.util.List<String> rightsLines(ua.zentix.almighty.policy.rights.RightsTable.Subject s, String kind) {
        return ua.zentix.almighty.policy.rights.RightsView.lines(table(), s, kind, now());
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
            r.drop.stream().sorted().forEach(k -> d.add(k.startsWith(ua.zentix.almighty.policy.rights.RightsCompiler.NODE)
                    ? "almighty." + k.substring(ua.zentix.almighty.policy.rights.RightsCompiler.NODE.length()) : k));
            out.add("dropped", d);
        }
        out.add("allowed", allowed(r));
        // E2.13: the rows behind the answer, from the same view as /almighty rights, when asked (status {rows: true}).
        if (params != null && params.get("rows") instanceof com.google.gson.JsonPrimitive p && p.isBoolean() && p.getAsBoolean()) {
            out.add("rows", ua.zentix.almighty.policy.rights.RightsView.json(table(), subject(r), new ua.zentix.almighty.bridge.Args(params).string("kind", null), now()));
        }
        return out;
    }
}
