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

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.UUID;

/**
 * MixAuth has no API, so these are its own classes (checked against 1.4.0). It lets a player in only with the context its
 * login check left on the connection, and knows no players without a client. The context is left here for a bot, as for an
 * account that needs no password; {@code LoginHandoffService}, which MixAuth itself uses, would also write the bot into its
 * list of known players.
 */
public final class MixAuthLogin implements Logins.Mod {
    public static final String MOD_ID = "mixauth";
    private final OnlineAuthService.LoginMode online = OnlineAuthService.LoginMode.ONLINE;

    /** Throws when this MixAuth is another than the module fits, so that it is all at work or, from the start, not at all. */
    public MixAuthLogin() throws ReflectiveOperationException {
        var lookup = MethodHandles.publicLookup();
        lookup.findStatic(OfflineAuthSessionService.class, "getPendingAuth",
                MethodType.methodType(OfflineAuthSessionService.PendingOfflineAuth.class, ServerPlayer.class));
        lookup.findStatic(LoginContexts.class, "publish", MethodType.methodType(boolean.class, Connection.class, LoginContext.class));
        lookup.findConstructor(LoginContext.class, MethodType.methodType(void.class, OnlineAuthService.LoginMode.class, UUID.class, UUID.class,
                String.class, long.class));
    }

    @Override
    public void vouch(Connection connection, GameProfile profile) {
        LoginContexts.publish(connection, new LoginContext(online, Mc.id(profile), Mc.id(profile),
                Mc.name(profile), System.currentTimeMillis()));
    }

    @Override
    public boolean pending(ServerPlayer player) {
        return OfflineAuthSessionService.getPendingAuth(player) != null;
    }
}
