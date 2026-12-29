package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate.Rights;

import java.util.Set;

/**
 * Asking whoever can allow what the gate refused (F10, E2.7, ADR-2): an admin for the owner's {@code ask_admin} kinds,
 * the owners at once on an {@code ask_owner_now} profile, the inbox when nobody who could allow it is online, and the
 * fields every policy refusal carries saying who can allow it ({@link #explain}, {@link #notYours}). The rights table
 * decides ({@link Gate#check}); this class only asks and tells.
 */
public final class OwnerAsks {
    private final Gate gate;

    OwnerAsks(Gate gate) {
        this.gate = gate;
    }

    /**
     * The owner's {@code [safety] ask_admin}: a request above the requester's rights (or the agent's own call above its
     * floor) of a listed kind waits for an admin who holds {@code node} (202 {@code pending}); for commands the kinds are
     * the effects' ({@code EffectDecisions.decide}, E1.6), for other methods the method. Limited and merged as admin asks are.
     */
    public void askAdmins(Caller caller, String method, JsonObject params, Rights r, Node node,
                          java.util.List<ua.zentix.almighty.policy.effect.Effect> effects) throws RpcException {
        Confirmations.Pending p = gate.confirmations().ask(Confirmations.Kind.ADMIN, caller, method, params, null, node,
                r.ticket() == null ? null : r.ticket().player(), r.ticket() == null ? "agent " + r.agent() : r.ticket().name(), null, effects);
        if (p.count == 1) gate.prompter().prompt(p);
        throw Confirmations.waiting(p, "an admin");
    }

    /**
     * Told when an ask finds nobody online who could allow it (E2.7): the server tells the player in their language
     * that {@code names} can allow it and are not online, and ends their status line.
     */
    public interface NotOnline {
        void tell(Tickets.Ticket ticket, String names);
    }

    private NotOnline notOnline = (t, names) -> {};

    public void notOnline(NotOnline n) {
        this.notOnline = n;
    }

    /** The owner's {@code [safety] confirm_first}, read from the table's ask column (E2.7): what the requester confirms. */
    public Set<String> confirmFirst() {
        return gate.table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_ALLOW, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_REQUESTER);
    }

    /** The owner's {@code [safety] ask_admin}, from the ask column: what an admin may decide when it is refused. */
    public Set<String> askAdmin() {
        return gate.table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_REFUSE, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_ADMIN);
    }

    /** Whether the ask column puts anything refused to the owners at once (the profile's {@code above_rights = "ask_owner_now"}). */
    boolean asksOwnerNow() {
        return gate.table().askKeys(ua.zentix.almighty.policy.rights.RightsTable.Ask.ON_REFUSE, ua.zentix.almighty.policy.rights.RightsCompiler.ASK_OWNER).contains("*");
    }

    /**
     * F10, the owner's one line: on a profile whose {@code above_rights} is {@code ask_owner_now} (the friends
     * templates; never public), a verified player's request beyond their rights is put at once
     * to the owners online (and admins who hold the right and {@code approve}) as one private line: [Allow] runs this
     * call once with the decider's rights (the {@code ask_admin} path), [Tonight] and [Always] also give the right to
     * the requester's role (owners only; only rights up to a builder's), [Deny] quiets that right from that player
     * for the evening. The refusal stays a 403 for the agent, with {@code asked: true}, {@code asking} and the
     * {@code id} to poll. Limits are the admin asks' ([defaults] admin_ask_minutes and admin_asks_per_hour, identical asks merged) and at most owner_asks_per_hour
     * such lines per decider an hour ({@code [defaults] owner_asks_per_hour}, 6); never on a public preset, never to guests.
     */
    void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Node node, RpcException e) {
        ownerAsk(caller, method, params, r, node, gate.lowestHolding(node), gate.ceilingHolds(r, node), node.id(), node.description(), null, null, e);
    }

    /**
     * The same ask for effect kinds (F5): the decider needs {@code command} and the role {@code needed};
     * {@code grantKinds} the kinds [Members, tonight/always] would give, or null for [Allow]/[Deny] only.
     */
    public void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Role needed, String quietKey, String what,
                         java.util.List<String> grantKinds, java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, RpcException e) {
        ownerAsk(caller, method, params, r, Node.COMMAND, needed, r.ceiling().atLeast(needed), quietKey, what, grantKinds, effects, e);
    }

    private void ownerAsk(Caller caller, String method, JsonObject params, Rights r, Node node, Role needed, boolean withinCeiling,
                          String quietKey, String what, java.util.List<String> grantKinds,
                          java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, RpcException e) {
        if (gate.confirmations() == null || r.ticket() == null || !r.ticket().verified() || !Nodes.dedicated()) return;
        if (!asksOwnerNow() || gate.policies().current().preset() == Policy.Preset.PUBLIC) return;
        if (needed.compareTo(Role.ADMIN) > 0 || !withinCeiling) return;
        String plain = e.details().get("plain").getAsString();
        if (gate.confirmations().quieted(r.ticket().player(), quietKey)) {
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            e.detail("plain", plain + " The owner already said no to this tonight.");
            return;
        }
        java.util.List<String> deciders = Nodes.onlineDeciders(node, needed, r.ticket().player());
        // ADR-2 (E2.7): nobody who could allow it is online. Not a wait for nobody: the refusal says so, the ask waits in
        // their inbox (/almighty inbox, the digest when they come back), and the player is told and their request closed.
        // Whoever could allow it are the owners (named once seen this run, else "the server owner") and, for rights an
        // admin may give, the admins; someone of them online who cannot decide (no approve) is not "away": the plain
        // refusal stands then, as before.
        boolean nobodyOnline = deciders.isEmpty();
        java.util.List<String> offline = new java.util.ArrayList<>();
        if (nobodyOnline) {
            java.util.List<String> could = Nodes.deciders(needed, r.ticket().player());
            if (could.isEmpty()) return;
            boolean unnamed = false;
            for (String n : could) {
                if (n == null) unnamed = true;
                else if (Nodes.online(n)) return;
                else offline.add(n);
            }
            if (unnamed && offline.isEmpty()) offline.add("the server owner");
        }
        Confirmations.Pending p;
        try {
            p = gate.confirmations().ask(Confirmations.Kind.ADMIN, caller, method, params, null, node, r.ticket().player(), r.ticket().name(),
                    null, effects);
        } catch (RpcException limit) {
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            return;
        }
        if (p.count == 1) {
            // Set once, as the owner's line shows them: a merged repeat (another player's identical call, which may
            // mean other kinds or another role) never changes what [Members, …] or [Deny] act on (review of #156).
            p.ownerAsk = true;
            p.quietKey = quietKey;
            p.what = what;
            p.needed = needed;
            // A right is given to a role only up to a builder's, and never to guests: on a public or private preset
            // the guest floor is every stranger and every guest-floor agent (review of #152).
            boolean grantable = node != Node.COMMAND ? needed.compareTo(Role.BUILDER) <= 0 : grantKinds != null;
            if (grantable && r.effective() != Role.GUEST) {
                p.grantKinds = grantKinds;
                p.grantRole = r.effective();
            }
            gate.prompter().prompt(p);
        }
        if (nobodyOnline) {
            String names = String.join(" or ", offline);
            // A merged repeat (the agent asking again) neither tells the player again nor closes anything.
            if (p.count == 1) notOnline.tell(r.ticket(), names);
            e.detail("asked", new com.google.gson.JsonPrimitive(false));
            e.detail("not_online", new com.google.gson.JsonPrimitive(true));
            e.detail("inbox", new com.google.gson.JsonPrimitive(true));
            e.detail("id", p.id);
            e.detail("plain", plain + " " + (offline.size() == 1 ? "They are not" : "None of them is") + " online now; the request waits in "
                    + (offline.size() == 1 ? "their" : "the") + " inbox, and " + r.ticket().name() + " was told so.");
            return;
        }
        String names = deciders.size() == 1 ? deciders.get(0)
                : String.join(", ", deciders.subList(0, deciders.size() - 1)) + " and " + deciders.get(deciders.size() - 1);
        e.detail("asked", new com.google.gson.JsonPrimitive(true));
        e.detail("asking", names);
        e.detail("id", p.id);
        e.detail("plain", plain + " Asked " + names + ".");
    }

    /**
     * Principle 4 (G18): a policy refusal raised without saying who can allow it (a zone, a content limit, a claim, a
     * node) gets {@code who_can_allow} (the owners, {@code owners} as {@link Nodes#deciders} names them: null for one
     * never seen) and {@code plain} (its own message, then who can allow it). What a refusal says itself is kept. Pure.
     */
    public static void explain(RpcException e, java.util.List<String> owners) {
        JsonObject d = e.details();
        if (d != null && d.has("hard")) {
            if (!d.has("who_can_allow")) e.detail("who_can_allow", new JsonArray());
            if (!d.has("plain")) {
                String why = e.getMessage() == null ? "Refused" : e.getMessage().strip();
                e.detail("plain", (why.endsWith(".") ? why : why + ".") + " No right on this server allows it.");
            }
            return;
        }
        if (d == null || !d.has("who_can_allow")) {
            JsonArray who = new JsonArray();
            for (String n : owners) if (n != null) who.add(n);
            e.detail("who_can_allow", who);
        }
        if (e.details().has("plain")) return;
        e.detail("plain", plain(e.getMessage(), ua.zentix.almighty.platform.JsonFields.strings(e.details().get("who_can_allow"))));
    }

    /**
     * Who can allow it, as a sentence starts: the names ("Ann", "Ann, Bob or Cy"; null, an owner never seen, left
     * out), or "The server owner" when none is named.
     */
    public static String whoCanAllow(java.util.List<String> owners) {
        java.util.List<String> named = owners.stream().filter(java.util.Objects::nonNull).toList();
        return named.isEmpty() ? "The server owner"
                : named.size() == 1 ? named.get(0) : String.join(", ", named.subList(0, named.size() - 1)) + " or " + named.get(named.size() - 1);
    }

    /** A refusal's plain line: why (null: "Refused"), then who can allow it ({@link #whoCanAllow}). */
    public static String plain(String why, java.util.List<String> owners) {
        String w = why == null ? "Refused" : why.strip();
        return (w.endsWith(".") ? w : w + ".") + " " + whoCanAllow(owners) + " can allow it.";
    }

    /**
     * Principle 5 with no owner online (E3.9, ADR-2): what undo cannot restore waits for an owner, and none is here. Not a
     * wait for nobody: the refusal names the owners ({@code who_can_allow}) and says they are not online now; a player's
     * request is kept in the owners' inbox (an ask only an owner decides, {@code /almighty inbox}, the digest when they
     * come back), the player is told and their request closed. The agent's own initiative has nobody to tell: the
     * refusal alone. A merged repeat neither tells nor closes again.
     */
    public void ownerDecidesOffline(Caller caller, String method, JsonObject params, Rights r, String what,
                                    java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, RpcException e) {
        java.util.List<String> could = Nodes.deciders(Role.OWNER, r.ticket() == null ? null : r.ticket().player());
        java.util.List<String> named = new java.util.ArrayList<>();
        for (String n : could) if (n != null) named.add(n);
        JsonArray who = new JsonArray();
        named.forEach(who::add);
        String names = named.isEmpty() ? "the server owner" : String.join(" or ", named);
        e.detail("missing", what);
        e.detail("who_can_allow", who);
        e.detail("asked", new com.google.gson.JsonPrimitive(false));
        e.detail("not_online", new com.google.gson.JsonPrimitive(true));
        boolean kept = false;
        if (r.ticket() != null && gate.confirmations() != null) {
            try {
                Confirmations.Pending p = gate.confirmations().ask(Confirmations.Kind.ADMIN, caller, method, params, null, Node.COMMAND,
                        r.ticket().player(), r.ticket().name(), null, effects);
                kept = true;
                e.detail("id", p.id);
                if (p.count == 1) {
                    p.needed = Role.OWNER;
                    p.what = what;
                    gate.prompter().prompt(p);
                    notOnline.tell(r.ticket(), names);
                }
            } catch (RpcException limit) {
                // The ask limits (per player, per hour) were reached: the refusal alone.
            }
        }
        e.detail("inbox", new com.google.gson.JsonPrimitive(kept));
        e.detail("plain", "Undo cannot bring this back (" + what + "), so " + names + " decides first, and "
                + (named.size() > 1 ? "none of them is" : "they are not") + " online now"
                + (kept ? "; the request waits in " + (named.size() > 1 ? "the" : "their") + " inbox, and " + r.ticket().name() + " was told so." : "."));
    }

    /**
     * F10: what a "not yours" refusal tells the agent to relay. {@code missing}: the right in plain words;
     * {@code who_can_allow}: who could give it (names of the owners and the admins online on a private or friends
     * server; {@code ["staff"]} on a public one, whose staff are not named to strangers; nobody in single-player);
     * {@code plain}: one sentence to pass on. Never a command that grants it (a result is the agent's to read, and
     * an executable grant would be one copy away from being run).
     */
    public void notYours(RpcException e, Rights r, Node node) {
        notYours(e, r, node.description(), gate.lowestHolding(node), !gate.ceilingHolds(r, node));
    }

    /**
     * The same fields for a right by effect (F5): {@code what} in plain words, {@code needed} the lowest role that holds
     * it in the world's profile.
     */
    public void notYours(RpcException e, Rights r, String what, Role needed) {
        notYours(e, r, what, needed, !r.ceiling().atLeast(needed));
    }

    /** {@code ceiling}: whether the agent's ceiling refuses it, so only an owner can change that. */
    private void notYours(RpcException e, Rights r, String what, Role needed, boolean ceiling) {
        e.detail("missing", what);
        // Somebody who asked in this work holds it: they are the one who can allow it, and the refusal says how.
        Gate.Narrowed own = ceiling ? null : gate.narrowed(r, needed);
        if (own != null) {
            JsonArray who = new JsonArray();
            who.add(own.name());
            e.detail("who_can_allow", who);
            e.detail("plain", own.way().formatted(what));
            return;
        }
        Allowers a = allowers(r, needed, ceiling);
        e.detail("who_can_allow", a.who());
        String beyond = ceiling ? "This is beyond what this game master may ever do on this server"
                : r.ticket() != null ? "This is beyond " + r.ticket().name() + "'s rights here"
                : "This is beyond what the game master may do here on its own";
        e.detail("plain", beyond + " (" + what + "). " + a.sentence());
    }

    /**
     * #618: who can give {@code r} the right {@code node}, as the sentence a refusal of it ends with ("Ann can allow
     * it."), for what the GM host withholds without a call to refuse: a mind's own missing power, or one a speaker lacks.
     */
    public String canAllow(Rights r, Node node) {
        return allowers(r, gate.lowestHolding(node), !gate.ceilingHolds(r, node)).sentence();
    }

    /** Who could give a right ({@code who}, the names a refusal lists) and {@code names} as a sentence starts (null: nobody). */
    private record Allowers(JsonArray who, String names) {
        String sentence() {
            return names == null ? "Nobody here can allow it." : names + " can allow it.";
        }
    }

    private Allowers allowers(Rights r, Role needed, boolean ceiling) {
        JsonArray who = new JsonArray();
        String names;
        if (!Nodes.dedicated()) {
            // Single-player or LAN: the host decides (F16), unless it is the host who asks.
            String host = Nodes.hostName();
            names = host == null || (r.ticket() != null && r.ticket().player().equals(Nodes.host())) ? null : host;
            if (names != null) who.add(names);
        } else if (gate.policies().current().preset() == Policy.Preset.PUBLIC) {
            who.add("staff");
            names = "The server's staff";
        } else {
            // The agent's ceiling and floor are the owner's file, and an unverified player is a guest whatever role an
            // admin grants: only an owner can change those. Otherwise owners and the admins online.
            boolean ownerOnly = ceiling || r.ticket() == null || !r.ticket().verified();
            java.util.List<String> d = Nodes.deciders(ownerOnly ? Role.OWNER : needed, r.ticket() == null ? null : r.ticket().player());
            java.util.List<String> named = new java.util.ArrayList<>();
            for (String n : d) if (n != null) named.add(n);
            named.forEach(who::add);
            names = d.isEmpty() ? null : whoCanAllow(named);
            if (named.size() < d.size() && !named.isEmpty()) names += " or the server owner";
        }
        return new Allowers(who, names);
    }
}
