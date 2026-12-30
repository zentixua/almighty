package ua.zentix.almighty.command;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.mcp.signin.SignInCommand;
import java.io.IOException;
import java.time.Duration;

/**
 * The policy commands of /almighty: the owner's answers (decide, grant, show, inbox), grants, roles, owners, scripts and the policy's undo.
 */
final class PolicyCommands {
    private PolicyCommands() {}

    static int decide(CommandSourceStack source, String nonce, boolean allow) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        // Only the player's own typing (or click) answers, never a command run as them (execute as …): Mc.typedBy.
        net.minecraft.server.level.ServerPlayer by = Mc.typedBy(source);
        if (by == null && (source.getEntity() != null || !Mc.has(source, 4))) {
            source.sendFailure(Component.literal("Only a player or the console can answer"));
            return 0;
        }
        // One deny node for both: a sign-in code is 4 digits, a confirmation nonce 8 hex characters.
        if (!allow && SignInCommand.isCode(nonce) && Mc.has(source, 4)) return SignInCommand.deny(source, nonce);
        var answer = gm.decisions().decide(nonce, by, allow);
        gm.audit().owner(source.getTextName(), allow ? "confirm" : "deny", answer.log());
        // One line for whoever answered, in their language: what was allowed or cancelled, or why nothing happened.
        if (answer.decided()) source.sendSuccess(answer::line, false);
        else source.sendFailure(answer.line());
        return answer.decided() ? 1 : 0;
    }

    /** {@code /almighty grant <nonce> tonight|always}: only the player's own typing or click, or the console. */
    static int grant(CommandSourceStack source, String nonce, boolean always) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        net.minecraft.server.level.ServerPlayer by = Mc.typedBy(source);
        if (by == null && (source.getEntity() != null || !Mc.has(source, 4))) {
            source.sendFailure(Component.literal("Only a player or the console can answer"));
            return 0;
        }
        var answer = gm.decisions().grant(nonce, by, always);
        gm.audit().owner(source.getTextName(), "grant", answer.log());
        if (answer.decided()) source.sendSuccess(answer::line, false);
        else source.sendFailure(answer.line());
        return answer.decided() ? 1 : 0;
    }

    /** {@code /almighty grants}: the rights given to whole roles by answers to asks (F10), and until when. */
    static int grants(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        var list = gm.roles().kindGrants();
        StringBuilder out = new StringBuilder("Rights given to roles (" + list.size() + "):");
        for (var g : list) {
            out.append("\n").append(g.role().id()).append(": ").append(g.node()).append(g.until() == 0 ? ", always"
                    : ", until " + AlmightyCommand.clock(java.time.Instant.ofEpochMilli(g.until()).toString(), gm.policies().current().timezone()))
                    .append(" (by ").append(g.by()).append(") — /almighty grants clear ").append(g.node());
        }
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return list.size();
    }

    static int clearGrant(CommandSourceStack source, String right) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        String id = right.startsWith("almighty.") ? right.substring("almighty.".length()) : right;
        if (id.startsWith(ua.zentix.almighty.policy.Roles.EFFECT) && gm.roles().clearKey(id)) {
            gm.audit().owner(source.getTextName(), "grants clear", id);
            source.sendSuccess(() -> Component.literal("Taken back: " + id), true);
            return 1;
        }
        for (ua.zentix.almighty.policy.Node n : ua.zentix.almighty.policy.Node.values()) {
            if (n.id().equals(id) && gm.roles().clearKind(n)) {
                gm.audit().owner(source.getTextName(), "grants clear", n.key());
                source.sendSuccess(() -> Component.literal("Taken back: " + n.key()), true);
                return 1;
            }
        }
        source.sendFailure(Component.literal("No right given to a role by that name: " + right));
        return 0;
    }

    /**
     * The exact call of a question, a {@code page} of a long one, for whoever was shown it: the player it asks (requester kind), an admin who may
     * decide it, or the console. The nonce is only ever shown to them; an unknown or foreign one says nothing more.
     */
    static int show(CommandSourceStack source, String nonce, int page) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        net.minecraft.server.level.ServerPlayer by = Mc.typedBy(source);
        java.util.UUID id = by == null ? null : by.getUUID();
        var p = gm.decisions().confirmations().byNonce(nonce, id);
        boolean may = p != null && (id == null ? source.getEntity() == null && Mc.has(source, 4)
                : p.kind == ua.zentix.almighty.policy.Confirmations.Kind.REQUESTER ? id.equals(p.confirmer)
                : ua.zentix.almighty.policy.Decisions.mayDecide(id, p));
        if (may && page > p.pages) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.decide.no_page", ua.zentix.almighty.feed.GmMessages.language(by), String.valueOf(p.pages)));
            return 0;
        }
        // Its first page stays readable once it ended; the rest went with the call.
        if (!may || page > 1 && p.page(page) == null) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.decide.gone", ua.zentix.almighty.feed.GmMessages.language(by)));
            return 0;
        }
        Component line = ua.zentix.almighty.policy.Prompts.show(p, page, ua.zentix.almighty.feed.GmMessages.language(by));
        source.sendSuccess(() -> line, false);
        return 1;
    }

    /** Admin requests the viewer may decide (the console sees all). */
    static int inbox(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        java.util.UUID id = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer p ? p.getUUID() : null;
        String lang = ua.zentix.almighty.feed.GmMessages.language(source.getEntity() instanceof net.minecraft.server.level.ServerPlayer q ? q : null);
        int n = 0;
        for (var p : gm.decisions().confirmations().waitingForAdmins()) {
            if (id == null ? !Mc.has(source, 4) : !ua.zentix.almighty.policy.Decisions.mayDecide(id, p)) continue;
            // The console and Bedrock players cannot click: the typed commands and the exact call written out.
            Component line = ua.zentix.almighty.policy.Prompts.inboxLine(p, lang, id == null || ua.zentix.almighty.policy.Identity.bedrock(id));
            source.sendSuccess(() -> line, false);
            n++;
        }
        if (n == 0) source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.inbox.none", lang), false);
        return n;
    }

    /** A player by name: online, else the server's profile cache (players who joined before). */
    static com.mojang.authlib.GameProfile profile(CommandSourceStack source, String name) {
        var online = Mc.playerByName(source.getServer(), name);
        if (online != null) return online.getGameProfile();
        return Mc.cachedProfile(source.getServer(), name);
    }

    static int role(CommandSourceStack source, String name, String roleName, String durationText) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        ua.zentix.almighty.policy.Role granter;
        String by;
        if (Mc.typedBy(source) instanceof net.minecraft.server.level.ServerPlayer p) {
            granter = ua.zentix.almighty.policy.Identity.verified(p.getUUID()) ? ua.zentix.almighty.policy.Nodes.role(p.getUUID())
                    : ua.zentix.almighty.policy.Role.GUEST;
            by = Mc.name(p.getGameProfile());
        } else if (Mc.has(source, 4) && source.getEntity() == null) {
            granter = ua.zentix.almighty.policy.Role.OWNER;
            by = source.getTextName();
        } else {
            source.sendFailure(Component.literal("Roles are given by admins and the console"));
            return 0;
        }
        if (!ua.zentix.almighty.policy.RoleCalls.givesRoles(granter)) {
            source.sendFailure(Component.literal("Only admins and owners give roles"));
            return 0;
        }
        var profile = profile(source, name);
        if (profile == null) {
            source.sendFailure(Component.literal("No player " + name + " (they must have joined this server)"));
            return 0;
        }
        ua.zentix.almighty.policy.Role role = roleName.equals("clear") ? null : ua.zentix.almighty.policy.Role.parse(roleName);
        if (role == null && !roleName.equals("clear")) {
            source.sendFailure(Component.literal("Role: guest, member, builder, admin, or clear"));
            return 0;
        }
        java.time.Duration d = null;
        if (durationText != null) {
            d = ua.zentix.almighty.policy.Roles.parse(durationText);
            if (d == null) {
                source.sendFailure(Component.literal("Duration such as 30m, 3h, 2d"));
                return 0;
            }
        }
        String why = gm.roles().set(Mc.id(profile), Mc.name(profile), role, d, granter,
                source.getEntity() instanceof net.minecraft.server.level.ServerPlayer p ? ua.zentix.almighty.policy.Roles.boundBy(p.getUUID(), granter) : null, by);
        if (why != null) {
            source.sendFailure(Component.literal(why));
            return 0;
        }
        String text = role == null ? Mc.name(profile) + " no longer has a granted role"
                : Mc.name(profile) + " is " + role.id() + (d == null ? "" : " for " + durationText + ", until "
                        + AlmightyCommand.until(java.time.Instant.now().plus(d), gm.policies().current().timezone()));
        gm.audit().owner(by, "role", text);
        source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line(text), true);
        return 1;
    }

    /** Owners are UUIDs in policy.toml: added and removed by the owner (level 4), the file validated and reloaded. */
    static int owners(CommandSourceStack source, String name, boolean add) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null || gm.policies().file() == null) return 0;
        var profile = profile(source, name);
        if (profile == null) {
            source.sendFailure(Component.literal("No player " + name + " (they must have joined this server)"));
            return 0;
        }
        java.util.Set<java.util.UUID> owners = new java.util.LinkedHashSet<>(gm.policies().current().owners());
        if (add) owners.add(Mc.id(profile));
        else owners.remove(Mc.id(profile));
        // PolicyFile.owners refuses to remove the last owner, as the file route does.
        try {
            String why = ua.zentix.almighty.policy.PolicyFile.owners(gm.policies().file(), owners);
            if (why == null) why = gm.policies().reload();
            if (why != null) {
                source.sendFailure(Component.literal("policy.toml not changed: " + why));
                return 0;
            }
        } catch (IOException e) {
            source.sendFailure(Component.literal("Cannot write policy.toml: " + e.getMessage()));
            return 0;
        }
        boolean verified = ua.zentix.almighty.policy.Identity.verified(Mc.id(profile));
        gm.audit().owner(source.getTextName(), add ? "owner add" : "owner remove", Mc.name(profile) + " " + Mc.id(profile));
        source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line((add ? "Owner added: " : "Owner removed: ") + Mc.name(profile)
                + (add && !verified ? " (their UUID is not verified on this server, so they act as a guest until it is)" : "")), true);
        return 1;
    }

    /** {@code /almighty script approve|revoke <name>}: pin the file's hash (it runs by name until it changes) or drop it. */
    static int script(CommandSourceStack source, String name, boolean approve) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        String why = gm.files().approve(name, approve);
        gm.audit().owner(source.getTextName(), approve ? "script approve" : "script revoke", name + (why == null ? "" : ": " + why));
        if (why != null) {
            source.sendFailure(Component.literal(why));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(approve ? "Approved script " + name + ": agents with almighty.scripts.run may run it by name until the file changes"
                : "Script " + name + " is no longer approved"), true);
        return 1;
    }

    static int scripts(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        try {
            var list = gm.files().approvedList();
            source.sendSuccess(() -> Component.literal(list.isEmpty() ? "No approved scripts" : "Approved scripts: " + list), false);
            return list.size();
        } catch (java.io.IOException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    /** {@code /almighty policy undo}: put back the policy.toml saved before the last change (by the agent or by you). */
    static int policyUndo(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        String why = gm.files().undoByOwner();
        gm.audit().owner(source.getTextName(), "policy undo", why == null ? "restored" : "refused: " + why);
        if (why != null) {
            source.sendFailure(Component.literal("Policy not changed: " + why));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Policy restored: preset " + gm.policies().current().preset().id()), true);
        return 1;
    }
}
