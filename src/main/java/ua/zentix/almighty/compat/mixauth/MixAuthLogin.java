package ua.zentix.almighty.compat.mixauth;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.login.LoginContext;
import io.github.truscdo.mixauth.login.LoginContexts;
import io.github.truscdo.mixauth.offline.OfflineAuthSessionService;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;

import java.util.Set;

/**
 * MixAuth has no API, so these are its own classes. It lets a player in only with the context its
 * login check left on the connection, and knows no players without a client. The context is left here for a bot, as for an
 * account that needs no password; {@code LoginHandoffService}, which MixAuth itself uses, would also write the bot into its
 * list of known players.
 */
public final class MixAuthLogin implements Logins.Mod {
    public static final String MOD_ID = "mixauth";
    /** What this module was checked against. Owners' rights rest on what these classes mean, which nothing promises for another version. */
    private static final Set<String> VERSIONS = Set.of("1.4.0");

    /** Whether the installed MixAuth is a version this module knows. */
    public static boolean fits(String version) {
        return VERSIONS.contains(version);
    }

    @Override
    public void vouch(Connection connection, GameProfile profile) {
        LoginContexts.publish(connection, new LoginContext(OnlineAuthService.LoginMode.ONLINE, Mc.id(profile), Mc.id(profile),
                Mc.name(profile), System.currentTimeMillis()));
    }

    @Override
    public boolean pending(ServerPlayer player) {
        return OfflineAuthSessionService.getPendingAuth(player) != null;
    }
}
