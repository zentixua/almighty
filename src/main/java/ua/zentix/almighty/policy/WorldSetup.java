package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.stream.Streams;

import java.util.UUID;

/** How a new world gets its profile: the template its facts suggest, then the owner's two sentences or a LAN host's word. */
public final class WorldSetup {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private final GmServer gm;

    public WorldSetup(GmServer gm) {
        this.gm = gm;
    }

    /**
     * A new world starts with the server's choice; on a server without one it starts on the template its facts suggest with setup
     * open: the agent asks the owner for two sentences, and without an answer the template stays. A single-player
     * world gets the singleplayer profile, setup done, and its host is the owner. GameTest writes its own profile.
     */
    public void fresh() {
        boolean integrated = !gm.server().isDedicatedServer();
        if (!GmServer.gametest(gm.server())) {
            String profile = Setup.suggest(integrated, gm.server().getDefaultGameType() == GameType.CREATIVE,
                    gm.server().getMaxPlayers(), gm.server().getPlayerList().isUsingWhitelist());
            gm.profiles().suggested(profile);
            try {
                if (gm.profiles().fresh()) {
                    Setup.write(gm.profiles().worldToml(), new Setup.World(profile, !integrated, false));
                }
            } catch (java.io.IOException e) {
                LOG.warn("Almighty: could not write world.toml: {}", e.getMessage());
            }
            gm.profiles().reread();
        }
        hostOwner();
    }

    /** On a single-player (integrated) world its host is the owner of their game, whatever profile it chose since. */
    public void hostOwner() {
        if (gm.server().isDedicatedServer()) return;
        gm.profiles().refresh(gm.server().getResourceManager(), System.currentTimeMillis());
        GameProfile host = gm.server().getSingleplayerProfile();
        if (host != null) Nodes.host(Mc.id(host));
    }

    /** Whether setup by conversation is still open for this world: {@code {pending, profile, hint}} or null when done. */
    public JsonObject pending() {
        Setup.World w = gm.profiles().world();
        if (!w.setupPending()) return null;
        JsonObject out = new JsonObject();
        out.addProperty("pending", true);
        out.addProperty("profile", w.profile());
        out.addProperty("hint", "Setup not done: read file {action: \"read\", path: \"notes/almighty/setup.md\"}, then ask the owner once to tell you in two sentences "
                + "what this server is and how they play; from the answer write the norms and choose the profile (world.toml, the "
                + "same one if it fits): setup ends with that choice. Until then the " + w.profile() + " profile stays.");
        return out;
    }

    /**
     * A LAN guest: on a single-player world opened to LAN, the first other player who joins makes the server
     * tell the agent, once per world, to ask the host whether friends may do everything here (a {@code setup} feed
     * event; the host's answer comes as their own /gm, and the profile is applied with their click).
     */
    public void lanGuest(ServerPlayer guest, UUID host, boolean published) {
        if (!published || host == null || host.equals(guest.getUUID()) || gm.bots().of(guest) != null) return;
        synchronized (gm.profiles()) {
            if (gm.profiles().world().lanAsked()) return;
            try {
                // Into this world's own file as it is: marking the question chooses no profile for it.
                Setup.World own = Setup.world(gm.profiles().worldToml());
                Setup.write(gm.profiles().worldToml(), new Setup.World(own.profile(), own.setupPending(), true));
            } catch (java.io.IOException | Profiles.Invalid e) {
                LOG.warn("Almighty: could not write world.toml: {}", e.getMessage());
                return;
            }
        }
        ServerPlayer hostPlayer = Logins.player(gm.server(), host);
        JsonObject e = new JsonObject();
        e.addProperty("kind", "lan_guest");
        e.addProperty("host", hostPlayer == null ? host.toString() : Mc.name(hostPlayer.getGameProfile()));
        e.addProperty("guest", Mc.name(guest.getGameProfile()));
        e.addProperty("ask", "Ask the host once, in one short line, whether friends may do everything here; on yes, propose the "
                + (gm.server().getDefaultGameType() == GameType.CREATIVE ? "creative-friends" : "survival-friends")
                + " profile for this world (file write world/world.toml) with their ticket (they apply it with a click); on no, survival-friends.");
        gm.streams().append("system", Streams.Source.SERVER, GmServer.typed("setup", e));
    }
}
