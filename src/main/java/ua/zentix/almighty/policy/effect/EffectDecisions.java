package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Nodes;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;

/**
 * Deciding by effect on the server: a call's commands (who they run as, what they take, what they do), a build's
 * kinds, a rule's commands at every fire, a run button's sender, and the claims and zones their places meet. The
 * classifiers read ({@link EffectReader}), the rights table decides ({@link Decide}); this class gathers the call's
 * subject and asks. Split out of {@link GmServer}.
 */
public final class EffectDecisions {
    private final GmServer gm;
    private final MinecraftServer server;

    public EffectDecisions(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
    }

    /**
     * Why {@code sender} (an agent speaking for its requester, or unasked at its floor) could not run {@code command}
     * itself, or null (E2.15: a run button is never more than its sender may do). The same layers its own call would
     * meet, without asking anyone: the forgery guard, then the decision by effect (content limits, kinds, the command
     * level, mod commands only at the player's own level, what undo cannot restore); the sender's rights as they are now. Server thread.
     */
    public String senderRefusal(ua.zentix.almighty.bridge.Caller sender, net.minecraft.commands.CommandSourceStack source, String command) {
        var policy = gm.policies().current();
        String agent = sender.name();
        java.util.UUID requester = sender.requester();
        ua.zentix.almighty.policy.Role ceiling = policy.ceiling(agent);
        ua.zentix.almighty.policy.Role role = requester == null ? policy.floor(agent)
                : ua.zentix.almighty.policy.Role.min(Nodes.role(requester), ceiling);
        if (role == ua.zentix.almighty.policy.Role.OWNER) return null;
        String forged = ua.zentix.almighty.policy.Forgery.refusal(ua.zentix.almighty.platform.CommandTree.of(server), source, command);
        if (forged != null) return forged;
        java.util.List<String> cmds = java.util.List.of(command);
        var list = gm.effects().read(source, cmds, requester);
        int op = requester == null ? 0 : op(requester);
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance(gm.profile(), role, op, ceiling, gm.effects().levelNeeded(source, cmds), requester, agent, sender.mind()));
        // An owner's question (principle 5) is not the sender's refusal: the click asks it as the clicker's own request.
        return d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE ? d.reason() : null;
    }

    /** A player's own op level now: theirs while they are away too, once their rights can be read ({@link Nodes#known}). */
    private int op(java.util.UUID id) {
        net.minecraft.server.level.ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, id);
        if (p != null) return Mc.opLevel(server, p.getGameProfile());
        return Nodes.known(id) ? Mc.opLevels(server).getOrDefault(id, 0) : 0;
    }

    /**
     * Whom {@code commands} run as: the player who asked, or, while they are away, them without their entity
     * (#693, {@link ua.zentix.almighty.act.Absent#acting}); nobody ({@code id} null): the GM. The level is
     * decided later ({@link ua.zentix.almighty.act.CommandRunner.As#at}). Before anything is decided or run.
     */
    public ua.zentix.almighty.act.CommandRunner.As who(java.util.UUID id, String name, java.util.List<String> commands) throws RpcException {
        net.minecraft.server.level.ServerPlayer p = id == null ? null : ua.zentix.almighty.policy.Logins.player(server, id);
        return new ua.zentix.almighty.act.CommandRunner.As(0, p, id == null || p != null ? null
                : gm.absent().acting(id, name, commands));
    }

    /**
     * The allowance a command call runs with in {@code profile} (E2.2: from the rights table): {@code role} the requester's under the ceiling, or the agent's floor ({@code requester} null),
     * the requester's own op level, the level the commands need.
     */
    public ua.zentix.almighty.policy.effect.Decide.Allowance allowance(ua.zentix.almighty.policy.Profiles.Profile profile,
                                                                       ua.zentix.almighty.policy.Role role, int op,
                                                                       ua.zentix.almighty.policy.Role ceiling, int needed,
                                                                       java.util.UUID requester, String agent) {
        return allowance(profile, role, op, ceiling, needed, requester, agent, null);
    }

    /** As above through one {@code mind} of the agent: its own rows ({@code [agents.<agent>.minds.<mind>]}, 06.12 P1) decide too. */
    public ua.zentix.almighty.policy.effect.Decide.Allowance allowance(ua.zentix.almighty.policy.Profiles.Profile profile,
                                                                       ua.zentix.almighty.policy.Role role, int op,
                                                                       ua.zentix.almighty.policy.Role ceiling, int needed,
                                                                       java.util.UUID requester, String agent, String mind) {
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), agent, ceiling, op,
                java.util.Set.of(), java.util.List.of(), mind);
        return ua.zentix.almighty.policy.effect.Effects.allowance(gm.rights().table(profile), profile, s, needed, gm.rights().now());
    }

    /**
     * E2.4, the {@code where} column by kind: below the owner, a zone denying a kind the command has where it acts (its
     * named coordinates, else its source's place) refuses it (403 {@code policy}, layer {@code zone}); unasked, a kind
     * the agent lacks is held for this call when every place of every effect with it lies wholly inside a zone whose
     * {@code agent_may} lists it. Commands that move where they run are refused before this while a zone denies a kind
     * ({@code Policy.Zone.guards}, {@code CommandZones}). Server thread.
     */
    ua.zentix.almighty.policy.effect.Decide.Allowance kindZones(ua.zentix.almighty.policy.Profiles.Profile profile,
                                                                ua.zentix.almighty.policy.effect.Decide.Allowance a,
                                                                ua.zentix.almighty.policy.rights.RightsTable.Subject s,
                                                                java.util.List<ua.zentix.almighty.policy.effect.Effect> list,
                                                                net.minecraft.commands.CommandSourceStack source) throws RpcException {
        if (a.owner() || gm.policies().current().zones().isEmpty()) return a;
        var t = gm.rights().table(profile);
        long now = gm.rights().now();
        net.minecraft.world.phys.Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        java.util.Set<String> held = new java.util.LinkedHashSet<>(a.kinds());
        java.util.Map<String, Boolean> inside = new java.util.HashMap<>();
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        // The shape is read as the parse alone sees it (level 4: a level-2 summon parses), with the call's own source.
        var parseAs = Mc.withLevel(source, 4);
        for (var e : list) {
            if (!e.parsed()) continue;
            // Where it acts, as one box: what it writes (CommandZones.shape: fill/clone/place extents), else the hull of
            // the points it names, else its source. A deny meets the box; an agent_may grant must hold all of it.
            var shape = ua.zentix.almighty.policy.CommandZones.shape(dispatcher, parseAs, e.command(), ua.zentix.almighty.policy.effect.EffectTable.EMPTY);
            int[] lo, hi;
            if (shape != null && shape.lo() != null) {
                lo = shape.lo();
                hi = shape.hi();
            } else {
                java.util.List<int[]> pts = shape != null && !shape.points().isEmpty() ? shape.points()
                        : !e.places().isEmpty() ? e.places() : java.util.List.of(here);
                lo = pts.get(0).clone();
                hi = pts.get(0).clone();
                for (int[] p : pts) {
                    for (int i = 0; i < 3; i++) {
                        lo[i] = Math.min(lo[i], p[i]);
                        hi[i] = Math.max(hi[i], p[i]);
                    }
                }
            }
            // A command that moves where it runs or forks is not known to stay in the box: never granted by a zone.
            boolean pinned = shape != null && !shape.moved() && e.forks() <= 1;
            var place = new ua.zentix.almighty.policy.rights.RightsTable.Place(e.dim(), lo, hi);
            for (String k : e.kinds()) {
                var row = t.refusedHere(s, k, place, now);
                if (row != null) {
                    String zone = row.where() instanceof ua.zentix.almighty.policy.rights.RightsTable.Meets m ? m.z().name() : row.source();
                    RpcException x = new RpcException(403, "policy", "Not allowed: zone " + zone + " denies "
                            + ua.zentix.almighty.policy.effect.Effect.words(k) + " (" + k + ") at " + lo[0] + " " + lo[1] + " " + lo[2]
                            + (java.util.Arrays.equals(lo, hi) ? "" : " .. " + hi[0] + " " + hi[1] + " " + hi[2]));
                    x.detail("layer", "zone");
                    com.google.gson.JsonArray kinds = new com.google.gson.JsonArray();
                    kinds.add(k);
                    x.detail("kinds", kinds);
                    x.detail("zone", zone);
                    throw x;
                }
                if (s.player() == null && !held.contains(k)) {
                    inside.merge(k, pinned && t.evaluate(s, java.util.Set.of(k), place, now).allowed(), Boolean::logicalAnd);
                }
            }
        }
        boolean more = false;
        for (var e : inside.entrySet()) if (e.getValue() && held.add(e.getKey())) more = true;
        return !more ? a : new ua.zentix.almighty.policy.effect.Decide.Allowance(a.profile(), a.role(), false, java.util.Set.copyOf(held),
                a.maxLevel(), a.opLevel(), a.ceilingLevel(), a.levelNeeded(), a.ownerDecidesUnrestorable());
    }

    /**
     * Declarative rules act for their creator (plan 4.12), asked again at every fire: rules need almighty.rules now;
     * a cancel only where the creator may build (zones, claims; an event without a place: only the owner); say and
     * commands with the creator's own rights, commands at the creator's level and through zones.
     */
    /** A rule's zones and claims: its commands' boxes where the creator's role is denied, or a claim they may not build in. */
    public void ruleZones(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Role role,
                           net.minecraft.commands.CommandSourceStack source, String command) throws RpcException {
        var subject = gm.ruleActions().subject(c, role);
        ua.zentix.almighty.policy.CommandZones.check(ua.zentix.almighty.platform.CommandTree.of(server), source, command, (node, dim, lo, hi) -> {
            String d = gm.gate().zoneDenies(role, c.agent(), c.mind(), node, dim, lo, hi);
            if (d != null) throw new RpcException(403, "policy", d);
            // A rule's block edits go only where its creator may build (claims, unless others.claims is lifted), as its cancels do.
            if (node == ua.zentix.almighty.policy.Node.BUILD) {
                String refusal = gm.claimRights().refusal(subject, c.player(), source.getLevel(), lo[0], lo[2], hi[0], hi[2]);
                if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
            }
        });
    }

    /** A rule's command decided by effect: who it runs as, what it takes, what it does. */
    public record RuleDecision(ua.zentix.almighty.act.CommandRunner.As as, ua.zentix.almighty.policy.ContentLimits.Amounts takes,
                        java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, long explosions, double size) {}

    /**
     * E1.2: a rule's (filled) command decided by effect as its creator below the owner, at add time and at each fire: the
     * creator's own source (the agent at its floor unasked), the allowance by kind in the world's profile (with the
     * owner's kind grants), the role's level under the ceiling, content limits; what undo cannot restore and the owner's {@code
     * confirm_first} kinds are refused (nobody is there to ask when a rule fires). A refusal for rights (allowance,
     * level, reset) carries {@link ua.zentix.almighty.rules.Guard#TURNS_OFF}: a command without fields then turns the
     * rule off at that fire, as when its creator loses {@code almighty.rules}. The amounts are read at the decided level (E0.6). Server thread.
     */
    public RuleDecision decideRule(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Role role,
                            net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 pos, String command,
                            ua.zentix.almighty.act.CommandRunner.As who) throws RpcException {
        java.util.List<String> cmds = java.util.List.of(command);
        who = who.at(0);
        net.minecraft.commands.CommandSourceStack probe = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, who);
        var read = new java.util.ArrayList<>(gm.effects().read(probe, cmds, c.player()));
        // G126: a rule's change never records players, so what it does to another player undo cannot bring back.
        read.replaceAll(e -> e.target() == ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS && e.kind() != null
                && e.kind().startsWith("others.") && !e.kind().equals("others.observe") ? e.withUndoable("none") : e);
        // WP8: what it does to people who granted it to the rule's mind or scope is decided as their own act (after G126:
        // a consented act on someone keeps undoable none, since the rule's change does not record them).
        var list = new java.util.ArrayList<>(consented(acting(c.mind(), c.scope()), read, role, c.player(), gm.policies().current().ceiling(c.agent()),
                c.agent(), c.mind()));
        // A rule's fill runs in one go each fire, as a command call's: the same volume bound, from the parse (E2.10).
        ua.zentix.almighty.act.CommandVolume.check(ua.zentix.almighty.act.CommandVolume.of(list));
        // The owner's [safety] confirm_first: nobody is there to confirm when a rule fires.
        String listed = ua.zentix.almighty.policy.effect.Effects.listed(gm.gate().asks().confirmFirst(), list);
        if (listed != null) {
            throw new RpcException(403, "policy", "Not in a rule: \"" + command + "\" is something the owner wants confirmed each time (confirm_first: " + listed + ")");
        }
        int op = c.player() == null ? 0 : op(c.player());
        var profile = gm.profile();
        var allowance = allowance(profile, role, op, gm.policies().current().ceiling(c.agent()), gm.effects().levelNeeded(probe, cmds), c.player(), c.agent(), c.mind());
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, c.player(),
                c.player() == null || ua.zentix.almighty.policy.Identity.verified(c.player()), c.agent(), gm.policies().current().ceiling(c.agent()), op,
                java.util.Set.of(), java.util.List.of(), c.mind()),
                list, probe);
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance);
        if (d.outcome() != ua.zentix.almighty.policy.effect.Decide.Outcome.RUN) {
            boolean reset = d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.ASK_OWNER;
            RpcException e = new RpcException(403, "policy", reset
                    ? "Not in a rule: \"" + command + "\" is " + d.reason() + " each time"
                    : "Not allowed: " + d.reason() + " (\"" + command + "\")");
            e.detail("layer", d.layer());
            if (!d.missing().isEmpty()) {
                com.google.gson.JsonArray m = new com.google.gson.JsonArray();
                d.missing().forEach(m::add);
                e.detail("kinds", m);
            }
            if (reset || !d.layer().equals(ua.zentix.almighty.policy.effect.Decide.CONTENT)) {
                e.detail(ua.zentix.almighty.rules.Guard.TURNS_OFF, new com.google.gson.JsonPrimitive(true));
            }
            throw e;
        }
        ua.zentix.almighty.act.CommandRunner.As as = who.at(d.level());
        net.minecraft.commands.CommandSourceStack runs = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, as);
        ua.zentix.almighty.policy.ContentLimits.Amounts takes = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(server), server, runs, command, gm.effects().table()).value();
        long explosions = 0;
        double size = 0;
        for (var x : list) {
            explosions += x.explosions();
            size += x.size();
        }
        return new RuleDecision(as, takes, list, explosions, size);
    }

    /**
     * E1.2: a new rule's command templates decided by effect as its creator at add time, where the creator stands (or at
     * the world spawn): a template without {@code {fields}} is the command that will run, so a kind the creator lacks is
     * refused now; one with fields is decided at each fire, once filled. Only below the owner. Server thread.
     */
    public void decideRuleTemplates(ua.zentix.almighty.rules.Declarative.Creator c, java.util.List<String> templates) throws RpcException {
        ua.zentix.almighty.policy.Role role = c.agent() == null ? ua.zentix.almighty.policy.Role.OWNER : gm.gate().role(c.agent(), c.player(), c.mind());
        if (role == ua.zentix.almighty.policy.Role.OWNER) {
            for (String t : templates) {
                if (!ua.zentix.almighty.rules.Declarative.hasFields(t)) {
                    ownersLineOfRule(c, server.overworld(), net.minecraft.world.phys.Vec3.atBottomCenterOf(Mc.spawnPos(server.overworld())), t);
                }
            }
            return;
        }
        net.minecraft.server.level.ServerPlayer player = c.player() == null ? null : ua.zentix.almighty.policy.Logins.player(server, c.player());
        net.minecraft.server.level.ServerLevel level = player == null ? server.overworld() : (net.minecraft.server.level.ServerLevel) player.level();
        net.minecraft.world.phys.Vec3 pos = player == null ? net.minecraft.world.phys.Vec3.atBottomCenterOf(Mc.spawnPos(level)) : player.position();
        net.minecraft.commands.CommandSourceStack at = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos,
                new ua.zentix.almighty.act.CommandRunner.As(0, player));
        for (String t : templates) {
            // The same forgery guard a command call gets below owner, on the template's parse (one with fields that do
            // not parse yet is read again filled, each time it runs).
            String forged = ua.zentix.almighty.policy.Forgery.refusal(ua.zentix.almighty.platform.CommandTree.of(server), at, t);
            if (forged != null) throw new RpcException(403, "policy", forged);
            if (ua.zentix.almighty.rules.Declarative.hasFields(t)) continue;
            decideRule(c, role, level, pos, t, who(c.player(), c.name(), java.util.List.of(t)));
        }
    }

    /**
     * Who a command runs as (plan 4.3): in-process at level 4; unasked at the trust floor's level; for a request, as
     * that player (their entity, at the higher of their op level and their role's level, capped by the ceiling). For what
     * is read before a call runs: a player who is away is a 409 here, and the call itself decides ({@link #decide}).
     */
    public ua.zentix.almighty.act.CommandRunner.As commandAs(Gate.Rights r) throws RpcException {
        if (r == null) return ua.zentix.almighty.act.CommandRunner.As.GM;
        if (r.ticket() == null) return new ua.zentix.almighty.act.CommandRunner.As(r.floor().commandLevel(), null);
        Confirmations.Pending approved = Confirmations.running();
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.decider != null) {
            // An admin approved this one command: it runs as the player who asked, with the admin's level.
            net.minecraft.server.level.ServerPlayer asker = ua.zentix.almighty.policy.Logins.player(server, approved.requester);
            if (asker == null) throw RpcException.conflict(approved.requesterName + " is offline");
            int level = Math.max(op(approved.decider), Nodes.role(approved.decider).commandLevel());
            return new ua.zentix.almighty.act.CommandRunner.As(Math.min(level, r.ceiling().commandLevel()), asker);
        }
        net.minecraft.server.level.ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, r.ticket().player());
        if (p == null) throw RpcException.conflict(r.ticket().name() + " is offline");
        int level = Math.max(Mc.opLevel(server, p.getGameProfile()), Nodes.role(p.getUUID()).commandLevel());
        // A turn carrying several people's words (P1, Gate.Rights.with): the lowest level of them all.
        for (ua.zentix.almighty.policy.Gate.Rights w : r.with()) level = Math.min(level, levelOf(w));
        return new ua.zentix.almighty.act.CommandRunner.As(Math.min(level, r.ceiling().commandLevel()), p);
    }


    /** The command level another person whose words a call carries would run with. */
    private int levelOf(ua.zentix.almighty.policy.Gate.Rights w) {
        if (w.ticket() == null) return w.floor().commandLevel();
        return Math.min(Math.max(op(w.ticket().player()), Nodes.role(w.ticket().player()).commandLevel()), w.ceiling().commandLevel());
    }

    /** A call's commands decided by effect: who they run as, what they take from the quotas, and the decision. */
    public record ByEffect(ua.zentix.almighty.act.CommandRunner.As as, ua.zentix.almighty.policy.ContentLimits.Amounts takes,
                           java.util.List<ua.zentix.almighty.policy.effect.Effect> effects,
                           ua.zentix.almighty.policy.effect.Decide.Decision decision, long explosions, double size,
                           String requesterName) {}

    /** Kinds that act only on a person's own request, never on the agent's initiative (hard-limits proposal). */
    public static final java.util.Set<String> OWNERS_LINE = java.util.Set.of("world.rules", "server.admin", "code");

    /**
     * The owner's kinds (game rules, server administration, code) act on a person's line, never on the agent's own
     * initiative (hard-limits proposal; the same rule {@code ConfigFiles.owner} keeps for the owner's files): an agent
     * unasked at an owner floor the preset gave it is refused them, since what it read could be anyone's words. A
     * request ({@code for} a person's ticket, a rule its creator asked for), the console, and an agent whose floor the
     * owner set to owner in the policy (their own word that the app speaks for them) keep them.
     */
    private void ownersLine(boolean asked, String agent, ua.zentix.almighty.policy.Role role,
                            java.util.List<ua.zentix.almighty.policy.effect.Effect> list) throws RpcException {
        if (asked || agent == null || role != ua.zentix.almighty.policy.Role.OWNER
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
    public void ownersLineOfRule(ua.zentix.almighty.rules.Declarative.Creator c, net.minecraft.server.level.ServerLevel level,
                                 net.minecraft.world.phys.Vec3 pos, String command) throws RpcException {
        if (c.player() != null || c.agent() == null || gm.policies().current().floorSet(c.agent())) return;
        var source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, ua.zentix.almighty.act.CommandRunner.As.GM);
        ownersLine(false, c.agent(), ua.zentix.almighty.policy.Role.OWNER, gm.effects().read(source, java.util.List.of(command), null));
    }

    /** The server tick of the last decision by effect (GameTest: decided and run in the same task). */
    private volatile int decidedAt = -1;

    public int decidedAt() {
        return decidedAt;
    }

    /**
     * Feedback F5 (design 3.1): {@code commands} decided by effect on the server thread, in the task that then runs
     * them (selectors are resolved once; nothing changes between the check and the run). Content limits, the allowance
     * by kind in the world's profile, the command level (the role's {@code max_level}, never below the player's own op
     * level, under the ceiling; an unclassified mod command only at the player's own level), then what undo cannot
     * restore on others or the world asks an owner first (principle 5, E3.9); everything else runs at once as the requester's own source, or the agent at its floor unasked.
     * Refused: 403 {@code policy} with the deciding layer and the missing kinds.
     */
    public ByEffect decide(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                           java.util.List<String> commands, boolean mayAsk) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        // F10: the one call an owner or admin allowed ([Allow] on an ask) is decided with the decider's role and level,
        // but it is the asker's request: their effects, their own source (as commandAs).
        Confirmations.Pending approved = Confirmations.running();
        int deciderOp = -1;
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.decider != null
                && r.ticket() != null && approved.decider.equals(r.ticket().player())) {
            // Never as the decider's own entity: an approved call with no asker runs nowhere (as commandAs).
            if (approved.requester == null) throw RpcException.conflict("Not run: an approved call without the player who asked");
            requester = approved.requester;
            deciderOp = op(approved.decider);
        }
        String requesterName = deciderOp >= 0 ? approved.requesterName : r.ticket() == null ? null : r.ticket().name();
        ua.zentix.almighty.act.CommandRunner.As probe = who(requester, requesterName, commands);
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server,
                new ua.zentix.almighty.bridge.Args(params, caller), probe);
        // Plan 4.8: below owner no command fakes the server's prefix or the GM as a speaker (tellraw, title, signs,
        // books, data, say under the marker's name): a forged "[Almighty] … [Allow]" would run as the admin who clicks
        // it. Read on each command's parse, before anyone is asked.
        if (role != ua.zentix.almighty.policy.Role.OWNER) {
            for (String c : commands) {
                String forged = ua.zentix.almighty.policy.Forgery.refusal(ua.zentix.almighty.platform.CommandTree.of(server), source, c);
                if (forged != null) throw new RpcException(403, "policy", forged);
            }
        }
        var read = gm.effects().read(source, commands, requester);
        // WP8: what it does to people who granted it to this caller is decided as their own act (their self kind).
        var list = consented(acting(caller.mind(), gm.scopes().here()), read, role, requester, r.ceiling(), r.agent(), r.mind());
        ownersLine(asked(r), r.agent(), role, list);
        // E2.10: one call's fill/clone volume from the parse, every fork counted (the owner's too: the bound is the tick's).
        ua.zentix.almighty.act.CommandVolume.check(ua.zentix.almighty.act.CommandVolume.of(list));
        int op = deciderOp >= 0 ? deciderOp : requester == null ? 0 : op(requester);
        var profile = gm.profile();
        var levels = gm.effects().levelsNeeded(source, commands);
        int levelNeeded = 0;
        for (int l : levels) levelNeeded = Math.max(levelNeeded, l);
        var allowance = allowance(profile, role, op, r.ceiling(), levelNeeded, requester, r.agent(), r.mind());
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), r.agent(), r.ceiling(), op,
                java.util.Set.of(), java.util.List.of(), r.mind()), list, source);
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance, levels);
        decidedAt = server.getTickCount();
        switch (d.outcome()) {
            case REFUSE -> {
                // [safety] ask_admin (E1.6): a listed kind beyond the requester's rights or level waits for an admin, who
                // decides with their own rights for that one call.
                if (mayAsk && deciderOp < 0 && r.ticket() != null && Confirmations.running() == null
                        && (d.layer().equals(ua.zentix.almighty.policy.effect.Decide.ALLOWANCE) || d.layer().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL))
                        && ua.zentix.almighty.policy.effect.Effects.listed(gm.gate().asks().askAdmin(), list) != null) {
                    gm.gate().asks().askAdmins(caller, method, params, r, ua.zentix.almighty.policy.Node.APPROVE, list);
                }
                RpcException e = new RpcException(403, "policy", "Not allowed: " + d.reason());
                e.detail("layer", d.layer());
                if (!d.missing().isEmpty()) {
                    com.google.gson.JsonArray m = new com.google.gson.JsonArray();
                    d.missing().forEach(m::add);
                    e.detail("kinds", m);
                    // F10's fields: the right in plain words and who could give it (the lowest role holding it here).
                    java.util.List<String> words = new java.util.ArrayList<>();
                    ua.zentix.almighty.policy.Role needed = ua.zentix.almighty.policy.Role.GUEST;
                    for (String k : d.missing()) {
                        words.add(ua.zentix.almighty.policy.effect.Effect.words(k));
                        needed = ua.zentix.almighty.policy.Role.values()[Math.max(needed.ordinal(), gm.gate().lowestHolding(k).ordinal())];
                    }
                    gm.gate().asks().notYours(e, r, String.join(", ", words), needed);
                    grantors(e, list, d.missing(), caller.mind());
                    // F10: the owner's one line for these kinds; [Members, tonight/always] give them to the asker's role
                    // only where a role up to a builder holds every one of them here, and never the kinds no click gives.
                    if (mayAsk && deciderOp < 0 && d.layer().equals(ua.zentix.almighty.policy.effect.Decide.ALLOWANCE)) {
                        // The bound is the world's profile (Roles.grantEffects), not live grants: a grant left from an
                        // earlier profile never makes a kind grantable again (review of #602).
                        boolean grantable = true;
                        for (String k : d.missing()) {
                            if (ua.zentix.almighty.policy.Roles.NEVER_GRANTED.contains(k) || !profileHeldUpToBuilder(profile, k)) grantable = false;
                        }
                        gm.gate().asks().ownerAsk(caller, method, params, r, needed, "effect:" + String.join(",", d.missing()),
                                String.join(", ", words), grantable ? java.util.List.copyOf(d.missing()) : null, list, e);
                    }
                }
                if (d.layer().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL)) {
                    e.detail("needs_level", new com.google.gson.JsonPrimitive(allowance.levelNeeded()));
                    // Who could allow it: the lowest role whose level reaches it here.
                    gm.gate().asks().notYours(e, r, "commands at permission level " + allowance.levelNeeded(), lowestLevel(profile, allowance.levelNeeded()));
                }
                throw e;
            }
            case ASK_OWNER -> {
                // The owner asking is the permission: a request whose player is an owner runs, whatever the agent's
                // ceiling caps its role to (the allowance was decided with the capped role). So does an owner's [Allow]
                // from the inbox, whose run carries the deciding owner's ticket. Otherwise only an owner's yes to this very
                // call passes (a requester's or an admin's answer to another question does not).
                Confirmations.Pending running = Confirmations.running();
                boolean ownersOwn = r.ticket() != null && Nodes.role(r.ticket().player()) == ua.zentix.almighty.policy.Role.OWNER
                        && r.with().stream().allMatch(w -> w.ticket() != null && Nodes.role(w.ticket().player()) == ua.zentix.almighty.policy.Role.OWNER);
                boolean ownersYes = running != null && method.equals(running.method) && running.kind == Confirmations.Kind.REQUESTER
                        && running.confirmer != null && Nodes.role(running.confirmer) == ua.zentix.almighty.policy.Role.OWNER;
                if (!ownersOwn && !ownersYes) {
                    if (!mayAsk) throw RpcException.conflict("Not run: " + d.reason() + ", and a function asks only before its first line; send it as a call of its own");
                    askOwner(caller, r, method, params, d, list);
                }
            }
            case RUN -> {}
        }
        confirmFirst(caller, r, method, params, list, mayAsk);
        ua.zentix.almighty.policy.ContentLimits.Amounts takes = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        long explosions = 0, live = 0;
        double size = 0;
        if (role != ua.zentix.almighty.policy.Role.OWNER) {
            // The effects were read with a probe source at level 0, where a level-2 command (give, fill, setblock, clone,
            // summon) cannot run, so its amounts read as nothing (ContentLimits.check charges only what the source can
            // run). What it takes is what it takes as it will run: read the amounts again at the decided level (E0.6).
            var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
            net.minecraft.commands.CommandSourceStack runs = d.level() == probe.level() ? source
                    : ua.zentix.almighty.act.CommandRunner.sourceFor(server, new ua.zentix.almighty.bridge.Args(params, caller),
                    probe.at(d.level()));
            for (var e : list) {
                takes = takes.plus(runs == source ? e.amounts() : ua.zentix.almighty.policy.ContentLimits.check(dispatcher, server, runs, e.command(), gm.effects().table()).value());
                explosions += e.explosions();
                size += e.size();
                live += e.liveSummons();
            }
            if (live > 0) liveCaps(requester, caller.name(), list, source);
        }
        return new ByEffect(probe.at(d.level()), takes, list, d, explosions, size, requesterName);
    }

    /**
     * The scope paths a caller acts in, for grants (WP8): the scope its call runs in ({@code here}), and for a mind its own
     * tree and the scope it was opened in (a game's mind acts for that game).
     */
    private java.util.List<String> acting(String mind, String here) {
        return ua.zentix.almighty.policy.Grants.acting(mind, here, m -> gm.minds().scoped().get(m));
    }

    /**
     * WP8 (consent as rights, X4): each effect that acts on other players, every one of whom granted its self kind to
     * this caller ({@code policy/Grants}: a live grant whose grantee the caller acts in, to the mind it was written for,
     * the person standing in its zone) and may do that kind to themselves (their own allowance, under this agent's
     * ceiling), is decided as that self kind on the caller's own allowance ({@code role} for {@code requester}): what
     * the person consented to, never beyond the person's rights nor the caller's. Never past an explicit refusal of the
     * original kind for the caller (an agent's or a zone's deny: the owner's word stands above a player's consent), never
     * for an entry the effect tables mark {@code consent: false} (kill, damage), and only for an effect classified as its
     * entry's plain {@code others} kind: one the reader raised for what undo cannot bring back (a deadly move, a burial,
     * a harmful effect, a shrinking border) keeps its kind. Server thread.
     */
    java.util.List<ua.zentix.almighty.policy.effect.Effect> consented(java.util.List<String> acting,
                                                                       java.util.List<ua.zentix.almighty.policy.effect.Effect> list,
                                                                       ua.zentix.almighty.policy.Role role, java.util.UUID requester,
                                                                       ua.zentix.almighty.policy.Role ceiling, String agent, String mind) {
        var grants = gm.grants();
        if (grants == null || agent == null || acting.isEmpty() || role == ua.zentix.almighty.policy.Role.OWNER) return list;
        boolean others = false;
        for (var e : list) if (e.target() == ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS) others = true;
        if (!others || !grants.anyFor(acting)) return list;
        var zones = gm.policies().current().zones();
        var table = gm.rights().table(gm.profile());
        long now = gm.rights().now();
        var subject = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), agent, ceiling, 0,
                java.util.Set.of(), java.util.List.of(), mind);
        java.util.List<ua.zentix.almighty.policy.effect.Effect> out = new java.util.ArrayList<>(list.size());
        for (var e : list) {
            String self = selfKind(e);
            boolean all = self != null && !e.others().isEmpty();
            for (java.util.UUID p : self == null ? java.util.Set.<java.util.UUID>of() : e.others().keySet()) {
                net.minecraft.server.level.ServerPlayer player = ua.zentix.almighty.policy.Logins.player(server, p);
                // A named mob counts as someone's but grants nothing; an offline person stands in no zone.
                if (player == null) {
                    all = false;
                    break;
                }
                String dim = ua.zentix.almighty.world.Dims.id((net.minecraft.server.level.ServerLevel) player.level());
                int[] at = {player.getBlockX(), player.getBlockY(), player.getBlockZ()};
                if (!grants.consents(p, self, acting, new ua.zentix.almighty.policy.Grants.At(dim, at[0], at[1], at[2]), zones::get,
                        gm.minds()::openedAt)
                        || !holdsOwn(player, self, ceiling, agent)
                        || table.deniedBy(subject, e.kind(), new ua.zentix.almighty.policy.rights.RightsTable.Place(dim, at, at), now) != null) {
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
    private String selfKind(ua.zentix.almighty.policy.effect.Effect e) {
        if (e.target() != ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS || !e.parsed() || e.unknownTargets() || e.matched() == null) return null;
        var match = gm.effects().table().lookup(e.path());
        if (match == null || !match.entry().consent()
                || !e.kind().equals(match.entry().kind(ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS))) return null;
        String self = match.entry().kind(ua.zentix.almighty.policy.effect.EffectTable.Target.SELF);
        return self != null && ua.zentix.almighty.policy.Grants.KINDS.contains(self) ? self : null;
    }

    /** Whether {@code player} may do {@code kind} to themselves through {@code agent}: their own allowance under its ceiling. */
    private boolean holdsOwn(net.minecraft.server.level.ServerPlayer player, String kind, ua.zentix.almighty.policy.Role ceiling, String agent) {
        ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.min(Nodes.role(player.getUUID()), ceiling);
        if (role == ua.zentix.almighty.policy.Role.OWNER) return true;
        var a = allowance(gm.profile(), role, Mc.opLevel(server, player.getGameProfile()), ceiling, 0, player.getUUID(), agent);
        return a.owner() || a.kinds().contains(kind);
    }

    /**
     * WP8: a refusal of an act on other players who could allow it themselves (its self kind is one a person grants)
     * names them: {@code grant_from} and the plain line say a grant of theirs to this mind would allow it.
     */
    private void grantors(RpcException e, java.util.List<ua.zentix.almighty.policy.effect.Effect> list, java.util.Set<String> missing, String mind) {
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        for (var x : list) {
            if (!missing.contains(x.kind()) || selfKind(x) == null) continue;
            for (var o : x.others().entrySet()) if (ua.zentix.almighty.policy.Logins.player(server, o.getKey()) != null) names.add(o.getValue());
        }
        if (names.isEmpty()) return;
        com.google.gson.JsonArray from = new com.google.gson.JsonArray();
        names.forEach(from::add);
        e.detail("grant_from", from);
        com.google.gson.JsonArray who = e.details() != null && e.details().get("who_can_allow") instanceof com.google.gson.JsonArray w ? w : new com.google.gson.JsonArray();
        com.google.gson.JsonArray merged = new com.google.gson.JsonArray();
        names.forEach(merged::add);
        for (var w : who) if (!names.contains(w.getAsString())) merged.add(w);
        e.detail("who_can_allow", merged);
        String plain = e.details() != null && e.details().get("plain") instanceof com.google.gson.JsonPrimitive p ? p.getAsString() + " " : "";
        e.detail("plain", plain + String.join(", ", names) + " can allow it for themselves: their own grant to "
                + (mind != null ? "mind " + mind : "this game master") + " (a button whose call writes " + ua.zentix.almighty.policy.Grants.DIR + "<name>.json).");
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
        ua.zentix.almighty.audit.Journal.Change change = ua.zentix.almighty.audit.Journal.current();
        if (change != null) decided.record(change.id, d.effects(), d.requesterName());
    }

    /**
     * G66: a build below the owner decided by kind as a command's block writes are (one mechanism, the allowance by
     * kind and its zones): {@code blocks} over the plan's box in the world's profile, the owner's kind grants, agent
     * rows and a permission plugin's {@code almighty.kind.blocks}; a plan placing an explosive block (G65,
     * {@code #almighty:explosive}) also {@code world.explosive}, charged to the owner's {@code explosives} limit by the
     * caller. Refused: 403 {@code policy} with the layer, the missing kinds and who could allow it. Server thread.
     */
    public void decideBuild(Gate.Rights r, JsonObject params, net.minecraft.server.level.ServerLevel level, Effect effect) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        if (role == ua.zentix.almighty.policy.Role.OWNER) return;
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        net.minecraft.server.level.ServerPlayer player = requester == null ? null : ua.zentix.almighty.policy.Logins.player(server, requester);
        int op = requester == null ? 0 : op(requester);
        int[] lo = effect.places().get(0);
        var list = java.util.List.of(effect);
        var profile = gm.profile();
        var allowance = allowance(profile, role, op, r.ceiling(), 0, requester, r.agent(), r.mind());
        var source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, net.minecraft.world.phys.Vec3.atCenterOf(
                new net.minecraft.core.BlockPos(lo[0], lo[1], lo[2])), new ua.zentix.almighty.act.CommandRunner.As(0, player));
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), r.agent(), r.ceiling(), op,
                java.util.Set.of(), java.util.List.of(), r.mind()), list, source);
        // A build the gate let through for a zone that grants it (agent_may, a plugin's almighty:zone) is that grant:
        // only the zones' denies by kind (thrown above) still hold.
        if (params.has(Gate.ZONE_ONLY) || params.has(Gate.ZONE_GRANT)) return;
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance);
        if (d.outcome() != ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE) return;
        throw kindRefusal(d, profile, r, "Not built");
    }

    /**
     * G91: kinds something defines (a GM datapack's classified kinds), decided with these rights as a command call's are:
     * content kinds unless a row lifts them, effect kinds by the allowance in the world's profile (the owner's grants,
     * agent rows, a permission plugin). The owner passes. Server thread.
     */
    public void decideKinds(Gate.Rights r, java.util.Set<String> kinds, String verb) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        if (role == ua.zentix.almighty.policy.Role.OWNER || kinds.isEmpty()) return;
        var lifted = gm.gate().contentLifted(r);
        for (String k : kinds) {
            if (ua.zentix.almighty.policy.rights.RightsTable.CONTENT.contains(k) && !lifted.test(k)) {
                throw ua.zentix.almighty.policy.ContentLimits.refusal(k, verb + ": it holds " + k + ", which no right of " + role.id() + " here lifts");
            }
        }
        // G121: what undo cannot restore (or explodes without bound) is the owner's first, as a command's would be.
        if (kinds.contains(ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE)) {
            String named = kinds.stream().filter(k -> k.startsWith("others.") || k.startsWith("world.")).findFirst().orElse("world.rules");
            String why = gm.gate().unrestorableRefusal(r.agent(), r.ticket() == null ? null : r.ticket().player(), named);
            if (why != null) throw new RpcException(403, "policy", verb + ": a function in it does what " + why);
        }
        java.util.List<String> effectKinds = new ArrayList<>();
        for (String k : kinds) if (ua.zentix.almighty.policy.Profiles.KINDS.contains(k)) effectKinds.add(k);
        if (effectKinds.isEmpty()) return;
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        int op = requester == null ? 0 : op(requester);
        var effect = new ua.zentix.almighty.policy.effect.Effect(verb, true, java.util.List.of("datapack"), "datapack", effectKinds.getFirst(),
                java.util.Set.copyOf(effectKinds.subList(1, effectKinds.size())), ua.zentix.almighty.policy.effect.EffectTable.Target.NONE,
                java.util.Map.of(), false, "minecraft:overworld", java.util.List.of(), ua.zentix.almighty.policy.ContentLimits.Amounts.NONE,
                0, 1, null, 0, 0, "journal");
        var profile = gm.profile();
        var d = ua.zentix.almighty.policy.effect.Decide.decide(java.util.List.of(effect), allowance(profile, role, op, r.ceiling(), 0, requester, r.agent(), r.mind()));
        if (d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE) throw kindRefusal(d, profile, r, verb);
    }

    /** A refusal by kind: the layer, the missing kinds in plain words and who could allow them (G18). */
    private RpcException kindRefusal(ua.zentix.almighty.policy.effect.Decide.Decision d, ua.zentix.almighty.policy.Profiles.Profile profile,
                                     Gate.Rights r, String verb) {
        RpcException e = new RpcException(403, "policy", verb + ": " + d.reason());
        e.detail("layer", d.layer());
        if (!d.missing().isEmpty()) {
            com.google.gson.JsonArray m = new com.google.gson.JsonArray();
            java.util.List<String> words = new java.util.ArrayList<>();
            ua.zentix.almighty.policy.Role needed = ua.zentix.almighty.policy.Role.GUEST;
            for (String k : d.missing()) {
                m.add(k);
                words.add(ua.zentix.almighty.policy.effect.Effect.words(k));
                needed = ua.zentix.almighty.policy.Role.values()[Math.max(needed.ordinal(), gm.gate().lowestHolding(k).ordinal())];
            }
            e.detail("kinds", m);
            gm.gate().asks().notYours(e, r, String.join(", ", words), needed);
        }
        return e;
    }

    /** A live mob with AI the GM summoned: its summon tags, level and chunk. */
    private record GmMob(java.util.Set<String> tags, net.minecraft.server.level.ServerLevel level, int cx, int cz) {}

    private int gmMobsTick = Integer.MIN_VALUE;
    private java.util.List<GmMob> gmMobs = java.util.List.of();

    /**
     * Loaded mobs with AI that carry a GM summon tag, scanned at most once per tick and again after a call that passed
     * the caps (it summons): refused calls in a tick share one scan. Server thread.
     */
    private java.util.List<GmMob> gmMobs() {
        int tick = server.getTickCount();
        if (tick == gmMobsTick) return gmMobs;
        java.util.List<GmMob> out = new ArrayList<>();
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                if (!(e instanceof net.minecraft.world.entity.Mob m) || !m.isAlive() || m.isNoAi()) continue;
                java.util.Set<String> tags = null;
                for (String t : Mc.tags(e)) {
                    if (!t.startsWith("almighty.c")) continue;
                    if (tags == null) tags = new java.util.HashSet<>();
                    tags.add(t);
                }
                if (tags != null) out.add(new GmMob(tags, level, net.minecraft.core.SectionPos.blockToSectionCoord(e.getX()),
                        net.minecraft.core.SectionPos.blockToSectionCoord(e.getZ())));
            }
        }
        gmMobsTick = tick;
        gmMobs = out;
        return out;
    }

    /**
     * F9 (design 3.5): the caps on live mobs the GM summoned, counted from the summon tags (loaded mobs with AI):
     * {@code live_mobs} for one requester's requests (the agent's own, unasked, count as its), and
     * {@code live_mobs_area} for anyone's within the 4×4 chunks around where each command summons (its own place and
     * dimension, not the caller's). Over: 429 {@code limit} with the alternative ({@code try}: fewer, or NoAI ones,
     * which do not count). The caps are the rights table's {@code live} rows for this subject (E2.5: the profile's
     * {@code [limits]}, the most specific {@code who}). Server thread; only for calls that summon mobs below the owner.
     */
    public void liveCaps(java.util.UUID requester, String agent,
                  java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, net.minecraft.commands.CommandSourceStack source) throws RpcException {
        long adding = 0;
        for (var e : effects) adding += e.liveSummons();
        if (adding <= 0) return;
        Integer perPlayer = null, perArea = null;
        for (var h : gm.gate().amounts(agent, requester).values()) {
            if (!h.type().equals("live")) continue;
            int n = (int) Math.min(Integer.MAX_VALUE, h.n());
            if (h.counter().equals("live_mobs")) perPlayer = n;
            else if (h.counter().equals("live_mobs_area")) perArea = n;
        }
        if (perPlayer == null && perArea == null) return;
        java.util.List<GmMob> mobs = gmMobs();
        if (perPlayer != null) {
            java.util.Set<String> mine = gm.journal().summonTags(requester, agent);
            long ofMine = 0;
            for (GmMob m : mobs) if (!java.util.Collections.disjoint(m.tags(), mine)) ofMine++;
            if (ofMine + adding > perPlayer) throw liveRefusal(perPlayer, ofMine, adding, "for one player's requests");
        }
        if (perArea != null) {
            for (var e : effects) {
                if (e.liveSummons() <= 0) continue;
                net.minecraft.server.level.ServerLevel level = source.getLevel();
                for (net.minecraft.server.level.ServerLevel l : server.getAllLevels()) if (ua.zentix.almighty.world.Dims.id(l).equals(e.dim())) level = l;
                double x = source.getPosition().x, z = source.getPosition().z;
                if (!e.places().isEmpty()) {
                    x = e.places().get(0)[0];
                    z = e.places().get(0)[2];
                }
                int cx = net.minecraft.core.SectionPos.blockToSectionCoord(x), cz = net.minecraft.core.SectionPos.blockToSectionCoord(z);
                long inArea = 0;
                // Any GM summon counts here (also changes that left the journal's index).
                for (GmMob m : mobs) if (m.level() == level && Math.abs(m.cx() - cx) < 2 && Math.abs(m.cz() - cz) < 2) inArea++;
                if (inArea + e.liveSummons() > perArea) throw liveRefusal(perArea, inArea, e.liveSummons(), "in this area (4×4 chunks)");
            }
        }
        // This call will summon: the next one scans again (a summoning call is itself bounded by the summons limit).
        gmMobsTick = Integer.MIN_VALUE;
    }

    private static RpcException liveRefusal(int cap, long live, long adding, String where) {
        long room = Math.max(0, cap - live);
        RpcException e = new RpcException(429, "limit", cap + " live mobs the game master summoned " + where + " is this server's limit ("
                + live + " alive; this call adds " + adding + ")");
        e.detail("limit", new com.google.gson.JsonPrimitive(cap));
        e.detail("used", new com.google.gson.JsonPrimitive(live));
        e.detail("needs", new com.google.gson.JsonPrimitive(adding));
        e.detail("try", new com.google.gson.JsonPrimitive((room > 0 ? "summon at most " + room + " more here, " : "")
                + "or summon them with {NoAI:1b} (they stand still and do not count), or remove some first"));
        return e;
    }

    /** Whether the world's profile gives {@code kind} to the player's role (any thread: the last profile read). */
    public boolean profileHolds(java.util.UUID id, String kind) {
        ua.zentix.almighty.policy.Role role = Nodes.role(id);
        if (role == ua.zentix.almighty.policy.Role.OWNER) return true;
        var held = gm.profiles().active().kinds(role.id());
        return held.contains(kind) || held.contains("*");
    }

    /** The lowest role whose {@code max_level} in {@code profile} reaches {@code level}; the owner when none does. */
    private static ua.zentix.almighty.policy.Role lowestLevel(ua.zentix.almighty.policy.Profiles.Profile profile, int level) {
        for (ua.zentix.almighty.policy.Role r : ua.zentix.almighty.policy.Role.values()) {
            if (r == ua.zentix.almighty.policy.Role.OWNER) break;
            var k = profile.roles().get(r.id());
            if (k != null && k.maxLevel() >= level) return r;
        }
        return ua.zentix.almighty.policy.Role.OWNER;
    }

    /** Whether a role up to a builder holds {@code kind} in the world's profile: the bound of what a click may give. */
    private static boolean profileHeldUpToBuilder(ua.zentix.almighty.policy.Profiles.Profile profile, String kind) {
        for (ua.zentix.almighty.policy.Role r : ua.zentix.almighty.policy.Role.values()) {
            if (r.compareTo(ua.zentix.almighty.policy.Role.BUILDER) > 0) return false;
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
    public String botCommand(String agent, java.util.UUID requester, net.minecraft.commands.CommandSourceStack source, String command) {
        // The console's and in-process callers' bots act with the owner's rights (Bots.refusal).
        if (agent == null || ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent)) return null;
        var subject = gm.gate().subject(agent, requester);
        if (subject.role() == ua.zentix.almighty.policy.Role.OWNER) return null;
        try {
            ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(server), server, source, command, gm.effects().table())
                    .within(gm.gate().contentLifted(subject));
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
    public String botItem(String agent, java.util.UUID requester, net.minecraft.server.level.ServerPlayer bot, net.minecraft.world.item.ItemStack stack) {
        // The console's and in-process callers' bots act with the owner's rights (Bots.refusal).
        if (agent == null || ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent)) return null;
        var subject = gm.gate().subject(agent, requester);
        if (subject.role() == ua.zentix.almighty.policy.Role.OWNER) return null;
        var give = gm.effects().table().lookup(java.util.List.of("give"));
        String kind = give == null ? "self.items" : give.entry().kind(EffectTable.Target.NONE);
        var pos = bot.blockPosition();
        String why = gm.gate().actorRefusal(agent, requester, kind, ua.zentix.almighty.policy.Node.BOTS, ua.zentix.almighty.world.Dims.id(Mc.level(bot)),
                new int[]{pos.getX(), pos.getY(), pos.getZ()});
        // A zone closed to commands is closed to what stands in for one.
        if (why == null) why = gm.gate().actorRefusal(agent, requester, null, ua.zentix.almighty.policy.Node.COMMAND, ua.zentix.almighty.world.Dims.id(Mc.level(bot)),
                new int[]{pos.getX(), pos.getY(), pos.getZ()});
        if (why != null) return why;
        // As in a rule: nobody can be asked while the step runs.
        java.util.Set<String> first = gm.gate().asks().confirmFirst();
        if (first.contains(kind) || first.contains("give")) return "the owner wants items confirmed each time (confirm_first): give it with a command, which asks";
        try {
            String id = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            var takes = ua.zentix.almighty.policy.ContentLimits.given(server, id, stack).within(gm.gate().contentLifted(subject));
            gm.gate().charge(agent, requester, takes);
            return null;
        } catch (RpcException e) {
            return e.getMessage();
        }
    }

    /** Whether a command stores its result ({@code execute store}), read on its parse (#591), not its text. */
    private boolean stores(String command) {
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        var parsed = dispatcher.parse(ua.zentix.almighty.policy.CommandWalk.unslash(command), server.createCommandSourceStack());
        return ua.zentix.almighty.policy.CommandWalk.literals(dispatcher, parsed).contains("store");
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
    public java.util.List<Effect> effects(ua.zentix.almighty.bridge.Caller caller, String method, JsonObject params,
                                          java.util.List<Effect> known) {
        if (!method.equals("command") && !method.equals("function")) return known;
        java.util.List<String> lines = Confirmations.commands(method, params).stream()
                .filter(l -> ua.zentix.almighty.policy.FunctionLines.command(l) != null).toList();
        if (known != null && known.size() >= lines.size()) return known;
        java.util.List<String> some = lines.subList(0, Math.min(MAX_READ, lines.size()));
        java.util.concurrent.atomic.AtomicBoolean late = new java.util.concurrent.atomic.AtomicBoolean();
        CompletableFuture<java.util.List<Effect>> read = gm.onMain(() -> {
            if (late.get()) return known;
            var ticket = gm.gate().rights(caller, params).ticket();
            java.util.UUID requester = ticket == null ? null : ticket.player();
            var source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, new ua.zentix.almighty.bridge.Args(params, caller),
                    who(requester, ticket == null ? null : ticket.name(), some));
            java.util.List<Effect> out = gm.effects().read(source, some, requester);
            if (method.equals("function")) for (int i = 1; i < out.size(); i++) out.set(i, out.get(i).asWritten());
            return out;
        });
        try {
            return read.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            return known;
        } catch (java.util.concurrent.TimeoutException e) {
            late.set(true);
            return known;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return known;
        }
    }

    /** Put a question to whoever decides it; one waiting for a player's answer chimes so it is not lost in busy chat (P25). */
    public void prompt(Confirmations.Pending p) {
        gm.decisions().prompt(p);
        if (p.kind == Confirmations.Kind.REQUESTER) server.execute(() -> {
            var who = ua.zentix.almighty.policy.Logins.player(server, p.confirmer);
            if (who != null) ua.zentix.almighty.feed.Status.chime(who, true);
        });
    }

    /**
     * The owner's {@code [safety] confirm_first} (ADR-4, E1.5): a request whose effects include a listed kind (or, as
     * written before kinds, a listed command name) waits for its requester's yes to the exact call; owners and unasked
     * calls are not asked, and the confirmed call itself runs. Server thread, in the task that then runs it.
     */
    private void confirmFirst(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                              java.util.List<ua.zentix.almighty.policy.effect.Effect> list, boolean mayAsk) throws RpcException {
        java.util.Set<String> first = gm.gate().asks().confirmFirst();
        if (first.isEmpty() || r.ticket() == null || Nodes.role(r.ticket().player()) == ua.zentix.almighty.policy.Role.OWNER) return;
        String listed = ua.zentix.almighty.policy.effect.Effects.listed(first, list);
        if (listed == null) return;
        // The confirmed call itself: the requester's own yes, or an owner's or admin's [Allow] on an ask (that run carries
        // the decider's ticket; the decider read the facts and the exact call, as the requester would have).
        Confirmations.Pending running = Confirmations.running();
        if (running != null && method.equals(running.method)
                && (running.kind == Confirmations.Kind.ADMIN || r.ticket().player().equals(running.requester))) return;
        if (ua.zentix.almighty.policy.Logins.player(server, r.ticket().player()) == null) {
            throw ua.zentix.almighty.act.Absent.away(r.ticket().name(), "\"" + listed + "\" waits for their yes (confirm_first), which nobody else gives for them");
        }
        if (!mayAsk) throw RpcException.conflict("Not run: \"" + listed + "\" waits for the player's yes (confirm_first) and a function asks only for its first line; send it as a call of its own");
        Confirmations.Pending p = gm.decisions().confirmations().ask(Confirmations.Kind.REQUESTER, caller, method, params, r.ticket().player(),
                ua.zentix.almighty.policy.Node.COMMAND, r.ticket().player(), r.ticket().name(), null, list);
        // What undo covers, from the effects read: the requester's [Undo] reverts block writes, so the question says so
        // only for those (no destroy mode, whose drops stay; no execute store, which writes what the journal does not keep).
        // A function is decided line by line, so its first line's effects say nothing of the rest: no claim for it.
        if (method.equals("command") && !list.isEmpty() && list.stream().allMatch(e -> "blocks".equals(e.kind()) && e.also().isEmpty() && !e.path().contains("destroy")
                && !stores(e.command()))) p.undo = Confirmations.Undo.REVERTIBLE;
        prompt(p);
        throw Confirmations.waiting(p, r.ticket().name());
    }

    /**
     * Principle 5 (E3.9, ADR-2): what undo cannot restore on others or the world is the owner's to decide. One question
     * to the first owner online, whose yes runs this very call; with no owner online, a refusal that names them and says
     * they are not online now, the ask kept in their inbox and the player told ({@link OwnerAsks#ownerDecidesOffline}).
     */
    private void askOwner(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                          ua.zentix.almighty.policy.effect.Decide.Decision d, java.util.List<ua.zentix.almighty.policy.effect.Effect> list) throws RpcException {
        java.util.UUID owner = null;
        String ownerName = null;
        for (java.util.UUID id : gm.policies().current().owners()) {
            var p = ua.zentix.almighty.policy.Logins.player(server, id);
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
                ua.zentix.almighty.policy.Node.COMMAND, r.ticket() == null ? null : r.ticket().player(),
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
            DenyList.commands(ua.zentix.almighty.platform.CommandTree.of(server), server.createCommandSourceStack(), method, params);
            return null;
        });
        try {
            checked.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
        } catch (java.util.concurrent.TimeoutException e) {
            checked.cancel(false);
            throw new RpcException(503, "busy", "The server did not read the commands in time; nothing ran. Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RpcException(503, "busy", "Interrupted before the commands were read; nothing ran.");
        }
    }

    /**
     * Content limits for commands (feedback F2), server thread, before anything runs: below owner, every command (or
     * function line, macros filled in) is parsed with the source it will run with and refused if it names a
     * never-built block, block data, a never-given or component item, a never-summoned entity or such NBT
     * ({@link ua.zentix.almighty.policy.ContentLimits#check}); returns what the call takes from the hourly quotas,
     * charged with {@link Gate#charge} just before it runs. Owners and in-process calls: nothing.
     */
    public ua.zentix.almighty.policy.ContentLimits.Amounts commandContent(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r,
            String method, JsonObject params, ua.zentix.almighty.act.CommandRunner.As as) throws RpcException {
        if (caller.agent() == null || r == null || r.owner()) {
            return ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        }
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server,
                new ua.zentix.almighty.bridge.Args(params, caller), as);
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        // E2.6: a content kind a row of the rights table grants these rights is not refused (none by default).
        var held = gm.gate().contentLifted(r);
        ua.zentix.almighty.policy.ContentLimits.Amounts total = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        for (String c : Confirmations.commands(method, params)) {
            String t = ua.zentix.almighty.policy.FunctionLines.command(c);
            if (t == null) continue;
            total = total.plus(ua.zentix.almighty.policy.ContentLimits.check(dispatcher, server, source, t, gm.effects().table()).within(held));
        }
        return total;
    }

    /**
     * Zones for commands (plan 4.7), server thread, before anything runs: below owner, each command (or function
     * line) is checked where it runs and, while any zone denies build or command, at every coordinate it names
     * ({@link ua.zentix.almighty.policy.CommandZones}).
     */
    /** Commands that move their source (aliases are named by their target: {@code tp} is {@code teleport}). */
    private static final java.util.Set<String> MOVES = java.util.Set.of("teleport", "spreadplayers", "ride", "spectate");

    public void commandZone(ua.zentix.almighty.bridge.Args a, ua.zentix.almighty.act.CommandRunner.As as, boolean function) throws RpcException {
        if (a.caller().agent() == null || gm.gate().rights(a.caller(), a.raw()).owner()) return;
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, a, as);
        // Claims too (rights audit M6): a command's block edits below owner go only where the requester may build
        // (unasked: unclaimed only), as a build's do.
        // A row lifting others.claims for these rights (G30) leaves claims out of it.
        var subject = Gate.subject(gm.gate().rights(a.caller(), a.raw()));
        boolean claimed = gm.claims().active() && !gm.claimRights().lifted(subject);
        java.util.UUID requester = a.caller().requester();
        ua.zentix.almighty.policy.CommandZones.Check check = (node, dim, lo, hi) -> {
            gm.gate().zone(a.caller(), a.raw(), node, dim, lo, hi);
            if (claimed && node == ua.zentix.almighty.policy.Node.BUILD) {
                // The dimension the write lands in (execute in), not the caller's.
                String refusal = gm.claimRights().refusal(subject, requester, ua.zentix.almighty.world.Dims.level(server, dim), lo[0], lo[2], hi[0], hi[2]);
                if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
            }
        };
        if (!gm.policies().current().guardsPlaces() && !claimed) {
            // Nothing guards places: only the source position matters (a zone may still deny other nodes there).
            net.minecraft.world.phys.Vec3 v = source.getPosition();
            int[] p = {(int) Math.floor(v.x), (int) Math.floor(v.y), (int) Math.floor(v.z)};
            check.zone(ua.zentix.almighty.policy.Node.COMMAND, ua.zentix.almighty.world.Dims.id(source.getLevel()), p, p);
            return;
        }
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        // Each command of a request starts from where the requester is when it runs, but all are checked from where
        // they are now: after a command that moves them, relative places are refused (send them in a later call).
        boolean moved = false;
        for (String line : a.strings(function ? "lines" : "commands")) {
            String t = line.strip();
            if (!function) {
                // Read on vanilla's parse: a place written relative (~ or ^) anywhere in the line, and whether the
                // command that finally runs (aliases and execute … run resolved) moves its source.
                var parsed = dispatcher.parse(ua.zentix.almighty.policy.CommandWalk.unslash(t), ua.zentix.almighty.policy.CommandWalk.full(source));
                if (ua.zentix.almighty.policy.CommandWalk.complete(parsed)) {
                    boolean[] relative = {false};
                    ua.zentix.almighty.policy.CommandWalk.read(dispatcher, parsed, new ua.zentix.almighty.policy.CommandWalk.Reader() {
                        @Override
                        public void argument(String name, Object value, com.mojang.brigadier.context.StringRange range, boolean inExecute) {
                            if (value instanceof net.minecraft.commands.arguments.coordinates.Coordinates c
                                    && (c.isXRelative() || c.isYRelative() || c.isZRelative())) relative[0] = true;
                        }
                    });
                    if (moved && relative[0]) {
                        throw new RpcException(403, "policy", "Not run: a command with relative places after one that moves you, while zones or"
                                + " claims protect places; send it in a separate call");
                    }
                    java.util.List<String> path = ua.zentix.almighty.policy.CommandWalk.path(dispatcher, parsed);
                    if (!path.isEmpty() && MOVES.contains(path.get(0))) moved = true;
                }
            }
            if (function && ua.zentix.almighty.policy.FunctionLines.command(t) == null) continue;
            if (function) {
                String why = ua.zentix.almighty.policy.CommandZones.unchecked(t);
                if (why != null) throw new RpcException(403, "policy", "Not run: " + why + ", and zones or claims protect places on this server");
            }
            ua.zentix.almighty.policy.CommandZones.check(dispatcher, source, t, check);
            // G95: what it acts on beyond blocks (entities it targets, where it summons) is checked against claims too,
            // for the kinds that change what is there (the effect tables' claims), as a GM bot's act on the same entity is; going
            // somewhere is not (claim mods let people in).
            if (claimed) {
                for (var e : gm.effects().read(source, java.util.List.of(t), requester)) {
                    java.util.List<ua.zentix.almighty.policy.effect.Effect.At> at = new java.util.ArrayList<>();
                    if (!gm.effects().table().claimed(e.kinds())) {
                        // G122: a command that only reads still meets the claim where it names a container (data get
                        // block; an execute condition's place is not among its places): what someone keeps in a claimed
                        // chest is theirs to show.
                        net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.world.Dims.level(server, e.dim());
                        for (int[] p : e.places()) {
                            var chunk = level.getChunkSource().getChunkNow(p[0] >> 4, p[2] >> 4);
                            if (chunk != null && chunk.getBlockEntity(new net.minecraft.core.BlockPos(p[0], p[1], p[2])) instanceof net.minecraft.world.Container) {
                                at.add(new ua.zentix.almighty.policy.effect.Effect.At(e.dim(), p[0], p[1], p[2]));
                            }
                        }
                        if (at.isEmpty()) continue;
                    } else {
                        // Its own places (where it summons, sets off) in the dimension it runs in, its targets where they stand.
                        at.addAll(e.targetPlaces());
                        for (int[] p : e.places()) at.add(new ua.zentix.almighty.policy.effect.Effect.At(e.dim(), p[0], p[1], p[2]));
                    }
                    for (var p : at) {
                        String refusal = gm.claimRights().refusal(subject, requester, ua.zentix.almighty.world.Dims.level(server, p.dim()), p.x(), p.z(), p.x(), p.z());
                        if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
                    }
                }
            }
        }
    }
}
