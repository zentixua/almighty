package ua.zentix.almighty.voice;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Base64;
import java.util.Set;

/**
 * The realtime speech-to-text WebSocket messages of ElevenLabs realtime Scribe models (v2 Realtime, v3 Live; API reference, 29.11.2026): the
 * client sends {@code input_audio_chunk} ({@code audio_base_64}, {@code commit}, {@code sample_rate}); the server
 * sends {@code session_started}, {@code partial_transcript} and {@code committed_transcript} ({@code text}), or an
 * error type with {@code error}. Plain Java: the client and the unit tests share it.
 */
public final class Scribe {
    private Scribe() {}

    public enum Kind { STARTED, PARTIAL, COMMITTED, ERROR, OTHER }

    /** One server message: its kind, the transcript text (partial, committed) or error type and message. */
    public record Event(Kind kind, String text, String error, String raw) {
        Event(Kind kind, String text, String error) {
            this(kind, text, error, null);
        }

        Event with(String message) {
            return new Event(kind, text, error, message);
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
            // Only the plain commit: with include_timestamps (never asked) a second, timestamped copy follows it.
            case "committed_transcript" -> new Event(Kind.COMMITTED, nonNull(string(o, "text")), null);
            default -> ERRORS.contains(type) || type.endsWith("_error")
                    ? new Event(Kind.ERROR, type, nonNull(string(o, "error")))
                    : new Event(Kind.OTHER, null, null);
        };
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() ? e.getAsString() : null;
    }
}
