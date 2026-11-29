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
import java.util.Set;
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
    /** Players whose token is being minted: one at a time each. */
    private final Set<UUID> minting = ConcurrentHashMap.newKeySet();
    private volatile VoiceKey.Loaded key;

    Voice(MinecraftServer server, Path keyFile, ElevenLabs provider) {
        this.server = server;
        this.keyFile = keyFile;
        this.provider = provider;
        this.key = VoiceKey.read(keyFile);
    }

    /** Server start: the key from {@code <configDir>/voice.key}. */
    public static void start(MinecraftServer server, Path configDir) {
        current = new Voice(server, configDir.resolve(VoiceKey.FILE), new ElevenLabs());
        if (current.key != null) LOG.info("Almighty voice: {} key loaded", current.key.provider());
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
    }

    public void clearKey() throws java.io.IOException {
        VoiceKey.clear(keyFile);
        key = null;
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
        o.addProperty("minutes_used_today", Math.round(quota.usedToday() / 6.0) / 10.0);
        o.addProperty("server_minutes_per_day", VoiceConfig.SERVER_MINUTES_PER_DAY.get());
        o.addProperty("player_minutes_per_hour", VoiceConfig.PLAYER_MINUTES_PER_HOUR.get());
        return o;
    }

    /** Whether this player may use voice now (right only; quotas are checked per token). */
    public boolean allowed(ServerPlayer player) {
        return Nodes.holds(player.getUUID(), Node.VOICE);
    }

    /** {@code welcome}'s voice feature for this player, or null (off, no key, or no right). */
    public JsonObject feature(ServerPlayer player) {
        if (!on() || !allowed(player)) return null;
        JsonObject o = new JsonObject();
        o.addProperty("provider", providerId());
        o.addProperty("model", ElevenLabs.MODEL);
        int left = quota.left(player.getUUID(), perHour(), perDay());
        o.addProperty("minutes_left", left / 60);
        o.addProperty("seconds_left", left);
        o.addProperty("max_seconds", VoiceQuota.MAX_UTTERANCE);
        return o;
    }

    /**
     * A player's {@code voice.token}: answered through {@code reply} (a payload text) on the server thread, at once
     * when refused, else when the provider answers.
     */
    public void requestToken(ServerPlayer player, Consumer<String> reply) {
        UUID id = player.getUUID();
        VoiceKey.Loaded k = key;
        if (!VoiceConfig.ENABLED.get()) {
            reply.accept(UiProtocol.tokenRefused("disabled"));
            return;
        }
        if (k == null) {
            reply.accept(UiProtocol.tokenRefused("no_key"));
            return;
        }
        if (!allowed(player)) {
            reply.accept(UiProtocol.tokenRefused("rights"));
            return;
        }
        if (!minting.add(id)) {
            reply.accept(UiProtocol.tokenRefused("busy"));
            return;
        }
        VoiceQuota.Reservation r = quota.reserve(id, perHour(), perDay());
        if (!r.granted()) {
            minting.remove(id);
            reply.accept(UiProtocol.tokenRefused(r.refusal()));
            return;
        }
        provider.mint(k.secret(), r.seconds()).whenComplete((token, error) -> server.execute(() -> {
            minting.remove(id);
            if (error != null) {
                quota.refund(id);
                String reason = error instanceof ElevenLabs.MintException m ? m.reason()
                        : error.getCause() instanceof ElevenLabs.MintException m ? m.reason() : "provider_error";
                // The exception's message never holds the key (ElevenLabs.MintException).
                LOG.warn("Almighty voice: no token for {}: {}", ua.zentix.almighty.platform.Mc.name(player.getGameProfile()),
                        error.getCause() != null ? error.getCause().getMessage() : error.getMessage());
                reply.accept(UiProtocol.tokenRefused(reason));
                return;
            }
            reply.accept(UiProtocol.tokenResult(token, k.provider(), ElevenLabs.MODEL, ElevenLabs.TOKEN_MS, r.seconds()));
        }));
    }

    /** The client's report of how long it streamed. */
    public void used(ServerPlayer player, double seconds) {
        quota.settle(player.getUUID(), seconds);
    }

    VoiceQuota quota() {
        return quota;
    }
}
