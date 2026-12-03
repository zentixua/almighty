package ua.zentix.almighty;

import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.platform.Platform;

/**
 * Game master mod: a bridge through which an AI agent sees the world and acts on the server.
 * Server only: no custom blocks, items or packets; clients need not install it. Each loader's entry point
 * ({@code neoforge/AlmightyNeoForge}) sets the {@link Platform} and calls the lifecycle hooks below.
 */
public final class Almighty {
    public static final String ID = "almighty";

    private Almighty() {}

    /** This mod's version, as in its jar. */
    public static String version() {
        return Platform.get().modVersion();
    }

    public static void started(MinecraftServer server) {
        GmServer.start(server, Platform.get().configDir().resolve(ID));
        ua.zentix.almighty.voice.Voice.start(server, Platform.get().configDir().resolve(ID));
    }

    public static void tickStart(MinecraftServer server) {
        GmServer gm = GmServer.of(server);
        if (gm != null) gm.tickStart();
    }

    /**
     * A chunk became a full chunk on the server (the loader's chunk-load event): an open strike window copies it before
     * anything can write to it (F8b; a mod loads its strike's target and strikes it in the same tick).
     */
    public static void chunkLoaded(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk) {
        GmServer gm = GmServer.of(level.getServer());
        if (gm == null) return;
        try {
            gm.strikeShots().loaded(level, chunk);
        } catch (RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Almighty strike: copying a loaded chunk failed: {}", e.toString());
        }
    }

    /** A player broke the block at {@code pos} (the loader's event): never a strike's to take back (F8b). */
    public static void playerBroke(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        GmServer gm = level instanceof net.minecraft.server.level.ServerLevel l ? GmServer.of(l.getServer()) : null;
        if (gm != null) gm.strikeShots().playerBroke(pos);
        // Broken inside GM work (a bot's program): recorded with the drops it spawns next, so an undo puts it back only
        // after taking every drop back, from the ground or the bot; drops someone else has keep it broken (E3.6, G12).
        ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
        if (c != null && level instanceof net.minecraft.server.level.ServerLevel l) c.mined(ua.zentix.almighty.platform.Mc.id(l.dimension()).toString(), pos);
    }

    /**
     * A player's world act at the loader's interaction event (E2.12, ADR-15): true when it must be cancelled (a GM bot's
     * act the driving subject may not do; never a real player's).
     */
    public static boolean botActRefused(net.minecraft.world.entity.player.Player player, ua.zentix.almighty.bot.Bots.Act act,
                                        net.minecraft.world.level.LevelAccessor level, net.minecraft.core.BlockPos pos,
                                        net.minecraft.world.entity.Entity target) {
        if (!(player instanceof net.minecraft.server.level.ServerPlayer p) || !(level instanceof net.minecraft.server.level.ServerLevel l)) return false;
        GmServer gm = GmServer.of(l.getServer());
        return gm != null && gm.bots().refusal(p, act, l, pos, target) != null;
    }

    /**
     * Damage the GM deals that the rights table refuses; false for anyone else's: a GM bot's (its blow, arrow, potion or
     * lit TNT, G62) and, G110, whatever a GM change summoned (its mobs, their arrows, its TNT and other blasts: the
     * entity carries the change's tag), decided as that change's requester's blow.
     */
    public static boolean gmDamageRefused(net.minecraft.world.entity.LivingEntity victim, net.minecraft.world.damagesource.DamageSource source) {
        if (!(victim.level() instanceof net.minecraft.server.level.ServerLevel l)) return false;
        boolean bot = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer;
        long change = bot ? 0 : Math.max(ua.zentix.almighty.audit.Afterwards.changeOf(source.getEntity()),
                ua.zentix.almighty.audit.Afterwards.changeOf(source.getDirectEntity()));
        GmServer gm = null;
        // G114: lava or fire with no entity behind it, where a GM change poured or lit it (the journal knows), is that
        // change's blow too.
        if (!bot && change == 0 && source.getEntity() == null && source.getDirectEntity() == null) {
            gm = GmServer.of(l.getServer());
            if (gm != null && gm.journal().anyLit()) {
                for (net.minecraft.core.BlockPos p : new net.minecraft.core.BlockPos[] {victim.blockPosition(), victim.blockPosition().above()}) {
                    Long lit = gm.journal().litAt(l, p.asLong());
                    if (lit != null) {
                        change = lit;
                        break;
                    }
                }
            }
        }
        if (!bot && change == 0) return false;
        if (gm == null) gm = GmServer.of(l.getServer());
        if (gm == null) return false;
        return bot ? gm.bots().damageRefusal(victim, source) != null : gm.summonedDamageRefusal(victim, change) != null;
    }

    /** A player used the block at {@code pos} (the loader's event): a container's copy is stale (F8b). */
    public static void playerUsed(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        GmServer gm = level instanceof net.minecraft.server.level.ServerLevel l ? GmServer.of(l.getServer()) : null;
        if (gm != null) gm.strikeShots().playerUsed(pos);
    }

    /** A full chunk is about to unload (the loader's event): an open strike window compares its copy now (F8b). */
    public static void chunkUnloading(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.chunk.LevelChunk chunk) {
        GmServer gm = GmServer.of(level.getServer());
        if (gm == null) return;
        try {
            gm.strikeShots().unloading(level, chunk);
        } catch (RuntimeException e) {
            com.mojang.logging.LogUtils.getLogger().warn("Almighty strike: copying an unloading chunk failed: {}", e.toString());
        }
    }

    public static void tickEnd(MinecraftServer server) {
        GmServer gm = GmServer.of(server);
        if (gm != null) gm.tickEnd();
        var voice = ua.zentix.almighty.voice.Voice.of(server);
        if (voice != null && server.getTickCount() % 20 == 0) voice.tick();
    }

    /** Before mods that wait for generation at shutdown: GM tickets go first (Incoming's {@code StopDrain}). */
    public static void stopping(MinecraftServer server) {
        GmServer gm = GmServer.of(server);
        if (gm != null) gm.stop();
    }

    public static void stopped(MinecraftServer server) {
        GmServer.stopped(server);
        ua.zentix.almighty.voice.Voice.stop(server);
    }
}
