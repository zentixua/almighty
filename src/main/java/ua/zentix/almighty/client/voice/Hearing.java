package ua.zentix.almighty.client.voice;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What the provider heard in one reading of an utterance: its committed segments, then the live words of the one not yet
 * committed; and of the committed ones their languages and how probable the model holds their words.
 */
final class Hearing {
    private final StringBuilder committed = new StringBuilder();
    private String partial = "";
    private final Set<String> languages = new LinkedHashSet<>();
    private double logprob;
    private int words;
    /** Segments with words that came, and those whose details came. */
    private int segments;
    private int detailed;

    void partial(String text) {
        partial = text == null ? "" : text;
    }

    /** A committed segment, joined after the earlier ones; false: it had no words. */
    boolean committed(String text) {
        partial = "";
        if (text == null || text.isBlank()) return false;
        if (!committed.isEmpty()) committed.append(' ');
        committed.append(text.strip());
        segments++;
        return true;
    }

    /** A committed segment's language (null: too short to tell), and the log-probability of its words together and their number. */
    void details(String text, String language, double logprob, int words) {
        if (text == null || text.isBlank()) return;
        detailed++;
        this.logprob += logprob;
        this.words += words;
        String code = Languages.code(language);
        if (code != null) languages.add(code);
    }

    void dropPartial() {
        partial = "";
    }

    boolean hasCommitted() {
        return !committed.isEmpty();
    }

    /** The words so far: committed segments, then the live partial. */
    String text() {
        String c = committed.toString().strip();
        String p = partial.strip();
        if (c.isEmpty()) return p;
        return p.isEmpty() ? c : c + " " + p;
    }

    /** Whether every committed segment's details came. */
    boolean detailed() {
        return detailed >= segments;
    }

    /** The languages the segments were told to be in; empty: none told. */
    Set<String> languages() {
        return languages;
    }

    /**
     * How sure the model is of its words: their mean log-probability, or NaN when it is not known for all of them. The mean,
     * as two readings differ in length: the sum would favour the one that heard less.
     */
    double sureness() {
        return segments > 0 && detailed() && partial.isBlank() ? logprob / words : Double.NaN;
    }
}
