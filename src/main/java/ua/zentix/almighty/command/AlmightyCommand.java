package ua.zentix.almighty.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.mcp.signin.SignInCommand;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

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
        return SharedSuggestionProvider.suggest(bridge == null ? List.of() : bridge.agents().names(), b);
    };

    public static void register(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {
        // Owner subcommands need permission level 4 (the console, level-4 operators); whoami is for everyone.
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("almighty");
        root.then(Commands.literal("whoami").executes(c -> whoami(c.getSource())));
        // E4.4: Almighty's documents to another server, without secrets (documents/Portable).
        root.then(trueOwner("export").executes(c -> export(c.getSource())));
        root.then(trueOwner("import").then(Commands.argument("file", StringArgumentType.greedyString())
                .executes(c -> importFrom(c.getSource(), StringArgumentType.getString(c, "file").trim()))));
        // Answers to confirmations: anyone may type them; the server checks who may decide (plan 4.8).
        root.then(Commands.literal("confirm").then(Commands.argument("nonce", StringArgumentType.word())
                .executes(c -> decide(c.getSource(), StringArgumentType.getString(c, "nonce"), true))));
        root.then(Commands.literal("deny").then(Commands.argument("nonce", StringArgumentType.word())
                .executes(c -> decide(c.getSource(), StringArgumentType.getString(c, "nonce"), false))));
        root.then(Commands.literal("inbox").executes(c -> inbox(c.getSource())));
        // F10: an owner's answer to an ask that also gives the right to the requester's role (the server checks it is an owner).
        root.then(Commands.literal("grant").then(Commands.argument("nonce", StringArgumentType.word())
                .then(Commands.literal("tonight").executes(c -> grant(c.getSource(), StringArgumentType.getString(c, "nonce"), false)))
                .then(Commands.literal("always").executes(c -> grant(c.getSource(), StringArgumentType.getString(c, "nonce"), true)))));
        root.then(trueOwner("grants").executes(c -> grants(c.getSource()))
                .then(Commands.literal("clear").then(Commands.argument("right", StringArgumentType.greedyString())
                        .executes(c -> clearGrant(c.getSource(), StringArgumentType.getString(c, "right").trim())))));
        // The exact call of a waiting question, written out (Bedrock players see no hover; the console).
        root.then(Commands.literal("show").then(Commands.argument("nonce", StringArgumentType.word())
                .executes(c -> show(c.getSource(), StringArgumentType.getString(c, "nonce")))));
        // Roles on the ladder (no permission plugin): admins and the console, only below their own role.
        root.then(Commands.literal("role").then(Commands.argument("player", StringArgumentType.word())
                .then(Commands.argument("role", StringArgumentType.word())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(List.of("guest", "member", "builder", "admin", "clear"), b))
                        .executes(c -> role(c.getSource(), StringArgumentType.getString(c, "player"), StringArgumentType.getString(c, "role"), null))
                        .then(Commands.argument("duration", StringArgumentType.word())
                                .executes(c -> role(c.getSource(), StringArgumentType.getString(c, "player"),
                                        StringArgumentType.getString(c, "role"), StringArgumentType.getString(c, "duration")))))));
        root.then(trueOwner("owner")
                .then(Commands.literal("add").then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> owners(c.getSource(), StringArgumentType.getString(c, "player"), true))))
                .then(Commands.literal("remove").then(Commands.argument("player", StringArgumentType.word())
                        .executes(c -> owners(c.getSource(), StringArgumentType.getString(c, "player"), false)))));
        root.then(Commands.literal("undo").then(Commands.argument("change", IntegerArgumentType.integer(1))
                .executes(c -> undo(c.getSource(), IntegerArgumentType.getInteger(c, "change")))));
        // Hard rule 2 at incident scale (E0.10): everything an agent (or every agent: "all") did since a time.
        // The time is a duration (30m, 1h30m) or a time of day: 12.30, or "12:30" in quotes (a word cannot hold a colon).
        root.then(Commands.literal("undo").then(stopper("since").then(Commands.argument("time", StringArgumentType.string())
                .executes(c -> undoSince(c.getSource(), StringArgumentType.getString(c, "time"), null, false))
                .then(Commands.literal("force").executes(c -> undoSince(c.getSource(), StringArgumentType.getString(c, "time"), null, true)))
                .then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> undoSince(c.getSource(), StringArgumentType.getString(c, "time"), StringArgumentType.getString(c, "name"), false))
                        .then(Commands.literal("force")
                                .executes(c -> undoSince(c.getSource(), StringArgumentType.getString(c, "time"), StringArgumentType.getString(c, "name"), true)))))));
        // A victim's restore of their part of a change (F7): anyone may type it; the server checks it touched them.
        root.then(Commands.literal("restore").then(Commands.argument("change", IntegerArgumentType.integer(1))
                .executes(c -> ua.zentix.almighty.feed.Restore.run(c.getSource(), IntegerArgumentType.getInteger(c, "change")))));
        root.then(owner("agents").executes(c -> agents(c.getSource())));
        root.then(trueOwner("agent")
                .then(Commands.literal("add").then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> change(c, "add"))))
                .then(Commands.literal("remove").then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> change(c, "remove")))));
        root.then(trueOwner("script")
                .then(Commands.literal("approve").then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> script(c.getSource(), StringArgumentType.getString(c, "name"), true))))
                .then(Commands.literal("revoke").then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> script(c.getSource(), StringArgumentType.getString(c, "name"), false))))
                .then(Commands.literal("list").executes(c -> scripts(c.getSource()))));
        root.then(trueOwner("policy").then(Commands.literal("undo").executes(c -> policyUndo(c.getSource()))));
        root.then(trueOwner("revoke").then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                .executes(c -> change(c, "revoke"))));
        root.then(owner("reload").executes(c -> reload(c.getSource())));
        // E2.13: the rights table's rows that apply to a player, a role or an agent, with their sources.
        root.then(owner("rights").executes(c -> rights(c.getSource(), "agent", null, null))
                .then(Commands.literal("player").then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                        .executes(c -> rights(c.getSource(), "player", net.minecraft.commands.arguments.EntityArgument.getPlayer(c, "player"), null))
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .executes(c -> rights(c.getSource(), "player", net.minecraft.commands.arguments.EntityArgument.getPlayer(c, "player"),
                                        StringArgumentType.getString(c, "kind"))))))
                .then(Commands.literal("role").then(Commands.argument("role", StringArgumentType.word())
                        .executes(c -> rights(c.getSource(), "role:" + StringArgumentType.getString(c, "role"), null, null))
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .executes(c -> rights(c.getSource(), "role:" + StringArgumentType.getString(c, "role"), null, StringArgumentType.getString(c, "kind"))))))
                .then(Commands.literal("agent").then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> rights(c.getSource(), "agent:" + StringArgumentType.getString(c, "name"), null, null))
                        .then(Commands.argument("kind", StringArgumentType.word())
                                .executes(c -> rights(c.getSource(), "agent:" + StringArgumentType.getString(c, "name"), null, StringArgumentType.getString(c, "kind")))))));
        // Feedback F4: what a command would do and how it is decided (one path, E1.6).
        root.then(owner("check")
                // E6.4: what a game master's datapack defines, by kind (classified from its document).
                .then(Commands.literal("pack").then(Commands.argument("name", StringArgumentType.word())
                        .executes(c -> checkPack(c.getSource(), StringArgumentType.getString(c, "name")))))
                .then(Commands.argument("player", net.minecraft.commands.arguments.EntityArgument.player())
                        .then(Commands.argument("command", StringArgumentType.greedyString())
                                .executes(c -> check(c.getSource(), net.minecraft.commands.arguments.EntityArgument.getPlayer(c, "player"),
                                        StringArgumentType.getString(c, "command"))))));
        root.then(stopper("pause").executes(c -> pause(c.getSource(), null, true))
                .then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> pause(c.getSource(), StringArgumentType.getString(c, "name"), true))));
        root.then(stopper("resume").executes(c -> pause(c.getSource(), null, false))
                .then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> pause(c.getSource(), StringArgumentType.getString(c, "name"), false))));
        // Hard rule 2 (E0.9): stop everything the GM does, or one agent; cancel a job or every job.
        root.then(stopper("stop").executes(c -> stop(c.getSource(), null))
                .then(Commands.argument("name", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> stop(c.getSource(), StringArgumentType.getString(c, "name")))));
        root.then(stopper("cancel").then(Commands.literal("all").executes(c -> cancel(c.getSource(), -1)))
                .then(Commands.argument("job", com.mojang.brigadier.arguments.LongArgumentType.longArg(1))
                        .executes(c -> cancel(c.getSource(), com.mojang.brigadier.arguments.LongArgumentType.getLong(c, "job")))));
        root.then(owner("log").executes(c -> log(c.getSource(), null, 10))
                .then(Commands.argument("count", IntegerArgumentType.integer(1, 100))
                        .executes(c -> log(c.getSource(), null, IntegerArgumentType.getInteger(c, "count"))))
                .then(Commands.argument("who", StringArgumentType.word()).suggests(AGENTS)
                        .executes(c -> log(c.getSource(), StringArgumentType.getString(c, "who"), 10))
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 100))
                                .executes(c -> log(c.getSource(), StringArgumentType.getString(c, "who"),
                                        IntegerArgumentType.getInteger(c, "count"))))));
        // Scaling X1: the open requests, queued and leased, and the GM's memory.
        root.then(owner("requests").executes(c -> requests(c.getSource())));
        // F12: what the GM's players met in the last hours (questions, refusals, messages not passed on, latencies).
        root.then(owner("friction").executes(c -> friction(c.getSource(), 24))
                .then(Commands.argument("hours", IntegerArgumentType.integer(1, 24))
                        .executes(c -> friction(c.getSource(), IntegerArgumentType.getInteger(c, "hours")))));
        dispatcher.register(root);
    }

    /** {@code /almighty requests}: counts, then one line per open request, oldest first (at most 20). */
    private static int requests(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        com.google.gson.JsonObject d = gm.requests().describe();
        List<String> lines = gm.requests().lines();
        StringBuilder out = new StringBuilder(String.format(java.util.Locale.ROOT,
                "Almighty requests: %d queued, %d leased; this run %d taken, %d closed, %d back after a lost lease. Memory: %s",
                d.get("queued").getAsInt(), d.get("leased").getAsInt(), d.get("taken").getAsLong(), d.get("closed").getAsLong(),
                d.get("requeued").getAsLong(), gm.memory().describe()));
        for (String l : lines.subList(0, Math.min(20, lines.size()))) out.append("\n").append(l);
        if (lines.size() > 20) out.append("\n… and ").append(lines.size() - 20).append(" more");
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return lines.size();
    }

    /** {@code /almighty friction [hours]}: one line per player (since the server started, at most 24 hours). */
    private static int friction(CommandSourceStack source, int hours) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        List<String> lines = ua.zentix.almighty.feed.Friction.lines(gm.inbox().friction().snapshot(hours * 3_600_000L));
        StringBuilder out = new StringBuilder("Almighty friction, last " + hours + " h (" + lines.size() + " players):");
        for (String l : lines) out.append("\n").append(l);
        if (lines.isEmpty()) out.append(" nothing yet");
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return lines.size();
    }

    /**
     * {@code /almighty check <player> <command>} (feedback F4): the command's effect as the server reads it (path, kind,
     * whom, what it takes) and the answer in the world's own profile every layer of the
     * decision with the deciding one named, and whether the owner's confirm_first or ask_admin lists it. Nothing runs. Public for GameTest.
     */
    /** {@code /almighty check pack <name>} (E6.4): every kind the pack's files define, and what runs on its own. */
    public static int checkPack(CommandSourceStack source, String name) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        }
        com.google.gson.JsonObject c;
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
            source.sendSuccess(() -> Component.literal("  runs every " + r.getKey() + ": " + r.getValue()), false);
        }
        return 1;
    }

    public static int check(CommandSourceStack source, net.minecraft.server.level.ServerPlayer player, String command) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        }
        String agent = ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get();
        var policy = gm.policies().current();
        ua.zentix.almighty.policy.Role ceiling = policy.ceiling(agent);
        ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.min(ua.zentix.almighty.policy.Nodes.role(player.getUUID()), ceiling);
        int op = Mc.opLevel(source.getServer(), player.getGameProfile());
        int runLevel = role == ua.zentix.almighty.policy.Role.OWNER ? 4 : Math.min(Math.max(op, role.commandLevel()), ceiling.commandLevel());
        CommandSourceStack as = Mc.withLevel(player.createCommandSourceStack(), runLevel);
        var effects = gm.effects();
        List<String> commands = List.of(command);
        // E2.6: the content kinds a row lifts for this player are shown as they would be decided.
        java.util.List<ua.zentix.almighty.policy.effect.Effect> list;
        try {
            list = ua.zentix.almighty.policy.ContentLimits.lifting(gm.gate().contentLifted(new ua.zentix.almighty.policy.rights.RightsTable.Subject(
                    role, player.getUUID(), ua.zentix.almighty.policy.Identity.verified(player.getUUID()), agent, ceiling, op)),
                    () -> effects.read(as, commands, player.getUUID()));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            // Reading effects records a refusal in the effect; it never throws one.
            throw new IllegalStateException(e);
        }
        int needed = effects.levelNeeded(as, commands);
        gm.profile();
        var profile = gm.profiles().active();
        var decision = ua.zentix.almighty.policy.effect.Decide.decide(list,
                gm.allowance(profile, role, op, ceiling, needed, player.getUUID(), agent));
        String name = Mc.name(player.getGameProfile());
        for (var e : list) source.sendSuccess(() -> Component.literal("Check " + name + ": " + e.plain()), false);
        source.sendSuccess(() -> Component.literal("Decided (" + profile.name() + ", " + role.id() + "): " + decision.outcome().id()
                + (decision.reason() == null ? " at level " + decision.level() : " — " + decision.layer() + ": " + decision.reason())), false);
        for (String t : decision.trace()) source.sendSuccess(() -> Component.literal("  " + t), false);
        // The rights table's row behind each kind (E2.2): the requester's and the ceiling's deciding row by its source.
        java.util.Set<String> kinds = new java.util.LinkedHashSet<>();
        for (var e : list) if (e.parsed()) kinds.addAll(e.kinds());
        var subject = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, player.getUUID(),
                ua.zentix.almighty.policy.Identity.verified(player.getUUID()), agent, ceiling, op);
        for (String t : gm.rights().table(profile).trace(subject, kinds, null, gm.rights().now())) {
            source.sendSuccess(() -> Component.literal("  rights: " + t), false);
        }
        String first = ua.zentix.almighty.policy.effect.Effects.listed(gm.gate().confirmFirst(), list);
        if (first != null && role != ua.zentix.almighty.policy.Role.OWNER) {
            source.sendSuccess(() -> Component.literal("  asks " + name + " first (confirm_first: " + first + ")"), false);
        }
        String admin = ua.zentix.almighty.policy.effect.Effects.listed(gm.gate().askAdmin(), list);
        if (admin != null && decision.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE) {
            source.sendSuccess(() -> Component.literal("  refused, so it waits for an admin (ask_admin: " + admin + ")"), false);
        }
        return 1;
    }

    /**
     * {@code /almighty rights [player <p> | role <r> | agent <a>] [kind]} (E2.13): the compiled rows that apply, one line
     * each with its source and until ({@code RightsView}). Without a subject: the default agent unasked, at its floor.
     */
    static int rights(CommandSourceStack source, String who, net.minecraft.server.level.ServerPlayer player, String kind) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(Component.literal("Almighty is not running on this server"));
            return 0;
        }
        var policy = gm.policies().current();
        String agent = ua.zentix.almighty.GmConfig.FEED_DEFAULT_AGENT.get();
        ua.zentix.almighty.policy.rights.RightsTable.Subject s;
        String title;
        if (player != null) {
            java.util.UUID id = player.getUUID();
            ua.zentix.almighty.policy.Role ceiling = policy.ceiling(agent);
            s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(ua.zentix.almighty.policy.Role.min(ua.zentix.almighty.policy.Nodes.role(id), ceiling),
                    id, ua.zentix.almighty.policy.Identity.verified(id), agent, ceiling, Mc.opLevel(source.getServer(), player.getGameProfile()));
            title = Mc.name(player.getGameProfile()) + " (" + s.role().id() + ") through " + agent;
        } else if (who.startsWith("role:")) {
            ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.parse(who.substring(5));
            if (role == null) {
                source.sendFailure(Component.literal("No role " + who.substring(5) + ": guest, member, builder, admin or owner"));
                return 0;
            }
            // A role's rows: a stand-in player of that role (a player's own rows never match it), no ceiling.
            s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, new java.util.UUID(0, 0), true, agent, ua.zentix.almighty.policy.Role.OWNER, 0);
            title = "role " + role.id();
        } else {
            String name = who.startsWith("agent:") ? who.substring(6) : agent;
            s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(policy.floor(name), null, true, name, policy.ceiling(name), 0);
            title = "agent " + name + " unasked (floor " + policy.floor(name).id() + ", ceiling " + policy.ceiling(name).id() + ")";
        }
        java.util.List<String> lines = gm.gate().rightsLines(s, kind);
        source.sendSuccess(() -> Component.literal("Rights of " + title + (kind == null ? "" : ", kind " + kind) + ": " + lines.size() + " rows"
                + (s.role() == ua.zentix.almighty.policy.Role.OWNER ? " (the owner holds every kind whatever the rows say)" : "")), false);
        for (String l : lines) source.sendSuccess(() -> Component.literal("  " + l), false);
        return lines.size();
    }

    /** An owner subcommand: permission level 4. */
    private static LiteralArgumentBuilder<CommandSourceStack> owner(String name) {
        return Commands.literal(name).requires(s -> Mc.has(s, 4));
    }

    /**
     * Stopping and undoing the GM (principle 2, G61: the owner can always stop the GM and undo its work): permission
     * level 4, or a verified owner from policy.toml typing it in game, op or not.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> stopper(String name) {
        return Commands.literal(name).requires(s -> Mc.has(s, 4) || isPolicyOwner(s));
    }

    /** A verified owner from policy.toml typing it in game, whatever their op level (G61). */
    public static boolean isPolicyOwner(CommandSourceStack s) {
        net.minecraft.server.level.ServerPlayer typist = Mc.typedBy(s);
        return typist != null && ua.zentix.almighty.policy.Identity.verified(typist.getUUID())
                && ua.zentix.almighty.policy.Nodes.role(typist.getUUID()) == ua.zentix.almighty.policy.Role.OWNER;
    }

    /**
     * Owners and agent tokens (who gets owner rights and the engine): the console, or a verified owner from
     * policy.toml. An operator who is not an owner is an admin on the ladder and cannot make themselves owner.
     */
    private static LiteralArgumentBuilder<CommandSourceStack> trueOwner(String name) {
        return Commands.literal(name).requires(AlmightyCommand::isTrueOwner);
    }

    /** The console, or a verified owner from policy.toml (see {@link #trueOwner}). */
    public static boolean isTrueOwner(CommandSourceStack s) {
        if (!Mc.has(s, 4)) return false;
        // Who typed it, not who it runs as: "/execute as <owner> run almighty …" by another operator is that operator's.
        net.minecraft.server.level.ServerPlayer typist = Mc.typedBy(s);
        if (typist != null) {
            return ua.zentix.almighty.policy.Identity.verified(typist.getUUID())
                    && ua.zentix.almighty.policy.Nodes.role(typist.getUUID()) == ua.zentix.almighty.policy.Role.OWNER;
        }
        return s.getEntity() == null && (s.source == s.getServer() || s.source instanceof net.minecraft.server.rcon.RconConsoleSource);
    }

    private static Bridge bridge(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        return gm == null ? null : gm.bridge();
    }

    private static Bridge need(CommandSourceStack source) {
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
    private static int pause(CommandSourceStack source, String agent, boolean on) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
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
     * {@code /almighty stop [agent]}: pause (kept across restarts), cancel the jobs (their changes close, so
     * {@code /almighty undo} reverts them), stop the bots, turn the agent rules off. {@code /almighty resume} lifts the
     * pause only.
     */
    private static int stop(CommandSourceStack source, String agent) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        com.google.gson.JsonObject r = gm.stop(agent);
        gm.audit().owner(source.getTextName(), "stop", agent == null ? "all" : agent);
        String who = agent == null ? "every agent" : "agent " + agent;
        int rules = r.getAsJsonArray("rules_off").size();
        source.sendSuccess(() -> Component.literal("Stopped " + who + ": " + (r.has("restart_cancelled") ? "the pending server stop called off, " : "")
                + r.get("jobs_cancelled").getAsInt() + " job(s) cancelled, "
                + r.get("bots_stopped").getAsInt() + " bot(s) stopped, " + rules + " rule(s) off; paused until /almighty resume"
                + (agent == null ? "" : " " + agent) + " (also after a restart). /almighty log" + (agent == null ? "" : " " + agent) + " shows its changes; /almighty undo <change> reverts one"), true);
        return 1;
    }

    /**
     * {@code /almighty undo since <time> [agent|all] [force]}: {@code time} is a duration back from now ({@code 30m},
     * {@code 1h30m}, {@code 2d}) or the last {@code HH:MM} in the policy's timezone. Every change of that agent (or of
     * every agent) since then, newest first; one summary line when the last one ends.
     */
    private static int undoSince(CommandSourceStack source, String time, String agent, boolean force) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        long since;
        java.time.Duration back = ua.zentix.almighty.policy.Roles.parse(time);
        if (back != null) {
            since = System.currentTimeMillis() - back.toMillis();
        } else {
            try {
                since = ua.zentix.almighty.policy.RoleCalls.until(time.replace('.', ':'), gm.policies().current().timezone(), java.time.Instant.now()) - 86_400_000L;
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                source.sendFailure(Component.literal("Since when: a duration (30m, 1h30m, 2d) or a time of day (12.30, or \"12:30\" in quotes), not " + time));
                return 0;
            }
        }
        String who = agent == null || agent.equals("all") ? null : agent;
        gm.audit().owner(source.getTextName(), "undo since", time + " " + (who == null ? "all" : who) + (force ? " force" : ""));
        String what = (who == null ? "every agent's changes" : "agent " + who + "'s changes") + " since " + time;
        source.sendSuccess(() -> Component.literal("Undoing " + what + ", newest first…"), true);
        gm.undoSince(since, who, force).whenComplete((r, e) -> source.getServer().execute(() -> {
            if (e != null) {
                source.sendFailure(Component.literal("Undo since " + time + " stopped: " + e.getMessage()));
                return;
            }
            int all = r.getAsJsonArray("changes").size(), done = r.getAsJsonArray("reverted").size();
            StringBuilder line = new StringBuilder(all == 0 ? "Nothing to undo: no change of " + what
                    : "Undone " + done + " of " + all + " change(s) (" + what + ")");
            long conflicts = r.get("conflicts").getAsLong();
            if (conflicts > 0) line.append("; ").append(conflicts).append(" position(s) changed since were left (conflicts)");
            if (r.has("missing_mod")) line.append("; skipped blocks whose mod is gone: ").append(r.get("missing_mod"))
                    .append(force ? "" : " (force reverts those whose new block is gone)");
            if (r.has("failed")) line.append("; could not undo: ").append(few(r.get("failed")));
            if (r.has("open")) line.append("; still being written, so left (undo them when they end): ").append(few(r.get("open")));
            source.sendSuccess(() -> Component.literal(line.toString()), true);
        }));
        return 1;
    }

    /** {@code /almighty cancel <job|all>}: the owner ends a job (any agent's) or every job now; its change closes. */
    private static int cancel(CommandSourceStack source, long job) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        if (job < 0) {
            int n = gm.cancelJobs(null, true);
            gm.audit().owner(source.getTextName(), "cancel", "all");
            source.sendSuccess(() -> Component.literal("Cancelled " + n + " job(s)"), true);
            return 1;
        }
        if (!gm.jobs().cancel(job)) {
            source.sendFailure(Component.literal("No job " + job + " is waiting or running"));
            return 0;
        }
        gm.audit().owner(source.getTextName(), "cancel", String.valueOf(job));
        source.sendSuccess(() -> Component.literal("Cancelled job " + job), true);
        return 1;
    }

    /** The last entries of the audit log, optionally of one agent. */
    private static int log(CommandSourceStack source, String who, int count) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        // An agent's name, or a player's (the calls made for their requests).
        java.util.UUID player = null;
        if (who != null) {
            var online = source.getServer().getPlayerList().getPlayerByName(who);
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
            if (!params.isEmpty() && !params.equals("{}")) out.append(' ').append(params.length() > 80 ? params.substring(0, 80) + "…" : params);
        }
        String text = out.toString();
        source.sendSuccess(() -> Component.literal(text), false);
        return entries.size();
    }

    /** online: UUIDs from Mojang (or the proxy); offline: from the name (Portable's identity marker). */
    private static String uuids(net.minecraft.server.MinecraftServer server) {
        return server.usesAuthentication() || ua.zentix.almighty.policy.Identity.mode() == ua.zentix.almighty.policy.Identity.Mode.PROXY
                ? "online" : "offline";
    }

    private static java.util.Set<String> agentNames(GmServer gm) {
        Bridge bridge = gm.bridge();
        return bridge == null ? java.util.Set.of("gm") : new java.util.TreeSet<>(bridge.agents().names());
    }

    private static java.nio.file.Path worldDir(net.minecraft.server.MinecraftServer server) {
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

    private static int export(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null || gm.files() == null) return 0;
        String stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", java.util.Locale.ROOT));
        java.nio.file.Path zip = source.getServer().getServerDirectory().resolve("almighty-export-" + stamp + ".zip");
        java.nio.file.Path config = gm.files().dir(), world = worldDir(source.getServer());
        String uuids = uuids(source.getServer());
        java.util.Set<String> agents = agentNames(gm);
        boolean[] ok = {true};
        source.sendSuccess(() -> Component.literal("Exporting…"), false);
        offThread(source, () -> {
            try {
                var m = ua.zentix.almighty.documents.Portable.export(config, world, uuids, agents, zip);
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

    private static int importFrom(CommandSourceStack source, String file) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null || gm.files() == null) return 0;
        java.nio.file.Path dir = source.getServer().getServerDirectory().toAbsolutePath().normalize();
        java.nio.file.Path zip = dir.resolve(file).normalize();
        if (!zip.startsWith(dir) || !zip.getFileName().toString().endsWith(".zip") || !java.nio.file.Files.isRegularFile(zip)) {
            source.sendFailure(Component.literal("Give an export's .zip in the server folder (/almighty export writes one there)"));
            return 0;
        }
        java.nio.file.Path config = gm.files().dir(), world = worldDir(source.getServer());
        String uuids = uuids(source.getServer());
        java.util.Set<String> agents = agentNames(gm);
        boolean[] ok = {true};
        source.sendSuccess(() -> Component.literal("Importing…"), false);
        offThread(source, () -> {
            try {
                var out = ua.zentix.almighty.documents.Portable.importFrom(zip, config, world, uuids, agents);
                String why = gm.policies().reload();
                gm.audit().owner(source.getTextName(), "import", zip.getFileName() + ": " + out.getAsJsonArray("imported").size() + " documents");
                int held = out.getAsJsonArray("unloaded_rules").size();
                var scripts = out.getAsJsonArray("scripts_to_approve");
                return Component.literal("Imported " + out.getAsJsonArray("imported").size() + " documents"
                        + (held > 0 ? "; " + held + " rule(s) of agents without a token here stay unloaded" : "")
                        + (scripts.isEmpty() ? "" : "; scripts to approve before they run: " + scripts + " (/almighty script approve <name>)")
                        + (why == null ? "; policy.toml now lists " + gm.policies().current().owners().size() + " owner(s): check them"
                                : "; policy.toml refused, the previous policy stays: " + why)
                        + ". Restart the server to load rules and memory.");
            } catch (ua.zentix.almighty.documents.Portable.Refused e) {
                ok[0] = false;
                return Component.literal("Not imported: " + e.getMessage());
            } catch (IOException | RuntimeException e) {
                ok[0] = false;
                return Component.literal("Import failed: " + e.getMessage());
            }
        }, ok);
        return 1;
    }

    private static int reload(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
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

    private static int decide(CommandSourceStack source, String nonce, boolean allow) {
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
    private static int grant(CommandSourceStack source, String nonce, boolean always) {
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
    private static int grants(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        var list = gm.roles().kindGrants();
        StringBuilder out = new StringBuilder("Rights given to roles (" + list.size() + "):");
        for (var g : list) {
            out.append("\n").append(g.role().id()).append(": ").append(g.node()).append(g.until() == 0 ? ", always"
                    : ", until " + clock(java.time.Instant.ofEpochMilli(g.until()).toString(), gm.policies().current().timezone()))
                    .append(" (by ").append(g.by()).append(") — /almighty grants clear ").append(g.node());
        }
        source.sendSuccess(() -> Component.literal(out.toString()), false);
        return list.size();
    }

    private static int clearGrant(CommandSourceStack source, String right) {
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
     * The exact call of a question, for whoever was shown it: the player it asks (requester kind), an admin who may
     * decide it, or the console. The nonce is only ever shown to them; an unknown or foreign one says nothing more.
     */
    private static int show(CommandSourceStack source, String nonce) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        net.minecraft.server.level.ServerPlayer by = Mc.typedBy(source);
        java.util.UUID id = by == null ? null : by.getUUID();
        var p = gm.decisions().confirmations().byNonce(nonce, id);
        boolean may = p != null && (id == null ? source.getEntity() == null && Mc.has(source, 4)
                : p.kind == ua.zentix.almighty.policy.Confirmations.Kind.REQUESTER ? id.equals(p.confirmer)
                : ua.zentix.almighty.policy.Identity.verified(id) && ua.zentix.almighty.policy.Nodes.holds(id, p.node)
                && (p.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE || ua.zentix.almighty.policy.Nodes.holds(id, ua.zentix.almighty.policy.Node.APPROVE)));
        if (!may) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.decide.gone", ua.zentix.almighty.feed.GmMessages.language(by)));
            return 0;
        }
        Component line = ua.zentix.almighty.policy.Prompts.show(p, ua.zentix.almighty.feed.GmMessages.language(by));
        source.sendSuccess(() -> line, false);
        return 1;
    }

    /** Admin requests the viewer may decide (the console sees all). */
    private static int inbox(CommandSourceStack source) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        java.util.UUID id = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer p ? p.getUUID() : null;
        String lang = ua.zentix.almighty.feed.GmMessages.language(source.getEntity() instanceof net.minecraft.server.level.ServerPlayer q ? q : null);
        int n = 0;
        for (var p : gm.decisions().confirmations().waitingForAdmins()) {
            if (id == null ? !Mc.has(source, 4) : !(ua.zentix.almighty.policy.Identity.verified(id) && ua.zentix.almighty.policy.Nodes.holds(id, p.node)
                    && (p.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE || ua.zentix.almighty.policy.Nodes.holds(id, ua.zentix.almighty.policy.Node.APPROVE)))) continue;
            // The console and Bedrock players cannot click: the typed commands and the exact call written out.
            Component line = ua.zentix.almighty.policy.Prompts.inboxLine(p, lang, id == null || ua.zentix.almighty.policy.Identity.bedrock(id));
            source.sendSuccess(() -> line, false);
            n++;
        }
        if (n == 0) source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.inbox.none", lang), false);
        return n;
    }

    /** Undo a journal change: the player it was made for (typed by them), or the console / a level-4 operator. */
    /**
     * Undo every change of one request ({@code group}, newest first), one after another: each revert starts once the
     * one before has finished, so a later build over an earlier one is reverted before the earlier one (no false
     * conflicts). The same rules per change as a single undo; changes already undone are skipped. One "Undoing" line,
     * a line for a piece that did not finish, and the rest stops there.
     */
    private static int undoAll(CommandSourceStack source, GmServer gm, int shown, List<Long> group, String lang) {
        List<Long> todo = new java.util.ArrayList<>();
        boolean level4 = Mc.has(source, 4) || isPolicyOwner(source);
        net.minecraft.server.level.ServerPlayer typed = Mc.typedBy(source);
        for (long id : group) {
            var meta = gm.journal().describe(id);
            if (meta == null || meta.has("undone_by")) continue;
            boolean mine = typed != null && meta.has("requester") && typed.getUUID().toString().equals(meta.get("requester").getAsString())
                    && !meta.get("method").getAsString().equals("undo");
            if (!mine && !level4) {
                source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.not_yours", lang, String.valueOf(shown)));
                return 0;
            }
            if (gm.reverting(id)) {
                source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.running", lang, String.valueOf(shown)), false);
                return 0;
            }
            todo.add(id);
        }
        if (todo.isEmpty()) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.already", lang, String.valueOf(shown)), false);
            return 0;
        }
        var server = source.getServer();
        java.util.concurrent.CompletableFuture<Boolean> chain = java.util.concurrent.CompletableFuture.completedFuture(true);
        boolean[] first = {true};
        for (long id : todo) {
            chain = chain.thenCompose(ok -> {
                if (!ok) return java.util.concurrent.CompletableFuture.completedFuture(false);
                return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return gm.revert(id, null, new com.google.gson.JsonObject(), 0);
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        throw new java.util.concurrent.CompletionException(e);
                    }
                }).thenCompose(f -> f).handle((started, e) -> {
                    java.util.concurrent.CompletableFuture<Boolean> ended = new java.util.concurrent.CompletableFuture<>();
                    server.execute(() -> {
                        Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
                        if (cause != null) {
                            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.failed", lang, String.valueOf(shown),
                                    String.valueOf(cause.getMessage())));
                            ended.complete(false);
                            return;
                        }
                        if (first[0]) {
                            first[0] = false;
                            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.started", lang, String.valueOf(shown)), false);
                        }
                        List<ua.zentix.almighty.work.Job> jobs = new java.util.ArrayList<>();
                        for (com.google.gson.JsonElement j : started.getAsJsonObject().getAsJsonArray("jobs")) {
                            ua.zentix.almighty.work.Job job = gm.jobs().get(j.getAsLong());
                            if (job != null) jobs.add(job);
                        }
                        tellLeft(source, lang, List.of(started.getAsJsonObject()), jobs);
                        java.util.concurrent.CompletableFuture.allOf(jobs.stream().map(ua.zentix.almighty.work.Job::done)
                                .toArray(java.util.concurrent.CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                            for (ua.zentix.almighty.work.Job job : jobs) {
                                if (job.state() != ua.zentix.almighty.work.Job.State.DONE) {
                                    source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.partial", lang, String.valueOf(shown),
                                            "#" + job.id() + ", " + job.state().id()));
                                    ended.complete(false);
                                    return;
                                }
                            }
                            ended.complete(true);
                        }));
                    });
                    return ended;
                }).thenCompose(f -> f);
            });
        }
        gm.audit().owner(source.getTextName(), "undo", "changes " + todo);
        return 1;
    }

    /**
     * G123: once a revert's pieces end, the player who asked is told in one line what stayed as it was (changed since:
     * a block built over, drops someone took) and what it could not reach (unloaded, offline, not recorded), from the
     * revert's own report; nothing when everything came back.
     */
    private static void tellLeft(CommandSourceStack source, String lang, List<com.google.gson.JsonObject> results, List<ua.zentix.almighty.work.Job> jobs) {
        java.util.concurrent.CompletableFuture.allOf(jobs.stream().map(ua.zentix.almighty.work.Job::done)
                .toArray(java.util.concurrent.CompletableFuture[]::new)).thenRun(() -> source.getServer().execute(() -> {
            List<com.google.gson.JsonObject> ds = new java.util.ArrayList<>();
            for (ua.zentix.almighty.work.Job j : jobs) ds.add(j.describe());
            long kept = 0, missed = 0;
            for (com.google.gson.JsonObject r : results) {
                long[] l = ua.zentix.almighty.audit.RevertReport.left(ua.zentix.almighty.audit.RevertReport.of(r, ds, null));
                kept += l[0];
                missed += l[1];
            }
            if (kept + missed == 0) return;
            long k = kept, m = missed;
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.left", lang, String.valueOf(k), String.valueOf(m)), false);
        }));
    }

    private static int undo(CommandSourceStack source, int id) {
        net.minecraft.server.level.ServerPlayer typed = Mc.typedBy(source);
        return undo(source, id, ua.zentix.almighty.feed.GmMessages.language(typed));
    }

    /**
     * {@code /almighty undo <change>} (a receipt's [Undo]): every reply in the player's language (lead's N7), said once
     * and only when known (N8: "Undoing" only after the undo started; a second click says plainly it is already undone).
     */
    public static int undo(CommandSourceStack source, int id, String lang) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        // A receipt's request made several changes (a house in three builds): its [Undo] reverts them all.
        List<Long> group = gm.requestChanges(id);
        if (group.size() > 1) return undoAll(source, gm, id, group, lang);
        var meta = gm.journal().describe(id);
        if (meta == null) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.none", lang));
            return 0;
        }
        boolean mine = Mc.typedBy(source) instanceof net.minecraft.server.level.ServerPlayer p && meta.has("requester")
                && p.getUUID().toString().equals(meta.get("requester").getAsString()) && !meta.get("method").getAsString().equals("undo");
        if (!mine && !Mc.has(source, 4) && !isPolicyOwner(source)) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.not_yours", lang));
            return 0;
        }
        if (meta.has("undone_by")) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.already", lang), false);
            return 0;
        }
        // Still being made (a build that outlasted its call): it can be undone once it is done, said plainly.
        if (meta.has("open")) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.still_building", lang));
            return 0;
        }
        // Still running (it may yet fail): said as such, not as done.
        if (gm.reverting(id)) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.running", lang), false);
            return 0;
        }
        // Told when the revert ends (stability audit M3): it can fail after it started (chunk budget, a missing
        // dimension, a timeout), and "Undoing" alone would then be untrue.
        // Read and grouped off the server thread (a large change would hold the tick), started on it.
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return gm.revert(id, null, new com.google.gson.JsonObject(), 0);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).thenCompose(f -> f).whenComplete((started, e) -> source.getServer().execute(() -> {
            Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
            if (cause != null) {
                // Two clicks at once: the other one is undoing it.
                String m = cause.getMessage() == null ? "" : cause.getMessage();
                if (cause instanceof ua.zentix.almighty.bridge.RpcException r && r.status() == 409 && (m.contains("already undone") || m.contains("being undone already"))) {
                    String key = m.contains("already undone") ? "almighty.undo.already" : "almighty.undo.running";
                    source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line(key, lang), false);
                    return;
                }
                source.sendFailure(undoFailure("almighty.undo.failed", lang, source, String.valueOf(cause.getMessage())));
                return;
            }
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.started", lang), false);
            // Its pieces run over later ticks: a piece that fails (a timeout) is told when it ends.
            List<ua.zentix.almighty.work.Job> jobs = new java.util.ArrayList<>();
            for (com.google.gson.JsonElement j : started.getAsJsonObject().getAsJsonArray("jobs")) {
                ua.zentix.almighty.work.Job job = gm.jobs().get(j.getAsLong());
                if (job == null) continue;
                jobs.add(job);
                job.done().thenAccept(d -> source.getServer().execute(() -> {
                    if (job.state() != ua.zentix.almighty.work.Job.State.DONE) {
                        source.sendFailure(undoFailure("almighty.undo.partial", lang, source,
                                "#" + job.id() + ", " + job.state().id() + (d.has("error") ? ": " + d.get("error").getAsString() : "")));
                    }
                }));
            }
            tellLeft(source, lang, List.of(started.getAsJsonObject()), jobs);
        }));
        gm.audit().owner(source.getTextName(), "undo", "change " + id);
        return 1;
    }

    /**
     * A failed undo in plain words (lead's P7: never a raw exception in the line); operators (level 4) find the
     * server's reason on hover, in English, for the log they may read next.
     */
    private static Component undoFailure(String key, String lang, CommandSourceStack source, String reason) {
        Component line = ua.zentix.almighty.policy.Prompts.line(key, lang);
        if (!Mc.has(source, 4)) return line;
        Component hover = ua.zentix.almighty.feed.GmMessages.get("almighty.undo.reason", lang, reason);
        return line.copy().withStyle(s -> s.withHoverEvent(Mc.showText(hover)));
    }

    /** A player by name: online, else the server's profile cache (players who joined before). */
    private static com.mojang.authlib.GameProfile profile(CommandSourceStack source, String name) {
        var online = source.getServer().getPlayerList().getPlayerByName(name);
        if (online != null) return online.getGameProfile();
        return Mc.cachedProfile(source.getServer(), name);
    }

    private static int role(CommandSourceStack source, String name, String roleName, String durationText) {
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
        if (!granter.atLeast(ua.zentix.almighty.policy.Role.ADMIN)) {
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
                        + until(java.time.Instant.now().plus(d), gm.policies().current().timezone()));
        gm.audit().owner(by, "role", text);
        source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line(text), true);
        return 1;
    }

    /**
     * An audit time (UTC, ISO) as the owner reads it: HH:mm:ss in the policy's timezone, which is the server JVM's
     * zone when unset (lead's F11: the log showed UTC).
     */
    static String clock(String iso, java.time.ZoneId zone) {
        try {
            return java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.ROOT).format(java.time.Instant.parse(iso).atZone(zone));
        } catch (java.time.DateTimeException e) {
            return iso;
        }
    }

    /** A time in the policy's zone, as players read it: {@code 2026-11-28 18:30 Europe/Warsaw}. */
    static String until(java.time.Instant at, java.time.ZoneId zone) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT).format(at.atZone(zone)) + " " + zone.getId();
    }

    /** Owners are UUIDs in policy.toml: added and removed by the owner (level 4), the file validated and reloaded. */
    private static int owners(CommandSourceStack source, String name, boolean add) {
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
    private static int script(CommandSourceStack source, String name, boolean approve) {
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

    private static int scripts(CommandSourceStack source) {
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
    private static int policyUndo(CommandSourceStack source) {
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

    /** Who the server thinks you are: UUID (for owners in policy.toml), whether it is verified, your role. */
    private static int whoami(CommandSourceStack source) {
        if (!(source.getEntity() instanceof net.minecraft.server.level.ServerPlayer p)) {
            source.sendSuccess(() -> Component.literal("The console is the owner by definition"), false);
            return 1;
        }
        java.util.UUID id = p.getUUID();
        boolean verified = ua.zentix.almighty.policy.Identity.verified(id);
        String role = ua.zentix.almighty.policy.Nodes.role(id).id();
        Component line = Component.literal("UUID ").append(Component.literal(id.toString()).withStyle(s -> s
                        .withClickEvent(Mc.copyToClipboard(id.toString()))
                        .withUnderlined(true)))
                .append(Component.literal((verified ? ", verified" : ", not verified (offline UUID)") + ", role " + role));
        source.sendSuccess(() -> line, false);
        // E10.1: what concerns this player in the rights table, with each row's source, and the claim they stand in.
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 1;
        String lang = ua.zentix.almighty.feed.GmMessages.language(p);
        for (String[] r : gm.gate().concerning(id)) {
            String words = ua.zentix.almighty.policy.effect.Effect.words(r[1]);
            Component c = ua.zentix.almighty.feed.GmMessages.get(r[0].equals("others") ? "almighty.whoami.others" : "almighty.whoami.lifted", lang,
                    words + " (" + r[1] + ")", r[2], r[3]);
            source.sendSuccess(() -> c, false);
        }
        // G22 (principle 7): the rules that can stop what a player does, with whose they are.
        for (String[] r : gm.rules().cancelling()) {
            Component c = ua.zentix.almighty.feed.GmMessages.get("almighty.whoami.rule", lang, r[0], r[1], r[2]);
            source.sendSuccess(() -> c, false);
        }
        net.minecraft.core.BlockPos at = p.blockPosition();
        if (gm.claims().active() && gm.claims().claimed(ua.zentix.almighty.platform.Mc.level(p), at.getX() >> 4, at.getZ() >> 4)) {
            boolean mine = gm.claims().claimedFor(id, ua.zentix.almighty.platform.Mc.level(p), at.getX() >> 4, at.getZ() >> 4);
            source.sendSuccess(() -> ua.zentix.almighty.feed.GmMessages.get(mine ? "almighty.whoami.claim_yours" : "almighty.whoami.claim_other", lang), false);
        }
        return 1;
    }

    /** A list for one chat line (G79: undo since may reach thousands of changes): its size and the first ten. */
    private static String few(com.google.gson.JsonElement list) {
        if (!(list instanceof com.google.gson.JsonArray a) || a.size() <= 10) return String.valueOf(list);
        com.google.gson.JsonArray head = new com.google.gson.JsonArray();
        for (int i = 0; i < 10; i++) head.add(a.get(i));
        return a.size() + " (first ten: " + head + ")";
    }
}
