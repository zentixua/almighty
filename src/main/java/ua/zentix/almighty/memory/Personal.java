package ua.zentix.almighty.memory;

import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.List;

/**
 * Whether an act the GM did for a player is personal (an item, an effect, their own teleport): the memory's action log
 * shows it to that player alone ({@code GmServer.remember}). A privacy label, never a decision: rights are decided by
 * effect ({@code EffectDecisions.decide}), and the label reads the effects that decision read from vanilla's parse.
 */
public final class Personal {
    private Personal() {
    }

    /**
     * Whether a call's commands act only on their requester: each one's targets are the requester's own (themself,
     * their pet or vehicle) and nobody or nothing else, with a kind of the requester's own ({@code self.*}) or a reply to them
     * ({@code chat.reply}: a title or sound for them alone). No effects (not a command call, or none read): not personal.
     */
    public static boolean personal(List<Effect> effects) {
        if (effects == null || effects.isEmpty()) return false;
        for (Effect e : effects) if (!personal(e)) return false;
        return true;
    }

    /** One command's share of {@link #personal(List)}: it acts on its requester alone. */
    public static boolean personal(Effect e) {
        if (!e.parsed() || e.refusal() != null || e.unknownTargets() || e.target() != EffectTable.Target.SELF || !e.others().isEmpty()) return false;
        for (String k : e.kinds()) if (!k.startsWith("self.") && !k.equals("chat.reply")) return false;
        // The target class is the widest seen (the requester's own outranks a mob): any other entity or player a
        // selector or an execute matched makes it no longer theirs alone.
        for (Effect.Arg a : e.args().values()) {
            if (a.who() != null && (a.who().entities() > 0 || a.who().others() > 0 || !a.who().players().isEmpty())) return false;
        }
        return true;
    }
}
