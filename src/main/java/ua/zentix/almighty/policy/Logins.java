package ua.zentix.almighty.policy;

import com.google.common.collect.MapMaker;
import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import ua.zentix.almighty.bot.BotPlayer;
import ua.zentix.almighty.compat.Compat;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Whether a player who is on the server's list has finished logging in. Vanilla answers before the join; a login mod on a
 * server with {@code online-mode=false} lets anybody join under any name and asks for the password then. Until it is
 * satisfied that player is not here: nothing of theirs is taken as theirs, nothing meant for them is shown to them, and
 * whose name it is counts as away. What they type is the login mod's to stop, as every other command.
 *
 * <p>Whoever listens to or speaks to a person asks here who is online ({@link #player}, {@link #players}); what concerns a
 * body in the world (a command's targets, an inventory's undo) asks the player list itself. A rule on a loader's event asks
 * {@link #here} of whoever is in it ({@code rules/Rule}).
 */
public final class Logins {
    /** A mod that checks who players are ({@code compat/<mod>}). */
    public interface Mod {
        /** Tells it who is on a connection no login packet comes over (a bot's), just before the join. */
        void vouch(Connection connection, GameProfile profile);

        /** Whether the player has joined and still has to log in. Any thread. */
        boolean pending(ServerPlayer player);
    }

    /** What checks the players of a server that does not ask Mojang itself. */
    public enum Check { NONE, WORKS, UNSUPPORTED }

    /**
     * A login mod in a version its module does not know: who has typed a password cannot be known, so only an account's UUID
     * (version 4), which a login mod gives after asking Mojang, is somebody here.
     */
    public static final Mod UNSUPPORTED = new Mod() {
        @Override
        public void vouch(Connection connection, GameProfile profile) {}

        @Override
        public boolean pending(ServerPlayer player) {
            return player.getUUID().version() != 4;
        }
    };

    /** The one at work on this server, or null. */
    private static volatile Mod mod;
    private static volatile Check check = Check.NONE;
    /**
     * Whose arrival was handled, by connection: it outlives a respawn and never a new join. That they are here is known only
     * from then on: some events of a join come before the login mod itself knows that it waits.
     */
    private static final Map<ServerGamePacketListenerImpl, Boolean> ARRIVED = new MapMaker().weakKeys().makeMap();
    /** What waits for somebody's arrival. */
    private static final Map<ServerGamePacketListenerImpl, List<Runnable>> LATER = new MapMaker().weakKeys().makeMap();

    private Logins() {}

    /** A server starts: a login mod is at work only where the server itself does not ask Mojang. */
    public static void start(MinecraftServer server) {
        use(server.usesAuthentication() ? null : Compat.loginMod());
        check(mod == null ? Check.NONE : mod == UNSUPPORTED ? Check.UNSUPPORTED : Check.WORKS);
        Identity.loginMod(mod != null);
    }

    /** GameTest: a login mod of the test's own, which changes nothing of what the server as a whole takes for granted. */
    public static void use(Mod installed) {
        mod = installed;
    }

    /** Whether some players may not be {@link #here}. */
    public static boolean atWork() {
        return mod != null;
    }

    /** What checks who this server's players are, and with it what a name says ({@code People#person}). */
    public static Check check() {
        return check;
    }

    /** {@link #start}, and GameTest within one call. */
    public static void check(Check now) {
        check = now;
    }

    public static void vouch(Connection connection, GameProfile profile) {
        Mod m = mod;
        if (m != null) m.vouch(connection, profile);
    }

    /** Whether this player has logged in; a bot, and a mod's player without a client, has nothing to log in with. */
    public static boolean here(ServerPlayer player) {
        return mod == null || player instanceof BotPlayer || Platform.get().isFakePlayer(player) || player.connection != null && ARRIVED.containsKey(player.connection);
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

    /** A player joined: whether they have still to log in; {@link #tick} tells when they have. */
    public static boolean waits(ServerPlayer player) {
        Mod m = mod;
        // A login mod also stops waiting for somebody it throws out (a wrong password, too slow): they stay on the list
        // until the kick is sent, as long as they like when their client reads nothing.
        return m != null && !(player instanceof BotPlayer) && (m.pending(player) || Mc.closing(player.connection));
    }

    /** From now on the player is here; what waited for that. Server thread. */
    public static List<Runnable> arrive(ServerPlayer player) {
        ARRIVED.put(player.connection, true);
        List<Runnable> waited = LATER.remove(player.connection);
        return waited == null ? List.of() : waited;
    }

    /** Runs {@code act} once this player is here, or never. Server thread. */
    public static void whenHere(ServerPlayer player, Runnable act) {
        LATER.computeIfAbsent(player.connection, c -> new ArrayList<>()).add(act);
    }

    /** A player left: nothing waits for them any longer (what waits holds the player, so it would never let go by itself). Server thread. */
    public static void left(ServerPlayer player) {
        LATER.remove(player.connection);
    }

    /** Tests: whether something waits for this player. */
    public static boolean awaited(ServerPlayer player) {
        return LATER.containsKey(player.connection);
    }

    /** Each tick: login mods have no event for a finished login, so whoever is not here yet is looked at. */
    public static void tick(MinecraftServer server, Consumer<ServerPlayer> arrived) {
        if (mod == null) return;
        for (ServerPlayer p : List.copyOf(server.getPlayerList().getPlayers())) if (!here(p) && !waits(p)) arrived.accept(p);
    }

    /**
     * The player of this name who is online and logged in: an exact match, else the only one matching in another case;
     * null if none or several. Checks that must weigh every case twin a name may mean ({@code Nodes.isSelf}, {@code Nodes.online},
     * {@code EffectReader}'s targets, {@code Bots.known}, which skips bots) loop over the players themselves.
     */
    public static ServerPlayer byName(MinecraftServer server, String name) {
        var here = players(server);
        // Beside a login mod names in another case, or even the same, are other people: only one of exactly this name.
        if (check() != Check.NONE) {
            here.removeIf(p -> !Mc.name(p.getGameProfile()).equals(name));
            return here.size() == 1 ? here.get(0) : null;
        }
        return byName(here, name);
    }

    public static ServerPlayer byName(Collection<ServerPlayer> players, String name) {
        if (name == null) return null;
        ServerPlayer folded = null;
        int foldedCount = 0;
        for (ServerPlayer p : players) {
            String n = Mc.name(p.getGameProfile());
            if (n.equals(name)) return p;
            if (n.equalsIgnoreCase(name)) {
                folded = p;
                foldedCount++;
            }
        }
        return foldedCount == 1 ? folded : null;
    }
}
