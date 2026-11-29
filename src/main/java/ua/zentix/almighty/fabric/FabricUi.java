package ua.zentix.almighty.fabric;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiPayload;

/**
 * The optional client part's channel on Fabric: the payload type both ways and the server's receiver (run on the
 * server thread). Fabric API sends only where the other side registered the channel ({@code canSend}), so vanilla
 * clients never get it. The client's receiver is the client entry point's.
 */
final class FabricUi {
    private FabricUi() {}

    static void register() {
        PayloadTypeRegistry.serverboundPlay().register(UiPayload.TYPE, UiPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(UiPayload.TYPE, UiPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(UiPayload.TYPE, (payload, context) -> UiChannel.receive(context.player(), payload.json()));
        UiChannel.transport(new UiChannel.Transport() {
            @Override
            public boolean has(ServerPlayer player) {
                return player.connection != null && ServerPlayNetworking.canSend(player, UiPayload.TYPE);
            }

            @Override
            public void send(ServerPlayer player, UiPayload payload) {
                ServerPlayNetworking.send(player, payload);
            }
        });
    }
}
