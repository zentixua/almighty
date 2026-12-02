package ua.zentix.almighty.memory;

import java.util.Locale;

/**
 * The secrecy flag of a request (VISION V7, V23; ADR-11). It is part of the mod's contract: the agent says it with
 * {@code keep_private} on {@code say} or {@code requests.done}, or with {@code memory.keep_private}, for the request it
 * answers; absent means none. Code keeps what code can: a flag only rises, ownership is checked in code, and nothing
 * of a secret request is shared (rule 0, {@link SharedCheck}). Two kinds:
 * <ul>
 * <li>{@code secret}: every log entry, project note and agreement of that request is the requester's alone; others
 * see only that something private happened;</li>
 * <li>{@code prank}: the act stays visible (the victim sees what was done to them and can have it undone, V7), its
 * author is hidden from everyone but the requester.</li>
 * </ul>
 *
 * <p>The server reads no words for it. Its RU/EN stems are gone (E7.7): in the spike's offline replay of the memory
 * study (SPIKE-words Q11) the model's own flag alone leaked as often as the stems (5 of 143 probes) and covered any
 * language, which the stems never did. VISION does not promise that a secret told to an AI is kept.
 */
public final class Privacy {
    private Privacy() {}

    /** The flags of one request. */
    public record Flags(boolean secret, boolean prank) {
        public static final Flags NONE = new Flags(false, false);

        public Flags or(Flags o) {
            return new Flags(secret || o.secret, prank || o.prank);
        }

        public boolean any() {
            return secret || prank;
        }

        /** {@code secret}, {@code prank}, or null. */
        public String word() {
            return secret ? "secret" : prank ? "prank" : null;
        }
    }

    /**
     * The language of a player's game, in English ("Russian"), from the client's locale ({@code ru_ru}, as the client
     * reports it); null when unknown or not a language code. The reply language is the model's to read from the
     * player's own words; this is the hint beside them (and the answer when the words are too short to tell).
     */
    public static String language(String locale) {
        if (locale == null || locale.isBlank()) return null;
        String code = locale.strip().replace('_', '-');
        Locale l = Locale.forLanguageTag(code);
        if (l.getLanguage().isEmpty()) return null;
        String name = l.getDisplayLanguage(Locale.ENGLISH);
        return name.isEmpty() || name.equalsIgnoreCase(l.getLanguage()) ? null : name;
    }
}
