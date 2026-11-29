package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Players who muted the game master ({@code /gm mute}): the GM's chat lines to everyone skip them; lines addressed
 * to them still arrive. Kept with the world ({@code <world>/almighty/mutes.json}, a list of UUIDs); a file that
 * cannot be read counts as nobody muted. Any thread.
 */
public final class Mutes {
    private static final Logger LOG = LogUtils.getLogger();

    private final Path file;
    private final Set<UUID> muted = ConcurrentHashMap.newKeySet();

    /** {@code file} null: in memory only. */
    public Mutes(Path file) {
        this.file = file;
        if (file == null || !Files.exists(file)) return;
        try {
            for (var e : JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonArray()) {
                muted.add(UUID.fromString(e.getAsString()));
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Almighty: cannot read {} ({}); nobody counts as muted", file, e.toString());
        }
    }

    /**
     * A GM line to everyone ({@code say} without {@code to}): every player who has not muted the GM, and the console's
     * log as vanilla's broadcast does.
     */
    public static void broadcast(net.minecraft.server.MinecraftServer server, net.minecraft.network.chat.Component line) {
        broadcast(server, line, p -> line);
    }

    /** As {@link #broadcast(net.minecraft.server.MinecraftServer, net.minecraft.network.chat.Component)}, each player reading their own rendering. */
    public static void broadcast(net.minecraft.server.MinecraftServer server, net.minecraft.network.chat.Component line,
                                 java.util.function.Function<net.minecraft.server.level.ServerPlayer, net.minecraft.network.chat.Component> forPlayer) {
        Mutes mutes = ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm ? gm.mutes() : null;
        server.sendSystemMessage(line);
        for (var p : server.getPlayerList().getPlayers()) {
            if (mutes == null || !mutes.muted(p.getUUID())) p.sendSystemMessage(forPlayer.apply(p));
        }
    }

    public boolean muted(UUID player) {
        return muted.contains(player);
    }

    /** Mute or unmute; false if it already was so. */
    public boolean set(UUID player, boolean mute) {
        boolean changed = mute ? muted.add(player) : muted.remove(player);
        if (changed) save();
        return changed;
    }

    private synchronized void save() {
        if (file == null) return;
        JsonArray a = new JsonArray();
        muted.stream().map(UUID::toString).sorted().forEach(a::add);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, a.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty: cannot save {} ({})", file, e.toString());
        }
    }
}
