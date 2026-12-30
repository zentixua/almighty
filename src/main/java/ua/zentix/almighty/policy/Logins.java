package ua.zentix.almighty.policy;

import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.compat.Compat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Whether a player who is on the server's list has finished logging in. Vanilla answers before the join; a login mod on a
 * server with {@code online-mode=false} lets anybody join under any name and asks for the password then. Until it is
 * satisfied that player is not here: nothing of theirs is taken as theirs, nothing meant for them is shown to them, and
 * whose name it is counts as away. What a pending player types is the login mod's to stop, as every other command.
 *
 * <p>Whoever listens to or speaks to a person asks here who is online ({@link #player}, {@link #players}); what concerns a
 * body in the world (a command's targets, an inventory's undo) asks the player list itself.
 */
public final class Logins {
    /** A mod that checks who players are ({@code compat/<mod>}). */
    public interface Mod {
        /** Tells it who is on a connection no login packet comes over (a bot's), just before the join. */
        void vouch(Connection connection, GameProfile profile);

        /** Whether the player has joined and still has to log in. Any thread. */
        boolean pending(ServerPlayer player);
    }

    private static final Logger LOG = LogUtils.getLogger();
    /** The one at work on this server, or null. */
    private static volatile Mod mod;
    /** Joined, and their arrival not handled yet. */
    private static final Set<UUID> WAITING = ConcurrentHashMap.newKeySet();

    private Logins() {}

    /** A server starts: a login mod is at work only where the server itself does not ask Mojang. */
    public static void start(MinecraftServer server) {
        use(server.usesAuthentication() ? null : Compat.loginMod());
    }

    /** GameTest: a login mod of the test's own; null: none. */
    public static void use(Mod installed) {
        WAITING.clear();
        mod = installed;
    }

    /** Whether a login mod checks who the players of this server are. */
    public static boolean checked() {
        return mod != null;
    }

    public static void vouch(Connection connection, GameProfile profile) {
        ask(m -> {
            m.vouch(connection, profile);
            return null;
        }, null);
    }

    /** Whether this player on the server's list has logged in. */
    public static boolean here(ServerPlayer player) {
        return !WAITING.contains(player.getUUID()) && !pending(player);
    }

    /** The player online and logged in, or null. */
    public static ServerPlayer player(MinecraftServer server, UUID id) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p != null && here(p) ? p : null;
    }

    /** The players online and logged in. */
    public static List<ServerPlayer> players(MinecraftServer server) {
        List<ServerPlayer> out = new ArrayList<>(server.getPlayerList().getPlayers());
        out.removeIf(p -> !here(p));
        return out;
    }

    /** A player joined: true when they have still to log in, and {@link #tick} tells when they have. Server thread. */
    public static boolean waits(ServerPlayer player) {
        return pending(player) && WAITING.add(player.getUUID());
    }

    /** A player left: true when they never logged in, so nobody was told they came. Server thread. */
    public static boolean left(ServerPlayer player) {
        return WAITING.remove(player.getUUID());
    }

    /** Each tick: login mods have no event for it, so whoever waits is looked at. */
    public static void tick(MinecraftServer server, Consumer<ServerPlayer> arrived) {
        for (UUID id : WAITING) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null && pending(p)) continue;
            WAITING.remove(id);
            if (p != null) arrived.accept(p);
        }
    }

    private static boolean pending(ServerPlayer player) {
        return ask(m -> m.pending(player), false);
    }

    /**
     * Another version of the mod than ours was built against counts as none: it refuses bots itself, and {@code identity =
     * "auto"} verifies nobody, since we cannot tell who has logged in.
     */
    private static <T> T ask(Function<Mod, T> question, T without) {
        Mod m = mod;
        if (m == null) return without;
        try {
            return question.apply(m);
        } catch (LinkageError e) {
            mod = null;
            LOG.error("Almighty: this version of the server's login mod is not supported: bots cannot join, and identity = \"auto\" verifies nobody", e);
            return without;
        }
    }
}
