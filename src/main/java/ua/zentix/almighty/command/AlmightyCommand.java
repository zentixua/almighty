package ua.zentix.almighty.command;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.Docs;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.documents.Portable;
import ua.zentix.almighty.feed.Friction;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.feed.Restore;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.effect.Decide;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.Effects;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static net.minecraft.commands.Commands.literal;
import static ua.zentix.almighty.platform.CommandTree.argument;

/**
 * Command {@code /almighty}: each subcommand has its own requirement. Owner subcommands need permission level 4 (the
 * console and level-4 operators; agents, tokens, scripts and owners only a true owner); confirm, deny, whoami and inbox are for every
 * player, role for admins. Agents and their tokens.
 * Tokens are never printed: a command names the file that holds one. Also the red button ({@code pause},
 * {@code resume}) and the audit ({@code log}). Later steps add {@code role}, {@code confirm}, {@code undo}.
 */
public final class AlmightyCommand {
    private AlmightyCommand() {}

    private static final SuggestionProvider<CommandSourceStack> AGENTS = (c, b) -> {
        Bridge bridge = bridge(c.getSource());
        return Mc.suggest(bridge == null ? List.of() : bridge.agents().names(), b);
    };

    /** What a subcommand does on a running server. */
    @FunctionalInterface
    private interface Run {
        int run(GmServer gm, CommandSourceStack source, CommandContext<CommandSourceStack> c) throws CommandSyntaxException;
    }

    private static Command<CommandSourceStack> run(Run run) {
        return c -> {
            GmServer gm = GmServer.of(c.getSource().getServer());
            if (gm != null) return run.run(gm, c.getSource(), c);
            c.getSource().sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        };
    }

    /** What a subcommand does to a name it takes, or to all without one ({@code name} null). */
    @FunctionalInterface
    private interface Named {
        int run(GmServer gm, CommandSourceStack source, String name);
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> word(String name) {
        return argument(name, StringArgumentType.word());
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> agent() {
        return word("name").suggests(AGENTS);
    }

    /** {@code node [agent]}. */
    private static LiteralArgumentBuilder<CommandSourceStack> eachAgent(LiteralArgumentBuilder<CommandSourceStack> node, Named run) {
        return node.executes(run((gm, s, c) -> run.run(gm, s, null)))
                .then(agent().executes(run((gm, s, c) -> run.run(gm, s, getString(c, "name")))));
    }

    /** {@code node … [kind]}: the rights rows of whom {@code node} names, of one kind or all. */
    private static <T extends ArgumentBuilder<CommandSourceStack, T>> T rights(T node, Subject whose) {
        return node.executes(run((gm, s, c) -> rights(gm, s, whose.of(gm, c), null)))
                .then(word("kind").executes(run((gm, s, c) -> rights(gm, s, whose.of(gm, c), getString(c, "kind")))));
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // Owner subcommands need permission level 4 (the console, level-4 operators); whoami is for everyone.
        LiteralArgumentBuilder<CommandSourceStack> root = literal("almighty");
        root.then(literal("whoami").executes(c -> whoami(c.getSource())));
        // E4.4: Almighty's documents to another server, without secrets (documents/Portable).
        root.then(trueOwner("export").executes(run((gm, s, c) -> export(gm, s))));
        root.then(trueOwner("import").then(argument("file", StringArgumentType.greedyString())
                .executes(run((gm, s, c) -> importFrom(gm, s, getString(c, "file").trim())))));
        // Answers to confirmations: anyone may type them; the server checks who may decide (plan 4.8).
        root.then(literal("confirm").then(word("nonce").executes(run((gm, s, c) -> PolicyCommands.decide(gm, s, getString(c, "nonce"), true)))));
        root.then(literal("deny").then(word("nonce").executes(run((gm, s, c) -> PolicyCommands.decide(gm, s, getString(c, "nonce"), false)))));
        root.then(literal("inbox").executes(run((gm, s, c) -> PolicyCommands.inbox(gm, s))));
        // F10: an owner's answer to an ask that also gives the right to the requester's role (the server checks it is an owner).
        root.then(literal("grant").then(word("nonce")
                .then(literal("tonight").executes(run((gm, s, c) -> PolicyCommands.grant(gm, s, getString(c, "nonce"), false))))
                .then(literal("always").executes(run((gm, s, c) -> PolicyCommands.grant(gm, s, getString(c, "nonce"), true))))));
        root.then(trueOwner("grants").executes(run((gm, s, c) -> PolicyCommands.grants(gm, s)))
                .then(literal("clear").then(argument("right", StringArgumentType.greedyString())
                        .executes(run((gm, s, c) -> PolicyCommands.clearGrant(gm, s, getString(c, "right").trim()))))));
        // The exact call of a waiting question, written out (Bedrock players see no hover; the console).
        root.then(literal("show").then(word("nonce").executes(run((gm, s, c) -> PolicyCommands.show(gm, s, getString(c, "nonce"), 1)))
                .then(argument("page", integer(1)).executes(run((gm, s, c) -> PolicyCommands.show(gm, s, getString(c, "nonce"), getInteger(c, "page")))))));
        // Roles on the ladder (no permission plugin): admins and the console, only below their own role.
        root.then(literal("role").then(word("player").then(word("role")
                .suggests((c, b) -> Mc.suggest(List.of("guest", "member", "builder", "admin", "clear"), b))
                .executes(run((gm, s, c) -> PolicyCommands.role(gm, s, getString(c, "player"), getString(c, "role"), null)))
                .then(word("duration").executes(run((gm, s, c) ->
                        PolicyCommands.role(gm, s, getString(c, "player"), getString(c, "role"), getString(c, "duration"))))))));
        root.then(trueOwner("owner")
                .then(literal("add").then(word("player").executes(run((gm, s, c) -> PolicyCommands.owners(gm, s, getString(c, "player"), true)))))
                .then(literal("remove").then(word("player").executes(run((gm, s, c) -> PolicyCommands.owners(gm, s, getString(c, "player"), false))))));
        root.then(literal("undo").then(argument("change", integer(1)).executes(c -> UndoCommands.undo(c.getSource(), getInteger(c, "change")))));
        // Hard rule 2 at incident scale (E0.10): everything an agent (or every agent: "all") did since a time.
        // The time is a duration (30m, 1h30m) or a time of day: 12.30, or "12:30" in quotes (a word cannot hold a colon).
        root.then(literal("undo").then(stopper("since").then(argument("time", StringArgumentType.string())
                .executes(run((gm, s, c) -> UndoCommands.undoSince(gm, s, getString(c, "time"), null, false)))
                .then(literal("force").executes(run((gm, s, c) -> UndoCommands.undoSince(gm, s, getString(c, "time"), null, true))))
                .then(agent().executes(run((gm, s, c) -> UndoCommands.undoSince(gm, s, getString(c, "time"), getString(c, "name"), false)))
                        .then(literal("force").executes(run((gm, s, c) -> UndoCommands.undoSince(gm, s, getString(c, "time"), getString(c, "name"), true))))))));
        // A victim's restore of their part of a change (F7): anyone may type it; the server checks it touched them.
        root.then(literal("restore").then(argument("change", integer(1)).executes(c -> Restore.run(c.getSource(), getInteger(c, "change")))));
        root.then(owner("agents").executes(c -> agents(c.getSource())));
        root.then(trueOwner("agent")
                .then(literal("add").then(word("name").executes(c -> change(c, "add"))))
                .then(literal("remove").then(agent().executes(c -> change(c, "remove")))));
        root.then(trueOwner("script")
                .then(literal("approve").then(word("name").executes(run((gm, s, c) -> PolicyCommands.script(gm, s, getString(c, "name"), true)))))
                .then(literal("revoke").then(word("name").executes(run((gm, s, c) -> PolicyCommands.script(gm, s, getString(c, "name"), false)))))
                .then(literal("list").executes(run((gm, s, c) -> PolicyCommands.scripts(gm, s)))));
        root.then(trueOwner("policy").then(literal("undo").executes(run((gm, s, c) -> PolicyCommands.policyUndo(gm, s)))));
        root.then(trueOwner("revoke").then(agent().executes(c -> change(c, "revoke"))));
        root.then(owner("reload").executes(run((gm, s, c) -> reload(gm, s))));
        // E2.13: the rights table's rows that apply to a player, a role or an agent, with their sources.
        root.then(owner("rights").executes(run((gm, s, c) -> rights(gm, s, ofAgent(gm, GmConfig.FEED_DEFAULT_AGENT.get()), null)))
                .then(literal("player").then(rights(argument("player", EntityArgument.player()), (gm, c) -> ofPlayer(gm, EntityArgument.getPlayer(c, "player")))))
                .then(literal("role").then(rights(word("role"), (gm, c) -> ofRole(getString(c, "role")))))
                .then(literal("agent").then(rights(agent(), (gm, c) -> ofAgent(gm, getString(c, "name"))))));
        // Feedback F4: what a command would do and how it is decided (one path, E1.6).
        root.then(owner("check")
                // E6.4: what a game master's datapack defines, by kind (classified from its document).
                .then(literal("pack").then(word("name").executes(c -> checkPack(c.getSource(), getString(c, "name")))))
                .then(argument("player", EntityArgument.player()).then(argument("command", StringArgumentType.greedyString())
                        .executes(c -> check(c.getSource(), EntityArgument.getPlayer(c, "player"), getString(c, "command"))))));
        root.then(eachAgent(stopper("pause"), (gm, s, agent) -> pause(gm, s, agent, true)));
        root.then(eachAgent(stopper("resume"), (gm, s, agent) -> pause(gm, s, agent, false)));
        // Hard rule 2 (E0.9): stop everything the GM does, or one agent; cancel a job or every job.
        root.then(eachAgent(stopper("stop"), AlmightyCommand::stop));
        root.then(stopper("cancel").then(literal("all").executes(run((gm, s, c) -> UndoCommands.cancel(gm, s, -1))))
                .then(argument("job", LongArgumentType.longArg(1)).executes(run((gm, s, c) -> UndoCommands.cancel(gm, s, LongArgumentType.getLong(c, "job"))))));
        root.then(owner("log").executes(run((gm, s, c) -> log(gm, s, null, 10)))
                .then(argument("count", integer(1, 100)).executes(run((gm, s, c) -> log(gm, s, null, getInteger(c, "count")))))
                .then(word("who").suggests(AGENTS).executes(run((gm, s, c) -> log(gm, s, getString(c, "who"), 10)))
                        .then(argument("count", integer(1, 100)).executes(run((gm, s, c) -> log(gm, s, getString(c, "who"), getInteger(c, "count")))))));
        // gm-sessions WP3: the minds the GM host runs, who opened them, what they hold and spent.
        root.then(owner("minds").executes(run((gm, s, c) -> minds(gm, s))));
        // F12: what the GM's players met in the last hours (questions, refusals, messages not passed on, latencies).
        root.then(owner("friction").executes(run((gm, s, c) -> friction(gm, s, 24)))
                .then(argument("hours", integer(1, 24)).executes(run((gm, s, c) -> friction(gm, s, getInteger(c, "hours"))))));
        CommandTree.register(dispatcher, root);
    }

    /** {@code /almighty minds}: one line per mind, live first (at most 20): state, opener, model, inbox, spend, held. */
    private static int minds(GmServer gm, CommandSourceStack source) {
        Component text = minds(gm, gm.minds().host().present());
        source.sendSuccess(() -> text, false);
        return gm.minds().list(n -> true, n -> false).size();
    }

    /** What {@code /almighty minds} answers with the GM host connected or not. Public for GameTest. */
    public static Component minds(GmServer gm, boolean connected) {
        JsonArray all = gm.minds().list(n -> true, n -> gm.scopes().paused("mind:" + n));
        StringBuilder out = new StringBuilder(String.format(Locale.ROOT, "Almighty minds: %d (host %s)", all.size(),
                connected ? "connected" : "not connected"));
        // #618: the host builds no box for its minds (they keep the bridge): why, and the fix.
        String noBox = gm.minds().host().workspaceLimit();
        if (noBox != null) out.append("\nNo workspace boxes: ").append(noBox);
        int n = 0;
        for (var e : all) {
            if (n++ == 20) {
                out.append("\n… and ").append(all.size() - 20).append(" more");
                break;
            }
            JsonObject m = e.getAsJsonObject();
            out.append(String.format(Locale.ROOT, "\n%s: %s, opened by %s, %s, $%.2f", m.get("name").getAsString(),
                    m.get("state").getAsString(), m.get("opener").getAsString(), m.get("model").getAsString(), m.get("spend_usd").getAsDouble()));
            if (m.has("inbox")) out.append(", ").append(m.get("inbox").getAsInt()).append(" unread");
            if (m.has("held")) out.append(", held: ").append(m.get("held").getAsString());
            if (m.has("workspace_limit")) out.append(", no workspace box: ").append(m.get("workspace_limit").getAsString());
        }
        net.minecraft.network.chat.MutableComponent text = Component.literal(out.toString());
        if (!connected) text.append(startHost());
        return text;
    }

    /** With no GM host connected: the one command that starts it (a click copies it), or for a development build its page. */
    private static Component startHost() {
        String command = Docs.hostCommand();
        if (command == null) {
            return Component.literal("\nStart the GM host: this is a development build, so build the host from the same source: "
                    + Docs.url("install/gm-host.md", null));
        }
        return Component.literal("\nStart the GM host: with Node.js installed, run in the server's folder:\n")
                .append(Component.literal(command).withStyle(st -> st.withClickEvent(Mc.copyToClipboard(command))));
    }

    /** {@code /almighty friction [hours]}: one line per player (since the server started, at most 24 hours). */
    private static int friction(GmServer gm, CommandSourceStack source, int hours) {
        List<String> lines = Friction.lines(gm.inbox().friction().snapshot(hours * 3_600_000L));
        StringBuilder out = new StringBuilder("Almighty friction, last " + hours + " h (" + lines.size() + " players):");
        for (String l : lines) out.append("\n").append(l);
        if (lines.isEmpty()) out.append(" nothing yet");
        source.sendSuccess(() -> Component.literal(PlainText.fit(out.toString())), false);
        return lines.size();
    }

    /** {@code /almighty check pack <name>} (E6.4): every kind the pack's files define, and what runs on its own. */
    public static int checkPack(CommandSourceStack source, String name) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        }
        JsonObject c;
        try {
            c = gm.dataPacks().kinds(name);
        } catch (java.io.IOException | IllegalArgumentException e) {
            source.sendFailure(Component.literal("Pack " + name + ": " + e.getMessage()));
            return 0;
        }
        if (c == null) {
            source.sendFailure(Component.literal("No game master's pack " + name));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Pack " + name + ": kinds " + c.get("kinds")), false);
        for (var f : c.getAsJsonObject("files").entrySet()) {
            source.sendSuccess(() -> Component.literal("  " + f.getKey() + ": " + f.getValue()), false);
        }
        for (var r : c.getAsJsonObject("runs").entrySet()) {
            source.sendSuccess(() -> Component.literal("  runs on " + r.getKey() + ": " + r.getValue()), false);
        }
        return 1;
    }

    /**
     * {@code /almighty check <player> <command>} (feedback F4): the command's effect as the server reads it (path, kind,
     * whom, what it takes) and the answer in the world's own profile every layer of the
     * decision with the deciding one named, and whether the owner's confirm_first or ask_admin lists it. Nothing runs. Public for GameTest.
     */
    public static int check(CommandSourceStack source, ServerPlayer player, String command) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        }
        String agent = GmConfig.FEED_DEFAULT_AGENT.get();
        var policy = gm.policies().current();
        Role ceiling = policy.ceiling(agent);
        Role role = Role.min(Nodes.role(player.getUUID()), ceiling);
        int op = Mc.opLevel(source.getServer(), player.getGameProfile());
        int runLevel = role == Role.OWNER ? 4 : Math.min(Math.max(op, role.commandLevel()), ceiling.commandLevel());
        CommandSourceStack as = Mc.withLevel(player.createCommandSourceStack(), runLevel);
        var effects = gm.effects();
        List<String> commands = List.of(command);
        // E2.6: content kinds are decided by the allowance (a row lifts them), as the call would be.
        List<Effect> list = effects.read(as, commands, player.getUUID());
        int needed = effects.levelNeeded(as, commands);
        gm.profile();
        var profile = gm.profiles().active();
        var decision = Decide.decide(list,
                gm.effectDecisions().allowance(profile, role, op, ceiling, needed, player.getUUID(), agent));
        String name = Mc.name(player.getGameProfile());
        for (var e : list) source.sendSuccess(() -> Component.literal("Check " + name + ": " + e.plain()), false);
        source.sendSuccess(() -> Component.literal("Decided (" + profile.name() + ", " + role.id() + "): " + decision.outcome().id()
                + (decision.reason() == null ? " at level " + decision.level() : " — " + decision.layer() + ": " + decision.reason())), false);
        for (String t : decision.trace()) source.sendSuccess(() -> Component.literal("  " + t), false);
        // The rights table's row behind each kind (E2.2): the requester's and the ceiling's deciding row by its source.
        Set<String> kinds = new java.util.LinkedHashSet<>();
        for (var e : list) if (e.parsed()) kinds.addAll(e.kinds());
        var subject = new RightsTable.Subject(role, player.getUUID(),
                Identity.verified(player.getUUID()), agent, ceiling, op);
        for (String t : gm.rights().table(profile).trace(subject, kinds, null, gm.rights().now())) {
            source.sendSuccess(() -> Component.literal("  rights: " + t), false);
        }
        String first = Effects.listed(gm.gate().asks().confirmFirst(), list);
        if (first != null && role != Role.OWNER) {
            source.sendSuccess(() -> Component.literal("  asks " + name + " first (confirm_first: " + first + ")"), false);
        }
        String admin = Effects.listed(gm.gate().asks().askAdmin(), list);
        if (admin != null && decision.outcome() == Decide.Outcome.REFUSE) {
            source.sendSuccess(() -> Component.literal("  refused, so it waits for an admin (ask_admin: " + admin + ")"), false);
        }
        return 1;
    }

    /** Whose rights {@code /almighty rights} lists; {@code subject} null: there is nobody such, and {@code title} says so. */
    private record Whose(RightsTable.Subject subject, String title) {}

    @FunctionalInterface
    private interface Subject {
        Whose of(GmServer gm, CommandContext<CommandSourceStack> c) throws CommandSyntaxException;
    }

    /** A player through the default agent, under its ceiling. */
    private static Whose ofPlayer(GmServer gm, ServerPlayer player) {
        String agent = GmConfig.FEED_DEFAULT_AGENT.get();
        UUID id = player.getUUID();
        Role ceiling = gm.policies().current().ceiling(agent), role = Role.min(Nodes.role(id), ceiling);
        return new Whose(new RightsTable.Subject(role, id, Identity.verified(id), agent, ceiling, Mc.opLevel(gm.server(), player.getGameProfile())),
                Mc.name(player.getGameProfile()) + " (" + role.id() + ") through " + agent);
    }

    /** A role's rows: a stand-in player of that role (a player's own rows never match it), no ceiling. */
    private static Whose ofRole(String name) {
        Role role = Role.parse(name);
        if (role == null) return new Whose(null, "No role " + name + ": guest, member, builder, admin or owner");
        return new Whose(new RightsTable.Subject(role, new UUID(0, 0), true, GmConfig.FEED_DEFAULT_AGENT.get(), Role.OWNER, 0), "role " + role.id());
    }

    /** An agent unasked, at its floor. */
    private static Whose ofAgent(GmServer gm, String name) {
        Role floor = gm.policies().current().floor(name), ceiling = gm.policies().current().ceiling(name);
        return new Whose(new RightsTable.Subject(floor, null, true, name, ceiling, 0),
                "agent " + name + " unasked (floor " + floor.id() + ", ceiling " + ceiling.id() + ")");
    }

    /**
     * {@code /almighty rights [player <p> | role <r> | agent <a>] [kind]} (E2.13): the compiled rows that apply, one line
     * each with its source and until ({@code RightsView}). Without a subject: the default agent.
     */
    private static int rights(GmServer gm, CommandSourceStack source, Whose whose, String kind) {
        if (whose.subject() == null) {
            source.sendFailure(Component.literal(whose.title()));
            return 0;
        }
        List<String> lines = gm.gate().rightsLines(whose.subject(), kind);
        source.sendSuccess(() -> Component.literal("Rights of " + whose.title() + (kind == null ? "" : ", kind " + kind) + ": " + lines.size() + " rows"
                + (whose.subject().role() == Role.OWNER ? " (the owner holds every kind whatever the rows say)" : "")), false);
        for (String l : lines) source.sendSuccess(() -> Component.literal("  " + l), false);
        return lines.size();
    }

    /** An owner subcommand: permission level 4. */
    private static LiteralArgumentBuilder<CommandSourceStack> owner(String name) {
        return literal(name).requires(CommandTree.level(4));
    }

    /**
     * Stopping and undoing the GM (principle 2, G61: the owner can always stop the GM and undo its work): permission
     * level 4, or a verified owner from policy.toml typing it in game, op or not.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> stopper(String name) {
        return literal(name).requires(CommandTree.asks(0, s -> Mc.has(s, 4) || isPolicyOwner(s)));
    }

    /** A verified owner from policy.toml typing it in game, whatever their op level (G61). */
    public static boolean isPolicyOwner(CommandSourceStack s) {
        ServerPlayer typist = Mc.typedBy(s);
        return typist != null && Identity.verified(typist.getUUID())
                && Nodes.role(typist.getUUID()) == Role.OWNER;
    }

    /**
     * Owners and agent tokens (who gets owner rights and the engine): the console, or a verified owner from
     * policy.toml. An operator who is not an owner is an admin on the ladder and cannot make themselves owner.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> trueOwner(String name) {
        return literal(name).requires(CommandTree.asks(4, AlmightyCommand::isTrueOwner));
    }

    /** The console, or a verified owner from policy.toml (see {@link #trueOwner}). */
    public static boolean isTrueOwner(CommandSourceStack s) {
        if (!Mc.has(s, 4)) return false;
        // Who typed it, not who it runs as: "/execute as <owner> run almighty …" by another operator is that operator's.
        ServerPlayer typist = Mc.typedBy(s);
        if (typist != null) {
            return Identity.verified(typist.getUUID())
                    && Nodes.role(typist.getUUID()) == Role.OWNER;
        }
        return s.getEntity() == null && (s.source == s.getServer() || s.source instanceof net.minecraft.server.rcon.RconConsoleSource);
    }

    private static Bridge bridge(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        return gm == null ? null : gm.bridge();
    }

    static Bridge need(CommandSourceStack source) {
        Bridge bridge = bridge(source);
        if (bridge == null) source.sendFailure(Component.literal("The Almighty bridge is not running on this server"));
        return bridge;
    }

    private static int agents(CommandSourceStack source) {
        Bridge bridge = need(source);
        if (bridge == null) return 0;
        long now = System.currentTimeMillis();
        List<String> lines = new ArrayList<>();
        for (Agent a : bridge.agents().list()) {
            String seen = a.lastSeenMillis() == 0 ? "not seen since start"
                    : "last call " + ago(Duration.ofMillis(now - a.lastSeenMillis())) + " ago from " + a.lastAddress();
            lines.add(a.name() + ": " + seen);
        }
        source.sendSuccess(() -> Component.literal("Agents (" + lines.size() + "):\n" + String.join("\n", lines)), false);
        return lines.size();
    }

    private static String ago(Duration d) {
        if (d.toMinutes() < 1) return d.toSeconds() + " s";
        if (d.toHours() < 1) return d.toMinutes() + " min";
        return d.toHours() + " h";
    }

    /** Adds or removes an agent, or gives it a new token. */
    private static int change(CommandContext<CommandSourceStack> c, String what) {
        CommandSourceStack source = c.getSource();
        Bridge bridge = need(source);
        if (bridge == null) return 0;
        String name = StringArgumentType.getString(c, "name");
        Agents agents = bridge.agents();
        try {
            String done = switch (what) {
                case "add" -> {
                    Path file = agents.add(name);
                    yield "Agent " + name + " added; its token is in " + file.toAbsolutePath();
                }
                case "remove" -> {
                    agents.remove(name);
                    yield "Agent " + name + " removed; its token no longer works";
                }
                default -> {
                    Path file = agents.revoke(name);
                    yield "Token of agent " + name + " rotated: the old one no longer works; the new one is in " + file.toAbsolutePath();
                }
            };
            source.sendSuccess(() -> Component.literal(done), true);
            return 1;
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

    /** The red button: pause (or resume) one agent or every agent. */
    private static int pause(GmServer gm, CommandSourceStack source, String agent, boolean on) {
        String who = agent == null ? "every agent" : "agent " + agent;
        if (on) {
            int bots = gm.pause(agent);
            gm.audit().owner(source.getTextName(), "pause", agent == null ? "all" : agent);
            source.sendSuccess(() -> Component.literal("Paused " + who + ": calls with effects are refused, jobs wait, "
                    + bots + " bot(s) stopped. /almighty resume" + (agent == null ? "" : " " + agent) + " to continue"), true);
        } else {
            gm.pause().resume(agent);
            gm.audit().owner(source.getTextName(), "resume", agent == null ? "all" : agent);
            source.sendSuccess(() -> Component.literal("Resumed " + who), true);
        }
        return 1;
    }

    /**
     * {@code /almighty stop [agent]}: pause (kept across restarts), then stop each of its scope roots: rules, jobs (their
     * changes close, so {@code /almighty undo} reverts them), bots and their programs, prepared areas and buttons go
     * now. {@code /almighty resume} lifts the pause only.
     */
    private static int stop(GmServer gm, CommandSourceStack source, String agent) {
        JsonObject r = gm.stop(agent);
        gm.audit().owner(source.getTextName(), "stop", agent == null ? "all" : agent);
        String who = agent == null ? "every agent" : "agent " + agent;
        JsonObject removed = r.getAsJsonObject("removed");
        java.util.function.ToIntFunction<String> n = k -> removed.has(k) ? removed.getAsJsonArray(k).size() : 0;
        source.sendSuccess(() -> Component.literal("Stopped " + who + ": " + (r.has("restart_cancelled") ? "the pending server stop called off, " : "")
                + n.applyAsInt("job") + " job(s) cancelled, " + n.applyAsInt("bot") + " bot(s) removed, "
                + (r.get("bots_stopped").getAsInt() > 0 ? r.get("bots_stopped").getAsInt() + " controlled bot(s) stopped, " : "")
                + n.applyAsInt("program") + " bot program(s) ended, " + n.applyAsInt("rule") + " rule(s) removed, " + n.applyAsInt("client") + " client program(s) ended, "
                + n.applyAsInt("area") + " area(s) released; paused until /almighty resume"
                + (agent == null ? "" : " " + agent) + " (also after a restart). /almighty log" + (agent == null ? "" : " " + agent) + " shows its changes; /almighty undo <change> reverts one"), true);
        return 1;
    }

    /** The last entries of the audit log, optionally of one agent. */
    private static int log(GmServer gm, CommandSourceStack source, String who, int count) {
        // An agent's name, or a player's (the calls made for their requests).
        UUID player = null;
        if (who != null) {
            var online = Mc.playerByName(source.getServer(), who);
            if (online != null) {
                player = online.getUUID();
            } else if (gm.audit().recent(1, e -> e.get("agent").getAsString().equals(who)).isEmpty()) {
                // Not an agent with entries: an offline player (the profile cache may ask Mojang on a miss).
                var profile = Mc.cachedProfile(source.getServer(), who);
                if (profile != null) player = Mc.id(profile);
            }
        }
        String requester = player == null ? null : player.toString();
        var entries = gm.audit().recent(count, e -> who == null || e.get("agent").getAsString().equals(who)
                || (requester != null && e.has("requester") && e.get("requester").getAsString().equals(requester)));
        StringBuilder out = new StringBuilder("Almighty log (" + entries.size() + "):");
        for (var el : entries) {
            var e = el.getAsJsonObject();
            out.append("\n").append(clock(e.get("time").getAsString(), gm.policies().current().timezone())).append(' ')
                    .append(e.get("agent").getAsString()).append(' ').append(e.get("method").getAsString()).append(' ')
                    .append(e.get("outcome").getAsString());
            if (e.has("job")) out.append(" job #").append(e.get("job").getAsLong());
            String params = e.has("params") ? e.get("params").getAsString() : "";
            if (!params.isEmpty() && !params.equals("{}")) out.append(' ').append(PlainText.clip(params, 81));
        }
        String text = out.toString();
        source.sendSuccess(() -> Component.literal(text), false);
        return entries.size();
    }

    /** online: UUIDs from Mojang (or the proxy); offline: from the name (Portable's identity marker). */
    private static String uuids(MinecraftServer server) {
        return server.usesAuthentication() || Identity.mode() == Identity.Mode.PROXY
                ? "online" : "offline";
    }

    private static Set<String> agentNames(GmServer gm) {
        Bridge bridge = gm.bridge();
        return bridge == null ? Set.of("gm") : new java.util.TreeSet<>(bridge.agents().names());
    }

    private static Path worldDir(MinecraftServer server) {
        return server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("almighty");
    }

    /** Export and import read and write many files: off the server thread, the answer back on it (E4.4 review). */
    private static void offThread(CommandSourceStack source, java.util.function.Supplier<Component> work, boolean[] ok) {
        var server = source.getServer();
        java.util.concurrent.CompletableFuture.supplyAsync(work::get).whenComplete((line, e) -> server.execute(() -> {
            if (e != null) source.sendFailure(Component.literal("Failed: " + e.getMessage()));
            else if (ok[0]) source.sendSuccess(() -> line, true);
            else source.sendFailure(line);
        }));
    }

    private static int export(GmServer gm, CommandSourceStack source) {
        if (gm.files() == null) return 0;
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT));
        Path zip = source.getServer().getServerDirectory().resolve("almighty-export-" + stamp + ".zip");
        Path config = gm.files().dir(), world = worldDir(source.getServer());
        String uuids = uuids(source.getServer());
        Set<String> agents = agentNames(gm);
        boolean[] ok = {true};
        source.sendSuccess(() -> Component.literal("Exporting…"), false);
        offThread(source, () -> {
            try {
                var m = Portable.export(config, world, uuids, agents, zip);
                gm.audit().owner(source.getTextName(), "export", zip.getFileName().toString());
                return Component.literal("Exported " + m.getAsJsonArray("files").size() + " documents to " + zip.getFileName()
                        + " (no tokens, keys, script approvals or journal). On the new server: /almighty import " + zip.getFileName());
            } catch (IOException e) {
                ok[0] = false;
                return Component.literal("Export failed: " + e.getMessage());
            }
        }, ok);
        return 1;
    }

    private static int importFrom(GmServer gm, CommandSourceStack source, String file) {
        if (gm.files() == null) return 0;
        Path dir = source.getServer().getServerDirectory().toAbsolutePath().normalize();
        Path zip = dir.resolve(file).normalize();
        if (!zip.startsWith(dir) || !zip.getFileName().toString().endsWith(".zip") || !Files.isRegularFile(zip)) {
            source.sendFailure(Component.literal("Give an export's .zip in the server folder (/almighty export writes one there)"));
            return 0;
        }
        Path config = gm.files().dir(), world = worldDir(source.getServer());
        String uuids = uuids(source.getServer());
        Set<String> agents = agentNames(gm);
        boolean[] ok = {true};
        source.sendSuccess(() -> Component.literal("Importing…"), false);
        offThread(source, () -> {
            try {
                var out = Portable.importFrom(zip, config, world, uuids, agents, gm.fileTree());
                String why = gm.policies().reload();
                gm.audit().owner(source.getTextName(), "import", zip.getFileName() + ": " + out.getAsJsonArray("imported").size() + " documents");
                int held = out.getAsJsonArray("unloaded_rules").size();
                var scripts = out.getAsJsonArray("scripts_to_approve");
                return Component.literal("Imported " + out.getAsJsonArray("imported").size() + " documents"
                        + (held > 0 ? "; " + held + " rule(s) of agents without a token here stay unloaded" : "")
                        + (scripts.isEmpty() ? "" : "; scripts to approve before they run: " + scripts + " (/almighty script approve <name>)")
                        + (why == null ? "; policy.toml now lists " + gm.policies().current().owners().size() + " owner(s): check them"
                                : "; policy.toml refused, the previous policy stays: " + why)
                        + ". Restart the server to load rules.");
            } catch (Portable.Refused e) {
                ok[0] = false;
                return Component.literal("Not imported: " + e.getMessage());
            } catch (IOException | RuntimeException e) {
                ok[0] = false;
                return Component.literal("Import failed: " + e.getMessage());
            }
        }, ok);
        return 1;
    }

    private static int reload(GmServer gm, CommandSourceStack source) {
        String why = gm.policies().reload();
        gm.audit().owner(source.getTextName(), "reload", why == null ? "policy ok" : "policy refused: " + why);
        if (why != null) {
            source.sendFailure(Component.literal("policy.toml refused, the previous policy stays: " + why));
        } else {
            source.sendSuccess(() -> Component.literal("Policy reloaded: preset " + gm.policies().current().preset().id()
                    + ", " + gm.policies().current().owners().size() + " owner(s)"), true);
        }
        Bridge bridge = gm.bridge();
        if (bridge == null) return why == null ? 1 : 0;
        try {
            bridge.agents().reload();
            source.sendSuccess(() -> Component.literal("Agents reloaded: " + String.join(", ", bridge.agents().names())), true);
            return why == null ? 1 : 0;
        } catch (IOException e) {
            source.sendFailure(Component.literal("Could not read agent tokens: " + e.getMessage()));
            return 0;
        }
    }

    /**
     * An audit time (UTC, ISO) as the owner reads it: HH:mm:ss in the policy's timezone, which is the server JVM's
     * zone when unset (lead's F11: the log showed UTC).
     */
    static String clock(String iso, java.time.ZoneId zone) {
        try {
            return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).format(java.time.Instant.parse(iso).atZone(zone));
        } catch (java.time.DateTimeException e) {
            return iso;
        }
    }

    /** A time in the policy's zone, as players read it: {@code 2026-11-28 18:30 Europe/Warsaw}. */
    static String until(java.time.Instant at, java.time.ZoneId zone) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).format(at.atZone(zone)) + " " + zone.getId();
    }

    /** Who the server thinks you are: UUID (for owners in policy.toml), whether it is verified, your role. */
    private static int whoami(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer p)) {
            source.sendSuccess(() -> Component.literal("The console is the owner by definition"), false);
            return 1;
        }
        UUID id = p.getUUID();
        boolean verified = Identity.verified(id);
        String role = Nodes.role(id).id();
        Component line = Component.literal("UUID ").append(Component.literal(id.toString()).withStyle(s -> s
                        .withClickEvent(Mc.copyToClipboard(id.toString()))
                        .withUnderlined(true)))
                .append(Component.literal((verified ? ", verified" : ", not verified (offline UUID)") + ", role " + role));
        source.sendSuccess(() -> line, false);
        // E10.1: what concerns this player in the rights table, with each row's source, and the claim they stand in.
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 1;
        String lang = GmMessages.language(p);
        for (String[] r : gm.gate().concerning(id)) {
            String words = Effect.words(r[1]);
            Component c = GmMessages.get(r[0].equals("others") ? "almighty.whoami.others" : "almighty.whoami.lifted", lang,
                    words + " (" + r[1] + ")", r[2], r[3]);
            source.sendSuccess(() -> c, false);
        }
        // G22 (principle 7): the rules that can stop what a player does, with whose they are.
        for (String[] r : gm.rules().cancelling()) {
            Component c = GmMessages.get("almighty.whoami.rule", lang, r[0], r[1], r[2]);
            source.sendSuccess(() -> c, false);
        }
        net.minecraft.core.BlockPos at = p.blockPosition();
        if (gm.claims().active() && gm.claims().claimed(Mc.level(p), at.getX() >> 4, at.getZ() >> 4)) {
            boolean mine = gm.claims().claimedFor(id, Mc.level(p), at.getX() >> 4, at.getZ() >> 4);
            source.sendSuccess(() -> GmMessages.get(mine ? "almighty.whoami.claim_yours" : "almighty.whoami.claim_other", lang), false);
        }
        return 1;
    }

    /** A list for one chat line (G79: undo since may reach thousands of changes): its size and the first ten. */
    static String few(JsonElement list) {
        if (!(list instanceof JsonArray a) || a.size() <= 10) return String.valueOf(list);
        JsonArray head = new JsonArray();
        for (int i = 0; i < 10; i++) head.add(a.get(i));
        return a.size() + " (first ten: " + head + ")";
    }
}
