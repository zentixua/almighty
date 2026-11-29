package ua.zentix.almighty.voice;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/**
 * ElevenLabs Scribe v2 Realtime: the server mints a single-use token with the owner's key
 * ({@code POST /v1/single-use-token/realtime_scribe}, header {@code xi-api-key}; the token is valid 15 minutes and
 * consumed on first use), and the client streams speech with it straight to the provider's WebSocket
 * ({@code /v1/speech-to-text/realtime?token=…}). The key never leaves the server. The session closes after
 * {@code max_session_duration_seconds}, which the server sets to the seconds it reserved ({@link VoiceQuota}).
 * Requests run on {@code java.net.http}'s own threads, never the server thread.
 */
public final class ElevenLabs {
    public static final String ID = "elevenlabs";
    public static final String MODEL = "scribe_v2_realtime";
    public static final URI API = URI.create("https://api.elevenlabs.io");
    /** Seconds of grace beyond the reservation for connecting and the final commit. */
    static final int SESSION_GRACE = 5;
    /** A token's life (the provider's 15 minutes, less a margin). */
    public static final long TOKEN_MS = 14 * 60_000;
    static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_\\-.]{8,1024}");

    private final URI api;
    private final HttpClient http;

    public ElevenLabs() {
        this(API);
    }

    /** A provider at another base address (tests: a local server). */
    public ElevenLabs(URI api) {
        this.api = api;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** A failed mint: {@code reason} is a refusal key for the player; the message never holds the key. */
    public static final class MintException extends RuntimeException {
        private final String reason;

        public MintException(String reason, String message) {
            super(message);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    /** The token request for a session of at most {@code seconds} (plus grace). */
    HttpRequest request(Secret key, int seconds) {
        URI uri = api.resolve("/v1/single-use-token/realtime_scribe?max_session_duration_seconds=" + (seconds + SESSION_GRACE));
        return HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(10))
                .header("xi-api-key", key.reveal())
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
    }

    /** Mint a token; completes with it, or exceptionally with a {@link MintException}. */
    public CompletableFuture<String> mint(Secret key, int seconds) {
        return http.sendAsync(request(key, seconds), HttpResponse.BodyHandlers.ofString())
                .handle((r, error) -> {
                    if (error != null) {
                        throw new MintException("network", "token request failed: " + error.getClass().getSimpleName());
                    }
                    return token(r.statusCode(), r.body());
                });
    }

    /** The token in a response, or the refusal for its status. */
    static String token(int status, String body) {
        if (status == 401 || status == 403) throw new MintException("key_rejected", "the provider refused the key (HTTP " + status + ")");
        if (status == 429) throw new MintException("provider_busy", "the provider is rate limiting (HTTP 429)");
        if (status != 200) throw new MintException("provider_error", "the provider answered HTTP " + status);
        try {
            JsonElement e = JsonParser.parseString(body == null ? "" : body);
            JsonElement t = e != null && e.isJsonObject() ? e.getAsJsonObject().get("token") : null;
            String token = t != null && t.isJsonPrimitive() ? t.getAsString() : null;
            if (token != null && TOKEN.matcher(token).matches()) return token;
        } catch (RuntimeException ignored) {
            // Falls through: no token.
        }
        throw new MintException("provider_error", "the provider's answer had no token");
    }

    /**
     * The realtime WebSocket address for a token: manual commits (the client commits when the player stops), PCM at
     * {@code sampleRate}, and an optional language hint ({@code null} or {@code auto}: the provider detects it).
     */
    public static URI realtime(URI api, String token, int sampleRate, String language) {
        String ws = api.getScheme().equals("http") ? "ws" : "wss";
        StringBuilder q = new StringBuilder("/v1/speech-to-text/realtime?model_id=").append(MODEL)
                .append("&token=").append(java.net.URLEncoder.encode(token, java.nio.charset.StandardCharsets.UTF_8))
                .append("&audio_format=pcm_").append(sampleRate)
                .append("&commit_strategy=manual");
        if (language != null && !language.isBlank() && !language.equalsIgnoreCase("auto")) {
            String code = language.strip().toLowerCase(Locale.ROOT);
            if (code.matches("[a-z]{2,3}")) q.append("&language_code=").append(code);
        }
        return URI.create(ws + "://" + api.getAuthority() + q);
    }
}
