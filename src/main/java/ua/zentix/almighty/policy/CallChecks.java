package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.audit.Pause;
import ua.zentix.almighty.bridge.CallRate;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.policy.effect.EffectDecisions;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;

import java.util.List;

/** What every call passes before it runs, in this order: the call rate, the deny list, the owner's pause, a stopped scope's fence, what a rule never does, the gate. */
public final class CallChecks {
    private final Policies policies;
    private final CallRate rate;
    private final Streams streams;
    private final Minds minds;
    private final EffectDecisions decisions;
    private final Pause pause;
    private final Scopes scopes;
    private final Gate gate;

    public CallChecks(Policies policies, CallRate rate, Streams streams, Minds minds, EffectDecisions decisions, Pause pause,
                      Scopes scopes, Gate gate) {
        this.policies = policies;
        this.rate = rate;
        this.streams = streams;
        this.minds = minds;
        this.decisions = decisions;
        this.pause = pause;
        this.scopes = scopes;
        this.gate = gate;
    }

    public List<Dispatch.Check> inOrder() {
        return List.of(Dispatch.Check.once(this::rate), this::denied, this::paused, this::fenced, this::standing, gate);
    }

    /**
     * Per worker (else per scope), under the agent's ceiling. The scope says where, never who: here it is only a
     * fairness key, and a caller naming many scopes still meets the agent's ceiling. A standing feed poll (it parks) is
     * not counted; cleaning up (as a pause allows it) counts only under the ceiling, never in its own window, so a
     * looping worker can be cancelled. So does the host's protocol: one GM host speaks for every mind, a few calls a
     * line, and its poll refused for the rest of a minute left 50 talking players unheard for 25 s (the load gate). A
     * mind that names no scope acts in its own, so one busy mind never uses up the others' minute.
     */
    private void rate(Caller caller, String method, JsonObject params) throws RpcException {
        if (caller.agent() == null || Api.standingPoll(streams, method, params)) return;
        var limits = policies.current().numbers();
        boolean host = method.startsWith("host.") && caller.mind() == null && caller.name().equals(minds.hostAgent());
        long own = host || Methods.is(method, Methods.Trait.CLEANS) ? 0 : limits.get(PolicyNumbers.Key.CALLS_PER_MINUTE);
        String scope = caller.scope() == null && caller.mind() != null ? "mind:" + caller.mind() : caller.scope();
        rate.charge(caller.name(), caller.worker(), scope, own, limits.get(PolicyNumbers.Key.AGENT_CALLS_PER_MINUTE));
    }

    /** What no rule's call does, whoever made the rule ({@code rules/RuleCalls#allowed}); the gate decides the rest. */
    private void standing(Caller caller, String method, JsonObject params) throws RpcException {
        if (!caller.standing()) return;
        ua.zentix.almighty.rules.RuleCalls.allowed(method, params, gate.nodeOf(method, params), caller.agent() == null || gate.rights(caller, params).owner());
    }

    private void denied(Caller caller, String method, JsonObject params) throws RpcException {
        DenyList.check(method, params);
        if (DenyList.COMMAND_METHODS.contains(method)) decisions.denyCommands(method, params);
    }

    /** Cancelling, releasing and removing only reduce effects: allowed, so a paused agent can clean up. */
    private void paused(Caller caller, String method, JsonObject params) throws RpcException {
        if (!Methods.readOnly(method, params) && !Methods.is(method, Methods.Trait.CLEANS) && pause.paused(caller.name())) {
            throw new RpcException(423, "paused", "Paused by the owner (/almighty resume): only reading is allowed");
        }
    }

    /** A stopped scope's fence (scope stop, /gm stop): nothing more with effects acts there until it lifts. */
    private void fenced(Caller caller, String method, JsonObject params) throws RpcException {
        if (Methods.readOnly(method, params) || Methods.passesFence(method) || !scopes.fenced(caller)) return;
        String at = scopes.fencedAt(scopes.acting(caller));
        // The one short reply to the person who stopped it (no buttons) still goes.
        if (!("say".equals(method) && Deliveries.onlyTo(params, scopes.stopper(at)))) throw Scopes.refusal(at);
    }
}
