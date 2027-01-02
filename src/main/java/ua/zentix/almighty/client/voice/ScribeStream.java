package ua.zentix.almighty.client.voice;

import ua.zentix.almighty.voice.ElevenLabs;
import ua.zentix.almighty.voice.Scribe;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * One utterance's audio on its way to the provider: chunks from the microphone wait until both the token and the
 * line's sample rate are known, then go over the provider's WebSocket in order ({@code java.net.http}, its own
 * threads); the last chunk carries the commit. Events come back through {@link Listener} on the WebSocket's thread.
 * Thread-safe: the microphone thread, the network threads and the client thread all call it.
 */
public final class ScribeStream {
    /** What the provider says, and the end of the connection. */
    public interface Listener {
        void event(Scribe.Event event);

        void closed();

        void failed(String key);
    }

    /** The provider's base address (tests and the smoke tool may point elsewhere). */
    static volatile URI api = ElevenLabs.API;
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    private String language;
    private final Listener listener;
    /** A chunk waiting for the socket, and whether it commits. */
    private record Pending(byte[] pcm, boolean commit) {}

    private final List<Pending> waiting = new ArrayList<>();
    /** What was sent before the session started, kept for {@link #withoutLanguages}; null: no longer. */
    private List<Pending> unheard;
    /** The connection that counts: an earlier one's events and failures are nobody's. */
    private int attempt;
    private byte[] last;
    private String token;
    private String model;
    /** Commit strategy override (the smoke tool); null: the model's. */
    private String strategy;
    private int rate;
    private boolean connecting;
    private boolean ending;
    private boolean closed;
    private long samplesSent;
    private WebSocket socket;
    private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);

    public ScribeStream(String language, Listener listener) {
        this(language, false, listener);
    }

    /** {@code likely}: the languages are a guess ({@link SpokenLanguages}), which may hold a code the provider does not take. */
    public ScribeStream(String language, boolean likely, Listener listener) {
        this.language = language;
        this.unheard = likely && !SpokenLanguages.DETECTED.equals(language) ? new ArrayList<>() : null;
        this.listener = listener;
    }

    public synchronized void token(String token) {
        token(token, null);
    }

    /** The server's token and the model it chose for it (null: the newest known). */
    public synchronized void token(String token, String model) {
        this.token = token;
        this.model = model;
        connectIfReady();
    }

    /** A commit strategy other than the model's (tools only). */
    public synchronized void strategy(String strategy) {
        this.strategy = strategy;
    }

    public synchronized void rate(int rate) {
        this.rate = rate;
        connectIfReady();
    }

    /** A chunk of mono PCM at {@link #rate}. The newest is held back so the commit can ride on it. */
    public synchronized void audio(byte[] pcm, int length) {
        if (closed || ending) return;
        byte[] chunk = length == pcm.length ? pcm : java.util.Arrays.copyOf(pcm, length);
        if (last != null) queue(last, false);
        last = chunk;
    }

    /** No more audio: commit with the last chunk (or a short silence). */
    public synchronized void end() {
        if (closed || ending) return;
        ending = true;
        int r = Math.max(rate, 16000);
        // The provider refuses a commit of under 0.3 s of uncommitted audio (commit_throttled, and it closes the session,
        // dropping the answer), so the final commit carries 0.3 s of silence after the last chunk.
        byte[] tail = last == null ? new byte[0] : last;
        queue(java.util.Arrays.copyOf(tail, tail.length + r * 3 / 10 * 2), true);
        last = null;
        // Then a marker: 0.5 s of silence, committed too. The provider answers commits in order, its own (silence, turns)
        // included, and the marker's answer is empty, so the first empty commit after the end means every answer due
        // has arrived (VoiceSession.committed).
        queue(new byte[r / 2 * 2], true);
    }

    /** Close now (cancel, done, or failure). */
    public synchronized void close() {
        if (closed) return;
        closed = true;
        waiting.clear();
        WebSocket s = socket;
        if (s != null) {
            sending.whenComplete((v, e) -> s.sendClose(WebSocket.NORMAL_CLOSURE, "done").exceptionally(x -> null));
        }
    }

    /** Seconds of audio sent to the provider (what the server is told was used). */
    public synchronized double secondsSent() {
        return rate == 0 ? 0 : samplesSent / (double) rate;
    }

    private void queue(byte[] chunk, boolean commit) {
        if (socket == null) {
            waiting.add(new Pending(chunk, commit));
            return;
        }
        send(chunk, commit);
    }

    private void send(byte[] chunk, boolean commit) {
        WebSocket s = socket;
        int of = attempt;
        if (unheard != null) unheard.add(new Pending(chunk, commit));
        String message = Scribe.chunk(chunk, chunk.length, rate, commit);
        samplesSent += chunk.length / 2;
        // One send at a time, in order (WebSocket allows a single outstanding send).
        sending = sending.thenCompose(v -> s.sendText(message, true)).exceptionally(e -> {
            synchronized (this) {
                // Before the session started a refusal may be on its way; the receiving side says how the connection ended.
                if (of == attempt && unheard != null) return null;
            }
            fail(of, "network");
            return null;
        });
    }

    private void connectIfReady() {
        if (closed || connecting || token == null || rate == 0) return;
        connecting = true;
        int of = ++attempt;
        URI uri = ElevenLabs.realtime(api, token, model, rate, language, strategy);
        HTTP.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8)).buildAsync(uri, new Receiver(of))
                .whenComplete((ws, error) -> {
                    if (error != null) {
                        fail(of, "network");
                        return;
                    }
                    opened(of, ws);
                });
    }

    /**
     * The provider refused the address for a language it does not take. It does so before it looks at the token (seen on
     * 02.01.2027: a dummy token is refused only when the language is good), so the same one opens a session that detects the
     * language, and what was said goes there whole.
     */
    private synchronized boolean withoutLanguages(int of) {
        if (closed || of != attempt || unheard == null) return false;
        attempt++; // first: cutting the refused connection fails what is still being sent there
        language = null;
        waiting.addAll(0, unheard);
        unheard = null;
        samplesSent = 0;
        WebSocket refused = socket;
        socket = null;
        if (refused != null) refused.abort();
        sending = CompletableFuture.completedFuture(null);
        connecting = false;
        connectIfReady();
        return true;
    }

    private synchronized void opened(int of, WebSocket ws) {
        if (closed || of != attempt) {
            ws.abort();
            return;
        }
        socket = ws;
        List<Pending> backlog = new ArrayList<>(waiting);
        waiting.clear();
        for (Pending p : backlog) send(p.pcm(), p.commit());
    }

    private void fail(int of, String key) {
        boolean first;
        synchronized (this) {
            if (of != attempt) return;
            first = !closed;
        }
        close();
        if (first) listener.failed(key);
    }

    /** Text frames may come in parts; each whole message is one event. */
    private final class Receiver implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();
        private final int of;

        Receiver(int of) {
            this.of = of;
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean lastPart) {
            text.append(data);
            if (lastPart) {
                String whole = text.toString();
                text.setLength(0);
                Scribe.Event event = Scribe.parse(whole);
                if (event.kind() == Scribe.Kind.ERROR && "invalid_request".equals(event.text()) && withoutLanguages(of)) return null;
                synchronized (ScribeStream.this) {
                    if (of != attempt) return null;
                    unheard = null;
                }
                listener.event(event);
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            synchronized (ScribeStream.this) {
                if (of != attempt) return null;
                closed = true;
            }
            listener.closed();
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            fail(of, "network");
        }
    }
}
