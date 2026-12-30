package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The permission node a bridge method needs, read from its parameters (deny by default: none for an unknown method),
 * and the narrower nodes of a look at oneself and a reply to the requester alone. Classification only: the rights table
 * decides whether the caller holds the node ({@link Gate#check}).
 */
public final class MethodNodes {
    private MethodNodes() {}

    /** A flag parameter, read conservatively: present and anything but {@code false} counts as set (never a 400, never under-classified). */
    private static boolean bool(JsonObject p, String key) {
        JsonElement e = p.get(key);
        if (e == null || e.isJsonNull()) return false;
        return !(e.isJsonPrimitive() && e.getAsJsonPrimitive().isBoolean() && !e.getAsBoolean());
    }

    /**
     * The node a call needs; null for a method without one (refused: deny by default). {@code say} starts at
     * {@code speak.all}: only a reply to the requester alone, checked with the rights ({@link #check}), needs less.
     */
    public static Node node(String method, JsonObject p, Predicate<String> isBot) throws RpcException {
        // Strings as the method itself reads them: a malformed one is a 400 here too, never a 500.
        Args a = new Args(p);
        return switch (method) {
            case "status", "map", "look", "blocks", "ships", "jobs", "job", "areas", "bots", "bot", "rules", "pending", "changes" -> Node.OBSERVE_WORLD;
            case "entities" -> {
                // Players are among entities: listing them needs observe.players unless the call asks for another type.
                String type = a.string("type", null);
                yield type == null || type.equals("player") || type.equals("minecraft:player") ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
            }
            case "see" -> {
                String name = a.string("name", null);
                // A bot's eyes are the agent's own; another player's view is theirs.
                yield (name != null && !isBot.test(name)) || a.has("uuid") ? Node.OBSERVE_PLAYERS : Node.OBSERVE_WORLD;
            }
            case "players", "player" -> Node.OBSERVE_PLAYERS;
            // Others' rows need observe.players: the method knows whose the rows and the place are (ApiHistory).
            case "history" -> Node.OBSERVE_SELF;
            case "events", "event.types" -> Node.KNOWLEDGE;
            // gm-sessions C5: the host protocol (the host agent only, checked by the method) moves deliveries, not the world.
            case "host.poll", "host.minds", "host.session", "host.ack", "host.report", "host.stopped", "host.limit", "minds" -> Node.KNOWLEDGE;
            case "mind.open", "mind.set", "mind.close" -> Node.MINDS;
            case "say" -> Node.SPEAK_ALL;
            case "build", "undo", "cancel" -> Node.BUILD;
            case "area.prepare", "area.release" -> Node.AREA;
            case "command", "function" -> Node.COMMAND;
            case "script" -> a.has("code") || !a.has("name") ? Node.ENGINE : Node.SCRIPTS_RUN;
            case "rule.add" -> a.has("script") ? Node.ENGINE : Node.RULES;
            case "rule.remove" -> Node.RULES;
            case "bot.spawn" -> {
                String mode = a.string("gamemode", null);
                boolean unmarked = a.has("marker") && !(p.get("marker").isJsonPrimitive() && p.get("marker").getAsJsonPrimitive().isBoolean()
                        && p.get("marker").getAsBoolean());
                yield a.has("skin") || unmarked || mode != null && Set.of("creative", "spectator").contains(mode.toLowerCase(Locale.ROOT))
                        ? Node.BOTS_ADMIN : Node.BOTS;
            }
            case "bot.act" -> payload(p) ? Node.BOTS_ADMIN : Node.BOTS;
            case "bot.remove" -> Node.BOTS;
            case "audit" -> Node.AUDIT;
            // One's own scopes: opening, using, listing, pausing and stopping them only orders or reduces what one does;
            // undoing them reverts changes, as undo does (each change still with the caller's own right to revert it).
            case "scopes", "scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop" -> Node.KNOWLEDGE;
            case "scope.undo" -> Node.BUILD;
            case "file" -> {
                // WP5: the owner's tables keep their own rows and friction (ConfigFiles, under policy); the game masters' files
                // is read with knowledge and changed with files.write, each file's readers and writers deciding the rest.
                String path;
                try {
                    path = FileTree.clean(a.string("path", ""), true);
                } catch (RpcException e) {
                    path = "";
                }
                if (!path.isEmpty() && FileTree.table(path)) yield Node.POLICY;
                yield Set.of("write", "append", "undo", "purge").contains(a.string("action", "list")) ? Node.FILES_WRITE : Node.KNOWLEDGE;
            }
            case "role", "grant" -> Node.POLICY;
            // E6.6: listing packs is a look (reading one's files is for whoever may write them); a required pack (declining disconnects) is its own, the owner's by default.
            case "pack" -> {
                String action = a.string("action", null);
                yield "list".equals(action) ? Node.OBSERVE_WORLD : bool(p, "required") ? Node.PACKS_REQUIRED : Node.PACKS;
            }
            // Whose client it is: one's own is CLIENT_SELF (selfScoped). A write that names nobody keeps the program's players,
            // which only the method knows: it asks again (Clients.allowed).
            case "client" -> switch (a.string("action", "list")) {
                case "list" -> Node.KNOWLEDGE;
                case "write" -> a.has("players") ? Node.CLIENT : Node.CLIENT_SELF;
                default -> Node.CLIENT_SELF;
            };
            case "client.run" -> Node.CLIENT;
            default -> null;
        };
    }

    /**
     * F3: a look at the ticket's own player ({@code player {name}}, {@code see {name | uuid}} naming them) needs only
     * {@link Node#OBSERVE_SELF}: a player may always have the GM look at themself (where they stand, what they hold,
     * what they see), and a program on their own client {@link Node#CLIENT_SELF}. Anything naming someone else, or no ticket, keeps {@code node}.
     */
    static Node selfScoped(String method, JsonObject p, Tickets.Ticket t, Node node) throws RpcException {
        if (t == null) return node;
        Args a = new Args(p);
        if (node == Node.CLIENT) {
            List<String> whose = method.equals("client.run") ? List.of(a.string("player", ""))
                    : p.get("players") instanceof JsonArray ? a.strings("players") : List.of();
            return !whose.isEmpty() && whose.stream().allMatch(n -> Nodes.isSelf(t.player(), t.name(), n)) ? Node.CLIENT_SELF : node;
        }
        if (node != Node.OBSERVE_PLAYERS) return node;
        boolean self = switch (method) {
            case "player" -> Nodes.isSelf(t.player(), t.name(), a.string("name", null));
            case "see" -> a.has("uuid") ? t.player().toString().equalsIgnoreCase(a.string("uuid", null))
                    : Nodes.isSelf(t.player(), t.name(), a.string("name", null)) && !a.has("at");
            default -> false;
        };
        return self ? Node.OBSERVE_SELF : node;
    }

    /**
     * A private reply to the requester alone: every delivery of the {@code say} is a chat or actionbar line to
     * {@code to/<requester>}, or a note to a mind ({@code mind/<name>}: no person reads it). The only {@code say}
     * below {@code speak.all}; any other audience (another player, a selector, everyone, a connector) needs it. A
     * rule's say is classified apart and more narrowly ({@code Declarative.speaksToAll}: chat only), on purpose.
     */
    static boolean replyToRequester(JsonObject p, Tickets.Ticket t) {
        if (t == null || !(p.get("deliveries") instanceof JsonArray list) || list.isEmpty()) return false;
        for (JsonElement e : list) {
            if (!(e instanceof JsonObject d) || !(d.get("to") instanceof JsonPrimitive to) || !to.isString()) return false;
            String address = to.getAsString();
            if (address.startsWith("mind/")) continue;
            String style = d.get("style") instanceof JsonPrimitive s && s.isString() ? s.getAsString().toLowerCase(Locale.ROOT) : "chat";
            if (!Set.of("chat", "actionbar").contains(style)) return false;
            // The parsed audience first: only a to/<player> address can be the requester (to/@all, selectors and @near
            // never are, whatever a player is named).
            String person = Deliveries.personName(address);
            if (person == null || !Nodes.isSelf(t.player(), t.name(), person)) return false;
        }
        return true;
    }

    static boolean payload(JsonObject p) {
        if (!(p.get("actions") instanceof JsonArray actions)) return false;
        for (JsonElement a : actions) if (a instanceof JsonObject o && o.has("payload")) return true;
        return false;
    }
}
