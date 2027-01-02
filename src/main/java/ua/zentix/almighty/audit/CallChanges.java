package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** The journal change around every call with effects: it records the call's block writes, and the call's jobs continue it. */
public final class CallChanges implements Dispatch.Around {
    private final GmServer gm;
    private final MinecraftServer server;

    public CallChanges(GmServer gm) {
        this.gm = gm;
        this.server = gm.server();
    }

    @Override
    public Object begin(Caller caller, String method, JsonObject params) {
        // A script's own calls (gm.call on its worker) join the script's change: one undo reverts all it did.
        Journal.Change outer = Journal.current();
        if (outer != null && outer.joinsCalls) {
            Journal.Change joined = outer.tryRetain();
            if (joined != null) return joined;
        }
        boolean script = method.equals("script");
        // A script may run a while: "on it" goes out before it starts.
        if (script && caller.requester() != null && gm.callReceipts().click(caller, params) == null) {
            UUID player = caller.requester();
            server.execute(() -> gm.status().onIt(player));
        }
        // The change acts in the caller's scope: the index names it (scope undo), and a stop of it after this
        // moment fences what the call still does on the server thread (onMain).
        // The stop count first: a stop between the two reads then fences this call rather than slipping past.
        long seq = gm.scopes().seq();
        String delivery = gm.dispatch().deliveryOf(caller, params);
        Journal.Change c = gm.journal().begin(caller.name(), method, caller.requester(), gm.scopes().acting(caller), caller.mind(), delivery);
        ua.zentix.almighty.mind.MindWiring.began(gm, caller, method, params, delivery, c);
        c.scopeSeq = seq;
        if (caller.agent() != null) gm.journal().bounds(c, kept(caller, params), gm.lines().limits(caller, caller.name()));
        // A script declares no box first, so its commands meet other requests' holds one by one; the owner's
        // and in-process work pass (as a build's override does).
        c.guarded = script && caller.agent() != null && !owners(caller, params);
        return c;
    }

    /** The kinds of effect its mind is kept from: what the change summons is, for as long as it lives. */
    private java.util.Set<String> kept(Caller caller, JsonObject params) {
        try {
            return gm.gate().rights(caller, params).dropped();
        } catch (RpcException | RuntimeException e) {
            return gm.gate().dropped(caller.mind());
        }
    }

    /** Whether a call is the owner's own work (its rights are the owner's), so holds never stop it. */
    private boolean owners(Caller caller, JsonObject params) {
        try {
            return gm.gate().rights(caller, params).owner();
        } catch (RpcException | RuntimeException e) {
            return false;
        }
    }

    @Override
    public <T, E extends Exception> T within(Object token, Dispatch.ThrowingSupplier<T, E> work) throws E {
        return Journal.with((Journal.Change) token, work);
    }

    @Override
    public CompletableFuture<?> end(Object token) {
        Journal.Change c = (Journal.Change) token;
        // Released on the server thread: the change's file is written there.
        if (!server.isSameThread()) return server.submit(c::release);
        c.release();
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public long id(Object token) {
        return ((Journal.Change) token).id;
    }

    @Override
    public String partial(Object token) {
        return ((Journal.Change) token).partial();
    }
}
