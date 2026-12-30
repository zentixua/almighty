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
 *   <li>one actionbar line per player from a line delivered to a mind ({@link #heard}) until the first real answer
 *       (VISION V2, V4; brief X5): "Almighty heard you · thinking…", then "Almighty is on it…" once work for them
 *       starts ({@link #onIt}), "Almighty is busy · you are #2 in line" while the host reports it has no room, and
 *       "Almighty has used its budget for now · you are #2 in line" while a budget holds the mind's lines (the
 *       registry's {@code Host.waiting}: which limit, and the person's place). Sent again every {@value #REPEAT_MS} ms,
 *       so it never blinks out. It ends at that mind's first {@code say} reaching the player, when the turn that read
 *       the line ends (the host's ack, {@link #end}), {@code /gm stop}, logout and server stop. While the host holds the
 *       line the line stays; without one it lasts {@value #HOLD_MS} ms from its last change, and a line no host took
 *       in that time is told to the player in plain words ({@link #step});</li>
 *   <li>one boss bar per player, "Building · 43%", while a build or undo made for that player's request runs
 *       (the newest such job; {@link #tick}); only that player sees it; removed when the job ends, on logout
 *       ({@link #left}) and at server stop ({@link #stop}).</li>
 * </ul>
 * Server thread only.
 */
public final class Status {
    /**
     * The longest a line waits with the actionbar alone. Without a worker holding its request it lasts this long after
     * its last change, then the player is told in chat; a hold whose named end is further away is told in chat at once, with
     * how long (game 08.12: a weekly model limit showed only on the actionbar, then not at all, and the owner asked "are you
     * there?" three times). No setting (#697): a provider's per-minute limits end within it, and any longer wait needs words.
     */
    static final long HOLD_MS = 60_000;
    /** Vanilla fades an actionbar line after about 3 s: it is sent again this often while it should stay. */
    static final long REPEAT_MS = 2_000;
    /** The plain "waiting" words go to chat at most this often per player, else to the actionbar. */
    static final long TELL_EVERY_MS = 5 * 60_000;
    /** A hold's end that moves by at most this is the same hold, not told again. */
    static final long RETELL_MS = 60_000;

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
        /** The end of the last hold told in chat ({@link #tellHeld}), 0: none, -1: a hold with no end named. */
        long toldUntil;
        /** When a host's limit began holding this line as seen here, 0: not held. */
        long heldSince;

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
    enum Outcome { KEEP, END, WAITING }

    /**
     * One tick of a line given the person's unacked line to a mind ({@code w} null: none). Pure, for unit tests. The
     * host holding it keeps the line; a limit shows which and the place in line; a line no host took past the hold
     * ends with plain words. With no line to a mind it just lasts {@value #HOLD_MS} ms.
     */
    static Outcome step(Shown s, ua.zentix.almighty.mind.Host.Waiting w, long now) {
        if (w == null) return now >= s.until ? Outcome.END : Outcome.KEEP;
        if (w.taken()) {
            if (s.line.queued()) s.set(Line.THINKING, now);
            s.until = Math.max(s.until, now + HOLD_MS);
            return Outcome.KEEP;
        }
        if (w.position() > 0) {
            if (s.position != w.position()) s.dirty = true;
            s.position = w.position();
            s.set(Line.queued(w.limit()), now);
            return Outcome.KEEP;
        }
        // The limit was lifted: waiting for the host to take it, no longer behind it.
        if (s.line.queued()) s.set(Line.THINKING, now);
        return now >= s.until ? Outcome.WAITING : Outcome.KEEP;
    }

    /**
     * Whether this hold goes to chat now: a host's limit holds the line, and either the host named its end, more
     * than {@value #HOLD_MS} ms ahead, and this end was not told yet (a later end is a new hold), or no end is
     * named and the hold has lasted {@value #HOLD_MS} ms (told once). Pure but for {@code s}.
     */
    static boolean tellHeld(Shown s, ua.zentix.almighty.mind.Host.Waiting w, long now) {
        if (w == null || w.limit() == null || !s.line.queued()) {
            s.heldSince = 0;
            return false;
        }
        if (s.heldSince == 0) s.heldSince = now;
        if (w.until() > 0) {
            // A new hold only when its end moves by more than a minute (a quick retry's 429 names an end a moment later).
            if (w.leftMs() <= HOLD_MS || (s.toldUntil > 0 && Math.abs(w.until() - s.toldUntil) <= RETELL_MS)) return false;
            s.toldUntil = w.until();
            return true;
        }
        if (s.toldUntil != 0 || now - s.heldSince < HOLD_MS) return false;
        s.toldUntil = -1;
        return true;
    }

    /** The chat words for a held line: which limit, for about how long (leftMs 0: unknown), and that the line is kept. */
    public static Component held(Line line, long leftMs, String lang) {
        if (leftMs <= 0) return GmMessages.get("almighty.status.held_open", lang, name());
        String key = line == Line.QUEUED_MODEL ? "almighty.status.held_model"
                : line == Line.QUEUED_BUDGET ? "almighty.status.held_budget" : "almighty.status.held";
        long minutes = Math.max(1, (leftMs + 59_999) / 60_000);
        Component left = minutes < 90
                ? GmMessages.get("almighty.status.minutes", lang, String.format(Locale.ROOT, "%d", minutes))
                : GmMessages.get("almighty.status.hours", lang, String.format(Locale.ROOT, "%d", Math.round(minutes / 60.0)));
        return GmMessages.get(key, lang, name(), left);
    }

    private final MinecraftServer server;
    private final LongSupplier clock;
    private Function<UUID, ua.zentix.almighty.mind.Host.Waiting> waiting = p -> null;
    private final Map<UUID, Shown> lines = new HashMap<>();
    private final Map<UUID, Long> told = new HashMap<>();
    private final Map<UUID, Bar> bars = new HashMap<>();

    private record Bar(ServerBossEvent event, long job, String key) {}

    public Status(MinecraftServer server, LongSupplier clock) {
        this.server = server;
        this.clock = clock;
    }

    /** Where the lines read the person's unacked line to a mind (gm-sessions WP3), set once the minds exist. */
    public void waiting(Function<UUID, ua.zentix.almighty.mind.Host.Waiting> view) {
        this.waiting = view;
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

    /** A line delivered to a mind: "Almighty heard you · thinking…" on the player's actionbar at once. */
    public void heard(ServerPlayer player) {
        // A follow-up while the owner's limits hold the request: the place in line stays.
        Line now = line(player.getUUID());
        if (now != null && now.queued()) return;
        show(player, Line.THINKING);
    }

    /**
     * Work for the player started (a build or undo job, a script, any call with effects for them): a line still
     * showing becomes "on it" at once. No new line: the agent may have answered already.
     */
    public void onIt(UUID player) {
        Shown s = lines.get(player);
        ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, player);
        if (s == null || p == null) return;
        // Already "on it": more work renews the hold without sending the line again.
        if (s.line == Line.ON_IT) s.set(Line.ON_IT, now() + s.skew);
        else show(p, Line.ON_IT);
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
        ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, player);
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

    /** The player's place in line while a limit holds their line (0: not queued). */
    public int position(UUID player) {
        Shown s = lines.get(player);
        return s == null || !s.line.queued() ? 0 : s.position;
    }

    /** When the player was last told their line was left waiting (status clock), 0 if never. */
    public long toldAt(UUID player) {
        return told.getOrDefault(player, 0L);
    }

    /** The player's bar, or null (tests). */
    public ServerBossEvent bar(UUID player) {
        Bar b = bars.get(player);
        return b == null ? null : b.event;
    }

    /** Every 10 ticks: refresh, change or end players' lines, and each player's bar from the newest job made for them. */
    public void tick(int tickCount, List<Job> active) {
        if (tickCount % 10 != 0) return;
        long now = now();
        for (Iterator<Map.Entry<UUID, Shown>> it = lines.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, e.getKey());
            if (p == null) {
                it.remove();
                continue;
            }
            Shown s = e.getValue();
            long at = now + s.skew;
            ua.zentix.almighty.mind.Host.Waiting w = waiting.apply(e.getKey());
            Outcome o = step(s, w, at);
            if (o == Outcome.KEEP) {
                if (tellHeld(s, w, at)) p.sendSystemMessage(held(s.line, s.toldUntil < 0 ? 0 : w.leftMs(), GmMessages.language(p)).copy().withStyle(net.minecraft.ChatFormatting.GRAY));
                if (s.dirty || now - s.sent >= REPEAT_MS) send(p, s, now);
                continue;
            }
            it.remove();
            if (o == Outcome.END) {
                p.sendSystemMessage(Component.empty(), true);
                continue;
            }
            // Never silence: a line no host took in time is told plainly.
            Component words = GmMessages.get("almighty.status.waiting", GmMessages.language(p), name());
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
            if (newest.containsKey(e.getKey()) && ua.zentix.almighty.policy.Logins.player(server, e.getKey()) != null) continue;
            e.getValue().event.removeAllPlayers();
            it.remove();
        }
        for (var e : newest.entrySet()) {
            ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, e.getKey());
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
