package ua.zentix.almighty.mixin;

import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

/**
 * What a player's client did with a resource pack it was sent ({@code packs/Packs#answered}). A gap: vanilla only acts on
 * a declined required pack, and neither loader has an event for the answer. After vanilla's own handling, on the server thread.
 */
@Mixin(ServerCommonPacketListenerImpl.class)
abstract class ResourcePackMixin {
    @Inject(method = "handleResourcePackResponse", at = @At("TAIL"))
    private void almighty$answer(ServerboundResourcePackPacket packet, CallbackInfo ci) {
        if (!((Object) this instanceof ServerGamePacketListenerImpl game)) return;
        GmServer gm = GmServer.of(Mc.server(game.player));
        if (gm != null) gm.packs().answered(game.player, packet.id(), packet.action());
    }
}
