package ua.zentix.almighty.feed;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Methods;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.policy.effect.Decide;

import java.util.List;
import java.util.UUID;

/**
 * What the player a call serves gets of it: the status line begins and ends, the call is noted for the request's one
 * receipt ({@link Receipts}), a refusal or a question counts as friction. Told of every call as it ends, on any thread.
 */
public final class CallReceipts implements Dispatch.Listener {
    private final GmServer gm;
    private final MinecraftServer server;

    public CallReceipts(GmServer gm) {
        this.gm = gm;
        this.server = gm.server();
    }

    @Override
    public void ended(Caller caller, String method, JsonObject params, String text, JsonElement result, Throwable error, long nanos, long change) {
        // A rule's call answers nobody's line, and is no act of the player's at this moment.
        if (caller.standing()) return;
        if (method.equals("say") && error == null) replied(caller, params, result);
        boolean looked = Methods.readOnly(method, params);
        boolean bookkeeping = Methods.is(method, Methods.Trait.NO_RECEIPT);
        // A click is the player's own request, apart from any line of theirs that waits for an answer; one on a button the
        // server or an owner's rule sent runs in-process, for nobody by its caller.
        String clicked = click(caller, params);
        Tickets.Ticket click = clicked == null ? null : gm.tickets().peek(clicked);
        UUID player = caller.requester() != null ? caller.requester() : click == null ? null : click.player();
        if (player == null) return;
        // What the call did, by its change (a script's calls: the script's), for its receipt; of a list, any line that ran.
        if (error == null && !looked && !bookkeeping && !method.equals("script") && Decisions.ranAny(result)) {
            gm.effectDecisions().decided().done(change, method.equals("command") || method.equals("function"));
        }
        // A call inside another's (a script's, a picture's frames): part of what that one did, which its receipt tells.
        boolean joined = change > 0 && gm.journal().describe(change) instanceof JsonObject m && !m.get("method").getAsString().equals(method);
        if (error instanceof RpcException r) friction(r, player, looked);
        else if (error == null && !joined && (clicked != null ? !consent(method, params) : !looked && !bookkeeping)) {
            done(caller, method, params, result, change, player, clicked, looked || bookkeeping);
        }
        // A request is answered when one of its calls returns with no receipt left waiting (its agent closed it with a
        // reply, or nothing of it makes a receipt): a global setting of it that another request overrode, or overrides
        // later, is told to its player then, after the reply. Queued after the receipt's bookkeeping, so a
        // call that starts a receipt is not taken for an answered request.
        String answers = looked || joined ? null : ticket(caller, params);
        if (answers != null) server.execute(() -> {
            if (!gm.receipts().waiting(answers)) gm.globalChanges().answered(answers);
        });
    }

    /**
     * A reply: the "thinking" line stops for the players it reaches (blanked unless the reply is itself on the actionbar),
     * and the request it answers may now give its receipt.
     */
    private void replied(Caller caller, JsonObject params, JsonElement result) {
        Deliveries.Reached reached = Deliveries.Reached.of(result);
        UUID asker = caller.requester();
        GameProfile known = asker == null ? null : gm.people().knownPlayer(null, asker);
        String name = known == null ? null : Mc.name(known);
        // A line for many answers the request only where it reached its player (a public line for one request is no answer
        // to another's), or everyone it reached when it answers no request (an agent that does not pass for).
        boolean askerReached = name != null && reached.many().stream().anyMatch(name::equalsIgnoreCase);
        String ticket = asker != null ? ticket(caller, params) : null;
        if (ticket != null) gm.inbox().friction().replied(ticket);
        server.execute(() -> {
            if (ticket != null) gm.receipts().replied(ticket);
            if (askerReached) gm.status().end(asker, !reached.bar());
            else if (asker == null) end(reached.many(), reached.bar());
            end(reached.direct(), reached.bar());
        });
    }

    private void end(List<String> names, boolean bar) {
        for (String name : names) {
            var p = ua.zentix.almighty.policy.Logins.byName(server, name);
            if (p != null) gm.status().end(p.getUUID(), !bar);
        }
    }

    /** Only refusals of what the GM tried to do for the player count, and questions put to the player about their own request. */
    private void friction(RpcException r, UUID player, boolean looked) {
        if (r.status() == 202 && "requester".equals(JsonFields.string(r.details(), "kind"))) gm.inbox().friction().question(player);
        if (r.status() != 403 || !r.code().equals("policy") || looked) return;
        // A request the owner was asked about is not the player misbehaving, nor is a command above their vanilla level:
        // refused before it runs, as the game would refuse it.
        boolean asked = r.details().get("asked") instanceof JsonPrimitive a && a.isBoolean() && a.getAsBoolean();
        if (!asked && !Decide.LEVEL.equals(JsonFields.string(r.details(), "layer"))) gm.inbox().friction().refused(player);
    }

    /** What a player allowed by a click was told in the server's own words ({@code ConsentNotice.changed}), never the button's label. */
    private static boolean consent(String method, JsonObject params) {
        return method.equals("file") && "write".equals(JsonFields.string(params, "action")) && Grants.isGrant(JsonFields.string(params, "path", ""));
    }

    /** A call that did something for the player: its receipt, which says only what happened (commands report one by one). */
    private void done(Caller caller, String method, JsonObject params, JsonElement result, long change, UUID player, String clicked, boolean noJob) {
        // Work for the player: a line still showing says "on it"; only their reply or done ends it.
        if (clicked == null) server.execute(() -> gm.status().onIt(player));
        if (Decisions.failed(result)) return;
        String ticket = ticket(caller, params);
        if (ticket == null) return;
        JsonObject kept = params.deepCopy();
        // A job that a look or a cancel names is not one the call started: nothing to wait for.
        JsonElement res = noJob || result == null ? null : result.deepCopy();
        server.execute(() -> {
            if (clicked != null) gm.receipts().clicked(ticket, player, method, kept, res, change);
            else gm.receipts().call(ticket, player, method, kept, res, change);
        });
    }

    /** The ticket of the button click a call runs for ({@code ChatActions}), or null. */
    public String click(Caller caller, JsonObject params) {
        String given = params.get("for") instanceof JsonPrimitive t ? t.getAsString() : null;
        return gm.tickets().isOwnBy(given, caller.mind()) ? given : null;
    }

    /**
     * The ticket of the request a call serves: a click's own; else an agent's {@code for}, or for a mind its principal's
     * newest handed line (a key for receipts and the "on it" line, never the call's rights).
     */
    private String ticket(Caller caller, JsonObject params) {
        String click = click(caller, params);
        if (click != null) return click;
        if (caller.mind() != null) return gm.minds().lineTicket(caller.mind(), caller.requester());
        return params.get("for") instanceof JsonPrimitive t ? t.getAsString() : null;
    }
}
