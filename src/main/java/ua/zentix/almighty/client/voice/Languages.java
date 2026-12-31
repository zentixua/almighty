package ua.zentix.almighty.client.voice;

import com.ibm.icu.lang.UScript;

import java.util.ArrayList;
import java.util.Arrays;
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
 * thus passes when the model is surer of it than of
 * the known ones, at the price of a second reading until it was heard {@link #KNOWN_AFTER} times. Without the game: ICU is
 * a library of it.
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
        for (String listed : Locale.getISOLanguages()) {
            String two = Locale.of(listed).getLanguage(); // the list has old codes too: iw is he
            CODES.put(listed, two);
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

    /**
     * The code of a language the provider told or takes ({@code ru}, {@code rus}): of two letters, or its own three where it
     * has no two ({@code yue}); null: none.
     */
    static String code(String told) {
        String code = told == null ? "" : told.toLowerCase(Locale.ROOT).split("[_-]", 2)[0];
        return code.matches("[a-z]{2,3}") ? CODES.getOrDefault(code, code) : null;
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
            // Only listed languages: the game has joke ones, some under a real language's code of three letters.
            String code = CODES.get(l.toLowerCase(Locale.ROOT).split("[_-]", 2)[0]);
            if (code != null) known.add(code);
        }
        return known;
    }

    /** Whether a line of {@code seconds} came in a language, or where that was not told in letters, none of {@code known} has. */
    static boolean doubtful(Hearing line, double seconds, Set<String> known) {
        if (known.isEmpty() || seconds > SHORT_SECONDS || Double.isNaN(line.sureness())) return false;
        if (!known.containsAll(line.languages())) return true;
        if (!line.languages().isEmpty()) return false;
        return line.text().codePoints().filter(Character::isLetter).map(UScript::getScript)
                .anyMatch(script -> script != UScript.COMMON && script != UScript.INHERITED && known.stream().noneMatch(l -> writes(l, script)));
    }

    /** Whether a language is written in this script (Japanese in three), as ICU's locale data has it. */
    private static boolean writes(String language, int script) {
        int[] scripts = UScript.getCode(language);
        return scripts != null && Arrays.stream(scripts).anyMatch(s -> s == script);
    }

    /** The reading to send: the one in the known languages, unless the model is surer of its first one or did not tell. */
    static Hearing better(Hearing first, Hearing known) {
        return !known.text().isEmpty() && known.sureness() >= first.sureness() ? known : first;
    }
}
