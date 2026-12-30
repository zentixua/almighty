package ua.zentix.almighty.compat.mixauth;

import com.mojang.authlib.GameProfile;
import io.github.truscdo.mixauth.login.LoginContext;
import io.github.truscdo.mixauth.login.LoginContexts;
import io.github.truscdo.mixauth.online.OnlineAuthService;
import net.minecraft.network.Connection;
import ua.zentix.almighty.platform.Mc;

/**
 * MixAuth lets a player of an offline-mode server in only with the context its own login check left on the connection,
 * and has neither an API nor an exemption for players without a client. The context is left here for a bot, as for an
 * account that needs no password. {@code LoginHandoffService}, which MixAuth itself uses, would also write the bot into
 * its list of known players.
 */
public final class MixAuthLogin {
    public static final String MOD_ID = "mixauth";

    private MixAuthLogin() {}

    public static void vouch(Connection connection, GameProfile profile) {
        LoginContexts.publish(connection, new LoginContext(OnlineAuthService.LoginMode.ONLINE, Mc.id(profile), Mc.id(profile),
                Mc.name(profile), System.currentTimeMillis()));
    }
}
