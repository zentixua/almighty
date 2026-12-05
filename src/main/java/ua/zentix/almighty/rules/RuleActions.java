package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

/**
 * What a declarative rule does in the world, checked as its creator ({@link Guard}): telling a stopped player, waking the
 * creator's agent, recording its writes in the rule's change, and the creator's rights for cancel, say and command.
 */
public final class RuleActions implements Guard {
    private final GmServer gm;

    public RuleActions(GmServer gm) {
        this.gm = gm;
    }

    /** G22: when each player was last told that a rule stopped them (player and rule), at most once a minute. */
    private final java.util.Map<String, Long> canceledTold = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether {@code player} was told within the minute that rule {@code rule} stopped them (G22; tests). */
    public boolean toldCanceled(java.util.UUID player, String rule) {
        return canceledTold.containsKey(player + "\u0000" + rule);
    }

    /** G22 (principle 7): the player a rule stopped hears which rule and whose, at most once a minute per rule. */
    @Override
    public void canceled(ua.zentix.almighty.rules.Declarative.Creator c, Object event, String rule) {
        if (!ua.zentix.almighty.platform.Platform.present()) return;
        var who = ua.zentix.almighty.platform.Platform.get().events().player(event);
        if (!(who instanceof net.minecraft.server.level.ServerPlayer p) || gm.bots().of(p) != null) return;
        long now = System.currentTimeMillis();
        String key = p.getUUID() + "\u0000" + rule;
        Long last = canceledTold.get(key);
        if (last != null && now - last < 60_000) return;
        canceledTold.put(key, now);
        if (canceledTold.size() > 4096) canceledTold.entrySet().removeIf(e -> now - e.getValue() >= 60_000);
        p.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.rule.canceled",
                ua.zentix.almighty.feed.GmMessages.language(p), rule, c.describe()));
    }

    /**
     * E5.3: a wake is a note to the mind that made the rule (gm-sessions C4: on its inbox {@code mind/<m>}, origin
     * {@code note}, the rule as its source), which the host hands it as a scheduled run; a rule an agent made (not a mind)
     * wakes it through the {@code system} stream ({@code wake}), which it reads with {@code events}. The rule's fields
     * travel with the note (who and where), as emit's do.
     */
    @Override
    public void wake(ua.zentix.almighty.rules.Declarative.Creator c, String rule, String note, String key, JsonObject fields, int used,
                     int perHour) {
        String event = fields == null ? "" : fields.toString();
        String text = note + "\nEvent: " + ua.zentix.almighty.platform.PlainText.clip(event, 1501);
        String root = c.scope() == null ? null : ua.zentix.almighty.scope.ScopePaths.root(c.scope());
        String mind = root != null && root.startsWith("mind:") ? root.substring(5) : null;
        JsonObject e = new JsonObject();
        e.addProperty("type", "wake");
        e.addProperty("rule", rule);
        e.addProperty("text", text);
        e.addProperty("wakes_this_hour", used);
        e.addProperty("wakes_per_hour", perHour);
        if (mind != null && gm.minds().isLive(mind)) {
            e.addProperty("origin", "note");
            long seq = gm.streams().append("mind/" + mind, ua.zentix.almighty.stream.Streams.Source.rule(rule), e);
            gm.minds().noted(mind, seq);
            return;
        }
        e.addProperty("agent", c.agent() != null ? c.agent() : GmConfig.FEED_DEFAULT_AGENT.get());
        gm.streams().append("system", ua.zentix.almighty.stream.Streams.Source.rule(rule), e);
    }

    /** E3.5: every fire, a script's included, writes into the rule's minute change (stability M9). */
    @Override
    public <T> T recorded(ua.zentix.almighty.rules.Declarative.Creator c, String rule, java.util.function.Supplier<T> work) {
        return Journal.with(gm.ruleChange(c, rule), work::get);
    }

    @Override
    public boolean owner(ua.zentix.almighty.rules.Declarative.Creator c) {
        return c.agent() == null || gm.gate().role(c.agent(), c.player(), c.mind()) == ua.zentix.almighty.policy.Role.OWNER;
    }

    @Override
    public String lacks(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Node node) {
        return gm.gate().holds(c.agent(), c.player(), node, c.mind()) ? null : "no " + node.key() + " any more";
    }

    /** The event's place: a block event's position, else its entity's; null for an event without one. */
    private Object[] place(Object e) {
        ua.zentix.almighty.platform.GameEvents.Place at = ua.zentix.almighty.platform.Platform.get().events().place(e);
        return at == null ? null : new Object[]{at.level(), at.pos()};
    }

    @Override
    public String cancel(ua.zentix.almighty.rules.Declarative.Creator c, Object e) {
        if (owner(c)) return null;
        Object[] at = place(e);
        if (at == null) return lacks(c, ua.zentix.almighty.policy.Node.RULES_EVERYWHERE) == null ? null
                : "this event has no place in the world; a server-wide cancel needs " + ua.zentix.almighty.policy.Node.RULES_EVERYWHERE.key();
        if (!gm.gate().holds(c.agent(), c.player(), ua.zentix.almighty.policy.Node.BUILD, c.mind())) return c.describe() + " may not build";
        net.minecraft.server.level.ServerLevel level = (net.minecraft.server.level.ServerLevel) at[0];
        net.minecraft.core.BlockPos pos = (net.minecraft.core.BlockPos) at[1];
        int[] p = {pos.getX(), pos.getY(), pos.getZ()};
        String zone = gm.gate().zoneDenies(gm.gate().role(c.agent(), c.player(), c.mind()), c.agent(), ua.zentix.almighty.policy.Node.BUILD,
                ua.zentix.almighty.world.Dims.id(level), p, p);
        if (zone != null) return zone;
        return gm.claimRefusal(gm.creator(c, gm.gate().role(c.agent(), c.player(), c.mind())), c.player(), level, p[0], p[2], p[0], p[2]);
    }

    @Override
    public void say(ua.zentix.almighty.rules.Declarative.Creator c, String rule, String text, String to, String style) throws RpcException {
        // Only a chat line to the creator themself is a reply; anyone else, or a title, speaks to all.
        boolean all = ua.zentix.almighty.rules.Declarative.speaksToAll(to, style, c);
        if (!owner(c)) {
            String forged = ua.zentix.almighty.policy.Forgery.text(text);
            if (forged != null) throw new RpcException(403, "policy", "Rule text: " + forged);
            ua.zentix.almighty.policy.Node node = all ? ua.zentix.almighty.policy.Node.SPEAK_ALL : ua.zentix.almighty.policy.Node.SPEAK_REPLY;
            if (!gm.gate().holds(c.agent(), c.player(), node, c.mind())) throw new RpcException(403, "policy", c.describe() + " may not " + node.description());
        }
        // One delivery through say's own path (C6): its line is on the readers' to/<p> streams, the rule its source.
        JsonObject d = new JsonObject();
        d.addProperty("to", to == null ? "to/@all" : "to/" + to);
        d.addProperty("text", text);
        d.addProperty("style", style == null ? "chat" : style);
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        list.add(d);
        p.add("deliveries", list);
        var parsed = ua.zentix.almighty.act.Deliveries.parse(new ua.zentix.almighty.bridge.Args(p));
        ua.zentix.almighty.act.Deliveries.deliver(gm, ua.zentix.almighty.bridge.Caller.INTERNAL, p, parsed,
                ua.zentix.almighty.stream.Streams.Source.rule(rule));
    }

    @Override
    public void command(ua.zentix.almighty.rules.Declarative.Creator c, Object e, String command, String rule) throws RpcException {
        Object[] at = place(e);
        if (at == null) {
            // A player event's commands run where the player stands (checked there); only a cancel ignores it.
            ua.zentix.almighty.platform.GameEvents.Place actor = ua.zentix.almighty.platform.Platform.get().events().actor(e);
            if (actor != null) at = new Object[]{actor.level(), actor.pos()};
        }
        net.minecraft.server.level.ServerLevel level = at == null ? gm.server().overworld() : (net.minecraft.server.level.ServerLevel) at[0];
        net.minecraft.world.phys.Vec3 pos = net.minecraft.world.phys.Vec3.atBottomCenterOf(at == null ? Mc.spawnPos(level) : (net.minecraft.core.BlockPos) at[1]);
        ua.zentix.almighty.policy.Role role = c.agent() == null ? ua.zentix.almighty.policy.Role.OWNER : gm.gate().role(c.agent(), c.player(), c.mind());
        // The owner's rule: as the GM, or as the owner's own player at level 4 while they are online. Below the
        // owner the decision by effect picks the source and level (decideRule).
        ua.zentix.almighty.act.CommandRunner.As as = c.player() == null || gm.server().getPlayerList().getPlayer(c.player()) == null
                ? ua.zentix.almighty.act.CommandRunner.As.GM : new ua.zentix.almighty.act.CommandRunner.As(4, gm.server().getPlayerList().getPlayer(c.player()));
        if (role != ua.zentix.almighty.policy.Role.OWNER) {
            // The filled command, not only the template: plain-name fills could still complete a forged prefix.
            String forged = ua.zentix.almighty.policy.Forgery.refusal(gm.server().getCommands().getDispatcher(),
                    ua.zentix.almighty.act.CommandRunner.sourceFor(gm.server(), level, pos, as), command);
            if (forged != null) throw new RpcException(403, "policy", forged);
            // E1.2, E1.3 (every world): by effect the filled command is decided as the creator's own request (allowance
            // by kind, the role's level under the ceiling, content limits), its zones and claims checked, its amounts
            // and owner limits charged; it runs at the decided level.
            ua.zentix.almighty.policy.effect.EffectDecisions.RuleDecision d = gm.effectDecisions().decideRule(c, role, level, pos, command);
            net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(gm.server(), level, pos, d.as());
            gm.effectDecisions().ruleZones(c, role, source, command);
            gm.effectDecisions().liveCaps(c.player(), c.agent(), d.effects(), source);
            gm.gate().charge(c.agent(), c.player(), d.takes(), d.explosions(), d.size());
            final ua.zentix.almighty.act.CommandRunner.As decided = d.as();
            Journal.with(gm.ruleChange(c, rule), () -> {
                ua.zentix.almighty.act.CommandRunner.runAs(gm.server(), level, pos, java.util.List.of(command), decided);
                return null;
            });
            return;
        }
        // Stability M9: the rule's block writes are journaled like a call's, so `changes` lists them and
        // `undo {change}` reverts them. A change collects one rule's writes for up to a minute (a rule may
        // fire every tick; one change per fire would push agents' own changes out of the index).
        final ua.zentix.almighty.act.CommandRunner.As runAs = as;
        Journal.with(gm.ruleChange(c, rule), () -> {
            ua.zentix.almighty.act.CommandRunner.runAs(gm.server(), level, pos, java.util.List.of(command), runAs);
            return null;
        });
    }
}
