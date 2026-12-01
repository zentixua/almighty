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

    /** SPIKE Q2: enable or disable a pack with vanilla's reload started off the server thread (no managedBlock). */
    public static String reloadAsync(MinecraftServer server, String packId, boolean enable) {
        server.getPackRepository().reload();
        java.util.List<String> ids = new java.util.ArrayList<>(server.getPackRepository().getSelectedIds());
        if (enable) ids.add(packId);
        else ids.remove(packId);
        long t0 = System.nanoTime();
        java.util.concurrent.CompletableFuture.runAsync(() -> server.reloadResources(ids).whenComplete((v, e) ->
                org.slf4j.LoggerFactory.getLogger("almighty-spike").info("SPIKE Q2 reloadAsync {} {} done in {} ms, error {}", enable ? "enable" : "disable", packId,
                        (System.nanoTime() - t0) / 1_000_000, String.valueOf(e))));
        return "started";
    }

    public static String pop(MinecraftServer server, String player, String id) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(player);
        if (p == null) return "no player " + player;
        UUID uuid = UUID.nameUUIDFromBytes(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        p.connection.send(new ClientboundResourcePackPopPacket(Optional.of(uuid)));
        return "popped " + uuid;
    }
}
