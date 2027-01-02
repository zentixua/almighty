package ua.zentix.almighty.diagnose;

import java.util.Locale;

/**
 * What keeps a player from seeing or hearing what a server puts before them: the state of their game, whatever it was that was sent. A client
 * says these names alone and the words are the server's, so nothing a client makes up is read as text.
 */
public enum Hidden {
    INTERFACE("they have hidden the interface (F1): no title, boss bar, sidebar, chat or page is seen"),
    CHAT("their chat setting hides messages"),
    SOUND("their volume is 0 for these kinds of sound (master: for all)"),
    PARTICLES("their Particles setting is Minimal: only forced ones appear"),
    OUTLINES("their game draws no outline at all now: its shader did not load, or another mod switched it off"),
    TOO_SMALL("these have an outline and are on their client, but it draws nothing of that size so far away (their Entity Distance and Render Distance)"),
    /** The server's own finding: a client does not know what it is not sent. */
    NOT_SENT("these have an outline and are too far away for this server to send them to the client. Whatever is drawn there all the same is another mod's picture (far players, far terrain), without outline or team");

    final String why;

    Hidden(String why) {
        this.why = why;
    }

    public String key() {
        return name().toLowerCase(Locale.ROOT);
    }

    static Hidden of(String key) {
        for (Hidden h : values()) if (h.key().equals(key)) return h;
        return null;
    }
}
