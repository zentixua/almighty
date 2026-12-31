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

    private final String language;
    private final Listener listener;
    /** A chunk waiting for the socket, and whether it commits. */
    private record Pending(byte[] pcm, boolean commit) {}

    private final List<Pending> waiting = new ArrayList<>();
    private byte[] last;
    private String token;
    private String model;
    /** Commit strategy override (the smoke tool); null: the model's. */
    private String strategy;
    private int rate;
    /** Every chunk of the utterance, for a second reading ({@link #again}). */
    private final List<byte[]> spoken = new ArrayList<>();
    private long spokenBytes;
    /** No line is longer than this and read twice, so no more is kept. */
    private static final double KEPT_SECONDS = Languages.SHORT_SECONDS;
    private boolean connecting;
    private boolean ending;
    private boolean closed;
    private long samplesSent;
    private WebSocket socket;
    private CompletableFuture<?> sending = CompletableFuture.completedFuture(null);

    public ScribeStream(String language, Listener listener) {
        this.language = language;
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
        spokenBytes += length;
        if (spokenSeconds() <= KEPT_SECONDS) spoken.add(chunk);
        else spoken.clear();
    }

    /** Seconds the player spoke, without the silence this class adds. */
    public synchronized double spokenSeconds() {
        return spokenBytes / 2.0 / Math.max(rate, 16000);
    }

    /** The same audio once more, whole, to be read in {@code language} (as in the setting: the main one first) once its token comes. */
    public synchronized ScribeStream again(String language, Listener listener) {
        ScribeStream s = new ScribeStream(language, listener);
        for (byte[] chunk : spoken) s.audio(chunk, chunk.length);
        s.rate(rate);
        s.end();
        return s;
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
        String message = Scribe.chunk(chunk, chunk.length, rate, commit);
        samplesSent += chunk.length / 2;
        // One send at a time, in order (WebSocket allows a single outstanding send).
        sending = sending.thenCompose(v -> s.sendText(message, true)).exceptionally(e -> {
            fail("network");
            return null;
        });
    }

    private void connectIfReady() {
        if (closed || connecting || token == null || rate == 0) return;
        connecting = true;
        URI uri = ElevenLabs.realtime(api, token, model, rate, language, strategy);
        HTTP.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8)).buildAsync(uri, new Receiver())
                .whenComplete((ws, error) -> {
                    if (error != null) {
                        fail("network");
                        return;
                    }
                    opened(ws);
                });
    }

    private synchronized void opened(WebSocket ws) {
        if (closed) {
            ws.abort();
            return;
        }
        socket = ws;
        List<Pending> backlog = new ArrayList<>(waiting);
        waiting.clear();
        for (Pending p : backlog) send(p.pcm(), p.commit());
    }

    private void fail(String key) {
        boolean first;
        synchronized (this) {
            first = !closed;
        }
        close();
        if (first) listener.failed(key);
    }

    /** Text frames may come in parts; each whole message is one event. */
    private final class Receiver implements WebSocket.Listener {
        private final StringBuilder text = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean lastPart) {
            text.append(data);
            if (lastPart) {
                String whole = text.toString();
                text.setLength(0);
                listener.event(Scribe.parse(whole));
            }
            ws.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
            synchronized (ScribeStream.this) {
                closed = true;
            }
            listener.closed();
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            fail("network");
        }
    }
}
