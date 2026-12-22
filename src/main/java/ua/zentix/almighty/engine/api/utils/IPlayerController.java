package ua.zentix.almighty.engine.api.utils;

import net.minecraft.server.level.ServerPlayer;

/** Written for Almighty: the bot's reach. */
public record IPlayerController(ServerPlayer player) {
    public double getBlockReachDistance() {
        return player.blockInteractionRange();
    }
}
