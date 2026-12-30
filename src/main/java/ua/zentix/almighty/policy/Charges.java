package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.Usage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** How much a subject may take: the amounts the rights table gives it, what it {@link Usage used}, and the 429 over them. */
public final class Charges {
    private final Gate gate;
    private final Usage usage;

    public Charges(Gate gate, Usage usage) {
        this.gate = gate;
        this.usage = usage;
    }

    /**
     * Charge what a call below owner takes (on every path, the methods {@code give} and {@code build},
     * commands, function lines and rules' commands) to the requester's hourly quotas, or, unasked, to the agent's
     * (dropping the ticket must not lift a quota). A permission handler's {@code almighty.quota.<counter>} sets a
     * verified player's own limit. All or nothing; 429 {@code quota} when one counter would run over.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a) throws RpcException {
        charge(agent, requester, a, 0, 0);
    }

    /**
     * As {@link #charge(String, UUID, ContentLimits.Amounts)}, and the profile's owner limits: {@code explosives}
     * ({@code explosions} of the call), {@code explosive_size} ({@code size}, a mod strike's yield), {@code blocks} and
     * {@code summons}, each summed per player over a sliding 10 minutes, all or nothing with the hourly quotas. Over a
     * limit: 429 {@code limit} with the number, the window and who can raise it (the owners); never a question.
     */
    public void charge(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        if (a.none() && explosions <= 0 && size <= 0) return;
        chargeCounters(agent, requester, counters(a, explosions, size));
    }

    /** The refusal {@link #charge(String, UUID, ContentLimits.Amounts, long, double)} would give now, charging nothing. */
    public void affords(String agent, UUID requester, ContentLimits.Amounts a, long explosions, double size) throws RpcException {
        counters(agent, requester, counters(a, explosions, size), false);
    }

    private static Map<String, Long> counters(ContentLimits.Amounts a, long explosions, double size) {
        return Map.of("give.items", a.items(), "build.blocks", a.blocks(), "blocks", a.blocks(),
                "summons", a.summons(), "explosives", explosions, "explosive_size", (long) Math.ceil(size));
    }

    /**
     * The table's amounts for one subject (the {@code how_much} column): the policy's hourly quotas, a plugin's
     * per-player values, the profile's limits over 10 minutes and its live caps, the agent's bot minutes; keyed
     * as {@link RightsTable#limits} gives them. The subject is below
     * owner (callers charge only there), as the requester capped by the agent's ceiling, or, unasked, the agent's floor.
     */
    public Map<String, RightsTable.HowMuch> amounts(String agent, UUID requester) {
        Policy pol = gate.policies().current();
        Role ceiling = pol.ceiling(agent);
        RightsTable.Subject s = requester == null
                ? new RightsTable.Subject(Role.min(pol.floor(agent), Role.ADMIN), null, true, agent, ceiling, 0)
                : new RightsTable.Subject(Role.min(Role.min(Nodes.role(requester), ceiling), Role.ADMIN),
                requester, Identity.verified(requester), agent, ceiling, 0);
        return gate.table().limits(s, gate.now());
    }

    /**
     * Charge {@code amounts} (counter → how much this call takes) against every {@code rate} row of the subject's
     * amounts, all or nothing: an hourly quota (429 {@code quota}) or an owner limit over its window (429 {@code
     * limit}, with who can raise it). A counter no row bounds is free.
     */
    public void chargeCounters(String agent, UUID requester, Map<String, Long> amounts) throws RpcException {
        counters(agent, requester, amounts, true);
    }

    private void counters(String agent, UUID requester, Map<String, Long> amounts, boolean take) throws RpcException {
        String who = requester != null ? requester.toString() : "agent:" + agent;
        List<Usage.Need> needs = new ArrayList<>();
        for (var lim : amounts(agent, requester).values()) {
            long amount = lim.type().equals("rate") ? amounts.getOrDefault(lim.counter(), 0L) : 0;
            if (amount > 0) needs.add(new Usage.Need(lim, amount));
        }
        // The order a refusal names them in: the hourly quotas, then the owner's limits.
        needs.sort(Comparator.comparingInt(n -> CHARGE_ORDER.indexOf((n.row().hourly() ? "" : "~") + n.row().counter())));
        var over = take ? usage.charge(who, needs) : usage.over(who, needs);
        if (over != null) throw overLimit(over, requester);
    }

    /** GameTest: nobody has used anything yet. */
    public void forget() {
        usage.clear();
    }

    /**
     * The refusal of a call over a rate row: 429 {@code quota} (an hourly quota) or {@code limit} (an owner's limit over
     * its window), with the numbers and who can raise it (the owner's policy or profile, so the owners; names
     * to friends, nobody named on public is fine: the owner is the server's).
     */
    static RpcException overLimit(Usage.Over o, UUID requester) {
        var row = o.row();
        boolean limit = !row.hourly();
        long minutes = row.windowMs() / 60_000;
        RpcException e = new RpcException(429, limit ? "limit" : "quota", limit
                ? row.n() + " " + row.counter() + " in " + minutes + " minutes is this server's limit (" + o.used() + " used; this call needs "
                + o.needs() + ")"
                : "Over the hourly quota " + row.counter() + " (" + o.used() + " of " + row.n() + " used in the last hour; this call needs "
                + o.needs() + ")");
        e.detail("counter", new JsonPrimitive(row.counter()));
        e.detail("limit", new JsonPrimitive(row.n()));
        e.detail("used", new JsonPrimitive(o.used()));
        e.detail("needs", new JsonPrimitive(o.needs()));
        e.detail("window_minutes", new JsonPrimitive(minutes));
        if (Dispatch.ownerDefault(e)) {
            JsonArray names = new JsonArray();
            List<String> d = Nodes.deciders(Role.OWNER, requester);
            for (String n : d) if (n != null) names.add(n);
            e.detail("who_can_allow", names);
            String raise = OwnerAsks.whoCanAllow(d) + " can raise it.";
            e.detail("plain", new JsonPrimitive(e.getMessage() + ". " + raise));
        }
        return e;
    }

    private static final List<String> CHARGE_ORDER = List.of("give.items", "build.blocks", "summons", "bot_minutes",
            "~explosives", "~explosive_size", "~blocks", "~summons");
}
