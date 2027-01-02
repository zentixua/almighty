package ua.zentix.almighty.client.voice;

import com.google.gson.JsonObject;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.ui.UiProtocol;
import ua.zentix.almighty.voice.Scribe;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Wires a {@link VoiceSession} to the microphone, the provider and the server: one {@link Microphone} and one
 * {@link ScribeStream} per utterance. Events from their threads are queued and applied on the client thread
 * ({@link #tick}), so the session only ever runs there. The server is asked for a token at the start of each
 * utterance (the microphone already records meanwhile) and told how long the audio was at its end.
 */
public final class VoiceController implements VoiceSession.Effects {
    private final Consumer<String> server;
    private final LongSupplier clock;
    private final Supplier<String> spoken;
    private final VoiceSession session = new VoiceSession(this);
    private final Queue<Runnable> events = new ConcurrentLinkedQueue<>();
    private Microphone mic;
    private ScribeStream stream;
    /** The utterance whose token the server is minting; 0: none. */
    private int awaitingToken;
    private boolean tokenGranted;
    /** When the current utterance started, and when its first words came back (0: not yet), client clock. */
    private long startedAt;
    private long firstWordsAt;
    /** The provider refused an address with likely languages in it; its guide does not say what a code it does not know does there. */
    private boolean likelyRefused;

    /** {@code spoken}: the languages the player likely speaks ({@link SpokenLanguages}), asked at each utterance on the client thread. */
    public VoiceController(Consumer<String> server, LongSupplier clock, Supplier<String> spoken) {
        this.server = server;
        this.clock = clock;
        this.spoken = spoken;
    }

    public VoiceSession session() {
        return session;
    }

    /** Client thread, every tick: apply queued events, then time-outs and the cap. */
    public void tick() {
        Runnable r;
        while ((r = events.poll()) != null) r.run();
        session.tick(clock.getAsLong());
    }

    @Override
    public void start(int id) {
        String own = ClientConfig.LANGUAGE.get();
        boolean named = !own.isBlank() && !own.strip().equalsIgnoreCase(SpokenLanguages.DETECTED);
        String language = named ? own : likelyRefused ? SpokenLanguages.DETECTED : spoken.get();
        ScribeStream s = new ScribeStream(language, new ScribeStream.Listener() {
            @Override
            public void event(Scribe.Event e) {
                events.add(() -> {
                    long now = clock.getAsLong();
                    if ((e.kind() == Scribe.Kind.PARTIAL || e.kind() == Scribe.Kind.COMMITTED) && id == session.id() && firstWordsAt == 0) {
                        firstWordsAt = now;
                    }
                    switch (e.kind()) {
                        case PARTIAL -> session.partial(id, e.text());
                        case COMMITTED -> session.committed(id, e.text(), now);
                        case ERROR -> {
                            if (!named && "invalid_request".equals(e.text())) likelyRefused = true;
                            session.failed(id, errorKey(e.text()), now);
                        }
                        default -> { }
                    }
                });
            }

            @Override
            public void closed() {
                events.add(() -> session.closed(id, clock.getAsLong()));
            }

            @Override
            public void failed(String key) {
                events.add(() -> session.failed(id, key, clock.getAsLong()));
            }
        });
        stream = s;
        tokenGranted = false;
        startedAt = clock.getAsLong();
        firstWordsAt = 0;
        mic = new Microphone(ClientConfig.MICROPHONE.get(), new Microphone.Sink() {
            @Override
            public void opened(int sampleRate) {
                s.rate(sampleRate);
            }

            @Override
            public void audio(byte[] pcm, int length) {
                s.audio(pcm, length);
            }

            @Override
            public void ended() {
                s.end();
            }

            @Override
            public void failed(String key) {
                events.add(() -> session.failed(id, key, clock.getAsLong()));
            }
        });
        mic.start();
        awaitingToken = id;
        server.accept(UiProtocol.voiceToken(id));
    }

    @Override
    public void stop(int id) {
        // The microphone hands over its last chunk, then the stream commits (Microphone.Sink.ended).
        if (mic != null) mic.stop();
    }

    @Override
    public void abort(int id, String outcome, int textLength) {
        if (mic != null) mic.stop();
        mic = null;
        ScribeStream s = stream;
        stream = null;
        awaitingToken = 0;
        if (s != null) {
            s.close();
            // The quota is charged by what was streamed (the server holds the reservation until told).
            // Cancelled and failed utterances are reported too: the owner's log sees every issued token's end.
            if (tokenGranted) {
                long first = firstWordsAt == 0 ? -1 : firstWordsAt - startedAt;
                server.accept(UiProtocol.voiceUsed(id, s.secondsSent(), first, outcome, textLength));
            }
        }
        tokenGranted = false;
    }

    @Override
    public void send(String text) {
        server.accept(UiProtocol.ask(text, "voice"));
    }

    /** The server's {@code voice.token_result} (client thread). */
    public void tokenResult(UiProtocol.Message m) {
        long n = UiProtocol.utterance(m);
        int id = awaitingToken;
        if (id == 0 || n != id || id != session.id() || !session.active() || stream == null) {
            // Another (cancelled) utterance's answer: its token is never used; the server hears nothing was streamed.
            if (m.string("token") != null) server.accept(UiProtocol.voiceUsed(n, 0));
            return;
        }
        awaitingToken = 0;
        String refusal = m.string("refusal");
        String token = m.string("token");
        if (refusal != null || token == null) {
            session.failed(id, "refused." + (refusal == null ? "provider_error" : refusal), clock.getAsLong());
            return;
        }
        tokenGranted = true;
        session.cap(id, (int) m.number("max_seconds", VoiceSession.DEFAULT_CAP_SECONDS));
        stream.token(token, m.string("model"));
    }

    /** The server's {@code ask.result}. */
    public void askResult(UiProtocol.Message m) {
        JsonObject b = m.body();
        if (b.has("ok") && !b.get("ok").getAsBoolean()) {
            session.notSent(b.get("refusal") instanceof com.google.gson.JsonPrimitive r ? r.getAsString() : null, clock.getAsLong());
        }
    }

    /** Leaving the server: drop whatever runs. */
    public void reset() {
        session.voiceOff();
        events.clear();
    }

    /** The provider's error types as the player's message keys. */
    static String errorKey(String type) {
        if (type == null) return "provider";
        return switch (type) {
            case "insufficient_audio_activity" -> "nothing_heard";
            case "auth_error" -> "refused.key_rejected";
            case "quota_exceeded", "rate_limited", "resource_exhausted", "queue_overflow" -> "refused.provider_busy";
            case "session_time_limit_exceeded" -> "too_long";
            default -> "provider";
        };
    }
}
