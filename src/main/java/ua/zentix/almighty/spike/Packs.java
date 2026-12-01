package ua.zentix.almighty.spike;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.UUID;

/**
 * SPIKE (vision plan Q2b): vanilla's per-pack push and pop packets (since 1.20.3), sent to one player. A Groovy
 * script cannot build them on a dedicated server (its metaclass for the packet loads a client-only class), so the
 * lever needs Java for this one step.
 */
public final class Packs {
    private Packs() {}

    public static String push(MinecraftServer server, String player, String id, String url, String sha1, boolean required, String prompt) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(player);
        if (p == null) return "no player " + player;
        UUID uuid = UUID.nameUUIDFromBytes(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        p.connection.send(new ClientboundResourcePackPushPacket(uuid, url, sha1, required, Optional.ofNullable(prompt).map(Component::literal)));
        return uuid.toString();
    }

    public static String pop(MinecraftServer server, String player, String id) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(player);
        if (p == null) return "no player " + player;
        UUID uuid = UUID.nameUUIDFromBytes(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        p.connection.send(new ClientboundResourcePackPopPacket(Optional.of(uuid)));
        return "popped " + uuid;
    }
}
