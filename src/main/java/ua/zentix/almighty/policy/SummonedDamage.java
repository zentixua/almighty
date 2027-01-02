package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TraceableEntity;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.policy.effect.Whose;
import ua.zentix.almighty.world.Dims;

import java.util.UUID;

/** Harm by what a game master's change summoned, decided as its requester's own blow. */
public final class SummonedDamage {
    private final GmServer gm;

    public SummonedDamage(GmServer gm) {
        this.gm = gm;
    }

    /**
     * The change behind damage whose source carries no change tag, or 0: the change that summoned the owner of what
     * hit (a summoned evoker's vex, a summoned skeleton's arrow). A mob the GM only moved, rewrote or angered is not its
     * blow: undo reverts only what the GM's own operations recorded, and so does attribution. An untagged blast is
     * nobody's. Only for victims that are someone's (others' players and pets): a mob's fight with a mob costs nothing
     * more. Server thread.
     */
    public long attributed(LivingEntity victim, DamageSource source) {
        if (!(victim instanceof ServerPlayer) && !(victim instanceof OwnableEntity)) return 0;
        for (Entity e : new Entity[] {source.getEntity(), source.getDirectEntity()}) {
            if (e == null || e instanceof ServerPlayer) continue;
            Entity owner = e instanceof OwnableEntity o ? o.getOwner()
                    : e instanceof TraceableEntity t ? t.getOwner() : null;
            if (owner != null && !(owner instanceof ServerPlayer)) {
                long id = Journal.changeOf(owner);
                if (id > 0) return id;
            }
        }
        return 0;
    }

    /**
     * Damage by what change {@code change} summoned (its mob, their arrow, its TNT) on {@code victim}, decided
     * as that change's requester's blow: on another player or what is theirs it is others.harm through the rights table,
     * and harm undo cannot bring back is the owner's first (the event cannot wait, so below the owner it is
     * refused unless the profile lifts it). Null to let it through. Server thread.
     */
    public String refusal(LivingEntity victim, long change) {
        JsonObject meta = gm.journal().describe(change);
        if (meta == null || !meta.has("agent")) return null;
        String agent = meta.get("agent").getAsString();
        if (Agents.RESERVED.equals(agent)) return null;
        UUID requester = meta.has("requester") ? UUID.fromString(meta.get("requester").getAsString()) : null;
        if (!Whose.of(victim, requester, gm.bots()::isBotName).others()) return null;
        String dim = Dims.id((ServerLevel) victim.level());
        BlockPos p = victim.blockPosition();
        // As it was when it summoned them: the mind may be closed since, or its name another's.
        if (ua.zentix.almighty.platform.JsonFields.strings(meta.get("dropped")).contains("others.harm")) return ua.zentix.almighty.policy.effect.EffectDecisions.droppedWords("others.harm");
        Doer by = new Doer(agent, requester, null, java.util.Set.copyOf(ua.zentix.almighty.platform.JsonFields.strings(meta.get("via"))));
        String why = gm.gate().actorRefusal(by, "others.harm", Node.COMMAND, dim, new int[]{p.getX(), p.getY(), p.getZ()});
        if (why == null) why = gm.gate().unrestorableRefusal(by, "others.harm");
        return why;
    }
}
