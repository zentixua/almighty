package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The narrower nodes of a call about the requester alone ({@link Methods} has the others): a look at oneself, a reply to them. */
public final class MethodNodes {
    private MethodNodes() {}

    /**
     * A look at the ticket's own player ({@code player {player}}, {@code see {who}} naming them) needs only
     * {@link Node#OBSERVE_SELF}: a player may always have the GM look at themself (where they stand, what they hold,
     * what they see), and a program on their own client {@link Node#CLIENT_SELF}. Anything naming someone else, or no ticket, keeps {@code node}.
     */
    static Node selfScoped(String method, JsonObject p, Tickets.Ticket t, Node node) throws RpcException {
        if (t == null) return node;
        Args a = new Args(p);
        if (node == Node.CLIENT) {
            List<String> whose = method.equals("client.run") ? List.of(a.string("on", ""))
                    : p.get("players") instanceof JsonArray ? a.strings("players") : List.of();
            return !whose.isEmpty() && whose.stream().allMatch(n -> Nodes.isSelf(t.player(), t.name(), n)) ? Node.CLIENT_SELF : node;
        }
        if (node != Node.OBSERVE_PLAYERS) return node;
        boolean self = switch (method) {
            case "player" -> Nodes.isSelf(t.player(), t.name(), a.string("player", null));
            case "see" -> (t.player().toString().equalsIgnoreCase(a.string("who", null)) || Nodes.isSelf(t.player(), t.name(), a.string("who", null))) && !a.has("eye");
            default -> false;
        };
        return self ? Node.OBSERVE_SELF : node;
    }

    /**
     * A private reply to the requester alone: every delivery of the {@code say} is a chat or actionbar line to
     * {@code to/<requester>}, or a note to a mind ({@code mind/<name>}: no person reads it), or there is none, only lines passed over ({@code pass}: nobody hears anything). The only {@code say}
     * below {@code speak.all}; any other audience (another player, a selector, everyone, a connector) needs it. A
     * rule's say is classified apart and more narrowly ({@code Declarative.speaksToAll}: chat only), on purpose.
     */
    static boolean replyToRequester(JsonObject p, Tickets.Ticket t) {
        if (p.has("pass") && !p.has("deliveries")) return true;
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
}
