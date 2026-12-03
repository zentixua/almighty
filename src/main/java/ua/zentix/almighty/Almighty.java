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

    /** A player broke the block at {@code pos} (the loader's event). */
    public static void playerBroke(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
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
        long change = bot ? 0 : Math.max(ua.zentix.almighty.audit.Journal.changeOf(source.getEntity()),
                ua.zentix.almighty.audit.Journal.changeOf(source.getDirectEntity()));
        GmServer gm = null;
        if (!bot && change == 0 && !(victim instanceof net.minecraft.server.level.ServerPlayer && source.getEntity() == victim)) {
            // G118: what a change set on players without summoning it: a mob it moved or rewrote (its entity
            // snapshots), what a mob it summoned made (a vex's owner, an arrow's shooter).
            gm = GmServer.of(l.getServer());
            if (gm != null) change = gm.attributed(victim, source);
        }
        if (!bot && change == 0) return false;
        if (gm == null) gm = GmServer.of(l.getServer());
        if (gm == null) return false;
        return bot ? gm.bots().damageRefusal(victim, source) != null : gm.summonedDamageRefusal(victim, change) != null;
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
