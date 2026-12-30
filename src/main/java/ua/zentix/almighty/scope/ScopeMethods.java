package ua.zentix.almighty.scope;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * The bridge methods of the ownership tree, behind the {@code scope} tool: {@code scope.open}, {@code scope.use},
 * {@code scopes} (the list), {@code scope.pause}, {@code scope.resume}, {@code scope.stop} and {@code scope.undo}.
 * Names resolve below the caller's root; another principal's scope, and work in one's own tree that was made for someone
 * else, need {@code undo.any} (an admin's), as acting on another's change does.
 */
public final class ScopeMethods {
    private ScopeMethods() {}

    public static void add(GmServer gm, Map<String, Method> m) {
        Scopes scopes = gm.scopes();
        m.put("scope.open", a -> {
            String path = mine(gm, a);
            java.util.UUID person = a.caller().requester();
            String name = person == null ? null : gm.gate().rights(a.caller(), a.raw()).ticket() instanceof ua.zentix.almighty.policy.Tickets.Ticket t
                    ? t.name() : null;
            // A game's budget (gm-sessions WP3): set at open, or changed by opening the open scope again with another one.
            Double budget = a.has("budget_usd") ? a.number("budget_usd", 0, 0, 1_000_000) : null;
            return gm.onMain(() -> {
                // The budget of a scope that runs already holds back its minds, as a pause does.
                if (budget != null && scopes.exists(path) && !scopes.isStopped(path)) requireOwn(gm, a, path);
                return scopes.open(a.caller(), path, person, name, budget);
            });
        });
        m.put("scope.use", a -> {
            String path = ScopePaths.resolve(a.caller().principal(), a.string("name"));
            return CompletableFuture.completedFuture(scopes.use(a.caller(), path));
        });
        m.put("scope.pause", a -> {
            String path = mine(gm, a);
            return gm.onMain(() -> {
                requireOwn(gm, a, path);
                return scopes.pause(path);
            });
        });
        m.put("scope.resume", a -> {
            String path = mine(gm, a);
            return gm.onMain(() -> {
                requireOwn(gm, a, path);
                return scopes.resume(path);
            });
        });
        m.put("scope.stop", a -> {
            String path = mine(gm, a);
            String by = a.caller().principal();
            // The fence goes up. The stopper knowing it, it lifts at once (new calls move to the scope above; calls already
            // in flight in the stopped scope stay refused, onMain), unless the scope is in another mind's tree: that mind's
            // host must read the stop first, and the fence lifts on its host.stopped (gm-sessions C5).
            return gm.onMain(() -> {
                requireOwn(gm, a, path);
                return scopes.stop(path, null, by, gm.minds().reaches(path, by));
            });
        });
        m.put("scope.undo", a -> {
            // Each change is asked whose it is when it is reverted (Undo.revert): a scope never widens rights.
            String path = mine(gm, a);
            Predicate<JsonObject> select = select(a);
            Caller caller = a.caller();
            return gm.onMain(() -> gm.undo().undoScope(path, caller, select)).thenCompose(f -> f).thenApply(o -> o);
        });
        m.put("scopes", a -> {
            Caller caller = a.caller();
            String under = a.has("name") ? ScopePaths.resolve(caller.principal(), a.string("name")) : null;
            if (under != null) may(gm, a, under);
            String root = caller.principal();
            // Where this call acts: its own scope when it carries one (a mind's subagent sees its own), else the principal's.
            String current = caller.scope() != null ? caller.scope() : scopes.current(caller);
            // The caller's own tree; in-process callers (the owner's console, GameTest) see every tree.
            Predicate<String> visible = under != null ? p -> ScopePaths.within(p, under)
                    : caller.agent() == null ? p -> true : p -> ScopePaths.within(p, root);
            return gm.onMain(() -> {
                Map<String, JsonObject> changes = changes(gm, visible);
                JsonObject out = new JsonObject();
                out.addProperty("current", current);
                out.add("scopes", scopes.list(visible, changes::get));
                return out;
            });
        });
    }

    /** The scope {@code name} names (below the caller's root, or absolute); another principal's needs {@code undo.any}. */
    private static String mine(GmServer gm, Args a) throws RpcException {
        String path = ScopePaths.resolve(a.caller().principal(), a.string("name"));
        may(gm, a, path);
        return path;
    }

    /**
     * Whose the running work in {@code path} is, by the rule of {@code cancel}, {@code undo} and {@code bot.remove}
     * ({@code Gate.requireOwn}, #755). In the caller's own tree only: another's was asked for {@code undo.any} above.
     */
    private static void requireOwn(GmServer gm, Args a, String path) throws RpcException {
        Caller c = a.caller();
        if (!ScopePaths.root(path).equals(c.principal())) return;
        Scopes.Served other = gm.scopes().others(path, c.requester() == null ? c.name() : null, (person, at) -> Gate.own(c, c.name(), person, at));
        if (other != null) gm.gate().requireOwn(c, a.raw(), c.name(), other.person(), other.path(), "scope " + other.path());
    }

    private static void may(GmServer gm, Args a, String path) throws RpcException {
        Caller c = a.caller();
        if (c.agent() == null || ScopePaths.root(path).equals(c.principal())) return;
        gm.gate().require(c, a.raw(), Node.UNDO_ANY, "scope " + path + " belongs to " + ScopePaths.root(path));
    }

    /**
     * {@code select}: only some changes, {@code {"kind": "build|command|rule|…", "since": epoch ms}}; kind is the
     * change's method ({@code rule} for any rule's fires).
     */
    static Predicate<JsonObject> select(Args a) throws RpcException {
        if (!a.has("select")) return e -> true;
        JsonObject s = a.object("select");
        for (String k : s.keySet()) {
            if (!k.equals("kind") && !k.equals("since")) throw RpcException.badRequest("select: kind and since only");
        }
        String kind = s.get("kind") instanceof JsonPrimitive k && k.isString() ? k.getAsString() : null;
        if (s.has("kind") && kind == null) throw RpcException.badRequest("select.kind: a method name (build, command, rule …)");
        long since;
        if (s.has("since")) {
            if (!(s.get("since") instanceof JsonPrimitive t && t.isNumber())) throw RpcException.badRequest("select.since: epoch milliseconds");
            since = s.get("since").getAsLong();
        } else {
            since = Long.MIN_VALUE;
        }
        return e -> {
            String method = e.get("method").getAsString();
            int space = method.indexOf(' ');
            String k = space < 0 ? method : method.substring(0, space);
            return (kind == null || kind.equals(k)) && e.get("time").getAsLong() >= since;
        };
    }

    /** The journal's changes by scope (count, undone, still open, newest), for the scopes {@code visible} accepts. */
    private static Map<String, JsonObject> changes(GmServer gm, Predicate<String> visible) {
        Map<String, JsonObject> out = new HashMap<>();
        for (JsonElement el : gm.journal().list(ua.zentix.almighty.audit.Undo.UNDO_SINCE_MAX,
                e -> e.get("scope") instanceof JsonPrimitive p && visible.test(p.getAsString()))) {
            JsonObject e = el.getAsJsonObject();
            JsonObject c = out.computeIfAbsent(e.get("scope").getAsString(), k -> {
                JsonObject o = new JsonObject();
                o.addProperty("count", 0);
                o.addProperty("undone", 0);
                return o;
            });
            c.addProperty("count", c.get("count").getAsInt() + 1);
            if (e.has("undone_by")) c.addProperty("undone", c.get("undone").getAsInt() + 1);
            if (e.has("open")) c.addProperty("open", (c.has("open") ? c.get("open").getAsInt() : 0) + 1);
            if (!c.has("newest")) c.addProperty("newest", e.get("id").getAsLong());
        }
        return out;
    }
}
