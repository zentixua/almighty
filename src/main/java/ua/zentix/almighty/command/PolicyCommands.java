package ua.zentix.almighty.command;

import com.mojang.authlib.GameProfile;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.mcp.signin.SignInCommand;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.PolicyFile;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.RoleCalls;
import ua.zentix.almighty.policy.Roles;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * The policy commands of /almighty: the owner's answers (decide, grant, show, inbox), grants, roles, owners, scripts and the policy's undo.
 */
final class PolicyCommands {
    private PolicyCommands() {}

    static int decide(GmServer gm, CommandSourceStack source, String nonce, boolean allow) {
        if (!mayAnswer(source)) return 0;
        // One deny node for both: a sign-in code is 4 digits, a confirmation nonce 8 hex characters.
        if (!allow && SignInCommand.isCode(nonce) && Mc.has(source, 4)) return SignInCommand.deny(source, nonce);
        return answered(gm, source, allow ? "confirm" : "deny", gm.decisions().decide(nonce, Mc.typedBy(source), allow));
    }

    /** {@code /almighty grant <nonce> tonight|always}. */
    static int grant(GmServer gm, CommandSourceStack source, String nonce, boolean always) {
        if (!mayAnswer(source)) return 0;
        return answered(gm, source, "grant", gm.decisions().grant(nonce, Mc.typedBy(source), always));
    }

    /** Only the player's own typing or click answers, or the console, never a command run as them (execute as …): {@code Mc.typedBy}. */
    private static boolean mayAnswer(CommandSourceStack source) {
        if (Mc.typedBy(source) != null || source.getEntity() == null && Mc.has(source, 4)) return true;
        source.sendFailure(Component.literal("Only a player or the console can answer"));
        return false;
    }

    /** One line for whoever answered, in their language: what was allowed or cancelled, or why nothing happened. */
    private static int answered(GmServer gm, CommandSourceStack source, String what, Decisions.Answer answer) {
        gm.audit().owner(source.getTextName(), what, answer.log());
        if (answer.decided()) source.sendSuccess(answer::line, false);
        else source.sendFailure(answer.line());
        return answer.decided() ? 1 : 0;
    }

    /** {@code /almighty grants}: the rights given to whole roles by answers to asks, and until when. */
    static int grants(GmServer gm, CommandSourceStack source) {
        var list = gm.roles().kindGrants();
        StringBuilder out = new StringBuilder("Rights given to roles (" + list.size() + "):");
        for (var g : list) {
            out.append("\n").append(g.role().id()).append(": ").append(g.node()).append(g.until() == 0 ? ", always"
                    : ", until " + AlmightyCommand.clock(Instant.ofEpochMilli(g.until()).toString(), gm.policies().current().timezone()))
                    .append(" (by ").append(g.by()).append(") — /almighty grants clear ").append(g.node());
        }
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return list.size();
    }

    static int clearGrant(GmServer gm, CommandSourceStack source, String right) {
        String id = right.startsWith("almighty.") ? right.substring("almighty.".length()) : right;
        if (id.startsWith(Roles.EFFECT) && gm.roles().clearKey(id)) {
            gm.audit().owner(source.getTextName(), "grants clear", id);
            source.sendSuccess(() -> Component.literal("Taken back: " + id), true);
            return 1;
        }
        for (Node n : Node.values()) {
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
    static int show(GmServer gm, CommandSourceStack source, String nonce, int page) {
        ServerPlayer by = Mc.typedBy(source);
        UUID id = by == null ? null : by.getUUID();
        var p = gm.decisions().confirmations().byNonce(nonce, id);
        boolean may = p != null && (id == null ? source.getEntity() == null && Mc.has(source, 4)
                : p.kind == Confirmations.Kind.REQUESTER ? id.equals(p.confirmer)
                : Decisions.mayDecide(id, p));
        if (may && page > p.pages) {
            source.sendFailure(Prompts.line("almighty.decide.no_page", GmMessages.language(by), String.valueOf(p.pages)));
            return 0;
        }
        // Its first page stays readable once it ended; the rest went with the call.
        if (!may || page > 1 && p.page(page) == null) {
            source.sendFailure(Prompts.line("almighty.decide.gone", GmMessages.language(by)));
            return 0;
        }
        Component line = Prompts.show(p, page, GmMessages.language(by));
        source.sendSuccess(() -> line, false);
        return 1;
    }

    /** Admin requests the viewer may decide (the console sees all). */
    static int inbox(GmServer gm, CommandSourceStack source) {
        UUID id = source.getEntity() instanceof ServerPlayer p ? p.getUUID() : null;
        String lang = GmMessages.language(source.getEntity() instanceof ServerPlayer q ? q : null);
        int n = 0;
        for (var p : gm.decisions().confirmations().waitingForAdmins()) {
            if (id == null ? !Mc.has(source, 4) : !Decisions.mayDecide(id, p)) continue;
            // The console and Bedrock players cannot click: the typed commands and the exact call written out.
            Component line = Prompts.inboxLine(p, lang, id == null || Identity.bedrock(id));
            source.sendSuccess(() -> line, false);
            n++;
        }
        if (n == 0) source.sendSuccess(() -> Prompts.line("almighty.inbox.none", lang), false);
        return n;
    }

    static int role(GmServer gm, CommandSourceStack source, String name, String roleName, String durationText) {
        Role granter;
        String by;
        if (Mc.typedBy(source) instanceof ServerPlayer p) {
            granter = Identity.verified(p.getUUID()) ? Nodes.role(p.getUUID())
                    : Role.GUEST;
            by = Mc.name(p.getGameProfile());
        } else if (Mc.has(source, 4) && source.getEntity() == null) {
            granter = Role.OWNER;
            by = source.getTextName();
        } else {
            source.sendFailure(Component.literal("Roles are given by admins and the console"));
            return 0;
        }
        if (!RoleCalls.givesRoles(granter)) {
            source.sendFailure(Component.literal("Only admins and owners give roles"));
            return 0;
        }
        var profile = gm.people().person(name);
        if (profile == null) {
            source.sendFailure(Component.literal(gm.people().nobody(name)));
            return 0;
        }
        Role role = roleName.equals("clear") ? null : Role.parse(roleName);
        if (role == null && !roleName.equals("clear")) {
            source.sendFailure(Component.literal("Role: guest, member, builder, admin, or clear"));
            return 0;
        }
        Duration d = null;
        if (durationText != null) {
            d = Roles.parse(durationText);
            if (d == null) {
                source.sendFailure(Component.literal("Duration such as 30m, 3h, 2d"));
                return 0;
            }
        }
        String why = gm.roles().set(Mc.id(profile), Mc.name(profile), role, d, granter,
                source.getEntity() instanceof ServerPlayer p ? Roles.boundBy(p.getUUID(), granter) : null, by);
        if (why != null) {
            source.sendFailure(Component.literal(why));
            return 0;
        }
        String text = role == null ? who(profile) + " no longer has a granted role"
                : who(profile) + " is " + role.id() + (d == null ? "" : " for " + durationText + ", until "
                        + AlmightyCommand.until(Instant.now().plus(d), gm.policies().current().timezone()));
        UUID id = Mc.id(profile);
        String note = RoleCalls.noEffect(role, Nodes.role(id), Identity.verified(id));
        if (note != null) text = who(profile) + " was given " + role.id() + ", but " + note;
        String said = text;
        gm.audit().owner(by, "role", said);
        source.sendSuccess(() -> Prompts.line(said), true);
        return 1;
    }

    /** Name and UUID: beside a login mod somebody else may hold the name one meant (#882). */
    private static String who(GameProfile profile) {
        return Mc.name(profile) + " (" + Mc.id(profile) + ")";
    }

    /** Owners are UUIDs in policy.toml: added and removed by the owner (level 4), the file validated and reloaded. */
    static int owners(GmServer gm, CommandSourceStack source, String name, boolean add) {
        if (gm.policies().file() == null) return 0;
        var profile = gm.people().person(name);
        if (profile == null) {
            source.sendFailure(Component.literal(gm.people().nobody(name)));
            return 0;
        }
        Set<UUID> owners = new LinkedHashSet<>(gm.policies().current().owners());
        if (add) owners.add(Mc.id(profile));
        else owners.remove(Mc.id(profile));
        // PolicyFile.owners refuses to remove the last owner, as the file route does.
        try {
            String why = PolicyFile.owners(gm.policies().file(), owners);
            if (why == null) why = gm.policies().reload();
            if (why != null) {
                source.sendFailure(Component.literal("policy.toml not changed: " + why));
                return 0;
            }
        } catch (IOException e) {
            source.sendFailure(Component.literal("Cannot write policy.toml: " + e.getMessage()));
            return 0;
        }
        boolean verified = Identity.verified(Mc.id(profile));
        gm.audit().owner(source.getTextName(), add ? "owner add" : "owner remove", who(profile));
        source.sendSuccess(() -> Prompts.line((add ? "Owner added: " : "Owner removed: ") + who(profile)
                + (add && !verified ? " (their UUID is not verified on this server, so they act as a guest until it is)" : "")), true);
        return 1;
    }

    /** {@code /almighty script approve|revoke <name>}: pin the file's hash (it runs by name until it changes) or drop it. */
    static int script(GmServer gm, CommandSourceStack source, String name, boolean approve) {
        String why = gm.files().scripts().approve(name, approve);
        gm.audit().owner(source.getTextName(), approve ? "script approve" : "script revoke", name + (why == null ? "" : ": " + why));
        if (why != null) {
            source.sendFailure(Component.literal(why));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(approve ? "Approved script " + name + ": agents with almighty.scripts.run may run it by name until the file changes"
                : "Script " + name + " is no longer approved"), true);
        return 1;
    }

    static int scripts(GmServer gm, CommandSourceStack source) {
        try {
            var list = gm.files().scripts().list();
            source.sendSuccess(() -> Component.literal(list.isEmpty() ? "No approved scripts" : "Approved scripts: " + list), false);
            return list.size();
        } catch (IOException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    /** {@code /almighty policy undo}: put back the policy.toml saved before the last change (by the agent or by you). */
    static int policyUndo(GmServer gm, CommandSourceStack source) {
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
