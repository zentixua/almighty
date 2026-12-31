package ua.zentix.almighty.policy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Lanes;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.platform.JsonFields;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Every bridge method, one row each: the parameters it takes, the permission node a call needs and what kind of call it is. A new method is its
 * handler ({@code Api}) and its row here; one without a row is refused. Classification only: the rights table decides
 * whether the caller holds the node ({@link Gate#check}).
 */
public final class Methods {
    private Methods() {}

    /** What kind of call a method is. */
    public enum Trait {
        /**
         * No effects on the world, whatever its parameters: no journal change, a paused agent
         * may call it.
         */
        READS,
        /** May wait for a job or a player's answer: the bridge serves it from the pool of waits. */
        WAITS,
        /** A parked poll: the pool of polls. */
        PARKS,
        /** Only ends what the caller made: a paused agent or a stopped scope may still do it, and a loop may still be cancelled. */
        CLEANS,
        /**
         * Ends something running: a mind needs no right to end what is its own, whoever's words woke it. The gate lets a
         * mind's call through and the method asks whose the target is ({@link Gate#requireEnds}).
         */
        ENDS,
        /** Passes a stopped scope's fence: undo, and moving to another scope. */
        PASSES_FENCE,
        /** Prepares, tidies up or answers: nothing the player asked for, so it makes no receipt. A call that reads makes none either. */
        NO_RECEIPT
    }

    /** The node a call's parameters need; {@code isBot}: whether a name is one of the game master's bots. */
    @FunctionalInterface
    private interface Needs {
        Node of(Args a, Predicate<String> isBot) throws RpcException;
    }

    private record Row(List<String> takes, Needs needs, Set<Trait> traits, Predicate<JsonObject> reads) {}

    private static final Set<String> FILE_WRITES = Set.of("write", "append", "edit", "undo", "purge");
    private static final Map<String, Row> ROWS = new LinkedHashMap<>();

    static {
        // Looking.
        row("status", "detail rows kind", Node.OBSERVE_WORLD, Trait.READS);
        row("players", "", Node.OBSERVE_PLAYERS, Trait.READS);
        row("player", "player", Node.OBSERVE_PLAYERS, Trait.READS);
        // Players are among entities: asking for them needs observe.players; without it any other list leaves them out, as a map does.
        row("entities", "center radius from to type where fields limit dimension wait", (a, isBot) -> {
            String type = a.string("type", null);
            return type != null && (type.equals("player") || type.equals("minecraft:player")) ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
        }, Trait.READS, Trait.WAITS);
        row("blocks", "from to properties find contents with dimension wait", Node.OBSERVE_WORLD, Trait.READS, Trait.WAITS);
        row("map", "center size from to below dimension image wait", Node.OBSERVE_WORLD, Trait.READS, Trait.WAITS);
        row("look", "from to direction dimension image wait", Node.OBSERVE_WORLD, Trait.READS, Trait.WAITS);
        // A bot's eyes are the agent's own; another player's view is theirs.
        row("see", "who eye yaw pitch dimension image width height fov distance radius sounds_ticks wait", (a, isBot) -> {
            String who = a.string("who", null);
            return who != null && !isBot.test(who) ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
        }, Trait.READS, Trait.WAITS);
        // Others' rows need observe.players: the method knows whose the rows and the place are (ApiHistory).
        row("history", "from to since until by page dimension", Node.OBSERVE_SELF, Trait.READS, Trait.WAITS);
        row("changes", "limit mine", Node.OBSERVE_WORLD, Trait.READS);
        row("audit", "limit agent method", Node.AUDIT, Trait.READS);
        row("events", "streams where after wait limit", Node.KNOWLEDGE, Trait.READS, Trait.PARKS);
        row("event.types", "query limit", Node.KNOWLEDGE, Trait.READS);
        row("pending", "id wait", Node.OBSERVE_WORLD, Trait.READS, Trait.WAITS);
        // One's own questions and refusals are for anybody; the method knows whose each is (Asked).
        row("asked", "id", Node.KNOWLEDGE, Trait.READS);
        row("withdraw", "id", Node.KNOWLEDGE, Trait.CLEANS, Trait.NO_RECEIPT);
        row("refused", "limit", Node.KNOWLEDGE, Trait.READS);
        // Building and undo.
        row("build", "ops dimension override wait", Node.BUILD, Trait.WAITS);
        // Maps nobody has yet: what places them (command) is the act its player is told of.
        row("picture", "picture wide", Node.BUILD, Trait.WAITS, Trait.NO_RECEIPT);
        row("undo", "change history override wait", Node.BUILD, Trait.WAITS, Trait.PASSES_FENCE);
        row("jobs", "detail", Node.OBSERVE_WORLD, Trait.READS);
        row("job", "id wait detail", Node.OBSERVE_WORLD, Trait.READS, Trait.WAITS);
        row("cancel", "id", Node.BUILD, Trait.ENDS, Trait.CLEANS, Trait.NO_RECEIPT);
        row("areas", "", Node.OBSERVE_WORLD, Trait.READS);
        row("area.prepare", "from to dimension ttl_seconds wait", Node.AREA, Trait.WAITS, Trait.NO_RECEIPT);
        row("area.release", "id", Node.AREA, Trait.ENDS, Trait.CLEANS, Trait.NO_RECEIPT);
        // Speaking: a reply to the requester alone needs less (MethodNodes.replyToRequester).
        row("say", "deliveries pass", Node.SPEAK_ALL, Trait.NO_RECEIPT);
        // Commands, scripts and rules.
        row("command", "commands pos dimension override", Node.COMMAND, Trait.WAITS);
        row("function", "lines args pos dimension override wait", Node.COMMAND, Trait.WAITS);
        row("script", "code path version name args wait timeout_s sync_ms", (a, isBot) -> a.has("code") || !a.has("name") ? Node.ENGINE : Node.SCRIPTS_RUN, Trait.WAITS);
        row("rules", "query detail", Node.OBSERVE_WORLD, Trait.READS);
        row("rule.add", "on when then files claim priority every limit missed budget_ms persist ttl_hours paused name", (a, isBot) -> scripted(a.raw()) ? Node.ENGINE : Node.RULES);
        row("rule.set", "on when then files claim priority every limit missed budget_ms persist ttl_hours paused name", (a, isBot) -> scripted(a.raw()) ? Node.ENGINE : Node.RULES);
        row("rule.remove", "name id", Node.RULES, Trait.ENDS, Trait.CLEANS);
        // Bots.
        row("bots", "", Node.OBSERVE_WORLD, Trait.READS);
        row("bot", "name after", Node.OBSERVE_WORLD, Trait.READS);
        row("bot.spawn", "name pos dimension yaw pitch gamemode skin marker auto_respawn", (a, isBot) -> {
            String mode = a.string("gamemode", null);
            boolean unmarked = a.has("marker") && !(a.raw().get("marker") instanceof JsonPrimitive p && p.isBoolean() && p.getAsBoolean());
            return a.has("skin") || unmarked || mode != null && Set.of("creative", "spectator").contains(mode.toLowerCase(Locale.ROOT))
                    ? Node.BOTS_ADMIN : Node.BOTS;
        }, Trait.WAITS);
        row("bot.act", "name actions replace wait", (a, isBot) -> payload(a.raw()) ? Node.BOTS_ADMIN : Node.BOTS, Trait.WAITS);
        row("bot.remove", "name", Node.BOTS, Trait.ENDS, Trait.CLEANS);
        // The game masters' files and the owner's tables (those keep their own rows and friction, under policy); each file's
        // readers and writers decide the rest. Files are the game masters' notebook, not an act for the player; a grant
        // through the owner's tables has its own receipt (Decisions.grantReceipt). It waits for a web address (Media), as a pack's files do.
        row("file", "action path text set old base readers writers subject query offset size", (a, isBot) -> table(a) ? Node.POLICY : FILE_WRITES.contains(a.string("action", "list")) ? Node.FILES_WRITE : Node.KNOWLEDGE,
                p -> !FILE_WRITES.contains(action(p, "list")), Trait.NO_RECEIPT, Trait.WAITS);
        row("role", "player role duration until", Node.POLICY);
        row("grant", "kind role until duration always", Node.POLICY);
        // One's own rights are for anybody; another's ask for observe.players (HeldRights).
        row("rights", "player given kind", Node.KNOWLEDGE, Trait.READS);
        // Listing packs is a look (reading one's files is for whoever may write them); a required pack, whose refusal
        // disconnects, is a right of its own, the owner's by default.
        row("pack", "action name files zip_base64 keep players required prompt", (a, isBot) -> "list".equals(a.string("action", null)) ? Node.OBSERVE_WORLD
                : flag(a.raw(), "required") ? Node.PACKS_REQUIRED : Node.PACKS, p -> Set.of("list", "read").contains(action(p, "")), Trait.WAITS);
        // Whose client it is: one's own is CLIENT_SELF (MethodNodes.selfScoped). A write that names nobody keeps the program's
        // players, which only the method knows: it asks again (Clients.allowed).
        row("client", "action name players code data", (a, isBot) -> switch (a.string("action", "list")) {
            case "list" -> Node.KNOWLEDGE;
            case "write" -> a.has("players") ? Node.CLIENT : Node.CLIENT_SELF;
            default -> Node.CLIENT_SELF;
        }, p -> Set.of("list", "read", "history").contains(action(p, "list")), Trait.WAITS);
        // Run once: its answer is the game master's, and nothing of it is kept to undo.
        row("client.run", "on code path version args wait", Node.CLIENT, Trait.WAITS, Trait.NO_RECEIPT);
        // One's own scopes: opening, using, listing, pausing and stopping them only orders or reduces what one does; undoing
        // them reverts changes, as undo does (each change still with the caller's own right to revert it).
        row("scopes", "name select", Node.KNOWLEDGE, Trait.READS);
        for (String m : new String[]{"scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop"}) {
            row(m, m.equals("scope.open") ? "name budget_usd" : "name", Node.KNOWLEDGE, Trait.PASSES_FENCE, Trait.NO_RECEIPT);
        }
        row("scope.undo", "name select", Node.BUILD, Trait.PASSES_FENCE);
        // The minds, and the host protocol (the host agent only, checked by the method): it moves deliveries, not the world.
        row("minds", "", Node.KNOWLEDGE, Trait.READS);
        for (String m : new String[]{"mind.open", "mind.set"}) row(m, "name brief model effort drop budget_usd ttl_hours delivery batch_s", Node.MINDS);
        row("mind.close", "name", Node.MINDS, Trait.ENDS);
        row("host.poll", "after wait", Node.KNOWLEDGE, Trait.READS, Trait.PARKS);
        for (String[] m : new String[][]{{"host.minds", ""}, {"host.session", "mind session_id"}, {"host.ack", "mind delivery reply also"},
                {"host.report", "mind tasks spend_usd busy egress"}, {"host.stopped", "mind stop"}, {"host.limit", "reason mind detail until"}}) {
            row(m[0], m[1], Node.KNOWLEDGE, Trait.READS);
        }
    }

    /** Whether a rule given so runs code: a script among its steps. */
    private static boolean scripted(com.google.gson.JsonObject a) {
        return !ua.zentix.almighty.rules.Declarative.scripts(a.get("then")).isEmpty();
    }

    /** {@code takes}: the names of its parameters, beside those every call may carry ({@link Args#EVERY}). */
    private static void row(String name, String takes, Node node, Trait... traits) {
        row(name, takes, (a, isBot) -> node, traits);
    }

    private static void row(String name, String takes, Needs needs, Trait... traits) {
        Set<Trait> all = Set.of(traits);
        row(name, takes, needs, p -> all.contains(Trait.READS), traits);
    }

    private static void row(String name, String takes, Needs needs, Predicate<JsonObject> reads, Trait... traits) {
        ROWS.put(name, new Row(takes.isEmpty() ? List.of() : List.of(takes.split(" ")), needs, Set.of(traits), reads));
    }

    /** The parameters a method takes, in the order a refusal names them; null for a method without a row. */
    public static List<String> takes(String method) {
        Row row = ROWS.get(method);
        return row == null ? null : row.takes();
    }

    /** Every method's name. */
    public static Collection<String> names() {
        return Collections.unmodifiableSet(ROWS.keySet());
    }

    /**
     * The node a call needs; null for a method without a row (refused: deny by default). Strings are read as the method
     * itself reads them: a malformed one is a 400 here too, never a 500.
     */
    public static Node node(String method, JsonObject p, Predicate<String> isBot) throws RpcException {
        Row row = ROWS.get(method);
        return row == null ? null : row.needs().of(new Args(p), isBot);
    }

    public static boolean is(String method, Trait trait) {
        Row row = ROWS.get(method);
        return row != null && row.traits().contains(trait);
    }

    /**
     * Whether a mind's call can be about the mind's own work or its own person: ending or pausing work, writing down where
     * it stands, a look at a player. The quoted words that woke it did not ask for that, so {@code for} its person is
     * no claim that they asked ({@link Gate#ownFor}); what such a call may do is decided by its target.
     */
    static boolean mindsOwn(String method, JsonObject params) {
        return is(method, Trait.ENDS) || Set.of("scope.pause", "scope.stop", "player", "see").contains(method)
                || method.equals("file") && Set.of("write", "append", "edit").contains(action(params, "list"));
    }

    /** Whether a call has no effects on the world. */
    public static boolean readOnly(String method, JsonObject params) {
        Row row = ROWS.get(method);
        return row != null && row.reads().test(params);
    }

    /** Whether a stopped scope's fence lets a method through. */
    public static boolean passesFence(String method) {
        return is(method, Trait.CLEANS) || is(method, Trait.PASSES_FENCE);
    }

    /** Which of the bridge's pools serves which method. */
    public static final Lanes LANES = new Lanes(all(Trait.PARKS), all(Trait.WAITS));

    private static Set<String> all(Trait trait) {
        return ROWS.entrySet().stream().filter(e -> e.getValue().traits().contains(trait)).map(Map.Entry::getKey).collect(Collectors.toSet());
    }

    private static String action(JsonObject p, String fallback) {
        return JsonFields.string(p, "action", fallback);
    }

    /** Whether a {@code file} call's path is one of the owner's tables. */
    private static boolean table(Args a) {
        String path;
        try {
            path = FileTree.clean(a.string("path", ""), true);
        } catch (RpcException e) {
            return false;
        }
        return !path.isEmpty() && FileTree.table(path);
    }

    /** A flag parameter, read conservatively: present and anything but {@code false} counts as set (never a 400, never under-classified). */
    private static boolean flag(JsonObject p, String key) {
        JsonElement e = p.get(key);
        return e != null && !e.isJsonNull() && !(e instanceof JsonPrimitive b && b.isBoolean() && !b.getAsBoolean());
    }

    /** Whether a program sends a mod's packet, whose doing nothing here can tell; the game's own of the menu are a click like any other ({@code bot/ClientPackets}). */
    private static boolean payload(JsonObject p) {
        return ua.zentix.almighty.flow.Flow.objects(p.get("actions")).stream().anyMatch(o -> o.has("payload")
                && !(o.get("payload") instanceof JsonPrimitive id && id.isString() && ua.zentix.almighty.bot.ClientPackets.plain(id.getAsString())));
    }
}
