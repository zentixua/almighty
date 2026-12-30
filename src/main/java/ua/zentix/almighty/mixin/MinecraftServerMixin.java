package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bot.BotPlayer;

import java.util.List;

/**
 * The moment the server would sleep until its next tick, and the places where it goes over its player list and means
 * something else; none has a loader event:
 * <ul>
 * <li>{@code waitForTasks}, called when the server waits with no task, packet or chunk work left: the
 * game master works in that time ({@code work/Ticks.idle}). The loaders' tick events come only at a tick's start and end. A task that puts itself back with {@code server.execute} would run
 * before the server's chunk work (which only comes when that queue is empty) and says nothing about sleep;
 * <li>{@code tickServer} on 26.x, which stops ticking after {@code pause-when-empty-seconds} without a player, and with it
 * unloading and saving chunks: while the game master works the server is not empty ({@code GmServer.awake}), or a build's
 * chunks would stay loaded and its blocks unsaved until somebody joined. Vanilla then counts the seconds anew and saves the
 * world as it pauses;
 * <li>{@code kickUnlistedPlayers} ({@code enforce-whitelist}, after a whitelist reload or removal): a bot never passed
 * the whitelist, the game master's rights let it in, so it would be kicked every time;
 * <li>{@code buildPlayerStatus}, the server list's number and names: beside {@code max-players} the number says whether
 * there is room, which bots do not take ({@link PlayerListMixin}), and the names there carry no bot marker.
 * </ul>
 */
@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
    // require: ModernFix changes the same loop; were this one missed, the start fails rather than the work slowing down unseen.
    @Inject(method = "waitForTasks", require = 1, at = @At("HEAD"), cancellable = true)
    private void almighty$idle(CallbackInfo ci) {
        GmServer gm = GmServer.of((MinecraftServer) (Object) this);
        if (gm != null && gm.idle()) ci.cancel();
    }

    //? if >=26.1 {
    /*@ModifyExpressionValue(method = "tickServer", require = 1, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayerCount()I"))
    private int almighty$awake(int players) {
        GmServer gm = GmServer.of((MinecraftServer) (Object) this);
        return gm != null && gm.awake() ? players + 1 : players;
    }
    *///?}

    // require: both methods, or the start fails.
    @ModifyExpressionValue(method = {"kickUnlistedPlayers", "buildPlayerStatus"}, require = 2, at = @At(value = "INVOKE", target = "Lnet/minecraft/server/players/PlayerList;getPlayers()Ljava/util/List;"))
    private List<ServerPlayer> almighty$people(List<ServerPlayer> online) {
        return BotPlayer.people(online);
    }
}
