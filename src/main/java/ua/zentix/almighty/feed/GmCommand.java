package ua.zentix.almighty.feed;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

/**
 * A player's private channel to the game master: any player can use {@code /gm <text>}. The text enters the feed
 * as a {@code gm} event (player, location, text), hidden from other players and operators; the sender sees a gray
 * line "You → Almighty: ..." ({@link #echo}). The game master can reply privately with {@code say} and {@code to}.
 * {@code /gm @<agent> <text>} addresses another agent ({@link Inbox}).
 */
public final class GmCommand {
    static final String NAME = "gm";

    private GmCommand() {}

    /**
     * The player's own controls: {@code /gm stop|undo|restore|mute|unmute|who|leave}, each the whole text (a longer text is a
     * message). {@code restore}: what was done to them, with [Restore] ({@link Restore}).
     */
    static final java.util.List<String> CONTROLS = java.util.List.of("stop", "undo", "restore", "mute", "unmute", "who", "leave");
    /**
     * Every word /gm answers as a control rather than a message (the controls and "adopt <scope>"): each has its
     * heading in docs/reference/commands.md, checked by {@code GmReferenceGameTests}.
     */
    public static final java.util.List<String> WORDS = java.util.stream.Stream.concat(CONTROLS.stream(), java.util.stream.Stream.of("adopt")).toList();
    /**
     * The rights-table rows through one mind that reach this player now (06.12 P1, VISION principle 7: a widening the
     * owner made for an event is visible to the players it affects): what they may ask that mind for beyond their own
     * rights, what it refuses them, and until when.
     */
    private static void mindRows(GmServer gm, ServerPlayer player) {
        ua.zentix.almighty.policy.Policy policy = gm.policies().current();
        ua.zentix.almighty.policy.Role own = ua.zentix.almighty.policy.Nodes.role(player.getUUID());
        long now = System.currentTimeMillis();
        java.time.format.DateTimeFormatter at = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                .withZone(policy.timezone());
        for (var e : policy.agents().entrySet()) {
            // What the player gets through the agent: their role under its ceiling.
            ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.min(own, policy.ceiling(e.getKey()));
            for (var m : e.getValue().minds().entrySet()) {
                ua.zentix.almighty.policy.Policy.MindRules r = m.getValue();
                if (!r.live(now)) continue;
                java.util.Set<String> may = new java.util.TreeSet<>();
                r.grant().forEach((from, kinds) -> {
                    if (role.atLeast(from)) may.addAll(kinds);
                });
                java.util.Set<String> refused = new java.util.TreeSet<>(r.deny());
                r.denyIn().forEach((zone, kinds) -> kinds.forEach(k -> refused.add(k + " @" + zone)));
                if (role == ua.zentix.almighty.policy.Role.OWNER) refused.clear();
                if (may.isEmpty() && refused.isEmpty()) continue;
                String until = r.until() == 0 ? "" : at.format(java.time.Instant.ofEpochMilli(r.until()));
                if (!may.isEmpty()) player.sendSystemMessage(t(until.isEmpty() ? "almighty.gm.who.mind_may" : "almighty.gm.who.mind_may_until",
                        player, m.getKey(), String.join(", ", may), until).copy().withStyle(ChatFormatting.GRAY));
                if (!refused.isEmpty()) player.sendSystemMessage(t(until.isEmpty() ? "almighty.gm.who.mind_refuses" : "almighty.gm.who.mind_refuses_until",
                        player, m.getKey(), String.join(", ", refused), until).copy().withStyle(ChatFormatting.GRAY));
            }
        }
    }

    /** {@code /gm who release <rule>}: the person takes their lines back from a claiming rule (the [Take back] button). */
    private static final java.util.regex.Pattern RELEASE = java.util.regex.Pattern.compile("who release ([A-Za-z0-9_.:#-]{1,64})");

    public static void register(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher) {
        // One greedy argument, as before: a literal "stop" child would make "/gm stop the music" unparsable (brigadier
        // tries only the literal once its word matches), so the controls are the whole text, suggested on tab.
        ua.zentix.almighty.platform.CommandTree.register(dispatcher, Commands.literal(NAME)
                .executes(c -> menu(c.getSource()))
                .then(ua.zentix.almighty.platform.CommandTree.argument("text", StringArgumentType.greedyString())
                        .suggests((c, b) -> Mc.suggest(CONTROLS, b))
                        .executes(c -> send(c.getSource(), StringArgumentType.getString(c, "text")))));
    }

    /** The player who typed this; null (and the source told) for any other source. */
    private static ServerPlayer typing(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        // Only what the player typed: "execute as <player> run gm …" (from the GM, a function or another player)
        // would otherwise speak, and mint a ticket, in that player's name.
        if (Mc.typedBy(source) != player) {
            source.sendFailure(GmMessages.get("almighty.gm.not_typed", GmMessages.language(player)));
            return null;
        }
        return player;
    }

    static int send(CommandSourceStack source, String text) throws CommandSyntaxException {
        ServerPlayer player = typing(source);
        if (player == null) return 0;
        String control = text.strip().toLowerCase(java.util.Locale.ROOT);
        // "/gm leave <game or mind>": a control only when it names something to leave; otherwise it is a message.
        GmServer leaving = control.startsWith("leave ") ? GmServer.of(source.getServer()) : null;
        if (leaving != null) {
            java.util.List<String> targets = leaveTargets(leaving, player, text.strip().substring(6).strip());
            if (targets != null) return leave(leaving, player, text.strip().substring(6).strip(), targets);
        }
        // "/gm adopt <scope>": a control only when that scope holds work; otherwise it is a message.
        GmServer adopting = control.startsWith("adopt ") ? GmServer.of(source.getServer()) : null;
        if (adopting != null) {
            String path = text.strip().substring(6).strip();
            if (!adopting.held().in(path).isEmpty()) return adopt(adopting, player, path);
        }
        java.util.regex.Matcher release = RELEASE.matcher(text.strip());
        if (CONTROLS.contains(control) || release.matches()) {
            GmServer gm = GmServer.of(source.getServer());
            if (gm == null) {
                source.sendFailure(GmMessages.unavailable(GmMessages.language(player)));
                return 0;
            }
            if (release.matches()) return release(gm, player, release.group(1));
            return switch (control) {
                case "stop" -> stop(gm, player);
                case "who" -> who(gm, player);
                case "undo" -> undo(gm, source, player);
                case "restore" -> Restore.list(gm, player);
                case "leave" -> leave(gm, player, null, null);
                default -> mute(gm, player, control.equals("mute"));
            };
        }
        if (GmServer.of(source.getServer()) == null) {
            source.sendFailure(GmMessages.unavailable(player.clientInformation().language()));
            return 0;
        }
        return submit(player, text, "gm") ? 1 : 0;
    }

    /**
     * The one entry for a player's message to the game master: {@code /gm <text>} and the client mod's voice
     * ({@code via} "gm" typed, "voice" spoken). The caller has made sure the player themself said it. On acceptance
     * the player sees their echo first, then any away or paused notice; refused (not heard, over the limit), the
     * server tells them why and there is no echo. Server thread. False if refused or the GM is not running.
     */
    public static boolean submit(ServerPlayer player, String text, String via) {
        return refusal(player, text, via) == null;
    }

    /**
     * As {@link #submit}: null when the message was taken, else why not ({@code unavailable}, or the inbox's drop
     * reason: {@code not_heard}, {@code limit}); the player was told in chat either way (F12).
     */
    public static String refusal(ServerPlayer player, String text, String via) {
        // The client part's channel and a dialog's click are no commands: a login mod does not see them.
        if (!ua.zentix.almighty.policy.Logins.here(player)) {
            // Typed, it passed the login mod: one we do not support, so whether they logged in is not known.
            if (via.equals("gm")) player.sendSystemMessage(t("almighty.gm.login_unknown", player, name()));
            return "unavailable";
        }
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm == null) {
            player.sendSystemMessage(GmMessages.unavailable(GmMessages.language(player)));
            return "unavailable";
        }
        String lang = GmMessages.language(player);
        // Only the sender, never broadcast to operators. The "received" acknowledgement, before any notice.
        if (gm.inbox().gm(player, text, via, () -> player.sendSystemMessage(echo(text, lang)))) return null;
        String why = gm.inbox().lastDrop(player.getUUID());
        return why == null ? "refused" : why;
    }

    /** The game master's name as players read it; one place, so the configured display name can replace it. */
    private static String name() {
        return Status.name();
    }

    private static Component t(String key, ServerPlayer player, Object... args) {
        return GmMessages.get(key, GmMessages.language(player), args);
    }

    /**
     * {@code /gm} alone: the long-text box ({@link LongText}): on 26.x a dialog holding it and the menu's actions; on
     * 1.21.1 the client part's box (when the player has it) and the one-line chat menu,
     * "Almighty · [Ask] [Stop] [Undo last] [Done to me] [Mute]".
     */
    static int menu(CommandSourceStack source) throws CommandSyntaxException {
        ServerPlayer player = typing(source);
        if (player == null) return 0;
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) {
            source.sendFailure(GmMessages.unavailable(GmMessages.language(player)));
            return 0;
        }
        boolean muted = gm.mutes().muted(player.getUUID());
        // 26.x: the dialog with the long-text box and the menu's actions. 1.21.1 with the client part: its box opens,
        // and the chat menu still comes (its actions are not in the client's box).
        if (LongText.open(player, muted) && Mc.hasDialogs()) return 1;
        player.sendSystemMessage(menu(player, muted));
        return 1;
    }

    /** The menu line for this player (muted: [Unmute] in place of [Mute]). */
    public static Component menu(ServerPlayer player, boolean muted) {
        net.minecraft.network.chat.MutableComponent line = Component.literal(name()).withStyle(ChatFormatting.AQUA)
                .append(Component.literal(" ·").withStyle(ChatFormatting.GRAY));
        line.append(button(t("almighty.gm.menu.ask", player), t("almighty.gm.menu.ask_hint", player, name()), Mc.suggestCommand("/gm ")));
        line.append(button(t("almighty.gm.menu.stop", player), t("almighty.gm.menu.stop_hint", player, name()), Mc.runCommand("/gm stop")));
        line.append(button(t("almighty.gm.menu.undo", player), t("almighty.gm.menu.undo_hint", player), Mc.runCommand("/gm undo")));
        line.append(button(t("almighty.gm.menu.done_to_me", player), t("almighty.gm.menu.done_to_me_hint", player), Mc.runCommand("/gm restore")));
        line.append(muted
                ? button(t("almighty.gm.menu.unmute", player), t("almighty.gm.menu.unmute_hint", player, name()), Mc.runCommand("/gm unmute"))
                : button(t("almighty.gm.menu.mute", player), t("almighty.gm.menu.mute_hint", player, name()), Mc.runCommand("/gm mute")));
        return line;
    }

    private static Component button(Component label, Component hint, net.minecraft.network.chat.ClickEvent click) {
        return Component.literal(" [").append(label).append("]").withStyle(s -> s.withColor(ChatFormatting.GREEN)
                .withClickEvent(click).withHoverEvent(Mc.showText(hint)));
    }

    /**
     * {@code /gm stop}: stop every scope that serves this player (gm-sessions C2: the hard off of everything the GM does
     * for them, its rules too), and nothing of other players or of the agents' own; the fence stays up until this
     * player speaks again (or the mind's host confirms it read the stop). The agent learns it from the player's stream
     * ({@code player/<p>}, type {@code gm_stop}); each scope it stopped is a {@code stop} event on {@code system}.
     * Returns 1 if anything stopped.
     */
    static int stop(GmServer gm, ServerPlayer player) {
        java.util.UUID me = player.getUUID();
        String who = Mc.name(player.getGameProfile());
        com.google.gson.JsonArray stopped = new com.google.gson.JsonArray();
        com.google.gson.JsonObject removed = new com.google.gson.JsonObject();
        for (String path : gm.scopes().serving(me)) {
            try {
                com.google.gson.JsonObject r = gm.scopes().stop(path, me, who, true);
                stopped.add(path);
                for (var e : r.getAsJsonObject("removed").entrySet()) {
                    com.google.gson.JsonArray all = removed.has(e.getKey()) ? removed.getAsJsonArray(e.getKey()) : new com.google.gson.JsonArray();
                    all.addAll(e.getValue().getAsJsonArray());
                    removed.add(e.getKey(), all);
                }
            } catch (ua.zentix.almighty.bridge.RpcException gone) {
                // Stopped meanwhile by its own mind: nothing left to stop.
            }
        }
        gm.status().end(me, true);
        // Work that finished before the stop sends no "Done" after it.
        gm.receipts().forget(me);
        boolean any = !stopped.isEmpty();
        com.google.gson.JsonObject d = FeedListeners.where(player);
        d.add("scopes", stopped);
        d.add("removed", removed);
        // The person's own control, a line of theirs (C3): player/<p>, type gm_stop.
        gm.streams().append("player/" + who, ua.zentix.almighty.stream.Streams.Source.player(who), GmServer.typed("gm_stop", d));
        player.sendSystemMessage(t(any ? "almighty.gm.stopped" : "almighty.gm.stopped_none", player, name())
                .copy().withStyle(ChatFormatting.GRAY));
        return any ? 1 : 0;
    }

    /**
     * {@code /gm who}: the rules that take this player's lines to the game master (claiming rules, the owner's default
     * route among them), the first that matches taking each line, each but the owner's with [Take back]: a person may always take their
     * own lines back from a rule (their consent), which leaves everyone else's as they were. Before them, what the minds
     * working for the player are doing in the background.
     */
    static int who(GmServer gm, ServerPlayer player) {
        java.util.List<String[]> claims = gm.rules().claims().claiming(player.getUUID(), Mc.name(player.getGameProfile()));
        mindRows(gm, player);
        doing(gm, player);
        if (claims.isEmpty()) {
            player.sendSystemMessage(t("almighty.gm.who.none", player).copy().withStyle(ChatFormatting.GRAY));
            return 0;
        }
        player.sendSystemMessage(t("almighty.gm.who.head", player).copy().withStyle(ChatFormatting.GRAY));
        for (String[] c : claims) {
            net.minecraft.network.chat.MutableComponent line = t("almighty.gm.who.rule", player, c[0], c[3], c[2]).copy().withStyle(ChatFormatting.GRAY);
            // The owner's default route has no [Take back]: without it nobody would hear the person, with no way back.
            if (c[4].isEmpty()) {
                line.append(button(t("almighty.gm.who.release", player), t("almighty.gm.who.release_hint", player), Mc.runCommand("/gm who release " + c[0])));
            }
            player.sendSystemMessage(line);
        }
        return claims.size();
    }

    /** How many background tasks {@code /gm who} lists; past it their number. */
    private static final int MAX_DOING = 5;

    /** What the minds working for this player do in the background: in their own words (quoted) where it is all this player's. */
    private static void doing(GmServer gm, ServerPlayer player) {
        ua.zentix.almighty.mind.Minds.Background all = gm.minds().doing(player.getUUID(), MAX_DOING);
        for (var d : all.shown()) {
            player.sendSystemMessage((d.text() == null ? t("almighty.gm.who.working", player, d.mind()) : t("almighty.gm.who.doing", player, d.mind(), d.text()))
                    .copy().withStyle(ChatFormatting.GRAY));
        }
        if (all.more() > 0) player.sendSystemMessage(t("almighty.gm.who.doing_more", player, all.more()).copy().withStyle(ChatFormatting.GRAY));
    }

    /** {@code /gm who release <rule>}: that rule no longer takes this player's lines (theirs only). */
    static int release(GmServer gm, ServerPlayer player, String rule) {
        boolean done = gm.rules().claims().release(rule, player.getUUID(), Mc.name(player.getGameProfile()));
        player.sendSystemMessage(t(done ? "almighty.gm.who.released" : "almighty.gm.who.not_found", player, rule).copy().withStyle(ChatFormatting.GRAY));
        return done ? 1 : 0;
    }

    /**
     * {@code /gm undo}: undo this player's latest change (made for their request, not itself an undo, not undone),
     * with the rules of {@code /almighty undo}. Still running: the player is told to stop it first.
     */
    static int undo(GmServer gm, CommandSourceStack source, ServerPlayer player) {
        com.google.gson.JsonObject c = gm.journal().latestFor(player.getUUID());
        if (c == null) {
            player.sendSystemMessage(t("almighty.gm.undo_none", player).copy().withStyle(ChatFormatting.GRAY));
            return 0;
        }
        if (c.has("open")) {
            player.sendSystemMessage(t("almighty.gm.undo_running", player).copy().withStyle(ChatFormatting.GRAY));
            return 0;
        }
        return ua.zentix.almighty.command.UndoCommands.undo(source, (int) c.get("id").getAsLong(), GmMessages.language(player));
    }

    /**
     * What {@code /gm leave <what>} leaves (WP8): {@code what} a mind's name (its tree and the scope it plays in) or a
     * scope path; null when {@code what} names nothing this player could leave (no grant of theirs reaches it, no live
     * mind, no scope), so the text is a message to the game master instead.
     */
    static java.util.List<String> leaveTargets(GmServer gm, ServerPlayer player, String what) {
        if (what.isEmpty() || what.contains(" ")) return null;
        String path;
        try {
            path = ua.zentix.almighty.policy.Grants.grantee(what);
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            return null;
        }
        java.util.List<String> targets = new java.util.ArrayList<>(java.util.List.of(path));
        String mind = path.startsWith("mind:") && path.indexOf('/') < 0 ? path.substring(5) : null;
        if (mind != null && gm.minds().scoped().get(mind) instanceof String in) targets.add(in);
        boolean known = mind != null && gm.minds().isLive(mind) || gm.scopes().exists(path);
        for (String t : targets) if (!gm.grants().leaving(player.getUUID(), t).isEmpty()) known = true;
        return known ? targets : null;
    }

    /**
     * {@code /gm leave [game or mind]} (WP8, X12): this player's consent ends at once: every grant of theirs that reaches
     * it (all of them without a name) is removed from the file tree, so the gate refuses the next act on them; the leave
     * listeners ({@code Grants.onLeave}: claims on their lines for it, WP4) hear it even when nothing was granted. The
     * game goes on for everyone else. Returns 1 if any grant ended.
     */
    static int leave(GmServer gm, ServerPlayer player, String what, java.util.List<String> targets) {
        java.util.UUID me = player.getUUID();
        String name = Mc.name(player.getGameProfile());
        java.util.Set<String> paths = new java.util.LinkedHashSet<>();
        if (targets == null) paths.addAll(gm.grants().leaving(me, null));
        else for (String t : targets) paths.addAll(gm.grants().leaving(me, t));
        for (String path : paths) {
            com.google.gson.JsonObject p = new com.google.gson.JsonObject();
            p.addProperty("action", "write");
            p.addProperty("path", path);
            p.addProperty("text", "");
            try {
                gm.fileTree().call(new ua.zentix.almighty.bridge.Args(p), ua.zentix.almighty.documents.FileAccess.Who.SERVER).join();
            } catch (ua.zentix.almighty.bridge.RpcException | RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(GmCommand.class).warn("Almighty: {}'s grant {} not removed: {}", name, path, e.toString());
            }
        }
        if (targets != null) for (String t : targets) gm.grants().left(me, name, t);
        com.google.gson.JsonObject d = FeedListeners.where(player);
        if (what != null) d.addProperty("left", what);
        com.google.gson.JsonArray ended = new com.google.gson.JsonArray();
        paths.forEach(ended::add);
        d.add("grants", ended);
        // The person's own control, a line of theirs (C3): player/<p>, type gm_leave.
        gm.streams().append("player/" + name, ua.zentix.almighty.stream.Streams.Source.player(name), GmServer.typed("gm_leave", d));
        String key = what == null ? "almighty.gm.left_all" : paths.isEmpty() ? "almighty.gm.left_none" : "almighty.gm.left";
        player.sendSystemMessage(t(key, player, what == null ? "" : what).copy().withStyle(ChatFormatting.GRAY));
        return paths.isEmpty() ? 0 : 1;
    }

    /**
     * Work held for lost rights (06.12 P1, {@link ua.zentix.almighty.scope.Held}): told once to its person and to the
     * owners and admins online, they with [Adopt] ({@code /gm adopt <scope>}); also a {@code work.held} event on
     * {@code system} for the agents. Server thread.
     */
    public static void held(GmServer gm, ua.zentix.almighty.scope.Held.Item item) {
        String scope = item.scope() == null ? "" : item.scope();
        String who = item.name();
        if (who == null && item.person() != null) {
            com.mojang.authlib.GameProfile p = gm.knownPlayer(null, item.person());
            who = p == null ? item.person().toString() : Mc.name(p);
        }
        // Nobody's request: the agent acting on its own (the scope's root names it).
        if (who == null) who = scope.isEmpty() ? "the game master" : ua.zentix.almighty.scope.ScopePaths.root(scope);
        com.google.gson.JsonObject d = item.json();
        if (item.name() == null) d.addProperty("name", who);
        // Held by the server for a lost right, not by a call: the owning mind hears it (Minds.unasked), once per hold.
        d.addProperty("unasked", true);
        gm.streams().append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("work.held", d));
        for (ServerPlayer p : ua.zentix.almighty.policy.Logins.players(gm.server())) {
            if (p.getUUID().equals(item.person())) {
                p.sendSystemMessage(t("almighty.gm.held_yours", p, scope).copy().withStyle(ChatFormatting.GRAY));
            } else if (ua.zentix.almighty.policy.Nodes.role(p.getUUID()).atLeast(ua.zentix.almighty.policy.Role.ADMIN)) {
                net.minecraft.network.chat.MutableComponent line = t("almighty.gm.held", p, who, scope).copy().withStyle(ChatFormatting.GRAY);
                if (item.scope() != null) {
                    line.append(button(t("almighty.gm.adopt", p), t("almighty.gm.adopt_hint", p), Mc.runCommand("/gm adopt " + item.scope())));
                }
                p.sendSystemMessage(line);
            }
        }
    }

    /**
     * {@code /gm adopt <scope>} (06.12 P1): the work held there acts as this player from now on, each piece only if
     * their own rights cover it (the check it makes where it acts); the scope serves them ({@code /gm stop} is theirs).
     * Ownership moves only by this act of the adopter, typed or clicked, never by a model's call. Returns 1 if any moved.
     */
    static int adopt(GmServer gm, ServerPlayer player, String path) {
        com.google.gson.JsonObject r = gm.adopt(path, player.getUUID(), Mc.name(player.getGameProfile()));
        int adopted = r.getAsJsonArray("adopted").size(), refused = r.getAsJsonArray("refused").size();
        String key = adopted == 0 ? "almighty.gm.adopt_none" : refused == 0 ? "almighty.gm.adopted" : "almighty.gm.adopted_some";
        player.sendSystemMessage(t(key, player, path, adopted, refused).copy().withStyle(ChatFormatting.GRAY));
        return adopted > 0 ? 1 : 0;
    }

    /** {@code /gm mute|unmute}: the GM's lines to everyone stop or start reaching this player (kept with the world). */
    static int mute(GmServer gm, ServerPlayer player, boolean mute) {
        gm.mutes().set(player.getUUID(), mute);
        player.sendSystemMessage(t(mute ? "almighty.gm.muted" : "almighty.gm.unmuted", player, name()).copy().withStyle(ChatFormatting.GRAY));
        return 1;
    }

    /** The sender's own copy of their /gm line, in their language: "You → Almighty: …" / "Вы → Almighty: …", gray so the answers ({@link ua.zentix.almighty.act.Chat#whisper}) stand out. */
    public static Component echo(String text, String lang) {
        return GmMessages.get("almighty.gm.echo", lang, text).copy().withStyle(ChatFormatting.GRAY);
    }
}
