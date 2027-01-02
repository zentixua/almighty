package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.Absent;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Status;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandContent;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.policy.Forgery;
import ua.zentix.almighty.policy.FunctionLines;
import ua.zentix.almighty.policy.Doer;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Identity;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Charges;
import ua.zentix.almighty.policy.Taken;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.rules.Guard;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * Deciding by effect on the server: a call's commands (who they run as, what they take, what they do), a build's
 * kinds, a rule's commands at every fire, a run button's sender. The classifiers read ({@link EffectReader}), the rights
 * table decides ({@link Decide}); this class gathers the call's subject and asks. Where it acts is {@link Places}, how
 * many live mobs it may leave {@link LiveMobs}.
 */
public final class EffectDecisions {
    private final GmServer gm;
    private final MinecraftServer server;

    private final Places places;
    private final LiveMobs liveMobs;

    public EffectDecisions(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
        this.places = new Places(gm, server);
        this.liveMobs = new LiveMobs(gm, server);
    }

    public Places places() {
        return places;
    }

    public LiveMobs liveMobs() {
        return liveMobs;
    }

    /**
     * Refuses what a call of {@code sender}'s own ({@link #ownCall}) could not run in {@code lines} on whoever is at {@code body}: a button's commands act on the
     * clicker and are never more than its sender may do. Asked of the very path that call would take, with the rights it would have now. Where the
     * clicker may do more ({@code below}) that is all of it ({@link #admit}), the sender's quotas too, and its answer what the click then
     * takes from them; else (null) the clicker's call is bound by the rest as the sender's would be. Server thread.
     */
    public Charges.Bill asSender(Caller sender, CommandSourceStack body, String method, JsonObject params, List<String> lines, boolean below) throws RpcException {
        Caller own = ownCall(sender);
        Gate.Rights r = gm.gate().rights(own, new JsonObject());
        if (!below) {
            decide(own, r, method, params, lines, Ask.CLICKED, body);
            return null;
        }
        var in = admit(new Args(params, own), r, method, lines, Ask.CLICKED, body, d -> {
            // What nobody can read for the sender does not run for whoever clicks with more rights than theirs.
            if (!d.lines().stream().allMatch(CommandWalk::complete)) throw new RpcException(403, "policy", "Not allowed: a line of it is no command the server can read");
        });
        return new Charges.Bill(own.name(), own.requester(), in.decided().takes());
    }

    /** A call of {@code sender}'s own: for everybody it would be for, under every limit it came through. */
    public Caller ownCall(Caller sender) {
        return sender.withActs(gm.lines().actors(sender), sender.requester());
    }

    /**
     * Whether whose call a click of {@code clicker} is may do more than a call of {@code sender}'s own: the person through the sender's agent and mind; of a
     * bot's press, its driver. Throws when a mind of theirs is closed.
     */
    public boolean below(Caller sender, ServerPlayer clicker) throws RpcException {
        Role theirs = gm.gate().rights(ownCall(sender), new JsonObject()).effective();
        if (gm.bots().of(clicker) instanceof ua.zentix.almighty.bot.Bot bot && bot.caller() instanceof Caller driver && driver.agent() != null) {
            return theirs.compareTo(gm.gate().rights(ownCall(driver), new JsonObject()).effective()) < 0;
        }
        var click = gm.gate().subject(new Doer(sender.name(), clicker.getUUID(), sender.mind(), Set.of()));
        return click != null && theirs.compareTo(click.role()) < 0;
    }

    /** Why one of {@code lines} fakes the server's words or the GM as a speaker ({@link Forgery}), or null. */
    private String forged(List<ParseResults<CommandSourceStack>> lines) {
        for (var line : lines) {
            String why = Forgery.refusal(line);
            if (why != null) return why;
        }
        return null;
    }

    /** A player's own op level now: theirs while they are away too, once their rights can be read ({@link Nodes#known}). */
    private int op(UUID id) {
        ServerPlayer p = Logins.player(server, id);
        if (p != null) return Mc.opLevel(server, p.getGameProfile());
        return Nodes.known(id) ? Mc.opLevels(server).getOrDefault(id, 0) : 0;
    }

    /**
     * Whom {@code commands} run as: the player who asked, or, while they are away, them without their entity
     * (#693, {@link Absent#acting}); nobody ({@code id} null): the GM. The level is
     * decided later ({@link CommandRunner.As#at}). Before anything is decided or run.
     */
    public CommandRunner.As who(UUID id, String name, List<String> commands) throws RpcException {
        ServerPlayer p = id == null ? null : Logins.player(server, id);
        return new CommandRunner.As(0, p, id == null || p != null ? null
                : gm.absent().acting(id, name, commands));
    }

    /**
     * As {@link #who(UUID, String, List)} for a mind kept from {@code dropped}: that it may not do this is said first, whether the person
     * is there or not. Read from {@code place}, for a person away who cannot act has no place of theirs.
     */
    private CommandRunner.As who(Set<String> dropped, UUID id, String name, List<String> commands, CommandSourceStack place) throws RpcException {
        try {
            return who(id, name, commands);
        } catch (RpcException away) {
            if (!dropped.isEmpty()) undropped(dropped, gm.effects().read(place, commands, id));
            throw away;
        }
    }

    /** Who acts through {@code agent}'s {@code mind}: {@code role} the requester's under the ceiling, or the agent's floor ({@code requester} null). */
    private static RightsTable.Subject subject(Role role, UUID requester, String agent, Role ceiling, int op, String mind) {
        return new RightsTable.Subject(role, requester, requester == null || Identity.verified(requester), agent, ceiling, op, Set.of(), List.of(), mind);
    }

    /**
     * The allowance {@code s} has in {@code profile} for what {@code list} does (from the rights table; the kinds
     * nothing in the call has are not asked), with the level its commands need.
     */
    public Decide.Allowance allowance(Profiles.Profile profile, RightsTable.Subject s, List<Effect> list, int needed) {
        Set<String> asked = new LinkedHashSet<>();
        for (Effect e : list) {
            asked.addAll(e.kinds());
            asked.addAll(e.content().keySet());
        }
        return Effects.allowance(gm.rights().table(profile), profile, s, asked, needed, gm.rights().now());
    }

    /**
     * Refuses what holds a kind the mind's opener took from it ({@code dropped}), before anything else is asked: no role, grant,
     * consent or yes gives it back, the owner's own request through that mind neither.
     */
    public static void undropped(Set<String> dropped, Collection<Effect> effects) throws RpcException {
        if (dropped.isEmpty()) return;
        for (Effect e : effects) {
            // The game refuses it itself, with its own words.
            if (!e.parsed()) continue;
            for (String k : e.kinds()) if (k != null && dropped.contains(k)) throw new RpcException(403, "policy", "Not allowed: " + e.command() + ": " + droppedWords(k));
            if (dropped.stream().noneMatch(Kinds.DROPPABLE::contains)) continue;
            for (String c : UNREAD) if (e.content().containsKey(c)) throw new RpcException(403, "policy", "Not allowed: " + e.command() + ": what it brings is not read before it runs, and this mind is kept from a kind of effect. " + Gate.DROPPED);
        }
    }

    /** Why a dropped kind is refused, in words. */
    public static String droppedWords(String kind) {
        return "this mind is kept from " + kind + " (" + Effect.words(kind) + "). " + Gate.DROPPED;
    }

    /** Content whose effects no parse tells: a structure laid down, what holds commands or mobs of its own, data that cannot be read. */
    private static final List<String> UNREAD = List.of(ContentLimits.PLACE, ContentLimits.UNCHECKED, ContentLimits.NEVER_BUILT, ContentLimits.BLOCKS_DATA,
            ContentLimits.NEVER_SUMMONED, ContentLimits.SPAWN_EGG, ContentLimits.CLICKS);

    /** A rule's command decided by effect: who it runs as, what it takes, what it does. */
    public record RuleDecision(CommandRunner.As as, Taken takes, List<Effect> effects) {}

    /**
     * A rule's (filled) command decided by effect as its creator below the owner, at add time and at each fire: the
     * creator's own source (the agent at its floor unasked), the allowance by kind in the world's profile (with the
     * owner's kind grants), the role's level under the ceiling, content limits; what undo cannot restore and the owner's {@code
     * confirm_first} kinds are refused (nobody is there to ask when a rule fires). A refusal for rights (allowance,
     * level, reset) carries {@link Guard#TURNS_OFF}: a command without fields then turns the
     * rule off at that fire, as when its creator loses {@code almighty.rules}. Server thread.
     */
    public RuleDecision decideRule(Declarative.Creator c, Role role,
                            ServerLevel level, Vec3 pos, String command,
                            CommandRunner.As who) throws RpcException {
        return decideRule(c, role, CommandRunner.sourceFor(server, level, pos, who.at(0)), command, who.at(0), false);
    }

    /**
     * The level at which a rule of {@code c} asks the world ({@code rules/Asks}), refused as a command of theirs is when they may not:
     * {@code others}, that it may tell of another player, is read from its text, and what it finds is not looked at here.
     */
    public int decideQuestion(Declarative.Creator c, Role role, CommandSourceStack asker, boolean others) throws RpcException {
        return decideRule(c, role, Mc.withLevel(asker, 0), "execute if dimension minecraft:overworld", new CommandRunner.As(0, null), others).as().level();
    }

    private RuleDecision decideRule(Declarative.Creator c, Role role, CommandSourceStack probe, String command, CommandRunner.As who, boolean others) throws RpcException {
        var lines = gm.effects().parse(probe, List.of(command));
        // The filled command, not only the template: plain-name fills could still complete a forged prefix.
        String forged = forged(lines);
        if (forged != null) throw new RpcException(403, "policy", forged);
        var read = new ArrayList<>(gm.effects().read(lines, c.player()));
        undropped(gm.gate().dropped(c.mind()), read);
        // A rule's change never records players, so what it does to another player undo cannot bring back.
        read.replaceAll(e -> e.target() == EffectTable.Target.OTHERS && e.kind() != null
                && e.kind().startsWith("others.") && !e.kind().equals("others.observe") ? e.withUndoable("none") : e);
        if (others) read.replaceAll(e -> e.with("others.observe"));
        // What it does to people who granted it to the rule's mind or scope is decided as their own act (after the line above:
        // a consented act on someone keeps undoable none, since the rule's change does not record them).
        var rights = gm.gate().rights(c.doer());
        Role ceiling = rights == null ? Role.GUEST : rights.ceiling();
        var list = new ArrayList<>(consented(acting(c.mind(), c.scope()), read, role, c.player(), ceiling,
                c.agent(), c.mind()));
        undropped(gm.gate().dropped(c.mind()), list);
        // A rule's fill runs in one go each fire, as a command call's: the same volume bound, from the parse.
        CommandVolume.check(CommandVolume.of(list));
        // The owner's [safety] confirm_first: nobody is there to confirm when a rule fires.
        String listed = Effects.listed(gm.gate().asks().confirmFirst(), list);
        if (listed != null) {
            throw new RpcException(403, "policy", "Not in a rule: \"" + command + "\" is something the owner wants confirmed each time (confirm_first: " + listed + ")");
        }
        int op = c.player() == null ? 0 : op(c.player());
        var profile = gm.profile();
        var subject = subject(role, c.player(), c.agent(), ceiling, op, c.mind());
        var allowance = places.kinds(profile, allowance(profile, subject, list, gm.effects().levelNeeded(lines)), subject, list, lines, probe);
        var d = Decide.decide(list, allowance);
        if (d.outcome() != Decide.Outcome.RUN) {
            boolean reset = d.outcome() == Decide.Outcome.ASK_OWNER;
            RpcException e = new RpcException(403, "policy", reset
                    ? "Not in a rule: \"" + command + "\" is " + d.reason() + " each time"
                    : "Not allowed: " + d.reason() + " (\"" + command + "\")");
            e.detail("layer", d.layer());
            if (!d.missing().isEmpty()) e.detail("kinds", array(d.missing()));
            if (reset || !d.layer().equals(Decide.CONTENT)) {
                e.detail(Guard.TURNS_OFF, new JsonPrimitive(true));
            }
            throw e;
        }
        return new RuleDecision(who.at(d.level()), Taken.of(list), list);
    }

    /**
     * A new rule's command templates decided by effect as its creator at add time, where the creator stands (or at
     * the world spawn): a template without {@code {fields}} is the command that will run, so a kind the creator lacks is
     * refused now; one with fields is decided at each fire, once filled. Only below the owner. Server thread.
     */
    public void decideRuleTemplates(Declarative.Creator c, List<String> templates) throws RpcException {
        Role role = c.agent() == null ? Role.OWNER : gm.gate().role(c.doer());
        if (role == Role.OWNER) {
            for (String t : templates) {
                if (!Declarative.hasFields(t)) {
                    Vec3 spawn = Vec3.atBottomCenterOf(Mc.spawnPos(server.overworld()));
                    CommandRunner.As as = who(gm.gate().dropped(c.mind()), c.player(), c.name(), List.of(t), CommandRunner.sourceFor(server, server.overworld(), spawn, CommandRunner.As.GM));
                    ownersLineOfRule(c, server.overworld(), spawn, t, as.at(4));
                }
            }
            return;
        }
        ServerPlayer player = c.player() == null ? null : Logins.player(server, c.player());
        ServerLevel level = player == null ? server.overworld() : (ServerLevel) player.level();
        Vec3 pos = player == null ? Vec3.atBottomCenterOf(Mc.spawnPos(level)) : player.position();
        CommandSourceStack at = CommandRunner.sourceFor(server, level, pos,
                new CommandRunner.As(0, player));
        for (String t : templates) {
            // The same forgery guard a command call gets below owner, on the template's parse (one with fields that do
            // not parse yet is read again filled, each time it runs).
            if (Declarative.hasFields(t)) {
                String forged = forged(gm.effects().parse(at, List.of(t)));
                if (forged != null) throw new RpcException(403, "policy", forged);
                continue;
            }
            decideRule(c, role, level, pos, t, who(c.player(), c.name(), List.of(t)));
        }
    }

    /**
     * A call's commands decided by effect: who they run as, each line as it was read ({@code lines}, {@code read}: before
     * anyone's consent), what they take from the quotas, and the decision.
     */
    public record ByEffect(CommandRunner.As as, CommandSourceStack source, List<ParseResults<CommandSourceStack>> lines,
                           List<Effect> read, Taken takes,
                           List<Effect> effects,
                           Decide.Decision decision,
                           String requesterName) {}

    /** Kinds that act only on a person's own request, never on the agent's initiative. */
    public static final Set<String> OWNERS_LINE = Set.of("world.rules", "server.admin", "code");

    /**
     * The owner's kinds (game rules, server administration, code) act on a person's line, never on the agent's own
     * initiative (the same rule {@code ConfigFiles.owner} keeps for the owner's files): an agent
     * unasked at an owner floor the preset gave it is refused them, since what it read could be anyone's words. A
     * request ({@code for} a person's ticket, a rule its creator asked for), the console, and an agent whose floor the
     * owner set to owner in the policy (their own word that the app speaks for them) keep them.
     */
    private void ownersLine(boolean asked, String agent, Role role,
                            List<Effect> list) throws RpcException {
        if (asked || agent == null || role != Role.OWNER
                || gm.policies().current().floorSet(agent)) return;
        for (var e : list) {
            String k = OWNERS_LINE.contains(e.kind()) ? e.kind()
                    : e.also() == null ? null : e.also().stream().filter(OWNERS_LINE::contains).findFirst().orElse(null);
            if (k != null) {
                throw new RpcException(403, "policy", e.command() + " is " + k + ", which acts only on the owner's own request,"
                        + " never on the agent's initiative: the owner asks (/gm, or the call's for with their ticket), or sets"
                        + " floor = \"owner\" under [agents." + agent + "] in policy.toml to make this app speak for them");
            }
        }
    }

    /**
     * A person asked for this call: a ticket, and every voice riding with it carries one too (a mixed mind turn whose
     * other part is nobody's words, a rule's note or an unknown author, is not the owner's request; the same test as the
     * owner's own ask below).
     */
    public static boolean asked(Gate.Rights r) {
        return r.ticket() != null && r.with().stream().allMatch(w -> w.ticket() != null);
    }

    /**
     * An agent at the owner's level on its own initiative: no person's request ({@link #asked}) and a floor the preset
     * gave, not the owner's own {@code floor = "owner"}. Such a call meets the owner's line: the owner's kinds by effect,
     * and code (a script runs as below the owner, a rule gets no script).
     */
    public boolean unaskedOwner(Gate.Rights r) {
        return r.agent() != null && r.owner() && !asked(r) && !gm.policies().current().floorSet(r.agent());
    }

    /** The owner's line for code: {@code what} (a rule with a script) is refused to an unasked agent at the owner's level. */
    public static RpcException codeRefused(String what, String agent) {
        return new RpcException(403, "policy", what + " is code, which acts only on the owner's own request, never on the"
                + " agent's initiative: the owner asks (/gm, or the call's for with their ticket), or sets floor = \"owner\""
                + " under [agents." + agent + "] in policy.toml to make this app speak for them");
    }

    /**
     * The owner's line for a rule at the owner's level (decided by effect only below it, {@link #decideRule}): a rule the
     * agent made unasked runs the owner's kinds as its own initiative, so they are refused at add time and at each fire.
     * Server thread.
     */
    public void ownersLineOfRule(Declarative.Creator c, ServerLevel level,
                                 Vec3 pos, String command, CommandRunner.As as) throws RpcException {
        // As it will run (as): whom it meets depends on who runs it and where they stand.
        Set<String> dropped = gm.gate().dropped(c.mind());
        if (!dropped.isEmpty()) undropped(dropped, gm.effects().read(CommandRunner.sourceFor(server, level, pos, as), List.of(command), c.player()));
        if (c.player() != null || c.agent() == null || gm.policies().current().floorSet(c.agent())) return;
        var source = CommandRunner.sourceFor(server, level, pos, CommandRunner.As.GM);
        ownersLine(false, c.agent(), Role.OWNER, gm.effects().read(source, List.of(command), null));
    }

    /** The server tick of the last decision by effect (GameTest: decided and run in the same task). */
    private volatile int decidedAt = -1;

    public int decidedAt() {
        return decidedAt;
    }

    /**
     * {@code commands} decided by effect on the server thread, in the task that then runs
     * them (selectors are resolved once; nothing changes between the check and the run). Content limits, the allowance
     * by kind in the world's profile, the command level (the role's {@code max_level}, never below the player's own op
     * level, under the ceiling; an unclassified mod command only at the player's own level), then what undo cannot
     * restore on others or the world asks an owner first (principle 5); everything else runs at once as the requester's own source, or the agent at its floor unasked.
     * Refused: 403 {@code policy} with the deciding layer and the missing kinds.
     */
    public ByEffect decide(Caller caller, Gate.Rights r, String method, JsonObject params,
                           List<String> commands, Ask ask) throws RpcException {
        return decide(caller, r, method, params, commands, ask, null);
    }

    /** What a decision does where only somebody's yes would let a command through. */
    public enum Ask {
        /** They are asked, and the call waits. */
        NOW,
        /** It is refused: nobody can be asked any more. */
        LATE,
        /** As {@link #LATE}, for a line of a call that was decided as a whole: what all its lines take and do was charged and recorded before the first. */
        REST,
        /** Nothing: it is asked for the sender of a button, and the call itself, the clicker's, asks. */
        CLICKED
    }

    /** A call's commands let through: what was decided, and the shape of each line. */
    public record Admitted(ByEffect decided, List<ua.zentix.almighty.policy.CommandZones.Shape> shapes) {}

    /** What a call does between its decision and the holds on its boxes. */
    @FunctionalInterface
    public interface Ready {
        void decided(ByEffect d) throws RpcException;
    }

    /**
     * All that a call's commands meet before they run, in the one place for a command call, each line of a function and the sender of a button
     * ({@link #asSender}), so none of them lacks a check: what they do ({@link #decide}), the places they touch (zones, claims), the
     * boxes others hold, the quotas they take from. For the sender ({@code ask} {@link Ask#CLICKED}) no box is held and nothing taken: the
     * click's own call takes it from the sender's quotas ({@link Caller#bill}). Server thread.
     */
    public Admitted admit(Args a, Gate.Rights r, String method, List<String> lines, Ask ask, CommandSourceStack body, Ready ready) throws RpcException {
        ByEffect d = decide(a.caller(), r, method, a.raw(), lines, ask, body);
        places.call(a, d);
        ready.decided(d);
        var shapes = gm.consistency().commands(a.caller(), a.raw(), lines, d.lines(), r.owner(), ask != Ask.CLICKED);
        // The click's own call takes it, once it is let through.
        if (ask == Ask.CLICKED) gm.charges().affords(a.caller().name(), a.caller().requester(), d.takes());
        else {
            if (ask != Ask.REST) {
                gm.charges().charge(a.caller(), d.takes());
                record(d);
            }
        }
        return new Admitted(d, shapes);
    }

    /** As {@link #decide(Caller, Gate.Rights, String, JsonObject, List, Ask)}; {@code body}: whom the commands run as in place of the requester (null: them). */
    private ByEffect decide(Caller caller, Gate.Rights r, String method, JsonObject params,
                            List<String> commands, Ask ask, CommandSourceStack body) throws RpcException {
        Role role = r.effective();
        UUID requester = r.ticket() == null ? null : r.ticket().player();
        // The one call an owner or admin allowed ([Allow] on an ask) is decided with the decider's role and level,
        // but it is the asker's request: their effects, their own source.
        Confirmations.Pending approved = Confirmations.running();
        int deciderOp = -1;
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.decider != null
                && r.ticket() != null && approved.decider.equals(r.ticket().player())) {
            // Never as the decider's own entity: an approved call with no asker runs nowhere.
            if (approved.requester == null) throw RpcException.conflict("Not run: an approved call without the player who asked");
            requester = approved.requester;
            deciderOp = op(approved.decider);
        }
        String requesterName = deciderOp >= 0 ? approved.requesterName : r.ticket() == null ? null : r.ticket().name();
        CommandRunner.As probe = body != null ? new CommandRunner.As(0, null)
                : who(r.dropped(), requester, requesterName, commands, CommandRunner.sourceFor(server, new Args(params, caller), CommandRunner.As.GM));
        CommandSourceStack source = body != null ? body : CommandRunner.sourceFor(server,
                new Args(params, caller), probe);
        // Plan 4.8: below owner no command fakes the server's prefix or the GM as a speaker (tellraw, title, signs,
        // books, data, say under the marker's name): a forged "[Almighty] … [Allow]" would run as the admin who clicks
        // it. Read on each command's parse, before anyone is asked.
        var lines = gm.effects().parse(source, commands);
        if (role != Role.OWNER && forged(lines) instanceof String forged) throw new RpcException(403, "policy", forged);
        var read = gm.effects().read(lines, requester);
        undropped(r.dropped(), read);
        // What it does to people who granted it to this caller is decided as their own act (their self kind).
        var list = consented(acting(caller.mind(), gm.scopes().here()), read, role, requester, r.ceiling(), r.agent(), r.mind());
        undropped(r.dropped(), list);
        // A click is somebody's asking.
        ownersLine(asked(r) || ask == Ask.CLICKED, r.agent(), role, list);
        // One call's fill/clone volume from the parse, every fork counted (the owner's too: the bound is the tick's).
        CommandVolume.check(CommandVolume.of(list));
        int op = deciderOp >= 0 ? deciderOp : requester == null ? 0 : op(requester);
        var profile = gm.profile();
        var levels = gm.effects().levelsNeeded(lines);
        int levelNeeded = levels.stream().reduce(0, Math::max);
        var subject = subject(role, requester, r.agent(), r.ceiling(), op, r.mind());
        var allowance = places.kinds(profile, allowance(profile, subject, list, levelNeeded), subject, list, lines, source);
        var d = Decide.decide(list, allowance, levels);
        decidedAt = server.getTickCount();
        switch (d.outcome()) {
            case REFUSE -> throw refusal(caller, r, method, params, d, list, profile, allowance.levelNeeded(), ask == Ask.NOW && deciderOp < 0);
            case ASK_OWNER -> {
                // The owner asking is the permission: a request whose player is an owner runs, whatever the agent's
                // ceiling caps its role to (the allowance was decided with the capped role). So does an owner's [Allow]
                // from the inbox, whose run carries the deciding owner's ticket. Otherwise only an owner's yes to this very
                // call passes (a requester's or an admin's answer to another question does not).
                Confirmations.Pending running = Confirmations.running();
                boolean ownersOwn = r.ticket() != null && Nodes.role(r.ticket().player()) == Role.OWNER
                        && r.with().stream().allMatch(w -> w.ticket() != null && Nodes.role(w.ticket().player()) == Role.OWNER);
                boolean ownersYes = running != null && method.equals(running.method) && running.kind == Confirmations.Kind.REQUESTER
                        && running.confirmer != null && Nodes.role(running.confirmer) == Role.OWNER;
                if (!ownersOwn && !ownersYes && ask != Ask.CLICKED) {
                    if (ask != Ask.NOW) throw RpcException.conflict("Not run: " + d.reason() + ", and that is asked only before a call's first line; send it as a call of its own");
                    askOwner(caller, r, method, params, d, list);
                }
            }
            case RUN -> {}
        }
        if (ask != Ask.CLICKED) confirmFirst(caller, r, method, params, list, ask == Ask.NOW);
        Taken takes = Taken.NONE;
        if (role != Role.OWNER) {
            // Every command runs at the decided level: one it does not reach refused the call above.
            takes = Taken.of(list);
            if (list.stream().mapToLong(Effect::liveSummons).sum() > 0) liveMobs.check(requester, caller.name(), list, source);
        }
        return new ByEffect(probe.at(d.level()), source, lines, read, takes, list, d, requesterName);
    }

    /**
     * What a refused call answers with: the deciding layer, the missing kinds and who could allow them, or the question put
     * to whoever can where it {@code asks} (an admin for the owner's {@code ask_admin} kinds, thrown; else the owner's line).
     */
    private RpcException refusal(Caller caller, Gate.Rights r, String method, JsonObject params, Decide.Decision d, List<Effect> list,
                                 Profiles.Profile profile, int levelNeeded, boolean asks) throws RpcException {
        boolean allowance = d.layer().equals(Decide.ALLOWANCE), level = d.layer().equals(Decide.LEVEL);
        // [safety] ask_admin: a listed kind beyond the requester's rights or level waits for an admin, who
        // decides with their own rights for that one call.
        if (asks && r.ticket() != null && Confirmations.running() == null && (allowance || level)
                && Effects.listed(gm.gate().asks().askAdmin(), list) != null) {
            gm.gate().asks().askAdmins(caller, method, params, r, Node.APPROVE, list);
        }
        RpcException e = kindRefusal(d, r, "Not allowed");
        if (!d.missing().isEmpty()) {
            grantors(e, list, d.missing(), caller.mind());
            // The owner's one line for these kinds; [Members, tonight/always] give them to the asker's role
            // only where a role up to a builder holds every one of them here, and never the kinds no click gives.
            // The bound is the world's profile (Roles.grantEffects), not live grants: a grant left from an
            // earlier profile never makes a kind grantable again.
            if (asks && allowance) {
                boolean grantable = d.missing().stream().allMatch(k -> !Roles.NEVER_GRANTED.contains(k) && profileHeldUpToBuilder(profile, k));
                gm.gate().asks().ownerAsk(caller, method, params, r, lowestHolding(d.missing()), "effect:" + String.join(",", d.missing()),
                        words(d.missing()), grantable ? List.copyOf(d.missing()) : null, list, e);
            }
        }
        if (level) {
            e.detail("needs_level", new JsonPrimitive(levelNeeded));
            // Who could allow it: the lowest role whose level reaches it here.
            gm.gate().asks().notYours(e, r, "commands at permission level " + levelNeeded, lowestLevel(profile, levelNeeded));
        }
        return e;
    }

    /**
     * The scope paths a caller acts in, for grants: the scope its call runs in ({@code here}), and for a mind its own
     * tree and the scope it was opened in (a game's mind acts for that game).
     */
    private List<String> acting(String mind, String here) {
        return Grants.acting(mind, here, gm.minds()::scope);
    }

    /**
     * Consent as rights: each effect that acts on other players, every one of whom granted its self kind to
     * this caller ({@code policy/Grants}: a live grant whose grantee the caller acts in, to the mind it was written for,
     * the person standing in its zone) and may do that kind to themselves (their own allowance, under this agent's
     * ceiling), is decided as that self kind on the caller's own allowance ({@code role} for {@code requester}): what
     * the person consented to, never beyond the person's rights nor the caller's. Never past an explicit refusal of the
     * original kind for the caller (an agent's or a zone's deny: the owner's word stands above a player's consent), never
     * for an entry the effect tables mark {@code consent: false} (kill, damage), and only for an effect classified as its
     * entry's plain {@code others} kind: one the reader raised for what undo cannot bring back (a deadly move, a burial,
     * a harmful effect, a shrinking border) keeps its kind. Server thread.
     */
    List<Effect> consented(List<String> acting, List<Effect> list, Role role, UUID requester, Role ceiling, String agent, String mind) {
        var grants = gm.grants();
        if (grants == null || agent == null || acting.isEmpty() || role == Role.OWNER) return list;
        boolean others = false;
        for (var e : list) if (e.target() == EffectTable.Target.OTHERS) others = true;
        if (!others || !grants.anyFor(acting)) return list;
        var zones = gm.policies().current().zones();
        var table = gm.rights().table(gm.profile());
        long now = gm.rights().now();
        var subject = subject(role, requester, agent, ceiling, 0, mind);
        List<Effect> out = new ArrayList<>(list.size());
        for (var e : list) {
            String self = selfKind(e);
            boolean all = self != null && !e.others().isEmpty();
            for (UUID p : self == null ? Set.<UUID>of() : e.others().keySet()) {
                ServerPlayer player = Logins.player(server, p);
                // A named mob counts as someone's but grants nothing; an offline person stands in no zone.
                if (player == null) {
                    all = false;
                    break;
                }
                String dim = Dims.id((ServerLevel) player.level());
                int[] at = {player.getBlockX(), player.getBlockY(), player.getBlockZ()};
                if (!grants.consents(p, self, acting, new Grants.At(dim, at[0], at[1], at[2]), zones::get,
                        gm.minds()::openedAt)
                        || !holdsOwn(player, self, ceiling, agent)
                        || table.deniedBy(subject, e.kind(), new RightsTable.Place(dim, at, at), now) != null) {
                    all = false;
                    break;
                }
            }
            out.add(all ? e.withConsent(self) : e);
        }
        return out;
    }

    /**
     * The self kind a person could consent to for {@code e} (its table entry's {@code self} kind, unless the entry says
     * {@code consent: false}), or null when none could.
     */
    private String selfKind(Effect e) {
        if (e.target() != EffectTable.Target.OTHERS || !e.parsed() || e.unknownTargets() || e.matched() == null) return null;
        var match = gm.effects().table().lookup(e.path());
        if (match == null || !match.entry().consent()
                || !e.kind().equals(match.entry().kind(EffectTable.Target.OTHERS))) return null;
        String self = match.entry().kind(EffectTable.Target.SELF);
        return self != null && Grants.KINDS.contains(self) ? self : null;
    }

    /** Whether {@code player} may do {@code kind} to themselves through {@code agent}: their own allowance under its ceiling. */
    private boolean holdsOwn(ServerPlayer player, String kind, Role ceiling, String agent) {
        Role role = Role.min(Nodes.role(player.getUUID()), ceiling);
        if (role == Role.OWNER) return true;
        var profile = gm.profile();
        var a = Effects.allowance(gm.rights().table(profile), profile, subject(role, player.getUUID(), agent, ceiling,
                Mc.opLevel(server, player.getGameProfile()), null), Set.of(kind), 0, gm.rights().now());
        return a.owner() || a.kinds().contains(kind);
    }

    /**
     * A refusal of an act on other players who could allow it themselves (its self kind is one a person grants)
     * names them: {@code grant_from} and the plain line say a grant of theirs to this mind would allow it.
     */
    private void grantors(RpcException e, List<Effect> list, Set<String> missing, String mind) {
        Set<String> names = new LinkedHashSet<>();
        for (var x : list) {
            if (!missing.contains(x.kind()) || selfKind(x) == null) continue;
            for (var o : x.others().entrySet()) if (Logins.player(server, o.getKey()) != null) names.add(o.getValue());
        }
        if (names.isEmpty()) return;
        e.detail("grant_from", array(names));
        List<String> who = new ArrayList<>(names);
        if (e.details() != null && e.details().get("who_can_allow") instanceof JsonArray w) for (var o : w) if (!who.contains(o.getAsString())) who.add(o.getAsString());
        e.detail("who_can_allow", array(who));
        String plain = e.details() != null && e.details().get("plain") instanceof JsonPrimitive p ? p.getAsString() + " " : "";
        e.detail("plain", plain + String.join(", ", names) + " can allow it for themselves: their own grant to "
                + (mind != null ? "mind " + mind : "this game master") + " (a button whose call writes " + Grants.DIR + "<name>.json).");
    }

    /** What recent calls' commands were decided on, by change: their receipts' facts and the memory's privacy label. */
    private final DecidedCalls decided = new DecidedCalls();

    public DecidedCalls decided() {
        return decided;
    }

    /**
     * Keep what {@code d}'s commands were decided on for the receipt and the memory, under the running call's change:
     * called once nothing more can stop them (zones, holds, volume), just before they run.
     */
    public void record(ByEffect d) {
        Journal.Change change = Journal.current();
        if (change != null) decided.record(change.id, d.effects(), d.requesterName());
    }

    /**
     * A build below the owner decided by kind as a command's block writes are (one mechanism, the allowance by
     * kind and its zones): {@code blocks} over the plan's box in the world's profile, the owner's kind grants, agent
     * rows and a permission plugin's {@code almighty.kind.blocks}; a plan placing an explosive block
     * ({@code #almighty:explosive}) also {@code world.explosive}, charged to the owner's {@code explosives} limit by the
     * caller. Refused: 403 {@code policy} with the layer, the missing kinds and who could allow it. Server thread.
     */
    public void decideBuild(Gate.Rights r, JsonObject params, ServerLevel level, Effect effect) throws RpcException {
        undropped(r.dropped(), List.of(effect));
        Role role = r.effective();
        if (role == Role.OWNER) return;
        UUID requester = r.ticket() == null ? null : r.ticket().player();
        ServerPlayer player = requester == null ? null : Logins.player(server, requester);
        int op = requester == null ? 0 : op(requester);
        int[] lo = effect.places().get(0);
        var list = List.of(effect);
        var profile = gm.profile();
        var subject = subject(role, requester, r.agent(), r.ceiling(), op, r.mind());
        var source = CommandRunner.sourceFor(server, level, Vec3.atCenterOf(new BlockPos(lo[0], lo[1], lo[2])), new CommandRunner.As(0, player));
        var allowance = places.kinds(profile, allowance(profile, subject, list, 0), subject, list, List.of(), source);
        // A build the gate let through for a zone that grants it (agent_may, a plugin's almighty:zone) is that grant:
        // only the zones' denies by kind (thrown above) still hold.
        if (params.has(Gate.ZONE_ONLY) || params.has(Gate.ZONE_GRANT)) return;
        var d = Decide.decide(list, allowance);
        if (d.outcome() != Decide.Outcome.REFUSE) return;
        throw kindRefusal(d, r, "Not built");
    }

    /**
     * Kinds something defines (a GM datapack's classified kinds), decided with these rights as a command call's are:
     * content kinds unless a row lifts them, effect kinds by the allowance in the world's profile (the owner's grants,
     * agent rows, a permission plugin). The owner passes. Server thread.
     */
    public void decideKinds(Gate.Rights r, Set<String> kinds, String verb) throws RpcException {
        Role role = r.effective();
        if (role == Role.OWNER || kinds.isEmpty()) return;
        var lifted = gm.gate().contentLifted(r);
        for (String k : kinds) {
            if (RightsTable.CONTENT.contains(k) && !lifted.test(k)) {
                throw ContentLimits.refusal(k, verb + ": it holds " + k + ", which no right of " + role.id() + " here lifts");
            }
        }
        // What undo cannot restore (or explodes without bound) is the owner's first, as a command's would be.
        if (kinds.contains(Effect.UNRESTORABLE)) {
            String named = kinds.stream().filter(k -> k.startsWith("others.") || k.startsWith("world.")).findFirst().orElse("world.rules");
            String why = gm.gate().unrestorableRefusal(r, named);
            if (why != null) throw new RpcException(403, "policy", verb + ": a function in it does what " + why);
        }
        List<String> effectKinds = new ArrayList<>();
        for (String k : kinds) if (Profiles.KINDS.contains(k)) effectKinds.add(k);
        if (effectKinds.isEmpty()) return;
        UUID requester = r.ticket() == null ? null : r.ticket().player();
        int op = requester == null ? 0 : op(requester);
        var effect = new Effect(verb, true, List.of("datapack"), "datapack", effectKinds.getFirst(),
                Set.copyOf(effectKinds.subList(1, effectKinds.size())), EffectTable.Target.NONE,
                Map.of(), false, "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE,
                0, 1, null, 0, 0, "journal");
        var profile = gm.profile();
        var d = Decide.decide(List.of(effect), allowance(profile, subject(role, requester, r.agent(), r.ceiling(), op, r.mind()), List.of(effect), 0));
        if (d.outcome() == Decide.Outcome.REFUSE) throw kindRefusal(d, r, verb);
    }

    /** A refusal by kind: the layer, the missing kinds in plain words and who could allow them. */
    private RpcException kindRefusal(Decide.Decision d, Gate.Rights r, String verb) {
        RpcException e = new RpcException(403, "policy", verb + ": " + d.reason()).detail("layer", d.layer());
        if (d.missing().isEmpty()) return e;
        e.detail("kinds", array(d.missing()));
        gm.gate().asks().notYours(e, r, words(d.missing()), lowestHolding(d.missing()));
        return e;
    }

    private static JsonArray array(Collection<String> of) {
        JsonArray out = new JsonArray();
        of.forEach(out::add);
        return out;
    }

    private static String words(Set<String> kinds) {
        return kinds.stream().map(Effect::words).collect(Collectors.joining(", "));
    }

    /** The lowest role that holds every one of {@code kinds} here. */
    private Role lowestHolding(Set<String> kinds) {
        return kinds.stream().map(gm.gate()::lowestHolding).max(Comparator.naturalOrder()).orElse(Role.GUEST);
    }

    /** Whether the world's profile gives {@code kind} to the player's role (any thread: the last profile read). */
    public boolean profileHolds(UUID id, String kind) {
        Role role = Nodes.role(id);
        if (role == Role.OWNER) return true;
        var held = gm.profiles().active().kinds(role.id());
        return held.contains(kind) || held.contains("*");
    }

    /** The lowest role whose {@code max_level} in {@code profile} reaches {@code level}; the owner when none does. */
    private static Role lowestLevel(Profiles.Profile profile, int level) {
        for (Role r : Role.values()) {
            if (r == Role.OWNER) break;
            var k = profile.roles().get(r.id());
            if (k != null && k.maxLevel() >= level) return r;
        }
        return Role.OWNER;
    }

    /** Whether a role up to a builder holds {@code kind} in the world's profile: the bound of what a click may give. */
    private static boolean profileHeldUpToBuilder(Profiles.Profile profile, String kind) {
        for (Role r : Role.values()) {
            if (r.compareTo(Role.BUILDER) > 0) return false;
            if (profile.kinds(r.id()).contains(kind)) return true;
        }
        return false;
    }

    /**
     * A bot's own slash command below the owner (#591): the content limits a GM command gets (clicks that act as whoever
     * clicks, the marker, items and blocks beyond the limits), read on the command's parse with the source it runs with,
     * lifted where the rights table lifts them for the bot's requester (or its agent unasked). The refusal, or null.
     * Server thread, as the bot's step runs.
     */
    public String botCommand(Doer d, CommandSourceStack source, String command) {
        String agent = d.agent(), mind = d.mind();
        UUID requester = d.player();
        // The console's and in-process callers' bots act with the owner's rights (BotActs.refusal).
        if (agent == null || Agents.RESERVED.equals(agent)) return null;
        var subject = gm.gate().subject(d);
        if (subject == null) return "not allowed: mind " + mind + " is closed";
        try {
            Set<String> dropped = gm.gate().dropped(mind);
            if (!dropped.isEmpty()) undropped(dropped, gm.effects().read(source, List.of(command), requester));
            if (subject.role() == Role.OWNER) return null;
            var parsed = CommandWalk.parse(CommandTree.of(server), source, command);
            // What only an operator's level opens to it, its driver could do by a command of their own, or not at all.
            if (Mc.has(source, 1) && CommandWalk.level(CommandTree.of(server), parsed) > 0) {
                asSender(new Caller(Agents.named(agent), Caller.INTERNAL.address(), requester, mind)
                        .withActs(List.of(new Gate.Actor(requester, requester == null ? null : gm.people().nameOf(requester), d.via(), Set.of())), requester), source, "command", new JsonObject(), List.of(command), false);
            }
            CommandContent.check(server, parsed, gm.effects().table())
                    .within(gm.gate().contentLifted(subject));
            // How often, as a command of the game master's own; what it takes besides is the bot's own permission's to bound.
            gm.charges().chargeCounters(agent, requester, Taken.of(gm.effects().read(source, List.of(command), requester)).times());
            return null;
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    /** What a bot says in chat, which everyone reads: counted as the game master's own speech to everyone. The refusal, or null. */
    public String botSpeech(Doer d) {
        String agent = d.agent();
        UUID requester = d.player();
        if (agent == null || Agents.RESERVED.equals(agent) || gm.gate().role(d) == Role.OWNER) return null;
        try {
            gm.charges().chargeCounters(agent, requester, java.util.Map.of("chat.all", 1L));
            return null;
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    /**
     * An item a creative bot takes out of nothing ({@code pick}, a menu's clone, #690), decided as the {@code give} that would hand it that
     * item: its kind in the effect tables at the bot's place, the owner's {@code confirm_first}, the content limits (never
     * given items, spawn eggs, components beyond survival) and the hourly item quota, charged here. The refusal, or null.
     * Creative is a game mode, not a right: without this a creative bot would hold what its requester may not be given.
     * Server thread, as the bot's step runs.
     */
    public String botItem(Doer d, ServerPlayer bot, ItemStack stack) {
        String agent = d.agent(), mind = d.mind();
        // The console's and in-process callers' bots act with the owner's rights (BotActs.refusal).
        if (agent == null || Agents.RESERVED.equals(agent)) return null;
        var subject = gm.gate().subject(d);
        if (subject == null) return "not allowed: mind " + mind + " is closed";
        var give = gm.effects().table().lookup(List.of("give"));
        String kind = give == null ? "self.items" : give.entry().kind(EffectTable.Target.NONE);
        if (gm.gate().dropped(mind).contains(kind)) return droppedWords(kind);
        if (subject.role() == Role.OWNER) return null;
        var pos = bot.blockPosition();
        String why = gm.gate().actorRefusal(d, kind, Node.BOTS, Dims.id(Mc.level(bot)),
                new int[]{pos.getX(), pos.getY(), pos.getZ()});
        // A zone closed to commands is closed to what stands in for one.
        if (why == null) why = gm.gate().actorRefusal(d, null, Node.COMMAND, Dims.id(Mc.level(bot)),
                new int[]{pos.getX(), pos.getY(), pos.getZ()});
        if (why != null) return why;
        // As in a rule: nobody can be asked while the step runs.
        Set<String> first = gm.gate().asks().confirmFirst();
        if (first.contains(kind) || first.contains("give")) return "the owner wants items confirmed each time (confirm_first): give it with a command, which asks";
        try {
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            var takes = ContentLimits.given(server, id, stack).within(gm.gate().contentLifted(subject));
            gm.charges().charge(agent, d.player(), Taken.once(kind, takes, 0));
            return null;
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    /** Whether a command stores its result ({@code execute store}), read on its parse (#591), not its text. */
    private boolean stores(String command) {
        var parsed = CommandTree.of(server).parse(CommandWalk.unslash(command), server.createCommandSourceStack());
        return CommandWalk.literals(parsed).contains("store");
    }

    /** Lines of a function one question reads, on the server thread in one step (measured, 1.21.1: 0.05 ms a line, 0.14 before the JIT). */
    static final int MAX_READ = 200;

    /**
     * What a {@code command} or {@code function} call does, for the question about it ({@link Confirmations.Reader}):
     * {@code known} where that is every command, else each read on the server thread now, as its requester's own source.
     * A function's later lines are read before its first ran, which may change whom they meet: their selectors are told
     * as written, never as whom they match now. Past {@link #MAX_READ} lines, or where the server does not answer in time
     * or the requester cannot be read, the rest is left out and the question says so.
     */
    public List<Effect> effects(Caller caller, String method, JsonObject params, List<Effect> known) {
        if (!method.equals("command") && !method.equals("function")) return known;
        List<String> lines = Confirmations.commands(method, params).stream()
                .filter(l -> FunctionLines.command(l) != null).toList();
        if (known != null && known.size() >= lines.size()) return known;
        List<String> some = lines.subList(0, Math.min(MAX_READ, lines.size()));
        AtomicBoolean late = new AtomicBoolean();
        CompletableFuture<List<Effect>> read = gm.onMain(() -> {
            if (late.get()) return known;
            var ticket = gm.gate().rights(caller, params).ticket();
            UUID requester = ticket == null ? null : ticket.player();
            var source = CommandRunner.sourceFor(server, new Args(params, caller),
                    who(requester, ticket == null ? null : ticket.name(), some));
            List<Effect> out = gm.effects().read(source, some, requester);
            if (method.equals("function")) for (int i = 1; i < out.size(); i++) out.set(i, out.get(i).asWritten());
            return out;
        });
        try {
            return read.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            return known;
        } catch (TimeoutException e) {
            late.set(true);
            return known;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return known;
        }
    }

    /** Put a question to whoever decides it; one waiting for a player's answer chimes so it is not lost in busy chat. */
    public void prompt(Confirmations.Pending p) {
        gm.decisions().prompt(p);
        if (p.kind == Confirmations.Kind.REQUESTER) server.execute(() -> {
            var who = Logins.player(server, p.confirmer);
            if (who != null) Status.chime(who, true);
        });
    }

    /**
     * The owner's {@code [safety] confirm_first}: a request whose effects include a listed kind (or, as
     * written before kinds, a listed command name) waits for its requester's yes to the exact call; owners and unasked
     * calls are not asked, and the confirmed call itself runs. Server thread, in the task that then runs it.
     */
    private void confirmFirst(Caller caller, Gate.Rights r, String method, JsonObject params,
                              List<Effect> list, boolean mayAsk) throws RpcException {
        Set<String> first = gm.gate().asks().confirmFirst();
        if (first.isEmpty() || r.ticket() == null || Nodes.role(r.ticket().player()) == Role.OWNER) return;
        String listed = Effects.listed(first, list);
        if (listed == null) return;
        // The confirmed call itself: the requester's own yes, or an owner's or admin's [Allow] on an ask (that run carries
        // the decider's ticket; the decider read the facts and the exact call, as the requester would have).
        Confirmations.Pending running = Confirmations.running();
        if (running != null && method.equals(running.method)
                && (running.kind == Confirmations.Kind.ADMIN || r.ticket().player().equals(running.requester))) return;
        if (Logins.player(server, r.ticket().player()) == null) {
            throw Absent.away(r.ticket().name(), "\"" + listed + "\" waits for their yes (confirm_first), which nobody else gives for them");
        }
        if (!mayAsk) throw RpcException.conflict("Not run: \"" + listed + "\" waits for the player's yes (confirm_first), and that is asked only before a call's first line; send it as a call of its own");
        Confirmations.Pending p = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, caller, method, params, r.ticket().player(),
                Node.COMMAND, r.ticket().player(), r.ticket().name(), null, list);
        // What undo covers, from the effects read: the requester's [Undo] reverts block writes, so the question says so
        // only for those (no destroy mode, whose drops stay; no execute store, which writes what the journal does not keep).
        // A function is decided line by line, so its first line's effects say nothing of the rest: no claim for it.
        if (method.equals("command") && !list.isEmpty() && list.stream().allMatch(e -> "blocks".equals(e.kind()) && e.also().isEmpty() && !e.path().contains("destroy")
                && !stores(e.command()))) p.undo = Confirmations.Undo.REVERTIBLE;
        prompt(p);
        throw Confirmations.waiting(p, r.ticket().name());
    }

    /**
     * Principle 5: what undo cannot restore on others or the world is the owner's to decide. One question
     * to the first owner online, whose yes runs this very call; with no owner online, a refusal that names them and says
     * they are not online now, the ask kept in their inbox and the player told ({@link OwnerAsks#ownerDecidesOffline}).
     */
    private void askOwner(Caller caller, Gate.Rights r, String method, JsonObject params,
                          Decide.Decision d, List<Effect> list) throws RpcException {
        UUID owner = null;
        String ownerName = null;
        for (UUID id : gm.policies().current().owners()) {
            var p = Logins.player(server, id);
            if (p != null) {
                owner = id;
                ownerName = Mc.name(p.getGameProfile());
                break;
            }
        }
        if (owner == null) {
            RpcException e = new RpcException(403, "policy", "Not run yet: " + d.reason());
            e.detail("layer", d.layer());
            gm.gate().asks().ownerDecidesOffline(caller, method, params, r, d.reason(), list, e);
            throw e;
        }
        Confirmations.Pending p = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, caller, method, params, owner,
                Node.COMMAND, r.ticket() == null ? null : r.ticket().player(),
                r.ticket() == null ? "agent " + r.agent() : r.ticket().name(), null, list);
        prompt(p);
        throw Confirmations.waiting(p, ownerName);
    }

    /**
     * The deny list's commands (a command call's lines, a function's, a bot's typed commands) read on vanilla's parse
     * on the server thread, before anyone is asked: 403 {@code denied}. One to four Brigadier parses per line (raw,
     * trimmed, each with and without its slash), bounded by the call's line caps ({@code DenyList.check}). If the server
     * does not answer in time the call is refused (fail closed): nothing ran.
     */
    public void denyCommands(String method, JsonObject params) throws RpcException {
        CompletableFuture<Object> checked = gm.onMain(() -> {
            DenyList.commands(CommandTree.of(server), server.createCommandSourceStack(), method, params);
            return null;
        });
        try {
            checked.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
        } catch (TimeoutException e) {
            checked.cancel(false);
            throw new RpcException(503, "busy", "The server did not read the commands in time; nothing ran. Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RpcException(503, "busy", "Interrupted before the commands were read; nothing ran.");
        }
    }
}
