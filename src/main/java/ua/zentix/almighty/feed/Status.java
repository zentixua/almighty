package ua.zentix.almighty.feed;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.BossEvent;
import ua.zentix.almighty.work.Job;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * What a player sees of the game master's work for them, with vanilla's own UI only (server side, any client):
 * <ul>
 *   <li>the actionbar "Almighty heard you · thinking…" right after an addressed message the agent took
 *       ({@link #heard}), kept up until the agent replies or starts work for them ({@link #working}), at most
 *       {@value #THINKING_MS} ms, then cleared;</li>
 *   <li>one boss bar per player, "Building · 43%", while a build or undo made for that player's request runs
 *       (the newest such job; {@link #tick}); only that player sees it; removed when the job ends, on logout
 *       ({@link #left}) and at server stop ({@link #stop}).</li>
 * </ul>
 * Server thread only.
 */
public final class Status {
    /** The "thinking" line lasts at most this long. */
    static final long THINKING_MS = 10_000;
    /** Vanilla fades an actionbar line after about 3 s: it is sent again this often while it should stay. */
    static final long REPEAT_MS = 2_000;

    private final MinecraftServer server;
    private final LongSupplier clock;
    /** Players with a "thinking" line: until when it stays, and when it was last sent. */
    private final Map<UUID, long[]> thinking = new HashMap<>();
    private final Map<UUID, Bar> bars = new HashMap<>();

    private record Bar(ServerBossEvent event, long job, String key) {}

    public Status(MinecraftServer server, LongSupplier clock) {
        this.server = server;
        this.clock = clock;
    }

    /** The game master's name as players read it. One place, so the configured display name can replace it. */
    static String name() {
        return ua.zentix.almighty.GmConfig.name();
    }

    /** An addressed message the agent took: "Almighty heard you · thinking…" on the player's actionbar. */
    public void heard(ServerPlayer player) {
        long now = clock.getAsLong();
        thinking.put(player.getUUID(), new long[] {now + THINKING_MS, now});
        player.sendSystemMessage(thinkingLine(GmMessages.language(player)), true);
    }

    /** The actionbar text of {@link #heard} in the player's language. */
    public static Component thinkingLine(String lang) {
        return GmMessages.get("almighty.status.thinking", lang, name());
    }

    /**
     * The agent answered this player or started work for them: the "thinking" line stops. {@code clear} also blanks
     * the actionbar at once; false when the answer itself may be on the actionbar (an empty line would erase it), and
     * the line then fades by itself within 3 s.
     */
    public void working(UUID player, boolean clear) {
        long[] t = thinking.remove(player);
        if (t == null || !clear || clock.getAsLong() - t[1] >= 3_000) return;
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p != null) p.sendSystemMessage(Component.empty(), true);
    }

    /** Whether the player's actionbar says the GM is thinking for them now. */
    public boolean thinking(UUID player) {
        long[] t = thinking.get(player);
        return t != null && clock.getAsLong() < t[0];
    }

    /** The player's bar, or null (tests). */
    public ServerBossEvent bar(UUID player) {
        Bar b = bars.get(player);
        return b == null ? null : b.event;
    }

    /** The job the player's bar shows, or 0. */
    public long barJob(UUID player) {
        Bar b = bars.get(player);
        return b == null ? 0 : b.job;
    }

    /** Every 10 ticks: refresh or end "thinking" lines, and each player's bar from the newest job made for them. */
    public void tick(int tickCount, List<Job> active) {
        if (tickCount % 10 != 0) return;
        long now = clock.getAsLong();
        for (Iterator<Map.Entry<UUID, long[]>> it = thinking.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) {
                it.remove();
            } else if (now >= e.getValue()[0]) {
                it.remove();
                p.sendSystemMessage(Component.empty(), true);
            } else if (now - e.getValue()[1] >= REPEAT_MS) {
                e.getValue()[1] = now;
                p.sendSystemMessage(thinkingLine(GmMessages.language(p)), true);
            }
        }
        // The newest job with progress per player.
        Map<UUID, Job> newest = new HashMap<>();
        for (Job job : active) {
            if (job.progress() < 0 || job.state().finished()) continue;
            UUID who = job.requester();
            if (who != null) newest.put(who, job);
        }
        for (Iterator<Map.Entry<UUID, Bar>> it = bars.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (newest.containsKey(e.getKey()) && server.getPlayerList().getPlayer(e.getKey()) != null) continue;
            e.getValue().event.removeAllPlayers();
            it.remove();
        }
        for (var e : newest.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) continue;
            Job job = e.getValue();
            String key = job.kind().equals("build") ? "almighty.status.building" : "almighty.status.undoing";
            Bar bar = bars.get(e.getKey());
            if (bar == null || bar.job != job.id() || !bar.key.equals(key)) {
                if (bar != null) bar.event.removeAllPlayers();
                bar = new Bar(ua.zentix.almighty.platform.Mc.bossBar(label(key, job, p), BossEvent.BossBarColor.BLUE,
                        BossEvent.BossBarOverlay.PROGRESS), job.id(), key);
                bar.event.addPlayer(p);
                bars.put(e.getKey(), bar);
                // Work for them has started: the "thinking" line has done its part.
                working(e.getKey(), true);
            } else {
                bar.event.setName(label(key, job, p));
            }
            bar.event.setProgress((float) Math.max(0, Math.min(1, job.progress())));
        }
    }

    private static Component label(String key, Job job, ServerPlayer p) {
        return GmMessages.get(key, GmMessages.language(p), String.format(Locale.ROOT, "%d", (int) Math.floor(job.progress() * 100)));
    }

    /** A soft chime only this player hears: a question that waits for their answer, or their "Done" receipt. */
    public static void chime(ServerPlayer p, boolean question) {
        var sound = net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.wrapAsHolder(question
                ? net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP : net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP);
        p.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(sound, net.minecraft.sounds.SoundSource.MASTER,
                p.getX(), p.getY(), p.getZ(), question ? 0.25f : 0.35f, question ? 1.6f : 1.2f, p.getRandom().nextLong()));
    }

    /** The player left: their bar and line go. */
    public void left(ServerPlayer player) {
        thinking.remove(player.getUUID());
        Bar b = bars.remove(player.getUUID());
        if (b != null) b.event.removeAllPlayers();
    }

    /** Server stop: every bar goes. */
    public void stop() {
        for (Bar b : bars.values()) b.event.removeAllPlayers();
        bars.clear();
        thinking.clear();
    }
}
