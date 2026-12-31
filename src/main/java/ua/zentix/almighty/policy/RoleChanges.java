package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.Effect;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The {@code role} and {@code grant} methods: a player's role or a time-bound row of the rights table,
 * applied at once or proposed to the owner by origin. The pure parts (ends, whether a change grants) are {@link RoleCalls}.
 */
public final class RoleChanges {
    private static final Logger LOG = LogUtils.getLogger();
    private final GmServer gm;

    public RoleChanges(GmServer gm) {
        this.gm = gm;
    }

    /**
     * {@code role {player, role, duration? | until?}}: give a player a role of the ladder (or
     * {@code clear}) in {@code config/almighty/roles.json}, as {@code /almighty role} does. Friction follows origin:
     * in-process (the console) as the owner; for a request, with that player's rights (admins and owners only, and
     * only roles below their own); the agent's own initiative applies at once only when it restricts (owners online
     * are told), and a grant waits for the owner's approval (a holder of {@code almighty.policy.approve}). Server thread.
     */
    public JsonObject role(Args a, GameProfile looked) throws RpcException {
        String name = a.string("player");
        String roleName = a.string("role").toLowerCase(Locale.ROOT);
        Role role = roleName.equals("clear") ? null : Role.parse(roleName);
        if (role == null && !roleName.equals("clear")) throw RpcException.badRequest("role: guest, member, builder, admin, or clear");
        // Before whose request it is: no right gives this one, so nobody is named as the one who can allow it.
        if (role == Role.OWNER) {
            throw RpcException.hard(Roles.OWNER_WAY).detail("plain", new JsonPrimitive(Roles.OWNER_WAY));
        }
        if (a.has("duration") && a.has("until")) throw RpcException.badRequest("duration or until, not both");
        long until = RoleCalls.end(a, gm.policies().current().timezone(), Instant.now());
        GameProfile profile = gm.people().person(name);
        // The cache lookup which may ask Mojang ran on the bridge thread: `looked`. A login mod's players are none of it.
        if (profile == null && Logins.check() == Logins.Check.NONE) profile = looked;
        if (profile == null) throw RpcException.notFound(gm.people().nobody(name));
        UUID id = Mc.id(profile);
        Roles.Grant before = gm.roles().grant(id);
        Role granter;
        String by;
        Confirmations.Pending approved = approval("role");
        boolean ownerApproved = approved != null;
        // An approval is bound to the player it was shown for, not to whoever holds that name now.
        if (ownerApproved && (!a.raw().has(ROLE_PLAYER) || !a.raw().get(ROLE_PLAYER).getAsString().equals(id.toString()))) {
            throw RpcException.conflict(name + " is not the player this was proposed for: not applied");
        }
        if (ownerApproved) {
            // An approval gives what its decider could give themself, never more (an admin holding a delegated
            // almighty.policy.approve gives roles below their own, bound by their own grant's end).
            granter = Nodes.role(approved.decider);
            by = approved.deciderName + " (approved)";
        } else if (a.caller().agent() == null) {
            granter = Role.OWNER;
            by = a.caller().name();
        } else if (a.caller().requester() != null) {
            Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
            granter = r.effective();
            by = r.ticket().name() + " via " + a.caller().name();
            if (!RoleCalls.givesRoles(granter)) {
                RpcException e = new RpcException(403, "policy", "Only admins and owners give roles");
                gm.gate().asks().notYours(e, r, "give roles", Role.ADMIN);
                throw e;
            }
        } else {
            by = a.caller().name() + " (on its own)";
            if (RoleCalls.grants(before, role, until)) {
                // A grant on the agent's own initiative: one owner's approval, as for a granting policy edit.
                String text = "role: the agent proposes " + Mc.name(profile) + " → " + roleName
                        + (until == 0 ? "" : " until " + minute(until));
                JsonObject proposal = a.raw().deepCopy();
                proposal.addProperty(ROLE_PLAYER, id.toString());
                Confirmations.Pending pending = gm.decisions().confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "role", proposal,
                        null, Node.POLICY_APPROVE, null, "the agent", text);
                // Whoever approves it holds a role above both the one given and the one replaced.
                Role reach = role == null ? Role.GUEST : role;
                if (before != null && before.role().compareTo(reach) > 0) reach = before.role();
                pending.needed = Role.values()[Math.min(reach.ordinal() + 1, Role.OWNER.ordinal())];
                if (pending.count() == 1) gm.decisions().prompt(pending);
                throw Confirmations.waiting(pending, "the owner (it grants a role)");
            }
            granter = Role.OWNER;
        }
        String why = gm.roles().setUntil(id, Mc.name(profile), role, until, granter,
                ownerApproved ? Roles.boundBy(approved.decider, granter)
                        : a.caller().agent() != null ? Roles.boundBy(a.caller().requester(), granter) : null, by);
        if (why != null) throw new RpcException(403, "policy", why);
        Nodes.refresh(gm.server());
        String note = RoleCalls.noEffect(role, id);
        // A grant on a ticket applies at once (an owner or admin asked), and the requester gets the server's own
        // rendering of it with [Undo], as grant's receipt: the GM's reading of their words, which others' text could steer.
        if (a.caller().agent() != null && a.caller().requester() != null && !ownerApproved
                && RoleCalls.grants(before, role, until)) {
            String words = "the " + roleName + " role for " + Mc.name(profile) + (until == 0 ? ", always" : ", until "
                    + minute(until).toString().replace('T', ' ')) + (note == null ? "" : " (" + note + ")");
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
        if (until != 0) out.addProperty("until", at(until).toOffsetDateTime().toString());
        JsonObject undo = new JsonObject();
        undo.addProperty("player", Mc.name(profile));
        undo.addProperty("role", before == null ? "clear" : before.role().id());
        if (before != null && before.until() != 0) {
            out.addProperty("previous_until", at(before.until()).toOffsetDateTime().toString());
        }
        out.addProperty("previous", before == null ? "none" : before.role().id());
        if (Nodes.known(id)) out.addProperty("holds", Nodes.role(id).id());
        if (note != null) out.addProperty("note", note);
        out.add("undo", undo);
        return out;
    }

    /**
     * {@code grant {kind, role, until? ("HH:MM" | "tonight") | duration? | always?}} ("words never grant
     * rights"): the agent proposes a time-bound row of the rights table from the owner's words ("members may use
     * explosives tonight"), stored in {@code kind-grants.json} beside the owner's clicked grants. {@code kind} is an
     * effect kind or a method node; never one of {@link Roles#NEVER_GRANTED}, never to guests
     * or owners. Origin friction: from the console, an in-process call or the owner's own request it applies at once,
     * and the owner always gets a server-rendered receipt of the row with [Undo] (the row is the GM's reading of the
     * words, which others' text in its context could steer); from any other origin it waits for the owner's click on a
     * server-rendered summary ({@code almighty.policy.approve}). Server thread.
     */
    public JsonObject grant(Args a) throws RpcException {
        String kind = a.string("kind");
        if (a.string("role").equalsIgnoreCase("clear")) return clear(a, kind);
        Role role = Role.parse(a.string("role").toLowerCase(Locale.ROOT));
        if (role == null || role == Role.GUEST || role == Role.OWNER) {
            throw RpcException.badRequest("role: member, builder or admin (that role and up)");
        }
        Node node = null;
        if (!Profiles.KINDS.contains(kind)) {
            node = Node.byId(kind);
            if (node == null) throw RpcException.badRequest("kind: an effect kind (" + String.join(", ", Profiles.KINDS)
                    + ") or a method node such as bots.admin");
        }
        int given = (a.has("until") ? 1 : 0) + (a.has("duration") ? 1 : 0) + (a.bool("always", false) ? 1 : 0);
        if (given != 1) throw RpcException.badRequest("one of until (\"HH:MM\" or \"tonight\"), duration (30m, 3h, 2d) or always: true");
        ZoneId zone = gm.policies().current().timezone();
        long until = RoleCalls.end(a, zone, Instant.now());
        Confirmations.Pending approved = approval("grant");
        boolean ownerApproved = approved != null;
        // The end the owner was shown, fixed when it was proposed (server-set; never from the agent's own call).
        if (ownerApproved && a.raw().get(GRANT_UNTIL) instanceof JsonPrimitive u) until = u.getAsLong();
        String words = (node == null ? Effect.words(kind) + " (" + kind + ")" : node.description() + " (" + node.key() + ")")
                + " for " + role.id() + "s and up, " + (until == 0 ? "always" : "until "
                + minute(until).toString().replace('T', ' '));
        boolean ownersRequest = a.caller().requester() != null
                && gm.gate().rights(a.caller(), a.raw()).owner();
        String by;
        if (a.caller().agent() == null) by = a.caller().name();
        else if (ownerApproved) by = approved.deciderName + " (approved)";
        else if (ownersRequest) by = gm.gate().rights(a.caller(), a.raw()).ticket().name() + "'s words via " + a.caller().name();
        else {
            // Any other origin: the owner's own click on the server's summary, never the agent's words.
            JsonObject proposal = a.raw().deepCopy();
            proposal.addProperty(GRANT_UNTIL, until);
            Confirmations.Pending pending = gm.decisions().confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "grant", proposal,
                    null, Node.POLICY_APPROVE, null, "the agent", "grant: the agent proposes " + words);
            // A right lifted for a role is the owner's table: only an owner approves it.
            pending.needed = Role.OWNER;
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
        if (until != 0) out.addProperty("until", at(until).toOffsetDateTime().toString());
        out.addProperty("receipt", words);
        if (change != null) out.addProperty("change", change.id);
        return out;
    }

    /**
     * Ends a lifted right before its time: whoever could have given it at once, the console or an owner's request. The store
     * keeps the row for the change's undo.
     */
    private JsonObject clear(Args a, String kind) throws RpcException {
        if (a.caller().agent() != null) {
            Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
            if (a.caller().requester() == null || !r.owner()) {
                RpcException e = new RpcException(403, "policy", "Only the owner ends a right given to a role");
                gm.gate().asks().notYours(e, r, "end a right given to a role", Role.OWNER);
                throw e;
            }
        }
        Roles.KindGrant was = gm.roles().kindGrants().stream().filter(g -> ua.zentix.almighty.policy.rights.HeldRights.bare(g).equals(kind)).findFirst()
                .orElseThrow(() -> RpcException.notFound("No right " + kind + " is given to a role now"));
        gm.roles().clearKey(was.node());
        Nodes.refresh(gm.server());
        LOG.info("Almighty: {} for {} and up ended (by {})", kind, was.role().id(), a.caller().name());
        JsonObject out = new JsonObject();
        out.addProperty("kind", kind);
        out.addProperty("role", "clear");
        out.addProperty("previous", was.role().id());
        if (was.until() != 0) out.addProperty("previous_until", at(was.until()).toOffsetDateTime().toString());
        return out;
    }

    /** The proposal of {@code method} whose approval by an owner (a holder of {@code almighty.policy.approve}) runs now, or null. */
    private static Confirmations.Pending approval(String method) {
        Confirmations.Pending p = Confirmations.running();
        return p != null && p.kind == Confirmations.Kind.ADMIN && p.method.equals(method) && p.node == Node.POLICY_APPROVE && p.decider != null ? p : null;
    }

    private ZonedDateTime at(long millis) {
        return Instant.ofEpochMilli(millis).atZone(gm.policies().current().timezone());
    }

    /** An end as people are told it: the policy's time zone, to the minute. */
    private LocalDateTime minute(long millis) {
        return at(millis).toLocalDateTime().withSecond(0).withNano(0);
    }

    /** The end of a proposed grant as the owner was shown it (set by the server at ask time, read at the approved replay). */
    public static final String GRANT_UNTIL = "_grant_until";

    /** The UUID a role proposal was made for (set by the server at ask time, checked at the approved replay). */
    public static final String ROLE_PLAYER = "_role_player";
}
