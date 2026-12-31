package ua.zentix.almighty.voice;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.ui.UiProtocol;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Voice to the game master (optional client part): the server hands a player's client a single-use speech-to-text
 * token minted with the owner's key, within the player's right ({@link Node#VOICE}) and the speech quotas
 * ({@link VoiceQuota}); the client streams the player's speech to the provider and sends the final text back as an
 * {@code ask}, which goes the way of {@code /gm} ({@link AskBridge}). One instance per server run. Token requests are
 * answered on the server thread; the provider is called on {@code java.net.http} threads.
 */
public final class Voice {
    static final Logger LOG = LoggerFactory.getLogger("almighty");

    private static volatile Voice current;

    private final MinecraftServer server;
    private final Path keyFile;
    private final ElevenLabs provider;
    private final VoiceQuota quota = new VoiceQuota(System::currentTimeMillis);
    /** Tokens being minted per player: at most {@link #MINTING_PER_PLAYER} at once. */
    private final java.util.Map<UUID, Integer> minting = new ConcurrentHashMap<>();
    /** A cancelled utterance's token may still be on its way when the player speaks again. */
    static final int MINTING_PER_PLAYER = 2;
    private volatile VoiceKey.Loaded key;
    /** The newest realtime Scribe model ElevenLabs listed (null: none listed, the usual case; see ScribeModels). */
    private volatile String discovered;
    private volatile long discoveredAt;
    static final long DISCOVERY_MS = 24 * 3_600_000L;

    Voice(MinecraftServer server, Path keyFile, ElevenLabs provider) {
        this.server = server;
        this.keyFile = keyFile;
        this.provider = provider;
        this.key = VoiceKey.read(keyFile);
        this.shown = shownNow();
    }

    /** Server start: the key from {@code <configDir>/voice.key}. */
    public static void start(MinecraftServer server, Path configDir) {
        current = new Voice(server, configDir.resolve(VoiceKey.FILE), new ElevenLabs());
        if (current.key != null) LOG.info("Almighty voice: {} key loaded", current.key.provider());
        current.discover();
    }

    /** Server start with another provider address (GameTest: a local stand-in for the provider). */
    public static Voice start(MinecraftServer server, Path configDir, ElevenLabs provider) {
        current = new Voice(server, configDir.resolve(VoiceKey.FILE), provider);
        return current;
    }

    public static void stop(MinecraftServer server) {
        Voice v = current;
        if (v != null && v.server == server) current = null;
    }

    /** This server run's voice, or null before start and after stop. */
    public static Voice of(MinecraftServer server) {
        Voice v = current;
        return v != null && v.server == server ? v : null;
    }

    public Path keyFile() {
        return keyFile;
    }

    /** Set the key (the console's {@code /almighty voice key}); written to the key file first. */
    public void key(String providerId, Secret secret) throws java.io.IOException {
        VoiceKey.write(keyFile, providerId, secret);
        key = new VoiceKey.Loaded(providerId, secret);
        discoveredAt = 0;
        discover();
        tick();
    }

    public void clearKey() throws java.io.IOException {
        VoiceKey.clear(keyFile);
        key = null;
        tick();
    }

    /**
     * Ask the provider's model listing, off the server thread, at most once a day (and when the key changes): if it
     * ever lists a realtime Scribe model newer than the newest known, "auto" uses it. One log line either way.
     */
    void discover() {
        VoiceKey.Loaded k = key;
        long now = System.currentTimeMillis();
        if (k == null || now - discoveredAt < DISCOVERY_MS) return;
        discoveredAt = now;
        provider.listModels(k.secret()).thenAccept(body -> {
            String newest = body == null ? null : ScribeModels.newest(body);
            discovered = newest;
            LOG.info("Almighty voice: model {} ({})", model(), newest != null ? "the newest realtime model ElevenLabs lists"
                    : body == null ? "model list unavailable; the newest known" : "ElevenLabs lists no realtime speech models; the newest known");
        });
    }

    /** The realtime model a token is for now: {@code [voice] model}, or with "auto" the newest discovered or known. */
    public String model() {
        return ScribeModels.resolve(VoiceConfig.MODEL.get(), discovered);
    }

    /** Whether voice is offered at all: enabled in the config and a key set. */
    public boolean on() {
        return VoiceConfig.ENABLED.get() && key != null;
    }

    public String providerId() {
        VoiceKey.Loaded k = key;
        return k == null ? ElevenLabs.ID : k.provider();
    }

    static int perHour() {
        return VoiceConfig.PLAYER_MINUTES_PER_HOUR.get() * 60;
    }

    static int perDay() {
        return VoiceConfig.SERVER_MINUTES_PER_DAY.get() * 60;
    }

    /** {@code status}'s {@code voice} block and {@code /almighty voice}: no key material, only whether one is set. */
    public JsonObject status() {
        JsonObject o = new JsonObject();
        o.addProperty("provider", providerId());
        o.addProperty("enabled", VoiceConfig.ENABLED.get());
        o.addProperty("key_set", key != null);
        o.addProperty("model", model());
        o.addProperty("minutes_used_today", Math.round(quota.usedToday() / 6.0) / 10.0);
        o.addProperty("server_minutes_per_day", VoiceConfig.SERVER_MINUTES_PER_DAY.get());
        o.addProperty("player_minutes_per_hour", VoiceConfig.PLAYER_MINUTES_PER_HOUR.get());
        return o;
    }

    /** Whether this player may use voice now (right only; quotas are checked per token). */
    public boolean allowed(ServerPlayer player) {
        return Nodes.holds(player.getUUID(), Node.VOICE);
    }

    /** Why voice is off for this player ({@code disabled}, {@code no_key}, {@code rights}), or null when it is on. */
    public String offReason(ServerPlayer player) {
        if (!VoiceConfig.ENABLED.get()) return "disabled";
        if (key == null) return "no_key";
        if (!allowed(player)) return "rights";
        return null;
    }

    /** What voice looks like to players now (enabled, key set): a change re-sends every greeted client its welcome. */
    private String shown;

    private String shownNow() {
        return VoiceConfig.ENABLED.get() + "/" + (key != null) + "/" + VoiceConfig.MODEL.get();
    }

    /** Server thread, once a second and after a key change: tell greeted clients when voice turned on or off. */
    public void tick() {
        String now = shownNow();
        if (now.equals(shown)) return;
        shown = now;
        ua.zentix.almighty.ui.UiChannel.welcomeAgain(server);
    }

    /** {@code welcome}'s voice feature for this player, or null (off, no key, or no right). */
    public JsonObject feature(ServerPlayer player) {
        if (!on() || !allowed(player)) return null;
        JsonObject o = new JsonObject();
        o.addProperty("provider", providerId());
        o.addProperty("model", model());
        int left = quota.left(player.getUUID(), perHour(), perDay());
        o.addProperty("minutes_left", left / 60);
        o.addProperty("seconds_left", left);
        o.addProperty("max_seconds", VoiceConfig.UTTERANCE_SECONDS.get());
        return o;
    }

    /**
     * A player's {@code voice.token}: answered through {@code reply} (a payload text) on the server thread, at once
     * when refused, else when the provider answers.
     */
    public void requestToken(ServerPlayer player, long n, Consumer<String> reply) {
        UUID id = player.getUUID();
        VoiceKey.Loaded k = key;
        Consumer<String> answer = reply;
        reply = text -> {
            if (text.contains("\"refusal\"")) {
                try {
                    String why = UiProtocol.parse(text).string("refusal");
                    LOG.info(refusalLine(ua.zentix.almighty.platform.Mc.name(player.getGameProfile()), id, providerId(), why));
                } catch (UiProtocol.Malformed ignored) {
                    // Our own message: always well formed.
                }
            }
            answer.accept(text);
        };
        Consumer<String> out = reply;
        discover();
        if (!VoiceConfig.ENABLED.get()) {
            reply.accept(UiProtocol.tokenRefused(n, "disabled"));
            return;
        }
        if (k == null) {
            reply.accept(UiProtocol.tokenRefused(n, "no_key"));
            return;
        }
        if (!allowed(player)) {
            reply.accept(UiProtocol.tokenRefused(n, "rights"));
            return;
        }
        if (n < 0) {
            reply.accept(UiProtocol.tokenRefused(n, "busy"));
            return;
        }
        if (minting.merge(id, 1, Integer::sum) > MINTING_PER_PLAYER) {
            done(id);
            reply.accept(UiProtocol.tokenRefused(n, "busy"));
            return;
        }
        VoiceQuota.Reservation r = quota.reserve(id, n, perHour(), perDay(), VoiceConfig.UTTERANCE_SECONDS.get());
        if (!r.granted()) {
            done(id);
            reply.accept(UiProtocol.tokenRefused(n, r.refusal()));
            return;
        }
        provider.mint(k.secret(), r.seconds()).whenComplete((token, error) -> server.execute(() -> {
            Consumer<String> send = out;
            done(id);
            if (error != null) {
                quota.refund(id, n);
                String reason = error instanceof ElevenLabs.MintException m ? m.reason()
                        : error.getCause() instanceof ElevenLabs.MintException m ? m.reason() : "provider_error";
                // The exception's message never holds the key (ElevenLabs.MintException).
                LOG.warn("Almighty voice: no token for {}: {}", ua.zentix.almighty.platform.Mc.name(player.getGameProfile()),
                        error.getCause() != null ? error.getCause().getMessage() : error.getMessage());
                send.accept(UiProtocol.tokenRefused(n, reason));
                return;
            }
            quota.issued(id, n);
            send.accept(UiProtocol.tokenResult(n, token, k.provider(), model(), ElevenLabs.TOKEN_MS, r.seconds()));
        }));
    }

    private void done(UUID id) {
        minting.computeIfPresent(id, (k, c) -> c <= 1 ? null : c - 1);
    }

    /**
     * The client's report of utterance {@code n}: how long it streamed (settles the quota) and, for the owner's log,
     * when the first words came back, how it ended and how long the text was. Untrusted: only a report for an issued
     * token counts, numbers are clamped, the outcome is one of the client's known keys ({@link #OUTCOMES}).
     */
    public void used(ServerPlayer player, long n, double seconds, double firstPartialMs, String outcome, double textLength) {
        if (!quota.settle(player.getUUID(), n, seconds)) return;
        LOG.info(usageLine(ua.zentix.almighty.platform.Mc.name(player.getGameProfile()), player.getUUID(), providerId(),
                firstPartialMs, seconds, outcome, textLength));
    }

    /** How an utterance may end, as the client reports it; anything else is logged as {@code unknown}. */
    static final java.util.Set<String> OUTCOMES = java.util.Set.of("sent", "sent:too_long", "again", "cancelled", "error:no_mic", "error:network",
            "error:provider", "error:nothing_heard", "error:not_sent", "error:too_long", "error:refused.key_rejected",
            "error:refused.provider_busy", "error:refused.provider_error", "error:refused.busy");

    /**
     * One INFO line per finished utterance: player, provider, time to the first words, speech length, outcome, text
     * length. Never the audio, the text, a token or the key: every client value is a clamped number or a known word.
     */
    static String usageLine(String name, UUID id, String provider, double firstPartialMs, double seconds, String outcome, double textLength) {
        long first = Double.isFinite(firstPartialMs) && firstPartialMs >= 0 ? (long) Math.min(firstPartialMs, 600_000) : -1;
        double speech = Double.isFinite(seconds) ? Math.max(0, Math.min(seconds, VoiceConfig.UTTERANCE_SECONDS.get() + ElevenLabs.SESSION_GRACE)) : -1;
        long length = Double.isFinite(textLength) ? (long) Math.max(0, Math.min(textLength, UiProtocol.MAX_ASK)) : 0;
        String how = outcome != null && OUTCOMES.contains(outcome) ? outcome : "unknown";
        return String.format(java.util.Locale.ROOT, "Almighty voice: %s (%s) %s, first words %s, speech %.1f s, %s, text %d characters",
                plainName(name), id, provider, first < 0 ? "none" : first + " ms", speech, how, length);
    }

    /** One INFO line per refused token request (quota, rights, no key, provider error …). */
    static String refusalLine(String name, UUID id, String provider, String reason) {
        String why = reason != null && reason.matches("[a-z_]{1,32}") ? reason : "unknown";
        return String.format(java.util.Locale.ROOT, "Almighty voice: %s (%s) %s, token refused: %s", plainName(name), id, provider, why);
    }

    /** A player name as the log shows it: name characters only (the profile's, never client text). */
    private static String plainName(String name) {
        return name == null ? "?" : name.replaceAll("[^A-Za-z0-9_.*-]", "?");
    }

    VoiceQuota quota() {
        return quota;
    }
}
