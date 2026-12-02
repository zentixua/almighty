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
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * What a player sees of the game master's work for them, with vanilla's own UI only (server side, any client):
 * <ul>
 *   <li>one actionbar line per player from an addressed message the agent took ({@link #heard}) until the first
 *       real answer (VISION V2, V4; brief X5): "Almighty heard you · thinking…", then "Almighty is on it…" once the
 *       request is handed to another lane ({@link #handedOff}) or work for it starts ({@link #onIt}), and "Almighty
 *       is busy · you are #2 in line" only while the owner's limits, as the harness reports them, hold it back
 *       ({@link Requests#limit}). Sent again every {@value #REPEAT_MS} ms, so it never blinks out. It ends at the
 *       request's first {@code say} to the player, its {@code requests.done} ({@link #end}), {@code /gm stop}, logout
 *       and server stop. While a worker holds the request's lease the line stays; without one it lasts
 *       {@value #HOLD_MS} ms from its last change. Where the agent works through requests the end is never silent: a
 *       lease lost with no new holder within {@value #LOST_GRACE_MS} ms, or a request nobody took in time, is told
 *       to the player in plain words ({@link #step});</li>
 *   <li>one boss bar per player, "Building · 43%", while a build or undo made for that player's request runs
 *       (the newest such job; {@link #tick}); only that player sees it; removed when the job ends, on logout
 *       ({@link #left}) and at server stop ({@link #stop}).</li>
 * </ul>
 * Server thread only.
 */
public final class Status {
    /** Without a worker holding its request, a line lasts this long after its last change. */
    static final long HOLD_MS = 60_000;
    /** Vanilla fades an actionbar line after about 3 s: it is sent again this often while it should stay. */
    static final long REPEAT_MS = 2_000;
    /** A lost lease that no other worker took up within this long is told to the player. */
    static final long LOST_GRACE_MS = 5_000;
    /** The plain "lost" or "waiting" words go to chat at most this often per player, else to the actionbar. */
    static final long TELL_EVERY_MS = 5 * 60_000;

    /** The line a player reads. */
    public enum Line {
        THINKING("almighty.status.thinking"), ON_IT("almighty.status.on_it"),
        QUEUED("almighty.status.queued"), QUEUED_BUDGET("almighty.status.queued_budget"),
        QUEUED_MODEL("almighty.status.queued_model"), QUEUED_TPS("almighty.status.queued_tps"),
        QUEUED_CAPACITY("almighty.status.queued_capacity");

        final String key;

        Line(String key) {
            this.key = key;
        }

        /** A place-in-line line (the request waits behind the owner's limits). */
        boolean queued() {
            return this != THINKING && this != ON_IT;
        }

        /** The line for a limit's reason ({@code Limits.REASONS}): the player reads which limit holds them. */
        static Line queued(String reason) {
            return switch (reason == null ? "" : reason) {
                case "budget" -> QUEUED_BUDGET;
                case "model_limit" -> QUEUED_MODEL;
                case "tps" -> QUEUED_TPS;
                case "capacity" -> QUEUED_CAPACITY;
                default -> QUEUED;
            };
        }
    }

    /** A player's line: which, until when it stays without a holder, when it was last sent, their place in line. */
    static final class Shown {
        Line line;
        long until, sent;
        int position;
        /** GameTest: added to the clock for this line ({@link #age}). */
        long skew;
        /** Sent again at the next tick (it changed). */
        boolean dirty = true;

        Shown(Line line, long until) {
            this.line = line;
            this.until = until;
        }

        void set(Line l, long now) {
            if (l != line) dirty = true;
            line = l;
            until = now + HOLD_MS;
        }
    }

    /** What becomes of a line at a tick: it stays, ends quietly, or ends with the player told why. */
    enum Outcome { KEEP, END, LOST, WAITING }

    /**
     * One tick of a line given its request ({@code v} null: no open request). Pure, for unit tests. Where the agent
     * works through requests: a held lease keeps the line; a limit shows the place in line; a lease lost with nobody
     * taking it over, or a request left waiting past the hold, ends the line with plain words. Elsewhere the line
     * just lasts {@value #HOLD_MS} ms.
     */
    static Outcome step(Shown s, Requests.View v, long now) {
        if (v == null || !v.served()) return now >= s.until ? Outcome.END : Outcome.KEEP;
        if (v.leased()) {
            if (s.line.queued()) s.set(Line.THINKING, now);
            s.until = Math.max(s.until, now + HOLD_MS);
            return Outcome.KEEP;
        }
        if (v.position() > 0) {
            if (s.position != v.position()) s.dirty = true;
            s.position = v.position();
            s.set(Line.queued(v.limit()), now);
            return Outcome.KEEP;
        }
        // The limit was lifted: waiting to be taken, no longer behind it.
        if (s.line.queued()) s.set(Line.THINKING, now);
        if (v.lostAt() > 0 && now - v.lostAt() >= LOST_GRACE_MS) return Outcome.LOST;
        return now >= s.until ? Outcome.WAITING : Outcome.KEEP;
    }

    private final MinecraftServer server;
    private final LongSupplier clock;
    private Function<UUID, Requests.View> requests = p -> null;
    private final Map<UUID, Shown> lines = new HashMap<>();
    private final Map<UUID, Long> told = new HashMap<>();
    private final Map<UUID, Bar> bars = new HashMap<>();

    private record Bar(ServerBossEvent event, long job, String key) {}

    public Status(MinecraftServer server, LongSupplier clock) {
        this.server = server;
        this.clock = clock;
    }

    /** Where the lines read their players' requests from (scaling X1), set once the requests exist. */
    public void requests(Function<UUID, Requests.View> view) {
        this.requests = view;
    }

    /** GameTest: this player's line reads time {@code ms} later from now on (a minute passes at once, for them only). */
    public void age(UUID player, long ms) {
        Shown s = lines.get(player);
        if (s != null) s.skew += ms;
    }

    private long now() {
        return clock.getAsLong();
    }

    /** The game master's name as players read it. One place, so the configured display name can replace it. */
    static String name() {
        return ua.zentix.almighty.GmConfig.name();
    }

    /** An addressed message the agent took: "Almighty heard you · thinking…" on the player's actionbar at once. */
    public void heard(ServerPlayer player) {
        // A follow-up while the owner's limits hold the request: the place in line stays.
        Line now = line(player.getUUID());
        if (now != null && now.queued()) return;
        show(player, Line.THINKING);
    }

    /** The request was handed to another lane (the master): "Almighty is on it…" at once, with no model turn. */
    public void handedOff(UUID player) {
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p != null) show(p, Line.ON_IT);
    }

    /**
     * Work for the player started (a build or undo job, a script, any call with effects for them): a line still
     * showing becomes "on it" at once. No new line: the agent may have answered already.
     */
    public void onIt(UUID player) {
        Shown s = lines.get(player);
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (s == null || p == null) return;
        // Already "on it": more work renews the hold without sending the line again.
        if (s.line == Line.ON_IT) s.set(Line.ON_IT, now() + s.skew);
        else show(p, Line.ON_IT);
    }

    /** A worker took the player's request: a player with no line sees "thinking" again (a request back in the queue). */
    public void taken(UUID player) {
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p != null && !lines.containsKey(player)) show(p, Line.THINKING);
    }

    private void show(ServerPlayer p, Line line) {
        long now = now();
        Shown s = lines.computeIfAbsent(p.getUUID(), u -> new Shown(line, now + HOLD_MS));
        s.set(line, now + s.skew);
        send(p, s, now);
    }

    private void send(ServerPlayer p, Shown s, long now) {
        s.sent = now;
        s.dirty = false;
        p.sendSystemMessage(text(s.line, s.position, GmMessages.language(p)), true);
    }

    /** The actionbar text of {@link #heard} in the player's language. */
    public static Component thinkingLine(String lang) {
        return text(Line.THINKING, 0, lang);
    }

    /** A line's text in the player's language. */
    public static Component text(Line line, int position, String lang) {
        return line.queued()
                ? GmMessages.get(line.key, lang, name(), String.format(Locale.ROOT, "%d", position))
                : GmMessages.get(line.key, lang, name());
    }

    /**
     * The agent answered this player, closed their request or they stopped it: the line ends. {@code clear} also
     * blanks the actionbar at once; false when the answer itself may be on the actionbar (an empty line would erase
     * it), and the line then fades by itself within 3 s.
     */
    public void end(UUID player, boolean clear) {
        Shown s = lines.remove(player);
        if (s == null || !clear || now() - s.sent >= 3_000) return;
        ServerPlayer p = server.getPlayerList().getPlayer(player);
        if (p != null) p.sendSystemMessage(Component.empty(), true);
    }

    /** Whether the player's actionbar says the GM is thinking for them now. */
    public boolean thinking(UUID player) {
        return line(player) == Line.THINKING;
    }

    /** The line the player reads now, or null. */
    public Line line(UUID player) {
        Shown s = lines.get(player);
        return s == null ? null : s.line;
    }

    /** The player's place in line while the owner's limits hold their request (0: not queued). */
    public int position(UUID player) {
        Shown s = lines.get(player);
        return s == null || !s.line.queued() ? 0 : s.position;
    }

    /** When the player was last told their request was lost or left waiting (status clock), 0 if never. */
    public long toldAt(UUID player) {
        return told.getOrDefault(player, 0L);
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

    /** Every 10 ticks: refresh, change or end players' lines, and each player's bar from the newest job made for them. */
    public void tick(int tickCount, List<Job> active) {
        if (tickCount % 10 != 0) return;
        long now = now();
        for (Iterator<Map.Entry<UUID, Shown>> it = lines.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
            if (p == null) {
                it.remove();
                continue;
            }
            Shown s = e.getValue();
            long at = now + s.skew;
            Outcome o = step(s, requests.apply(e.getKey()), at);
            if (o == Outcome.KEEP) {
                if (s.dirty || now - s.sent >= REPEAT_MS) send(p, s, now);
                continue;
            }
            it.remove();
            if (o == Outcome.END) {
                p.sendSystemMessage(Component.empty(), true);
                continue;
            }
            // Never silence where the agent works through requests: the player hears plainly what happened.
            Component words = GmMessages.get(o == Outcome.LOST ? "almighty.status.lost" : "almighty.status.waiting",
                    GmMessages.language(p), name());
            boolean chat = now - told.getOrDefault(e.getKey(), Long.MIN_VALUE / 2) >= TELL_EVERY_MS;
            if (chat) {
                told.put(e.getKey(), now);
                p.sendSystemMessage(words.copy().withStyle(net.minecraft.ChatFormatting.GRAY));
                p.sendSystemMessage(Component.empty(), true);
            } else {
                p.sendSystemMessage(words, true);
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
                // Work for them has started: "on it" at once.
                onIt(e.getKey());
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
        lines.remove(player.getUUID());
        told.remove(player.getUUID());
        Bar b = bars.remove(player.getUUID());
        if (b != null) b.event.removeAllPlayers();
    }

    /** Server stop: every bar goes. */
    public void stop() {
        for (Bar b : bars.values()) b.event.removeAllPlayers();
        bars.clear();
        lines.clear();
        told.clear();
    }
}
