package ua.zentix.almighty.scope;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.ChangeChoice;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.Undo;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
            // A game's budget: set at open, or changed by opening the open scope again with another one.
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
            // host must read the stop first, and the fence lifts on its host.stopped.
            return gm.onMain(() -> {
                requireOwn(gm, a, path);
                return scopes.stop(path, null, by, gm.minds().reaches(path, by));
            });
        });
        m.put("scope.undo", a -> {
            // Each change is asked whose it is when it is reverted (Undo.revert): a scope never widens rights.
            String named = a.has("name") ? mine(gm, a) : null;
            Caller caller = a.caller();
            long now = Confirmations.madeAt();
            Predicate<UUID> sees = sees(gm, a);
            return gm.onMain(() -> {
                ChangeChoice select = ChangeChoice.of(gm, a, now, sees);
                if (named == null && !select.narrows()) throw RpcException.badRequest("name: which scope to undo, or select: which changes of all your scopes");
                return gm.undo().undoScope(named != null ? named : tree(caller), caller, select);
            }).thenCompose(f -> f).thenApply(o -> o);
        });
        m.put("scopes", a -> {
            Caller caller = a.caller();
            String under = a.has("name") ? ScopePaths.resolve(caller.principal(), a.string("name")) : null;
            if (under != null) may(gm, a, under);
            // Where and to whom its work was done, as the method changes tells it.
            if (a.has("select")) {
                gm.gate().require(caller, a.raw(), Node.OBSERVE_WORLD, "what a scope changed, and where");
                return chosen(gm, a, under != null ? under : tree(caller)).thenApply(o -> o);
            }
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

    /** Changes an answer names of those {@code select} means, and of those left open or undecided; the counts are of all. */
    public static final int MAX_CHOSEN = 100;

    /** Where a caller who names no scope looks: their own tree, in-process callers (the owner's console) every one. */
    private static String tree(Caller caller) {
        return caller.agent() == null ? null : caller.principal();
    }

    /** Whose place a call may be told by which changes a box means: null, everybody's (observe.players); else at most the asking person's own. */
    private static Predicate<UUID> sees(GmServer gm, Args a) throws RpcException {
        List<UUID> lacking = gm.gate().lacking(a.caller(), a.raw(), Node.OBSERVE_PLAYERS);
        return lacking.isEmpty() ? null : who -> lacking.stream().allMatch(who::equals);
    }

    /** What an undo of {@code path} with the call's {@code select} would take back, without doing it. */
    private static CompletableFuture<JsonObject> chosen(GmServer gm, Args a, String path) throws RpcException {
        long now = Confirmations.madeAt();
        Predicate<UUID> sees = sees(gm, a);
        return gm.onMain(() -> {
            ChangeChoice select = ChangeChoice.of(gm, a, now, sees);
            return gm.undo().ofScope(path, select).thenApply(chosen -> chosen(gm, path, select, chosen));
        }).thenCompose(f -> f);
    }

    private static JsonObject chosen(GmServer gm, String path, ChangeChoice select, ChangeChoice.Chosen chosen) {
        JsonObject out = new JsonObject();
        if (path != null) out.addProperty("scope", path);
        out.add("select", select.fixed());
        out.addProperty("count", chosen.changes().size());
        JsonArray list = new JsonArray();
        for (JsonObject e : chosen.changes().subList(0, Math.min(MAX_CHOSEN, chosen.changes().size()))) {
            Journal.OWN.forEach(e::remove);
            e.remove("bytes");
            if (e.has("requester")) e.addProperty("for", gm.people().nameOf(UUID.fromString(e.get("requester").getAsString())));
            list.add(e);
        }
        out.add("changes", list);
        Undo.unjudged(chosen, out);
        return out;
    }

    /** The journal's changes by scope (count, undone, still open, newest), for the scopes {@code visible} accepts. */
    private static Map<String, JsonObject> changes(GmServer gm, Predicate<String> visible) {
        Map<String, JsonObject> out = new HashMap<>();
        gm.journal().each(e -> {
            if (!(e.get("scope") instanceof JsonPrimitive p) || !visible.test(p.getAsString())) return;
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
        });
        return out;
    }
}
