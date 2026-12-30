package ua.zentix.almighty.neoforge;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadHandler;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiPayload;
import ua.zentix.almighty.ui.UiProtocol;

/**
 * The optional client part's channel on NeoForge: one optional play payload both ways (so vanilla clients, clients
 * without the mod and servers without it all connect), handled on the main thread. Server-bound messages go to
 * {@link UiChannel#receive}; client-bound ones to the client part's receiver ({@link UiChannel#client}), which only
 * a client sets: this class names no client class.
 */
final class NeoForgeUi {
    private NeoForgeUi() {}

    static void register(RegisterPayloadHandlersEvent e) {
        PayloadRegistrar r = e.registrar(UiProtocol.CHANNEL_VERSION).optional();
        IPayloadHandler<UiPayload> server = (payload, context) -> {
            if (context.player() instanceof ServerPlayer p) UiChannel.receive(p, payload.json());
        };
        IPayloadHandler<UiPayload> client = (payload, context) -> {
            var receiver = UiChannel.client;
            if (receiver != null) receiver.accept(payload.json());
        };
        // One handler alone is the server's from 26.1 on, and a client without its own does not start.
        //? if >=26.1 {
        /*r.playBidirectional(UiPayload.TYPE, UiPayload.CODEC, server, client);
        *///?} else {
        r.playBidirectional(UiPayload.TYPE, UiPayload.CODEC, new net.neoforged.neoforge.network.handling.DirectionalPayloadHandler<>(client, server));
        //?}
        UiChannel.transport(new UiChannel.Transport() {
            @Override
            public boolean has(ServerPlayer player) {
                return player.connection != null && player.connection.hasChannel(UiPayload.TYPE);
            }

            @Override
            public void send(ServerPlayer player, UiPayload payload) {
                PacketDistributor.sendToPlayer(player, payload);
            }
        });
    }
}
