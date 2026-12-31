package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.SleepStatus;
import org.spongepowered.asm.mixin.Mixin;
import ua.zentix.almighty.bot.BotPlayer;

import java.util.List;

/**
 * People sleep the night through without waiting for a bot to go to bed: one that is up is not counted among the players who
 * must sleep, as a spectator is not; one in a bed counts as it does. A mixin because vanilla counts the level's players itself
 * and no loader event asks who is among them.
 */
@Mixin(SleepStatus.class)
abstract class SleepStatusMixin {
    @WrapMethod(method = "update")
    private boolean almighty$botsUp(List<ServerPlayer> players, Operation<Boolean> original) {
        return original.call(players.stream().filter(p -> !(p instanceof BotPlayer) || p.isSleeping()).toList());
    }
}
