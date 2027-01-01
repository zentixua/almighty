package ua.zentix.almighty.compat;

import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.bot.VehicleDriver;
//? if ia
import ua.zentix.almighty.compat.immersiveaircraft.ImmersiveAircraftDriver;
//? if sable
import ua.zentix.almighty.compat.sable.SableShips;
import ua.zentix.almighty.world.Ships;

import java.util.ArrayList;
import java.util.List;

/**
 * Mod compatibility only for what common paths (client packets, player input, tags, notes) cannot do.
 * A mod's module lives in {@code compat/<mod>}; the mod is {@code compileOnly}: load the module class only when installed.
 */
public final class Compat {
    private Compat() {}

    /** Drivers for installed vehicle mods, as new instances for the bot. */
    public static List<VehicleDriver> vehicleDrivers() {
        List<VehicleDriver> drivers = new ArrayList<>(1);
        //? if ia
        if (Platform.get().isModLoaded(ImmersiveAircraftDriver.MOD_ID)) drivers.add(new ImmersiveAircraftDriver());
        return drivers;
    }

    /** Claim mods installed, each queried through its own API. */
    public static ua.zentix.almighty.world.Claims claims() {
        List<ua.zentix.almighty.world.Claims.Source> s = new ArrayList<>(2);
        //? if opac
        if (Platform.get().isModLoaded(ua.zentix.almighty.compat.opac.OpacClaims.MOD_ID)) s.add(new ua.zentix.almighty.compat.opac.OpacClaims());
        //? if ftbchunks
        if (Platform.get().isModLoaded(ua.zentix.almighty.compat.ftbchunks.FtbChunksClaims.MOD_ID)) s.add(new ua.zentix.almighty.compat.ftbchunks.FtbChunksClaims());
        //? if cpa
        /*if (Platform.get().isModLoaded(ua.zentix.almighty.compat.cpa.CommonProtectionClaims.MOD_ID)) s.add(new ua.zentix.almighty.compat.cpa.CommonProtectionClaims());*/
        return new ua.zentix.almighty.world.Claims(s);
    }

    /** The world's history as the installed logging mod keeps it (#744); without one it has no source. */
    public static ua.zentix.almighty.world.WorldHistory history(MinecraftServer server) {
        //? if ledger {
        if (logs(server) && Platform.get().isModLoaded(ua.zentix.almighty.compat.ledger.LedgerHistory.MOD_ID)) {
            return new ua.zentix.almighty.world.WorldHistory(new ua.zentix.almighty.compat.ledger.LedgerHistory());
        }
        //?}
        return new ua.zentix.almighty.world.WorldHistory(null);
    }

    /** Both loggers open their database only on a dedicated server; GameTest's server is one. */
    private static boolean logs(MinecraftServer server) {
        return server.isDedicatedServer() || server instanceof net.minecraft.gametest.framework.GameTestServer;
    }

    /**
     * Why there is no history here and what the owner can install. Neo-Ledger is named by its file: four builds carry
     * one version number, two of them with bugs that crashed servers.
     */
    public static String noHistory(MinecraftServer server) {
        String none = "No block logging mod is at work here, so nobody can say who changed what here (what the game master itself did is in its journal). ";
        if (!logs(server)) return none + "The mods that keep such a log work only on a dedicated server, not in a single-player or LAN world";
        String file = ua.zentix.almighty.Docs.LOGGER;
        if (file == null) return none + "None that Almighty reads has a build for this Minecraft version and loader yet";
        //? if neoforge {
        return none + "The owner can add Neo-Ledger, with Kotlin for Forge: on CurseForge take exactly file " + file
                + " (several builds share its version number, and some of them crash servers). Only what happens after that is logged";
        //?} else {
        /*return none + "The owner can add Ledger, with Fabric Language Kotlin (both on Modrinth). Only what happens after that is logged";
        *///?}
    }

    /** Regions the installed mods declare unsafe to load or build in: Sable's ship plots. */
    public static List<ua.zentix.almighty.world.UnsafeRegions.Region> unsafeRegions() {
        List<ua.zentix.almighty.world.UnsafeRegions.Region> out = new ArrayList<>(1);
        //? if sable
        if (Platform.get().isModLoaded(SableShips.MOD_ID)) out.add(ua.zentix.almighty.compat.sable.SablePlots.REGION);
        return out;
    }

    /** The installed mod that checks who players are, or null. */
    public static ua.zentix.almighty.policy.Logins.Mod loginMod() {
        //? if mixauth {
        var installed = net.neoforged.fml.ModList.get().getModContainerById(ua.zentix.almighty.compat.mixauth.MixAuthLogin.MOD_ID);
        if (installed.isPresent()) {
            String version = installed.get().getModInfo().getVersion().toString();
            if (ua.zentix.almighty.compat.mixauth.MixAuthLogin.fits(version)) return new ua.zentix.almighty.compat.mixauth.MixAuthLogin();
            com.mojang.logging.LogUtils.getLogger().error("Almighty: MixAuth {} is not supported: bots may not get in, and nobody who logs in with a password is heard", version);
            return ua.zentix.almighty.policy.Logins.UNSUPPORTED;
        }
        //?}
        return null;
    }

    /** Whether a shader pack draws the world: it takes what is drawn into the game's own target only, and puts its picture over the rest. */
    public static boolean shaderPack() {
        //? if iris {
        return Platform.get().isModLoaded(ua.zentix.almighty.compat.iris.IrisShaders.MOD_ID) && ua.zentix.almighty.compat.iris.IrisShaders.inUse();
        //?} else {
        /*return false;
        *///?}
    }

    /** Physics-mod ships: Sable (Create Aeronautics); null without the mod (or on a game version Sable has no build for). */
    public static Ships.Source ships() {
        //? if sable {
        return Platform.get().isModLoaded(SableShips.MOD_ID) ? new SableShips() : null;
        //?} else {
        /*return null;
        *///?}
    }
}
