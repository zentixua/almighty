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
 * <li>a ticket of a player's addressed message: that player's rights, capped by the agent's ceiling.</li>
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
        if (r.ticket == null) return new ua.zentix.almighty.policy.rights.RightsTable.Subject(r.floor, null, true, r.agent, r.ceiling, 0);
        UUID p = r.ticket.player();
        return new ua.zentix.almighty.policy.rights.RightsTable.Subject(Role.min(Nodes.role(p), r.ceiling), p, Identity.verified(p), r.agent, r.ceiling, 0);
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

    /** Whether these rights hold {@code node} (at {@code place}; null: anywhere the call has no box yet). */
    boolean holds(Rights r, Node node, ua.zentix.almighty.policy.rights.RightsTable.Place place) {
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

    /** The window of the owner's limits (F9, design 3.6): a sliding 10 minutes. */
    public static final long LIMIT_WINDOW_MS = 600_000;


    /**
     * As {@link #charge(String, UUID, ContentLimits.Amounts)}, and the profile's owner limits (F9): {@code explosives}
     * ({@code explosions} of the call), {@code explosive_size} ({@code size}, a mod strike's yield), {@code blocks} and
     * {@code summons}, each summed per player over a sliding 10 minutes, all or nothing with the hourly quotas. Over a
     * limit: 429 {@code limit} with the number, the window and who can raise it (the owners); never a question.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        if (usage == null || a.none() && explosions <= 0 && size <= 0) return;
        chargeCounters(agent, requester, java.util.Map.of("give.items", a.items(), "build.blocks", a.blocks(), "blocks", a.blocks(),
                "summons", a.summons(), "explosives", explosions, "explosive_size", (long) Math.ceil(size)));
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
        var over = usage.charge(who, needs);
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
            String raise = names.isEmpty() ? "The server owner can raise it." : String.join(" or ", d.stream().filter(java.util.Objects::nonNull).toList()) + " can raise it.";
            e.detail("plain", new com.google.gson.JsonPrimitive(e.getMessage() + ". " + raise));
        }
        return e;
    }

    private static final java.util.List<String> CHARGE_ORDER = java.util.List.of("give.items", "build.blocks", "summons", "bot_minutes",
            "~explosives", "~explosive_size", "~blocks", "~summons");

    /** A parameter present and not JSON null (as {@code Args.has}). */
    static boolean has(JsonObject p, String key) {
        JsonElement e = p.get(key);
        return e != null && !e.isJsonNull();
    }

    /** A flag parameter, read conservatively: present and anything but {@code false} counts as set. */
    static boolean bool(JsonObject p, String key) {
        if (!has(p, key)) return false;
        JsonElement e = p.get(key);
        return !(e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && !e.getAsBoolean());
    }

    /** A string parameter, or null if absent; 400 if it is not a string (never a 500 from a malformed call). */
    static String str(JsonObject p, String key) throws RpcException {
        if (!has(p, key)) return null;
        JsonElement e = p.get(key);
        if (!e.isJsonPrimitive()) throw RpcException.badRequest(key + ": expected a string");
        return e.getAsString();
    }

    /**
     * The node a call needs; null for a method without one (refused: deny by default). {@code say} starts at
     * {@code speak.all}: only a reply to the requester alone, checked with the rights ({@link #check}), needs less.
     */
    public static Node node(String method, JsonObject p, Predicate<String> isBot) throws RpcException {
        return switch (method) {
            case "status", "map", "look", "blocks", "ships", "jobs", "job", "areas", "bots", "bot", "rules", "pending", "changes" -> Node.OBSERVE_WORLD;
            case "entities" -> {
                // Players are among entities: listing them needs observe.players unless the call asks for another type.
                String type = str(p, "type");
                yield type == null || type.equals("player") || type.equals("minecraft:player") ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
            }
            case "see" -> {
                String name = str(p, "name");
                // A bot's eyes are the agent's own; another player's view is theirs.
                yield (name != null && !isBot.test(name)) || has(p, "uuid") ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
            }
            case "players", "player" -> Node.OBSERVE_PLAYERS;
            case "notes" -> has(p, "text") ? Node.NOTES_WRITE : Node.KNOWLEDGE;
            case "events", "event.types" -> Node.KNOWLEDGE;
            // Scaling X1: taking requests reads the messages (as events); the memory is read with the requester's
            // rights; writing it (a project, the consolidator's observations and agreements) is a note's write.
            case "requests.take", "requests.heartbeat", "requests.handoff", "requests.done", "requests.limit", "memory.search", "memory.keep_private" -> Node.KNOWLEDGE;
            // The consolidator's read (memory.backlog) holds every player's words: as strong as its write.
            case "memory.project", "memory.share", "memory.consolidate", "memory.backlog" -> Node.NOTES_WRITE;
            case "web.read" -> Node.WEB_READ;
            case "say" -> Node.SPEAK_ALL;
            case "build", "undo", "cancel" -> Node.BUILD;
            case "area.prepare", "area.release" -> Node.AREA;
            case "command", "function" -> Node.COMMAND;
            case "script" -> has(p, "code") || !has(p, "name") ? Node.ENGINE : Node.SCRIPTS_RUN;
            case "rule.add" -> has(p, "script") ? Node.ENGINE : Node.RULES;
            case "rule.remove" -> Node.RULES;
            case "bot.spawn" -> {
                String mode = str(p, "gamemode");
                boolean unmarked = has(p, "marker") && !(p.get("marker").isJsonPrimitive() && p.get("marker").getAsJsonPrimitive().isBoolean()
                        && p.get("marker").getAsBoolean());
                yield has(p, "skin") || unmarked || mode != null && Set.of("creative", "spectator").contains(mode.toLowerCase(java.util.Locale.ROOT))
                        ? Node.BOTS_ADMIN : Node.BOTS;
            }
            case "bot.act" -> payload(p) ? Node.BOTS_ADMIN : Node.BOTS;
            case "bot.remove" -> Node.BOTS;
            case "audit" -> Node.AUDIT;
            case "file", "role", "grant" -> Node.POLICY;
            // E6.6: listing packs is a look; a required pack (declining disconnects) is its own, the owner's by default.
            case "pack" -> {
                String action = str(p, "action");
                yield "list".equals(action) ? Node.OBSERVE_WORLD : bool(p, "required") ? Node.PACKS_REQUIRED : Node.PACKS;
            }
            default -> null;
        };
    }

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
        if ((method.equals("command") || method.equals("function")) && r.effective() != Role.OWNER) contentCheck.check(caller, method, params, r);
    }

    /**
     * The owner's {@code [safety] confirm_first} for a method that is not a command ({@code build}, {@code give} …): the
     * requester confirms the exact call. Commands and functions are asked by their effect kinds where they are decided
     * ({@code GmServer.decide}); nothing else asks the requester (ADR-4, E1.5: a needless question is a bug).
     */
    private void ownersConfirm(Caller caller, String method, JsonObject params, Rights r, Node node, boolean decided) throws RpcException {
        if (decided || confirmations == null || r.ticket == null || method.equals("command") || method.equals("function")) return;
        if (Nodes.role(r.ticket.player()) == Role.OWNER || !confirmFirst().contains(method)) return;
        Confirmations.Pending p = confirmations.ask(Confirmations.Kind.REQUESTER, caller, method, params,
                r.ticket.player(), node, r.ticket.player(), r.ticket.name());
        prompter.prompt(p);
        throw Confirmations.waiting(p, r.ticket.name());
    }

    /**
     * F3: a look at the ticket's own player ({@code player {name}}, {@code see {name | uuid}} naming them) needs only
     * {@link Node#OBSERVE_SELF}: a player may always have the GM look at themself (where they stand, what they hold,
     * what they see). Anything naming someone else, or no ticket, keeps {@code node}.
     */
    static Node selfScoped(String method, JsonObject p, Tickets.Ticket t, Node node) throws RpcException {
        if (t == null || node != Node.OBSERVE_PLAYERS) return node;
        boolean self = switch (method) {
            case "player" -> Nodes.isSelf(t.player(), t.name(), str(p, "name"));
            case "see" -> has(p, "uuid") ? t.player().toString().equalsIgnoreCase(str(p, "uuid"))
                    : Nodes.isSelf(t.player(), t.name(), str(p, "name")) && !has(p, "at");
            default -> false;
        };
        return self ? Node.OBSERVE_SELF : node;
    }

    /** A private reply to the requester alone (chat or actionbar): the only {@code say} below {@code speak.all}. */
    static boolean replyToRequester(JsonObject p, Tickets.Ticket t) throws RpcException {
        if (t == null || !has(p, "to")) return false;
        String style = str(p, "style");
        if (style != null && !Set.of("chat", "actionbar").contains(style.toLowerCase(java.util.Locale.ROOT))) return false;
        JsonElement to = p.get("to");
        if (to.isJsonPrimitive()) return Nodes.isSelf(t.player(), t.name(), to.getAsString());
        if (to.isJsonArray() && to.getAsJsonArray().size() == 1 && to.getAsJsonArray().get(0).isJsonPrimitive()) {
            return Nodes.isSelf(t.player(), t.name(), to.getAsJsonArray().get(0).getAsString());
        }
        return false;
    }

    private static boolean payload(JsonObject p) {
        if (!(p.get("actions") instanceof JsonArray actions)) return false;
        for (JsonElement a : actions) if (a instanceof JsonObject o && o.has("payload")) return true;
        return false;
    }

    /** The rights a call runs with. */
    public record Rights(String agent, Role ceiling, Role floor, Tickets.Ticket ticket) {
        /** The role this call acts with on the ladder (requester capped by the ceiling, or the floor). */
        public Role effective() {
            return ticket == null ? floor : Role.min(Nodes.role(ticket.player()), ceiling);
        }
    }

    public Rights rights(Caller caller, JsonObject params) throws RpcException {
        Policy policy = policies.current();
        String agent = caller.name();
        Confirmations.Pending running = Confirmations.running();
        if (running != null && running.kind == Confirmations.Kind.ADMIN && running.decider != null) {
            // One call an admin approved: their rights, for this call only (nothing is stored or handed out).
            Tickets.Ticket approved = new Tickets.Ticket("approved", running.decider, running.deciderName, agent, 0,
                    System.currentTimeMillis(), Identity.verified(running.decider));
            return new Rights(agent, policy.ceiling(agent), policy.floor(agent), approved);
        }
        Tickets.Ticket ticket = null;
        if (params.has("for")) {
            if (!params.get("for").isJsonPrimitive()) throw RpcException.badRequest("for: the ticket of the player's message");
            ticket = tickets.check(params.get("for").getAsString(), agent);
        }
        return new Rights(agent, policy.ceiling(agent), policy.floor(agent), ticket);
    }

    @Override
    public void check(Caller caller, String method, JsonObject params) throws RpcException {
        if (caller.agent() == null) return;
        // Only the gate sets this marker: whatever the agent sent under the name is dropped.
        params.remove(ZONE_ONLY);
        params.remove(ZONE_GRANT);
        Node node = node(method, params, isBot);
        if (node == null) throw RpcException.hard("No permission node for " + method + ": refused by default");
        Rights r = rights(caller, params);
        if (method.equals("say") && replyToRequester(params, r.ticket)) node = Node.SPEAK_REPLY;
        node = selfScoped(method, params, r.ticket, node);
        boolean decided = Confirmations.running() != null;
        // Below owner, commands may not plant buttons that run commands as whoever clicks, nor fake the server's prefix
        // (tellraw, title, signs, books, data): a forged "[Almighty] … [Allow]" would run as the admin who clicks it.
        if ((method.equals("command") || method.equals("function")) && r.effective() != Role.OWNER) {
            for (String c : Confirmations.commands(method, params)) {
                String why = Forgery.refusal(c);
                if (why != null) throw new RpcException(403, "policy", why);
            }
        }
        // A bot's chat and sign lines are text others read: the same rule below owner.
        if (method.equals("bot.act") && r.effective() != Role.OWNER && params.get("actions") instanceof JsonArray actions) {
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
                    String why = Forgery.text(t);
                    if (why != null) throw new RpcException(403, "policy", why);
                    // A bot's own slash command is not decided by effect (it runs as the bot): a click action named in
                    // it is refused here, by its plain token (review of E2.10).
                    if (t.startsWith("/") && Forgery.clickToken(t)) {
                        throw new RpcException(403, "policy", "Below owner, a bot's command may not carry clicks that act as whoever clicks");
                    }
                }
            }
        }
        if (holds(r, node, null)) {
            ownersConfirm(caller, method, params, r, node, decided);
            return;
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
        if (!decided && confirmations != null && r.ceiling.atLeast(node.defaultRole())) {
            java.util.Set<String> ask = askAdmin();
            // A command or function is asked by its effect kinds where it is decided (GmServer.decide); a method by its name.
            if (!method.equals("command") && !method.equals("function") && ask.contains(method)) {
                contentFirst(caller, method, params, r);
                askAdmins(caller, method, params, r, node);
            }
        }
        String as = r.ticket == null ? "unasked, agent " + r.agent + " acts as " + r.floor.id() + " (trust floor)"
                : "this request runs with " + r.ticket.name() + "'s rights";
        if (r.ticket != null && !r.ceiling.atLeast(node.defaultRole())) as = "agent " + r.agent + "'s ceiling is " + r.ceiling.id();
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + node.description() + "); " + as);
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        notYours(e, r, node);
        if (!decided) ownerAsk(caller, method, params, r, node, e);
        throw e;
    }

    /**
     * The owner's {@code [safety] ask_admin}: a request above the requester's rights (or the agent's own call above its
     * floor) of a listed kind waits for an admin who holds {@code node} (202 {@code pending}); for commands the kinds are
     * the effects' ({@code GmServer.decide}, E1.6), for other methods the method. Limited and merged as admin asks are.
     */
    public void askAdmins(Caller caller, String method, JsonObject params, Rights r, Node node) throws RpcException {
        Confirmations.Pending p = confirmations.ask(Confirmations.Kind.ADMIN, caller, method, params, null, node,
                r.ticket == null ? null : r.ticket.player(), r.ticket == null ? "agent " + r.agent : r.ticket.name());
        if (p.count == 1) prompter.prompt(p);
        throw Confirmations.waiting(p, "an admin");
    }

    /**
     * Told when an ask finds nobody online who could allow it (E2.7): the server tells the player in their language
     * that {@code names} can allow it and are not online, ends their status line, and closes their request if no
     * worker holds it; returns whether it closed one. A worker's held request is closed by its own {@code done}.
     */
    public interface NotOnline {
        boolean tell(Tickets.Ticket ticket, String names);
    }

    private NotOnline notOnline = (t, names) -> false;

    public void notOnline(NotOnline n) {
        this.notOnline = n;
    }

    /** The owner's {@code [safety] confirm_first}, read from the table's ask column (E2.7): what the requester confirms. */
    public Set<String> confirmFirst() {
        return table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_ALLOW, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_REQUESTER);
    }

    /** The owner's {@code [safety] ask_admin}, from the ask column: what an admin may decide when it is refused. */
    public Set<String> askAdmin() {
        return table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_REFUSE, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_ADMIN);
    }

    /** Whether the ask column puts anything refused to the owners at once (the profile's {@code above_rights = "ask_owner_now"}). */
    boolean asksOwnerNow() {
        return table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_REFUSE, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_OWNER).contains("*");
    }

    /**
     * F10, the owner's one line: on a profile whose {@code above_rights} is {@code ask_owner_now} (the friends
     * templates; never public), a verified player's request beyond their rights is put at once
     * to the owners online (and admins who hold the right and {@code approve}) as one private line: [Allow] runs this
     * call once with the decider's rights (the {@code ask_admin} path), [Tonight] and [Always] also give the right to
     * the requester's role (owners only; only rights up to a builder's), [Deny] quiets that right from that player
     * for the evening. The refusal stays a 403 for the agent, with {@code asked: true}, {@code asking} and the
     * {@code id} to poll. Limits are the admin asks' ([defaults] admin_ask_minutes and admin_asks_per_hour, identical asks merged) and at most owner_asks_per_hour
     * such lines per decider an hour ({@code [defaults] owner_asks_per_hour}, 6); never on a public preset, never to guests.
     */
    void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Node node, RpcException e) {
        ownerAsk(caller, method, params, r, node, node.defaultRole(), node.id(), node.description(), null, e);
    }

    /**
     * The same ask for effect kinds (F5): the decider needs {@code command} and the role {@code needed};
     * {@code grantKinds} the kinds [Members, tonight/always] would give, or null for [Allow]/[Deny] only.
     */
    public void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Role needed, String quietKey, String what,
                         java.util.List<String> grantKinds, RpcException e) {
        ownerAsk(caller, method, params, r, Node.COMMAND, needed, quietKey, what, grantKinds, e);
    }

    private void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Node node, Role needed, String quietKey,
                          String what, java.util.List<String> grantKinds, RpcException e) {
        if (confirmations == null || r.ticket == null || !r.ticket.verified() || !Nodes.dedicated()) return;
        if (!asksOwnerNow() || policies.current().preset() == Policy.Preset.PUBLIC) return;
        if (needed.compareTo(Role.ADMIN) > 0 || !r.ceiling.atLeast(needed)) return;
        String plain = e.details().get("plain").getAsString();
        if (confirmations.quieted(r.ticket.player(), quietKey)) {
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            e.detail("plain", plain + " The owner already said no to this tonight.");
            return;
        }
        java.util.List<String> deciders = Nodes.onlineDeciders(node, needed, r.ticket.player());
        // ADR-2 (E2.7): nobody who could allow it is online. Not a wait for nobody: the refusal says so, the ask waits in
        // their inbox (/almighty inbox, the digest when they come back), and the player is told and their request closed.
        // Whoever could allow it are the owners (named once seen this run, else "the server owner") and, for rights an
        // admin may give, the admins; someone of them online who cannot decide (no approve) is not "away": the plain
        // refusal stands then, as before.
        boolean nobodyOnline = deciders.isEmpty();
        java.util.List<String> offline = new java.util.ArrayList<>();
        if (nobodyOnline) {
            java.util.List<String> could = Nodes.deciders(needed, r.ticket.player());
            if (could.isEmpty()) return;
            boolean unnamed = false;
            for (String n : could) {
                if (n == null) unnamed = true;
                else if (Nodes.online(n)) return;
                else offline.add(n);
            }
            if (unnamed && offline.isEmpty()) offline.add("the server owner");
        }
        Confirmations.Pending p;
        try {
            p = confirmations.ask(Confirmations.Kind.ADMIN, caller, method, params, null, node, r.ticket.player(), r.ticket.name());
        } catch (RpcException limit) {
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            return;
        }
        if (p.count == 1) {
            // Set once, as the owner's line shows them: a merged repeat (another player's identical call, which may
            // mean other kinds or another role) never changes what [Members, …] or [Deny] act on (review of #156).
            p.ownerAsk = true;
            p.quietKey = quietKey;
            p.what = what;
            p.needed = needed;
            // A right is given to a role only up to a builder's, and never to guests: on a public or private preset
            // the guest floor is every stranger and every guest-floor agent (review of #152).
            boolean grantable = node != Node.COMMAND ? needed.compareTo(Role.BUILDER) <= 0 : grantKinds != null;
            if (grantable && r.effective() != Role.GUEST) {
                p.grantKinds = grantKinds;
                p.grantRole = r.effective();
            }
            prompter.prompt(p);
        }
        if (nobodyOnline) {
            String names = String.join(" or ", offline);
            // A merged repeat (the agent asking again) neither tells the player again nor closes anything.
            boolean closed = p.count == 1 && notOnline.tell(r.ticket, names);
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            e.detail("not_online", new com.google.gson.JsonPrimitive(true));
            e.detail("inbox", new com.google.gson.JsonPrimitive(true));
            e.detail("id", p.id);
            e.detail("request_closed", new com.google.gson.JsonPrimitive(closed));
            e.detail("plain", plain + " " + (offline.size() == 1 ? "They are not" : "None of them is") + " online now; the request waits in "
                    + (offline.size() == 1 ? "their" : "the") + " inbox, and " + r.ticket.name() + " was told so.");
            return;
        }
        String names = deciders.size() == 1 ? deciders.get(0)
                : String.join(", ", deciders.subList(0, deciders.size() - 1)) + " and " + deciders.get(deciders.size() - 1);
        e.detail("asked", new com.google.gson.JsonPrimitive(true));
        e.detail("asking", names);
        e.detail("id", p.id);
        e.detail("plain", plain + " Asked " + names + ".");
    }

    /**
     * Principle 4 (G18): a policy refusal raised without saying who can allow it (a zone, a content limit, a claim, a
     * node) gets {@code who_can_allow} (the owners, {@code owners} as {@link Nodes#deciders} names them: null for one
     * never seen) and {@code plain} (its own message, then who can allow it). What a refusal says itself is kept. Pure.
     */
    public static void explain(RpcException e, java.util.List<String> owners) {
        JsonObject d = e.details();
        if (d != null && d.has("hard")) {
            if (!d.has("who_can_allow")) e.detail("who_can_allow", new JsonArray());
            if (!d.has("plain")) {
                String why = e.getMessage() == null ? "Refused" : e.getMessage().strip();
                e.detail("plain", (why.endsWith(".") ? why : why + ".") + " No right on this server allows it.");
            }
            return;
        }
        if (d == null || !d.has("who_can_allow")) {
            JsonArray who = new JsonArray();
            for (String n : owners) if (n != null) who.add(n);
            e.detail("who_can_allow", who);
        }
        if (e.details().has("plain")) return;
        java.util.List<String> named = new java.util.ArrayList<>();
        for (JsonElement n : e.details().getAsJsonArray("who_can_allow")) if (n.isJsonPrimitive()) named.add(n.getAsString());
        String names = named.isEmpty() ? "The server owner"
                : named.size() == 1 ? named.get(0) : String.join(", ", named.subList(0, named.size() - 1)) + " or " + named.get(named.size() - 1);
        String why = e.getMessage() == null ? "Refused" : e.getMessage().strip();
        if (!why.endsWith(".")) why += ".";
        e.detail("plain", why + " " + names + " can allow it.");
    }

    /**
     * Principle 5 with no owner online (E3.9, ADR-2): what undo cannot restore waits for an owner, and none is here. Not a
     * wait for nobody: the refusal names the owners ({@code who_can_allow}) and says they are not online now; a player's
     * request is kept in the owners' inbox (an ask only an owner decides, {@code /almighty inbox}, the digest when they
     * come back), the player is told and their request closed. The agent's own initiative has nobody to tell: the
     * refusal alone. A merged repeat neither tells nor closes again.
     */
    public void ownerDecidesOffline(Caller caller, String method, JsonObject params, Rights r, String what, RpcException e) {
        java.util.List<String> could = Nodes.deciders(Role.OWNER, r.ticket == null ? null : r.ticket.player());
        java.util.List<String> named = new java.util.ArrayList<>();
        for (String n : could) if (n != null) named.add(n);
        JsonArray who = new JsonArray();
        named.forEach(who::add);
        String names = named.isEmpty() ? "the server owner" : String.join(" or ", named);
        e.detail("missing", what);
        e.detail("who_can_allow", who);
        e.detail("asked", new com.google.gson.JsonPrimitive(false));
        e.detail("not_online", new com.google.gson.JsonPrimitive(true));
        boolean closed = false, kept = false;
        if (r.ticket != null && confirmations != null) {
            try {
                Confirmations.Pending p = confirmations.ask(Confirmations.Kind.ADMIN, caller, method, params, null, Node.COMMAND,
                        r.ticket.player(), r.ticket.name());
                kept = true;
                e.detail("id", p.id);
                if (p.count == 1) {
                    p.needed = Role.OWNER;
                    p.what = what;
                    prompter.prompt(p);
                    closed = notOnline.tell(r.ticket, names);
                }
            } catch (RpcException limit) {
                // The ask limits (per player, per hour) were reached: the refusal alone.
            }
        }
        e.detail("inbox", new com.google.gson.JsonPrimitive(kept));
        e.detail("request_closed", new com.google.gson.JsonPrimitive(closed));
        e.detail("plain", "Undo cannot bring this back (" + what + "), so " + names + " decides first, and "
                + (named.size() > 1 ? "none of them is" : "they are not") + " online now"
                + (kept ? "; the request waits in " + (named.size() > 1 ? "the" : "their") + " inbox, and " + r.ticket.name() + " was told so." : "."));
    }

    /**
     * F10: what a "not yours" refusal tells the agent to relay. {@code missing}: the right in plain words;
     * {@code who_can_allow}: who could give it (names of the owners and the admins online on a private or friends
     * server; {@code ["staff"]} on a public one, whose staff are not named to strangers; nobody in single-player);
     * {@code plain}: one sentence to pass on. Never a command that grants it (a result is the agent's to read, and
     * an executable grant would be one copy away from being run).
     */
    void notYours(RpcException e, Rights r, Node node) {
        notYours(e, r, node.description(), node.defaultRole());
    }

    /**
     * The same fields for a right by effect (F5): {@code what} in plain words, {@code needed} the lowest role that holds
     * it in the world's profile.
     */
    public void notYours(RpcException e, Rights r, String what, Role needed) {
        e.detail("missing", what);
        JsonArray who = new JsonArray();
        boolean ceiling = !r.ceiling.atLeast(needed);
        String names;
        if (!Nodes.dedicated()) {
            // Single-player or LAN: the host decides (F16), unless it is the host who asks.
            String host = Nodes.hostName();
            names = host == null || (r.ticket != null && r.ticket.player().equals(Nodes.host())) ? null : host;
            if (names != null) who.add(names);
        } else if (policies.current().preset() == Policy.Preset.PUBLIC) {
            who.add("staff");
            names = "The server's staff";
        } else {
            // The agent's ceiling and floor are the owner's file, and an unverified player is a guest whatever role an
            // admin grants: only an owner can change those. Otherwise owners and the admins online.
            boolean ownerOnly = ceiling || r.ticket == null || !r.ticket.verified();
            java.util.List<String> d = Nodes.deciders(ownerOnly ? Role.OWNER : needed, r.ticket == null ? null : r.ticket.player());
            java.util.List<String> named = new java.util.ArrayList<>();
            for (String n : d) if (n != null) named.add(n);
            named.forEach(who::add);
            names = named.isEmpty() ? (d.isEmpty() ? null : "The server owner")
                    : named.size() == 1 ? named.get(0) : String.join(", ", named.subList(0, named.size() - 1)) + " or " + named.get(named.size() - 1);
            if (named.size() < d.size() && !named.isEmpty()) names += " or the server owner";
        }
        e.detail("who_can_allow", who);
        String beyond = ceiling ? "This is beyond what this game master may ever do on this server"
                : r.ticket != null ? "This is beyond " + r.ticket.name() + "'s rights here"
                : "This is beyond what the game master may do here on its own";
        String plain = beyond + " (" + what + "). "
                + (names == null ? "Nobody here can allow it." : names + " can allow it.");
        e.detail("plain", plain);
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
        if (r.effective() == Role.OWNER) return;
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
        if (effective == Role.OWNER) return null;
        // The agent too (E2.11): its own deny_in rows hold for its rules and bots.
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(effective, null, true, agent, Role.OWNER, 0);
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

    /** Whether a rule creator holds {@code node} now (the same answer a call with their ticket would get). */
    public boolean holds(String agent, java.util.UUID player, Node node) {
        Policy p = policies.current();
        return holds(new Rights(agent, p.ceiling(agent), p.floor(agent), player == null ? null
                : new Tickets.Ticket("rule", player, null, agent, 0, 0, Identity.verified(player))), node, null);
    }

    /** The node a call needs (for methods that check zones themselves). */
    public Node nodeOf(String method, JsonObject params) throws RpcException {
        return node(method, params, isBot);
    }

    /** Refuse unless the call's rights hold {@code node} (checks made inside a method, e.g. another agent's job). */
    public void require(ua.zentix.almighty.bridge.Caller caller, JsonObject params, Node node, String why) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (holds(r, node, null)) return;
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + why + ")");
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        notYours(e, r, node);
        throw e;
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
     * request (the requester's own role, whatever the agent's ceiling caps it to, as in {@code GmServer.decide}) and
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
        out.add("allowed", allowed(r));
        // E2.13: the rows behind the answer, from the same view as /almighty rights, when asked (status {rows: true}).
        if (params != null && params.get("rows") instanceof com.google.gson.JsonPrimitive p && p.isBoolean() && p.getAsBoolean()) {
            out.add("rows", ua.zentix.almighty.policy.rights.RightsView.json(table(), subject(r), str(params, "kind"), now()));
        }
        return out;
    }
}
