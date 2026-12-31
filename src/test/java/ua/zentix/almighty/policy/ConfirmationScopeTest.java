package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.scope.Scopes;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Game 07.12 (A): a call asked from a subagent's own scope runs there once allowed, also when the console allows it
 * (in-process, outside the mind's tree, where the scope parameter itself would be refused); people are not shown the
 * scope.
 */
class ConfirmationScopeTest {
    private static final Caller WORKER = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test").withMind("judge");

    @Test
    void anAllowedCallRunsInTheScopeItWasAskedFrom() throws Exception {
        Scopes scopes = new Scopes(null, () -> 1000L);
        Dispatch d = new Dispatch(Map.of("echo", a -> CompletableFuture.completedFuture(new JsonPrimitive(scopes.acting(a.caller())))));
        d.scoper((c, method, params, given) -> scopes.callScope(c, given, true));
        JsonObject params = new JsonObject();
        params.addProperty("scope", "worker-ac857e89");
        Caller asked = WORKER.withScope(scopes.callScope(WORKER, "worker-ac857e89", true));
        for (boolean console : new boolean[] {false, true}) {
            Confirmations.Pending p = new Confirmations.Pending(Confirmations.Kind.ADMIN, asked, "echo", params, "x", null,
                    Node.POLICY_APPROVE, null, "the agent", null, true);
            p.decider = UUID.randomUUID();
            assertFalse(Confirmations.render("echo", params).contains("scope"), "people are not shown the scope");
            assertEquals("mind:judge/worker-ac857e89", Confirmations.run(p, d, params, console).join().getAsString(),
                    console ? "the console's approval" : "the asker's own re-run");
        }
    }

    /** "An hour back" of a call that waited for a yes is an hour before it was asked, not before it was allowed. */
    @Test
    void anAllowedCallCountsFromWhenItWasAsked() throws Exception {
        Dispatch d = new Dispatch(Map.of("echo", a -> CompletableFuture.completedFuture(new JsonPrimitive(Confirmations.madeAt()))));
        long before = System.currentTimeMillis();
        Confirmations.Pending p = new Confirmations.Pending(Confirmations.Kind.ADMIN, WORKER, "echo", new JsonObject(), "x", null, Node.POLICY_APPROVE, null, "the agent", null, true);
        p.decider = UUID.randomUUID();
        long asked = System.currentTimeMillis();
        Thread.sleep(20);
        long ran = Confirmations.run(p, d, new JsonObject(), true).join().getAsLong();
        assertTrue(before <= ran && ran <= asked, before + " " + ran + " " + asked);
        assertTrue(Confirmations.madeAt() > asked, "any other call: now");
        // Allowed, it met another check: the second question is still about the same call.
        Confirmations.Pending second = Confirmations.within(p, () -> new Confirmations.Pending(Confirmations.Kind.ADMIN, WORKER, "echo", new JsonObject(), "x", null, Node.POLICY_APPROVE, null,
                "the agent", null, true));
        assertEquals(ran, Confirmations.within(second, () -> Confirmations.madeAt()).longValue());
    }
}
