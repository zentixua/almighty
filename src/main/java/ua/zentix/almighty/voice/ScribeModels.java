package ua.zentix.almighty.voice;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Which ElevenLabs realtime speech-to-text model voice uses. {@code [voice] model = "auto"} (the default) means the
 * newest one: ElevenLabs has no listing of speech-to-text models (29.11.2026: {@code GET /v1/models} returns only
 * text-to-speech and voice-changer models, and its objects have no speech-to-text flag), so "auto" is the newest id
 * known at build time ({@link #NEWEST_KNOWN}), unless that listing ever names a realtime Scribe model
 * ({@code scribe_…} with {@code realtime} or {@code live} in its id), in which case the newest such wins
 * ({@link #newest}). Any other value pins that model id. Plain Java: unit-tested on listing samples.
 */
public final class ScribeModels {
    /** The newest realtime Scribe model known when this was built. */
    public static final String NEWEST_KNOWN = "scribe_v3_live";
    public static final String AUTO = "auto";
    /** What a model id looks like (also keeps the realtime address free of injected parameters). */
    static final Pattern ID = Pattern.compile("[a-z0-9_]{1,64}");
    private static final Pattern VERSION = Pattern.compile("^scribe_v(\\d+)(?:[._](\\d+))?");

    private ScribeModels() {}

    /** The newest realtime Scribe model in a {@code /v1/models} answer (a JSON array of models), or null if none. */
    public static String newest(String listing) {
        JsonArray models;
        try {
            JsonElement e = JsonParser.parseString(listing == null ? "" : listing);
            if (e == null || !e.isJsonArray()) return null;
            models = e.getAsJsonArray();
        } catch (RuntimeException e) {
            return null;
        }
        String best = null;
        long bestVersion = -1;
        for (JsonElement m : models) {
            if (!m.isJsonObject() || !(m.getAsJsonObject().get("model_id") instanceof JsonElement idElement)
                    || !idElement.isJsonPrimitive()) continue;
            String id = idElement.getAsString().toLowerCase(Locale.ROOT);
            if (!ID.matcher(id).matches() || !id.startsWith("scribe_") || !(id.contains("realtime") || id.contains("live"))) continue;
            long v = version(id);
            if (v > bestVersion) {
                best = id;
                bestVersion = v;
            }
        }
        return best;
    }

    /** {@code scribe_v3_live} → 3000, {@code scribe_v2_5_realtime} → 2005; no version → 0. */
    static long version(String id) {
        Matcher m = VERSION.matcher(id);
        if (!m.find()) return 0;
        long major = Long.parseLong(m.group(1).length() > 6 ? "0" : m.group(1));
        long minor = m.group(2) == null || m.group(2).length() > 3 ? 0 : Long.parseLong(m.group(2));
        return major * 1000 + minor;
    }

    /** The commit strategies the realtime API knows. */
    public static final java.util.Set<String> STRATEGIES = java.util.Set.of("manual", "vad", "turn_prediction");
    /** Silence (seconds) after which the provider commits a segment: a breath does not split a sentence, a stop does. */
    public static final String SILENCE_SECONDS = "1.0";

    /**
     * How the provider cuts an utterance into committed segments. Never {@code manual}: one ever-growing uncommitted
     * segment is decoded again every few hundred ms, and on a real microphone's noise the words keep flipping until
     * the player sends (29.11.2026). The provider commits on silence ({@code vad}), and a model that predicts turns
     * ({@code scribe_v3_live} and newer) also when the speaker has finished ({@code turn_prediction}); committed
     * text never changes. The client's own commit on release still flushes the tail.
     */
    public static String commitStrategy(String model) {
        return model != null && version(model) >= version(NEWEST_KNOWN) ? "turn_prediction" : "vad";
    }

    /** The model to use: a valid pinned id as configured, else the discovered newest, else {@link #NEWEST_KNOWN}. */
    public static String resolve(String configured, String discovered) {
        String c = configured == null ? AUTO : configured.strip().toLowerCase(Locale.ROOT);
        if (!c.isEmpty() && !c.equals(AUTO) && ID.matcher(c).matches()) return c;
        if (discovered != null && ID.matcher(discovered).matches() && version(discovered) >= version(NEWEST_KNOWN)) return discovered;
        return NEWEST_KNOWN;
    }

    /** Whether a model id from the server may go into the realtime address. */
    public static boolean valid(String id) {
        return id != null && ID.matcher(id).matches();
    }
}
