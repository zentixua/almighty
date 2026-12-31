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
 * ElevenLabs realtime Scribe ({@link ScribeModels}): the server mints a single-use token with the owner's key
 * ({@code POST /v1/single-use-token/realtime_scribe}, header {@code xi-api-key}; the token is valid 15 minutes and
 * consumed on first use), and the client streams speech with it straight to the provider's WebSocket
 * ({@code /v1/speech-to-text/realtime?token=…}). The key never leaves the server. The session closes after
 * {@code max_session_duration_seconds}, which the server sets to the seconds it reserved ({@link VoiceQuota}).
 * Requests run on {@code java.net.http}'s own threads, never the server thread.
 */
public final class ElevenLabs {
    public static final String ID = "elevenlabs";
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

    /**
     * {@code GET /v1/models} with the key (any answer is fine to ignore: it lists no speech-to-text models today, and
     * a key without the Models permission gets 401); completes with the body of a 200, else null.
     */
    public CompletableFuture<String> listModels(Secret key) {
        HttpRequest r = HttpRequest.newBuilder(api.resolve("/v1/models")).timeout(Duration.ofSeconds(10))
                .header("xi-api-key", key.reveal()).header("Accept", "application/json").GET().build();
        return http.sendAsync(r, HttpResponse.BodyHandlers.ofString())
                .handle((resp, error) -> error == null && resp.statusCode() == 200 ? resp.body() : null);
    }

    /** The token in a response, or the refusal for its status. */
    static String token(int status, String body) {
        if (status == 401 || status == 403) throw new MintException("key_rejected", "the provider refused the key (HTTP " + status + ")");
        if (status == 429) throw new MintException("provider_busy", "the provider is rate limiting (HTTP 429)");
        if (status != 200) throw new MintException("provider_error", "the provider answered HTTP " + status);
        try {
            JsonElement e = JsonParser.parseString(body == null ? "" : body);
            String token = e instanceof com.google.gson.JsonObject o ? ua.zentix.almighty.platform.JsonFields.string(o, "token") : null;
            if (token != null && TOKEN.matcher(token).matches()) return token;
        } catch (RuntimeException ignored) {
            // Falls through: no token.
        }
        throw new MintException("provider_error", "the provider's answer had no token");
    }

    /**
     * The realtime WebSocket address for a token: manual commits (the client commits when the player stops), PCM at
     * {@code sampleRate}, and the player's languages, comma-separated ({@code null} or {@code auto}: the provider detects
     * the language). Named ones are a limit: the provider recognises no other (its realtime guide, "Language options",
     * and event reference, "Language code", 29.12.2026), so only the player's own setting names any,
     * and a second reading of a doubtful line ({@code client.voice.Languages}). A malformed code is left out.
     */
    public static URI realtime(URI api, String token, String model, int sampleRate, String language) {
        return realtime(api, token, model, sampleRate, language, null);
    }

    /** As above with a commit strategy ({@code manual}, {@code vad}, {@code turn_prediction}); null: the model's ({@link ScribeModels#commitStrategy}). */
    public static URI realtime(URI api, String token, String model, int sampleRate, String language, String strategy) {
        String ws = api.getScheme().equals("http") ? "ws" : "wss";
        String m = ScribeModels.valid(model) ? model : ScribeModels.NEWEST_KNOWN;
        StringBuilder q = new StringBuilder("/v1/speech-to-text/realtime?model_id=").append(m)
                .append("&token=").append(java.net.URLEncoder.encode(token, java.nio.charset.StandardCharsets.UTF_8))
                .append("&audio_format=pcm_").append(sampleRate)
                // Each segment's language and its words' log-probabilities: what a doubtful line is judged by (client.voice.Languages).
                .append("&include_timestamps=true&include_language_detection=true")
                .append("&commit_strategy=").append(strategy != null && ScribeModels.STRATEGIES.contains(strategy) ? strategy : ScribeModels.commitStrategy(m));
        if (!"manual".equals(strategy)) q.append("&vad_silence_threshold_secs=").append(ScribeModels.SILENCE_SECONDS);
        if (language != null && !language.isBlank() && !language.equalsIgnoreCase("auto")) {
            String parameter = "&language_code=";
            for (String part : language.split(",")) {
                String code = part.strip().toLowerCase(Locale.ROOT);
                if (!code.matches("[a-z]{2,3}")) continue;
                q.append(parameter).append(code);
                parameter = "&secondary_languages=";
            }
        }
        return URI.create(ws + "://" + api.getAuthority() + q);
    }
}
