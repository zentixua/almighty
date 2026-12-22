package ua.zentix.almighty.fabric;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import net.fabricmc.fabric.api.networking.v1.LoginPacketSender;
import net.fabricmc.fabric.api.networking.v1.ServerLoginConnectionEvents;
import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.login.ClientboundCustomQueryPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.network.protocol.login.custom.DiscardedQueryPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Reflect;

import java.lang.reflect.Field;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * The login phase of a bot as Fabric API runs it for a player: {@link ServerLoginConnectionEvents#QUERY_START} on a real
 * login listener that knows the profile, then every future mods gave the synchronizer (LuckPerms loads the player's
 * permissions in one). Not the listener's own {@code tick}, which goes on to the whitelist, the encryption and packets a
 * client must answer.
 * <p>
 * The configuration events ({@code ServerConfigurationConnectionEvents}) are not fired: a bot's connection negotiates no
 * Fabric channels ({@code FabricPlatform.configureMockConnection}), so Fabric API's registry sync, and any mod that
 * needs its client part, would take the bot for a vanilla client and refuse it.
 */
final class BotLogin {
    //? if >=26.4 {
    /*private static final Field PROFILE = Reflect.field(ServerLoginPacketListenerImpl.class, "resolvedUserProfile");
    *///?} else {
    private static final Field PROFILE = Reflect.field(ServerLoginPacketListenerImpl.class, "authenticatedProfile");
    //?}
    private static final Field NAME = Reflect.field(ServerLoginPacketListenerImpl.class, "requestedUsername");

    private BotLogin() {}

    static CompletableFuture<Void> run(MinecraftServer server, Connection connection, GameProfile profile) {
        ServerLoginPacketListenerImpl login = new ServerLoginPacketListenerImpl(server, connection, false);
        try {
            NAME.set(login, Mc.name(profile));
            PROFILE.set(login, profile);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        // The connection's listener, so that Fabric API ends its login session and fires DISCONNECT as for a player.
        connection.setupInboundProtocol(LoginProtocols.SERVERBOUND, login);
        Queue<Future<?>> waits = new ConcurrentLinkedQueue<>();
        ServerLoginConnectionEvents.QUERY_START.invoker().onLoginStart(login, server, new Sender(connection), waits::add);
        CompletableFuture<Void> done = new CompletableFuture<>();
        if (waits.isEmpty()) {
            done.complete(null);
            return done;
        }
        // Any Future, not only one that calls back: waited for on a thread that costs nothing. One may add another.
        Thread waiting = Thread.ofVirtual().name("almighty-bot-login").start(() -> {
            try {
                for (Future<?> f; (f = waits.poll()) != null; ) f.get();
                done.complete(null);
            } catch (ExecutionException e) {
                done.completeExceptionally(e.getCause());
            } catch (Exception e) {
                done.completeExceptionally(e);
            }
        });
        // Also when the login was given up meanwhile (Bots cancels it): the thread does not wait for a mod that never ends.
        done.whenComplete((ok, e) -> waiting.interrupt());
        return done;
    }

    /**
     * What a mod asks the client at login goes to the bot's sink and gets no answer: a vanilla client's "not understood"
     * would have mods that need their client part refuse the bot. Our own, as Fabric API gives its sender out nowhere
     * but in this event.
     */
    private record Sender(Connection connection) implements LoginPacketSender {
        @Override
        public Packet<?> createPacket(ResourceLocation channel, FriendlyByteBuf buf) {
            return new ClientboundCustomQueryPacket(0, new DiscardedQueryPayload(channel));
        }

        @Override
        public Packet<?> createPacket(CustomPacketPayload payload) {
            throw new UnsupportedOperationException("Cannot send CustomPayload during login");
        }

        @Override
        public void sendPacket(Packet<?> packet, ChannelFutureListener callback) {
            connection.send(packet, callback);
        }

        @Override
        public void disconnect(Component reason) {
            connection.disconnect(reason);
        }
    }
}
