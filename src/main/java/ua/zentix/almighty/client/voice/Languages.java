package ua.zentix.almighty.client.voice;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.MissingResourceException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What is known of the languages a player speaks, as evidence for a line whose language the provider had to guess: their
 * earlier lines, their game's language, their computer's. The provider guesses from the sound alone and errs on short
 * lines; it takes named languages only as a limit and tells no probability per language. So nothing is named for the first
 * reading, and a short line that comes in a language nothing speaks for ({@link #doubtful}) is read once more in the known
 * ones; of the two readings the one whose words the model is surer of is sent ({@link #better}). A new language
 * thus always passes, at the price of a second reading until it was heard {@link #KNOWN_AFTER} times. Plain Java.
 */
final class Languages {
    /** How many of the last lines count. */
    static final int REMEMBERED = 20;
    /** Lines in a language before it is known: one line alone may be a misheard one. */
    static final int KNOWN_AFTER = 2;
    /** The longest line read twice: a longer one has speech enough to tell its language by. */
    static final double SHORT_SECONDS = 8;

    private static final Map<String, String> CODES = new ConcurrentHashMap<>();

    static {
        for (String two : Locale.getISOLanguages()) {
            CODES.put(two, two);
            try {
                CODES.put(Locale.of(two).getISO3Language(), two);
            } catch (MissingResourceException e) {
                // A language without a three-letter code keeps its two letters.
            }
        }
    }

    private final List<String> heard = new ArrayList<>();

    /** {@code heard}: the languages of the last lines, oldest first, as {@link #heard} gives them. */
    Languages(String heard) {
        for (String part : heard.split(",")) {
            String code = code(part.strip());
            if (code != null) add(code);
        }
    }

    /** The two-letter code of a language or locale name ({@code ru}, {@code rus}, {@code ru_ru}); null: not a language. */
    static String code(String name) {
        return name == null ? null : CODES.get(name.toLowerCase(Locale.ROOT).split("[_-]", 2)[0]);
    }

    /** A line sent, in these languages. */
    void learn(Collection<String> languages) {
        languages.forEach(this::add);
    }

    private void add(String code) {
        heard.add(code);
        if (heard.size() > REMEMBERED) heard.remove(0);
    }

    String heard() {
        return String.join(",", heard);
    }

    /** The languages the player is known to speak, those heard first, then their settings' ({@code locales}). */
    Set<String> known(String... locales) {
        Set<String> known = new LinkedHashSet<>();
        for (int i = heard.size() - 1; i >= 0; i--) {
            if (java.util.Collections.frequency(heard, heard.get(i)) >= KNOWN_AFTER) known.add(heard.get(i));
        }
        for (String l : locales) {
            String code = code(l);
            if (code != null) known.add(code);
        }
        return known;
    }

    /** Whether a line of {@code seconds} came in a language, or where that was not told in letters, none of {@code known} has. */
    static boolean doubtful(Hearing line, double seconds, Set<String> known) {
        if (known.isEmpty() || seconds > SHORT_SECONDS || line.text().isEmpty()) return false;
        if (!known.containsAll(line.languages())) return true;
        if (!line.languages().isEmpty()) return false;
        Set<Character.UnicodeScript> scripts = new java.util.HashSet<>();
        // A language's own name is written in its own letters.
        for (String l : known) scripts.addAll(scripts(Locale.of(l).getDisplayLanguage(Locale.of(l))));
        return !scripts.containsAll(scripts(line.text()));
    }

    private static Set<Character.UnicodeScript> scripts(String text) {
        Set<Character.UnicodeScript> scripts = new java.util.HashSet<>();
        text.codePoints().filter(Character::isLetter).forEach(c -> scripts.add(Character.UnicodeScript.of(c)));
        scripts.remove(Character.UnicodeScript.COMMON);
        return scripts;
    }

    /** The reading to send: the one in the known languages, unless the model is surer of its first one or did not tell. */
    static Hearing better(Hearing first, Hearing known) {
        return !known.text().isEmpty() && known.sureness() >= first.sureness() ? known : first;
    }
}
