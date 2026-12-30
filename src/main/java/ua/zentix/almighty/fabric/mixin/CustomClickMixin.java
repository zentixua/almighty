package ua.zentix.almighty.fabric.mixin;

import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.fabric.CustomClickCallback;
import ua.zentix.almighty.feed.LongText;

/**
 * A custom click action with the player who sent it (NeoForge: {@code CustomClickActionEvent}): the long-text dialog's
 * submit is ours, any other goes to {@link CustomClickCallback}, where rules hear it. A gap: Fabric API has no event for
 * custom click actions, and vanilla hands them to {@code MinecraftServer.handleCustomClickAction} without the player.
 * Injected after vanilla's same-thread check, so this runs on the server thread; an action that is ours, or that a rule
 * cancels, skips vanilla's handling.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class CustomClickMixin {
    @Inject(method = "handleCustomClickAction", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;handleCustomClickAction(Lnet/minecraft/resources/ResourceLocation;Ljava/util/Optional;)V"))
    private void almighty$click(ServerboundCustomClickActionPacket packet, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game)) return;
        Tag payload = packet.payload().orElse(null);
        if (LongText.click(game.player, packet.id(), payload)
                || CustomClickCallback.EVENT.invoker().onCustomClick(game.player, packet.id(), payload) == InteractionResult.FAIL) ci.cancel();
    }
}
