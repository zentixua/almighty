package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.Usage;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/** How much a subject may take: the amounts the rights table gives it, what it {@link Usage used}, and the 429 over them. */
public final class Charges {
    private final Gate gate;
    private final Usage usage;

    public Charges(Gate gate, Usage usage) {
        this.gate = gate;
        this.usage = usage;
    }

    /**
     * Charge what a call below owner takes on every path (builds, commands, function lines, rules' commands, a bot's acts,
     * speech to everyone, scripts) to the requester's amounts, or, unasked, to the agent's (dropping the ticket must not lift
     * one): the policy's hourly quotas and the profile's limits over a sliding 10 minutes, each on items, blocks, entities,
     * explosions or any effect kind ({@link Taken}). A permission handler's {@code almighty.quota.<counter>} sets a verified
     * player's own. All or nothing. Over one: 429 {@code quota} or {@code limit} with the number, the window and who can
     * raise it (the owners); never a question.
     */
    public void charge(String agent, UUID requester, Taken t) throws RpcException {
        counters(agent, requester, t.counters(), true);
    }

    /** What a click's call takes, fixed when its sender was asked for it, and from whose quotas; taken once, however often the call is run or in how many lines. */
    public record Bill(String agent, UUID requester, Taken takes, AtomicBoolean paid) {
        public Bill(String agent, UUID requester, Taken takes) {
            this(agent, requester, takes, new AtomicBoolean());
        }
    }

    /** Takes what {@code by}'s call takes, now that it is let through: its bill, when it has one not paid yet, else {@code t} from its own quotas. */
    public void charge(Caller by, Taken t) throws RpcException {
        Bill b = by.bill();
        if (b == null) charge(by.name(), by.requester(), t);
        else if (!b.paid.get()) {
            charge(b.agent, b.requester, b.takes);
            b.paid.set(true);
        }
    }

    /** The refusal {@link #charge} would give now, charging nothing. */
    public void affords(String agent, UUID requester, Taken t) throws RpcException {
        counters(agent, requester, t.counters(), false);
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
        needs.sort(Comparator.comparing((Usage.Need n) -> !n.row().hourly()).thenComparing(n -> CHARGE_ORDER.contains(n.row().counter()) ? CHARGE_ORDER.indexOf(n.row().counter()) : CHARGE_ORDER.size())
                .thenComparing(n -> n.row().counter()));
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

    private static final List<String> CHARGE_ORDER = List.of("give.items", "build.blocks", "explosives", "explosive_size", "blocks", "summons", "bot_minutes");
}
