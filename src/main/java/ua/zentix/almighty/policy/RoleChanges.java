package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.util.List;

/**
 * The {@code role} and {@code grant} methods (plan 4.10, E2.14): a player's role or a time-bound row of the rights table,
 * applied at once or proposed to the owner by origin. The pure parts (ends, whether a change grants) are {@link RoleCalls}.
 */
public final class RoleChanges {
    private static final Logger LOG = LogUtils.getLogger();
    private final GmServer gm;

    public RoleChanges(GmServer gm) {
        this.gm = gm;
    }

    /**
     * {@code role {player, role, duration? | until?}} (plan 4.10, O17): give a player a role of the ladder (or
     * {@code clear}) in {@code config/almighty/roles.json}, as {@code /almighty role} does. Friction follows origin:
     * in-process (the console) as the owner; for a request, with that player's rights (admins and owners only, and
     * only roles below their own); the agent's own initiative applies at once only when it restricts (owners online
     * are told), and a grant waits for the owner's approval (a holder of {@code almighty.policy.approve}). Server thread.
     */
    public JsonObject role(ua.zentix.almighty.bridge.Args a, com.mojang.authlib.GameProfile looked) throws RpcException {
        String name = a.string("player");
        String roleName = a.string("role").toLowerCase(java.util.Locale.ROOT);
        ua.zentix.almighty.policy.Role role = roleName.equals("clear") ? null : ua.zentix.almighty.policy.Role.parse(roleName);
        if (role == null && !roleName.equals("clear")) throw RpcException.badRequest("role: guest, member, builder, admin, or clear");
        if (a.has("duration") && a.has("until")) throw RpcException.badRequest("duration or until, not both");
        long until = 0;
        if (a.has("duration")) {
            java.time.Duration d = ua.zentix.almighty.policy.Roles.parse(a.string("duration"));
            if (d == null) throw RpcException.badRequest("duration such as 30m, 3h, 2d");
            until = System.currentTimeMillis() + d.toMillis();
        } else if (a.has("until")) {
            until = ua.zentix.almighty.policy.RoleCalls.until(a.string("until"), gm.policies().current().timezone(), java.time.Instant.now());
        }
        net.minecraft.server.level.ServerPlayer online = Mc.playerByName(gm.server(), name);
        // The cache lookup (which may ask Mojang) ran on the bridge thread: `looked`.
        com.mojang.authlib.GameProfile profile = online != null ? online.getGameProfile() : looked;
        if (profile == null) throw RpcException.notFound("No player " + name + " (they must have joined this server)");
        java.util.UUID id = Mc.id(profile);
        ua.zentix.almighty.policy.Roles.Grant before = gm.roles().grant(id);
        ua.zentix.almighty.policy.Role granter;
        String by;
        Confirmations.Pending approved = Confirmations.running();
        boolean ownerApproved = approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.method.equals("role")
                && approved.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE && approved.decider != null;
        // An approval is bound to the player it was shown for, not to whoever holds that name now.
        if (ownerApproved && (!a.raw().has(ROLE_PLAYER) || !a.raw().get(ROLE_PLAYER).getAsString().equals(id.toString()))) {
            throw RpcException.conflict(name + " is not the player this was proposed for: not applied");
        }
        if (ownerApproved) {
            // G128: an approval gives what its decider could give themself, never more (an admin holding a delegated
            // almighty.policy.approve gives roles below their own, bound by their own grant's end).
            granter = Nodes.role(approved.decider);
            by = approved.deciderName + " (approved)";
        } else if (a.caller().agent() == null) {
            granter = ua.zentix.almighty.policy.Role.OWNER;
            by = a.caller().name();
        } else if (a.caller().requester() != null) {
            Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
            granter = r.effective();
            by = r.ticket().name() + " via " + a.caller().name();
            if (!ua.zentix.almighty.policy.RoleCalls.givesRoles(granter)) throw new RpcException(403, "policy", "Only admins and owners give roles");
        } else {
            by = a.caller().name() + " (on its own)";
            if (ua.zentix.almighty.policy.RoleCalls.grants(before, role, until)) {
                // A grant on the agent's own initiative: one owner's approval, as for a granting policy edit.
                String text = "role: the agent proposes " + Mc.name(profile) + " → " + roleName
                        + (until == 0 ? "" : " until " + java.time.Instant.ofEpochMilli(until).atZone(gm.policies().current().timezone())
                        .toLocalDateTime().withSecond(0).withNano(0));
                JsonObject proposal = a.raw().deepCopy();
                proposal.addProperty(ROLE_PLAYER, id.toString());
                Confirmations.Pending pending = gm.decisions().confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "role", proposal,
                        null, ua.zentix.almighty.policy.Node.POLICY_APPROVE, null, "the agent", text);
                // G128 (principle 3): whoever approves it holds a role above both the one given and the one replaced.
                ua.zentix.almighty.policy.Role reach = role == null ? ua.zentix.almighty.policy.Role.GUEST : role;
                if (before != null && before.role().compareTo(reach) > 0) reach = before.role();
                pending.needed = ua.zentix.almighty.policy.Role.values()[Math.min(reach.ordinal() + 1, ua.zentix.almighty.policy.Role.OWNER.ordinal())];
                if (pending.count() == 1) gm.decisions().prompt(pending);
                throw Confirmations.waiting(pending, "the owner (it grants a role)");
            }
            granter = ua.zentix.almighty.policy.Role.OWNER;
        }
        String why = gm.roles().setUntil(id, Mc.name(profile), role, until, granter,
                ownerApproved ? ua.zentix.almighty.policy.Roles.boundBy(approved.decider, granter)
                        : a.caller().agent() != null ? ua.zentix.almighty.policy.Roles.boundBy(a.caller().requester(), granter) : null, by);
        if (why != null) throw new RpcException(403, "policy", why);
        Nodes.refresh(gm.server());
        // G52: a grant on a ticket applies at once (an owner or admin asked), and the requester gets the server's own
        // rendering of it with [Undo], as grant's receipt: the GM's reading of their words, which others' text could steer.
        if (a.caller().agent() != null && a.caller().requester() != null && !ownerApproved
                && ua.zentix.almighty.policy.RoleCalls.grants(before, role, until)) {
            String words = "the " + roleName + " role for " + Mc.name(profile) + (until == 0 ? ", always" : ", until "
                    + java.time.Instant.ofEpochMilli(until).atZone(gm.policies().current().timezone()).toLocalDateTime().withSecond(0).withNano(0)
                    .toString().replace('T', ' '));
            gm.decisions().grantReceipt(List.of(a.caller().requester()), words, by);
        }
        if (a.caller().agent() != null && a.caller().requester() == null && !ownerApproved) {
            gm.decisions().tellOwners("The agent " + a.caller().name() + " changed " + Mc.name(profile) + "'s role on its own (only restricting): "
                    + roleName + ". Change back: /almighty role " + Mc.name(profile) + " " + (before == null ? "clear" : before.role().id()));
        }
        JsonObject out = new JsonObject();
        out.addProperty("player", Mc.name(profile));
        out.addProperty("uuid", id.toString());
        out.addProperty("role", roleName);
        if (until != 0) out.addProperty("until", java.time.Instant.ofEpochMilli(until).atZone(gm.policies().current().timezone()).toOffsetDateTime().toString());
        JsonObject undo = new JsonObject();
        undo.addProperty("player", Mc.name(profile));
        undo.addProperty("role", before == null ? "clear" : before.role().id());
        if (before != null && before.until() != 0) {
            out.addProperty("previous_until", java.time.Instant.ofEpochMilli(before.until()).atZone(gm.policies().current().timezone()).toOffsetDateTime().toString());
        }
        out.addProperty("previous", before == null ? "none" : before.role().id());
        out.add("undo", undo);
        return out;
    }

    /**
     * {@code grant {kind, role, until? ("HH:MM" | "tonight") | duration? | always?}} (E2.14, L4 "words never grant
     * rights"): the agent proposes a time-bound row of the rights table from the owner's words ("members may use
     * explosives tonight"), stored in {@code kind-grants.json} beside the owner's clicked grants. {@code kind} is an
     * effect kind or a method node; never one of {@link ua.zentix.almighty.policy.Roles#NEVER_GRANTED}, never to guests
     * or owners. Origin friction: from the console, an in-process call or the owner's own request it applies at once,
     * and the owner always gets a server-rendered receipt of the row with [Undo] (the row is the GM's reading of the
     * words, which others' text in its context could steer); from any other origin it waits for the owner's click on a
     * server-rendered summary ({@code almighty.policy.approve}). Server thread.
     */
    public JsonObject grant(ua.zentix.almighty.bridge.Args a) throws RpcException {
        String kind = a.string("kind");
        ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.parse(a.string("role").toLowerCase(java.util.Locale.ROOT));
        if (role == null || role == ua.zentix.almighty.policy.Role.GUEST || role == ua.zentix.almighty.policy.Role.OWNER) {
            throw RpcException.badRequest("role: member, builder or admin (that role and up)");
        }
        ua.zentix.almighty.policy.Node node = null;
        if (!ua.zentix.almighty.policy.Profiles.KINDS.contains(kind)) {
            node = ua.zentix.almighty.policy.Nodes.node(ua.zentix.almighty.policy.rights.RightsCompiler.NODE + kind);
            if (node == null) throw RpcException.badRequest("kind: an effect kind (" + String.join(", ", ua.zentix.almighty.policy.Profiles.KINDS)
                    + ") or a method node such as web.read");
        }
        int given = (a.has("until") ? 1 : 0) + (a.has("duration") ? 1 : 0) + (a.bool("always", false) ? 1 : 0);
        if (given != 1) throw RpcException.badRequest("one of until (\"HH:MM\" or \"tonight\"), duration (30m, 3h, 2d) or always: true");
        long until = 0;
        java.time.ZoneId zone = gm.policies().current().timezone();
        if (a.has("until")) {
            String u = a.string("until");
            until = ua.zentix.almighty.policy.RoleCalls.until(u.equalsIgnoreCase("tonight") ? "06:00" : u, zone, java.time.Instant.now());
        } else if (a.has("duration")) {
            java.time.Duration d = ua.zentix.almighty.policy.Roles.parse(a.string("duration"));
            if (d == null) throw RpcException.badRequest("duration such as 30m, 3h, 2d");
            until = System.currentTimeMillis() + d.toMillis();
        }
        Confirmations.Pending approved = Confirmations.running();
        boolean ownerApproved = approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.method.equals("grant")
                && approved.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE && approved.decider != null;
        // The end the owner was shown, fixed when it was proposed (server-set; never from the agent's own call).
        if (ownerApproved && a.raw().get(GRANT_UNTIL) instanceof com.google.gson.JsonPrimitive u) until = u.getAsLong();
        String words = (node == null ? ua.zentix.almighty.policy.effect.Effect.words(kind) + " (" + kind + ")" : node.description() + " (" + node.key() + ")")
                + " for " + role.id() + "s and up, " + (until == 0 ? "always" : "until "
                + java.time.Instant.ofEpochMilli(until).atZone(zone).toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' '));
        boolean ownersRequest = a.caller().requester() != null
                && gm.gate().rights(a.caller(), a.raw()).effective() == ua.zentix.almighty.policy.Role.OWNER;
        String by;
        if (a.caller().agent() == null) by = a.caller().name();
        else if (ownerApproved) by = approved.deciderName + " (approved)";
        else if (ownersRequest) by = gm.gate().rights(a.caller(), a.raw()).ticket().name() + "'s words via " + a.caller().name();
        else {
            // Any other origin: the owner's own click on the server's summary, never the agent's words.
            JsonObject proposal = a.raw().deepCopy();
            proposal.addProperty(GRANT_UNTIL, until);
            Confirmations.Pending pending = gm.decisions().confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "grant", proposal,
                    null, ua.zentix.almighty.policy.Node.POLICY_APPROVE, null, "the agent", "grant: the agent proposes " + words);
            // G128: a right lifted for a role is the owner's table: only an owner approves it.
            pending.needed = ua.zentix.almighty.policy.Role.OWNER;
            if (pending.count() == 1) gm.decisions().prompt(pending);
            throw Confirmations.waiting(pending, "the owner (it grants a right)");
        }
        String why = node == null ? gm.roles().grantEffect(kind, role, until, by) : gm.roles().grantKind(node, role, until, by);
        if (why != null) throw new RpcException(403, "policy", why);
        Nodes.refresh(gm.server());
        // The receipt: the server's own rendering of the row, with [Undo] (the call's journal change restores the file).
        Journal.Change change = Journal.current();
        gm.decisions().grantReceipt(ownersRequest ? List.of(a.caller().requester()) : gm.policies().current().owners(), words, by);
        LOG.info("Almighty: granted {} (by {})", words, by);
        JsonObject out = new JsonObject();
        out.addProperty("kind", kind);
        out.addProperty("role", role.id());
        if (until != 0) out.addProperty("until", java.time.Instant.ofEpochMilli(until).atZone(zone).toOffsetDateTime().toString());
        out.addProperty("receipt", words);
        if (change != null) out.addProperty("change", change.id);
        return out;
    }

    /** The end of a proposed grant as the owner was shown it (set by the server at ask time, read at the approved replay). */
    public static final String GRANT_UNTIL = "_grant_until";

    /** The UUID a role proposal was made for (set by the server at ask time, checked at the approved replay). */
    public static final String ROLE_PLAYER = "_role_player";
}
