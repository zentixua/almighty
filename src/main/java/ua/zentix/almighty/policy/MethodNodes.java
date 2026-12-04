package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The permission node a bridge method needs, read from its parameters (deny by default: none for an unknown method),
 * and the narrower nodes of a look at oneself and a reply to the requester alone. Classification only: the rights table
 * decides whether the caller holds the node ({@link Gate#check}).
 */
public final class MethodNodes {
    private MethodNodes() {}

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

    static boolean payload(JsonObject p) {
        if (!(p.get("actions") instanceof JsonArray actions)) return false;
        for (JsonElement a : actions) if (a instanceof JsonObject o && o.has("payload")) return true;
        return false;
    }
}
