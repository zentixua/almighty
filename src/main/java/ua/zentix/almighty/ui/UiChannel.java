package ua.zentix.almighty.ui;

import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.clients.Wire;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.voice.AskBridge;
import ua.zentix.almighty.voice.Voice;

import com.google.gson.JsonObject;

import java.util.function.Consumer;

/**
 * The server's end of the optional client part's channel ({@link UiProtocol}). The server never speaks first: it
 * answers a client's {@code hello} and requests, and only to a player whose connection registered the channel
 * ({@link Transport#has}); vanilla clients and bots never hear a byte of it. Messages arrive on the server thread
 * (both loaders run payload handlers there). Each loader sets its {@link Transport}; the client part, when the jar is
 * also a client mod, sets {@link #client} for messages to it, so this class never names a client class.
 */
public final class UiChannel {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");

    /** How the loader sends a payload and knows whether a player's connection has the channel. */
    public interface Transport {
        boolean has(ServerPlayer player);

        void send(ServerPlayer player, UiPayload payload);
    }

    private static volatile Transport transport;
    /** The client part's receiver for server messages (set only by the client entry point); null on a server. */
    public static volatile Consumer<String> client;

    private UiChannel() {}

    public static void transport(Transport t) {
        transport = t;
    }

    /** The loader's transport (GameTest wraps it to see what would be sent). */
    public static Transport transport() {
        return transport;
    }

    /** Whether this player may be sent anything: a real, connected player whose client registered the channel. */
    public static boolean reaches(ServerPlayer player) {
        Transport t = transport;
        if (t == null || player.hasDisconnected()) return false;
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm != null && gm.bots().of(player) != null) return false;
        try {
            return t.has(player);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Players whose client said hello (so the server may tell them when voice changes). */
    private static final java.util.Set<java.util.UUID> GREETED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Players whose client's hello offered the long-text box ({@link UiProtocol#FEATURE_COMPOSE}). */
    private static final java.util.Set<java.util.UUID> COMPOSES = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The player left: forget their hello. */
    public static void left(ServerPlayer player) {
        GREETED.remove(player.getUUID());
        COMPOSES.remove(player.getUUID());
    }

    /** Opens the client part's long-text box for this player (at most {@code max} characters); false when their client has none. */
    public static boolean compose(ServerPlayer player, int max) {
        return COMPOSES.contains(player.getUUID()) && send(player, UiProtocol.compose(max));
    }

    /** The player's login is done: a hello that came before it is answered now. */
    public static void arrived(ServerPlayer player) {
        if (GREETED.contains(player.getUUID())) send(player, welcome(player, Voice.of(Mc.server(player))));
    }

    static String welcome(ServerPlayer player, Voice voice) {
        if (voice == null) return UiProtocol.welcome(null, "unavailable");
        JsonObject feature = voice.feature(player);
        return UiProtocol.welcome(feature, feature == null ? voice.offReason(player) : null);
    }

    /** Voice changed (key, enabled, model): every online player whose client said hello gets a fresh welcome. */
    public static void welcomeAgain(net.minecraft.server.MinecraftServer server) {
        Voice voice = Voice.of(server);
        for (ServerPlayer p : Logins.players(server)) {
            if (GREETED.contains(p.getUUID())) send(p, welcome(p, voice));
        }
    }

    /** Send a message to a player whose client has the channel; false (nothing sent) otherwise. */
    public static boolean send(ServerPlayer player, String message) {
        if (!reaches(player)) return false;
        transport.send(player, new UiPayload(message));
        return true;
    }

    /** A message from a player's client (server thread). Malformed or unknown messages are dropped. */
    public static void receive(ServerPlayer player, String text) {
        UiProtocol.Message m;
        try {
            m = UiProtocol.parse(text);
        } catch (UiProtocol.Malformed e) {
            LOG.debug("Almighty: dropped a malformed ui message from {}: {}", Mc.name(player.getGameProfile()), e.getMessage());
            return;
        }
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm != null && gm.bots().of(player) != null) return;
        Voice voice = Voice.of(Mc.server(player));
        switch (m.type()) {
            case Wire.EVENT, Wire.STATE, Wire.RESULT -> {
                if (gm != null) gm.clients().receive(player, m);
            }
            case UiProtocol.HELLO -> {
                GREETED.add(player.getUUID());
                if (UiProtocol.features(m).contains(UiProtocol.FEATURE_COMPOSE)) COMPOSES.add(player.getUUID());
                else COMPOSES.remove(player.getUUID());
                // A client says hello once, as it joins: before the login is done it is answered by arrived.
                if (Logins.here(player)) send(player, welcome(player, voice));
                if (gm != null) gm.clients().hello(player, UiProtocol.features(m).contains(Wire.FEATURE));
            }
            case UiProtocol.ASK -> {
                // Written in the long-text box: line breaks kept, refused whole past the cap; else spoken (voice).
                if (UiProtocol.VIA_BOX.equals(m.string("via"))) {
                    send(player, UiProtocol.askResult(ua.zentix.almighty.feed.LongText.submit(player, m.string("text")), UiProtocol.VIA_BOX));
                } else {
                    send(player, UiProtocol.askResult(AskBridge.ask(player, UiProtocol.askText(m))));
                }
            }
            case UiProtocol.VOICE_TOKEN -> {
                long n = UiProtocol.utterance(m);
                if (voice == null || !Logins.here(player)) send(player, UiProtocol.tokenRefused(n, "unavailable"));
                else voice.requestToken(player, n, reply -> send(player, reply));
            }
            case UiProtocol.VOICE_USED -> {
                if (voice != null && Logins.here(player)) voice.used(player, UiProtocol.utterance(m), m.number("seconds", Double.NaN),
                        m.number("first_partial_ms", -1), m.string("outcome"), m.number("text_length", 0));
            }
            default -> {
                // A newer client's message: ignored (its hello told it what this server understands).
            }
        }
    }
}
