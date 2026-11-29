package ua.zentix.almighty.voice;

import java.util.regex.Pattern;

/**
 * The owner's provider API key. Never logged, printed, echoed or sent anywhere but the provider's token endpoint:
 * {@link #toString} is redacted, and errors name the key only as "the key".
 */
public final class Secret {
    /** What a provider key looks like (ElevenLabs: {@code sk_} and hex); refuses spaces, quotes and line breaks. */
    static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9_\\-.]{16,256}");

    private final String value;

    private Secret(String value) {
        this.value = value;
    }

    /** A key, or null if it does not look like one. */
    public static Secret of(String value) {
        if (value == null) return null;
        String v = value.strip();
        return SHAPE.matcher(v).matches() ? new Secret(v) : null;
    }

    /** The key itself: for the provider request header only. */
    String reveal() {
        return value;
    }

    @Override
    public String toString() {
        return "Secret[redacted]";
    }
}
