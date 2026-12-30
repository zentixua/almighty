package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Tickets;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Chat buttons: a call deferred to a click. A {@code say} delivery's {@code buttons} ({@code {label, call: {tool,
 * args}, ttl_minutes}}, {@link #CALL}) and the markup's sugar ({@link Markup}: {@code <action:tp 1 64 2>},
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

    /** One kind of button: which arguments it takes, what it shows, what a click does. */
    public interface Kind {
        boolean valid(List<String> args);

        /** Without a label of the agent's own. */
        Component label(List<String> args, String lang);

        /** Exactly what a click does, in the reader's language. */
        Component hover(List<String> args, String lang);

        /** Run for {@code player} (on the server thread); the reply goes to {@code source}. */
        void run(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source);
    }

    /**
     * A minted button. {@code call}: a deferred call's {@code {tool, args, method, params, label}} (null for the markup
     * kinds); {@code ttl}: how long it works, in ms; {@code scope}: the scope its line was said in ({@code scope/Scopes}):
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
            String lang = GmMessages.language(player);
            String xyz = String.join(" ", a.subList(0, 3));
            String dim = a.size() == 4 ? ua.zentix.almighty.world.Dims.id(a.get(3)) : null;
            if (dim != null) {
                try {
                    ua.zentix.almighty.world.Dims.level(source.getServer(), dim);
                } catch (RpcException e) {
                    source.sendFailure(GmMessages.get("almighty.markup.no_place", lang));
                    refusedClick(gm, action, player, "no_place", false, null);
                    return;
                }
            }
            // Sugar for a run button (E2.15): @s of a request is the requester, the command runs as the player's own source.
            String tp = "tp @s " + xyz;
            runCommand(gm, action, player, source, dim == null ? tp : "execute in " + dim + " run " + tp);
        }
    };

    /**
     * A tp button's own command, the clicker's request: it moves only the clicker, so the sender bound of a deferred
     * call does not apply (sugar for {@code {tool: "command", args: {commands: ["tp @s x y z"]}}} without it).
     */
    static void runCommand(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source, String command) {
        JsonObject params = new JsonObject();
        params.addProperty("commands", command);
        request(gm, action, player, source, "command", params);
    }

    /**
     * A deferred call ({@code say} buttons; E2.15's one lever, generalized from one command to any tool call): the call
     * routed when the line was sent, run as the clicking player's own request (their rights, their consent), bounded by
     * what its sender may do.
     */
    static final Kind CALL = new Kind() {
        @Override
        public boolean valid(List<String> args) {
            return false;
        }

        @Override
        public Component label(List<String> args, String lang) {
            return Component.empty();
        }

        @Override
        public Component hover(List<String> args, String lang) {
            return Component.empty();
        }

        @Override
        public void run(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source) {
            String lang = GmMessages.language(player);
            String method = action.call().get("method").getAsString();
            JsonObject params = action.call().getAsJsonObject("params").deepCopy();
            if (beyondSender(gm, action.caller(), source, method, params)) {
                source.sendFailure(GmMessages.get("almighty.markup.beyond_sender", lang));
                refusedClick(gm, action, player, "beyond_sender", false, null);
                return;
            }
            clicked(gm, action, player);
            // What the player reads of it (its receipt, a question to them): the words they clicked, unless the call has its own.
            if (!params.has(ua.zentix.almighty.policy.Summary.PARAM)) params.add(ua.zentix.almighty.policy.Summary.PARAM, action.call().get("label"));
            request(gm, action, player, source, method, params);
        }
    };

    /**
     * Whether the sender could not make this call itself now (a button is never more than its sender may do): a
     * command or function by its own decision ({@code EffectDecisions.senderRefusal}: forgery, content limits, kinds,
     * level, mod commands at its own level), any other method by the node it needs, for the player the sender spoke
     * for or unasked at its floor. An in-process sender (the server, a rule) is the owner.
     */
    public static boolean beyondSender(GmServer gm, Caller sender, CommandSourceStack source, String method, JsonObject params) {
        if (sender.agent() == null) return false;
        if (method.equals("command") || method.equals("function")) {
            List<String> commands = new java.util.ArrayList<>();
            JsonElement c = method.equals("command") ? params.get("commands") : params.get("lines");
            if (c instanceof JsonArray list) for (JsonElement e : list) commands.add(e.getAsString());
            else if (c != null && c.isJsonPrimitive()) commands.add(c.getAsString());
            for (String command : commands) {
                if (gm.effectDecisions().senderRefusal(sender, source, ua.zentix.almighty.policy.CommandWalk.unslash(command.strip())) != null) return true;
            }
            return commands.isEmpty();
        }
        try {
            ua.zentix.almighty.policy.Node node = gm.gate().nodeOf(method, params);
            // A mind's button carries the whole request it was made for, every one of whom bounds it.
            if (sender.acts() != null) return node == null || !gm.gate().holds(gm.gate().rights(sender, new JsonObject()), node, null);
            return node == null || !gm.gate().holds(sender.name(), sender.requester(), node, sender.mind());
        } catch (RpcException e) {
            return true;
        }
    }

    /** The click is the player's own line (C3): {@code player/<p>}, type {@code click}, for the caller that sent it. */
    static void clicked(GmServer gm, Action action, ServerPlayer player) {
        String name = Mc.name(player.getGameProfile());
        gm.streams().append("player/" + name, ua.zentix.almighty.stream.Streams.Source.player(name), pressed(gm, action, click(action, player)));
    }

    /** The event of a click: its label and call are the words of whoever had the button made, not the clicker's. */
    private static JsonObject pressed(GmServer gm, Action action, JsonObject click) {
        return ua.zentix.almighty.stream.Words.by(GmServer.typed("click", click), gm.lines().actors(action.caller()));
    }

    /** The click event's fields: who clicked, the button's label and call (or its markup kind), and its sender. */
    private static JsonObject click(Action action, ServerPlayer player) {
        JsonObject d = ua.zentix.almighty.feed.FeedListeners.who(player);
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
     * A click the server refused ({@code reason}: expired, not_yours, paused, used, beyond_sender, refused, refused_who,
     * refused_staff, refused_asked, no_level, failed, no_place, nothing_to_undo): a {@code click} event with {@code refused} on the clicker's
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
            gm.streams().append("player/" + name, ua.zentix.almighty.stream.Streams.Source.player(name), pressed(gm, action, d));
        }
        if (!ran) gm.audit().click(name, player.getUUID(), action.caller().name(), action.caller().mind(), d.get("label").getAsString(), reason);
        String mind = action.caller().mind();
        ua.zentix.almighty.mind.Minds minds = gm.minds();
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
        // the clicker and as whoever's request minted the button (P1: a button carries its minter; its label is their
        // work's words), so a stronger clicker never lends their rights to a weaker minter's mind.
        java.util.List<ua.zentix.almighty.policy.Gate.Actor> by = new java.util.ArrayList<>();
        by.add(new ua.zentix.almighty.policy.Gate.Actor(player.getUUID(), name));
        by.addAll(gm.lines().actors(action.caller()));
        minds.note(mind, ua.zentix.almighty.stream.Streams.Source.SERVER, e, by);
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
            String me = player.getUUID().toString();
            long change = 0;
            for (JsonElement e : gm.journal().list(1000)) {
                JsonObject c = e.getAsJsonObject();
                if (c.get("id").getAsLong() > action.journalUpTo()) continue;
                if (c.has("requester") && c.get("requester").getAsString().equals(me) && !ua.zentix.almighty.audit.Journal.isUndo(c)) {
                    if (!c.has("undone_by")) change = c.get("id").getAsLong();
                    break;
                }
            }
            if (change == 0) {
                source.sendFailure(GmMessages.get("almighty.markup.nothing_to_undo", GmMessages.language(player)));
                refusedClick(gm, action, player, "nothing_to_undo", false, null);
                return;
            }
            ua.zentix.almighty.command.UndoCommands.undo(source, (int) change, GmMessages.language(player));
        }
    };

    /** The markup's tags ({@code <action:tp>}, {@code <action:undo>}) and the deferred call of a delivery's buttons. */
    public static final Map<String, Kind> KINDS = Map.of("tp", TP, "undo", UNDO, "call", CALL);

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
        return mint(server, caller, new Markup.Spec("call", List.of()), recipients, call, ttl);
    }

    private static String mint(MinecraftServer server, Caller caller, Markup.Spec spec, List<UUID> recipients, JsonObject call, long ttl) {
        if (recipients.isEmpty()) return null;
        long now = clock.getAsLong();
        if (ACTIONS.size() >= MAX) {
            ACTIONS.values().removeIf(a -> a.created() + a.ttl() < now);
            while (ACTIONS.size() >= MAX) {
                ACTIONS.values().stream().min(java.util.Comparator.comparingLong(Action::created)).ifPresent(a -> ACTIONS.remove(a.id()));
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
    public static void register(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("almighty");
        root.then(Commands.literal("act").then(ua.zentix.almighty.platform.CommandTree.argument("id", StringArgumentType.word())
                .executes(c -> act(c.getSource(), StringArgumentType.getString(c, "id")))));
        ua.zentix.almighty.platform.CommandTree.register(dispatcher, root);
    }

    /** Run button {@code id} for whoever clicked it; 1 if it ran (or went to a confirmation). */
    public static int act(CommandSourceStack source, String id) {
        ServerPlayer player = Mc.typedBy(source);
        if (player == null) {
            source.sendFailure(GmMessages.get("almighty.markup.players_only", "en_us"));
            return 0;
        }
        String lang = GmMessages.language(player);
        GmServer gm = GmServer.of(source.getServer());
        Action action = ACTIONS.get(id.toLowerCase(java.util.Locale.ROOT));
        if (gm == null || action == null || action.created() + action.ttl() < clock.getAsLong()) {
            if (action != null) ACTIONS.remove(action.id());
            source.sendFailure(GmMessages.get("almighty.markup.expired", lang));
            if (gm != null && action != null) refusedClick(gm, action, player, "expired", false, null);
            return 0;
        }
        if (!action.recipients().contains(player.getUUID())) {
            source.sendFailure(GmMessages.get("almighty.markup.not_yours", lang));
            refusedClick(gm, action, player, "not_yours", false, null);
            return 0;
        }
        // Its scope paused (scope pause): the click is refused, not used up; it works again after resume.
        if (gm.scopes().paused(action.scope())) {
            source.sendFailure(GmMessages.get("almighty.markup.paused", lang));
            refusedClick(gm, action, player, "paused", false, null);
            return 0;
        }
        if (!action.used().add(player.getUUID())) {
            source.sendFailure(GmMessages.get("almighty.markup.used", lang));
            refusedClick(gm, action, player, "used", false, null);
            return 0;
        }
        if (action.used().containsAll(action.recipients())) ACTIONS.remove(action.id());
        KINDS.get(action.spec().kind()).run(gm, action, player, source);
        return 1;
    }

    /** Call {@code method} for {@code player}, as the agent that sent the button, with a ticket for this click. */
    static void request(GmServer gm, Action action, ServerPlayer player, CommandSourceStack source, String method, JsonObject params) {
        String lang = GmMessages.language(player);
        // The click is the sender's call for this player (an in-process sender's, the server's own line, as the server).
        // Not the say's own requester: Dispatch takes the requester from this click's ticket (receipts, journal, refusals).
        Caller caller = new Caller(action.caller().agent(), action.caller().address(), null, null, action.caller().mind());
        Tickets.Ticket t = gm.tickets().mint(Tickets.newId(), player.getUUID(), Mc.name(player.getGameProfile()),
                caller.name(), 0, Identity.verified(player.getUUID()));
        // The click is the player's own act, for exactly this call: a grant it writes is their consent (policy/Grants).
        gm.tickets().own(t.id(), caller.mind(), params);
        params.addProperty("for", t.id());
        MinecraftServer server = source.getServer();
        try {
            // The click acts in the scope its button was minted in, so what it makes joins that game, not the agent's current one.
            ua.zentix.almighty.scope.Scopes.within(action.scope(), () -> gm.dispatch().invoke(caller, method, params)).whenComplete((result, error) -> server.execute(() -> {
                Throwable cause = error instanceof CompletionException c && c.getCause() != null ? c.getCause() : error;
                // The ticket was for this one call (the agent can read it in the audit): it ends with the call, except
                // while the call waits for a confirmation, which runs it later with the same ticket.
                if (!(cause instanceof RpcException r && r.status() == 202)) gm.tickets().forget(t.id());
                if (cause != null) {
                    String why = refused(cause, source, lang);
                    if (why != null) refusedClick(gm, action, player, why, true, why(cause));
                } else if (ua.zentix.almighty.policy.Decisions.failed(result)) {
                    boolean level = result instanceof JsonArray list && list.size() > 0 && list.get(0).getAsJsonObject().has("needs_level");
                    source.sendFailure(GmMessages.get(level ? "almighty.markup.no_level" : "almighty.markup.failed", lang));
                    refusedClick(gm, action, player, level ? "no_level" : "failed", true, null);
                }
                // Done: the server's receipt says so (one line, as for any request); of an undo also what it left, as [Undo] does.
                else if (method.equals("undo") && result instanceof JsonObject undone && params.has("change")) {
                    ua.zentix.almighty.command.UndoCommands.tellLeft(source, lang, undone);
                }
            }));
        } catch (RpcException | RuntimeException e) {
            if (!(e instanceof RpcException r && r.status() == 202)) gm.tickets().forget(t.id());
            String why = refused(e, source, lang);
            if (why != null) refusedClick(gm, action, player, why, true, why(e));
        }
    }

    /** A refusal's own sentence: its {@code plain}, else its message; null for any other failure. */
    private static String why(Throwable e) {
        if (!(e instanceof RpcException r) || r.status() == 202) return null;
        return r.details() != null && r.details().get("plain") instanceof com.google.gson.JsonPrimitive p ? p.getAsString() : r.getMessage();
    }

    /** Tell the clicker why their click did not run; the reason's key, or null while it waits for a confirmation. */
    private static String refused(Throwable e, CommandSourceStack source, String lang) {
        // Waiting for a confirmation: the server's own question is already on its way.
        if (e instanceof RpcException r && r.status() == 202) return null;
        boolean policy = e instanceof RpcException r && (r.status() == 403 || r.status() == 423 || r.status() == 429);
        // A refusal without details (a deny-list or zone refusal) is told plainly, never an error of its own.
        com.google.gson.JsonObject d = e instanceof RpcException r && r.details() != null ? r.details() : new com.google.gson.JsonObject();
        // A right the clicker lacks: who could allow it, in one line (the refusal's own who_can_allow, E0.7); when the
        // server already put it to them (F10's owner line), that they were asked.
        if (e instanceof RpcException r && r.status() == 403 && d.get("asking") instanceof com.google.gson.JsonPrimitive asking
                && d.get("asked") instanceof com.google.gson.JsonPrimitive asked && asked.getAsBoolean()) {
            source.sendFailure(GmMessages.get("almighty.markup.refused_asked", lang, asking.getAsString()));
            return "refused_asked";
        }
        if (e instanceof RpcException r && r.status() == 403 && d.get("who_can_allow") instanceof JsonArray who && !who.isEmpty()) {
            List<String> names = new java.util.ArrayList<>();
            for (var n : who) names.add(n.getAsString());
            source.sendFailure(names.equals(List.of("staff")) ? GmMessages.get("almighty.markup.refused_staff", lang)
                    : GmMessages.get("almighty.markup.refused_who", lang, String.join(", ", names)));
            return names.equals(List.of("staff")) ? "refused_staff" : "refused_who";
        }
        net.minecraft.network.chat.MutableComponent line = GmMessages.get(policy ? "almighty.markup.refused" : "almighty.markup.failed", lang).copy();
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
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Action a : ACTIONS.values()) if (a.scope() != null && a.created() + a.ttl() >= now) out.put(a.id(), a.scope());
        return out;
    }

    /** A scope's stop: its buttons expire now (a click says so); their ids. */
    public static List<String> expireIn(java.util.function.Predicate<String> in) {
        List<String> ids = new java.util.ArrayList<>();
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
