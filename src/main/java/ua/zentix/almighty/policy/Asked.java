package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The {@code asked}, {@code withdraw} and {@code refused} methods: what waits for a person's yes, taking one's own question back, and
 * what the server refused. Everyone reads their own; a question also whoever may decide it; the owner every question, and whoever
 * may read the audit every refusal. A question's code is never told: it is the deciding person's alone ({@link Confirmations}).
 */
public final class Asked {
    public static final String DIR = "rights/asked/", REFUSED = "rights/refused/";
    private final GmServer gm;

    public Asked(GmServer gm) {
        this.gm = gm;
    }

    /**
     * Whose a call's own things are: those of the one person it was asked by, once this server knows them for sure; asked by nobody,
     * what its principal did unasked; asked by several, nobody's ({@link #SEVERAL}).
     */
    private static boolean own(Args a, Set<UUID> askers, String principal) {
        Set<UUID> now = a.caller().askers();
        if (now.isEmpty()) return askers.isEmpty() && a.caller().principal().equals(principal);
        return me(a) != null && askers.contains(me(a));
    }

    private static UUID me(Args a) {
        Set<UUID> now = a.caller().askers();
        UUID one = now.size() == 1 ? now.iterator().next() : null;
        return one != null && Identity.verified(one) ? one : null;
    }

    private static final String SEVERAL = "Several people asked in this work: name in for whose own you mean";

    private static JsonObject noted(Args a, JsonObject out) {
        if (a.caller().askers().size() > 1) out.addProperty("note", SEVERAL);
        return out;
    }

    private static boolean own(Args a, Confirmations.Pending p) {
        return own(a, p.askers, p.caller.principal()) || me(a) != null && p.joined.contains(me(a));
    }

    private boolean sees(Args a, Confirmations.Pending p) throws RpcException {
        UUID me = me(a);
        return own(a, p) || a.caller().agent() == null || gm.gate().rights(a.caller(), a.raw()).owner() || me != null && me.equals(p.confirmer)
                || p.kind == Confirmations.Kind.ADMIN && me != null && gm.gate().holds(a.caller(), a.raw(), p.node) && Decisions.mayDecide(me, p);
    }

    /** {@code asked {id?}}: the questions that wait, or one, whatever became of it. */
    public JsonObject read(Args a) throws RpcException {
        String id = a.string("id", null);
        if (id != null) return question(seen(a, id), true);
        JsonArray asked = new JsonArray();
        for (Confirmations.Pending p : gm.gate().confirmations().waiting()) if (sees(a, p)) asked.add(question(p, false));
        JsonObject out = new JsonObject();
        out.add("asked", asked);
        return noted(a, out);
    }

    /** {@code withdraw {id}}: the question is taken back by whoever asked it; nobody can answer it any more. */
    public JsonObject withdraw(Args a) throws RpcException {
        Confirmations.Pending p = seen(a, a.string("id"));
        if (!own(a, p)) throw new RpcException(403, "policy", a.caller().askers().size() > 1 ? SEVERAL : "Only whoever asked takes a question back; whoever it is put to answers it in game");
        String why = gm.decisions().withdraw(p, me(a) == null || Nodes.nameOf(me(a)) == null ? a.caller().principal() : Nodes.nameOf(me(a)));
        if (why != null) throw new RpcException(409, "conflict", "The question " + p.id + " stays: " + why);
        return question(p, true);
    }

    private Confirmations.Pending seen(Args a, String id) throws RpcException {
        Confirmations.Pending p = gm.gate().confirmations().get(id.strip());
        if (p == null || !sees(a, p)) throw RpcException.notFound("No question " + id);
        return p;
    }

    private JsonObject question(Confirmations.Pending p, boolean whole) {
        JsonObject o = p.describe();
        if (!whole) o.remove("result");
        if (p.caller.mind() != null) o.addProperty("mind", p.caller.mind());
        if (p.state() == Confirmations.State.WAITING) {
            o.addProperty("waits_for", p.kind == Confirmations.Kind.ADMIN ? p.needed != null ? p.needed.id() : Role.ADMIN.id()
                    : Nodes.nameOf(p.confirmer) != null ? Nodes.nameOf(p.confirmer) : p.requesterName);
            o.addProperty("until", Instant.ofEpochMilli(p.expires).atZone(gm.policies().current().timezone()).toOffsetDateTime().withNano(0).toString());
        }
        return o;
    }

    /** {@code refused {limit?}}: the last calls, messages and clicks refused, with why, newest last. */
    public JsonObject refused(Args a) throws RpcException {
        int limit = a.integer("limit", 20, 1, 200);
        boolean all = gm.gate().holds(a.caller(), a.raw(), Node.AUDIT);
        JsonArray refused = new JsonArray();
        for (var e : gm.audit().recent(limit, e -> isRefusal(e) && (all || own(a, askers(e), principal(e))))) {
            JsonObject from = e.getAsJsonObject(), o = new JsonObject();
            for (String key : List.of("n", "time", "player", "agent", "mind", "method", "params", "input", "outcome")) if (from.has(key)) o.add(key, from.get(key));
            if (from.has("error") || from.has("reason")) o.add("why", from.get(from.has("error") ? "error" : "reason"));
            refused.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("refused", refused);
        return noted(a, out);
    }

    /** Refused by a right, a limit or the server's rules; not a mistake in the call, nor one the game itself found nothing to do for. */
    static boolean isRefusal(JsonObject e) {
        String outcome = JsonFields.string(e, "outcome", "");
        int status = e.has("status") ? e.get("status").getAsInt() : 0;
        return status == 403 || status == 429 || outcome.equals("refused") || outcome.equals("dropped");
    }

    private static Set<UUID> askers(JsonObject e) {
        Set<UUID> out = new HashSet<>();
        if (e.has("askers")) for (String id : JsonFields.strings(e.get("askers"))) out.add(UUID.fromString(id));
        else if (e.has("requester")) out.add(UUID.fromString(e.get("requester").getAsString()));
        return out;
    }

    private static String principal(JsonObject e) {
        return e.has("mind") ? "mind:" + e.get("mind").getAsString() : "agent:" + JsonFields.string(e, "agent", "");
    }
}
