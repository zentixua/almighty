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
    private final Holder holder;
    private final Predicate<String> isBot;
    private Confirmations confirmations;
    private Prompter prompter = p -> {};

    public Gate(Policies policies, Tickets tickets, Holder holder, Predicate<String> isBot) {
        this.policies = policies;
        this.tickets = tickets;
        this.holder = holder;
        this.isBot = isBot;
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

    private Quotas quotas;

    /** The hourly quotas the gate charges (set by the server; none in unit tests). */
    public void quotas(Quotas quotas) {
        this.quotas = quotas;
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

    private java.util.function.Supplier<java.util.Map<String, Integer>> ownerLimits = java.util.Map::of;

    /** The world profile's {@code [limits]} (F9; legacy has none); set by the server. */
    public void ownerLimits(java.util.function.Supplier<java.util.Map<String, Integer>> limits) {
        this.ownerLimits = limits;
    }

    /**
     * As {@link #charge(String, UUID, ContentLimits.Amounts)}, and the profile's owner limits (F9): {@code explosives}
     * ({@code explosions} of the call), {@code explosive_size} ({@code size}, a mod strike's yield), {@code blocks} and
     * {@code summons}, each summed per player over a sliding 10 minutes, all or nothing with the hourly quotas. Over a
     * limit: 429 {@code limit} with the number, the window and who can raise it (the owners); never a question.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        if (quotas == null || a.none() && explosions <= 0 && size <= 0) return;
        Policy.Limits l = policies.current().limits();
        String who = requester != null ? requester.toString() : "agent:" + agent;
        java.util.List<Quotas.Charge> charges = new java.util.ArrayList<>(java.util.List.of(
                new Quotas.Charge("give.items", a.items(), Nodes.quota(requester, "give_items", l.giveItems())),
                new Quotas.Charge("build.blocks", a.blocks(), Nodes.quota(requester, "build_blocks", l.buildBlocks())),
                new Quotas.Charge("summons", a.summons(), Nodes.quota(requester, "summons", l.summons()))));
        java.util.Map<String, Integer> lim = ownerLimits.get();
        limit(charges, lim, "explosives", explosions);
        limit(charges, lim, "explosive_size", (long) Math.ceil(size));
        limit(charges, lim, "blocks", a.blocks());
        limit(charges, lim, "summons", a.summons());
        try {
            quotas.chargeAll(who, charges);
        } catch (RpcException e) {
            if (e.code().equals("limit")) {
                // Who can raise it: the owner's profile, so the owners (names to friends; nobody named on public is fine:
                // the owner is the server's).
                JsonArray names = new JsonArray();
                java.util.List<String> d = Nodes.deciders(Role.OWNER, requester);
                for (String n : d) if (n != null) names.add(n);
                e.detail("who_can_allow", names);
                String raise = names.isEmpty() ? "The server owner can raise it." : String.join(" or ", d.stream().filter(java.util.Objects::nonNull).toList()) + " can raise it.";
                e.detail("plain", new com.google.gson.JsonPrimitive(e.getMessage() + ". " + raise));
            }
            throw e;
        }
    }

    private static void limit(java.util.List<Quotas.Charge> charges, java.util.Map<String, Integer> lim, String key, long amount) {
        Integer max = lim.get(key);
        if (max != null && amount > 0) charges.add(new Quotas.Charge(key, amount, max, LIMIT_WINDOW_MS, true));
    }

    /** A parameter present and not JSON null (as {@code Args.has}). */
    static boolean has(JsonObject p, String key) {
        JsonElement e = p.get(key);
        return e != null && !e.isJsonNull();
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
            case "give" -> Node.GIVE_SELF;
            case "file", "role" -> Node.POLICY;
            default -> null;
        };
    }

    /** Allowed, but irreversible for others (or listed in confirm_first): the requester confirms the exact call. */
    /** The permission level a request's commands need beyond the requester's, or 0 (set by the server; 0 in tests). */
    public interface LevelCheck {
        int needed(Caller caller, String method, JsonObject params, Rights r) throws RpcException;
    }

    private LevelCheck levelCheck = (c, m, p, r) -> 0;

    public void levelCheck(LevelCheck check) {
        this.levelCheck = check;
    }

    /** Whether {@code ask_admin} takes a request's commands to an admin when they run (server's check; false in tests). */
    public interface AdminCheck {
        boolean asks(Caller caller, String method, JsonObject params, Rights r) throws RpcException;
    }

    private AdminCheck adminCheck = (c, m, p, r) -> false;

    public void adminCheck(AdminCheck check) {
        this.adminCheck = check;
    }

    /** Content limits of a call's commands before anyone is asked (server's check; nothing in tests). */
    public interface ContentCheck {
        void check(Caller caller, String method, JsonObject params, Rights r) throws RpcException;
    }

    private ContentCheck contentCheck = (c, m, p, r) -> {};

    private java.util.function.BooleanSupplier byEffect = () -> false;

    /**
     * Feedback F5: whether rights are decided by effect (the world's profile is not legacy). Then the gate asks no
     * requester anything: a command call is decided by effect in its own task ({@code GmServer.decide}), and a call
     * within the requester's rights runs at once (design 3.1: owners and anyone acting within their rights are never
     * asked); on legacy, {@code policy.toml} version 1 and its questions decide as before.
     */
    public void byEffect(java.util.function.BooleanSupplier byEffect) {
        this.byEffect = byEffect;
    }

    public void contentCheck(ContentCheck check) {
        this.contentCheck = check;
    }

    /** Commands beyond the content limits are refused before a question: an Allow would only meet the refusal. */
    private void contentFirst(Caller caller, String method, JsonObject params, Rights r) throws RpcException {
        if ((method.equals("command") || method.equals("function")) && r.effective() != Role.OWNER) contentCheck.check(caller, method, params, r);
    }

    /**
     * By effect (F5), the requester is still asked where the owner listed the kind in {@code [safety] confirm_first}:
     * the owner's own word, not a default question.
     */
    private boolean ownersAsk(String method, JsonObject params) {
        java.util.Set<String> first = policies.current().safety().confirmFirst();
        if (first.isEmpty()) return false;
        for (String k : Confirmations.kinds(method, params)) if (first.contains(k)) return true;
        return false;
    }

    private void requesterConfirms(Caller caller, String method, JsonObject params, Rights r, Node node, boolean decided) throws RpcException {
        if (!decided && confirmations != null && r.ticket != null && Nodes.role(r.ticket.player()) != Role.OWNER
                && Confirmations.needsRequester(method, params, r.ticket.name(), r.ticket.player(), policies.current().safety().confirmFirst())) {
            contentFirst(caller, method, params, r);
            // Lead's F1: a command the requester could not run anyway is not put to them (it would fail after Allow).
            if (method.equals("command") && !params.has(BY_EFFECT)) {
                int needs = levelCheck.needed(caller, method, params, r);
                // Above the requester's level but listed in ask_admin: not theirs to allow (Allow would fail), an
                // admin's, who reads the facts and the exact call and decides with their own rights (the command
                // method waits for them when it runs, GmServer.askAdmin), as a method above their rights does.
                if (needs > 0 && adminCheck.asks(caller, method, params, r)) {
                    // Bound to the run: if ask_admin no longer takes it then (policy reload, the player's level rose),
                    // the command is refused instead of running unconfirmed (GmServer.askAdmin).
                    params.addProperty(ADMIN_ONLY, true);
                    return;
                }
                if (needs > 0) {
                    RpcException e = new RpcException(403, "policy", "Not asked: this command needs permission level " + needs
                            + ", above what " + r.ticket.name() + " may run");
                    e.detail("needs_level", new com.google.gson.JsonPrimitive(needs));
                    throw e;
                }
            }
            // P10: a teleport to (or of) one other player is that player's to allow, not the asker's.
            String partner = Confirmations.teleportPartner(method, params, r.ticket.name());
            UUID confirmer = r.ticket.player();
            if (partner != null) {
                confirmer = Nodes.onlineId(partner);
                if (confirmer == null) throw RpcException.conflict(partner + " is offline: a teleport with them waits for their yes");
            }
            Confirmations.Pending p = confirmations.ask(Confirmations.Kind.REQUESTER, caller, method, params,
                    confirmer, node, r.ticket.player(), r.ticket.name());
            prompter.prompt(p);
            // B1: the 202 names who is asked; for a teleport with a friend that is the friend, not the requester.
            throw Confirmations.waiting(p, partner != null ? partner : r.ticket.name());
        }
    }


    /**
     * F3: a look at the ticket's own player ({@code player {name}}, {@code see {name | uuid}} naming them) needs only
     * {@link Node#OBSERVE_SELF}: a player may always have the GM look at themself (where they stand, what they hold,
     * what they see). Anything naming someone else, or no ticket, keeps {@code node}.
     */
    static Node selfScoped(String method, JsonObject p, Tickets.Ticket t, Node node) throws RpcException {
        if (t == null || node != Node.OBSERVE_PLAYERS) return node;
        boolean self = switch (method) {
            case "player" -> t.name() != null && t.name().equalsIgnoreCase(str(p, "name"));
            case "see" -> has(p, "uuid") ? t.player().toString().equalsIgnoreCase(str(p, "uuid"))
                    : t.name() != null && t.name().equalsIgnoreCase(str(p, "name")) && !has(p, "at");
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
        if (to.isJsonPrimitive()) return to.getAsString().equalsIgnoreCase(t.name());
        if (to.isJsonArray() && to.getAsJsonArray().size() == 1 && to.getAsJsonArray().get(0).isJsonPrimitive()) {
            return to.getAsJsonArray().get(0).getAsString().equalsIgnoreCase(t.name());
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

        /** Whether these rights hold {@code node}; the requester's own grant is checked by {@code holder}. */
        boolean holds(Node node, Holder holder) {
            if (!ceiling.atLeast(node.defaultRole())) return false;
            if (ticket == null) return Nodes.roleHolds(floor, node);
            return holder.holds(ticket.player(), node);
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

    /**
     * The rights a call ran with, read after it ended without touching its ticket (no handover, no agent check): the
     * shadow's view of a refused call. Null when the ticket is gone.
     */
    public Rights peekRights(Caller caller, JsonObject params) {
        Policy policy = policies.current();
        Tickets.Ticket ticket = null;
        if (params.get("for") instanceof com.google.gson.JsonPrimitive id) {
            ticket = tickets.peek(id.getAsString());
            if (ticket == null) return null;
        }
        return new Rights(caller.name(), policy.ceiling(caller.name()), policy.floor(caller.name()), ticket);
    }

    @Override
    public void check(Caller caller, String method, JsonObject params) throws RpcException {
        if (caller.agent() == null) return;
        // Only the gate sets this marker: whatever the agent sent under the name is dropped.
        params.remove(ZONE_ONLY);
        params.remove(ZONE_GRANT);
        params.remove(ADMIN_ONLY);
        params.remove(BY_EFFECT);
        Node node = node(method, params, isBot);
        if (node == null) throw new RpcException(403, "policy", "No permission node for " + method + ": refused by default");
        Rights r = rights(caller, params);
        if (method.equals("say") && replyToRequester(params, r.ticket)) node = Node.SPEAK_REPLY;
        node = selfScoped(method, params, r.ticket, node);
        boolean decided = Confirmations.running() != null;
        // F5: decided once here and carried to the method, so the gate and the run never disagree about the profile.
        boolean effect = byEffect.getAsBoolean();
        if (effect && (method.equals("command") || method.equals("function"))) params.addProperty(BY_EFFECT, true);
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
                }
            }
        }
        if (r.holds(node, holder)) {
            if (!effect || ownersAsk(method, params)) requesterConfirms(caller, method, params, r, node, decided);
            return;
        }
        // A request beyond the player's rights, where a permission plugin grants the node in some zone (the dynamic
        // context almighty:zone, plan 4.3): allowed only wholly inside such a zone; the method checks its exact box.
        if (r.ticket != null && r.ceiling.atLeast(node.defaultRole()) && ZONED.contains(method)) {
            for (Policy.Zone z : policies.current().zones().values()) {
                if (Nodes.holdsIn(r.ticket.player(), node, z.name())) {
                    // The same confirmations as a grant everywhere (confirm_first; review of #98).
                    if (!effect || ownersAsk(method, params)) requesterConfirms(caller, method, params, r, node, decided);
                    params.addProperty(ZONE_GRANT, true);
                    return;
                }
            }
        }
        // Unasked, above the floor: allowed only inside a zone where the owner lets the agent (agent_may); the method
        // checks its exact box against those zones.
        if (r.ticket == null && r.ceiling.atLeast(node.defaultRole()) && ZONED.contains(method)) {
            for (Policy.Zone z : policies.current().zones().values()) {
                if (z.agentMay().contains(node.id())) {
                    params.addProperty(ZONE_ONLY, true);
                    return;
                }
            }
        }
        // Above the requester's rights, or unasked above the agent's floor (plan 4.8 item 5, the agent's own elevation):
        // only kinds the owner listed in ask_admin may go to an admin; the rest is refused. The agent's own asks are
        // limited as a player's are (one per 10 minutes each, the hourly total shared).
        if (!decided && confirmations != null && r.ceiling.atLeast(node.defaultRole())) {
            java.util.Set<String> ask = policies.current().safety().askAdmin();
            boolean listed = false;
            for (String k : Confirmations.kinds(method, params)) if (ask.contains(k)) listed = true;
            if (listed) {
                contentFirst(caller, method, params, r);
                Confirmations.Pending p = confirmations.ask(Confirmations.Kind.ADMIN, caller, method, params, null, node,
                        r.ticket == null ? null : r.ticket.player(), r.ticket == null ? "agent " + r.agent : r.ticket.name());
                if (p.count == 1) prompter.prompt(p);
                throw Confirmations.waiting(p, "an admin");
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

    /** The world profile's {@code above_rights} (F11; any thread): "ask_owner_now", "refuse" or "policy" (legacy). */
    private java.util.function.Supplier<String> aboveRights = () -> "policy";

    public void aboveRights(java.util.function.Supplier<String> s) {
        this.aboveRights = s;
    }

    /**
     * F10, the owner's one line: on a profile whose {@code above_rights} is {@code ask_owner_now} (the friends
     * templates; never legacy v1 installs nor public), a verified player's request beyond their rights is put at once
     * to the owners online (and admins who hold the right and {@code approve}) as one private line: [Allow] runs this
     * call once with the decider's rights (the {@code ask_admin} path), [Tonight] and [Always] also give the right to
     * the requester's role (owners only; only rights up to a builder's), [Deny] quiets that right from that player
     * for the evening. The refusal stays a 403 for the agent, with {@code asked: true}, {@code asking} and the
     * {@code id} to poll. Limits are the admin asks' (one per player per 10 minutes, 20 an hour, identical asks merged) and at most six
     * such lines per decider an hour ({@code Decisions.OWNER_ASKS_PER_HOUR}); never on a public preset, never to guests.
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
        if (!"ask_owner_now".equals(aboveRights.get()) || policies.current().preset() == Policy.Preset.PUBLIC) return;
        if (needed.compareTo(Role.ADMIN) > 0 || !r.ceiling.atLeast(needed)) return;
        String plain = e.details().get("plain").getAsString();
        if (confirmations.quieted(r.ticket.player(), quietKey)) {
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            e.detail("plain", plain + " The owner already said no to this tonight.");
            return;
        }
        java.util.List<String> deciders = Nodes.onlineDeciders(node, needed, r.ticket.player());
        if (deciders.isEmpty()) return;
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
        String names = deciders.size() == 1 ? deciders.get(0)
                : String.join(", ", deciders.subList(0, deciders.size() - 1)) + " and " + deciders.get(deciders.size() - 1);
        e.detail("asked", new com.google.gson.JsonPrimitive(true));
        e.detail("asking", names);
        e.detail("id", p.id);
        e.detail("plain", plain + " Asked " + names + ".");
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
    /**
     * Set by the gate on a command or function call it let through to be decided by effect (F5; dropped from incoming
     * parameters): the method follows the gate's reading of the profile, never its own later one.
     */
    public static final String BY_EFFECT = "\u0000by_effect";
    /** Set by the gate when it skipped the requester's question because an admin must decide (dropped from incoming parameters). */
    public static final String ADMIN_ONLY = "\u0000admin_only";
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
        String denied = zoneDenies(r.effective(), node, dim, lo, hi);
        if (denied != null) throw new RpcException(403, "policy", denied);
        if (params.has(ZONE_ONLY)) {
            for (Policy.Zone z : policies.current().zones().values()) {
                if (z.agentMay().contains(node.id()) && z.holds(dim, lo, hi)) return;
            }
            throw new RpcException(403, "policy", "Not allowed: " + node.key() + " outside the zones where the agent may (agent_may)");
        }
        if (params.has(ZONE_GRANT) && r.ticket() != null) {
            for (Policy.Zone z : policies.current().zones().values()) {
                if (z.holds(dim, lo, hi) && Nodes.holdsIn(r.ticket().player(), node, z.name())) return;
            }
            throw new RpcException(403, "policy", "Not allowed: " + r.ticket().name() + " may " + node.description()
                    + " only inside the zones granted to them (almighty:zone)");
        }
    }

    /** Why a zone denies {@code node} over this box for these rights; null if none does (or for the owner). */
    public String zoneDenies(Role effective, Node node, String dim, int[] lo, int[] hi) {
        if (effective == Role.OWNER) return null;
        for (Policy.Zone z : policies.current().zones().values()) {
            if (z.denies(node) && z.meets(dim, lo, hi)) return "Zone " + z.name() + " denies " + node.key() + " here";
        }
        return null;
    }

    /** A rule creator's role now (plan 4.12): the agent's floor unasked, else the player's role under the ceiling. */
    public Role role(String agent, java.util.UUID player) {
        Policy p = policies.current();
        return player == null ? p.floor(agent) : Role.min(Nodes.role(player), p.ceiling(agent));
    }

    /** Whether a rule creator holds {@code node} now (the same answer a call with their ticket would get). */
    public boolean holds(String agent, java.util.UUID player, Node node) {
        Policy p = policies.current();
        return new Rights(agent, p.ceiling(agent), p.floor(agent), player == null ? null
                : new Tickets.Ticket("rule", player, null, agent, 0, 0, Identity.verified(player))).holds(node, holder);
    }

    /** The node a call needs (for methods that check zones themselves). */
    public Node nodeOf(String method, JsonObject params) throws RpcException {
        return node(method, params, isBot);
    }

    /** Refuse unless the call's rights hold {@code node} (checks made inside a method, e.g. another agent's job). */
    public void require(ua.zentix.almighty.bridge.Caller caller, JsonObject params, Node node, String why) throws RpcException {
        if (caller.agent() == null) return;
        Rights r = rights(caller, params);
        if (r.holds(node, holder)) return;
        RpcException e = new RpcException(403, "policy", "Not allowed: " + node.key() + " (" + why + ")");
        e.detail("node", node.key());
        e.detail("allowed", allowed(r));
        notYours(e, r, node);
        throw e;
    }

    /** The nodes these rights hold: the refusal's hint and {@code status} rights. */
    public JsonArray allowed(Rights r) {
        JsonArray out = new JsonArray();
        for (Node n : Node.values()) if (!n.playerOnly() && r.holds(n, holder)) out.add(n.key());
        return out;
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
        return out;
    }
}
