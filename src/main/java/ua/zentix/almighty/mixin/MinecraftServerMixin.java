package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.bot.BotPlayer;

import java.util.List;

/**
 * Two places where the server goes over its player list and means people, neither with a loader event:
 * <ul>
 * <li>{@code kickUnlistedPlayers} ({@code enforce-whitelist}, after a whitelist reload or removal): a bot never passed
 * the whitelist, the game master's rights let it in, so it would be kicked every time;
 * <li>{@code buildPlayerStatus}, the server list's number and names: beside {@code max-players} the number says whether
 * there is room, which bots do not take ({@link PlayerListMixin}), and the names there carry no bot marker.
 * </ul>
 */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    // require: both methods, or the start fails.
    @ModifyExpressionValue(method = {"kickUnlistedPlayers", "buildPlayerStatus"}, require = 2, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayers()Ljava/util/List;"))
    private List<ServerPlayer> almighty$people(List<ServerPlayer> online) {
        return BotPlayer.people(online);
    }
}
