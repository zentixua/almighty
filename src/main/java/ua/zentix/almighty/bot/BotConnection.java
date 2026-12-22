package ua.zentix.almighty.bot;

import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;

import java.util.concurrent.CompletableFuture;

/**
 * A bot's connection, which says when it was closed and why. A mod refuses a player by disconnecting them, from any
 * thread and often without finishing the step it holds up, and vanilla records the reason only after the channel's close
 * listeners have run: this is the one place where the end and its reason are known together.
 */
final class BotConnection extends Connection {
    private final CompletableFuture<Component> ended = new CompletableFuture<>();

    BotConnection() {
        super(PacketFlow.SERVERBOUND);
    }

    /** Completes with the reason once the connection is closed (on the thread that closed it). */
    CompletableFuture<Component> ended() {
        return ended;
    }

    @Override
    public void disconnect(DisconnectionDetails details) {
        // Closing the channel calls this again ("end of stream") with the channel closed already: the first reason counts.
        boolean open = isConnected();
        super.disconnect(details);
        if (open) ended.complete(details.reason());
    }
}
