package baritone.api.utils;
import net.minecraft.server.level.ServerPlayer;
public record IPlayerController(ServerPlayer player) {
    public double getBlockReachDistance() { return player.blockInteractionRange(); }
}
