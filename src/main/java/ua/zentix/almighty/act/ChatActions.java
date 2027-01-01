package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.BotPlayer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.command.UndoCommands;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.feed.FeedListeners;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.FunctionLines;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Summary;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;
import ua.zentix.almighty.world.Dims;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * Chat buttons: a call deferred to a click. A {@code say} delivery's {@code buttons} ({@code {label, call: {tool,
 * args}, ttl_minutes}}, {@link #call}) and the markup's sugar ({@link Markup}: {@code <action:tp 1 64 2>},
 * {@code <coords:…>}, {@code <action:undo>}). The server mints each one: bound to the players who received that line
 * (each may use it once), the caller that spoke and the minute it was sent; valid {@code ttl_minutes} (default
 * {@value #TTL_MS} ms). A click runs {@code /almighty act <id>}, accepted only from the player's own typing or click
 * ({@link Mc#typedBy}), and the call then runs as that player's request through {@code Dispatch} with a ticket minted
 * for the click, so the gate, the deny list (far coordinates), confirmations, receipts and the journal apply as to
 * any request; never more than its sender may do ({@link #beyondSender}). The click is a line of that player's
 * ({@code player/<p>}, type {@code click}). A new kind is one {@link Kind} entry in {@link #KINDS}.
 */
public final class ChatActions {
    /**
     * A button's default life: an hour, so a button to a person's own conversation still works when they come back to it
     * (06.12 session B10: buttons from 18:39 and 19:01 had expired at 20:36 with the old 10 minutes).
     */
    public static final long TTL_MS = 60 * 60_000;
    static final int MAX = 4096;
    /** What a button runs; the id follows. */
    public static final String COMMAND = "/almighty act ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private ChatActions() {}

    /** One kind of markup button: which arguments it takes, what it shows, what a click does. */
    interface Kind {
        boolean valid(List<String> args);

        /** Without a label of the agent's own. */
        Component label(List<String> args, String lang);

        /** Exactly what a click does, in the reader's language. */
        Component hover(List<String> args, String lang);

        /** Run for {@code player} (on the server thread); the reply goes to {@code source}. */
        void run(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source);
    }

    /**
     * A minted button. {@code call}: a deferred call's {@code {tool, args, method, params, label}}, else null and
     * {@code spec} is the markup's tag; {@code ttl}: how long it works, in ms; {@code scope}: the scope its line was said in ({@code scope/Scopes}):
     * a click acts there, a pause of it refuses clicks, a stop of it expires the button.
     */
    public record Action(String id, Markup.Spec spec, Caller caller, Set<UUID> recipients, Set<UUID> used, long created, long journalUpTo,
                         JsonObject call, long ttl, String scope) {}

    /** Teleport the clicking player: {@code x y z [dimension]}, absolute numbers only. */
    static final Kind TP = new Kind() {
        @Override
        public boolean valid(List<String> a) {
            return (a.size() == 3 || a.size() == 4) && Markup.number(a.get(0)) && Markup.number(a.get(1)) && Markup.number(a.get(2))
                    && (a.size() == 3 || Markup.dimension(a.get(3)));
        }

        @Override
        public Component label(List<String> a, String lang) {
            return GmMessages.get("almighty.markup.tp.label", lang);
        }

        @Override
        public Component hover(List<String> a, String lang) {
            return GmMessages.get("almighty.markup.tp.hover", lang, place(a, lang));
        }

        @Override
        public void run(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source) {
            List<String> a = action.spec().args();
            String xyz = String.join(" ", a.subList(0, 3));
            String dim = a.size() == 4 ? Dims.id(a.get(3)) : null;
            if (dim != null) {
                try {
                    Dims.level(source.getServer(), dim);
                } catch (RpcException e) {
                    refuse(gm, action, player, source, "no_place");
                    return;
                }
            }
            // The clicker's own request: @s of a request is the requester, the command runs as the player's own source. It
            // moves only the clicker, so the sender bound of a deferred call does not apply.
            String tp = "tp @s " + xyz;
            JsonObject params = new JsonObject();
            params.addProperty("commands", dim == null ? tp : "execute in " + dim + " run " + tp);
            request(gm, action, player, source, "command", params, null, null);
        }
    };

    /**
     * A click on a deferred call ({@code say} buttons): the call routed when the line was sent, run as the clicking player's
     * own request (their rights, their consent), bounded by what its sender may do; or, where that cannot be judged, as the sender's own
     * call ({@link #sendersOwn}).
     */
    private static void call(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source) {
        String method = action.call().get("method").getAsString();
        JsonObject params = action.call().getAsJsonObject("params").deepCopy();
        boolean own;
        Caller payer = null;
        try {
            own = sendersOwn(gm, action.caller(), player, method, params);
            RpcException beyond = own ? null : Scopes.within(action.scope(), () -> beyondSender(gm, action.caller(), source, method, params));
            if (beyond != null) throw beyond;
            if (!own && action.caller().agent() != null && gm.effectDecisions().below(action.caller(), player)) payer = action.caller();
        } catch (RpcException beyond) {
            String reason = sendersReason(beyond);
            source.sendFailure(GmMessages.get("almighty.markup." + reason, player));
            refusedClick(gm, action, player, reason, false, why(beyond));
            return;
        }
        clicked(gm, action, player);
        // What the player reads of it (its receipt, a question to them): the words they clicked, unless the call has its own.
        if (!params.has(Summary.PARAM)) params.add(Summary.PARAM, action.call().get("label"));
        request(gm, action, player, source, method, params, own ? gm.effectDecisions().ownCall(action.caller()) : null, payer);
    }

    /**
     * Whether a click only sets off the sender's own call, with the sender's rights as they are now: where whoever clicks may do more than the
     * sender, and what the call does is not read for the sender as a command is. By the clicker's rights it would do what its sender may not;
     * so it is what the sender could do without the click, and what it makes is theirs. Not the grant of a person who clicks, made or ended, which is
     * nobody's word but theirs ({@code policy/Grants}); a bot has none. Throws when the sender is no more (a mind that closed).
     */
    private static boolean sendersOwn(GmServer gm, Caller sender, ServerPlayer clicker, String method, JsonObject params) throws RpcException {
        if (sender.agent() == null || method.equals("command") || method.equals("function")) return false;
        boolean grant = !(clicker instanceof BotPlayer) && method.equals("file") && "write".equals(JsonFields.string(params, "action"))
                && Grants.isOwn(FileTree.clean(JsonFields.string(params, "path"), true), Mc.name(clicker.getGameProfile()));
        return !grant && gm.effectDecisions().below(sender, clicker);
    }

    /**
     * Why the sender could not make this call itself now (a button is never more than its sender may do), or null: by the node it needs, and a
     * command or function by all that such a call of theirs meets ({@code EffectDecisions.senderRefusal}), for everybody the sender's call would
     * be for, or unasked at its floor. An in-process sender (the server, a rule) is the owner.
     */
    public static RpcException beyondSender(GmServer gm, Caller sender, CommandSourceStack source, String method, JsonObject params) {
        if (sender.agent() == null) return null;
        try {
            Node node = gm.gate().nodeOf(method, params);
            if (node == null || !gm.gate().holds(gm.gate().rights(gm.effectDecisions().ownCall(sender), new JsonObject()), node, null)) {
                return new RpcException(403, "policy", "Not allowed: " + (node == null ? method : node.key()) + " is beyond whoever sent the button");
            }
            if (!method.equals("command") && !method.equals("function")) return null;
            // The very lines that will run: a function's with its arguments filled in and its continued lines joined.
            List<String> lines = Confirmations.commands(method, params).stream().map(FunctionLines::command).filter(java.util.Objects::nonNull).toList();
            if (lines.isEmpty()) return RpcException.badRequest("the button runs no command");
            return gm.effectDecisions().senderRefusal(sender, source, method, params, lines, source.getPlayer() instanceof ServerPlayer clicker && gm.effectDecisions().below(sender, clicker));
        } catch (RpcException e) {
            return e;
        }
    }

    /** How a refusal of what the sender may is told to whoever clicked. */
    private static String sendersReason(Throwable e) {
        int status = e instanceof RpcException r ? r.status() : 0;
        return status == 429 ? "sender_quota" : status == 409 ? "failed" : "beyond_sender";
    }

    /** The click is the player's own line: {@code player/<p>}, type {@code click}, for the caller that sent it. */
    static void clicked(GmServer gm, Action action, ServerPlayer player) {
        String name = Mc.name(player.getGameProfile());
        gm.streams().append("player/" + name, Streams.Source.player(name), event(gm, action, click(action, player)));
    }

    /** The event of a click: its label and call are the words of whoever had the button made, not the clicker's. */
    private static JsonObject event(GmServer gm, Action action, JsonObject click) {
        return Words.by(GmServer.typed("click", click), gm.lines().actors(action.caller()));
    }

    /** The click event's fields: who clicked, the button's label and call (or its markup kind), and its sender. */
    private static JsonObject click(Action action, ServerPlayer player) {
        JsonObject d = FeedListeners.who(player);
        if (action.call() != null) {
            d.addProperty("label", action.call().get("label").getAsString());
            JsonObject call = new JsonObject();
            call.add("tool", action.call().get("tool"));
            call.add("args", action.call().get("args"));
            d.add("call", call);
        } else {
            d.addProperty("label", "<action:" + action.spec().kind() + (action.spec().args().isEmpty() ? "" : " " + String.join(" ", action.spec().args())) + ">");
        }
        if (action.caller().agent() != null) d.addProperty("agent", action.caller().name());
        if (action.caller().mind() != null) d.addProperty("mind", action.caller().mind());
        return d;
    }

    /**
     * A click the server refused ({@code reason}: expired, not_yours, paused, used, beyond_sender, sender_quota, refused, refused_who,
     * refused_staff, refused_asked, no_level, failed, no_place, nothing_to_undo; of a bot's press server_bot): a {@code click} event with {@code refused} on the clicker's
     * {@code player/<p>}, an audit entry, and, for a recipient's click on a mind's button (not a second click or one
     * while its game is paused), a note on that mind's inbox,
     * so the sender learns why and can send it again (06.12 session B10: refused clicks left no trace anywhere).
     * {@code ran}: the click's call went through {@code Dispatch}, which audited its refusal; a call button's click is
     * then already on the stream ({@link #clicked}), so only the note is new. {@code why}: the refusal's own sentence, for the note.
     */
    static void refusedClick(GmServer gm, Action action, ServerPlayer player, String reason, boolean ran, String why) {
        String name = Mc.name(player.getGameProfile());
        JsonObject d = click(action, player);
        d.addProperty("refused", reason);
        d.addProperty("button", action.id());
        if (!ran || action.call() == null) {
            gm.streams().append("player/" + name, Streams.Source.player(name), event(gm, action, d));
        }
        if (!ran) gm.audit().click(name, player.getUUID(), action.caller().name(), action.caller().mind(), d.get("label").getAsString(), reason, driver(gm, player));
        String mind = action.caller().mind();
        Minds minds = gm.minds();
        // Only what the sender can act on wakes it: a second click (used) or one while its game is paused tells it nothing new.
        if (reason.equals("used") || reason.equals("paused")) return;
        if (mind == null || minds == null || !minds.isLive(mind) || !action.recipients().contains(player.getUUID())) return;
        JsonObject e = new JsonObject();
        e.addProperty("type", "note");
        e.addProperty("origin", "note");
        e.addProperty("text", name + " clicked your button \"" + d.get("label").getAsString() + "\" (" + action.id() + "), refused: " + reason
                + (reason.equals("expired") ? "; send a new one if it is still wanted" : why != null ? ": " + why : ""));
        e.add("click", d);
        // The server's words, not the player's: the clicker is named in the text and the click. The turn it wakes acts as
        // the clicker and as whoever's request minted the button (a button carries its minter; its label is their
        // work's words), so a stronger clicker never lends their rights to a weaker minter's mind.
        List<Gate.Actor> by = new ArrayList<>();
        by.add(new Gate.Actor(player.getUUID(), name));
        by.addAll(gm.lines().actors(action.caller()));
        minds.note(mind, Streams.Source.SERVER, e, by);
    }

    /** Turns a click down before anything ran: the clicker is told ({@code almighty.markup.<reason>}) and it is recorded ({@link #refusedClick}). */
    private static void refuse(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source, String reason) {
        source.sendFailure(GmMessages.get("almighty.markup." + reason, player));
        refusedClick(gm, action, player, reason, false, null);
    }

    /** Undo the newest change made for the clicking player before the button was sent (as {@code /almighty undo}). */
    static final Kind UNDO = new Kind() {
        @Override
        public boolean valid(List<String> a) {
            return a.isEmpty();
        }

        @Override
        public Component label(List<String> a, String lang) {
            return GmMessages.get("almighty.markup.undo.label", lang);
        }

        @Override
        public Component hover(List<String> a, String lang) {
            return GmMessages.get("almighty.markup.undo.hover", lang);
        }

        @Override
        public void run(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source) {
            // What was done for a bot is its maker's to take back.
            if (player instanceof BotPlayer) {
                refuse(gm, action, player, source, "nothing_to_undo");
                return;
            }
            String me = player.getUUID().toString();
            JsonArray newest = gm.journal().list(1, c -> c.get("id").getAsLong() <= action.journalUpTo()
                    && me.equals(JsonFields.string(c, "requester")) && !Journal.isUndo(c));
            JsonObject last = newest.isEmpty() ? null : newest.get(0).getAsJsonObject();
            long change = last == null || last.has("undone_by") ? 0 : last.get("id").getAsLong();
            if (change == 0) {
                refuse(gm, action, player, source, "nothing_to_undo");
                return;
            }
            UndoCommands.undo(source, (int) change, GmMessages.language(player));
        }
    };

    /** The markup's button tags: {@code <action:tp>}, {@code <action:undo>}. */
    static final Map<String, Kind> KINDS = Map.of("tp", TP, "undo", UNDO);

    private static final Map<String, Action> ACTIONS = new ConcurrentHashMap<>();
    private static volatile LongSupplier clock = System::currentTimeMillis;
    private static volatile Action newest;

    /** Replace the clock (tests: expiry); null restores the wall clock. */
    public static void clock(LongSupplier c) {
        clock = c == null ? System::currentTimeMillis : c;
    }

    /** The button minted last (tests read its id, as a click would). */
    public static Action newest() {
        return newest;
    }

    /** Mint a markup button for {@code recipients} (no one: none minted, the tag stays literal); its id. */
    static String mint(MinecraftServer server, Caller caller, Markup.Spec spec, List<UUID> recipients) {
        return mint(server, caller, spec, recipients, null, TTL_MS);
    }

    /** Mint a deferred call ({@code call}: tool, args, method, params, label) for {@code recipients}, valid {@code ttl} ms. */
    public static String mintCall(MinecraftServer server, Caller caller, JsonObject call, List<UUID> recipients, long ttl) {
        return mint(server, caller, null, recipients, call, ttl);
    }

    private static String mint(MinecraftServer server, Caller caller, Markup.Spec spec, List<UUID> recipients, JsonObject call, long ttl) {
        if (recipients.isEmpty()) return null;
        long now = clock.getAsLong();
        if (ACTIONS.size() >= MAX) {
            ACTIONS.values().removeIf(a -> a.created() + a.ttl() < now);
            while (ACTIONS.size() >= MAX) {
                ACTIONS.values().stream().min(Comparator.comparingLong(Action::created)).ifPresent(a -> ACTIONS.remove(a.id()));
            }
        }
        byte[] b = new byte[6];
        RANDOM.nextBytes(b);
        String id = HexFormat.of().formatHex(b);
        GmServer gm = GmServer.of(server);
        long upTo = 0;
        if (gm != null && gm.journal() != null) {
            JsonArray newest = gm.journal().list(1);
            if (!newest.isEmpty()) upTo = newest.get(0).getAsJsonObject().get("id").getAsLong();
        }
        Action a = new Action(id, spec, caller, Set.copyOf(recipients), ConcurrentHashMap.newKeySet(), now, upTo, call, ttl,
                gm != null ? gm.scopes().here() : null);
        ACTIONS.put(id, a);
        newest = a;
        return id;
    }

    /** {@code /almighty act <id>}: every player may type it; the server checks the button is theirs. */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("almighty");
        root.then(Commands.literal("act").then(CommandTree.argument("id", StringArgumentType.word())
                .executes(c -> act(c.getSource(), StringArgumentType.getString(c, "id")))));
        CommandTree.register(dispatcher, root);
    }

    /** Run button {@code id} for whoever clicked it; 1 if it ran (or went to a confirmation). */
    public static int act(CommandSourceStack source, String id) {
        ServerPlayer player = Mc.typedBy(source);
        GmServer gm = GmServer.of(source.getServer());
        Caller driver = gm == null ? null : driver(gm, player);
        // A bot with no program presses nothing: whose call would it be?
        if (player == null || player instanceof BotPlayer && driver == null) {
            source.sendFailure(GmMessages.get("almighty.markup.players_only", "en_us"));
            return 0;
        }
        String lang = GmMessages.language(player);
        Action action = ACTIONS.get(id.toLowerCase(Locale.ROOT));
        if (gm == null || action == null || action.created() + action.ttl() < clock.getAsLong()) {
            if (action != null) ACTIONS.remove(action.id());
            source.sendFailure(GmMessages.get("almighty.markup.expired", lang));
            if (gm != null && action != null) refusedClick(gm, action, player, "expired", false, null);
            return 0;
        }
        if (!action.recipients().contains(player.getUUID())) {
            refuse(gm, action, player, source, "not_yours");
            return 0;
        }
        // Its scope paused (scope pause): the click is refused, not used up; it works again after resume.
        if (gm.scopes().paused(action.scope())) {
            refuse(gm, action, player, source, "paused");
            return 0;
        }
        // The server needs no button, and its press would be bound by nobody.
        if (driver != null && driver.agent() == null) {
            refuse(gm, action, player, source, "server_bot");
            return 0;
        }
        if (!action.used().add(player.getUUID())) {
            refuse(gm, action, player, source, "used");
            return 0;
        }
        if (action.used().containsAll(action.recipients())) ACTIONS.remove(action.id());
        if (action.call() != null) call(gm, action, player, source);
        else KINDS.get(action.spec().kind()).run(gm, action, player, source);
        return 1;
    }

    /** Whose program moves {@code player}'s hand: null for a person, and for a bot with no program. */
    private static Caller driver(GmServer gm, ServerPlayer player) {
        Bot bot = player instanceof BotPlayer ? gm.bots().of(player) : null;
        return bot == null ? null : bot.caller();
    }

    /**
     * The call of a bot's press: its driver's own, as if they made it directly, so nobody gets by a press what they are refused. The bot is
     * only the body: a command runs as it and where it is, by the {@code execute as} its driver would write, and is judged as that. Whom it is for
     * is fixed as a script's is ({@link Caller#acts}): the program may outlive the ticket it was asked with. It has no ticket of a
     * click, so it is nobody's consent ({@code policy/Grants}).
     */
    private static Caller pressed(GmServer gm, Caller driver, ServerPlayer bot, String method, JsonObject params) {
        params.remove("for");
        if (method.equals("command") || method.equals("function")) {
            JsonArray lines = new JsonArray();
            for (String line : Confirmations.commands(method, params)) {
                String command = FunctionLines.command(line);
                if (command != null) lines.add("execute as " + Mc.name(bot.getGameProfile()) + " at @s run " + CommandWalk.unslash(command));
            }
            params.add(method.equals("command") ? "commands" : "lines", lines);
            params.remove("args");
        }
        return gm.effectDecisions().ownCall(driver);
    }

    /**
     * Call {@code method} for {@code player}, as the agent that sent the button, with a ticket for this click; {@code own}: as this call of the
     * sender's instead, without one, as a bot's press is its driver's. {@code payer}: whose quotas a command takes from in place of the clicker's, or null.
     */
    static void request(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source, String method, JsonObject params, Caller own, Caller payer) {
        String lang = GmMessages.language(player);
        // The click is the sender's call for this player (an in-process sender's, the server's own line, as the server).
        // Not the say's own requester: Dispatch takes the requester from this click's ticket (receipts, journal, refusals).
        Caller driver = driver(gm, player);
        boolean press = own == null && driver != null;
        Caller caller = (own != null ? own : press ? pressed(gm, driver, player, method, params)
                : new Caller(action.caller().agent(), action.caller().standing() ? Caller.INTERNAL.address() : action.caller().address(), null, action.caller().mind())).paidBy(payer);
        Tickets.Ticket t = own != null || press ? null : gm.tickets().mint(Tickets.newId(), player.getUUID(), Mc.name(player.getGameProfile()),
                caller.name(), 0, Identity.verified(player.getUUID()));
        if (t != null) {
            // The click is the player's own act, for exactly this call: a grant it writes is their consent (policy/Grants).
            gm.tickets().own(t.id(), caller.mind(), params);
            params.addProperty("for", t.id());
        } else {
            gm.audit().click(Mc.name(player.getGameProfile()), player.getUUID(), action.caller().name(), action.caller().mind(),
                    click(action, player).get("label").getAsString(), null, driver);
        }
        MinecraftServer server = source.getServer();
        try {
            // The click acts in the scope its button was minted in, so what it makes joins that game, not the agent's current one;
            // a bot's press in its program's.
            Scopes.within(press ? gm.bots().of(player).programScope() : action.scope(), () -> gm.dispatch().invoke(caller, method, params)).whenComplete((result, error) -> server.execute(() -> {
                Throwable cause = error instanceof CompletionException c && c.getCause() != null ? c.getCause() : error;
                // The ticket was for this one call (the agent can read it in the audit): it ends with the call, except
                // while the call waits for a confirmation, which runs it later with the same ticket.
                if (t != null && !(cause instanceof RpcException r && r.status() == 202)) gm.tickets().forget(t.id());
                if (cause != null) {
                    String why = refused(cause, source, lang, own != null);
                    if (why != null) refusedClick(gm, action, player, why, true, why(cause));
                } else if (Decisions.failed(result)) {
                    boolean level = result instanceof JsonArray list && list.size() > 0 && list.get(0).getAsJsonObject().has("needs_level");
                    source.sendFailure(GmMessages.get(level ? "almighty.markup.no_level" : "almighty.markup.failed", lang));
                    refusedClick(gm, action, player, level ? "no_level" : "failed", true, null);
                }
                // Somebody else's call answers them; whoever clicked hears that it was done, and has nothing of it to undo.
                else if (t == null) gm.receipts().clicked(Tickets.newId(), player.getUUID(), method, params, gm.dispatch().readOnly(method, params) ? null : result, 0);
                // Done: the server's receipt says so (one line, as for any request); of an undo also what it left, as [Undo] does.
                else if (method.equals("undo") && result instanceof JsonObject undone && params.has("change")) {
                    UndoCommands.tellLeft(source, lang, undone);
                }
            }));
        } catch (RpcException | RuntimeException e) {
            if (t != null && !(e instanceof RpcException r && r.status() == 202)) gm.tickets().forget(t.id());
            String why = refused(e, source, lang, own != null);
            if (why != null) refusedClick(gm, action, player, why, true, why(e));
        }
    }

    /** A refusal's own sentence: its {@code plain}, else its message; null for any other failure. */
    private static String why(Throwable e) {
        if (!(e instanceof RpcException r) || r.status() == 202) return null;
        return r.details() != null && r.details().get("plain") instanceof JsonPrimitive p ? p.getAsString() : r.getMessage();
    }

    /**
     * Tell the clicker why their click did not run; the reason's key, or null while it waits for a confirmation. {@code senders}: it was the
     * sender's own call ({@link #sendersOwn}), so it is the sender who may not, or whom the server asks.
     */
    private static String refused(Throwable e, CommandSourceStack source, String lang, boolean senders) {
        // Waiting for a confirmation: the server's own question is already on its way, here to somebody else.
        if (e instanceof RpcException r && r.status() == 202) {
            if ((senders || source.getPlayer() instanceof BotPlayer) && r.details() != null && r.details().get("asking") instanceof JsonPrimitive who) {
                source.sendSystemMessage(GmMessages.get("almighty.markup.waits", lang, who.getAsString()));
            }
            return null;
        }
        // Whoever drives a bot reads the refusal as their own call would have it.
        if (source.getPlayer() instanceof BotPlayer && why(e) instanceof String words) {
            source.sendFailure(Component.literal(words));
            return "refused";
        }
        boolean policy = e instanceof RpcException r && (r.status() == 403 || r.status() == 423 || r.status() == 429);
        if (senders) {
            String reason = policy ? sendersReason(e) : "failed";
            source.sendFailure(GmMessages.get("almighty.markup." + reason, lang));
            return reason;
        }
        // A refusal without details (a deny-list or zone refusal) is told plainly, never an error of its own.
        JsonObject d = e instanceof RpcException r && r.details() != null ? r.details() : new JsonObject();
        // A right the clicker lacks: who could allow it, in one line (the refusal's own who_can_allow); when the
        // server already put it to them (the owner's line), that they were asked.
        if (e instanceof RpcException r && r.status() == 403 && d.get("asking") instanceof JsonPrimitive asking
                && d.get("asked") instanceof JsonPrimitive asked && asked.getAsBoolean()) {
            source.sendFailure(GmMessages.get("almighty.markup.refused_asked", lang, asking.getAsString()));
            return "refused_asked";
        }
        if (e instanceof RpcException r && r.status() == 403 && d.get("who_can_allow") instanceof JsonArray who && !who.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (var n : who) names.add(n.getAsString());
            source.sendFailure(names.equals(List.of("staff")) ? GmMessages.get("almighty.markup.refused_staff", lang)
                    : GmMessages.get("almighty.markup.refused_who", lang, String.join(", ", names)));
            return names.equals(List.of("staff")) ? "refused_staff" : "refused_who";
        }
        MutableComponent line = GmMessages.get(policy ? "almighty.markup.refused" : "almighty.markup.failed", lang).copy();
        // Nobody can allow it: the refusal's own sentence, which names the way.
        String plain = d.has("hard") ? why(e) : null;
        source.sendFailure(plain == null ? line : line.append(" " + plain));
        return policy ? "refused" : "failed";
    }

    /** "120 64 -40" or "120 64 -40 in the Nether", in the reader's language. */
    static Component place(List<String> a, String lang) {
        String xyz = String.join(" ", a.subList(0, 3));
        if (a.size() < 4) return Component.literal(xyz);
        String dim = a.get(3).startsWith("minecraft:") ? a.get(3).substring("minecraft:".length()) : a.get(3);
        Component where = switch (dim) {
            case "overworld", "the_nether", "the_end" -> GmMessages.get("almighty.markup.dim." + dim, lang);
            default -> Component.literal(dim);
        };
        return GmMessages.get("almighty.markup.place_in", lang, xyz, where);
    }

    /** Live buttons by id, with the scope each was minted in (a scope's list). */
    public static Map<String, String> scoped() {
        long now = clock.getAsLong();
        Map<String, String> out = new LinkedHashMap<>();
        for (Action a : ACTIONS.values()) if (a.scope() != null && a.created() + a.ttl() >= now) out.put(a.id(), a.scope());
        return out;
    }

    /** A scope's stop: its buttons expire now (a click says so); their ids. */
    public static List<String> expireIn(Predicate<String> in) {
        List<String> ids = new ArrayList<>();
        for (Action a : List.copyOf(ACTIONS.values())) {
            if (in.test(a.scope()) && ACTIONS.remove(a.id()) != null) ids.add(a.id());
        }
        return ids;
    }

    /** Forget every button (tests; otherwise buttons end by their time). */
    public static void clear() {
        ACTIONS.clear();
    }

    static int size() {
        return ACTIONS.size();
    }
}
