package ua.zentix.almighty.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.flow.Run;
import ua.zentix.almighty.mcp.Tools;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * A rule's {@code call}: a tool with the arguments the game master would give it, through {@code Dispatch} as the rule's creator, so
 * the gate, the deny list, quotas, holds and the audit decide it as any call of theirs, with the rights they hold at that moment.
 * It runs off the server thread, as every call does (parsing, reading, waiting), and reaches the world on it within the game
 * master's tick budget; the rule goes on in the tick after its answer. Its writes belong to the rule's change, as its commands'.
 *
 * <p>Nobody is there to answer for it: what needs a player's or an admin's yes is refused ({@link Caller#standing}), and what a rule
 * may not do by its other actions it may not do so either ({@link #allowed}, asked of every standing call, a script's that a rule started too).
 */
public final class RuleCalls {
    /** An answer kept as a field, as text: it stays in memory while the program goes on, and conditions walk it on the server thread. */
    static final int MAX_ANSWER = 64 * 1024;

    private final GmServer gm;
    /** At most one thread for each program under way, and none while there is none. */
    private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "almighty-rule-call");
        t.setDaemon(true);
        return t;
    });

    RuleCalls(GmServer gm) {
        this.gm = gm;
    }

    /** {@code tool} with {@code args} as the bridge's call; a wrong one is a 400 with the tool's own text. */
    static Tools.Call route(String tool, JsonObject args) throws RpcException {
        try {
            return Tools.route(tool, args);
        } catch (Tools.ToolError e) {
            throw RpcException.badRequest("call: " + e.getMessage());
        } catch (RuntimeException e) {
            throw RpcException.badRequest("call: " + tool + ": an argument has the wrong type (" + e.getMessage() + ")");
        }
    }

    /**
     * Refuses what a rule never does, whoever made it: a yes in somebody's name, the owner's tables, and moving its mind to another
     * scope; and below the owner a rule that would make rules, which outlive its {@code ttl_hours}, or minds, each of which is paid work.
     */
    public static void allowed(String method, JsonObject params, Node node, boolean owner) throws RpcException {
        if (method.equals("say") && !owner) {
            throw new RpcException(403, "policy", "A rule made below the owner speaks by its own step, {\"say\": [deliveries]}, which carries no buttons (a click runs as whoever clicks)");
        }
        if (method.equals("file") && !Set.of("read", "list", "search", "history").contains(JsonFields.string(params, "action", "list"))) {
            String path = FileTree.clean(JsonFields.string(params, "path", ""), false);
            if (Declarative.grants(path)) throw new RpcException(403, "policy", "A rule never writes people's consent (" + path + "): only their own click does");
            if (FileTree.table(path) || path.startsWith("notes/") || path.startsWith("catalog")) {
                throw new RpcException(403, "policy", "A rule writes the game masters' files, not " + path + " (the owner's tables, the manual, the catalog)");
            }
        }
        if (node == Node.POLICY) throw new RpcException(403, "policy", "A rule never changes the owner's tables or roles: the owner does, or the game master when they ask");
        if (method.equals("scope.use") || method.equals("scope.open")) {
            throw new RpcException(403, "policy", "A rule acts in the scope it was made in: open the scope first, then make the rule there");
        }
        if ((method.equals("rule.add") || method.equals("rule.set")) && !owner) {
            throw new RpcException(403, "policy", "A rule made below the owner makes and changes no rules (they would outlive it): make them now, each with its own when");
        }
        if ((method.equals("mind.open") || method.equals("mind.set")) && !owner) {
            throw new RpcException(403, "policy", "A rule made below the owner opens and changes no minds (each is paid work nobody watches): open it now and let the rule wake it, {\"deliver\": \"mind/<name>\"}");
        }
    }

    /** The field an answer has when players were left out of it, as whoever asked may not see where they are. */
    static final String BLIND = "players_left_out";

    /** Refuses an answer that left players out: a program would read it as nobody being there. */
    static void sighted(JsonElement answer, String tool) {
        if (!(answer instanceof JsonObject o) || !o.has(BLIND) && !(o.get("result") instanceof JsonObject r && r.has(BLIND))) return;
        throw new IllegalStateException(tool + " left players out of its answer, as this rule's creator may not see where they are (almighty.observe.players):"
                + " it does not say that nobody is there. Ask for a type that is no player");
    }

    /** Whoever made something that acts later: the person who asked for it, or its agent unasked; a mind's own bounds come from the mind. {@code address}: where the call comes from. */
    public static Caller maker(Declarative.Creator c, String address) {
        return c.agent() == null ? Caller.INTERNAL.withScope(c.scope())
                : new Caller(Agents.named(c.agent()), address, c.player(), c.mind(), c.scope(),
                List.of(c.player() == null ? Gate.Actor.FLOOR : new Gate.Actor(c.player(), c.name())));
    }

    Run.Doing start(Declarative.Creator c, String rule, String tool, JsonObject args) throws RpcException {
        Tools.Call call = route(tool, args);
        Caller caller = maker(c, Caller.INTERNAL.address()).standing(rule);
        // Held open until the call ends, so its writes and its jobs are the rule's however long it takes.
        Journal.Change change = Journal.current();
        if (change != null) {
            change.joinsCalls = true;
            change.retain();
        }
        CompletableFuture<JsonElement> answer = new CompletableFuture<>();
        threads.execute(() -> {
            try {
                Dispatch.as(caller, () -> Journal.with(change, () -> gm.dispatch().invoke(caller, call.method(), call.params()))).whenComplete((v, e) -> {
                    if (e != null) answer.completeExceptionally(e);
                    else answer.complete(v);
                });
            } catch (Exception | Error e) {
                answer.completeExceptionally(e);
            }
        });
        if (change != null) answer.whenCompleteAsync((v, e) -> change.release(), gm.server());
        return new Run.Doing() {
            @Override
            public boolean ended() throws Exception {
                if (!answer.isDone()) return false;
                try {
                    sighted(answer.join(), tool);
                    return true;
                } catch (CompletionException e) {
                    if (e.getCause() instanceof Exception x) throw x;
                    throw e;
                }
            }

            @Override
            public JsonElement result() {
                JsonElement v = answer.join();
                // Stops at the bound: a long one costs the server thread no more than a kept one.
                if (Dispatch.clipped(v, MAX_ANSWER + 1).length() > MAX_ANSWER) {
                    throw new IllegalStateException("the answer of " + tool + " is over " + MAX_ANSWER + " characters: ask it for less, or keep it without as");
                }
                return v == null ? com.google.gson.JsonNull.INSTANCE : v.deepCopy();
            }
        };
    }

    void stop() {
        threads.shutdownNow();
    }
}
