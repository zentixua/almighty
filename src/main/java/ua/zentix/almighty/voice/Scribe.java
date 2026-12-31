package ua.zentix.almighty.voice;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.Base64;
import java.util.Set;
import static ua.zentix.almighty.platform.JsonFields.string;

/**
 * The realtime speech-to-text WebSocket messages of ElevenLabs realtime Scribe models (v2 Realtime, v3 Live; API reference, 29.11.2026): the
 * client sends {@code input_audio_chunk} ({@code audio_base_64}, {@code commit}, {@code sample_rate}); the server
 * sends {@code session_started}, {@code partial_transcript} and {@code committed_transcript} ({@code text}), after it
 * {@code committed_transcript_with_timestamps} (the segment's {@code language_code} and each word's {@code logprob}), or an
 * error type with {@code error}. Plain Java: the client and the unit tests share it.
 */
public final class Scribe {
    private Scribe() {}

    public enum Kind { STARTED, PARTIAL, COMMITTED, ERROR, DETAILS, OTHER }

    /**
     * One server message: its kind, the transcript text (partial, committed) or error type and message; {@link Kind#DETAILS}
     * has the language of a committed segment (null: too short to tell), and the log-probability of its words together
     * (NaN: not told) and their number.
     */
    public record Event(Kind kind, String text, String error, String language, double logprob, int words, String raw) {
        Event(Kind kind, String text, String error) {
            this(kind, text, error, null, Double.NaN, 0, null);
        }

        Event with(String message) {
            return new Event(kind, text, error, language, logprob, words, message);
        }
    }

    /** Server message types that are errors (each carries {@code error}). */
    static final Set<String> ERRORS = Set.of("error", "auth_error", "quota_exceeded", "commit_throttled", "unaccepted_terms",
            "rate_limited", "queue_overflow", "resource_exhausted", "session_time_limit_exceeded", "input_error",
            "invalid_request", "chunk_size_exceeded", "insufficient_audio_activity", "transcriber_error");

    /** One chunk of PCM audio, committed or not. */
    public static String chunk(byte[] pcm, int length, int sampleRate, boolean commit) {
        JsonObject o = new JsonObject();
        o.addProperty("message_type", "input_audio_chunk");
        o.addProperty("audio_base_64", Base64.getEncoder().encodeToString(length == pcm.length ? pcm : java.util.Arrays.copyOf(pcm, length)));
        o.addProperty("commit", commit);
        o.addProperty("sample_rate", sampleRate);
        return o.toString();
    }

    public static Event parse(String text) {
        return read(text).with(text);
    }

    private static Event read(String text) {
        JsonObject o;
        try {
            JsonElement e = JsonParser.parseString(text);
            if (e == null || !e.isJsonObject()) return new Event(Kind.OTHER, null, null);
            o = e.getAsJsonObject();
        } catch (RuntimeException e) {
            return new Event(Kind.OTHER, null, null);
        }
        String type = string(o, "message_type");
        if (type == null) return new Event(Kind.OTHER, null, null);
        return switch (type) {
            case "session_started" -> new Event(Kind.STARTED, null, null);
            case "partial_transcript" -> new Event(Kind.PARTIAL, nonNull(string(o, "text")), null);
            case "committed_transcript" -> new Event(Kind.COMMITTED, nonNull(string(o, "text")), null);
            // The same segment again, with what the model knows of it.
            case "committed_transcript_with_timestamps" -> details(o);
            default -> ERRORS.contains(type) || type.endsWith("_error")
                    ? new Event(Kind.ERROR, type, nonNull(string(o, "error")))
                    : new Event(Kind.OTHER, null, null);
        };
    }

    /** A segment's language, and its words' log-probabilities (spaces and sounds left out). */
    private static Event details(JsonObject o) {
        double sum = 0;
        int words = 0;
        if (o.get("words") instanceof JsonArray all) {
            for (JsonElement e : all) {
                if (e instanceof JsonObject w && "word".equals(string(w, "type")) && w.get("logprob") instanceof JsonPrimitive p && p.isNumber()) {
                    sum += p.getAsDouble();
                    words++;
                }
            }
        }
        return new Event(Kind.DETAILS, nonNull(string(o, "text")), null, string(o, "language_code"), words == 0 ? Double.NaN : sum, words, null);
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
