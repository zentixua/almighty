package ua.zentix.almighty.voice;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import static ua.zentix.almighty.platform.JsonFields.string;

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

    /** The provider's advice for {@code previous_text}: it works best under 50 characters. */
    static final int CONTEXT_LENGTH = 50;

    /**
     * The languages a speaker probably uses, as the text context of a session ({@code previous_text}); null: none known.
     * The provider documents text context as guidance, and {@code language_code} and {@code secondary_languages} as a
     * limit to the languages listed (its realtime event reference, "Language code", 29.12.2026), while a player may speak
     * one that neither the game nor the system is set to. How much the context helps is not measured: tools/voice_smoke.sh.
     * Only languages with an ISO 639-1 code are named. Minecraft's joke languages have longer codes, some of them another
     * language's ({@code lol}), and nothing tells those from the few real ones such as Filipino, which get no hint.
     */
    public static String context(Collection<Locale> languages) {
        Set<String> known = Set.of(Locale.getISOLanguages());
        Set<String> names = new LinkedHashSet<>();
        for (Locale l : languages) {
            if (!known.contains(l.getLanguage())) continue;
            names.add(l.getDisplayLanguage(Locale.ENGLISH));
            if (text(names).length() >= CONTEXT_LENGTH) {
                names.remove(l.getDisplayLanguage(Locale.ENGLISH));
                break;
            }
        }
        return names.isEmpty() ? null : text(names);
    }

    private static String text(Set<String> names) {
        return "Spoken in " + String.join(" or ", names) + ".";
    }

    /** One chunk of PCM audio, committed or not; {@code context} (may be null) goes with a session's first chunk only. */
    public static String chunk(byte[] pcm, int length, int sampleRate, boolean commit, String context) {
        JsonObject o = new JsonObject();
        o.addProperty("message_type", "input_audio_chunk");
        o.addProperty("audio_base_64", Base64.getEncoder().encodeToString(length == pcm.length ? pcm : java.util.Arrays.copyOf(pcm, length)));
        o.addProperty("commit", commit);
        o.addProperty("sample_rate", sampleRate);
        if (context != null) o.addProperty("previous_text", context);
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
}
