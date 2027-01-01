package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import ua.zentix.almighty.engine.utils.Sight;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code walk_to} with {@code reach}: to the nearest place from which a block, or a point on one, can be clicked. It ends with the crosshair
 * on it, so a click with the same {@code at} lands; a bot that can click it already stays where it is.
 */
final class Reach implements Steps.Walking {
    /** Places tried: where it comes to rest somebody may stand in the line. */
    static final int PLACES = 4;

    private final Steps.Target point;
    private final boolean sprint;
    private final int maxTicks;
    private final Set<BlockPos> not = new HashSet<>();
    private Approach approach;
    private Sight sight;
    private Level level;
    private boolean moved;
    private int ticks;

    Reach(Steps.Target point, boolean sprint, int maxTicks) {
        this.point = point;
        this.sprint = sprint;
        this.maxTicks = maxTicks;
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (level == null) {
            level = p.level();
            if (!p.isPassenger()) bot.controls.steer(p, Set.of());
        }
        if (p.isDeadOrDying()) return end(bot, p, out, "the bot died");
        if (p.level() != level) return end(bot, p, out, "the bot is in another dimension");
        if (++ticks > maxTicks) return end(bot, p, out, "did not arrive within " + maxTicks + " ticks");
        if (approach == null) {
            BlockPos at = point.block() != null ? point.block() : BlockPos.containing(point.point());
            if (!Approach.near(p, at)) {
                if (moved) return end(bot, p, out, "the ground there does not load");
                sight = null;
            } else {
                JsonObject aim = new JsonObject();
                if (Aim.at(bot, p, point, Aim.Click.ATTACK, aim)) return end(bot, p, out, null);
                if (sight != null) not.add(p.blockPosition());
                List<Sight.Spot> spots = Aim.spots(p, point);
                if (spots.isEmpty() || not.size() >= PLACES) return end(bot, p, out, aim.get("ignored").getAsString());
                sight = Approach.sight(p, spots, false, null);
                for (BlockPos tried : not) sight = sight.without(tried);
            }
            approach = new Approach(point.point(), sprint, maxTicks - ticks);
        }
        String why = approach.tick(bot, p, sight);
        if (why == null) return false;
        moved |= sight == null;
        approach = null;
        return !why.isEmpty() && end(bot, p, out, why);
    }

    private boolean end(Bot bot, ServerPlayer p, JsonObject out, String why) {
        cancel(bot, p);
        return WalkTo.end(p, out, why, point.point().distanceTo(p.position()), Math.min(ticks, maxTicks));
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        if (approach != null) approach.cancel(bot, p);
        else if (!p.isPassenger()) bot.controls.steer(p, Set.of());
    }
}
