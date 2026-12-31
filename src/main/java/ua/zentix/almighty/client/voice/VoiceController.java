package ua.zentix.almighty.client.voice;

import com.google.gson.JsonObject;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.ui.UiProtocol;
import ua.zentix.almighty.voice.Scribe;

import java.util.Locale;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Wires a {@link VoiceSession} to the microphone, the provider and the server: one {@link Microphone} and one
 * {@link ScribeStream} per utterance, and a second stream if the line is read again ({@link Languages}). Events from their
 * threads are queued and applied on the client thread ({@link #tick}), so the session only ever runs there. The server is
 * asked for a token at the start of each reading (the microphone already records meanwhile) and told how long the audio
 * was at its end.
 */
public final class VoiceController implements VoiceSession.Effects {
    private final Consumer<String> server;
    private final LongSupplier clock;
    private final Supplier<String> gameLanguage;
    private final VoiceSession session = new VoiceSession(this);
    private final Queue<Runnable> events = new ConcurrentLinkedQueue<>();
    private Microphone mic;
    private ScribeStream stream;
    /** The number of the current reading, and of its token: a second reading of an utterance has its own. */
    private long reading;
    /** The server is minting this reading's token. */
    private boolean awaitingToken;
    private boolean tokenGranted;
    /** When the current utterance started, and when its first words came back (0: not yet), client clock. */
    private long startedAt;
    private long firstWordsAt;

    /** {@code gameLanguage}: the language the player's game is in, as the game names it ({@code ru_ru}). */
    public VoiceController(Consumer<String> server, LongSupplier clock, Supplier<String> gameLanguage) {
        this.server = server;
        this.gameLanguage = gameLanguage;
        this.clock = clock;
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
        ScribeStream s = new ScribeStream(ClientConfig.LANGUAGE.get(), new Listener(id, ++reading));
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
        askToken();
    }

    private void askToken() {
        awaitingToken = true;
        server.accept(UiProtocol.voiceToken(reading));
    }

    /** One reading's events, applied on the client thread; those of a reading that is over are dropped. */
    private final class Listener implements ScribeStream.Listener {
        private final int id;
        private final long of;

        Listener(int id, long of) {
            this.id = id;
            this.of = of;
        }

        private void later(LongConsumer event) {
            events.add(() -> {
                if (of == reading) event.accept(clock.getAsLong());
            });
        }

        @Override
        public void event(Scribe.Event e) {
            later(now -> {
                if ((e.kind() == Scribe.Kind.PARTIAL || e.kind() == Scribe.Kind.COMMITTED) && id == session.id() && firstWordsAt == 0) {
                    firstWordsAt = now;
                }
                switch (e.kind()) {
                    case PARTIAL -> session.partial(id, e.text());
                    case COMMITTED -> session.committed(id, e.text(), now);
                    case DETAILS -> session.details(id, e.text(), e.language(), e.logprob(), e.words(), now);
                    case ERROR -> session.failed(id, errorKey(e.text()), now);
                    default -> { }
                }
            });
        }

        @Override
        public void closed() {
            later(now -> session.closed(id, now));
        }

        @Override
        public void failed(String key) {
            later(now -> session.failed(id, key, now));
        }
    }

    /** With languages named in the setting nothing is in doubt: they are a limit the player set. */
    private static boolean auto() {
        String set = ClientConfig.LANGUAGE.get();
        return set.isBlank() || set.equalsIgnoreCase("auto");
    }

    @Override
    public boolean again(int id, Hearing heard) {
        ScribeStream s = stream;
        if (s == null || !auto()) return false;
        Set<String> known = new Languages(ClientConfig.HEARD.get()).known(gameLanguage.get(), Locale.getDefault().getLanguage());
        if (!Languages.doubtful(heard, s.spokenSeconds(), known)) return false;
        over("again", 0);
        firstWordsAt = 0;
        startedAt = clock.getAsLong();
        stream = s.again(String.join(",", known), new Listener(id, ++reading));
        askToken();
        return true;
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
        over(outcome, textLength);
    }

    /** A reading is over: close its connection and report it. */
    private void over(String outcome, int textLength) {
        ScribeStream s = stream;
        stream = null;
        awaitingToken = false;
        if (s != null) {
            s.close();
            // The quota is charged by what was streamed (the server holds the reservation until told).
            // Cancelled and failed utterances are reported too: the owner's log sees every issued token's end.
            if (tokenGranted) {
                long first = firstWordsAt == 0 ? -1 : firstWordsAt - startedAt;
                server.accept(UiProtocol.voiceUsed(reading, s.secondsSent(), first, outcome, textLength));
            }
        }
        tokenGranted = false;
    }

    @Override
    public void send(Hearing heard, String text) {
        if (auto() && !heard.languages().isEmpty()) {
            Languages lines = new Languages(ClientConfig.HEARD.get());
            lines.learn(heard.languages());
            ClientConfig.HEARD.set(lines.heard());
            ClientConfig.save.run();
        }
        server.accept(UiProtocol.ask(text, "voice"));
    }

    /** The server's {@code voice.token_result} (client thread). */
    public void tokenResult(UiProtocol.Message m) {
        long n = UiProtocol.utterance(m);
        int id = session.id();
        if (!awaitingToken || n != reading || !session.active() || stream == null) {
            // Another (cancelled) utterance's answer: its token is never used; the server hears nothing was streamed.
            if (m.string("token") != null) server.accept(UiProtocol.voiceUsed(n, 0));
            return;
        }
        awaitingToken = false;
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
